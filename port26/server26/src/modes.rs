//! Перенос server/src/modes.rs 1.8.9 без изменений логики (на 26 канал MC189|Modes → honoka:modes, loader26 рисует окно).
//! Меню выбора режима (docs/MODES-MENU.md): `modes.json` в папке сервера (MC189_MODES — другой путь; нет файла —
//! пишется пример) → игроку MC189|Modes (JSON), клиент рисует окно сам (loader ModeSelect). Клик — MC189|ModesC
//! (id режима): сервер проверяет, что меню открывал он, режим не закрыт и право есть, и запускает команду режима
//! от игрока («command») или от консоли («console»). `{player}` в команде — ник.
use serde_json::{json, Value};
use std::path::PathBuf;
use std::sync::{Arc, RwLock};

pub const EXAMPLE: &str = include_str!("../../../server/modes.example.json");
#[cfg_attr(not(test), allow(dead_code))]
/// Картинки значков в атласе клиента (tools/cut_menu_atlas.py); другое имя клиент рисует как «soon».
pub const ICONS: [&str; 12] = ["farm", "sword", "bed", "crafting", "cubes", "party", "pistol", "tnt", "pickaxe", "island", "rifle", "soon"];
pub const BADGES: [&str; 3] = ["new", "popular", "event"];
/// Предел сообщения плагина 1.8.9 — с запасом.
const MAX_BYTES: usize = 30000;

#[derive(Clone, Debug, PartialEq)]
pub enum Online {
    /// не показывать
    None,
    /// число из файла
    Fixed(i64),
    /// все игроки сервера
    Server,
    /// игроки мира (номер)
    World(usize),
}

#[derive(Clone, Debug)]
pub struct Mode {
    pub id: String,
    pub name: String,
    pub icon: String,
    pub color: String,
    pub badge: String,
    pub badge_text: String,
    pub desc: String,
    pub locked: bool,
    /// право, без которого режим не виден
    pub perm: Option<String>,
    pub command: Option<String>,
    pub console: Option<String>,
    pub online: Online,
}

#[derive(Clone, Debug)]
pub struct Cfg {
    pub title: String,
    pub modes: Vec<Mode>,
}

fn path() -> PathBuf {
    PathBuf::from(std::env::var("MC189_MODES").unwrap_or_else(|_| "modes.json".into()))
}

fn s(v: &Value, k: &str) -> String {
    v.get(k).and_then(Value::as_str).unwrap_or("").trim().to_string()
}

pub fn parse(text: &str) -> Result<Cfg, String> {
    let v: Value = serde_json::from_str(text).map_err(|e| format!("не JSON: {e}"))?;
    let title = match s(&v, "title") {
        t if t.is_empty() => "Выбор режима".to_string(),
        t => t,
    };
    let arr = v.get("modes").and_then(Value::as_array).ok_or("нет списка «modes»")?;
    let mut modes = Vec::new();
    for (i, m) in arr.iter().enumerate() {
        let id = s(m, "id");
        if id.is_empty() || id.len() > 64 {
            return Err(format!("режим №{}: пустой или длинный «id»", i + 1));
        }
        if modes.iter().any(|o: &Mode| o.id == id) {
            return Err(format!("режим «{id}» повторяется"));
        }
        let color = s(m, "color");
        if !color.is_empty() && !(color.len() == 7 && color.starts_with('#') && color[1..].chars().all(|c| c.is_ascii_hexdigit())) {
            return Err(format!("режим «{id}»: цвет «{color}» — нужен вид #RRGGBB"));
        }
        let badge = s(m, "badge");
        if !badge.is_empty() && !BADGES.contains(&badge.as_str()) {
            return Err(format!("режим «{id}»: ярлык «{badge}» — бывает {}", BADGES.join(", ")));
        }
        let icon = match s(m, "icon") {
            i if i.is_empty() => "soon".to_string(),
            i => i,
        };
        let online = match m.get("online") {
            None | Some(Value::Null) => Online::None,
            Some(Value::Number(n)) => Online::Fixed(n.as_i64().unwrap_or(0)),
            Some(Value::String(t)) if t == "server" => Online::Server,
            Some(Value::String(t)) if t.starts_with("world:") => {
                Online::World(t[6..].parse().map_err(|_| format!("режим «{id}»: online «{t}» — нужен world:<номер>"))?)
            }
            Some(o) => return Err(format!("режим «{id}»: online {o} — число, \"server\" или \"world:<номер>\"")),
        };
        let opt = |k: &str| Some(s(m, k)).filter(|t| !t.is_empty());
        let (command, console) = (opt("command").map(|c| c.trim_start_matches('/').to_string()), opt("console").map(|c| c.trim_start_matches('/').to_string()));
        // «Призон» (Paper-режим «одно окно» 26.3, команда `dual …`) на 26.4.1 не делаем: плитку клиенту 26 не показываем
        // и по клику не запускаем; общий modes.json с 1.8.9 при этом не меняется
        if [&command, &console].into_iter().flatten().any(|c| is_dual(c)) {
            continue;
        }
        modes.push(Mode {
            name: match s(m, "name") {
                n if n.is_empty() => id.clone(),
                n => n,
            },
            id,
            icon,
            color,
            badge,
            badge_text: s(m, "badge_text"),
            desc: s(m, "desc"),
            locked: m.get("locked").and_then(Value::as_bool).unwrap_or(false),
            perm: opt("perm"),
            command,
            console,
            online,
        });
    }
    Ok(Cfg { title, modes })
}

