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
        // штатная остановка (операторам): всех выкинуть, сохранить, выйти — как Ctrl+C
        "stop" => {
            let name = world.seen(p).map(|s| s.name).unwrap_or_default();
            if world.perms.lock().unwrap().is_op(&name) {
                println!("{name}: /stop");
                crate::STOP.notify_one();
            } else {
                reply("§cТолько операторам".into());
            }
            true
        }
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
        // время суток (admin.rs 1.8.9): /time set|add, /day /night /noon /midnight — право time; всем сразу
        "time" | "day" | "night" | "noon" | "midnight" => {
            let say = |t: String| {
                world.send_to(p, Out::System(t));
            };
            if !world.has_perm(p, "time") {
                say("§cНет права time".into());
                return true;
            }
            let a: Vec<&str> = args.split_whitespace().collect();
            let t = match (cmd, a.first().copied()) {
                ("time", Some("set")) => a.get(1).and_then(|s| crate::zone::parse_time(s)),
                ("time", Some("add")) => a.get(1).and_then(|s| s.parse::<i64>().ok()).filter(|d| *d > 0).map(|d| crate::zone::world_clock().0 as i64 + d),
                ("time", _) => None,
                (c, _) => crate::zone::parse_time(c),
            };
            match t {
                Some(t) => {
                    crate::zone::set_time(t);
                    world.to_all(vec![crate::zone::time_packet()]);
                    say(format!("§aВремя: {}", crate::zone::world_clock().0));
                }
                None => say("§c/time set <day|noon|night|midnight|sunrise|sunset|тики>, /time add <тики>".into()),
            }
            true
        }
        // выделение (selection.rs): //pos1, //pos2 — блок под ногами; право edit (как у 1.8.9)
        "/pos1" | "/pos2" => {
            if !world.has_perm(p, "edit") {
                world.send_to(p, Out::System("§cНет прав (нужно: edit)".into()));
            } else if let Some(me) = world.seen(p) {
                let v = [me.pos.x.floor() as i32, me.pos.y.floor() as i32 - 1, me.pos.z.floor() as i32];
                let first = cmd == "/pos1";
                crate::selection::set(world, p, first.then_some(v), (!first).then_some(v));
                world.send_to(p, Out::System(format!("§aТочка {}: {} {} {}", if first { 1 } else { 2 }, v[0], v[1], v[2])));
            }
            true
        }
        // переход на сервер режима (bridge.rs): /server cham; /hub — на главный
        "server" => {
            let reply = |t: String| {
                world.send_to(p, Out::System(t));
            };
            match args.split_whitespace().next().map(|s| s.to_lowercase()) {
                Some(id) if crate::bridge::server_id().as_deref() == Some(id.as_str()) || (id == "hub" && crate::bridge::is_hub()) => reply("§7Ты уже здесь".into()),
                Some(id) => transfer(world, p, &id, &reply),
                None => reply(format!("§c/server <режим>§7 — есть: {}", crate::bridge::known().join(", "))),
            }
            true
        }
        // команды ядра 1.8.9 (server/src/admin.rs): те же имена прав, та же система ролей
        "gm" | "gamemode" | "tp" | "tphere" | "kick" | "say" | "bc" | "broadcast" | "clear" | "spawn" | "hub" | "heal" | "kill" | "falldamage"
        | "weather" | "ban" | "unban" | "pardon" | "banlist" => admin(world, p, cmd, args, &reply),
        _ => false,
    }
}

