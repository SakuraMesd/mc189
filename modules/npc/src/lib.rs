//! НПС (docs/LOBBY.md §5): «игроки» лобби со скином, подписью над головой, предметом в руке и действиями по клику.
//! Хранятся в module/npc/npcs.json, показывает ядро (виртуальные сущности ABI 4). Скин — ник игрока (ядро сохраняет
//! его PNG в module/npc/skins/) или свой файл в module/npc/. Модель Blockbench — поле model (docs/LOBBY.md §7).
use mc189_module_api::*;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::sync::Mutex;

const FILE: &str = "module/npc/npcs.json";
const PERM: &str = "npc.admin";

#[derive(Serialize, Deserialize, Clone, Default)]
struct Npc {
    world: u32,
    x: f64,
    y: f64,
    z: f64,
    #[serde(default)]
    yaw: f32,
    #[serde(default)]
    pitch: f32,
    #[serde(default)]
    lines: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    skin_player: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    skin_file: Option<String>,
    #[serde(default)]
    slim: bool,
    #[serde(default = "yes")]
    look: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    hand: Option<Hand>,
    /// модель Blockbench: module/npc/models/<model>.bbmodel (docs/LOBBY.md §7)
    #[serde(default, skip_serializing_if = "String::is_empty")]
    model: String,
    #[serde(default = "one", skip_serializing_if = "is_one")]
    model_scale: f32,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    model_anim: String,
    /// действия по ПКМ: "msg:<текст>", "cmd:<команда от игрока>", "console:<команда консоли>"; {player} — ник
    #[serde(default)]
    actions: Vec<String>,
}

#[derive(Serialize, Deserialize, Clone, Copy)]
struct Hand {
    id: i16,
    #[serde(default)]
    damage: i16,
}

fn yes() -> bool {
    true
}

fn one() -> f32 {
    1.0
}

fn is_one(v: &f32) -> bool {
    *v == 1.0
}

#[derive(Default)]
struct St {
    npcs: BTreeMap<String, Npc>,
    handles: BTreeMap<String, u32>,
}

#[derive(Default)]
struct Npcs {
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

fn spec(n: &Npc) -> String {
    let mut v = serde_json::json!({
        "type": "npc", "world": n.world, "x": n.x, "y": n.y, "z": n.z, "yaw": n.yaw, "pitch": n.pitch,
        "lines": n.lines.iter().map(|l| color(l)).collect::<Vec<_>>(), "look": n.look, "slim": n.slim,
    });
    if let Some(sp) = &n.skin_player {
        v["skin_player"] = sp.clone().into();
    }
    if let Some(f) = &n.skin_file {
        v["skin_file"] = f.clone().into();
    }
    if let Some(h) = n.hand {
        v["hand"] = serde_json::json!({ "id": h.id, "damage": h.damage });
    }
    if !n.model.is_empty() {
        v["model"] = n.model.clone().into();
        v["model_scale"] = n.model_scale.into();
        if !n.model_anim.is_empty() {
            v["model_anim"] = n.model_anim.clone().into();
        }
    }
    v.to_string()
}

fn load() -> Result<BTreeMap<String, Npc>, String> {
    match std::fs::read_to_string(FILE) {
        Ok(t) => serde_json::from_str(&t).map_err(|e| format!("{FILE}: {e}")),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(BTreeMap::new()),
        Err(e) => Err(format!("{FILE}: {e}")),
    }
}

fn save(n: &BTreeMap<String, Npc>) -> Result<(), String> {
    std::fs::create_dir_all("module/npc").map_err(|e| e.to_string())?;
    let tmp = format!("{FILE}.tmp");
    std::fs::write(&tmp, serde_json::to_string_pretty(n).unwrap()).map_err(|e| e.to_string())?;
    std::fs::rename(&tmp, FILE).map_err(|e| e.to_string())
}

/// Действие с подстановкой ника: (вид, текст).
fn action(a: &str, player: &str) -> Option<(&'static str, String)> {
    let (k, t) = a.split_once(':')?;
    let t = t.trim().replace("{player}", player);
    match k {
        "msg" => Some(("msg", color(&t))),
        "cmd" => Some(("cmd", t)),
        "console" => Some(("console", t)),
        _ => None,
    }
}

impl Npcs {
    fn show(&self, s: &Server, st: &mut St, id: &str) {
        let Some(n) = st.npcs.get(id) else {
            if let Some(h) = st.handles.remove(id) {
                s.entity_remove(h);
            }
            return;
        };
        let sp = spec(n);
        match st.handles.get(id) {
            Some(&h) if s.entity_update(h, &sp) => {}
            _ => {
                if let Some(h) = st.handles.remove(id) {
                    s.entity_remove(h);
                }
                match s.entity_create(&sp) {
                    Some(h) => {
                        st.handles.insert(id.to_string(), h);
                    }
                    None => s.log(&format!("§cНПС {id}: ядро не приняло описание (см. журнал)")),
                }
            }
        }
    }

