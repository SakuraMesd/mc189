//! Пример модуля: /hello, /where, приветствие при входе, счётчик сломанных блоков.
use mc189_module_api::*;
use std::sync::atomic::{AtomicU64, Ordering};

#[derive(Default)]
struct Hello {
    broken: AtomicU64,
}

impl Module for Hello {
    fn enable(&self, s: &Server) {
        s.register_command("hello", "поздороваться");
        s.register_command("where", "где я");
        s.log("модуль hello включён");
    }

    fn command(&self, s: &Server, p: Player, name: &str, _args: &str) -> bool {
        match name {
            "hello" => {
                let n = s.player_name(p).unwrap_or_default();
                s.send_message(p, &format!("§aПривет, {n}! Это модуль hello. Сломано блоков на сервере: {}", self.broken.load(Ordering::Relaxed)));
                true
            }
            "where" => {
                if let Some(pos) = s.player_pos(p) {
                    let w = if pos.world == 1 { "космос" } else { "Земля" };
                    s.send_message(p, &format!("§7{w}: {:.1} {:.1} {:.1}", pos.x, pos.y, pos.z));
                }
                true
            }
            _ => false,
        }
    }

    fn join(&self, s: &Server, p: Player) {
        s.send_message(p, "§bМодуль hello: напиши /hello");
    }

    fn block_break(&self, _s: &Server, _p: Player, _w: u32, _x: i32, _y: i32, _z: i32, _old: u32) -> bool {
        self.broken.fetch_add(1, Ordering::Relaxed);
        false
    }
}

module!(Hello, "hello", "0.1.0");