/// Команда режима «одно окно» 1.8.9 (MC189|Dual): `dual`, `dual paper`…
fn is_dual(cmd: &str) -> bool {
    cmd.split_whitespace().next().is_some_and(|w| w.eq_ignore_ascii_case("dual"))
}

static CFG: RwLock<Option<Arc<Cfg>>> = RwLock::new(None);

/// Настройка: при первом обращении — из файла (нет файла — пример пишется рядом с сервером).
pub fn get() -> Arc<Cfg> {
    if let Some(c) = CFG.read().unwrap().as_ref() {
        return c.clone();
    }
    let c = Arc::new(load().unwrap_or_else(|e| {
        println!("ВНИМАНИЕ: {} — {e}; меню режимов пустое до /modes reload", path().display());
        Cfg { title: "Выбор режима".into(), modes: Vec::new() }
    }));
    *CFG.write().unwrap() = Some(c.clone());
    c
}

fn load() -> Result<Cfg, String> {
    let p = path();
    if !p.exists() {
        let _ = std::fs::write(&p, EXAMPLE);
        println!("меню режимов: {} не было — записан пример", p.display());
    }
    let text = std::fs::read_to_string(&p).map_err(|e| e.to_string())?;
    parse(&text)
}

/// /modes reload: перечитать файл; ошибка — остаётся прежняя настройка.
pub fn reload() -> Result<usize, String> {
    let c = load()?;
    let n = c.modes.len();
    *CFG.write().unwrap() = Some(Arc::new(c));
    Ok(n)
}

/// Тело MC189|Modes для игрока: только видимые ему режимы, онлайн посчитан.
pub fn payload(cfg: &Cfg, can: impl Fn(&str) -> bool, credits: Option<i64>, total: usize, in_world: impl Fn(usize) -> usize) -> Vec<u8> {
    let mut list = Vec::new();
    for m in cfg.modes.iter().filter(|m| m.perm.as_deref().map_or(true, &can)) {
        let mut o = json!({ "id": m.id, "name": m.name, "icon": m.icon, "locked": m.locked });
        for (k, v) in [("color", &m.color), ("badge", &m.badge), ("badge_text", &m.badge_text), ("desc", &m.desc)] {
            if !v.is_empty() {
                o[k] = json!(v);
            }
        }
        match m.online {
            Online::None => {}
            Online::Fixed(n) => o["online"] = json!(n),
            Online::Server => o["online"] = json!(total),
            Online::World(w) => o["online"] = json!(in_world(w)),
        }
        list.push(o);
    }
    let mut v = json!({ "title": cfg.title, "online": total, "modes": list });
    if let Some(c) = credits {
        v["currency"] = json!(c);
    }
    let mut b = v.to_string().into_bytes();
    // слишком длинное — отрезаем хвост списка (клиент 1.8.9 не примет больше 32767 байт)
    while b.len() > MAX_BYTES && !v["modes"].as_array().unwrap().is_empty() {
        v["modes"].as_array_mut().unwrap().pop();
        b = v.to_string().into_bytes();
    }
    b
}

