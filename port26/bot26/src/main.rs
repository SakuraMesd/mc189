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

/// куда перенёс сервер (пакет Transfer) и входить ли как «перенос»
static TRANSFER: std::sync::Mutex<Option<String>> = std::sync::Mutex::new(None);
static INTENT_TRANSFER: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

#[tokio::main]
async fn main() {
    let args: Vec<String> = std::env::args().collect();
    // bot26 --mods-fixture <папка> [v2] — папка client-mods26 для проверки (check26.sh): ВРЕМЕННЫЙ ключ, не ключ обновлений
    if args.get(1).map(String::as_str) == Some("--mods-fixture") {
        return mods_fixture(args.get(2).expect("bot26 --mods-fixture <папка> [v2]"), args.get(3).is_some_and(|v| v == "v2"));
    }
    let addr = args.get(1).cloned().unwrap_or_else(|| "127.0.0.1:25699".into());
    let name = args.get(2).cloned().unwrap_or_else(|| "BotA".into());
    // общий срок: 30 с + сколько бот должен простоять (BOT_STAY)
    let limit = 30 + std::env::var("BOT_STAY").ok().and_then(|s| s.parse::<u64>().ok()).unwrap_or(0);
    let r = tokio::time::timeout(Duration::from_secs(limit), run(&addr, &name)).await;
    // сервер перенёс (пакет Transfer): войти на новый адрес как «перенос», без прежних заданий.
    // BOT_GO_NEXT="hub": на новом сервере — снова переход (цепочка SAO → «Хамелеон» → /hub)
    let mut moved = TRANSFER.lock().unwrap().take();
    if let (Ok(Ok(())), Some(_)) = (&r, &moved) {
        let mut hops = 0;
        while let Some(to) = moved.take() {
            hops += 1;
            println!("перенос {hops} → {to}: вхожу заново");
            INTENT_TRANSFER.store(true, std::sync::atomic::Ordering::Relaxed);
            for k in ["BOT_CMD", "BOT_STAY", "BOT_MODE", "BOT_HUNT", "BOT_GO"] {
                unsafe { std::env::remove_var(k) };
            }
            if let Ok(next) = std::env::var("BOT_GO_NEXT") {
                unsafe {
                    std::env::remove_var("BOT_GO_NEXT");
                    std::env::set_var("BOT_GO", next);
                    std::env::set_var("BOT_STAY", "5");
                }
            }
            match tokio::time::timeout(Duration::from_secs(30), run(&to, &name)).await {
                Ok(Ok(())) => {}
                Ok(Err(e)) => fail(format!("после переноса {hops}: {e}")),
                Err(_) => fail(format!("после переноса {hops} не уложился в 30 с")),
            }
            moved = TRANSFER.lock().unwrap().take();
        }
        println!("ГОТОВО: всё прошло (после переноса, переходов {hops})");
        return;
    }
    match r {
        Ok(Ok(())) => println!("ГОТОВО: всё прошло"),
        Ok(Err(e)) => fail(e.to_string()),
        Err(_) => fail(format!("не уложился в {limit} с")),
    }
}

async fn minigames(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    vanilla: &azalea_registry::holder::Registries,
) -> Result<(), Err> {
    use azalea_protocol::packets::game::{s_chat_command::ServerboundChatCommand, s_custom_payload::ServerboundCustomPayload};
    for cmd in ["slova", "snake"] {
        let id = format!("honoka_{cmd}_lobby");
        conn.write(Default::default(), ServerboundChatCommand { command: cmd.into() }).await?;
        let play = if cmd == "snake" { ("toggle", "Игра окончена") } else { ("hint", "Ввод") };
        for (action, expected) in [("", "Начать игру"), ("start", if cmd == "snake" {"Старт"} else {"Подсказка"}), play, ("tab_stats", "Сыграно"), ("tab_top", "Неделя"), ("close", "")] {
            if !action.is_empty() {
                conn.write(Default::default(), ServerboundCustomPayload {
                    identifier: "honoka:minic".parse()?, data: format!("{id} {action}").into_bytes().into()
                }).await?;
            }
            if action == "close" { break }
            let end = tokio::time::Instant::now() + Duration::from_secs(8);
            loop {
                let packet = tokio::time::timeout_at(end, conn.read(vanilla.into())).await
                    .map_err(|_|format!("/{cmd} {action}: нет окна «{expected}»"))??;
                if let ClientboundGamePacket::CustomPayload(c) = packet {
                    if c.identifier.to_string() != "honoka:canvas" || c.data.first()!=Some(&1) {continue}
                    let menu: serde_json::Value = serde_json::from_slice(&c.data[1..])?;
                    if menu["id"] == id && menu["els"].as_array().is_some_and(|els| els.iter().any(|e| e["text"].as_str().is_some_and(|t| t.contains(expected)))) {
                        println!("/{cmd} {action} → {expected}");
                        break;
                    }
                }
            }
        }
    }
    Ok(())
}

async fn command(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    cmd: &str,
    want: &str,
    vanilla: &azalea_registry::holder::Registries,
) -> Result<(), Err> {
    conn.write(Default::default(), azalea_protocol::packets::game::s_chat_command::ServerboundChatCommand { command: cmd.into() }).await?;
    let end = tokio::time::Instant::now() + Duration::from_secs(5);
    loop {
        let p = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(p) => p?,
            Err(_) => return Err(format!("/{cmd}: не пришло «{want}»").into()),
        };
        match p {
            ClientboundGamePacket::SystemChat(c) => {
                let t = c.content.to_string();
                if t.contains(want) {
                    println!("/{cmd} → {t}");
                    return Ok(());
                }
            }
            // ответы модулей своим каналом до сообщения (/rg show → honoka:regions op map): кусок 0 из N — JSON с 3-го байта
            ClientboundGamePacket::CustomPayload(c) if c.identifier.to_string() == "honoka:regions" && c.data.len() > 2 => {
                println!("/{cmd}: канал honoka:regions кусок {}/{}: {}", c.data[0], c.data[1], String::from_utf8_lossy(&c.data[2..c.data.len().min(300)]));
            }
            _ => {}
        }
    }
}

async fn menu(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    cmd: &str,
    vanilla: &azalea_registry::holder::Registries,
) -> Result<(), Err> {
    conn.write(Default::default(), azalea_protocol::packets::game::s_chat_command::ServerboundChatCommand { command: cmd.into() }).await?;
    let end = tokio::time::Instant::now() + Duration::from_secs(6);
    let mut title = None;
    loop {
        let p = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(p) => p?,
            Err(_) => return Err(format!("/{cmd}: меню не открылось (заголовок {title:?})").into()),
        };
        match p {
            ClientboundGamePacket::OpenScreen(o) => title = Some(o.title.to_string()),
            ClientboundGamePacket::ContainerSetContent(c) if title.is_some() => {
                let full = c.items.iter().filter(|i| !i.is_empty()).count();
                println!("/{cmd} → меню «{}», ячеек {}, заполнено {full}", title.unwrap(), c.items.len());
                return if full > 0 { Ok(()) } else { Err("меню пустое".into()) };
            }
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            _ => {}
        }
    }
}

async fn go_world(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    spec: &str,
    vanilla: &azalea_registry::holder::Registries,
) -> Result<(), Err> {
    conn.write(Default::default(), azalea_protocol::packets::game::s_chat_command::ServerboundChatCommand { command: format!("goworld {spec}") }).await?;
    let end = tokio::time::Instant::now() + Duration::from_secs(15);
    let (mut dim, mut chunks, mut kinds, mut soon) = (None, 0, std::collections::HashSet::new(), false);
    loop {
        let p = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(p) => p?,
            Err(_) => return Err(format!("мир: измерение {dim:?}, чанков {chunks}").into()),
        };
        match p {
            // плавная смена мира: honoka:tpsoon — до возрождения (загрузчик снимет кадр)
            ClientboundGamePacket::CustomPayload(c) if c.identifier.to_string() == "honoka:tpsoon" && dim.is_none() => soon = true,
            ClientboundGamePacket::Respawn(r) => {
                if !soon {
                    return Err("смена мира без honoka:tpsoon".into());
                }
                dim = Some(r.common.dimension.to_string())
            }
            ClientboundGamePacket::LevelChunkWithLight(c) if dim.is_some() => {
                chunks += 1;
                let mut cur = Cursor::new(&c.chunk_data.buffer[..]);
                let ch = azalea_world::chunk::Chunk::read_with_dimension_height(Default::default(), &mut cur, 384, -64, &c.chunk_data.heightmaps).map_err(|e| format!("чанк: {e}"))?;
                for y in -64..320 {
                    for x in 0..16u8 {
                        if let Some(s) = ch.get_block_state(&ChunkBlockPos { x, y, z: 8 }, -64) {
                            kinds.insert(u32::from(s));
                        }
                    }
                }
            }
            ClientboundGamePacket::ChunkBatchFinished(_) if dim.is_some() => {
                conn.write(Default::default(), ServerboundChunkBatchReceived { desired_chunks_per_tick: 20.0 }).await?;
                println!("мир: {} (после honoka:tpsoon), чанков {chunks}, видов блоков в срезах {}", dim.unwrap(), kinds.len());
                return if kinds.len() > 5 { Ok(()) } else { Err("в новом мире пусто".into()) };
            }
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            _ => {}
        }
    }
}

async fn fall(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    at: Vec3,
    vanilla: &azalea_registry::holder::Registries,
) -> Result<(), Err> {
    use azalea_protocol::packets::game::s_client_command::{Action, ServerboundClientCommand};
    let step = |y: f64, ground: bool| ServerboundMovePlayerPos { pos: Vec3::new(at.x, y, at.z), flags: MoveFlags { on_ground: ground, horizontal_collision: false } };
    conn.write(Default::default(), step(at.y + 10.0, false)).await?;
    conn.write(Default::default(), step(at.y, true)).await?;
    let (mut hurt, mut died, mut back) = (None, false, false);
    let end = tokio::time::Instant::now() + Duration::from_secs(10);
    loop {
        let p = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(p) => p?,
            Err(_) => return Err(format!("падение: урон {hurt:?}, смерть {died}, возрождение {back}").into()),
        };
        match p {
            ClientboundGamePacket::SetHealth(h) if hurt.is_none() && h.health < 20.0 => {
                hurt = Some(h.health);
                println!("падение с 10: здоровье {}", h.health);
                conn.write(Default::default(), step(at.y + 100.0, false)).await?;
                conn.write(Default::default(), step(at.y, true)).await?;
            }
            ClientboundGamePacket::PlayerCombatKill(k) => {
                died = true;
                println!("смерть: {}", k.message);
                conn.write(Default::default(), ServerboundClientCommand { action: Action::PerformRespawn }).await?;
            }
            ClientboundGamePacket::Respawn(_) if died => back = true,
            ClientboundGamePacket::SetHealth(h) if back && h.health >= 20.0 => {
                println!("возрождение: здоровье {}", h.health);
                return Ok(());
            }
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            _ => {}
        }
    }
}

