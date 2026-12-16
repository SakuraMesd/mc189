//! Предметы лобби (docs/LOBBY-ITEMS.md): компас, сундук и прочее в хотбаре — выдаются при входе, их нельзя выбросить или
//! переложить, ПКМ выполняет действие. За тем, чтобы они лежали на месте, следит ядро (ABI 10, lock_items): в творческом
//! их можно двигать и убирать, в выживании и приключении они снова появляются.
//!
//! Настройка — `module/lobbyitems/config.json`, в игре — `/hotbar` (право `lobbyitems.admin`).
use mc189_module_api::*;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::Mutex;
use std::time::{Duration, Instant};

const DIR: &str = "module/lobbyitems";
const FILE: &str = "module/lobbyitems/config.json";
const PERM: &str = "lobbyitems.admin";
/// Держат ПКМ — клиент шлёт его 5 раз в секунду, а по блоку ещё и дважды: действие — не чаще.
const GAP: Duration = Duration::from_millis(400);

#[derive(Clone, Default)]
struct Cfg {
    enabled: bool,
    items: Vec<Value>,
}

#[derive(Default)]
struct LobbyItems {
    cfg: Mutex<Cfg>,
    used: Mutex<HashMap<Player, Instant>>,
}

fn color(s: &str) -> String {
    let c: Vec<char> = s.chars().collect();
    (0..c.len()).map(|i| if c[i] == '&' && c.get(i + 1).is_some_and(|n| "0123456789abcdefklmnor".contains(*n)) { '§' } else { c[i] }).collect()
}

/// Без файла: включено везде, кроме мини-режима «Хамелеон» — там в хотбаре свои предметы.
fn default_cfg() -> Value {
    let cham = std::fs::read("module/chameleon/config.json").ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()).is_some_and(|v| v["enabled"] == true);
    json!({ "enabled": !cham, "items": [
        { "slot": 1, "id": 345, "name": "&b&lВыбор режима &7(ПКМ)", "lore": ["&7Нажмите правой кнопкой,", "&7чтобы выбрать, во что играть"], "action": "cmd:modes" },
        { "slot": 5, "id": 54, "name": "&6&lКейсы &7(ПКМ)", "lore": ["&7Открыть кейс с наградами"], "action": "cmd:case open common" },
    ]})
}

fn check_action(a: &str) -> Result<(), String> {
    match a.split_once(':') {
        Some(("cmd" | "msg", t)) if !t.trim().is_empty() && a.len() <= 250 => Ok(()),
        _ if a.is_empty() => Ok(()),
        _ => Err(format!("действие «{a}»: нужно cmd:<команда> или msg:<текст>")),
    }
}

fn parse(v: &Value) -> Result<Cfg, String> {
    let items = v["items"].as_array().ok_or("нет списка items")?.clone();
    for (i, it) in items.iter().enumerate() {
        let n = it["slot"].as_u64().filter(|s| (1..=9).contains(s)).ok_or(format!("предмет {}: slot — 1…9", i + 1))?;
        if items[..i].iter().any(|o| o["slot"].as_u64() == Some(n)) {
            return Err(format!("ячейка {n} занята дважды"));
        }
        let id = it["id"].as_i64().unwrap_or(0);
        if it["head"].as_str().is_none() && (!(1..=32000).contains(&id) || (5000..=5999).contains(&id)) {
            return Err(format!("ячейка {n}: нужен id предмета (свои предметы 5000…5999 закрепить нельзя)"));
        }
        check_action(it["action"].as_str().unwrap_or("")).map_err(|e| format!("ячейка {n}: {e}"))?;
    }
    Ok(Cfg { enabled: v["enabled"].as_bool().unwrap_or(true), items })
}

fn load() -> Result<Cfg, String> {
    match std::fs::read(FILE) {
        Ok(b) => parse(&serde_json::from_slice(&b).map_err(|e| format!("{FILE}: {e}"))?),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            let v = default_cfg();
            save(&v)?;
            parse(&v)
        }
        Err(e) => Err(format!("{FILE}: {e}")),
    }
}

