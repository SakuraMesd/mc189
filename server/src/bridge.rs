//! Переход между серверами режимов через прокси mc189-proxy (docs/BRIDGE.md).
//!
//! Сервер не переносит игрока сам: он шлёт клиенту `MC189|Transfer` (JSON `{"server": id}`), клиент говорит прокси
//! `MC189|Go id` и переподключается к тому же адресу — прокси ведёт его на сервер режима `id`. `hub` — главный сервер.
//! Этот сервер знает своё имя и имя главного из окружения: MC189_SERVER_ID (sao, cham…), MC189_HUB_ID (по умолчанию sao).
//! За прокси настоящий адрес игрока приходит строкой PROXY v1 перед рукопожатием (MC189_PROXY_PROTOCOL=1).
use crate::proto::Buf;
use std::net::{IpAddr, SocketAddr};
use tokio::io::AsyncReadExt;
use tokio::net::TcpStream;

/// Имя этого сервера у прокси; None — не задано (одиночный сервер).
pub fn server_id() -> Option<String> {
    std::env::var("MC189_SERVER_ID").ok().map(|s| s.trim().to_lowercase()).filter(|s| !s.is_empty())
}

pub fn hub_id() -> String {
    std::env::var("MC189_HUB_ID").ok().map(|s| s.trim().to_lowercase()).filter(|s| !s.is_empty()).unwrap_or_else(|| "sao".into())
}

/// Этот сервер — главный (или одиночный): /hub — просто на точку появления.
pub fn is_hub() -> bool {
    server_id().is_none_or(|id| id == hub_id())
}

/// Лобби сети: главный сервер за прокси (имя задано явно). Там вечный день и нет теней от блоков.
pub fn is_lobby() -> bool {
    server_id().is_some_and(|id| id == hub_id())
}

/// Известные режимы (MC189_SERVERS="sao,cham"); не задано — любой (решает прокси).
pub fn known(id: &str) -> bool {
    match std::env::var("MC189_SERVERS") {
        Ok(v) if !v.trim().is_empty() => id == "hub" || v.split(',').any(|s| s.trim().eq_ignore_ascii_case(id)),
        _ => true,
    }
}

/// Имя режима: латиница, цифры, «-» и «_», до 32 символов.
pub fn valid_id(id: &str) -> bool {
    !id.is_empty() && id.len() <= 32 && id.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-' || b == b'_')
}

/// MC189|Transfer клиенту.
pub fn transfer_packet(id: &str) -> Vec<u8> {
    let name = match id {
        "sao" | "hub" => crate::mode::SAO_TITLE,
        "cham" => "Хамелеон",
        _ => id,
    };
    let j = serde_json::json!({ "server": id, "name": name }).to_string();
    Buf::packet(0x3F).string("MC189|Transfer").bytes(j.as_bytes()).take()
}

fn proxy_protocol() -> bool {
    std::env::var("MC189_PROXY_PROTOCOL").is_ok_and(|v| v == "1")
}

/// Доверять строке PROXY только от своих: та же машина или сеть docker (прокси на хосте).
fn trusted(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v) => v.is_loopback() || v.is_private(),
        IpAddr::V6(v) => v.is_loopback() || v.to_ipv4_mapped().is_some_and(|m| m.is_loopback() || m.is_private()),
    }
}

/// Разобрать «PROXY TCP4 src dst sport dport» → адрес игрока.
pub fn parse_proxy_line(line: &str) -> Option<SocketAddr> {
    let f: Vec<&str> = line.trim_end().split(' ').collect();
    if f.len() != 6 || f[0] != "PROXY" || !matches!(f[1], "TCP4" | "TCP6") {
        return None;
    }
    let ip: IpAddr = f[2].parse().ok()?;
    let port: u16 = f[4].parse().ok()?;
    Some(SocketAddr::new(ip, port))
}

/// Если соединение от прокси и начинается со строки PROXY — прочитать её и вернуть настоящий адрес игрока.
pub async fn real_peer(stream: &mut TcpStream, peer: SocketAddr) -> SocketAddr {
    if !proxy_protocol() || !trusted(peer.ip()) {
        return peer;
    }
    let mut head = [0u8; 6];
    match tokio::time::timeout(std::time::Duration::from_secs(5), stream.peek(&mut head)).await {
        Ok(Ok(6)) if &head == b"PROXY " => {}
        _ => return peer,
    }
    // строка до «\r\n», не длиннее 107 байт (PROXY v1)
    let mut line = Vec::with_capacity(108);
    let mut b = [0u8; 1];
    while line.len() < 108 {
        match tokio::time::timeout(std::time::Duration::from_secs(5), stream.read_exact(&mut b)).await {
            Ok(Ok(_)) => {
                line.push(b[0]);
                if line.ends_with(b"\r\n") {
                    break;
                }
            }
            _ => return peer,
        }
    }
    std::str::from_utf8(&line).ok().and_then(parse_proxy_line).unwrap_or(peer)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn proxy_line() {
        assert_eq!(parse_proxy_line("PROXY TCP4 85.174.105.221 172.18.0.2 50424 25591\r\n"), Some("85.174.105.221:50424".parse().unwrap()));
        assert_eq!(parse_proxy_line("PROXY UNKNOWN\r\n"), None);
        assert_eq!(parse_proxy_line("GET / HTTP/1.1"), None);
    }

    #[test]
    fn ids() {
        assert!(valid_id("cham") && valid_id("sao-2") && !valid_id("") && !valid_id("Cham") && !valid_id("a b"));
    }
}