async fn drop_pick(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    at: Vec3,
    vanilla: &azalea_registry::holder::Registries,
) -> Result<(), Err> {
    use azalea_core::{direction::Direction, position::BlockPos};
    use azalea_protocol::packets::game::s_player_action::{Action, ServerboundPlayerAction};
    let b = BlockPos::new(at.x.floor() as i32 + 2, at.y.floor() as i32 - 1, at.z.floor() as i32);
    for (a, seq) in [(Action::StartDestroyBlock, 20), (Action::StopDestroyBlock, 21)] {
        conn.write(Default::default(), ServerboundPlayerAction { action: a, pos: b, direction: Direction::Up, seq }).await?;
    }
    let (mut item, mut took) = (None, false);
    let mut slot: Option<String> = None;
    let end = tokio::time::Instant::now() + Duration::from_secs(8);
    loop {
        let p = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(p) => p?,
            Err(_) => return Err(format!("выпадение: предмет {item:?}, подобран {took}, ячейка {slot:?}").into()),
        };
        if took && slot.is_some() {
            println!("подобрано: {}", slot.unwrap());
            return Ok(());
        }
        match p {
            ClientboundGamePacket::AddEntity(a) if format!("{:?}", a.entity_type) == "Item" => {
                item = Some(a.id);
                println!("выпало у {:?}", a.position);
                // подойти через полсекунды
                tokio::time::sleep(Duration::from_millis(600)).await;
                conn.write(Default::default(), ServerboundMovePlayerPos { pos: Vec3::new(b.x as f64 + 0.5, at.y, b.z as f64 + 0.5), flags: MoveFlags { on_ground: true, horizontal_collision: false } }).await?;
            }
            ClientboundGamePacket::TakeItemEntity(t) if Some(t.item_id as i32) == item.map(|i| i.0) => took = true,
            ClientboundGamePacket::ContainerSetSlot(c) if item.is_some() && c.container_id == 0 && !c.item_stack.is_empty() => {
                slot = Some(format!("ячейка {} — {} ×{}", c.slot, c.item_stack.kind(), c.item_stack.count()));
            }
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            _ => {}
        }
    }
}

/// F (PlayerAction 6, SwapItemWithOffhand). `lock`: в руке закреплённый компас lobbyitems — сервер отказывает и
/// пересылает окно (ячейка 36 на месте, 45 пусто). `put` (творческий): положить 5 камней в хотбар 0 и нажать F —
/// камни во второй руке (45), хотбар 0 пуст; после выхода профиль сохраняет вторую руку (проверка — `check` при входе).
async fn offhand(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    vanilla: &azalea_registry::holder::Registries,
    mode: &str,
) -> Result<(), Err> {
    use azalea_core::{direction::Direction, position::BlockPos};
    use azalea_protocol::packets::game::{
        s_player_action::{Action, ServerboundPlayerAction},
        s_set_creative_mode_slot::{ServerboundSetCreativeModeSlot, UntrustedItemStack},
    };
    if mode == "put" {
        let st = azalea_registry::item::ItemStackData { kind: azalea_registry::builtin::ItemKind::Stone, count: 5, component_patch: Default::default() };
        conn.write(Default::default(), ServerboundSetCreativeModeSlot { slot_num: 36, item_stack: UntrustedItemStack::Present(st) }).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
    }
    conn.write(Default::default(), ServerboundPlayerAction { action: Action::SwapItemWithOffhand, pos: BlockPos::new(0, 0, 0), direction: Direction::Down, seq: 0 }).await?;
    let (mut s36, mut s45): (Option<String>, Option<String>) = (None, None);
    let end = tokio::time::Instant::now() + Duration::from_secs(5);
    loop {
        let p = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(p) => p?,
            Err(_) => return Err(format!("вторая рука ({mode}): ответа нет — 36 {s36:?}, 45 {s45:?}").into()),
        };
        let show = |st: &azalea_inventory::ItemStack| if st.is_empty() { "пусто".to_string() } else { format!("{} ×{}", st.kind(), st.count()) };
        match p {
            ClientboundGamePacket::ContainerSetContent(c) if c.container_id == 0 && c.items.len() > 45 => {
                s36 = Some(show(&c.items[36]));
                s45 = Some(show(&c.items[45]));
            }
            ClientboundGamePacket::ContainerSetSlot(c) if c.container_id == 0 && (c.slot == 36 || c.slot == 45) => {
                *(if c.slot == 36 { &mut s36 } else { &mut s45 }) = Some(show(&c.item_stack));
            }
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            _ => {}
        }
        let (Some(a), Some(b)) = (&s36, &s45) else { continue };
        let ok = match mode {
            "lock" => a != "пусто" && b == "пусто",
            _ => a == "пусто" && b.contains("stone") && b.contains("×5"),
        };
        if !ok {
            return Err(format!("вторая рука ({mode}): 36 {a}, 45 {b}").into());
        }
        println!("вторая рука ({mode}): хотбар 0 — {a}, вторая рука — {b}{}", if mode == "lock" { " (F на закреплённом: хотбар возвращён)" } else { "" });
        // выйти не сразу: сервер успеет записать
        tokio::time::sleep(Duration::from_millis(300)).await;
        return Ok(());
    }
}

async fn editor(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    at: Vec3,
    vanilla: &azalea_registry::holder::Registries,
) -> Result<(), Err> {
    use std::io::Write;
    let ed = |b: Vec<u8>| azalea_protocol::packets::game::s_custom_payload::ServerboundCustomPayload { identifier: "honoka:ed".parse().unwrap(), data: b.into() };
    conn.write(Default::default(), ed(vec![0])).await?;
    // правка: три блока стекла в ряд на высоте ног +2
    let (bx, by, bz) = (at.x.floor() as i32 + 3, at.y.floor() as i32 + 2, at.z.floor() as i32);
    let mut body = Vec::new();
    let s = |b: &mut Vec<u8>, t: &str| {
        b.push(t.len() as u8);
        b.extend_from_slice(t.as_bytes());
    };
    s(&mut body, "проба");
    body.extend_from_slice(&1i32.to_be_bytes());
    body.extend_from_slice(&(-26i32).to_be_bytes());
    body.extend_from_slice(&1i32.to_be_bytes());
    s(&mut body, "minecraft:glass");
    let big = std::env::var("BOT_ED").is_ok_and(|v| v == "big");
    if big {
        // 4×4 секции у ног на высоте 16..31: 64×16×64 = 65 536 блоков
        let (sx, sz) = ((at.x.floor() as i32 >> 4) + 1, at.z.floor() as i32 >> 4);
        body.extend_from_slice(&16i32.to_be_bytes());
        for dx in 0..4 {
            for dz in 0..4 {
                for v in [sx + dx, 1, sz + dz] {
                    body.extend_from_slice(&v.to_be_bytes());
                }
                body.extend_from_slice(&4096u16.to_be_bytes());
                for i in 0..4096u16 {
                    body.extend_from_slice(&i.to_be_bytes());
                    body.extend_from_slice(&0u16.to_be_bytes());
                }
            }
        }
    } else {
    body.extend_from_slice(&1i32.to_be_bytes());
    for v in [bx >> 4, by >> 4, bz >> 4] {
        body.extend_from_slice(&v.to_be_bytes());
    }
    body.extend_from_slice(&3u16.to_be_bytes());
    for k in 0..3 {
        let x = bx + k;
        let i = (((by & 15) << 8) | ((bz & 15) << 4) | (x & 15)) as u16;
        body.extend_from_slice(&i.to_be_bytes());
        body.extend_from_slice(&0u16.to_be_bytes());
    }
    }
    let mut z = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::default());
    z.write_all(&body)?;
    let zb = z.finish()?;
    let parts: Vec<Vec<u8>> = zb.chunks(30_000).enumerate().map(|(i, c)| {
        let mut m = vec![1u8];
        m.extend_from_slice(&5i32.to_be_bytes());
        m.extend_from_slice(&(i as u16).to_be_bytes());
        m.extend_from_slice(&(zb.len().div_ceil(30_000) as u16).to_be_bytes());
        m.extend_from_slice(c);
        m
    }).collect();
    let mut sent_at = tokio::time::Instant::now();
    let mut chunks_after = 0;
    let (mut can, mut placed, mut undone, mut asked_undo) = (None, 0, 0, false);
    let end = tokio::time::Instant::now() + Duration::from_secs(8);
    loop {
        let p = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(p) => p?,
            Err(_) => return Err(format!("редактор: can {can:?}, поставлено {placed}, отменено {undone}").into()),
        };
        match p {
            ClientboundGamePacket::CustomPayload(c) if c.identifier.to_string() == "honoka:ed" => {
                let (op, b) = (c.data[0], &c.data[1..]);
                match op {
                    0 => {
                        let j: serde_json::Value = serde_json::from_slice(b)?;
                        println!("редактор: привет {j}");
                        can = j["can"].as_bool();
                        if can != Some(true) {
                            return Err("редактор: нет права edit".into());
                        }
                        sent_at = tokio::time::Instant::now();
                        for m in &parts {
                            conn.write(Default::default(), ed(m.clone())).await?;
                        }
                    }
                    1 => {
                        println!("редактор: ответ на правку — блоков {}, «{}» за {} мс", u32::from_be_bytes([b[4], b[5], b[6], b[7]]), String::from_utf8_lossy(&b[8..]), sent_at.elapsed().as_millis());
                        if big && !asked_undo {
                            asked_undo = true;
                            sent_at = tokio::time::Instant::now();
                            conn.write(Default::default(), ed(vec![2, 1])).await?;
                        } else if big {
                            println!("редактор: отмена за {} мс", sent_at.elapsed().as_millis());
                        }
                    }
                    2 => {
                        println!("редактор: история {}", String::from_utf8_lossy(b));
                        if big && asked_undo && String::from_utf8_lossy(b).contains("\"redo\":[[") {
                            println!("редактор: отмена готова за {} мс, колонок пришло {chunks_after}", sent_at.elapsed().as_millis());
                            return if chunks_after >= 16 { Ok(()) } else { Err("колонки после большой правки не пришли".into()) };
                        }
                    }
                    6 => println!("редактор: сообщение {}", String::from_utf8_lossy(&b[1..])),
                    _ => {}
                }
            }
            ClientboundGamePacket::LevelChunkWithLight(_) => chunks_after += 1,
            ClientboundGamePacket::BlockUpdate(u) if u.pos.y == by && (bx..bx + 3).contains(&u.pos.x) && u.pos.z == bz => {
                if !asked_undo {
                    placed += 1;
                    if placed == 3 {
                        println!("редактор: 3 блока стекла поставлены");
                        asked_undo = true;
                        conn.write(Default::default(), ed(vec![2, 1])).await?;
                    }
                } else {
                    undone += 1;
                    if undone == 3 {
                        println!("редактор: отмена — блоки вернулись ({:?})", u.block_state);
                        return Ok(());
                    }
                }
            }
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            _ => {}
        }
    }
}

