//! Головы (docs/HEADS.md): меню с категориями, страницами и поиском, как у HeadDatabase. База — `heads/heads.json`
//! в папке сервера (TheSilentPro/heads, CC0: 86 тыс. голов, категории и метки); её же читает ядро, чтобы рисовать
//! картинки. Клик по голове — она в инвентарь (ABI 8, give_head).
//!
//! `/heads` — категории, `/heads <слово>` — поиск по названию и меткам. Кому можно брать — `module/heads/config.json`:
//! `{"perm": null}` (всем) или имя права.
use mc189_module_api::*;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant};

const DB: &str = "heads/heads.json";
const CONFIG: &str = "module/heads/config.json";
const PAGE: usize = 45;
/// Выбор головы в окне клиента (редактор стоек): запрос {q, cat, page, n} → список [[хэш, название], …].
const CH_Q: &str = "MC189|HeadQ";
const CH_L: &str = "MC189|HeadL";
/// (английское имя в базе, русское, голова-обложка по названию)
const CATS: &[(&str, &str, &str)] = &[
    ("Alphabet", "Буквы и цифры", "Oak Wood A"),
    ("Animals", "Животные", "Cat"),
    ("Blocks", "Блоки", "Grass Block"),
    ("Decoration", "Декор", "Present"),
    ("Food & Drinks", "Еда и напитки", "Cake"),
    ("Humans", "Люди", "Pilot"),
    ("Humanoid", "Человекоподобные", "Robot"),
    ("Miscellaneous", "Разное", "Globe"),
    ("Monsters", "Монстры", "Zombie"),
    ("Plants", "Растения", "Melon"),
];

struct Head {
    name: String,
    hash: String,
    cat: usize,
    /// название и метки строчными — для поиска
    find: String,
}

#[derive(Default)]
struct Db {
    heads: Vec<Head>,
    /// номера голов по категориям
    by_cat: Vec<Vec<usize>>,
    /// обложки категорий
    covers: Vec<Option<usize>>,
}

fn load() -> Result<Db, String> {
    let b = std::fs::read(DB).map_err(|e| format!("{DB}: {e} — положите базу голов (docs/HEADS.md)"))?;
    let v: Value = serde_json::from_slice(&b).map_err(|e| format!("{DB}: {e}"))?;
    let mut d = Db { by_cat: vec![Vec::new(); CATS.len()], covers: vec![None; CATS.len()], ..Default::default() };
    for h in v.as_array().into_iter().flatten() {
        let (Some(name), Some(hash)) = (h["name"].as_str(), h["texture"].as_str()) else { continue };
        let Some(cat) = CATS.iter().position(|c| Some(c.0) == h["category"].as_str()) else { continue };
        if hash.len() < 40 || !hash.bytes().all(|c| c.is_ascii_hexdigit()) {
            continue;
        }
        let tags: Vec<&str> = h["tags"].as_array().into_iter().flatten().filter_map(Value::as_str).collect();
        let i = d.heads.len();
        if d.covers[cat].is_none() && name == CATS[cat].2 {
            d.covers[cat] = Some(i);
        }
        d.by_cat[cat].push(i);
        d.heads.push(Head { find: format!("{} {}", name, tags.join(" ")).to_lowercase(), name: name.to_string(), hash: hash.to_lowercase(), cat });
    }
    for (c, l) in d.by_cat.iter().enumerate() {
        if d.covers[c].is_none() {
            d.covers[c] = l.first().copied();
        }
    }
    Ok(d)
}

/// Что открыто у игрока: список голов (номера) и страница.
struct View {
    title: String,
    list: Arc<Vec<usize>>,
    page: usize,
}

#[derive(Default)]
struct Heads {
    db: Arc<RwLock<Option<Arc<Db>>>>,
    views: Mutex<HashMap<Player, View>>,
    taken: Mutex<HashMap<Player, Instant>>,
}

fn num(n: usize) -> String {
    // 12 345
    let t = n.to_string();
    let mut o = String::new();
    for (i, c) in t.chars().enumerate() {
        if i > 0 && (t.len() - i) % 3 == 0 {
            o.push(' ');
        }
        o.push(c);
    }
    o
}

fn button(slot: usize, id: i64, damage: i64, name: &str, lore: &[&str]) -> Value {
    json!({ "slot": slot, "id": id, "damage": damage, "name": name, "lore": lore })
}

impl Heads {
    fn db(&self) -> Option<Arc<Db>> {
        self.db.read().unwrap().clone()
    }

    fn allowed(&self, s: &Server, p: Player) -> bool {
        let cfg: Value = std::fs::read(CONFIG).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
        cfg["perm"].as_str().is_none_or(|perm| perm.is_empty() || s.has_perm(p, perm))
    }