fn save(v: &Value) -> Result<(), String> {
    let tmp = format!("{FILE}.tmp");
    std::fs::create_dir_all(DIR)
        .and_then(|_| std::fs::write(&tmp, serde_json::to_vec_pretty(v).unwrap_or_default()))
        .and_then(|_| std::fs::rename(&tmp, FILE))
        .map_err(|e| format!("{FILE} не записан: {e}"))
}

/// Описание для ядра (ячейки с 0, цвета — §). Порядок — как в настройке: по номеру находим действие.
fn spec(c: &Cfg) -> String {
    if !c.enabled {
        return "[]".into();
    }
    Value::Array(c.items.iter().map(|i| {
        let lore: Vec<String> = i["lore"].as_array().into_iter().flatten().filter_map(Value::as_str).map(color).collect();
        json!({ "slot": i["slot"].as_u64().unwrap_or(1) - 1, "id": i["id"], "damage": i["damage"], "name": color(i["name"].as_str().unwrap_or("")), "lore": lore, "glow": i["glow"], "head": i["head"] })
    }).collect())
    .to_string()
}

impl LobbyItems {
    fn give_all(&self, s: &Server) {
        let sp = spec(&self.cfg.lock().unwrap());
        for p in s.players() {
            s.lock_items(p, &sp);
        }
    }

    /// Записать новую настройку и сразу показать всем.
    fn set(&self, s: &Server, c: Cfg) -> Result<(), String> {
        let v = json!({ "enabled": c.enabled, "items": c.items });
        let c = parse(&v)?;
        save(&v)?;
        *self.cfg.lock().unwrap() = c;
        self.give_all(s);
        Ok(())
    }

    fn admin(&self, s: &Server, p: Player, a: &[&str]) -> Result<String, String> {
        let mut c = self.cfg.lock().unwrap().clone();
        let slot = |t: &str| t.parse::<u64>().ok().filter(|n| (1..=9).contains(n)).ok_or("§cЯчейка — число от 1 до 9".to_string());
        match a {
            ["list"] | [] => {
                let mut t = format!("§6Предметы лобби ({}):", if c.enabled { "включены" } else { "§cвыключены§6" });
                for i in &c.items {
                    t += &format!("\n§e{} §f{} §7— {}", i["slot"], color(i["name"].as_str().unwrap_or("?")), i["action"].as_str().filter(|a| !a.is_empty()).unwrap_or("без действия"));
                }
                Ok(t + "\n§7/hotbar set <1-9> <команда> — предмет из руки | name <1-9> <название> | remove <1-9> | on|off | reload")
            }
            [v @ ("on" | "off")] => {
                c.enabled = *v == "on";
                self.set(s, c)?;
                Ok(format!("§aПредметы лобби {}", if *v == "on" { "включены" } else { "выключены" }))
            }
            ["reload"] => {
                *self.cfg.lock().unwrap() = load()?;
                self.give_all(s);
                Ok("§aНастройка перечитана".into())
            }
            ["remove", n] => {
                let n = slot(n)?;
                let was = c.items.len();
                c.items.retain(|i| i["slot"].as_u64() != Some(n));
                if c.items.len() == was {
                    return Err(format!("§cВ ячейке {n} ничего не закреплено"));
                }
                self.set(s, c)?;
                Ok(format!("§aЯчейка {n} освобождена"))
            }
            ["name", n, name @ ..] if !name.is_empty() => {
                let n = slot(n)?;
                let it = c.items.iter_mut().find(|i| i["slot"].as_u64() == Some(n)).ok_or(format!("§cВ ячейке {n} ничего не закреплено"))?;
                it["name"] = json!(name.join(" "));
                self.set(s, c)?;
                Ok("§aНазвание изменено".into())
            }
            ["set", n, cmd @ ..] if !cmd.is_empty() => {
                let n = slot(n)?;
                let held = s.player_info(p).ok_or("§cТолько из игры")?.held;
                let it = s.get_slot(p, 36 + held as i32).filter(|i| !i.is_empty()).ok_or("§cВозьмите в руку предмет, который закрепить")?;
                // «/modes» и «modes» — команда; «msg:…» — текст
                let cmd = cmd.join(" ");
                let action = if cmd.starts_with("msg:") || cmd.starts_with("cmd:") { cmd } else { format!("cmd:{}", cmd.trim_start_matches('/')) };
                let name = c.items.iter().find(|i| i["slot"].as_u64() == Some(n)).map(|i| i["name"].clone()).unwrap_or(json!("&bПредмет &7(ПКМ)"));
                c.items.retain(|i| i["slot"].as_u64() != Some(n));
                c.items.push(json!({ "slot": n, "id": it.id, "damage": it.damage, "name": name, "lore": [], "action": action }));
                c.items.sort_by_key(|i| i["slot"].as_u64());
                self.set(s, c)?;
                Ok(format!("§aПредмет закреплён в ячейке {n}. §7Название: /hotbar name {n} &bТекст"))
            }
            _ => Err("§7/hotbar list | set <1-9> <команда> | name <1-9> <название> | remove <1-9> | on|off | reload".into()),
        }
    }
}

