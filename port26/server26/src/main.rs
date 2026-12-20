//! Сервер Honoka на Minecraft 26.4.1 (docs/PORT-26.md). Этап 0 — каркас: статус, вход, настройка (реестры и теги),
//! плоский мир, ходьба, чат. Протокол — azalea (MIT); игровая логика переезжает из `server/` по этапам.
//!
//! Запуск: `cargo run --release -p server26` (из `port26/`), адрес `MC26_BIND` (по умолчанию 127.0.0.1:25699).

mod assets;
mod bans;
mod blocks;
mod bridge;
mod commands;
mod chests;
mod chunk;
mod climods;
mod editor;
mod game;
mod ground;
mod http;
mod inv;
mod items;
mod legacy;
mod light;
mod lobby;
mod login;
mod menus;
mod modes;
mod modules;
mod perms;
mod neighbors;
mod place;
mod profile;
mod ray;
mod registries;
mod selection;
mod skins;
mod skulls;
mod survival;
mod usable;
mod zone;
mod world;

use std::sync::Arc;

use tokio::net::TcpListener;

pub use game::World;

#[tokio::main]
async fn main() -> std::io::Result<()> {
    let args: Vec<String> = std::env::args().collect();
    if args.get(1).map(String::as_str) == Some("port-world") {
        return port_world(&args[2..]);
    }
    if args.get(1).map(String::as_str) == Some("fix-neighbors") {
        let dir = std::path::PathBuf::from(args.get(2).expect("server26 fix-neighbors <мир>"));
        let mut store = world::Store::load(&dir);
        let (n, chests, touched) = neighbors::fix(&mut store, &neighbors::sao_flat);
        neighbors::save_all(&store, &touched)?;
        println!("связи: блоков пересчитано {n}, двойных сундуков {chests}, кубов записано {}", touched.len());
        return Ok(());
    }
    let bind = std::env::var("MC26_BIND").unwrap_or_else(|_| "127.0.0.1:25699".into());
    let listener = TcpListener::bind(&bind).await?;
    let world = Arc::new(World::new());
    {
        let w = world.clone();
        std::thread::spawn(move || w.warm());
    }
    zone::init_time();
    modules::init(world.clone());
    // консоль (stdin, как у 1.8.9 и в панели): строки — commands::console; stdin закрыт — поток выходит
    {
        let w = world.clone();
        std::thread::spawn(move || {
            // байтами: кириллица в консоли Windows (866/1251) не UTF-8 — read_line вернул бы ошибку и консоль замолчала бы
            let mut buf = Vec::new();
            let mut sin = std::io::stdin().lock();
            loop {
                buf.clear();
                match std::io::BufRead::read_until(&mut sin, b'\n', &mut buf) {
                    Ok(0) | Err(_) => break,
                    Ok(_) => commands::console(&w, &String::from_utf8_lossy(&buf)),
                }
            }
        });
    }
    // тик модулей — 20 раз в секунду, как у сервера 1.8.9
    {
        // вещи на земле живут 5 минут
        let w = world.clone();
        std::thread::spawn(move || loop {
            std::thread::sleep(std::time::Duration::from_secs(10));
            chests::save();
            for (wid, e) in w.ground.expired() {
                w.to_world(wid, vec![azalea_protocol::packets::Packet::<azalea_protocol::packets::game::ClientboundGamePacket>::into_variant(
                    azalea_protocol::packets::game::c_remove_entities::ClientboundRemoveEntities { entity_ids: vec![azalea_core::entity_id::MinecraftEntityId(e)] },
                )]);
            }
        });
    }
    // свои предметы 5000–5999 (items.rs): реестр сразу, папка items/ — новые модели игрокам без перезапуска
    items::get();
    items::watch(world.clone());
    // модули клиента 26 (climods.rs): папка client-mods26/ поменялась — новый список тем, кто умеет
    {
        let w = world.clone();
        std::thread::spawn(move || loop {
            std::thread::sleep(std::time::Duration::from_secs(2));
            climods::tick(&w);
        });
    }
    std::thread::spawn(|| loop {
        modules::tick();
        std::thread::sleep(std::time::Duration::from_millis(50));
    });
    println!("server26: слушаю {bind} (Minecraft {})", azalea_protocol::packets::VERSION_NAME);
    loop {
        let (mut stream, addr) = tokio::select! {
            r = listener.accept() => r?,
            _ = tokio::signal::ctrl_c() => break,
            _ = STOP.notified() => break,
        };
        let world = world.clone();
        tokio::spawn(async move {
            let addr = crate::bridge::real_peer(&mut stream, addr).await;
            // студия (docs/DOT-STUDIO.md): HTTP на порту игры — к модулям
            if http::is_http(&stream).await {
                if let Err(e) = http::serve(stream).await {
                    println!("{addr} http: {e}");
                }
                return;
            }
            if let Err(e) = login::handle(stream, world).await {
                println!("{addr}: {e}");
            }
        });
    }
    shutdown(&world).await;
    Ok(())
}

/// /stop (оператор) — штатная остановка, как Ctrl+C.
pub static STOP: tokio::sync::Notify = tokio::sync::Notify::const_new();

/// Остановка: всех выкинуть с объяснением (каждое соединение при выходе пишет профиль), дождаться, записать сундуки.
async fn shutdown(world: &std::sync::Arc<game::World>) {
    println!("остановка: сохраняю…");
    for p in world.player_ids() {
        world.send_to(p, game::Out::Kick("§eСервер перезапускается — зайди через минуту".into()));
    }
    for _ in 0..50 {
        if world.player_ids().is_empty() {
            break;
        }
        tokio::time::sleep(std::time::Duration::from_millis(100)).await;
    }
    chests::save();
    println!("остановка: готово (игроков не вышло: {})", world.player_ids().len());
}

/// `server26 port-world <старый мир 1.8.9> <blocks26.json> <новый мир>` — перевод карты (docs/PORT-26.md §5).
fn port_world(a: &[String]) -> std::io::Result<()> {
    let [old, table, out] = a else {
        eprintln!("server26 port-world <старый мир> <blocks26.json> <новый мир>");
        std::process::exit(2);
    };
    let t: std::collections::HashMap<String, String> =
        serde_json::from_str(&std::fs::read_to_string(table)?).expect("таблица blocks26.json");
    let r = world::port_world(old.as_ref(), &t, out.as_ref()).unwrap_or_else(|e| {
        eprintln!("перевод: {e}");
        std::process::exit(1)
    });
    let blocks: u64 = r.kinds.values().sum();
    println!("перевод: кубов {}, записано {}, блоков {blocks}, видов {}", r.cubes, r.written, r.kinds.len());
    if !r.out_of_height.is_empty() {
        println!("вне высоты 26.x (−64…319), не перенесены: {:?}", r.out_of_height);
    }
    let unknown: u64 = r.unknown.values().sum();
    if unknown > 0 {
        println!("нет в таблице — стали воздухом: {unknown} блоков {:?}", r.unknown);
    }
    let mut own: Vec<_> = r.kinds.iter().filter(|(k, _)| k.starts_with("honoka:")).collect();
    own.sort();
    if !own.is_empty() {
        println!("наши блоки (нужен loader26 C3): {own:?}");
    }
    Ok(())
}