    /// Главное: категории.
    fn main(&self, s: &Server, p: Player) {
        let Some(d) = self.db() else {
            s.send_message(p, "§7База голов ещё грузится, попробуйте через пару секунд.");
            return;
        };
        self.views.lock().unwrap().remove(&p);
        let mut items: Vec<Value> = Vec::new();
        for (c, (_, ru, _)) in CATS.iter().enumerate() {
            let slot = [10, 11, 12, 13, 14, 15, 16, 20, 22, 24][c];
            let mut it = json!({ "slot": slot, "name": format!("§e{ru}"), "lore": [format!("§7Голов: §f{}", num(d.by_cat[c].len())), "§8Нажмите, чтобы открыть"] });
            match d.covers[c] {
                Some(i) => it["head"] = json!(d.heads[i].hash),
                None => it["id"] = json!(397),
            }
            items.push(it);
        }
        items.push(button(31, 340, 0, "§bПоиск", &["§7Напишите в чат:", "§f/heads <слово>", "§8например /heads cat или /heads apple"]));
        s.menu_open(p, &json!({ "id": "heads:main", "title": format!("Головы · {}", num(d.heads.len())), "rows": 4, "items": items }).to_string());
    }

    fn open(&self, s: &Server, p: Player, title: String, list: Arc<Vec<usize>>, page: usize) {
        let Some(d) = self.db() else { return };
        let pages = list.len().div_ceil(PAGE).max(1);
        let page = page.min(pages - 1);
        let mut items: Vec<Value> = list.iter().skip(page * PAGE).take(PAGE).enumerate().map(|(k, &i)| {
            let h = &d.heads[i];
            json!({ "slot": k, "head": h.hash, "name": format!("§e{}", h.name), "lore": [format!("§8{}", CATS[h.cat].1), "§7Нажмите — взять", "§7Shift — сразу 64"] })
        }).collect();
        if page > 0 {
            items.push(button(45, 262, 0, "§a← Назад", &[&format!("§7Страница {} из {}", page, pages)]));
        }
        items.push(button(49, 54, 0, "§eКатегории", &[&format!("§7Страница {} из {}", page + 1, pages), &format!("§7Найдено: {}", num(list.len()))]));
        if page + 1 < pages {
            items.push(button(53, 262, 0, "§aДальше →", &[&format!("§7Страница {} из {}", page + 2, pages)]));
        }
        let short: String = title.chars().take(24).collect();
        s.menu_open(p, &json!({ "id": format!("heads:list:{page}"), "title": format!("{short} · {}/{}", page + 1, pages), "rows": 6, "items": items }).to_string());
        self.views.lock().unwrap().insert(p, View { title, list, page });
    }

    /// Номера голов по словам; пусто — не нашлось.
    fn find(d: &Db, cat: Option<usize>, q: &str) -> Vec<usize> {
        let words: Vec<String> = q.to_lowercase().split_whitespace().map(str::to_string).collect();
        (0..d.heads.len()).filter(|&i| cat.is_none_or(|c| d.heads[i].cat == c) && words.iter().all(|w| d.heads[i].find.contains(w.as_str()))).collect()
    }

    /// Страница списка для окна клиента.
    fn page(d: &Db, v: &Value) -> Value {
        let q: String = v["q"].as_str().unwrap_or("").chars().take(64).collect();
        let cat = v["cat"].as_u64().map(|c| c as usize).filter(|c| *c < CATS.len());
        let n = v["n"].as_u64().unwrap_or(45).clamp(1, 120) as usize;
        let found = Self::find(d, cat, &q);
        let pages = found.len().div_ceil(n).max(1);
        let page = (v["page"].as_u64().unwrap_or(0) as usize).min(pages - 1);
        let list: Vec<Value> = found.iter().skip(page * n).take(n).map(|&i| json!([d.heads[i].hash, d.heads[i].name])).collect();
        json!({ "r": v["r"], "page": page, "pages": pages, "total": found.len(), "heads": list, "cats": CATS.iter().map(|c| c.1).collect::<Vec<_>>() })
    }

    fn search(&self, s: &Server, p: Player, q: &str) {
        let Some(d) = self.db() else {
            s.send_message(p, "§7База голов ещё грузится, попробуйте через пару секунд.");
            return;
        };
        let found = Self::find(&d, None, q);
        if found.is_empty() {
            s.send_message(p, &format!("§7Голов «{q}» не нашлось. Названия в базе английские: попробуйте cat, apple, chest."));
            return;
        }
        self.open(s, p, format!("«{q}»"), Arc::new(found), 0);
    }
}