    fn show_all(&self, s: &Server, st: &mut St) {
        for (_, h) in std::mem::take(&mut st.handles) {
            s.entity_remove(h);
        }
        let ids: Vec<String> = st.npcs.keys().cloned().collect();
        for id in ids {
            self.show(s, st, &id);
        }
    }

    fn changed(&self, s: &Server, p: Player, st: &mut St, id: &str, msg: &str) {
        self.show(s, st, id);
        match save(&st.npcs) {
            Ok(()) => s.send_message(p, &format!("§a{msg}")),
            Err(e) => s.send_message(p, &format!("§cНе сохранено: {e}")),
        };
    }
}

const HELP: &[&str] = &[
    "§e/npc create <id> [подпись] §7— НПС на твоём месте, смотрит как ты",
    "§e/npc move <id> §7— сюда | §e/npc delete <id> §7| §e/npc list §7| §e/npc near §7| §e/npc reload",
    "§e/npc line <id> add|set <n>|remove <n> [текст] §7— подпись над головой",
    "§e/npc skin <id> <ник> §7— скин игрока (запоминается) | §e/npc skinfile <id> <файл.png> [slim]",
    "§e/npc look <id> on|off §7— смотреть на игрока | §e/npc hand <id> §7— твой предмет в руке ему (пусто — убрать)",
    "§e/npc action <id> add msg:|cmd:|console:<текст> §7| §e/npc action <id> list|clear",
    "§e/npc model <id> <модель|-> [масштаб] [анимация] §7— модель Blockbench (module/npc/models/<модель>.bbmodel), анимация по умолчанию idle",
    "§7Цвета: &a … Подстановка в действиях: {player}",
];

impl Module for Npcs {
    fn enable(&self, s: &Server) {
        s.register_command("npc", "НПС (админ)");
        let mut st = self.st.lock().unwrap();
        match load() {
            Ok(n) => st.npcs = n,
            Err(e) => s.log(&format!("§c{e}")),
        }
        self.show_all(s, &mut st);
        s.log(&format!("НПС: {}", st.npcs.len()));
    }

