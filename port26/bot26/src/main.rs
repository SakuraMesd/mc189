//! Бот проверок server26 (docs/PORT-26.md): `bot26 [адрес] [ник]`, по умолчанию 127.0.0.1:25699 BotA.
//! Проходит то же, что настоящий клиент 26.4.1: рукопожатие → вход → настройка (известные пакеты, реестры, теги) →
//! игра; разбирает чанки тем же кодом, что клиент azalea, проверяет блоки плоского мира, подтверждает телепорт,
//! ходит и пишет в чат. Код выхода 0 — всё хорошо; иначе — что сломалось.

use std::{io::Cursor, net::ToSocketAddrs, time::Duration};

use azalea_core::position::{ChunkBlockPos, Vec3};
use azalea_protocol::{
    common::movements::MoveFlags,
    connect::Connection,
    packets::{
        ClientIntention, PROTOCOL_VERSION,
        config::{ClientboundConfigPacket, s_finish_configuration::ServerboundFinishConfiguration, s_select_known_packs::ServerboundSelectKnownPacks},
        game::{
            ClientboundGamePacket, s_accept_teleportation::ServerboundAcceptTeleportation, s_chat::ServerboundChat,
            s_chunk_batch_received::ServerboundChunkBatchReceived, s_keep_alive::ServerboundKeepAlive,
            s_move_player_pos::ServerboundMovePlayerPos,
        },
        handshake::s_intention::ServerboundIntention,
        login::{ClientboundLoginPacket, s_hello::ServerboundHello, s_login_acknowledged::ServerboundLoginAcknowledged},
    },
};

type Err = Box<dyn std::error::Error + Send + Sync>;

fn fail(msg: String) -> ! {
    eprintln!("ПРОВАЛ: {msg}");
    std::process::exit(1)
}

#[tokio::main]
async fn main() {
    let args: Vec<String> = std::env::args().collect();
    let addr = args.get(1).cloned().unwrap_or_else(|| "127.0.0.1:25699".into());
    let name = args.get(2).cloned().unwrap_or_else(|| "BotA".into());
    match tokio::time::timeout(Duration::from_secs(30), run(&addr, &name)).await {
        Ok(Ok(())) => println!("ГОТОВО: всё прошло"),
        Ok(Err(e)) => fail(e.to_string()),
        Err(_) => fail("не уложился в 30 с".into()),
    }
}

/// Ждать другого игрока: строка в списке, фигура, движение, уход — как видит его клиент.
async fn see(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    other: &str,
    vanilla: &azalea_registry::holder::Registries,
) -> Result<(), Err> {
    let (mut listed, mut figure, mut moves) = (None, None, 0);
    let end = tokio::time::Instant::now() + Duration::from_secs(8);
    loop {
        let p = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(p) => p?,
            Err(_) => break,
        };
        match p {
            ClientboundGamePacket::PlayerInfoUpdate(u) => {
                for e in u.entries {
                    if e.profile.name == other {
                        listed = Some(e.profile.uuid);
                    }
                }
            }
            ClientboundGamePacket::AddEntity(a) if Some(a.uuid) == listed => figure = Some(a.id),
            ClientboundGamePacket::TeleportEntity(t) if Some(t.id) == figure => moves += 1,
            ClientboundGamePacket::RemoveEntities(r) if figure.is_some_and(|f| r.entity_ids.contains(&f)) => {
                println!("видит {other}: в списке, фигура, движений {moves}, ушёл");
                return if moves > 0 { Ok(()) } else { Err(format!("{other} не двигался").into()) };
            }
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            _ => {}
        }
    }
    Err(format!("{other}: в списке {}, фигура {}, движений {moves} — не дождался ухода", listed.is_some(), figure.is_some()).into())
}

