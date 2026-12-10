//! Голограммы (docs/LOBBY.md §4): строки текста в мире. Хранятся в module/holograms/holograms.json,
//! показывает ядро (виртуальные сущности ABI 4). Цвета — & или §. Подстановки: {online} — игроков онлайн
//! (обновляется раз в секунду).
use mc189_module_api::*;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::sync::Mutex;

const FILE: &str = "module/holograms/holograms.json";
const PERM: &str = "holograms.admin";
const MAX_LINES: usize = 16;

#[derive(Serialize, Deserialize, Clone)]
struct Holo {
    world: u32,
    x: f64,
    y: f64,
    z: f64,
    lines: Vec<String>,
}

#[derive(Default)]
struct St {
    holos: BTreeMap<String, Holo>,
    handles: BTreeMap<String, u32>,
    online: usize,
    ticks: u64,
}

#[derive(Default)]
struct Holograms {
    st: Mutex<St>,
}

fn color(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut it = s.chars().peekable();
    while let Some(c) = it.next() {
        if c == '&' && it.peek().is_some_and(|n| n.is_ascii_hexdigit() || "klmnorKLMNOR".contains(*n)) {
            out.push('§');
        } else {
            out.push(c);
        }
    }
    out
}

fn valid_id(id: &str) -> bool {
    !id.is_empty() && id.len() <= 32 && id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

fn spec(h: &Holo, online: usize) -> String {
    let lines: Vec<String> = h.lines.iter().map(|l| color(l).replace("{online}", &online.to_string())).collect();
    serde_json::json!({ "type": "hologram", "world": h.world, "x": h.x, "y": h.y, "z": h.z, "lines": lines }).to_string()
}

fn load() -> Result<BTreeMap<String, Holo>, String> {
    match std::fs::read_to_string(FILE) {
        Ok(t) => serde_json::from_str(&t).map_err(|e| format!("{FILE}: {e}")),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(BTreeMap::new()),
        Err(e) => Err(format!("{FILE}: {e}")),
    }
}

fn save(h: &BTreeMap<String, Holo>) -> Result<(), String> {
    std::fs::create_dir_all("module/holograms").map_err(|e| e.to_string())?;
    let tmp = format!("{FILE}.tmp");
    std::fs::write(&tmp, serde_json::to_string_pretty(h).unwrap()).map_err(|e| e.to_string())?;
    std::fs::rename(&tmp, FILE).map_err(|e| e.to_string())
}

impl Holograms {
    /// Показать/обновить одну (ядро сравнивает и шлёт только изменения).
    fn show(&self, s: &Server, st: &mut St, id: &str) {
        let Some(h) = st.holos.get(id) else {
            if let Some(handle) = st.handles.remove(id) {
                s.entity_remove(handle);
            }
            return;
        };
        let sp = spec(h, st.online);
        match st.handles.get(id) {
            Some(&handle) if s.entity_update(handle, &sp) => {}
            _ => {
                if let Some(handle) = st.handles.remove(id) {
                    s.entity_remove(handle);
                }
                if let Some(handle) = s.entity_create(&sp) {
                    st.handles.insert(id.to_string(), handle);
                }
            }
        }
    }

    fn show_all(&self, s: &Server, st: &mut St) {
        for (_, h) in std::mem::take(&mut st.handles) {
            s.entity_remove(h);
        }
        let ids: Vec<String> = st.holos.keys().cloned().collect();
        for id in ids {
            self.show(s, st, &id);
        }
    }

    fn changed(&self, s: &Server, p: Player, st: &mut St, id: &str, msg: &str) {
        st.online = s.players().len();
        self.show(s, st, id);
        match save(&st.holos) {
            Ok(()) => s.send_message(p, &format!("§a{msg}")),
            Err(e) => s.send_message(p, &format!("§cНе сохранено: {e}")),
        };

    }
}

const HELP: &[&str] = &[
    "§e/holo create <id> <текст> §7— голограмма над тобой",
    "§e/holo add <id> <текст> §7— строка в конец",
    "§e/holo set <id> <номер> <текст> §7— заменить строку (с 1)",
    "§e/holo insert <id> <номер> <текст> §7— вставить строку",
    "§e/holo remove <id> <номер> §7— убрать строку",
    "§e/holo move <id> §7— сюда (над головой)",
    "§e/holo delete <id> §7| §e/holo list §7| §e/holo near §7| §e/holo reload",
    "§7Цвета: &a, &l … Подстановка: {online}",
];

impl Module for Holograms {
    fn enable(&self, s: &Server) {
        s.register_command("holo", "голограммы (админ)");
        let mut st = self.st.lock().unwrap();
        match load() {
            Ok(h) => st.holos = h,
            Err(e) => s.log(&format!("§c{e}")),
        }
        st.online = s.players().len();
        self.show_all(s, &mut st);
        s.log(&format!("голограмм: {}", st.holos.len()));
    }

    fn tick(&self, s: &Server) {
        let mut st = self.st.lock().unwrap();
        st.ticks += 1;
        if st.ticks % 20 != 0 {
            return;
        }
        let online = s.players().len();
        if online == st.online {
            return;
        }
        st.online = online;
        let ids: Vec<String> = st.holos.iter().filter(|(_, h)| h.lines.iter().any(|l| l.contains("{online}"))).map(|(k, _)| k.clone()).collect();
        for id in ids {
            self.show(s, &mut st, &id);
        }
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if name != "holo" && name != "hologram" {
            return false;
        }
        if !s.has_perm(p, PERM) {
            s.send_message(p, "§cНет прав (holograms.admin)");
            return true;
        }
        let a: Vec<&str> = args.split_whitespace().collect();
        let rest = |n: usize| -> String { args.split_whitespace().skip(n).collect::<Vec<_>>().join(" ") };
        let here = || s.player_pos(p).map(|pos| (pos.world, pos.x, pos.y + 2.4, pos.z));
        let mut st = self.st.lock().unwrap();
        match a.as_slice() {
            ["create", id, ..] if a.len() >= 3 => {
                if !valid_id(id) {
                    s.send_message(p, "§cid: латиница, цифры, _ и -, до 32");
                } else if st.holos.contains_key(*id) {
                    s.send_message(p, "§cТакая уже есть");
                } else if let Some((world, x, y, z)) = here() {
                    st.holos.insert(id.to_string(), Holo { world, x, y, z, lines: vec![rest(2)] });
                    self.changed(s, p, &mut st, id, &format!("Голограмма {id} создана"));
                } else {
                    s.send_message(p, "§cТолько в игре");
                }
            }
            ["add", id, ..] if a.len() >= 3 => match st.holos.get_mut(*id) {
                Some(h) if h.lines.len() < MAX_LINES => {
                    h.lines.push(rest(2));
                    self.changed(s, p, &mut st, id, "Строка добавлена");
                }
                Some(_) => {
                    s.send_message(p, &format!("§cНе больше {MAX_LINES} строк"));
                }
                None => {
                    s.send_message(p, "§cНет такой");
                }
            },
            [op @ ("set" | "insert"), id, n, ..] if a.len() >= 4 => {
                let text = rest(3);
                let Ok(n) = n.parse::<usize>() else {
                    s.send_message(p, "§cНомер строки — число с 1");
                    return true;
                };
                match st.holos.get_mut(*id) {
                    Some(h) if *op == "set" && (1..=h.lines.len()).contains(&n) => {
                        h.lines[n - 1] = text;
                        self.changed(s, p, &mut st, id, "Строка заменена");
                    }
                    Some(h) if *op == "insert" && (1..=h.lines.len() + 1).contains(&n) && h.lines.len() < MAX_LINES => {
                        h.lines.insert(n - 1, text);
                        self.changed(s, p, &mut st, id, "Строка вставлена");
                    }
                    Some(_) => {
                        s.send_message(p, "§cНет такой строки");
                    }
                    None => {
                        s.send_message(p, "§cНет такой");
                    }
                }
            }
            ["remove", id, n] => {
                let n = n.parse::<usize>().unwrap_or(0);
                match st.holos.get_mut(*id) {
                    Some(h) if (1..=h.lines.len()).contains(&n) && h.lines.len() > 1 => {
                        h.lines.remove(n - 1);
                        self.changed(s, p, &mut st, id, "Строка убрана");
                    }
                    Some(_) => {
                        s.send_message(p, "§cНет такой строки (последнюю не убрать — /holo delete)");
                    }
                    None => {
                        s.send_message(p, "§cНет такой");
                    }
                }
            }
            ["move", id] => match (st.holos.contains_key(*id), here()) {
                (true, Some((world, x, y, z))) => {
                    let h = st.holos.get_mut(*id).unwrap();
                    (h.world, h.x, h.y, h.z) = (world, x, y, z);
                    self.changed(s, p, &mut st, id, "Перенесена");
                }
                _ => {
                    s.send_message(p, "§cНет такой");
                }
            },
            ["delete", id] => {
                if st.holos.remove(*id).is_some() {
                    self.changed(s, p, &mut st, id, &format!("Голограмма {id} удалена"));
                } else {
                    s.send_message(p, "§cНет такой");
                }
            }
            ["list"] => {
                s.send_message(p, &format!("§6Голограммы ({}):", st.holos.len()));
                for (id, h) in &st.holos {
                    s.send_message(p, &format!("§e{id} §7мир {} {:.0} {:.0} {:.0} — {}", h.world, h.x, h.y, h.z, color(&h.lines[0])));
                }
            }
            ["near"] => {
                let Some(pos) = s.player_pos(p) else { return true };
                let mut v: Vec<(f64, &String)> = st
                    .holos
                    .iter()
                    .filter(|(_, h)| h.world == pos.world)
                    .map(|(id, h)| (((h.x - pos.x).powi(2) + (h.z - pos.z).powi(2)).sqrt(), id))
                    .collect();
                v.sort_by(|a, b| a.0.total_cmp(&b.0));
                for (d, id) in v.into_iter().take(5) {
                    s.send_message(p, &format!("§e{id} §7— {d:.1} бл."));
                }
            }
            ["reload"] => match load() {
                Ok(h) => {
                    st.holos = h;
                    self.show_all(s, &mut st);
                    s.send_message(p, &format!("§aПеречитано: {}", st.holos.len()));
                }
                Err(e) => {
                    s.send_message(p, &format!("§c{e}"));
                }
            },
            _ => {
                for l in HELP {
                    s.send_message(p, l);
                }
            }
        }
        true
    }
}

module!(Holograms, "holograms", "0.1.0");

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn colors() {
        assert_eq!(color("&aЗелёный &lжирный & и&z"), "§aЗелёный §lжирный & и&z");
    }
    #[test]
    fn spec_has_online() {
        let h = Holo { world: 0, x: 1.0, y: 2.0, z: 3.0, lines: vec!["Онлайн: {online}".into()] };
        assert!(spec(&h, 7).contains("Онлайн: 7"));
    }
}
