//! Права: операторы (/op — всё можно) и группы с наборами прав. Файл perms.json рядом с сервером
//! (в панели — в папке сервера), правится командами и пишется сразу.
//!
//! Право — строка вида "gamemode", "edit", "edit.schem"; "*" — всё; "edit.*" — всё, что начинается с "edit.".
//! У игрока одна группа (нет — "default"); группа может наследовать другие (inherit).
use serde_json::{json, Map, Value};
use std::path::PathBuf;

/// Права команд сервера (их видит /group perms).
pub const KNOWN: &[(&str, &str)] = &[
    ("world", "/space"),
    ("earth", "/earth — мир «Земля» (только для проверок)"),
    ("build", "/build — мир построек (креатив, свой инвентарь)"),
    ("hobuild", "/hobuild — режим строителя с дальностью 100 блоков"),
    ("setspawn", "/setspawn — точка появления (станция-хаб)"),
    ("gamemode", "/gm"),
    ("tp", "/tp, /tphere, /y, /bench"),
    ("time", "/day, /night, /noon, /midnight, /time set|add"),
    ("weather", "/weather clear|rain"),
    ("heal", "/heal [ник]"),
    ("kill", "/kill [ник]"),
    ("clear", "/clear [ник] — очистить инвентарь"),
    ("kick", "/kick <ник> [причина]"),
    ("ban", "/ban <ник> [причина], /unban, /banlist"),
    ("say", "/say <текст> — объявление всем"),
    ("save", "/save"),
    ("ship", "/ship — корабли: spawn, remove, tp (call, store, info, list — всем)"),
    ("ship.admin", "/ship hurt, fit, give, list all — урон, модули, выдача кораблей"),
    ("navpoint", "/point — точки навигации: add, remove, move, info, color, list"),
    ("skills.admin", "/skills set|addxp|reset <ник> …, /skills <ник> — навыки игроков"),
    ("op", "/op, /deop"),
    ("group", "/group — группы и права"),
    ("edit", "редактор мира: //wand, //set, //copy, //paste…"),
    ("edit.schem", "//schem — сохранить/загрузить/удалить схемы"),
    ("item.admin", "/item give <ключ> [кол-во] [редкость 0..5], /item reload — свои предметы"),
    ("ruins.admin", "/ruin near|tp — найти руину на планете и телепортироваться к ней"),
    ("towers.admin", "/tower list|near|tp|hp|clear|reset — башни ИИ на планетах: зоны, прочность ядра, зачистка, заражение"),
    ("planet.admin", "/planet list|tp <имя> — миры планет (замкнутые плоские миры, wid 3…11)"),
    ("blocks.give", "/blocks give <материал|all> [кол-во] — строительные блоки (модуль building)"),
    ("credits.admin", "/credits give|take|set|reset и /balance <ник> — управление кредитами"),
    ("canvas", "/ui studio|list|delete — меню-холсты и рисование с GPT (модуль canvas)"),
    ("lobbyitems.admin", "/hotbar — закреплённые предметы лобби (модуль lobbyitems)"),
    ("stand.admin", "/stand — стойки для брони: редактор поз, брони и предметов (модуль stands)"),
    ("modes.admin", "/modes reload — перечитать modes.json (меню выбора режима)"),
];

pub struct Perms {
    path: PathBuf,
    ops: Vec<String>,
    /// группа → (права, наследует)
    groups: Map<String, Value>,
    /// ник (строчными) → группа
    players: Map<String, Value>,
}

impl Perms {
    pub fn load() -> Self {
        let path = PathBuf::from(std::env::var("MC189_PERMS").unwrap_or_else(|_| "perms.json".into()));
        let v: Value = std::fs::read(&path).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or(Value::Null);
        let mut p = Perms {
            path,
            ops: v["ops"].as_array().map(|a| a.iter().filter_map(|s| s.as_str().map(str::to_lowercase)).collect()).unwrap_or_default(),
            groups: v["groups"].as_object().cloned().unwrap_or_default(),
            players: v["players"].as_object().cloned().unwrap_or_default(),
        };
        if !p.groups.contains_key("default") {
            p.groups.insert("default".into(), json!({"perms": ["world"], "inherit": []}));
            p.save();
        }
        p
    }

    fn save(&self) {
        let v = json!({"ops": self.ops, "groups": self.groups, "players": self.players});
        let tmp = self.path.with_extension("tmp");
        if std::fs::write(&tmp, serde_json::to_vec_pretty(&v).unwrap()).is_ok() {
            let _ = std::fs::rename(&tmp, &self.path);
        }
    }

    pub fn is_op(&self, name: &str) -> bool {
        self.ops.contains(&name.to_lowercase())
    }

    pub fn group_of(&self, name: &str) -> String {
        self.players.get(&name.to_lowercase()).and_then(|g| g.as_str()).filter(|g| self.groups.contains_key(*g)).unwrap_or("default").to_string()
    }

