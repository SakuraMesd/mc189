//! Рукопожатие → статус или вход → настройка (configuration) → игра.

use std::sync::Arc;

use azalea_auth::game_profile::GameProfile;
use azalea_protocol::{
    connect::Connection,
    packets::{
        ClientIntention, PROTOCOL_VERSION, VERSION_NAME,
        config::{
            ClientboundConfigPacket, ServerboundConfigPacket, c_finish_configuration::ClientboundFinishConfiguration,
            c_registry_data::ClientboundRegistryData, c_select_known_packs::ClientboundSelectKnownPacks,
            s_select_known_packs::KnownPack,
        },
        handshake::{ClientboundHandshakePacket, ServerboundHandshakePacket},
        login::{
            ServerboundLoginPacket, c_apply_options::ConnectionOpts,
            c_login_disconnect::ClientboundLoginDisconnect, c_login_finished::ClientboundLoginFinished,
        },
        status::{
            ServerboundStatusPacket,
            c_pong_response::ClientboundPongResponse,
            c_status_response::{ClientboundStatusResponse, Players, Version},
        },
    },
};
use tokio::net::TcpStream;
use uuid::Uuid;

use crate::World;

pub type Err = Box<dyn std::error::Error + Send + Sync>;

pub async fn handle(stream: TcpStream, world: Arc<World>) -> Result<(), Err> {
    stream.set_nodelay(true)?;
    let mut conn: Connection<ServerboundHandshakePacket, ClientboundHandshakePacket> = Connection::wrap(stream);
    let ServerboundHandshakePacket::Intention(intent) = conn.read(Default::default()).await?;
    match intent.intention {
        ClientIntention::Status => {
            let mut conn = conn.status();
            loop {
                match conn.read(Default::default()).await? {
                    ServerboundStatusPacket::StatusRequest(_) => {
                        let online = world.online() as i32;
                        conn.write(
                            Default::default(),
                            ClientboundStatusResponse {
                                description: "Honoka — Minecraft 26.4.1".into(),
                                favicon: None,
                                players: Some(Players { max: 100, online, sample: Vec::new() }),
                                version: Some(Version { name: VERSION_NAME.to_string(), protocol: PROTOCOL_VERSION }),
                                enforces_secure_chat: Some(false),
                                contact: None,
                            },
                        )
                        .await?;
                    }
                    ServerboundStatusPacket::PingRequest(p) => {
                        conn.write(Default::default(), ClientboundPongResponse { time: p.time }).await?;
                        return Ok(());
                    }
                }
            }
        }
        // Transfer — пришёл с другого нашего сервера (пакет Transfer): вход как обычно, тем же аккаунтом
        ClientIntention::Login | ClientIntention::Transfer => {
            let mut conn = conn.login();
            if intent.protocol_version != PROTOCOL_VERSION {
                // старый Cadance (1.8.9) после перехода серверов на 26: объяснить, что делать
                let msg = format!("Сервер перешёл на Minecraft {VERSION_NAME}. Скачай новый лаунчер Cadance26 на mc-ru.org");
                conn.write(Default::default(), ClientboundLoginDisconnect { reason: msg.into() }).await?;
                return Ok(());
            }
            let ServerboundLoginPacket::Hello(hello) = conn.read(Default::default()).await? else {
                return Err("ждал Hello".into());
            };
            let name = hello.name.clone();
            if !valid_name(&name) {
                conn.write(Default::default(), ClientboundLoginDisconnect { reason: "Недопустимый ник".into() }).await?;
                return Ok(());
            }
            // вход по аккаунту Honoka (auth26, Codex C6): вызов honoka:auth → ответ HMAC ключом из лаунчера (через loader26).
            // MC26_ACCOUNTS — та же база, что у прокси 1.8.9 (только чтение); не задан — режим разработки, без проверки.
            if let Ok(path) = std::env::var("MC26_ACCOUNTS") {
                let challenge = auth26::Challenge::new().map_err(|e| format!("{e:?}"))?;
                let tid = rand_u32();
                conn.write(
                    Default::default(),
                    azalea_protocol::packets::login::c_custom_query::ClientboundCustomQuery {
                        transaction_id: tid,
                        identifier: "honoka:auth".parse().unwrap(),
                        data: challenge.bytes().to_vec().into(),
                    },
                )
                .await?;
                let answer = match tokio::time::timeout(std::time::Duration::from_secs(10), conn.read(Default::default())).await {
                    Ok(Ok(ServerboundLoginPacket::CustomQueryAnswer(a))) if a.transaction_id == tid => a.data.map(|d| d.to_vec()).unwrap_or_default(),
                    _ => Vec::new(),
                };
                let n = name.clone();
                let ok = tokio::task::spawn_blocking(move || auth26::Accounts::new(path).verify(&n, challenge, &answer)).await;
                if !matches!(ok, Ok(Ok(()))) {
                    println!("{name}: вход по аккаунту не прошёл ({ok:?})");
                    let msg = "Не удалось проверить аккаунт Honoka — зайди через лаунчер Cadance";
                    conn.write(Default::default(), ClientboundLoginDisconnect { reason: msg.into() }).await?;
                    return Ok(());
                }
            } else {
                static ONCE: std::sync::Once = std::sync::Once::new();
                ONCE.call_once(|| println!("вход без проверки аккаунтов (MC26_ACCOUNTS не задан) — только для разработки"));
            }
            if let Some(why) = crate::bans::banned(&name) {
                println!("{name}: в бане ({why})");
                conn.write(Default::default(), ClientboundLoginDisconnect { reason: crate::bans::text(&why).into() }).await?;
                return Ok(());
            }
            let uuid = offline_uuid(&name);
            let profile = GameProfile::new(uuid, name.clone());
            conn.write(
                Default::default(),
                ClientboundLoginFinished {
                    game_profile: profile,
                    session_id: Uuid::nil(),
                    options: ConnectionOpts { encryption: false, compression: false },
                },
            )
            .await?;
            loop {
                match conn.read(Default::default()).await? {
                    ServerboundLoginPacket::LoginAcknowledged(_) => break,
                    p => println!("{name}: при входе пришло {p:?}"),
                }
            }
            let mut conn = conn.config();
            configure(&mut conn).await?;
            crate::game::play(conn.game(), world, name, uuid).await
        }
    }
}