    fn entity_click(&self, s: &Server, p: Player, handle: u32, act: u32) -> bool {
        if act != click::RIGHT {
            return true;
        }
        let actions = {
            let st = self.st.lock().unwrap();
            let Some(id) = st.handles.iter().find(|(_, h)| **h == handle).map(|(id, _)| id.clone()) else { return false };
            st.npcs.get(&id).map(|n| n.actions.clone()).unwrap_or_default()
        };
        let name = s.player_name(p).unwrap_or_default();
        for a in actions {
            match action(&a, &name) {
                Some(("msg", t)) => {
                    s.send_message(p, &t);
                }
                Some(("cmd", t)) => {
                    s.run_command(Some(p), &t);
                }
                Some(("console", t)) => {
                    s.run_command(None, &t);
                }
                _ => {}
            }
        }
        true
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if name != "npc" {
            return false;
        }
        if !s.has_perm(p, PERM) {
            s.send_message(p, "§cНет прав (npc.admin)");
            return true;
        }
        let a: Vec<&str> = args.split_whitespace().collect();
        let rest = |n: usize| -> String { args.split_whitespace().skip(n).collect::<Vec<_>>().join(" ") };
        let mut st = self.st.lock().unwrap();
        let msg = |t: &str| {
            s.send_message(p, t);
        };
        // проверка id для команд с существующим НПС
        if let Some(id) = a.get(1) {
            if !matches!(a[0], "create") && !st.npcs.contains_key(*id) && !matches!(a[0], "list" | "near" | "reload") {
                msg("§cНет такого НПС (/npc list)");
                return true;
            }
        }
        match a.as_slice() {
            ["create", id, ..] => {
                if !valid_id(id) {
                    msg("§cid: латиница, цифры, _ и -, до 32");
                } else if st.npcs.contains_key(*id) {
                    msg("§cТакой уже есть");
                } else if let Some(pos) = s.player_pos(p) {
                    let label = rest(2);
                    let n = Npc {
                        world: pos.world,
                        x: pos.x,
                        y: pos.y,
                        z: pos.z,
                        yaw: pos.yaw,
                        pitch: 0.0,
                        lines: if label.is_empty() { vec![format!("&e{id}")] } else { vec![label] },
                        look: true,
                        ..Default::default()
                    };
                    st.npcs.insert(id.to_string(), n);
                    self.changed(s, p, &mut st, id, &format!("НПС {id} создан. Скин: /npc skin {id} <ник>, действие: /npc action {id} add …"));
                } else {
                    msg("§cТолько в игре");
                }
            }
            ["move", id] => {
                if let Some(pos) = s.player_pos(p) {
                    let n = st.npcs.get_mut(*id).unwrap();
                    (n.world, n.x, n.y, n.z, n.yaw) = (pos.world, pos.x, pos.y, pos.z, pos.yaw);
                    self.changed(s, p, &mut st, id, "Перенесён");
                }
            }
            ["delete", id] => {
                st.npcs.remove(*id);
                self.changed(s, p, &mut st, id, &format!("НПС {id} удалён"));
            }
            ["line", id, "add", ..] if a.len() >= 4 => {
                st.npcs.get_mut(*id).unwrap().lines.push(rest(3));
                self.changed(s, p, &mut st, id, "Строка добавлена");
            }
            ["line", id, op @ ("set" | "remove"), n, ..] => {
                let n = n.parse::<usize>().unwrap_or(0);
                let text = rest(4);
                let npc = st.npcs.get_mut(*id).unwrap();
                if !(1..=npc.lines.len()).contains(&n) {
                    msg("§cНет такой строки (с 1)");
                } else {
                    if *op == "set" {
                        npc.lines[n - 1] = text;
                    } else {
                        npc.lines.remove(n - 1);
                    }
                    self.changed(s, p, &mut st, id, "Подпись изменена");
                }
            }
            ["skin", id, nick] => {
                let n = st.npcs.get_mut(*id).unwrap();
                n.skin_player = Some(nick.to_string());
                n.skin_file = None;
                self.changed(s, p, &mut st, id, &format!("Скин {nick} (если {nick} не в сети и скин не сохранён — обычный)"));
            }
            ["skinfile", id, file, more @ ..] => {
                let n = st.npcs.get_mut(*id).unwrap();
                n.skin_file = Some(file.to_string());
                n.skin_player = None;
                n.slim = more.first() == Some(&"slim");
                self.changed(s, p, &mut st, id, &format!("Скин из module/npc/{file}"));
            }
            ["look", id, v @ ("on" | "off")] => {
                st.npcs.get_mut(*id).unwrap().look = *v == "on";
                self.changed(s, p, &mut st, id, "Готово");
            }
            ["hand", id] => {
                let held = s.player_info(p).and_then(|i| s.get_slot(p, 36 + i.held as i32)).filter(|it| !it.is_empty());
                st.npcs.get_mut(*id).unwrap().hand = held.map(|it| Hand { id: it.id, damage: it.damage });
                self.changed(s, p, &mut st, id, if held.is_some() { "Предмет в руке выдан" } else { "Рука пуста" });
            }
            ["model", id, m, more @ ..] => {
                let n = st.npcs.get_mut(*id).unwrap();
                if *m == "-" {
                    n.model.clear();
                } else {
                    n.model = m.to_string();
                    n.model_scale = more.first().and_then(|v| v.parse().ok()).filter(|v: &f32| *v > 0.04 && *v <= 16.0).unwrap_or(1.0);
                    n.model_anim = more.get(1).map(|a| a.to_string()).unwrap_or_default();
                }
                let txt = if n.model.is_empty() { "Модель убрана".to_string() } else { format!("Модель {m} (файл module/npc/models/{m}.bbmodel; если не появилась — ошибка в журнале сервера)") };
                self.changed(s, p, &mut st, id, &txt);
            }
            ["action", id, "add", ..] if a.len() >= 4 => {
                let t = rest(3);
                if action(&t, "x").is_none() {
                    msg("§cНачни с msg:, cmd: или console:");
                } else {
                    st.npcs.get_mut(*id).unwrap().actions.push(t);
                    self.changed(s, p, &mut st, id, "Действие добавлено");
                }
            }
            ["action", id, "clear"] => {
                st.npcs.get_mut(*id).unwrap().actions.clear();
                self.changed(s, p, &mut st, id, "Действия убраны");
            }
            ["action", id, "list"] => {
                for (i, a) in st.npcs[*id].actions.iter().enumerate() {
                    msg(&format!("§e{}. §f{a}", i + 1));
                }
            }
            ["list"] => {
                msg(&format!("§6НПС ({}):", st.npcs.len()));
                for (id, n) in &st.npcs {
                    msg(&format!("§e{id} §7мир {} {:.0} {:.0} {:.0}, действий {}", n.world, n.x, n.y, n.z, n.actions.len()));
                }
            }
            ["near"] => {
                let Some(pos) = s.player_pos(p) else { return true };
                let mut v: Vec<(f64, &String)> = st
                    .npcs
                    .iter()
                    .filter(|(_, n)| n.world == pos.world)
                    .map(|(id, n)| (((n.x - pos.x).powi(2) + (n.z - pos.z).powi(2)).sqrt(), id))
                    .collect();
                v.sort_by(|a, b| a.0.total_cmp(&b.0));
                for (d, id) in v.into_iter().take(5) {
                    msg(&format!("§e{id} §7— {d:.1} бл."));
                }
            }
            ["reload"] => match load() {
                Ok(n) => {
                    st.npcs = n;
                    self.show_all(s, &mut st);
                    msg(&format!("§aПеречитано: {}", st.npcs.len()));
                }
                Err(e) => msg(&format!("§c{e}")),
            },
            _ => {
                for l in HELP {
                    msg(l);
                }
            }
        }
        true
    }
}

module!(Npcs, "npc", "0.1.0");

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn actions_parse() {
        assert_eq!(action("cmd: case open gold", "Bob"), Some(("cmd", "case open gold".into())));
        assert_eq!(action("console:credits give {player} 5", "Bob"), Some(("console", "credits give Bob 5".into())));
        assert_eq!(action("msg:&aПривет, {player}", "Bob"), Some(("msg", "§aПривет, Bob".into())));
        assert!(action("tp 1 2 3", "Bob").is_none());
    }
    #[test]
    fn spec_roundtrip() {
        let n = Npc { world: 0, x: 1.0, y: 4.0, z: 2.0, lines: vec!["&eГид".into()], skin_player: Some("Steve".into()), look: true, ..Default::default() };
        let v: serde_json::Value = serde_json::from_str(&spec(&n)).unwrap();
        assert_eq!(v["type"], "npc");
        assert_eq!(v["lines"][0], "§eГид");
        assert_eq!(v["skin_player"], "Steve");
    }
}