fn admin(world: &World, p: i32, cmd: &str, args: &str, reply: &dyn Fn(String)) -> bool {
    let a: Vec<&str> = args.split_whitespace().collect();
    let me = world.seen(p).map(|s| s.name).unwrap_or_default();
    let perm = match cmd {
        "gm" | "gamemode" => "gamemode",
        "tp" | "tphere" => "tp",
        "say" | "bc" | "broadcast" => "say",
        "ban" | "unban" | "pardon" | "banlist" => "ban",
        "spawn" | "hub" => "",
        c => c,
    };
    if !perm.is_empty() && !world.has_perm(p, perm) {
        reply(format!("§cНет права {perm}"));
        return true;
    }
    let who = |n: Option<&&str>| -> Option<i32> { n.map_or(Some(p), |n| world.find(n)) };
    match cmd {
        "gm" | "gamemode" => {
            let Some(g) = a.first().and_then(|g| g.parse::<u8>().ok()).filter(|g| *g <= 3) else {
                reply("§c/gm <0|1|2|3> [ник]".into());
                return true;
            };
            match who(a.get(1)) {
                Some(t) => {
                    world.send_to(t, Out::GameMode(g));
                    reply(format!("§aРежим игры {g}"));
                }
                None => reply("§cНет такого игрока в сети".into()),
            }
        }
        "tp" => {
            // /tp <к кому> | /tp <x y z> | /tp <кого> <к кому> | /tp <кого> <x y z>
            let nums: Vec<f64> = a.iter().filter_map(|x| x.parse::<f64>().ok().filter(|v| v.is_finite())).collect();
            let (target, rest) = if nums.len() == 3 && a.len() == 3 { (Some(p), &a[..]) } else if a.len() == 1 { (Some(p), &a[..]) } else { (a.first().and_then(|n| world.find(n)), &a[1.min(a.len())..]) };
            let Some(t) = target else {
                reply("§cНет такого игрока в сети".into());
                return true;
            };
            let c: Vec<f64> = rest.iter().filter_map(|x| x.parse::<f64>().ok().filter(|v| v.is_finite())).collect();
            if c.len() == 3 {
                let tw = world.seen(t).map(|s| s.wid).unwrap_or(0);
                if t == p && !may_tp(world, p, tw, (c[0], c[1], c[2]), "tp") {
                    return true;
                }
                world.send_to(t, Out::Teleport(c[0], c[1], c[2]));
                reply(format!("§a→ {:.0} {:.0} {:.0}", c[0], c[1], c[2]));
            } else if let Some(o) = rest.first().and_then(|n| world.find(n)).and_then(|o| world.seen(o)) {
                let tw = world.seen(t).map(|s| s.wid).unwrap_or(0);
                if t == p && !may_tp(world, p, o.wid, (o.pos.x, o.pos.y, o.pos.z), "tp") {
                    return true;
                }
                world.send_to(t, if o.wid == tw { Out::Teleport(o.pos.x, o.pos.y, o.pos.z) } else { Out::MoveWorld(o.wid, o.pos.x, o.pos.y, o.pos.z) });
                reply(format!("§a→ {}", o.name));
            } else {
                reply("§c/tp <к кому> | /tp <x y z> | /tp <кого> <к кому> | /tp <кого> <x y z>".into());
            }
        }
        "tphere" => match a.first().and_then(|n| world.find(n)) {
            Some(t) => {
                if let Some(me) = world.seen(p) {
                    world.send_to(t, Out::MoveWorld(me.wid, me.pos.x, me.pos.y, me.pos.z));
                    reply("§aПеренесён к тебе".into());
                }
            }
            None => reply("§c/tphere <ник>".into()),
        },
        "kick" => match a.first().and_then(|n| world.find(n)) {
            Some(t) => {
                let reason = a[1..].join(" ");
                world.send_to(t, Out::Kick(if reason.is_empty() { "§cТебя выкинули с сервера".into() } else { format!("§cТебя выкинули: {reason}") }));
                world.broadcast(&format!("§7{} выкинут ({me})", a[0]));
            }
            None => reply("§c/kick <ник> [причина]".into()),
        },
        "say" | "bc" | "broadcast" => world.broadcast(&format!("§d[Сервер] {args}")),
        "heal" | "kill" => match who(a.first()) {
            Some(t) => {
                world.send_to(t, if cmd == "heal" { Out::Heal(0.0) } else { Out::Damage(1000.0, "убит".into()) });
                reply(format!("§a{}: {}", a.first().copied().unwrap_or(&me), if cmd == "heal" { "вылечен" } else { "убит" }));
            }
            None => reply("§cНет такого игрока в сети".into()),
        },
        "falldamage" => {
            use std::sync::atomic::Ordering::Relaxed;
            match a.first().copied() {
                Some("on") => crate::survival::FALL.store(true, Relaxed),
                Some("off") => crate::survival::FALL.store(false, Relaxed),
                None => {}
                _ => {
                    reply("§c/falldamage on|off".into());
                    return true;
                }
            }
            reply(format!("§aУрон от падений: {}", if crate::survival::FALL.load(Relaxed) { "есть" } else { "нет" }));
        }
        "weather" => {
            let on = match a.first().copied() {
                Some("rain" | "дождь" | "storm" | "thunder") => true,
                Some("clear" | "ясно" | "sun") => false,
                _ => {
                    reply("§c/weather clear|rain".into());
                    return true;
                }
            };
            crate::zone::set_rain(on);
            world.to_all(crate::zone::rain_packets(on));
            reply(format!("§aПогода: {}", if on { "дождь" } else { "ясно" }));
        }
        "ban" => match a.first() {
            Some(n) => {
                let reason = a[1..].join(" ");
                crate::bans::ban(n, &reason, &me);
                if let Some(t) = world.find(n) {
                    world.send_to(t, Out::Kick(crate::bans::text(&reason)));
                }
                println!("бан: {n} ({me}): {reason}");
                reply(format!("§a{n} забанен"));
            }
            None => reply("§c/ban <ник> [причина]".into()),
        },
        "unban" | "pardon" => match a.first() {
            Some(n) => reply(if crate::bans::unban(n) { format!("§a{n} разбанен") } else { format!("§e{n} не в бане") }),
            None => reply("§c/unban <ник>".into()),
        },
        "banlist" => {
            let l = crate::bans::list();
            reply(if l.is_empty() { "§7Банов нет".into() } else { format!("§7Баны ({}): {}", l.len(), l.join(", ")) });
        }
        "clear" => match who(a.first()) {
            Some(t) => {
                let pk: Vec<_> = (0..crate::inv::SLOTS).filter_map(|sl| world.invs.set_old(t, sl, i32::MIN, None)).collect();
                world.send_to(t, Out::Packets(pk));
                reply("§aИнвентарь очищен".into());
            }
            None => reply("§cНет такого игрока в сети".into()),
        },
        "hub" if !crate::bridge::is_hub() => transfer(world, p, "hub", &reply),
        "spawn" | "hub" => {
            let s = world.spawn;
            if !may_tp(world, p, 0, (s.0, s.1, s.2), "spawn") {
                return true;
            }
            world.send_to(p, Out::MoveWorld(0, s.0, s.1, s.2));
        }
        _ => return false,
    }
    true
}