impl Module for LobbyItems {
    fn enable(&self, s: &Server) {
        s.register_command("hotbar", "предметы лобби в хотбаре");
        match load() {
            Ok(c) => *self.cfg.lock().unwrap() = c,
            Err(e) => s.log(&e),
        }
        self.give_all(s); // модуль перезагрузили на ходу
    }

    fn join(&self, s: &Server, p: Player) {
        let sp = spec(&self.cfg.lock().unwrap());
        s.lock_items(p, &sp);
    }

    fn quit(&self, _s: &Server, p: Player) {
        self.used.lock().unwrap().remove(&p);
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if name != "hotbar" {
            return false;
        }
        if !s.has_perm(p, PERM) {
            s.send_message(p, "§cНет прав");
            return true;
        }
        let a: Vec<&str> = args.split_whitespace().collect();
        let t = self.admin(s, p, &a).unwrap_or_else(|e| if e.starts_with('§') { e } else { format!("§c{e}") });
        for l in t.lines() {
            s.send_message(p, l);
        }
        true
    }

    /// ПКМ закреплённым предметом — действие; обычный компас игрока ничего не делает.
    fn use_item(&self, s: &Server, p: Player, kind: u32, slot: i32, _item: Item) -> bool {
        if kind != use_kind::RIGHT {
            return false;
        }
        let Some(i) = s.locked_at(p, slot) else { return false };
        let Some(action) = self.cfg.lock().unwrap().items.get(i).and_then(|i| i["action"].as_str().map(str::to_string)) else { return true };
        {
            let mut u = self.used.lock().unwrap();
            let now = Instant::now();
            if u.get(&p).is_some_and(|t| now - *t < GAP) {
                u.insert(p, now); // держит кнопку — ждём, пока отпустит
                return true;
            }
            u.insert(p, now);
        }
        match action.split_once(':') {
            Some(("cmd", c)) => {
                s.run_command(Some(p), c.trim().trim_start_matches('/'));
            }
            Some(("msg", t)) => {
                s.send_message(p, &color(t));
            }
            _ => {}
        }
        true
    }
}

module!(LobbyItems, "lobbyitems", "0.1.0");

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn default_is_valid() {
        let c = parse(&default_cfg()).unwrap();
        let v: Value = serde_json::from_str(&spec(&c)).unwrap();
        assert_eq!((v[0]["slot"].as_u64(), v[1]["slot"].as_u64()), (Some(0), Some(4)));
        assert!(v[0]["name"].as_str().unwrap().starts_with("§b§lВыбор"));
        assert_eq!(spec(&Cfg { enabled: false, ..c }), "[]");
    }

    #[test]
    fn mistakes() {
        for s in [r#"{"items":[{"slot":0,"id":1}]}"#, r#"{"items":[{"slot":1,"id":1},{"slot":1,"id":2}]}"#, r#"{"items":[{"slot":1,"id":5100}]}"#, r#"{"items":[{"slot":1,"id":1,"action":"op me"}]}"#, "{}"] {
            assert!(parse(&serde_json::from_str(s).unwrap()).is_err(), "{s}");
        }
    }
}