/// Настройка: известный пакет `minecraft:core` → 34 реестра (только имена) → ванильные теги → конец настройки.
async fn configure(conn: &mut Connection<ServerboundConfigPacket, ClientboundConfigPacket>) -> Result<(), Err> {
    conn.write(
        Default::default(),
        ClientboundSelectKnownPacks {
            known_packs: vec![KnownPack { namespace: "minecraft".into(), id: "core".into(), version: VERSION_NAME.into() }],
        },
    )
    .await?;
    // название сервера (minecraft:brand): без него клиент 26.4.1 падает на F3 (DebugEntryTps → Component.literal(null))
    {
        let mut b = Vec::new();
        let s = b"Honoka";
        b.push(s.len() as u8);
        b.extend_from_slice(s);
        conn.write(
            Default::default(),
            azalea_protocol::packets::common::c_custom_payload::ClientboundCustomPayload {
                identifier: "minecraft:brand".parse().expect("brand"),
                data: b.into(),
            },
        )
        .await?;
    }
    for r in crate::registries::SYNCED.iter() {
        conn.write(
            Default::default(),
            ClientboundRegistryData {
                registry_id: r.id.parse().expect("имя реестра"),
                entries: r.entries.iter().map(|e| (e.parse().expect("имя записи"), None)).collect(),
            },
        )
        .await?;
    }
    // теги пишутся номерами записей — azalea берёт их из реестров в Ctx (тот же порядок, что мы прислали выше)
    conn.write(
        crate::registries::ctx(),
        azalea_protocol::packets::config::c_update_tags::ClientboundUpdateTags {
            tags: network_tags(),
        },
    )
    .await?;
    conn.write(Default::default(), ClientboundFinishConfiguration).await?;
    loop {
        match conn.read(Default::default()).await? {
            ServerboundConfigPacket::FinishConfiguration(_) => return Ok(()),
            ServerboundConfigPacket::SelectKnownPacks(p) => {
                if !p.known_packs.iter().any(|k| k.namespace == "minecraft" && k.id == "core") {
                    return Err("у клиента нет пакета minecraft:core".into());
                }
            }
            _ => {}
        }
    }
}

/// Реестры с тегами в данных azalea, которые клиенту не присылаются (их нет ни во встроенных, ни в SYNCED):
/// клиент на их тегах падает «Missing registry: villager_trade» (первый живой вход 19 дек).
const NOT_ON_CLIENT: [&str; 5] = [
    "minecraft:villager_trade",
    "minecraft:worldgen/structure",
    "minecraft:worldgen/flat_level_generator_preset",
    "minecraft:worldgen/world_preset",
    "minecraft:worldgen/feature",
];