    /// Все права группы с наследованием.
    fn group_perms(&self, g: &str, out: &mut Vec<String>, seen: &mut Vec<String>) {
        if seen.iter().any(|s| s == g) {
            return;
        }
        seen.push(g.to_string());
        let Some(gv) = self.groups.get(g) else { return };
        for p in gv["perms"].as_array().into_iter().flatten().filter_map(|s| s.as_str()) {
            out.push(p.to_string());
        }
        for i in gv["inherit"].as_array().into_iter().flatten().filter_map(|s| s.as_str()) {
            self.group_perms(i, out, seen);
        }
    }

    pub fn has(&self, name: &str, perm: &str) -> bool {
        if self.is_op(name) {
            return true;
        }
        let mut ps = Vec::new();
        self.group_perms(&self.group_of(name), &mut ps, &mut Vec::new());
        ps.iter().any(|p| p == "*" || p == perm || p.strip_suffix(".*").is_some_and(|pre| perm.starts_with(&format!("{pre}."))))
    }

    pub fn op(&mut self, name: &str, on: bool) -> bool {
        let n = name.to_lowercase();
        let was = self.ops.contains(&n);
        if on && !was {
            self.ops.push(n);
        } else if !on && was {
            self.ops.retain(|o| *o != n);
        }
        self.save();
        was != on
    }

    pub fn ops(&self) -> Vec<String> {
        self.ops.clone()
    }

    /// /group … — ответ текстом (строки). Права на саму команду проверяет вызывающий.
    pub fn command(&mut self, args: &[&str]) -> Vec<String> {
        let usage = vec![
            "§e/group list §7— группы".into(),
            "§e/group info <группа> §7— права и наследование".into(),
            "§e/group create|delete <группа>".into(),
            "§e/group add|remove <группа> <право> §7— право ('*' — всё, 'edit.*' — ветка)".into(),
            "§e/group inherit <группа> <от-группы> §7(повтор — убрать)".into(),
            "§e/group set <ник> <группа> §7— группа игрока".into(),
            "§e/group who <ник> §7— группа игрока, оператор ли".into(),
            "§e/group perms §7— какие права есть".into(),
        ];
        let g = args.get(1).map(|s| s.to_lowercase());
        let out: Vec<String> = match (args.first().copied().unwrap_or(""), g) {
            ("list", _) => self.groups.keys().map(|k| format!("§7- §f{k}")).collect(),
            ("perms", _) => KNOWN.iter().map(|(p, h)| format!("§f{p} §7— {h}")).collect(),
            ("info", Some(g)) => match self.groups.get(&g) {
                Some(v) => vec![format!("§f{g}: §7права {} наследует {}", v["perms"], v["inherit"])],
                None => vec!["§cНет такой группы".into()],
            },
            ("create", Some(g)) => {
                if self.groups.contains_key(&g) {
                    vec!["§cУже есть".into()]
                } else {
                    self.groups.insert(g.clone(), json!({"perms": [], "inherit": ["default"]}));
                    vec![format!("§aГруппа {g} создана (наследует default)")]
                }
            }
            ("delete", Some(g)) if g != "default" => match self.groups.remove(&g) {
                Some(_) => vec![format!("§aГруппа {g} удалена")],
                None => vec!["§cНет такой группы".into()],
            },
            (op @ ("add" | "remove"), Some(g)) => match (self.groups.get_mut(&g), args.get(2)) {
                (Some(v), Some(p)) => {
                    let list = v["perms"].as_array_mut().unwrap();
                    list.retain(|x| x.as_str() != Some(p));
                    if op == "add" {
                        list.push(json!(p));
                    }
                    vec![format!("§aГруппа {g}: {}", v["perms"])]
                }
                (None, _) => vec!["§cНет такой группы".into()],
                _ => vec!["§c/group add|remove <группа> <право>".into()],
            },
            ("inherit", Some(g)) => match args.get(2).map(|s| s.to_lowercase()) {
                Some(from) if self.groups.contains_key(&from) && from != g => match self.groups.get_mut(&g) {
                    Some(v) => {
                        let list = v["inherit"].as_array_mut().unwrap();
                        if list.iter().any(|x| x.as_str() == Some(&from)) {
                            list.retain(|x| x.as_str() != Some(&from));
                        } else {
                            list.push(json!(from));
                        }
                        vec![format!("§aГруппа {g} наследует {}", v["inherit"])]
                    }
                    None => vec!["§cНет такой группы".into()],
                },
                _ => vec!["§c/group inherit <группа> <от-группы>".into()],
            },
            ("set", Some(nick)) => match args.get(2).map(|s| s.to_lowercase()) {
                Some(grp) if self.groups.contains_key(&grp) => {
                    self.players.insert(nick.clone(), json!(grp));
                    vec![format!("§a{nick} теперь в группе {grp}")]
                }
                _ => vec!["§c/group set <ник> <группа> (группа должна быть)".into()],
            },
            ("who", Some(nick)) => vec![format!("§f{nick}: §7группа {}, оператор: {}", self.group_of(&nick), if self.is_op(&nick) { "да" } else { "нет" })],
            _ => return usage,
        };
        self.save();
        out
    }
}