async fn npc_models(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    vanilla: &azalea_registry::holder::Registries,
    want: usize,
    defs: &std::collections::BTreeSet<String>,
    binds: &[(i32, String)],
) -> Result<(), Err> {
    use azalea_protocol::packets::game::s_custom_payload::ServerboundCustomPayload;
    use azalea_protocol::packets::game::s_interact::{InteractionHand, ServerboundInteract};
    println!("модели НПС: DEF {} разных, BIND {}", defs.len(), binds.len());
    if binds.len() < want || binds.iter().any(|(_, s)| !defs.contains(s)) {
        return Err(format!("модели НПС: BIND {} из {want} или без DEF", binds.len()).into());
    }
    let mut asked: Vec<String> = defs.iter().cloned().collect();
    for sha in &asked {
        let mut b = vec![1u8, sha.len() as u8];
        b.extend_from_slice(sha.as_bytes());
        conn.write(Default::default(), ServerboundCustomPayload { identifier: "honoka:modelc".parse().unwrap(), data: b.into() }).await?;
    }
    for (eid, _) in binds {
        conn.write(Default::default(), ServerboundInteract { entity_id: azalea_core::entity_id::MinecraftEntityId(*eid), hand: InteractionHand::MainHand, location: Default::default(), using_secondary_action: false }).await?;
    }
    let mut played = None;
    let end = tokio::time::Instant::now() + Duration::from_secs(8);
    while !asked.is_empty() || played.is_none() {
        let pk = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(pk) => pk?,
            Err(_) => return Err(format!("модели НПС: не пришли DATA {} шт. или op 5 ({played:?})", asked.len()).into()),
        };
        match pk {
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            ClientboundGamePacket::CustomPayload(c) if c.identifier.to_string() == "honoka:model" && !c.data.is_empty() => match c.data[0] {
                2 => {
                    let n = c.data[1] as usize;
                    let sha = String::from_utf8_lossy(&c.data[2..2 + n]).to_string();
                    let mut json = Vec::new();
                    std::io::Read::read_to_end(&mut flate2::read::ZlibDecoder::new(&c.data[2 + n..]), &mut json)?;
                    let got: String = sha2_hex(&json);
                    if got != sha {
                        return Err(format!("оснастка {sha}: хэш {got}").into());
                    }
                    println!("оснастка {}: {} КБ JSON", &sha[..12], json.len() / 1024);
                    asked.retain(|s| *s != sha);
                }
                5 => {
                    let eid = i32::from_be_bytes([c.data[1], c.data[2], c.data[3], c.data[4]]);
                    let anim = String::from_utf8_lossy(&c.data[6..]).to_string();
                    println!("op 5 PLAY: НПС {eid}, анимация {anim}");
                    played = Some((eid, anim));
                }
                _ => {}
            },
            _ => {}
        }
    }
    Ok(())
}

/// Открытый ключ обновлений (upd26 PUBKEY) — им подписаны модули клиента; проверка — BOT_MODS_PUB (временный ключ).
const MODS_PUB: &str = "15579be6886c3dd438413a23baa1b2f1cd37402d30d7434b09a269b76372a8e6";

fn unhex(s: &str) -> Vec<u8> {
    (0..s.len() / 2).filter_map(|i| u8::from_str_radix(s.get(i * 2..i * 2 + 2)?, 16).ok()).collect()
}