async fn run(addr: &str, name: &str) -> Result<(), Err> {
    let sock = addr.to_socket_addrs()?.next().ok_or("адрес")?;
    let mut conn = Connection::new(&sock).await?;
    conn.write(
        Default::default(),
        ServerboundIntention { protocol_version: PROTOCOL_VERSION, hostname: sock.ip().to_string(), port: sock.port(), intention: ClientIntention::Login },
    )
    .await?;
    let mut conn = conn.login();
    conn.write(Default::default(), ServerboundHello { name: name.into(), profile_id: uuid::Uuid::nil() }).await?;
    loop {
        match conn.read(Default::default()).await? {
            ClientboundLoginPacket::LoginFinished(p) => {
                println!("вход: {} {}", p.game_profile.name, p.game_profile.uuid);
                conn.write(Default::default(), ServerboundLoginAcknowledged).await?;
                break;
            }
            ClientboundLoginPacket::LoginDisconnect(p) => return Err(format!("сервер не пустил: {}", p.reason).into()),
            p => println!("вход: {p:?}"),
        }
    }
    let mut conn = conn.config();
    let (mut regs, mut tags) = (0, false);
    let vanilla: &azalea_registry::holder::Registries = &azalea_registry::holder::default::VANILLA_REGISTRIES;
    loop {
        match conn.read(vanilla.into()).await? {
            ClientboundConfigPacket::SelectKnownPacks(p) => {
                conn.write(Default::default(), ServerboundSelectKnownPacks { known_packs: p.known_packs }).await?;
            }
            ClientboundConfigPacket::RegistryData(_) => regs += 1,
            ClientboundConfigPacket::UpdateTags(_) => tags = true,
            ClientboundConfigPacket::FinishConfiguration(_) => {
                conn.write(Default::default(), ServerboundFinishConfiguration).await?;
                break;
            }
            p => println!("настройка: {p:?}"),
        }
    }
    println!("настройка: реестров {regs}, теги {}", if tags { "есть" } else { "НЕТ" });
    if regs != 34 || !tags {
        return Err(format!("настройка неполная: реестров {regs} из 34, теги {tags}").into());
    }
    let mut conn = conn.game();
    let (mut chunks, mut checked, mut pos, mut said) = (0, false, None::<Vec3>, false);
    let (mut bedrock, mut kinds) = (0, std::collections::HashSet::new());
    loop {
        match conn.read(vanilla.into()).await? {
            ClientboundGamePacket::Login(p) => println!("игра: сущность {}, мир {}", p.entity_id.0, p.common.dimension),
            ClientboundGamePacket::LevelChunkWithLight(p) => {
                chunks += 1;
                let mut cur = Cursor::new(&p.chunk_data.buffer[..]);
                let ch = azalea_world::chunk::Chunk::read_with_dimension_height(Default::default(), &mut cur, 384, -64, &p.chunk_data.heightmaps)
                    .map_err(|e| format!("чанк {} {} не разобрался: {e}", p.x, p.z))?;
                if (cur.position() as usize) != p.chunk_data.buffer.len() {
                    return Err(format!("чанк {} {}: лишние байты {} из {}", p.x, p.z, p.chunk_data.buffer.len() - cur.position() as usize, p.chunk_data.buffer.len()).into());
                }
                // в каждом чанке: y=0 — коренная порода (плоский мир SAO или перенесённый куб над ним), считаем виды блоков
                let at = |y| ch.get_block_state(&ChunkBlockPos { x: 3, y, z: 5 }, -64).map(u32::from);
                if at(0) == Some(88) {
                    bedrock += 1;
                }
                for y in -64..320 {
                    for x in 0..16u8 {
                        if let Some(s) = ch.get_block_state(&ChunkBlockPos { x, y, z: 7 }, -64) {
                            kinds.insert(u32::from(s));
                        }
                    }
                }
                checked = true;
            }
            ClientboundGamePacket::ChunkBatchFinished(p) => {
                println!("чанков {chunks} (пачка {})", p.batch_size);
                conn.write(Default::default(), ServerboundChunkBatchReceived { desired_chunks_per_tick: 20.0 }).await?;
            }
            ClientboundGamePacket::PlayerPosition(p) => {
                println!("позиция {:?}", p.change.pos);
                conn.write(Default::default(), ServerboundAcceptTeleportation { id: p.id, position: p.change.pos, direction: p.change.look_direction }).await?;
                let mut at = p.change.pos;
                for _ in 0..5 {
                    at.x += 0.2;
                    conn.write(Default::default(), ServerboundMovePlayerPos { pos: at, flags: MoveFlags { on_ground: true, horizontal_collision: false } }).await?;
                }
                pos = Some(at);
                conn.write(
                    Default::default(),
                    ServerboundChat { message: "привет из бота".into(), timestamp: 0, salt: 0, signature: None, last_seen_messages: Default::default() },
                )
                .await?;
                said = true;
            }
            ClientboundGamePacket::KeepAlive(p) => conn.write(Default::default(), ServerboundKeepAlive { id: p.id }).await?,
            ClientboundGamePacket::SystemChat(p) => {
                let t = p.content.to_string();
                println!("чат: {t}");
                if said && t.contains("привет из бота") {
                    if !checked {
                        return Err("чанков не пришло".into());
                    }
                    if bedrock * 10 < chunks * 9 {
                        return Err(format!("коренная порода на y=0 только в {bedrock} чанках из {chunks}").into());
                    }
                    println!("итог: чанков {chunks} (порода на y=0 в {bedrock}), видов блоков в срезах {}, ходьба до {:?}, чат вернулся", kinds.len(), pos.unwrap());
                    // BOT_SEE=<ник>: подождать (до 8 с), пока появится и подвигается другой игрок
                    let Ok(other) = std::env::var("BOT_SEE") else { return Ok(()) };
                    return see(&mut conn, &other, vanilla).await;
                }
            }
            _ => {}
        }
    }
}