impl Module for Heads {
    fn enable(&self, s: &Server) {
        s.register_command("heads", "головы: /heads — категории, /heads <слово> — поиск");
        // 15 МБ разбираются около секунды — не в потоке сервера
        let db = self.db.clone();
        std::thread::spawn(move || match load() {
            Ok(d) => {
                println!("[heads] база голов: {}", d.heads.len());
                *db.write().unwrap() = Some(Arc::new(d));
            }
            Err(e) => println!("[heads] {e}"),
        });
    }

    fn quit(&self, _s: &Server, p: Player) {
        self.views.lock().unwrap().remove(&p);
        self.taken.lock().unwrap().remove(&p);
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if name != "heads" && name != "hdb" {
            return false;
        }
        if !self.allowed(s, p) {
            s.send_message(p, "§cГоловы вам пока недоступны.");
            return true;
        }
        let q = args.trim();
        if q.is_empty() {
            self.main(s, p);
        } else if q.chars().count() < 2 || q.len() > 64 {
            s.send_message(p, "§7Поиск: от 2 до 64 букв.");
        } else {
            self.search(s, p, q);
        }
        true
    }

    fn plugin_message(&self, s: &Server, p: Player, channel: &str, data: &[u8]) -> bool {
        if channel != CH_Q {
            return false;
        }
        let Some(v) = serde_json::from_slice::<Value>(data).ok().filter(|_| data.len() < 1000) else { return true };
        let a = match self.db() {
            _ if !self.allowed(s, p) => json!({ "r": v["r"], "err": "Головы вам пока недоступны" }),
            None => json!({ "r": v["r"], "err": "База голов ещё грузится" }),
            Some(d) => {
                let mut t = self.taken.lock().unwrap();
                let now = Instant::now();
                if t.get(&p).is_some_and(|w| now - *w < Duration::from_millis(80)) {
                    return true; // поиск по всей базе — не чаще 12 раз в секунду
                }
                t.insert(p, now);
                drop(t);
                Self::page(&d, &v)
            }
        };
        s.send_plugin(p, CH_L, a.to_string().as_bytes());
        true
    }

    fn menu_click(&self, s: &Server, p: Player, menu: &str, slot: i32, _button: u32, mode: u32) {
        if !menu.starts_with("heads:") || slot < 0 {
            return;
        }
        let slot = slot as usize;
        if menu == "heads:main" {
            let Some(c) = [10, 11, 12, 13, 14, 15, 16, 20, 22, 24].iter().position(|&x| x == slot) else { return };
            let Some(d) = self.db() else { return };
            self.open(s, p, CATS[c].1.to_string(), Arc::new(d.by_cat[c].clone()), 0);
            return;
        }
        let Some((title, list, page)) = self.views.lock().unwrap().get(&p).map(|v| (v.title.clone(), v.list.clone(), v.page)) else { return };
        match slot {
            45 => self.open(s, p, title, list, page.saturating_sub(1)),
            49 => self.main(s, p),
            53 => self.open(s, p, title, list, page + 1),
            0..PAGE => {
                let Some(&i) = list.get(page * PAGE + slot) else { return };
                {
                    let mut t = self.taken.lock().unwrap();
                    let now = Instant::now();
                    if t.get(&p).is_some_and(|w| now - *w < Duration::from_millis(150)) {
                        return;
                    }
                    t.insert(p, now);
                }
                let Some(d) = self.db() else { return };
                let h = &d.heads[i];
                let n = if mode == 1 { 64 } else { 1 }; // Shift+клик
                if !s.give_head(p, &h.hash, &h.name, n) {
                    s.action_bar(p, "§cИнвентарь полон");
                }
            }
            _ => {}
        }
    }
}

module!(Heads, "heads", "0.1.0");

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pages_for_client() {
        let mut d = Db::default();
        for i in 0..100 {
            d.heads.push(Head { name: format!("Cat {i}"), hash: format!("{i:064x}"), cat: i % 2, find: format!("cat {i} animal") });
        }
        let a = Heads::page(&d, &json!({ "r": 7, "q": "CAT animal", "cat": 1, "page": 99, "n": 20 }));
        assert_eq!((a["r"].as_u64(), a["total"].as_u64(), a["pages"].as_u64(), a["page"].as_u64()), (Some(7), Some(50), Some(3), Some(2)));
        assert_eq!(a["heads"].as_array().unwrap().len(), 10);
        assert_eq!(Heads::page(&d, &json!({ "q": "dog" }))["total"], 0);
    }

    #[test]
    fn numbers() {
        assert_eq!(num(86248), "86 248");
        assert_eq!(num(999), "999");
        assert_eq!(num(1000), "1 000");
    }
}