fn hexs(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

/// Строка подписи модуля — как ClientMods.trusted.
fn mods_text(id: &str, ver: &str, sha: &str) -> String {
    format!("honoka-mods26\n{id}\n{ver}\n{sha}\n")
}

fn mods_verify(pubhex: &str, id: &str, ver: &str, sha: &str, sig: &str) -> bool {
    use ed25519_dalek::Verifier;
    let (Ok(k), Ok(s)) = (<[u8; 32]>::try_from(unhex(pubhex)), <[u8; 64]>::try_from(unhex(sig))) else { return false };
    let Ok(k) = ed25519_dalek::VerifyingKey::from_bytes(&k) else { return false };
    k.verify(mods_text(id, ver, sha).as_bytes(), &ed25519_dalek::Signature::from_bytes(&s)).is_ok()
}

/// Папка client-mods26 для check26.sh: check.jar (70 КБ — несколько кусков) с верной подписью временным ключом, bad — с чужой;
/// v2 — check 1.0.1 тем же ключом (обновление на ходу). Ключ — рядом с папкой (<папка>.key), открытый — в stdout.
fn mods_fixture(dir: &str, v2: bool) {
    use ed25519_dalek::Signer;
    let kf = format!("{}.key", dir.trim_end_matches(['/', '\\']));
    let seed = |salt: &str| -> [u8; 32] {
        use sha2::Digest;
        sha2::Sha256::digest(format!("{salt}{:?}{}", std::time::SystemTime::now(), std::process::id())).into()
    };
    let key = match std::fs::read_to_string(&kf).ok().and_then(|h| <[u8; 32]>::try_from(unhex(h.trim())).ok()) {
        Some(k) if v2 => k,
        _ => {
            let k = seed("mods");
            std::fs::write(&kf, hexs(&k)).unwrap();
            k
        }
    };
    let sk = ed25519_dalek::SigningKey::from_bytes(&key);
    std::fs::create_dir_all(dir).unwrap();
    let ver = if v2 { "1.0.1" } else { "1.0.0" };
    let jar: Vec<u8> = (0..70000u32).map(|i| (i.wrapping_mul(31) ^ if v2 { 0x55 } else { 0 }) as u8).collect();
    let sha = sha2_hex(&jar);
    std::fs::write(format!("{dir}/check.jar"), &jar).unwrap();
    let sig = hexs(&sk.sign(mods_text("check", ver, &sha).as_bytes()).to_bytes());
    std::fs::write(format!("{dir}/check.json"), format!(r#"{{"id":"check","version":"{ver}","sig":"{sig}"}}"#)).unwrap();
    if !v2 {
        let other = ed25519_dalek::SigningKey::from_bytes(&seed("other"));
        let bad = b"not ours".to_vec();
        let bsig = hexs(&other.sign(mods_text("bad", "1.0.0", &sha2_hex(&bad)).as_bytes()).to_bytes());
        std::fs::write(format!("{dir}/bad.jar"), &bad).unwrap();
        std::fs::write(format!("{dir}/bad.json"), format!(r#"{{"id":"bad","version":"1.0.0","sig":"{bsig}"}}"#)).unwrap();
    }
    println!("{}", hexs(sk.verifying_key().as_bytes()));
}

/// Модули клиента (W2-mods), как loader26 ClientMods: «умею» → список; подпись каждого; верные — скачать кусками и сверить sha.
/// how=again — после этого ждать (до 12 с) новый список (файлы на сервере заменили).
async fn mods(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    vanilla: &azalea_registry::holder::Registries,
    how: &str,
) -> Result<(), Err> {
    use azalea_protocol::packets::game::s_custom_payload::ServerboundCustomPayload;
    let pubhex = std::env::var("BOT_MODS_PUB").unwrap_or_else(|_| MODS_PUB.into());
    let modsc = |b: Vec<u8>| ServerboundCustomPayload { identifier: "honoka:modsc".parse().unwrap(), data: b.into() };
    conn.write(Default::default(), modsc(vec![1])).await?;
    let mut first: Option<String> = None;
    let end = tokio::time::Instant::now() + Duration::from_secs(if how == "again" { 20 } else { 8 });
    loop {
        // ждём список (первый или, для again, другой)
        let list = loop {
            let pk = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
                Ok(pk) => pk?,
                Err(_) => return Err(if first.is_some() { "модули: новый список не пришёл".into() } else { "модули: список honoka:mods не пришёл".into() }),
            };
            match pk {
                ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
                ClientboundGamePacket::CustomPayload(c) if c.identifier.to_string() == "honoka:mods" && c.data.first() == Some(&1) => {
                    let l = String::from_utf8_lossy(&c.data[1..]).to_string();
                    if first.as_deref() != Some(l.as_str()) {
                        break l;
                    }
                }
                _ => {}
            }
        };
        let v: serde_json::Value = serde_json::from_str(&list)?;
        let arr = v.as_array().ok_or("модули: список не массив")?;
        println!("модули: список {} шт.{}", arr.len(), if first.is_some() { " — список обновлён на ходу" } else { "" });
        let mut good = 0;
        for m in arr {
            let g = |k: &str| m[k].as_str().unwrap_or("").to_string();
            let (id, ver, sha, sig) = (g("id"), g("version"), g("sha"), g("sig"));
            if !mods_verify(&pubhex, &id, &ver, &sha, &sig) {
                println!("модуль {id} {ver}: подпись НЕВЕРНА — отклонён");
                continue;
            }
            // файл кусками, как ClientMods.ask/piece
            let mut got: Vec<u8> = Vec::new();
            let (mut pieces, mut total) = (0, usize::MAX);
            while got.len() < total {
                let mut q = vec![2u8, 64];
                q.extend_from_slice(sha.as_bytes());
                q.extend_from_slice(&(got.len() as u32).to_be_bytes());
                conn.write(Default::default(), modsc(q)).await?;
                loop {
                    let pk = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
                        Ok(pk) => pk?,
                        Err(_) => return Err(format!("модуль {id}: кусок {} не пришёл", got.len()).into()),
                    };
                    match pk {
                        ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
                        ClientboundGamePacket::CustomPayload(c) if c.identifier.to_string() == "honoka:mods" && c.data.len() > 74 && c.data[0] == 2 && c.data[2..66] == *sha.as_bytes() => {
                            let off = u32::from_be_bytes(c.data[66..70].try_into().unwrap()) as usize;
                            total = u32::from_be_bytes(c.data[70..74].try_into().unwrap()) as usize;
                            if off != got.len() {
                                return Err(format!("модуль {id}: кусок {off}, ждали {}", got.len()).into());
                            }
                            got.extend_from_slice(&c.data[74..]);
                            pieces += 1;
                            break;
                        }
                        _ => {}
                    }
                }
            }
            if sha2_hex(&got) != sha {
                return Err(format!("модуль {id}: sha файла не сходится").into());
            }
            println!("модуль {id} {ver}: подпись верна, файл {} байт кусками {pieces}, sha сходится", got.len());
            good += 1;
        }
        if let Ok(want) = std::env::var("BOT_MODS_WANT") {
            if want.parse::<usize>().ok() != Some(good) {
                return Err(format!("модули: верных {good}, ждали {want}").into());
            }
        }
        if how != "again" || first.is_some() {
            return Ok(());
        }
        println!("модули: жду новый список (файлы на сервере заменят)");
        first = Some(list);
    }
}

/// Свои предметы (W3-items-hands), как loader26 Items: itemshave → honoka:items (или itemsp частями), zlib, хэш по правилу сервера.
async fn items(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    vanilla: &azalea_registry::holder::Registries,
    how: &str,
) -> Result<(), Err> {
    use azalea_protocol::packets::game::s_custom_payload::ServerboundCustomPayload;
    let mut have = vec![0u8; 32];
    if how.len() == 64 {
        for i in 0..32 {
            have[i] = u8::from_str_radix(&how[i * 2..i * 2 + 2], 16)?;
        }
    }
    conn.write(Default::default(), ServerboundCustomPayload { identifier: "honoka:itemshave".parse().unwrap(), data: have.into() }).await?;
    let end = tokio::time::Instant::now() + Duration::from_secs(if how.len() == 64 { 4 } else { 10 });
    let mut parts: Vec<Option<Vec<u8>>> = Vec::new();
    let z = loop {
        let pk = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(pk) => pk?,
            Err(_) if how.len() == 64 => {
                println!("предметы: кэш свежий — пакет не прислан");
                return Ok(());
            }
            Err(_) => return Err("предметы: пакет honoka:items не пришёл".into()),
        };
        match pk {
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            ClientboundGamePacket::CustomPayload(c) if c.identifier.to_string() == "honoka:items" => break c.data.to_vec(),
            ClientboundGamePacket::CustomPayload(c) if c.identifier.to_string() == "honoka:itemsp" && c.data.len() > 4 => {
                let (i, n) = (u16::from_be_bytes([c.data[0], c.data[1]]) as usize, u16::from_be_bytes([c.data[2], c.data[3]]) as usize);
                if parts.len() != n {
                    parts = vec![None; n];
                }
                if i < n {
                    parts[i] = Some(c.data[4..].to_vec());
                }
                if parts.iter().all(Option::is_some) {
                    break parts.iter().flatten().flatten().copied().collect();
                }
            }
            _ => {}
        }
    };
    if how.len() == 64 {
        return Err("предметы: кэш свежий, а пакет прислан".into());
    }
    let mut text = String::new();
    std::io::Read::read_to_string(&mut flate2::read::ZlibDecoder::new(&z[..]), &mut text)?;
    let hash = text.get(9..73).ok_or("предметы: нет хэша")?.to_string();
    let rest = text.strip_prefix(&format!("{{\"hash\":\"{hash}\",")).ok_or("предметы: начало пакета")?;
    if sha2_hex(format!("{{{rest}").as_bytes()) != hash {
        return Err("предметы: хэш не сходится".into());
    }
    let v: serde_json::Value = serde_json::from_str(&text)?;
    let items = v["items"].as_array().ok_or("предметы: нет items")?;
    let meshes = items.iter().filter(|i| i["mesh"]["quads"].as_array().is_some_and(|q| !q.is_empty())).count();
    println!("предметы: пакет {} байт, {} предметов, сеток {meshes}, текстур {}, хэш {hash} сходится", z.len(), items.len(), v["textures"].as_object().map_or(0, |t| t.len()));
    let Ok(key) = std::env::var("BOT_ITEMS_GIVE") else { return Ok(()) };
    let id = items.iter().find(|i| i["key"] == key.as_str()).and_then(|i| i["id"].as_i64()).ok_or("предметы: нет такого ключа")?;
    conn.write(Default::default(), azalea_protocol::packets::game::s_chat_command::ServerboundChatCommand { command: format!("item give {key}") }).await?;
    let want = format!("honoka:item_{id}");
    let end = tokio::time::Instant::now() + Duration::from_secs(6);
    loop {
        let pk = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(pk) => pk?,
            Err(_) => return Err(format!("предметы: {want} в ячейку не пришёл").into()),
        };
        match pk {
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            ClientboundGamePacket::SystemChat(c) => println!("чат: {}", c.content),
            ClientboundGamePacket::ContainerSetSlot(s) => {
                use azalea_registry::item::components::{CustomData, ItemModel, ItemName, MaxDamage};
                let Some(d) = s.item_stack.as_present() else { continue };
                if d.component_patch.get::<ItemModel>().map(|m| m.resource_location.to_string()) != Some(want.clone()) {
                    continue;
                }
                let name = d.component_patch.get::<ItemName>().map(|n| n.name.to_string()).unwrap_or_default();
                let dmax = d.component_patch.get::<MaxDamage>().map_or(0, |m| m.amount);
                let mc = d.component_patch.get::<CustomData>().and_then(|c| c.0.compound("mc189").map(|m| (m.int("id"), m.byte("r"))));
                println!("предметы: ячейка {} — {} ×{}, модель {want}, имя «{name}», прочность {dmax}, mc189 {mc:?}", s.slot, d.kind, d.count);
                return Ok(());
            }
            _ => {}
        }
    }
}

/// Вещи стоек с fit: (eid, ячейка, строка «hoka» из custom_data) — как их получит loader26 Stands.
fn fits_of(e: &azalea_protocol::packets::game::c_set_equipment::ClientboundSetEquipment) -> Vec<(i32, String, String)> {
    use azalea_registry::item::components::CustomData;
    e.slots
        .slots
        .iter()
        .filter_map(|(slot, it)| {
            let f = it.as_present()?.component_patch.get::<CustomData>()?.0.string("hoka")?.to_str().into_owned();
            Some((e.entity_id.0, format!("{slot:?}"), f))
        })
        .collect()
}

/// BOT_STANDS: стойки пришли с fit; мало — ещё 5 с ждать SetEquipment. Каждый fit — 7 или 10 чисел.
async fn stands_fit(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    vanilla: &azalea_registry::holder::Registries,
    want: usize,
    mut got: Vec<(i32, String, String)>,
) -> Result<(), Err> {
    let end = tokio::time::Instant::now() + Duration::from_secs(5);
    while got.len() < want {
        match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(pk) => match pk? {
                ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
                ClientboundGamePacket::SetEquipment(e) => got.extend(fits_of(&e)),
                _ => {}
            },
            Err(_) => break,
        }
    }
    for (eid, slot, f) in &got {
        let n = f.split(' ').filter(|x| x.parse::<f32>().is_ok_and(f32::is_finite)).count();
        if n != f.split(' ').count() || !(n == 7 || n == 10) {
            return Err(format!("стойка {eid} {slot}: fit «{f}» — не 7/10 чисел").into());
        }
        println!("стойка {eid}: {slot} fit «{f}»");
    }
    if got.len() < want {
        return Err(format!("стойки: вещей с fit {} из {want}", got.len()).into());
    }
    println!("стойки: вещей с fit {} (ждали ≥ {want})", got.len());
    Ok(())
}

/// SHA-256 строкой — тем же, чем loader26 сверяет оснастку.
fn sha2_hex(d: &[u8]) -> String {
    use sha2::Digest;
    sha2::Sha256::digest(d).iter().map(|b| format!("{b:02x}")).collect()
}

