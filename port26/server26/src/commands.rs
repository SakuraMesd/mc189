//! Встроенные команды server26 (то, что в 1.8.9 было в ядре: server/src/admin.rs и main.rs). Модули — после них.

use crate::{World, game::Out};

/// true — команда наша и выполнена.
pub fn run(world: &World, p: i32, cmd: &str, args: &str) -> bool {
    let reply = |m: String| {
        world.send_to(p, Out::System(m));
    };
    match cmd {
        "modules" => {
            let l = crate::modules::list();
            reply(if l.is_empty() {
                "§7Модулей нет".into()
            } else {
                format!("§aМодули ({}): §f{}", l.len(), l.iter().map(|(i, v, a)| format!("{i} {v} (ABI {a})")).collect::<Vec<_>>().join(", "))
            });
            true
        }
        "help" => {
            let mut h = crate::modules::help();
            h.sort();
            reply(format!("§aКоманды: §f/modules{}", h.iter().map(|(n, d)| format!(", /{n} — {d}")).collect::<String>()));
            true
        }
        "list" => {
            let names: Vec<String> = world.player_ids().into_iter().filter_map(|i| world.seen(i).map(|s| s.name)).collect();
            reply(format!("§aОнлайн {}: §f{}", names.len(), names.join(", ")));
            true
        }
        _ => {
            let _ = args;
            false
        }
    }
}