/// Ванильные теги без реестров, которых нет у клиента: пишем в байты, вырезаем такие реестры, читаем обратно.
pub fn network_tags() -> azalea_registry::holder::tags::TagContents {
    use azalea_buf::AzBuf;
    fn varint(c: &mut &[u8]) -> u32 {
        let (mut v, mut s) = (0u32, 0);
        loop {
            let b = c[0];
            *c = &c[1..];
            v |= ((b & 0x7f) as u32) << s;
            if b & 0x80 == 0 {
                return v;
            }
            s += 7;
        }
    }
    fn put(b: &mut Vec<u8>, mut v: u32) {
        while v & !0x7f != 0 {
            b.push((v as u8 & 0x7f) | 0x80);
            v >>= 7;
        }
        b.push(v as u8);
    }
    let ctx = crate::registries::ctx();
    let mut all = Vec::new();
    azalea_registry::holder::default::VANILLA_TAGS.azalea_write(ctx, &mut all).expect("запись тегов");
    let mut c = &all[..];
    let n = varint(&mut c);
    let mut kept = Vec::new();
    let mut body = Vec::new();
    for _ in 0..n {
        let start = c;
        let len = varint(&mut c) as usize;
        let name = std::str::from_utf8(&c[..len]).unwrap_or("").to_string();
        c = &c[len..];
        for _ in 0..varint(&mut c) {
            let l = varint(&mut c) as usize;
            c = &c[l..];
            for _ in 0..varint(&mut c) {
                varint(&mut c);
            }
        }
        let used = start.len() - c.len();
        let full = if name.contains(':') { name.clone() } else { format!("minecraft:{name}") };
        if !NOT_ON_CLIENT.contains(&full.as_str()) {
            kept.push(name);
            body.extend_from_slice(&start[..used]);
        }
    }
    let mut out = Vec::new();
    put(&mut out, kept.len() as u32);
    out.extend(body);
    azalea_registry::holder::tags::TagContents::azalea_read(ctx, &mut std::io::Cursor::new(&out[..])).expect("чтение тегов")
}

fn rand_u32() -> u32 {
    use std::hash::{BuildHasher, Hasher};
    let mut h = std::collections::hash_map::RandomState::new().build_hasher();
    h.write_u64(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_nanos() as u64).unwrap_or(0));
    h.finish() as u32
}

fn valid_name(n: &str) -> bool {
    (3..=16).contains(&n.len()) && n.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_')
}

/// UUID игрока без лицензии — как у ванили: md5("OfflinePlayer:" + ник), версия 3.
pub fn offline_uuid(name: &str) -> Uuid {
    use md5::{Digest, Md5};
    let mut h: [u8; 16] = Md5::digest(format!("OfflinePlayer:{name}").as_bytes()).into();
    h[6] = h[6] & 0x0f | 0x30;
    h[8] = h[8] & 0x3f | 0x80;
    Uuid::from_bytes(h)
}

#[cfg(test)]
mod tests {
    #[test]
    fn offline_uuid_like_vanilla() {
        // Notch без лицензии: известное значение OfflinePlayer UUID
        assert_eq!(super::offline_uuid("Notch").to_string(), "b50ad385-829d-3141-a216-7e7d7539ba7f");
    }
}

#[cfg(test)]
mod tags_tests {
    #[test]
    fn no_registries_missing_on_client() {
        use azalea_buf::AzBuf;
        let mut b = Vec::new();
        super::network_tags().azalea_write(crate::registries::ctx(), &mut b).unwrap();
        let s = String::from_utf8_lossy(&b);
        assert!(!s.contains("villager_trade") && !s.contains("worldgen/structure"));
        assert!(s.contains("worldgen/biome") && s.contains("mineable/pickaxe"));
    }
}

/// Метка выпуска загрузчика против опубликованной (client_build26.txt в папке сервера или MC26_CLIENT_BUILD — путь):
/// не совпала — текст отказа. Файла нет — не сверяем (разработка).
pub fn build_refusal(label: &str) -> Option<String> {
    let path = std::env::var("MC26_CLIENT_BUILD").unwrap_or_else(|_| "client_build26.txt".into());
    let want = std::fs::read_to_string(path).ok().map(|s| s.trim().to_string()).filter(|s| !s.is_empty())?;
    (label.trim() != want).then(|| "Обнови клиент: перезапусти лаунчер Cadance".to_string())
}

#[cfg(test)]
mod build_tests {
    #[test]
    fn build_label() {
        let dir = std::env::temp_dir().join(format!("build26-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let f = dir.join("client_build26.txt");
        std::fs::write(&f, "abc-202612190000\n").unwrap();
        unsafe { std::env::set_var("MC26_CLIENT_BUILD", &f) };
        assert_eq!(super::build_refusal("abc-202612190000"), None);
        assert!(super::build_refusal("old-1").unwrap().contains("перезапусти лаунчер"));
        unsafe { std::env::set_var("MC26_CLIENT_BUILD", dir.join("нет.txt")) };
        assert_eq!(super::build_refusal("old-1"), None);
        unsafe { std::env::remove_var("MC26_CLIENT_BUILD") };
        let _ = std::fs::remove_dir_all(dir);
    }
}