async fn stay(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    vanilla: &azalea_registry::holder::Registries,
    secs: u64,
) -> Result<(), Err> {
    let end = tokio::time::Instant::now() + Duration::from_secs(secs);
    let me = std::env::args().nth(2).unwrap_or_default();
    // BOT_HUNT=1: охотник в фазе охоты подходит к каждому игроку рядом и бьёт его (3 раза)
    let hunt = std::env::var("BOT_HUNT").is_ok();
    // BOT_GO="cham": сразу /server cham — ждём пакет Transfer
    if let Ok(id) = std::env::var("BOT_GO") {
        conn.write(Default::default(), azalea_protocol::packets::game::s_chat_command::ServerboundChatCommand { command: if id == "hub" { "hub".into() } else { format!("server {id}") } }).await?;
    }
    let mut others: std::collections::HashMap<i32, Vec3> = Default::default();
    let mut role = String::new();
    let mut hunted: std::collections::HashSet<i32> = Default::default();
    // BOT_POSE=3: прячущийся встаёт в позу (honoka:posec 22 байта: поза, поворот, точное место x z, стена спереди) —
    // сервер шлёт всем honoka:pose с местом, модуль ставит рамку по позе и росту (set_hitbox)
    let pose: Option<u8> = std::env::var("BOT_POSE").ok().and_then(|v| v.parse().ok());
    let mut posed = false;
    let mut mypos = Vec3::new(0.0, 0.0, 0.0);
    // BOT_PAINT=1: прячущийся красит себя как Paint 1.8.9 — 200 пикселей пачками (honoka:paintc «1 n (пиксель r g b)…»,
    // не чаще 8 пакетов в секунду) и ждёт свой скин honoka:skin от сервера с теми же пикселями
    let paint = std::env::var("BOT_PAINT").is_ok();
    let mut painted: Vec<(u16, [u8; 3])> = Vec::new();
    let mut paint_ok = false;
    loop {
        let p = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(p) => p?,
            Err(_) => break,
        };
        match p {
            ClientboundGamePacket::AddEntity(a) if format!("{:?}", a.entity_type) == "Player" => {
                others.insert(a.id.0, a.position);
            }
            ClientboundGamePacket::TeleportEntity(t) => {
                if let Some(p) = others.get_mut(&t.id.0) {
                    *p = t.change.pos;
                }
            }
            ClientboundGamePacket::RemoveEntities(r) => {
                for e in &r.entity_ids {
                    others.remove(&e.0);
                }
            }
            ClientboundGamePacket::Transfer(t) => {
                println!("[{me}] сервер переносит на {}:{}", t.host, t.port);
                *TRANSFER.lock().unwrap() = Some(format!("{}:{}", t.host, t.port));
                return Ok(());
            }
            ClientboundGamePacket::SetTitleText(t) => println!("[{me}] заголовок: {}", t.text.to_string()),
            ClientboundGamePacket::SetSubtitleText(t) => println!("[{me}] подзаголовок: {}", t.text.to_string()),
            ClientboundGamePacket::SetActionBarText(t) => println!("[{me}] над хотбаром: {}", t.text.to_string()),
            ClientboundGamePacket::SystemChat(c) if !c.overlay => println!("[{me}] чат: {}", c.content.to_string()),
            ClientboundGamePacket::SystemChat(c) => println!("[{me}] над хотбаром: {}", c.content.to_string()),
            ClientboundGamePacket::Respawn(r) => {
                println!("[{me}] мир: {}", r.common.dimension);
                conn.write(Default::default(), ServerboundChunkBatchReceived { desired_chunks_per_tick: 20.0 }).await?;
            }
            ClientboundGamePacket::ChunkBatchFinished(_) => conn.write(Default::default(), ServerboundChunkBatchReceived { desired_chunks_per_tick: 20.0 }).await?,
            ClientboundGamePacket::PlayerPosition(p) => {
                println!("[{me}] позиция {:.1} {:.1} {:.1}", p.change.pos.x, p.change.pos.y, p.change.pos.z);
                mypos = p.change.pos;
                conn.write(Default::default(), ServerboundAcceptTeleportation { id: p.id, position: p.change.pos, direction: p.change.look_direction }).await?;
            }
            ClientboundGamePacket::ContainerSetSlot(c) if c.container_id == 0 && !c.item_stack.is_empty() => println!("[{me}] ячейка {}: {}", c.slot, c.item_stack.kind()),
            ClientboundGamePacket::CustomPayload(c) => {
                let id = c.identifier.to_string();
                if id == "honoka:round" {
                    let j: serde_json::Value = serde_json::from_slice(&c.data).unwrap_or_default();
                    role = j["role"].as_str().unwrap_or("").to_string();
                    println!("[{me}] раунд: {:?}", String::from_utf8_lossy(&c.data));
                    if let Some(k) = pose.filter(|_| !posed && role == "hider" && (j["state"] == "hide" || j["state"] == "hunt")) {
                        posed = true;
                        let mut d = vec![k];
                        d.extend(90f32.to_be_bytes());
                        d.extend(mypos.x.to_be_bytes());
                        d.extend(mypos.z.to_be_bytes());
                        d.push(0);
                        conn.write(Default::default(), azalea_protocol::packets::game::s_custom_payload::ServerboundCustomPayload { identifier: "honoka:posec".parse().unwrap(), data: d.into() }).await?;
                        println!("[{me}] поза {k} в {:.2} {:.2}", mypos.x, mypos.z);
                    }
                    if hunt && role == "hunter" && j["state"] == "hunt" {
                        let targets: Vec<(i32, Vec3)> = others.iter().filter(|(k, _)| !hunted.contains(*k)).map(|(k, v)| (*k, *v)).collect();
                        for (e, at) in targets {
                            hunted.insert(e);
                            conn.write(Default::default(), ServerboundMovePlayerPos { pos: Vec3::new(at.x + 1.5, at.y, at.z), flags: MoveFlags { on_ground: true, horizontal_collision: false } }).await?;
                            // сначала удар в воздух (Punch), глядя на ноги цели: лежащего ловит луч по своей рамке
                            let pitch = (1.62f64 - 0.05).atan2(1.5).to_degrees() as f32;
                            conn.write(Default::default(), azalea_protocol::packets::game::s_move_player_rot::ServerboundMovePlayerRot { look_direction: azalea_entity::LookDirection::new(90.0, pitch), flags: MoveFlags { on_ground: true, horizontal_collision: false } }).await?;
                            conn.write(Default::default(), azalea_protocol::packets::game::s_punch::ServerboundPunch).await?;
                            tokio::time::sleep(Duration::from_millis(300)).await;
                            for _ in 0..3 {
                                conn.write(Default::default(), azalea_protocol::packets::game::s_attack::ServerboundAttack { entity_id: azalea_core::entity_id::MinecraftEntityId(e) }).await?;
                                tokio::time::sleep(Duration::from_millis(300)).await;
                            }
                            println!("[{me}] ударил игрока {e} ×3");
                        }
                    }
                } else if id == "honoka:paint" && paint && painted.is_empty() && String::from_utf8_lossy(&c.data).contains("\"open\"") {
                    painted = paint_mask().into_iter().take(200).enumerate().map(|(k, i)| (i, [0x20 + k as u8, 0x60, 0xa0 - (k as u8 / 2)])).collect();
                    let mut sent = 0;
                    for part in painted.chunks(25) {
                        let mut d = vec![1u8];
                        d.extend((part.len() as u16).to_be_bytes());
                        for (i, rgb) in part {
                            d.extend(i.to_be_bytes());
                            d.extend(rgb);
                        }
                        conn.write(Default::default(), azalea_protocol::packets::game::s_custom_payload::ServerboundCustomPayload { identifier: "honoka:paintc".parse().unwrap(), data: d.into() }).await?;
                        sent += 1;
                        tokio::time::sleep(Duration::from_millis(130)).await; // 8 пакетов в секунду, как Paint.flush
                    }
                    println!("[{me}] раскраска: {} пикселей в {sent} пакетах", painted.len());
                } else if id == "honoka:skin" && !painted.is_empty() && !paint_ok {
                    // тело: u16 длина + имя, u8 тонкие руки, PNG 64×64
                    let d = &c.data[..];
                    let n = d.get(..2).map_or(0, |b| u16::from_be_bytes([b[0], b[1]]) as usize);
                    if d.get(2..2 + n) == Some(me.as_bytes()) {
                        if let Some(rgba) = d.get(3 + n..).and_then(png_rgba) {
                            let same = painted.iter().filter(|(i, rgb)| rgba.get(*i as usize * 4..*i as usize * 4 + 3) == Some(&rgb[..])).count();
                            println!("[{me}] раскраска: сервер разослал {same} из {} пикселей", painted.len());
                            paint_ok = same == painted.len();
                        }
                    }
                } else if matches!(id.as_str(), "honoka:transfer" | "honoka:switchno" | "honoka:toast" | "honoka:tpsoon" | "honoka:pose") {
                    println!("[{me}] канал {id}: {}", String::from_utf8_lossy(&c.data));
                } else if id != "honoka:panel" && id != "honoka:npcbox" {
                    println!("[{me}] канал {id} ({} байт)", c.data.len());
                }
            }
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            _ => {}
        }
    }
    Ok(())
}

/// Места скина, которые красит «Хамелеон» (modules/chameleon paint.rs white: внутренний слой тела, без второго слоя).
fn paint_mask() -> Vec<u16> {
    let mut m = vec![false; 4096];
    for (u, v, w, h, d) in [(0, 0, 8, 8, 8), (16, 16, 8, 12, 4), (40, 16, 4, 12, 4), (0, 16, 4, 12, 4), (16, 48, 4, 12, 4), (32, 48, 4, 12, 4)] {
        for (fu, fv, fw, fh) in [(u + d, v, w, d), (u + d + w, v, w, d), (u, v + d, d, h), (u + d, v + d, w, h), (u + d + w, v + d, d, h), (u + 2 * d + w, v + d, w, h)] {
            for y in 0..fh {
                for x in 0..fw {
                    m[(fv + y) * 64 + fu + x] = true;
                }
            }
        }
    }
    (0..4096u16).filter(|&i| m[i as usize]).collect()
}

/// PNG 64×64 RGBA (фильтр строк 0, как paint::png) → пиксели RGBA.
fn png_rgba(png: &[u8]) -> Option<Vec<u8>> {
    use std::io::Read;
    let mut z = Vec::new();
    let mut o = 8;
    while o + 8 <= png.len() {
        let n = u32::from_be_bytes(png[o..o + 4].try_into().ok()?) as usize;
        if &png[o + 4..o + 8] == b"IDAT" {
            z.extend_from_slice(png.get(o + 8..o + 8 + n)?);
        }
        o += 12 + n;
    }
    let mut raw = Vec::new();
    flate2::read::ZlibDecoder::new(&z[..]).read_to_end(&mut raw).ok()?;
    if raw.len() != 64 * 257 || raw.chunks(257).any(|r| r[0] != 0) {
        return None;
    }
    Some(raw.chunks(257).flat_map(|r| r[1..].to_vec()).collect())
}

async fn zone_wait(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    vanilla: &azalea_registry::holder::Registries,
) -> Result<(), Err> {
    zone_wait_secs(conn, vanilla, 4).await
}

static CAPE_SEEN: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// honoka:skin версии 2 (W2-cape): ник, длина PNG скина, длина PNG плаща; None — прежнее тело (без плаща) или плохое.
fn skin_cape(d: &[u8]) -> Option<(String, usize, usize)> {
    let n = u16::from_be_bytes([*d.first()?, *d.get(1)?]) as usize;
    let who = String::from_utf8_lossy(d.get(2..2 + n)?).to_string();
    let kind = *d.get(2 + n)?;
    if kind < 2 {
        return None;
    }
    let s = u16::from_be_bytes([*d.get(3 + n)?, *d.get(4 + n)?]) as usize;
    let cape = d.get(5 + n + s..)?;
    cape.starts_with(&[0x89, 0x50, 0x4E, 0x47]).then_some((who, s, cape.len()))
}

async fn wait_cape(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    vanilla: &azalea_registry::holder::Registries,
    from: &str,
    secs: u64,
) -> Result<(), Err> {
    let end = tokio::time::Instant::now() + Duration::from_secs(secs);
    while !CAPE_SEEN.load(std::sync::atomic::Ordering::Relaxed) {
        let p = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(p) => p?,
            Err(_) => return Err(format!("плащ от {from} не пришёл").into()),
        };
        match p {
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            ClientboundGamePacket::CustomPayload(c) if c.identifier.to_string() == "honoka:skin" => {
                if let Some((who, skin, cape)) = skin_cape(&c.data) {
                    println!("скин игрока: {who} ({skin} байт PNG скина, плащ {cape} байт)");
                    if who == from {
                        CAPE_SEEN.store(true, std::sync::atomic::Ordering::Relaxed);
                    }
                }
            }
            _ => {}
        }
    }
    println!("плащ от {from} получен");
    Ok(())
}