/// Телепорт себя своей командой — регионы (guard::TELEPORT) могут не пустить (как may_go 1.8.9); модуль сам пишет почему.
fn may_tp(world: &World, p: i32, to_w: u32, to: (f64, f64, f64), why: &str) -> bool {
    let Some(me) = world.seen(p) else { return true };
    !crate::modules::guard_full(p, mc189_module_api::guard::TELEPORT, to_w, [to.0, to.1, to.2], [me.pos.x, me.pos.y, me.pos.z], me.wid as i32, why)
}

/// Перенести игрока на сервер режима id (пакет Transfer 26.x): клиент сам переподключается.
fn transfer(world: &World, p: i32, id: &str, reply: &dyn Fn(String)) {
    match crate::bridge::addr(id) {
        Some((host, port)) => {
            world.send_to(p, Out::Packets(vec![azalea_protocol::packets::Packet::<azalea_protocol::packets::game::ClientboundGamePacket>::into_variant(
                azalea_protocol::packets::common::c_transfer::ClientboundTransfer { host, port, properties: Default::default() },
            )]));
        }
        None => reply(format!("§cНет режима «{id}»§7 — есть: {}", crate::bridge::known().join(", "))),
    }
}

/// Встроенные команды сервера (для дерева команд клиента).
pub const BUILTIN: &[&str] = &[
    "modules", "help", "list", "goworld", "gm", "gamemode", "tp", "tphere", "kick", "say", "bc", "broadcast", "clear", "spawn", "hub",
    "heal", "kill", "falldamage", "weather", "ban", "unban", "pardon", "banlist", "time", "day", "night", "noon", "midnight", "server",
    "/pos1", "/pos2", "stop",
];

/// Дерево команд (пакет Commands): корень → имя команды (можно выполнить) → необязательный хвост «args» (вся строка).
/// Без него клиент 26.x подсвечивает команды красным и не дополняет их по Tab.
pub fn tree() -> azalea_protocol::packets::game::ClientboundGamePacket {
    use azalea_protocol::packets::{
        Packet,
        common::c_commands::{ArgumentNode, ClientboundCommands, CommandArgument, Entry, NodeType},
    };
    let mut names: Vec<String> = BUILTIN.iter().map(|s| s.to_string()).collect();
    names.extend(crate::modules::help().into_iter().map(|(n, _)| n));
    names.sort();
    names.dedup();
    let mut entries = vec![Entry { node_type: NodeType::Root, ..Default::default() }];
    for n in names {
        let lit = entries.len() as u32;
        entries[0].children.push(lit);
        entries.push(Entry { is_executable: true, children: vec![lit + 1], node_type: NodeType::Literal { id: n }, ..Default::default() });
        entries.push(Entry {
            is_executable: true,
            node_type: NodeType::Argument(ArgumentNode { id: "args".into(), argument: CommandArgument::GreedyString, custom_suggestion: None }),
            ..Default::default()
        });
    }
    ClientboundCommands { entries, root_index: 0 }.into_variant()
}