/// Что сделать по клику: Ok(None) — ничего (закрыт/нет команды), Ok(Some((от консоли?, строка))).
pub fn action(cfg: &Cfg, id: &str, player: &str, can: impl Fn(&str) -> bool) -> Result<Option<(bool, String)>, String> {
    let m = cfg.modes.iter().find(|m| m.id == id).ok_or_else(|| format!("нет режима «{id}»"))?;
    if m.perm.as_deref().is_some_and(|p| !can(p)) {
        return Err(format!("нет права на «{}»", m.id));
    }
    if m.locked {
        return Ok(None);
    }
    Ok(if let Some(c) = &m.console {
        Some((true, c.replace("{player}", player)))
    } else {
        m.command.as_ref().map(|c| (false, c.replace("{player}", player)))
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn example_parses() {
        let c = parse(EXAMPLE).unwrap();
        assert!(c.modes.len() >= 2);
        assert!(c.modes.iter().all(|m| ICONS.contains(&m.icon.as_str())));
        assert_eq!(c.modes[0].online, Online::Server);
        assert_eq!(action(&c, "sao", "Bob", |_| true).unwrap(), Some((false, "hub".into())));
        assert_eq!(action(&c, "cham", "Bob", |_| true).unwrap(), Some((false, "server cham".into())));
        assert_eq!(action(&c, "bedwars", "Bob", |_| true).unwrap(), None); // закрыт
        assert!(action(&c, "nope", "Bob", |_| true).is_err());
        // «Призон» (dual paper) в примере 1.8.9 есть, клиенту 26 — нет
        assert!(EXAMPLE.contains("dual paper"));
        assert!(c.modes.iter().all(|m| m.id != "paper"));
        assert!(action(&c, "paper", "Bob", |_| true).is_err());
        assert!(!String::from_utf8(payload(&c, |_| true, None, 1, |_| 0)).unwrap().contains("Призон"));
    }

    #[test]
    fn bad_config_rejected() {
        assert!(parse(r#"{"modes":[{"id":"a"},{"id":"a"}]}"#).is_err());
        assert!(parse(r##"{"modes":[{"id":"a","color":"red"}]}"##).is_err());
        assert!(parse(r#"{"modes":[{"id":"a","badge":"hot"}]}"#).is_err());
        assert!(parse(r#"{"modes":[{"id":"a","online":"world:x"}]}"#).is_err());
    }

    #[test]
    fn payload_filters_and_counts() {
        let c = parse(r#"{"title":"T","modes":[{"id":"a","online":"world:1","perm":"vip","console":"give {player} 1"},{"id":"b","online":5}]}"#).unwrap();
        let v: Value = serde_json::from_slice(&payload(&c, |_| false, Some(7), 3, |w| w * 10)).unwrap();
        assert_eq!(v["modes"].as_array().unwrap().len(), 1); // «a» скрыт без права
        assert_eq!(v["modes"][0]["online"], 5);
        assert_eq!(v["currency"], 7);
        let v: Value = serde_json::from_slice(&payload(&c, |_| true, None, 3, |w| w * 10)).unwrap();
        assert_eq!(v["modes"][0]["online"], 10);
        assert!(v.get("currency").is_none());
        assert_eq!(action(&c, "a", "Bob", |_| true).unwrap(), Some((true, "give Bob 1".into())));
        assert!(action(&c, "a", "Bob", |_| false).is_err());
    }
}