async fn zone_wait_secs(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    vanilla: &azalea_registry::holder::Registries,
    secs: u64,
) -> Result<(), Err> {
    let end = tokio::time::Instant::now() + Duration::from_secs(secs);
    let mut n = 0;
    loop {
        let p = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(p) => p?,
            Err(_) => break,
        };
        match p {
            ClientboundGamePacket::SetTime(t) if !t.clock_updates.is_empty() => { n += 1; println!("зона: время {:?}", t.clock_updates.values().next()) }
            ClientboundGamePacket::GameEvent(g) if format!("{:?}", g.event).contains("Rain") => { n += 1; println!("зона: {:?} {}", g.event, g.param) }
            ClientboundGamePacket::PlayerAbilities(a) => { n += 1; println!("зона: полёт={} скорость полёта {} ходьбы {}", a.flags.can_fly, a.flying_speed, a.walking_speed) }
            ClientboundGamePacket::UpdateAttributes(a) => { n += 1; println!("зона: атрибуты {:?}", a.values.iter().map(|v| (format!("{:?}", v.attribute), v.base)).collect::<Vec<_>>()) }
            ClientboundGamePacket::UpdateMobEffect(e) => { n += 1; println!("зона: эффект {:?} ур.{}", e.mob_effect, e.data.amplifier) }
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            _ => {}
        }
    }
    if n == 0 {
        return Err("зона: ничего не пришло".into());
    }
    Ok(())
}

async fn use_block(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    vanilla: &azalea_registry::holder::Registries,
    at: &str,
) -> Result<(), Err> {
    use azalea_core::{direction::Direction, position::BlockPos};
    use azalea_protocol::packets::game::{s_interact::InteractionHand, s_use_item_on::{BlockHit, ServerboundUseItemOn}};
    let v: Vec<i32> = at.split(' ').filter_map(|n| n.parse().ok()).collect();
    let b = BlockPos::new(v[0], v[1], v[2]);
    conn.write(Default::default(), ServerboundUseItemOn {
        hand: InteractionHand::MainHand,
        block_hit: BlockHit { block_pos: b, direction: Direction::Up, location: Vec3::new(b.x as f64 + 0.5, b.y as f64 + 0.5, b.z as f64 + 0.5), inside: false, world_border: false },
        seq: 40,
    }).await?;
    let end = tokio::time::Instant::now() + Duration::from_millis(2500);
    let mut changes = 0;
    loop {
        let p = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(p) => p?,
            Err(_) => break,
        };
        match p {
            ClientboundGamePacket::BlockUpdate(u) if (u.pos.x, u.pos.z) == (b.x, b.z) && (u.pos.y - b.y).abs() <= 1 => {
                changes += 1;
                println!("ПКМ: {:?} → {:?}", u.pos, u.block_state);
            }
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            _ => {}
        }
    }
    println!("ПКМ: изменений {changes}");
    Ok(())
}

async fn chest(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    at: Vec3,
    vanilla: &azalea_registry::holder::Registries,
    mode: &str,
) -> Result<(), Err> {
    use azalea_core::{direction::Direction, position::BlockPos};
    use azalea_protocol::packets::game::{
        s_container_click::{HashedActualItem, HashedStack, ServerboundContainerClick},
        s_container_close::ServerboundContainerClose,
        s_interact::InteractionHand,
        s_player_action::{Action, ServerboundPlayerAction},
        s_set_carried_item::ServerboundSetCarriedItem,
        s_set_creative_mode_slot::{ServerboundSetCreativeModeSlot, UntrustedItemStack},
        s_use_item_on::{BlockHit, ServerboundUseItemOn},
    };
    let ground = BlockPos::new(at.x.floor() as i32 + 2, at.y.floor() as i32 - 1, at.z.floor() as i32);
    // check x y z — сундук на известном месте (после перезапуска бот стоит в другом)
    let target = match mode.strip_prefix("check ").map(|r| r.split(' ').filter_map(|n| n.parse().ok()).collect::<Vec<i32>>()) {
        Some(v) if v.len() == 3 => BlockPos::new(v[0], v[1], v[2]),
        _ => BlockPos::new(ground.x, ground.y + 1, ground.z),
    };
    let mode = if mode.starts_with("check") { "check" } else { mode };
    let click_on = |b: BlockPos, seq: u32| ServerboundUseItemOn {
        hand: InteractionHand::MainHand,
        block_hit: BlockHit { block_pos: b, direction: Direction::Up, location: Vec3::new(b.x as f64 + 0.5, b.y as f64 + 1.0, b.z as f64 + 0.5), inside: false, world_border: false },
        seq,
    };
    if mode == "put" {
        conn.write(Default::default(), ServerboundSetCreativeModeSlot {
            slot_num: 36,
            item_stack: UntrustedItemStack::Present(azalea_inventory::ItemStackData { count: 1, kind: azalea_registry::builtin::ItemKind::Chest, component_patch: Default::default() }),
        }).await?;
        conn.write(Default::default(), ServerboundSetCarriedItem { slot: 0 }).await?;
        conn.write(Default::default(), click_on(ground, 30)).await?;
    }
    let (mut opened, mut asked, mut done) = (false, false, false);
    let end = tokio::time::Instant::now() + Duration::from_secs(8);
    if mode == "check" {
        conn.write(Default::default(), click_on(target, 31)).await?;
        asked = true;
    }
    loop {
        let p = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(p) => p?,
            Err(_) => return Err(format!("сундук {mode}: открыт {opened}").into()),
        };
        match p {
            ClientboundGamePacket::BlockUpdate(u) if u.pos == target && !asked && u32::from(u.block_state) != 0 => {
                println!("сундук поставлен ({}) на {} {} {}", u32::from(u.block_state), target.x, target.y, target.z);
                asked = true;
                conn.write(Default::default(), click_on(target, 32)).await?;
            }
            ClientboundGamePacket::OpenScreen(o) => {
                opened = true;
                println!("окно: {:?} «{}»", o.menu_type, o.title);
            }
            ClientboundGamePacket::ContainerSetContent(c) if opened && c.container_id == 121 => {
                let first = &c.items[0];
                println!("в сундуке ячейка 0: {} ×{} (всего ячеек {})", first.kind(), first.count(), c.items.len());
                if mode == "put" {
                    let mut changed = indexmap::IndexMap::new();
                    changed.insert(0u16, HashedStack(Some(HashedActualItem { kind: azalea_registry::builtin::ItemKind::Stone, count: 5, components: azalea_protocol::packets::game::s_container_click::HashedPatchMap { added_components: vec![], removed_components: vec![] } })));
                    conn.write(Default::default(), ServerboundContainerClick { container_id: 121, state_id: 0, slot_num: 0, button_num: 0, click_type: azalea_inventory::operations::ClickType::Pickup, changed_slots: changed, carried_item: HashedStack(None) }).await?;
                    conn.write(Default::default(), ServerboundContainerClose { container_id: 121 }).await?;
                    tokio::time::sleep(Duration::from_millis(500)).await;
                    println!("положено 5 камней, окно закрыто");
                    return Ok(());
                }
                if first.kind().to_string() != "minecraft:stone" || first.count() != 5 {
                    return Err("сундук: камней нет после перезапуска".into());
                }
                conn.write(Default::default(), ServerboundContainerClose { container_id: 121 }).await?;
                conn.write(Default::default(), ServerboundPlayerAction { action: Action::StartDestroyBlock, pos: target, direction: Direction::Up, seq: 33 }).await?;
                done = true;
            }
            ClientboundGamePacket::AddEntity(a) if done && format!("{:?}", a.entity_type) == "Item" => {
                println!("сломан — вещь на земле у {:?}", a.position);
                return Ok(());
            }
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            _ => {}
        }
    }
}

async fn edit(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    at: Vec3,
    vanilla: &azalea_registry::holder::Registries,
) -> Result<(), Err> {
    use azalea_core::{direction::Direction, position::BlockPos};
    use azalea_protocol::packets::game::{
        s_interact::InteractionHand,
        s_player_action::{Action, ServerboundPlayerAction},
        s_set_carried_item::ServerboundSetCarriedItem,
        s_set_creative_mode_slot::{ServerboundSetCreativeModeSlot, UntrustedItemStack},
        s_use_item_on::{BlockHit, ServerboundUseItemOn},
    };
    let ground = BlockPos::new(at.x.floor() as i32 + 2, at.y.floor() as i32 - 1, at.z.floor() as i32);
    let target = BlockPos::new(ground.x, ground.y + 1, ground.z);
    conn.write(Default::default(), ServerboundSetCreativeModeSlot {
        slot_num: 36,
        item_stack: UntrustedItemStack::Present(azalea_inventory::ItemStackData { count: 1, kind: azalea_registry::builtin::ItemKind::Stone, component_patch: Default::default() }),
    }).await?;
    conn.write(Default::default(), ServerboundSetCarriedItem { slot: 0 }).await?;
    conn.write(Default::default(), ServerboundUseItemOn {
        hand: InteractionHand::MainHand,
        block_hit: BlockHit { block_pos: ground, direction: Direction::Up, location: Vec3::new(ground.x as f64 + 0.5, ground.y as f64 + 1.0, ground.z as f64 + 0.5), inside: false, world_border: false },
        seq: 7,
    }).await?;
    let want = |c: &mut i32| { *c += 1; };
    let (mut placed, mut broke, mut acks) = (false, false, 0);
    let end = tokio::time::Instant::now() + Duration::from_secs(8);
    while !(placed && broke) {
        let p = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
            Ok(p) => p?,
            Err(_) => return Err(format!("стройка: поставлен {placed}, сломан {broke}, подтверждений {acks}").into()),
        };
        match p {
            ClientboundGamePacket::BlockChangedAck(_) => want(&mut acks),
            ClientboundGamePacket::BlockUpdate(u) if u.pos == target => {
                let id = u32::from(u.block_state);
                if !placed && id == 1 {
                    placed = true;
                    println!("стройка: камень встал на {target:?}");
                    conn.write(Default::default(), ServerboundPlayerAction { action: Action::StartDestroyBlock, pos: target, direction: Direction::Up, seq: 8 }).await?;
                    conn.write(Default::default(), ServerboundPlayerAction { action: Action::StopDestroyBlock, pos: target, direction: Direction::Up, seq: 9 }).await?;
                } else if placed && id == 0 {
                    broke = true;
                    println!("стройка: камень сломан");
                }
            }
            ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
            _ => {}
        }
    }
    if acks < 2 {
        return Err(format!("подтверждений {acks} из 2").into());
    }
    Ok(())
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

fn answer(key_hex: &str, name: &str, nonce: &[u8]) -> Vec<u8> {
    use hmac::{Hmac, Mac};
    let key: Vec<u8> = (0..key_hex.len() / 2).filter_map(|i| u8::from_str_radix(&key_hex[2 * i..2 * i + 2], 16).ok()).collect();
    let mut m = Hmac::<sha2::Sha256>::new_from_slice(&key).unwrap();
    m.update(b"honoka:auth/v1\0");
    m.update(name.to_ascii_lowercase().as_bytes());
    m.update(&[0]);
    m.update(nonce);
    m.finalize().into_bytes().to_vec()
}

