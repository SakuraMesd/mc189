//! Переход между серверами режимов 26.4.1 (как bridge.rs 1.8.9, но без своего прокси): в 26.x есть пакет Transfer —
//! клиент сам переподключается к адресу другого сервера (вход заново, тем же аккаунтом: honoka:auth).
//!   MC26_SERVER_ID — имя этого сервера (sao, cham…); MC26_HUB_ID — главный (по умолчанию sao);
//!   MC26_SERVERS="sao=mc-ru.org:25699,cham=mc-ru.org:25698" — куда вести (адрес для игрока, не внутренний).

pub fn server_id() -> Option<String> {
    std::env::var("MC26_SERVER_ID").ok().map(|s| s.trim().to_lowercase()).filter(|s| !s.is_empty())
}

pub fn hub_id() -> String {
    std::env::var("MC26_HUB_ID").ok().map(|s| s.trim().to_lowercase()).filter(|s| !s.is_empty()).unwrap_or_else(|| "sao".into())
}

/// Этот сервер — главный (или одиночный): /hub — на точку появления.
pub fn is_hub() -> bool {
    server_id().is_none_or(|id| id == hub_id())
}

/// Адрес сервера режима id ("hub" — главный): (хост, порт).
pub fn addr(id: &str) -> Option<(String, u32)> {
    let id = if id == "hub" { hub_id() } else { id.to_lowercase() };
    parse(&std::env::var("MC26_SERVERS").unwrap_or_default(), &id)
}

fn parse(list: &str, id: &str) -> Option<(String, u32)> {
    list.split(',').filter_map(|e| e.split_once('=')).find(|(k, _)| k.trim().eq_ignore_ascii_case(id)).and_then(|(_, a)| {
        let (h, p) = a.trim().rsplit_once(':')?;
        Some((h.to_string(), p.parse().ok()?))
    })
}

pub fn known() -> Vec<String> {
    std::env::var("MC26_SERVERS").unwrap_or_default().split(',').filter_map(|e| e.split_once('=')).map(|(k, _)| k.trim().to_lowercase()).collect()
}

/// Название режима для заставки перехода (как transfer_packet 1.8.9).
pub fn title(id: &str) -> String {
    let id = if id == "hub" { hub_id() } else { id.to_lowercase() };
    match id.as_str() {
        "sao" => "SAO: Bullet Ascension".into(),
        "cham" => "Хамелеон".into(),
        _ => id,
    }
}

/// Жив ли сервер режима: рукопожатие «статус» + запрос статуса, ответ за ~1 с (как SwitchNo прокси 1.8.9:
/// лежащий сервер — игрок остаётся, а не вылетает на экран «Не удалось подключиться»).
pub async fn alive(host: &str, port: u32) -> bool {
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    fn varint(b: &mut Vec<u8>, mut v: u32) {
        loop {
            if v < 0x80 {
                b.push(v as u8);
                return;
            }
            b.push((v as u8 & 0x7F) | 0x80);
            v >>= 7;
        }
    }
    let probe = async {
        let mut s = tokio::net::TcpStream::connect((host, u16::try_from(port).ok()?)).await.ok()?;
        let mut body = vec![0x00];
        varint(&mut body, azalea_protocol::packets::PROTOCOL_VERSION as u32);
        varint(&mut body, host.len() as u32);
        body.extend_from_slice(host.as_bytes());
        body.extend_from_slice(&(port as u16).to_be_bytes());
        body.push(1); // следующее состояние — статус
        let mut pk = Vec::new();
        varint(&mut pk, body.len() as u32);
        pk.extend_from_slice(&body);
        pk.extend_from_slice(&[1, 0]); // запрос статуса
        s.write_all(&pk).await.ok()?;
        let mut buf = [0u8; 8];
        (s.read(&mut buf).await.ok()? > 0).then_some(())
    };
    let ms = std::env::var("MC26_ALIVE_MS").ok().and_then(|v| v.parse().ok()).unwrap_or(1200);
    matches!(tokio::time::timeout(std::time::Duration::from_millis(ms), probe).await, Ok(Some(())))
}

/// Перенос игрока на сервер режима (docs/BRIDGE.md, 1.8.9: Transfer → заставка → Switch/SwitchNo прокси):
/// сразу honoka:transfer {server, name} — загрузчик закрывает экран заставкой; проверка, что цель отвечает; жива —
/// пакет Transfer 26.x (клиент сам переподключается), нет — honoka:switchno (заставка уходит) и тост «Сейчас недоступно».
pub fn go(tx: tokio::sync::mpsc::UnboundedSender<crate::game::Out>, who: String, id: &str, host: String, port: u32) {
    use crate::game::Out;
    let name = title(id);
    let j = serde_json::json!({ "server": id, "name": name }).to_string();
    let _ = tx.send(Out::Payload("honoka:transfer".into(), j.clone().into_bytes()));
    let id = id.to_string();
    tokio::spawn(async move {
        if alive(&host, port).await {
            println!("{who}: переход → {id} ({host}:{port})");
            let _ = tx.send(Out::Packets(vec![azalea_protocol::packets::Packet::<azalea_protocol::packets::game::ClientboundGamePacket>::into_variant(
                azalea_protocol::packets::common::c_transfer::ClientboundTransfer { host, port, properties: Default::default() },
            )]));
        } else {
            println!("{who}: переход → {id} ({host}:{port}) — сервер не отвечает, остаётся");
            let _ = tx.send(Out::Payload("honoka:switchno".into(), j.into_bytes()));
            let toast = serde_json::json!({ "kind": "warn", "title": name, "text": "Сейчас недоступно" }).to_string();
            let _ = tx.send(Out::Payload("honoka:toast".into(), toast.into_bytes()));
        }
    });
}

#[cfg(test)]
mod tests {
    #[tokio::test]
    async fn alive_probe() {
        // свой «сервер»: отвечает одним байтом на что угодно
        let l = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = l.local_addr().unwrap().port() as u32;
        tokio::spawn(async move {
            use tokio::io::{AsyncReadExt, AsyncWriteExt};
            let (mut s, _) = l.accept().await.unwrap();
            let mut b = [0u8; 64];
            let _ = s.read(&mut b).await;
            let _ = s.write_all(&[1]).await;
        });
        assert!(super::alive("127.0.0.1", port).await);
        // порт, который никто не слушает
        let free = std::net::TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port() as u32;
        assert!(!super::alive("127.0.0.1", free).await);
        assert_eq!(super::title("cham"), "Хамелеон");
    }

    #[test]
    fn parse_list() {
        assert_eq!(super::parse("sao=a.org:25699, cham=b.org:25698", "cham"), Some(("b.org".into(), 25698)));
        assert_eq!(super::parse("sao=a.org:25699", "x"), None);
    }
}
