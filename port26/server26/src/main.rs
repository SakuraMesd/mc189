//! Сервер Honoka на Minecraft 26.4.1 (docs/PORT-26.md). Этап 0 — каркас: статус, вход, настройка (реестры и теги),
//! плоский мир, ходьба, чат. Протокол — azalea (MIT); игровая логика переезжает из `server/` по этапам.
//!
//! Запуск: `cargo run --release -p server26` (из `port26/`), адрес `MC26_BIND` (по умолчанию 127.0.0.1:25699).

mod blocks;
mod chunk;
mod game;
mod login;
mod registries;

use std::sync::Arc;

use tokio::net::TcpListener;

pub use game::World;

#[tokio::main]
async fn main() -> std::io::Result<()> {
    let bind = std::env::var("MC26_BIND").unwrap_or_else(|_| "127.0.0.1:25699".into());
    let listener = TcpListener::bind(&bind).await?;
    let world = Arc::new(World::new());
    println!("server26: слушаю {bind} (Minecraft {})", azalea_protocol::packets::VERSION_NAME);
    loop {
        let (stream, addr) = listener.accept().await?;
        let world = world.clone();
        tokio::spawn(async move {
            if let Err(e) = login::handle(stream, world).await {
                println!("{addr}: {e}");
            }
        });
    }
}