async fn run(addr: &str, name: &str) -> Result<(), Err> {
    let sock = addr.to_socket_addrs()?.next().ok_or("адрес")?;
    let mut conn = Connection::new(&sock).await?;
    conn.write(
        Default::default(),
        ServerboundIntention { protocol_version: PROTOCOL_VERSION, hostname: sock.ip().to_string(), port: sock.port(), intention: if INTENT_TRANSFER.load(std::sync::atomic::Ordering::Relaxed) { ClientIntention::Transfer } else { ClientIntention::Login } },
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
            // вход по аккаунту: BOT_KEY — ключ (64 hex), ответ HMAC-SHA256 как у loader26 (auth26, C6)
            ClientboundLoginPacket::CustomQuery(q) if q.identifier.to_string() == "honoka:auth" => {
                let data = std::env::var("BOT_KEY").ok().map(|k| answer(&k, name, &q.data));
                conn.write(Default::default(), azalea_protocol::packets::login::s_custom_query_answer::ServerboundCustomQueryAnswer { transaction_id: q.transaction_id, data: data.map(Into::into) }).await?;
            }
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
    let mut heads = 0usize;
    let mut fluids = 0u64;
    let (mut bedrock, mut kinds) = (0, std::collections::HashSet::new());
    let mut ents: std::collections::BTreeMap<String, u32> = Default::default();
    let mut model_defs: std::collections::BTreeSet<String> = Default::default();
    let mut model_binds: Vec<(i32, String)> = Vec::new();
    // вещи стоек с положением (W3-stands-fit): (eid, ячейка, fit из custom_data «hoka»)
    let mut stand_fits: Vec<(i32, String, String)> = Vec::new();
    loop {
        match conn.read(vanilla.into()).await? {
            ClientboundGamePacket::Login(p) => println!("игра: сущность {}, мир {}", p.entity_id.0, p.common.dimension),
            ClientboundGamePacket::Commands(c) => {
                let names: Vec<String> = c.entries[c.root_index as usize].children.iter().filter_map(|&i| match &c.entries[i as usize].node_type {
                    azalea_protocol::packets::common::c_commands::NodeType::Literal { id } => Some(id.clone()),
                    _ => None,
                }).collect();
                println!("дерево команд: {} — {}", names.len(), names.iter().take(60).cloned().collect::<Vec<_>>().join(" "));
            }
            ClientboundGamePacket::SetTime(t) => {
                if let Some(c) = t.clock_updates.values().next() {
                    println!("время мира: {} ({})", c.total_ticks, if c.rate == 0.0 { "стоит" } else { "идёт" });
                }
            }
            ClientboundGamePacket::PlayerInfoUpdate(i) if i.actions.update_list_order => {
                for e in &i.entries {
                    println!("порядок в Tab: {} → {}", e.profile.uuid, e.list_order);
                }
            }
            ClientboundGamePacket::LevelChunkWithLight(p) => {
                chunks += 1;
                for be in &p.chunk_data.block_entities {
                    if format!("{:?}", be.kind) == "Skull" && be.tag.0.as_ref().is_some_and(|t| t.compound("profile").is_some()) {
                        heads += 1;
                    }
                }
                let mut cur = Cursor::new(&p.chunk_data.buffer[..]);
                let ch = azalea_world::chunk::Chunk::read_with_dimension_height(Default::default(), &mut cur, 384, -64, &p.chunk_data.heightmaps)
                    .map_err(|e| format!("чанк {} {} не разобрался: {e}", p.x, p.z))?;
                if (cur.position() as usize) != p.chunk_data.buffer.len() {
                    return Err(format!("чанк {} {}: лишние байты {} из {}", p.x, p.z, p.chunk_data.buffer.len() - cur.position() as usize, p.chunk_data.buffer.len()).into());
                }
                fluids += ch.sections.iter().map(|s| s.fluid_count as u64).sum::<u64>();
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
            ClientboundGamePacket::SetTime(t) if !t.clock_updates.is_empty() => println!("зона: время {:?}", t.clock_updates.values().next()),
            ClientboundGamePacket::GameEvent(g) if format!("{:?}", g.event).contains("Rain") => println!("зона: {:?} {}", g.event, g.param),
            ClientboundGamePacket::PlayerAbilities(a) => println!("зона: способности полёт={} скорость полёта {} ходьбы {}", a.flags.can_fly, a.flying_speed, a.walking_speed),
            ClientboundGamePacket::UpdateAttributes(a) => println!("зона: атрибуты {:?}", a.values.iter().map(|v| (format!("{:?}", v.attribute), v.base)).collect::<Vec<_>>()),
            ClientboundGamePacket::UpdateMobEffect(e) => println!("зона: эффект {:?} ур.{}", e.mob_effect, e.data.amplifier),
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
            ClientboundGamePacket::AddEntity(a) => *ents.entry(format!("{:?}", a.entity_type)).or_default() += 1,
            ClientboundGamePacket::CustomPayload(c) => {
                let id = c.identifier.to_string();
                if id == "honoka:skin" && c.data.len() > 2 {
                    let n = u16::from_be_bytes([c.data[0], c.data[1]]) as usize;
                    match skin_cape(&c.data) {
                        Some((who, skin, cape)) => {
                            println!("скин игрока: {who} ({skin} байт PNG скина, плащ {cape} байт)");
                            if std::env::var("BOT_CAPE_FROM").is_ok_and(|f| f == who) {
                                CAPE_SEEN.store(true, std::sync::atomic::Ordering::Relaxed);
                            }
                        }
                        None => println!("скин игрока/НПС: {} ({} байт PNG)", String::from_utf8_lossy(&c.data[2..2 + n]), c.data.len() - 3 - n),
                    }
                }
                // модели НПС (loader26 NpcModels): op 1 DEF sha, op 3 BIND eid sha …
                if id == "honoka:model" && c.data.len() > 2 && matches!(c.data[0], 1 | 3) {
                    let at = if c.data[0] == 3 { 5 } else { 1 };
                    let n = c.data[at] as usize;
                    let sha = String::from_utf8_lossy(c.data.get(at + 1..at + 1 + n).unwrap_or_default()).to_string();
                    if c.data[0] == 1 {
                        model_defs.insert(sha);
                    } else {
                        model_binds.push((i32::from_be_bytes([c.data[1], c.data[2], c.data[3], c.data[4]]), sha));
                    }
                }
                if id == "honoka:panel" {
                    let j: serde_json::Value = serde_json::from_slice(&c.data).map_err(|e| format!("панель не JSON: {e}"))?;
                    if j["op"] != "show" || j["style"].as_object().is_none() {
                        return Err(format!("панель без show/style: {j}").into());
                    }
                }
                *ents.entry(format!("канал {id}")).or_default() += 1
            }
            ClientboundGamePacket::SetEquipment(e) => stand_fits.extend(fits_of(&e)),
            ClientboundGamePacket::ContainerSetSlot(c) if c.container_id == 0 && !c.item_stack.is_empty() => {
                *ents.entry(format!("ячейка {}: {}", c.slot, c.item_stack.kind())).or_default() += 1
            }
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
                    if heads > 0 {
                        println!("головы с картинкой в чанках: {heads}");
                    }
                    if fluids > 0 {
                        println!("жидкостей в секциях (по счётчикам): {fluids}");
                    }
                    println!("итог: чанков {chunks} (порода на y=0 в {bedrock}), видов блоков в срезах {}, ходьба до {:?}, чат вернулся", kinds.len(), pos.unwrap());
                    if !ents.is_empty() {
                        println!("сущности: {ents:?}");
                    }
                    if std::env::var("BOT_LOBBY").is_ok() {
                        for channel in ["honoka:panel", "honoka:model"] {
                            if !ents.contains_key(&format!("канал {channel}")) {
                                return Err(format!("нет {channel} при входе в SAO").into());
                            }
                        }
                        lobby_canvas(&mut conn,vanilla).await?;
                    }
                    // BOT_SKIN=1: прислать свой скин (тело 1.8.9) и постоять 6 с — другие должны получить honoka:skin с моим ником
                    // BOT_SKIN=cape — со скином и плащом (W2-cape): второй бот с BOT_CAPE_FROM=<мой ник> должен получить плащ
                    if let Ok(how) = std::env::var("BOT_SKIN") {
                        let png = [0x89u8, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A];
                        let cape: &[u8] = if how == "cape" { &[0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0xCA, 0xFE] } else { &[] };
                        let mut d = vec![0u8];
                        d.extend_from_slice(&(png.len() as u16).to_be_bytes());
                        d.extend_from_slice(&png);
                        d.extend_from_slice(&(cape.len() as u16).to_be_bytes());
                        d.extend_from_slice(cape);
                        conn.write(Default::default(), azalea_protocol::packets::game::s_custom_payload::ServerboundCustomPayload { identifier: "honoka:skin".parse().unwrap(), data: d.into() }).await?;
                        println!("скин отправлен");
                        let _ = zone_wait_secs(&mut conn, vanilla, 6).await;
                    }
                    // BOT_CAPE_FROM=<ник>: ждать (до 15 с) honoka:skin этого игрока с плащом
                    if let Ok(from) = std::env::var("BOT_CAPE_FROM") {
                        wait_cape(&mut conn, vanilla, &from, 15).await?;
                    }
                    // BOT_NPC=<сколько>: модели НПС — DEF и BIND не меньше стольких, оснастка по GET, клик → op 5 PLAY
                    if let Ok(want) = std::env::var("BOT_NPC") {
                        npc_models(&mut conn, vanilla, want.parse().unwrap_or(10), &model_defs, &model_binds).await?;
                    }
                    // BOT_STANDS=<сколько>: стоек с fit вещи (custom_data «hoka», 7 или 10 чисел) не меньше стольких
                    if let Ok(want) = std::env::var("BOT_STANDS") {
                        stands_fit(&mut conn, vanilla, want.parse().unwrap_or(1), stand_fits.clone()).await?;
                    }
                    // BOT_ED=1 (право edit): редактор — привет, правка 3 блоков у ног, отмена
                    if std::env::var("BOT_ED").is_ok() {
                        editor(&mut conn, pos.unwrap(), vanilla).await?;
                    }
                    // BOT_VOID=1: шагнуть в пустоту (y −30) — сервер должен вернуть в хаб (позиция выше 0)
                    if std::env::var("BOT_VOID").is_ok() {
                        let p = pos.unwrap();
                        conn.write(Default::default(), ServerboundMovePlayerPos { pos: Vec3::new(p.x, -30.0, p.z), flags: MoveFlags { on_ground: false, horizontal_collision: false } }).await?;
                        let end = tokio::time::Instant::now() + Duration::from_secs(8);
                        loop {
                            let pk = match tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
                                Ok(pk) => pk?,
                                Err(_) => return Err("пустота: в хаб не вернули".into()),
                            };
                            match pk {
                                ClientboundGamePacket::PlayerPosition(pp) if pp.change.pos.y > 0.0 => {
                                    println!("пустота: вернули в {:.1} {:.1} {:.1}", pp.change.pos.x, pp.change.pos.y, pp.change.pos.z);
                                    conn.write(Default::default(), ServerboundAcceptTeleportation { id: pp.id, position: pp.change.pos, direction: pp.change.look_direction }).await?;
                                    break;
                                }
                                ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
                                _ => {}
                            }
                        }
                    }
                    // BOT_STAY=сек: остаться в игре и печатать, что происходит (раунды режимов): заголовки, чат, переходы
                    // между мирами (с подтверждением телепорта), предметы в руку, скины
                    // BOT_SEND="honoka:hohello=01": послать свой канал (тело — hex), как загрузчик
                    if let Ok(v) = std::env::var("BOT_SEND") {
                        let (ch, hex) = v.split_once('=').unwrap_or((v.as_str(), ""));
                        let body: Vec<u8> = (0..hex.len() / 2).filter_map(|i| u8::from_str_radix(&hex[i * 2..i * 2 + 2], 16).ok()).collect();
                        conn.write(Default::default(), azalea_protocol::packets::game::s_custom_payload::ServerboundCustomPayload { identifier: ch.parse().unwrap(), data: body.into() }).await?;
                        // при BOT_KICK_WAIT читать сразу: отказ приходит следом, и Windows после разрыва (10053) теряет непрочитанное
                        if std::env::var("BOT_KICK_WAIT").is_err() {
                            tokio::time::sleep(Duration::from_millis(300)).await;
                        }
                        // BOT_KICK_WAIT=1: 2 с ждать, не выкинет ли сервер (сверка метки выпуска в honoka:hohello)
                        if std::env::var("BOT_KICK_WAIT").is_ok() {
                            let end = tokio::time::Instant::now() + Duration::from_secs(2);
                            while let Ok(p) = tokio::time::timeout_at(end, conn.read(vanilla.into())).await {
                                match p.map_err(|e| format!("сервер оборвал соединение (текст отказа не дочитан): {e}"))? {
                                    ClientboundGamePacket::Disconnect(d) => return Err(format!("сервер выкинул: {}", d.reason).into()),
                                    ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
                                    _ => {}
                                }
                            }
                            println!("не выкинул за 2 с");
                        }
                    }
                    // BOT_MODS=1|again (W2-mods): модули клиента — honoka:modsc «умею», список, подпись, файлы кусками, sha
                    if let Ok(how) = std::env::var("BOT_MODS") {
                        mods(&mut conn, vanilla, &how).await?;
                    }
                    if std::env::var("BOT_MINIGAMES").is_ok() {
                        minigames(&mut conn, vanilla).await?;
                    }
                    // BOT_ITEMS=get|<64 hex> (W3-items-hands): honoka:itemshave — нули → пакет предметов, свой хэш → ничего;
                    // BOT_ITEMS_GIVE=<ключ>: после пакета /item give — в ячейку приходит бумага с моделью honoka:item_<id>
                    if let Ok(how) = std::env::var("BOT_ITEMS") {
                        items(&mut conn, vanilla, &how).await?;
                    }
                    // BOT_MODE="cham:4": выбрать режим, как кнопка меню режимов (канал honoka:modesc)
                    if let Ok(m) = std::env::var("BOT_MODE") {
                        conn.write(Default::default(), azalea_protocol::packets::game::s_custom_payload::ServerboundCustomPayload { identifier: "honoka:modesc".parse().unwrap(), data: m.into_bytes().into() }).await?;
                    }
                    if let Ok(secs) = std::env::var("BOT_STAY") {
                        stay(&mut conn, vanilla, secs.parse().unwrap_or(30)).await?;
                    }
                    // BOT_ZONE=1: постоять 4 с и показать, что прислала зона (время, дождь, способности, скорость, эффекты)
                    if std::env::var("BOT_ZONE").is_ok() {
                        zone_wait(&mut conn, vanilla).await?;
                    }
                    // BOT_CMD="hello|Привет": команда и кусок ответа, который должен прийти
                    // несколько команд подряд — через «;;»
                    if let Ok(all) = std::env::var("BOT_CMD") {
                        for spec in all.split(";;") {
                            let (cmd, want) = spec.split_once('|').unwrap_or((spec, ""));
                            command(&mut conn, cmd, want, vanilla).await?;
                        }
                    }
                    // BOT_OFF=lock|put|check: вторая рука (F). check — после перезахода камни во второй руке (45) пришли при входе
                    if let Ok(m) = std::env::var("BOT_OFF") {
                        if m == "check" {
                            let got: Vec<&String> = ents.keys().filter(|k| k.starts_with("ячейка 45:")).collect();
                            if !got.iter().any(|k| k.contains("stone")) {
                                return Err(format!("вторая рука после перезахода: {got:?}").into());
                            }
                            println!("вторая рука после перезахода: {got:?}");
                        } else {
                            offhand(&mut conn, vanilla, &m).await?;
                        }
                    }
                    // BOT_MENU="heads": команда должна открыть меню-сундук — заголовок и заполненные ячейки
                    if let Ok(cmd) = std::env::var("BOT_MENU") {
                        menu(&mut conn, &cmd, vanilla).await?;
                    }
                    // BOT_WORLD="12 -119.5 67 -184.5": перейти в мир (оператор), дождаться возрождения и чанков нового мира
                    if let Ok(spec) = std::env::var("BOT_WORLD") {
                        go_world(&mut conn, &spec, vanilla).await?;
                    }
                    // BOT_FALL=1: упасть с 10 блоков (урон), потом с 100 (смерть), «Возродиться» — снова в хабе с полным здоровьем
                    if std::env::var("BOT_FALL").is_ok() {
                        fall(&mut conn, pos.unwrap(), vanilla).await?;
                    }
                    // BOT_DROP=1 (выживание): доломать траву рядом — выпала земля — подойти — подобрал в хотбар
                    if std::env::var("BOT_DROP").is_ok() {
                        drop_pick(&mut conn, pos.unwrap(), vanilla).await?;
                    }
                    // BOT_USE="x y z": ПКМ по блоку (дверь, рычаг…) — какое состояние пришло
                    if let Ok(v) = std::env::var("BOT_USE") {
                        use_block(&mut conn, vanilla, &v).await?;
                    }
                    // BOT_CHEST=put|check (творческий): put — поставить сундук и положить 5 камней в ячейку 0;
                    // check — открыть сундук (после перезапуска сервера), камни на месте → сломать → вещи на земле
                    if let Ok(m) = std::env::var("BOT_CHEST") {
                        chest(&mut conn, pos.unwrap(), vanilla, &m).await?;
                    }
                    // BOT_EDIT=1: поставить камень на траву под точкой появления и сломать его — ждать подтверждения сервера
                    if std::env::var("BOT_EDIT").is_ok() {
                        edit(&mut conn, pos.unwrap(), vanilla).await?;
                    }
                    // BOT_SEE=<ник>: подождать (до 8 с), пока появится и подвигается другой игрок
                    let Ok(other) = std::env::var("BOT_SEE") else { return Ok(()) };
                    return see(&mut conn, &other, vanilla).await;
                }
            }
            _ => {}
        }
    }
}

