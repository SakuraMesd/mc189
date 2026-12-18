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
        // перейти в мир (операторам): /goworld <номер> [x y z] — как консольная mapworld у 1.8.9
        "goworld" => {
            let name = world.seen(p).map(|s| s.name).unwrap_or_default();
            if !world.perms.lock().unwrap().is_op(&name) {
                reply("§cТолько операторам".into());
                return true;
            }
            let a: Vec<f64> = args.split_whitespace().filter_map(|x| x.parse().ok()).collect();
            let Some(&w) = a.first() else {
                reply("§7/goworld <мир> [x y z]".into());
                return true;
            };
            let (x, y, z) = if a.len() >= 4 { (a[1], a[2], a[3]) } else { (0.5, 100.0, 0.5) };
            if world.level(w as u32).is_none() {
                reply(format!("§cНет мира {w}"));
            } else {
                reply(format!("§aМир {w}: {x} {y} {z}"));
                world.send_to(p, Out::MoveWorld(w as u32, x, y, z));
            }
            true
        }
        _ => {
            let _ = args;
            false
        }
    }
}