/// Проверка HUD и двух открытий меню с закрытием между ними (как Esc в CanvasView).
async fn lobby_canvas(
    conn: &mut Connection<ClientboundGamePacket, azalea_protocol::packets::game::ServerboundGamePacket>,
    vanilla: &azalea_registry::holder::Registries,
) -> Result<(), Err> {
    use azalea_protocol::packets::game::{s_chat_command::ServerboundChatCommand, s_custom_payload::ServerboundCustomPayload};
    let canvas = |data: Vec<u8>| ServerboundCustomPayload { identifier: "honoka:canvasc".parse().unwrap(), data: data.into() };
    // Join модуля иногда приходит после эха чата. Запрашиваем зоны повторно, как при поздней загрузке.
    conn.write(Default::default(),ServerboundCustomPayload {
        identifier: "honoka:npcbox".parse().unwrap(), data: Vec::new().into()
    }).await?;
    let end = tokio::time::Instant::now() + Duration::from_secs(5);
    loop {
        let packet = tokio::time::timeout_at(end, conn.read(vanilla.into())).await.map_err(|_|"нет зон НПС")??;
        if let ClientboundGamePacket::CustomPayload(c) = packet
            && c.identifier.to_string() == "honoka:npcbox" {
            let doc: serde_json::Value = serde_json::from_slice(&c.data)?;
            let n = doc["npcs"].as_object().map_or(0, |v| v.len());
            if n == 0 { return Err("нет НПС в npcbox".into()) }
            println!("honoka:npcbox: {n} НПС");
            break;
        }
    }
    conn.write(Default::default(), canvas(vec![0, 1])).await?;
    for (op, cmd) in [(6, ""), (1, "modes"), (1, "menu")] {
        if op == 1 {
            conn.write(Default::default(), ServerboundChatCommand { command: cmd.into() }).await?;
        }
        let end = tokio::time::Instant::now() + Duration::from_secs(6);
        loop {
            let packet = tokio::time::timeout_at(end, conn.read(vanilla.into())).await
                .map_err(|_|format!("нет honoka:canvas op {op} после {cmd}"))??;
            match packet {
                ClientboundGamePacket::KeepAlive(k) => conn.write(Default::default(), ServerboundKeepAlive { id: k.id }).await?,
                ClientboundGamePacket::CustomPayload(c) if c.identifier.to_string()=="honoka:canvas" && c.data.first()==Some(&op) => {
                    let doc: serde_json::Value = serde_json::from_slice(&c.data[1..])?;
                    let n = doc["els"].as_array().map_or(0, Vec::len);
                    if n == 0 || n > 500 || (op==1 && doc["id"]!="modes") {
                        return Err(format!("неверное окно {cmd}: id {}, элементов {n}",doc["id"]).into());
                    }
                    println!("honoka:canvas op {op} {cmd}, элементов {n}");
                    if op == 1 { conn.write(Default::default(),canvas(b"\x03modes".to_vec())).await?; }
                    break;
                }
                _ => {}
            }
        }
    }
    Ok(())
}
