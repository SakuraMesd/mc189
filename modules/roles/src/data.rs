//! Роли: группы, игроки, права со сроками и «только на этом режиме», наследование, вид ника (docs/ROLES.md §1–3).
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, HashSet};

pub const DEFAULT: &str = "default";
/// ключи вида: приставка, окончание, цвет ника, короткая приставка над головой, картинка (на будущее)
pub const LOOK: [&str; 5] = ["prefix", "suffix", "color", "tag", "icon"];
const LOG_MAX: usize = 300;

fn yes() -> bool {
    true
}
fn is_yes(v: &bool) -> bool {
    *v
}
fn zero(v: &u64) -> bool {
    *v == 0
}

/// Право, родительская группа или значение: срок (unix-время, 0 — навсегда) и режим («» — везде).
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Node {
    pub k: String,
    #[serde(default = "yes", skip_serializing_if = "is_yes")]
    pub v: bool,
    #[serde(default, skip_serializing_if = "zero")]
    pub until: u64,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub server: String,
}

impl Node {
    pub fn new(k: &str) -> Node {
        Node { k: k.into(), v: true, until: 0, server: String::new() }
    }
    /// server «*» — на любом режиме.
    pub fn live(&self, now: u64, server: &str) -> bool {
        (self.until == 0 || self.until > now) && (self.server.is_empty() || server == "*" || self.server == server)
    }
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Val {
    pub v: String,
    #[serde(default, skip_serializing_if = "zero")]
    pub until: u64,
}

/// Группа или игрок: у них одинаковые права, родители и значения.
#[derive(Serialize, Deserialize, Clone, Default, Debug, PartialEq)]
#[serde(default)]
pub struct Holder {
    /// группа: название для людей; игрок: ник как он пишется
    #[serde(skip_serializing_if = "String::is_empty")]
    pub title: String,
    /// вес группы: чей вид и чьи права главнее; выше в списке игроков
    #[serde(skip_serializing_if = "is_zero")]
    pub weight: i32,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub nodes: Vec<Node>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub parents: Vec<Node>,
    #[serde(skip_serializing_if = "BTreeMap::is_empty")]
    pub meta: BTreeMap<String, Val>,
}

fn is_zero(v: &i32) -> bool {
    *v == 0
}

impl Holder {
    pub fn meta(&self, k: &str, now: u64) -> Option<&str> {
        self.meta.get(k).filter(|m| m.until == 0 || m.until > now).map(|m| m.v.as_str())
    }
    /// Нечего хранить (только ник).
    pub fn plain(&self) -> bool {
        self.nodes.is_empty() && self.parents.is_empty() && self.meta.is_empty()
    }
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(default)]
pub struct Settings {
    /// {prefix} {name} {suffix} {msg} {group} {player}
    pub chat: String,
    pub tab: String,
    /// пусто — обычное сообщение, «-» — молча
    pub join: String,
    pub quit: String,
}

impl Default for Settings {
    fn default() -> Self {
        Settings { chat: "{prefix}{name}{suffix} &8» &f{msg}".into(), tab: "{prefix}{name}{suffix}".into(), join: String::new(), quit: String::new() }
    }
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct Entry {
    pub t: u64,
    pub by: String,
    pub what: String,
}

#[derive(Serialize, Deserialize, Clone, Default, Debug)]
#[serde(default)]
pub struct Data {
    pub groups: BTreeMap<String, Holder>,
    /// ник строчными → игрок
    pub users: BTreeMap<String, Holder>,
    /// лестница: группы снизу вверх
    pub tracks: BTreeMap<String, Vec<String>>,
    pub settings: Settings,
    pub log: Vec<Entry>,
}

/// Что получилось у игрока: права одной картой и вид.
#[derive(Default, Debug)]
pub struct Resolved {
    /// право → (да/нет, откуда)
    pub perms: BTreeMap<String, (bool, String)>,
    /// все группы, главная — первой
    pub groups: Vec<String>,
    pub meta: BTreeMap<String, String>,
    /// откуда значение: 0 — своё, дальше — группы по старшинству
    pub rank: BTreeMap<String, usize>,
}

impl Resolved {
    /// Право и откуда оно взялось. Точное главнее ветки, длинная ветка — короткой, «*» — последней (так же решает ядро, perms.rs).
    pub fn check(&self, perm: &str) -> Option<(bool, String, String)> {
        let perm = perm.to_lowercase();
        let hit = |k: &str| self.perms.get(k).map(|(v, from)| (*v, k.to_string(), from.clone()));
        let mut p = perm.as_str();
        if let Some(h) = hit(p) {
            return Some(h);
        }
        while let Some(i) = p.rfind('.') {
            p = &p[..i];
            if let Some(h) = hit(&format!("{p}.*")) {
                return Some(h);
            }
        }
        hit("*")
    }
}

impl Data {
    /// Группы владельца со всеми предками: ближе и тяжелее — раньше. Круг в наследовании не страшен.
    fn chain(&self, h: &Holder, now: u64, server: &str, out: &mut Vec<(u32, String)>, seen: &mut HashSet<String>, depth: u32) {
        for p in h.parents.iter().filter(|p| p.live(now, server)) {
            let Some(g) = self.groups.get(&p.k) else { continue };
            if depth < 32 && seen.insert(p.k.clone()) {
                out.push((depth, p.k.clone()));
                self.chain(g, now, server, out, seen, depth + 1);
            }
        }
    }

    /// Группы игрока (или группы), главная — первой; default есть у всех и всегда последняя.
    pub fn groups_of(&self, h: &Holder, now: u64, server: &str, user: bool) -> Vec<String> {
        let mut v = Vec::new();
        self.chain(h, now, server, &mut v, &mut HashSet::new(), 0);
        if user {
            v.retain(|(_, g)| g != DEFAULT);
            v.push((99, DEFAULT.into()));
        }
        let w = |g: &str| if g == DEFAULT && user { i32::MIN } else { self.groups.get(g).map_or(0, |g| g.weight) };
        v.sort_by(|a, b| w(&b.1).cmp(&w(&a.1)).then(a.0.cmp(&b.0)));
        v.into_iter().map(|(_, g)| g).collect()
    }

    /// Права и вид: своё главнее группового, тяжёлая группа — лёгкой; при равных — запрет.
    pub fn resolve(&self, h: &Holder, now: u64, server: &str, user: bool) -> Resolved {
        let mut r = Resolved { groups: self.groups_of(h, now, server, user), ..Default::default() };
        let mut add = |h: &Holder, from: &str, place: usize, weight: i32, done: &mut BTreeMap<String, (i32, bool)>| {
            // право именно для этого режима — раньше общего
            let live = |own: bool| h.nodes.iter().filter(move |n| n.live(now, server) && n.server.is_empty() != own);
            for n in live(true).chain(live(false)) {
                let rank = (weight, !n.server.is_empty());
                let k = n.k.to_lowercase();
                match r.perms.get_mut(&k) {
                    // равные: запрет сильнее
                    Some(e) if done.get(&k) == Some(&rank) && !n.v && e.0 => *e = (false, from.into()),
                    Some(_) => {}
                    None => {
                        done.insert(k.clone(), rank);
                        r.perms.insert(k, (n.v, from.into()));
                    }
                }
            }
            for (k, m) in h.meta.iter().filter(|(_, m)| m.until == 0 || m.until > now) {
                if !r.meta.contains_key(k) {
                    r.meta.insert(k.clone(), m.v.clone());
                    r.rank.insert(k.clone(), place);
                }
            }
        };
        let mut done = BTreeMap::new();
        add(h, "", 0, i32::MAX, &mut done);
        for (i, g) in self.groups_of(h, now, server, user).iter().enumerate() {
            if let Some(gh) = self.groups.get(g) {
                let w = if g == DEFAULT && user { i32::MIN } else { gh.weight };
                add(gh, g, i + 1, w, &mut done);
            }
        }
        r
    }

    pub fn user(&self, nick: &str) -> Holder {
        self.users.get(&nick.to_lowercase()).cloned().unwrap_or_else(|| Holder { title: nick.into(), ..Default::default() })
    }

    pub fn weight_of(&self, nick: &str, now: u64, server: &str) -> i32 {
        self.groups_of(&self.user(nick), now, server, true).iter().filter_map(|g| self.groups.get(g)).map(|g| g.weight).max().unwrap_or(0)
    }

    /// Вид игрока для ядра (perms.rs Style).
    pub fn style(&self, nick: &str, r: &Resolved) -> Value {
        let m = |k: &str| r.meta.get(k).map_or("", String::as_str);
        let main = r.groups.first().and_then(|g| self.groups.get(g));
        let c = if m("color").is_empty() { String::new() } else { paint(m("color")) };
        // приставку своим цветом не продолжаем: ник без цвета — белый
        let color = if c.is_empty() { "§f".to_string() } else { c };
        let name = format!("{color}{nick}§r");
        let fill = |f: &str, msg: bool| {
            let t = paint(f).replace("{prefix}", &paint(m("prefix"))).replace("{suffix}", &paint(m("suffix"))).replace("{group}", &main.map_or(String::new(), |g| paint(&g.title))).replace("{name}", &name).replace("{player}", nick);
            if msg { t } else { t.replace("{msg}", "") }
        };
        // над головой — 16 знаков вместе с цветом ника: короткая приставка или обычная — чья главнее; не влезла — только цвет
        // (не брать приставку младшей группы: модератор выглядел бы випом)
        let room = 16usize.saturating_sub(color.encode_utf16().count());
        let rank = |k: &str| r.rank.get(k).copied().unwrap_or(usize::MAX);
        let tag = Some(paint(m(if rank("tag") <= rank("prefix") { "tag" } else { "prefix" }))).filter(|t| t.encode_utf16().count() <= room).unwrap_or_default();
        let sys = |f: &str| if f == "-" { "-".to_string() } else { fill(f, false) };
        json!({
            "tab": fill(&self.settings.tab, false), "pre": format!("{tag}{color}"), "suf": paint(m("suffix")),
            "order": (500 - main.map_or(0, |g| g.weight)).clamp(1, 999),
            "chat": fill(&self.settings.chat, true), "join": sys(&self.settings.join), "quit": sys(&self.settings.quit),
        })
    }

    /// Всё для ядра: права и вид обычного игрока, всех записанных и тех, кто сейчас в игре.
    pub fn core(&self, now: u64, server: &str, online: &[String]) -> Value {
        let one = |nick: &str, h: &Holder| {
            let r = self.resolve(h, now, server, true);
            // «group.<имя>» — в какой он группе: так о ней спрашивают другие модули (регионы)
            let groups = r.groups.iter().map(|g| (format!("group.{g}"), json!(true)));
            json!({ "perms": r.perms.iter().map(|(k, v)| (k.clone(), json!(v.0))).chain(groups).collect::<Map<_, _>>(), "style": self.style(nick, &r) })
        };
        let mut players = Map::new();
        for (k, h) in &self.users {
            players.insert(k.clone(), one(if h.title.is_empty() { k } else { &h.title }, h));
        }
        for n in online {
            // вид зависит от ника — он нужен каждому, кто в игре (и как ник пишется на самом деле)
            let k = n.to_lowercase();
            players.insert(k, one(n, &self.user(n)));
        }
        json!({ "default": { "perms": one("", &Holder::default())["perms"] }, "players": players })
    }

    /// Ближайший срок, когда что-то закончится.
    pub fn next_end(&self, now: u64) -> Option<u64> {
        let of = |h: &Holder| h.nodes.iter().chain(&h.parents).map(|n| n.until).chain(h.meta.values().map(|m| m.until)).filter(|t| *t > now).min();
        self.groups.values().chain(self.users.values()).filter_map(of).min()
    }

    /// Убрать закончившееся и пустые записи (перед сохранением правки).
    pub fn tidy(&mut self, now: u64) {
        for h in self.groups.values_mut().chain(self.users.values_mut()) {
            h.nodes.retain(|n| n.until == 0 || n.until > now);
            h.parents.retain(|n| n.until == 0 || n.until > now);
            h.meta.retain(|_, m| m.until == 0 || m.until > now);
        }
        self.users.retain(|_, u| !u.plain());
        let extra = self.log.len().saturating_sub(LOG_MAX);
        self.log.drain(..extra);
    }

    /// Обязательное на месте: группа default, у игроков и лестниц нет пропавших групп.
    pub fn repair(&mut self) {
        self.groups.entry(DEFAULT.into()).or_insert_with(|| Holder { title: "Игрок".into(), ..Default::default() });
        let known: HashSet<String> = self.groups.keys().cloned().collect();
        for h in self.groups.values_mut().chain(self.users.values_mut()) {
            h.parents.retain(|p| known.contains(&p.k));
        }
        for t in self.tracks.values_mut() {
            t.retain(|g| known.contains(g));
        }
    }

    /// Первый запуск: привычный набор групп; прежние группы ядра (perms.json) — переносятся.
    pub fn starter(old: &Value) -> Data {
        let mut d = Data::default();
        let mut g = |id: &str, title: &str, weight: i32, prefix: &str, color: &str, parent: &str, perms: &[&str]| {
            let mut h = Holder { title: title.into(), weight, ..Default::default() };
            for (k, v) in [("prefix", prefix), ("color", color)] {
                if !v.is_empty() {
                    h.meta.insert(k.into(), Val { v: v.into(), until: 0 });
                }
            }
            if !parent.is_empty() {
                h.parents.push(Node::new(parent));
            }
            h.nodes = perms.iter().map(|p| Node::new(p)).collect();
            d.groups.insert(id.into(), h);
        };
        g(DEFAULT, "Игрок", 0, "", "&7", "", &["world"]);
        g("vip", "VIP", 10, "&a[VIP] ", "&a", "", &["chat.color"]);
        g("premium", "Премиум", 20, "&6[Премиум] ", "&6", "vip", &[]);
        g("helper", "Помощник", 50, "&b[Помощник] ", "&b", "", &["kick", "chat.color"]);
        g("moder", "Модератор", 60, "&9[Модератор] ", "&9", "helper", &["ban", "tp", "say"]);
        g("admin", "Админ", 80, "&c[Админ] ", "&c", "moder", &["gamemode", "time", "weather", "heal", "clear", "edit", "edit.*", "holograms.admin", "npc.admin", "stand.admin"]);
        g("owner", "Владелец", 100, "&4&l[Владелец] ", "&4", "", &["*"]);
        for (id, tag) in [("premium", "&6[П] "), ("helper", "&b[Пом] "), ("moder", "&9[Мод] "), ("owner", "&4&l[В] ")] {
            d.groups.get_mut(id).unwrap().meta.insert("tag".into(), Val { v: tag.into(), until: 0 });
        }
        d.tracks.insert("staff".into(), ["helper", "moder", "admin"].map(String::from).to_vec());
        d.tracks.insert("donate".into(), ["vip", "premium"].map(String::from).to_vec());
        // прежние группы ядра
        let list = |v: &Value| v.as_array().into_iter().flatten().filter_map(Value::as_str).map(str::to_lowercase).collect::<Vec<_>>();
        for (id, g) in old["groups"].as_object().into_iter().flatten() {
            let id = id.to_lowercase();
            let h = d.groups.entry(id.clone()).or_insert_with(|| Holder { title: id.clone(), ..Default::default() });
            for p in list(&g["perms"]) {
                if !h.nodes.iter().any(|n| n.k == p) {
                    h.nodes.push(Node::new(&p));
                }
            }
            for p in list(&g["inherit"]) {
                if p != id && p != DEFAULT && !h.parents.iter().any(|n| n.k == p) {
                    h.parents.push(Node::new(&p));
                }
            }
        }
        for (n, g) in old["players"].as_object().into_iter().flatten() {
            if let Some(g) = g.as_str().map(str::to_lowercase).filter(|g| g != DEFAULT) {
                d.users.insert(n.to_lowercase(), Holder { title: n.clone(), parents: vec![Node::new(&g)], ..Default::default() });
            }
        }
        d.repair();
        d
    }
}

// ---------- цвета ----------

const MC: [u32; 16] = [0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA, 0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF];

/// «&a», «&#RRGGBB» и «#RRGGBB» → §-цвета игры 1.8.9: у неё 16 цветов, HEX — ближайший (в файле остаётся точный).
pub fn paint(s: &str) -> String {
    let c: Vec<char> = s.chars().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < c.len() {
        let hash = match c[i] {
            '&' if c.get(i + 1) == Some(&'#') => Some(i + 2),
            '#' => Some(i + 1),
            _ => None,
        };
        if let Some(rgb) = hash.and_then(|h| c.get(h..h + 6).map(|x| (h, x.iter().collect::<String>()))).and_then(|(h, t)| u32::from_str_radix(&t, 16).ok().map(|v| (h, v))) {
            out.push('§');
            out.push(char::from_digit(nearest(rgb.1), 16).unwrap());
            i = rgb.0 + 6;
        } else if c[i] == '&' && c.get(i + 1).is_some_and(|n| "0123456789abcdefklmnorABCDEFKLMNOR".contains(*n)) {
            out.push('§');
            i += 1;
        } else {
            out.push(c[i]);
            i += 1;
        }
    }
    out
}

fn nearest(rgb: u32) -> u32 {
    let p = |v: u32| [(v >> 16 & 255) as i32, (v >> 8 & 255) as i32, (v & 255) as i32];
    let a = p(rgb);
    (0..16).min_by_key(|&i| p(MC[i as usize]).iter().zip(a).map(|(x, y)| (x - y) * (x - y)).sum::<i32>()).unwrap_or(15)
}

// ---------- сроки ----------

/// «30d», «1h30m», «2w», «1mo», «1y» → секунды; по-русски тоже: «7д», «3ч».
pub fn duration(s: &str) -> Option<u64> {
    let mut sum = 0u64;
    let mut c = s.trim().chars().peekable();
    let mut any = false;
    while c.peek().is_some() {
        let mut n = String::new();
        while let Some(d) = c.next_if(char::is_ascii_digit) {
            n.push(d);
        }
        let mut u = String::new();
        while let Some(d) = c.next_if(|x| !x.is_ascii_digit()) {
            u.push(d);
        }
        let k = match u.trim().to_lowercase().as_str() {
            "s" | "с" | "сек" => 1,
            "m" | "min" | "м" | "мин" => 60,
            "h" | "ч" => 3600,
            "d" | "д" => 86400,
            "w" | "н" | "нед" => 7 * 86400,
            "mo" | "мес" => 30 * 86400,
            "y" | "г" => 365 * 86400,
            _ => return None,
        };
        sum = sum.checked_add(n.parse::<u64>().ok()?.checked_mul(k)?)?;
        any = true;
    }
    (any && sum > 0 && sum <= 100 * 365 * 86400).then_some(sum)
}

/// Сколько осталось: «3 д 4 ч».
pub fn left(sec: u64) -> String {
    let (d, h, m) = (sec / 86400, sec / 3600 % 24, sec / 60 % 60);
    match (d, h, m) {
        (0, 0, 0) => format!("{sec} с"),
        (0, 0, m) => format!("{m} мин"),
        (0, h, 0) => format!("{h} ч"),
        (0, h, m) => format!("{h} ч {m} мин"),
        (d, 0, _) => format!("{d} д"),
        (d, h, _) => format!("{d} д {h} ч"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn node(k: &str, v: bool, until: u64, server: &str) -> Node {
        Node { k: k.into(), v, until, server: server.into() }
    }

    fn data() -> Data {
        let mut d = Data::starter(&Value::Null);
        d.users.insert("bob".into(), Holder { title: "Bob".into(), parents: vec![node("moder", true, 0, ""), node("premium", true, 100, "")], nodes: vec![node("ban", false, 0, ""), node("cham.fly", true, 0, "cham")], ..Default::default() });
        d
    }

    #[test]
    fn weight_own_and_time() {
        let d = data();
        let r = d.resolve(&d.user("BOB"), 50, "sao", true);
        assert_eq!(r.groups, ["moder", "helper", "premium", "vip", "default"]);
        assert_eq!(r.check("ban").unwrap(), (false, "ban".into(), String::new())); // своё главнее группы
        assert_eq!(r.check("kick").unwrap(), (true, "kick".into(), "helper".into()));
        assert!(r.check("cham.fly").is_none() && d.resolve(&d.user("bob"), 50, "cham", true).check("cham.fly").unwrap().0);
        assert_eq!(r.meta["prefix"], "&9[Модератор] ");
        // для режима — главнее, чем везде
        let u = Holder { nodes: vec![node("tp", false, 0, ""), node("tp", true, 0, "cham")], ..Default::default() };
        assert!(d.resolve(&u, 0, "cham", true).check("tp").unwrap().0 && !d.resolve(&u, 0, "sao", true).check("tp").unwrap().0);
        // премиум закончился
        assert_eq!(d.resolve(&d.user("bob"), 100, "sao", true).groups, ["moder", "helper", "default"]);
        assert_eq!(d.next_end(50), Some(100));
        // новый игрок — только default
        assert_eq!(d.resolve(&d.user("new"), 0, "", true).groups, ["default"]);
    }

    #[test]
    fn deny_wins_at_equal_weight_and_loops_end() {
        let mut d = data();
        for (g, v) in [("a", true), ("b", false)] {
            d.groups.insert(g.into(), Holder { weight: 5, nodes: vec![node("x.y", v, 0, "")], parents: vec![node(if g == "a" { "b" } else { "a" }, true, 0, "")], ..Default::default() });
        }
        let u = Holder { parents: vec![node("a", true, 0, "")], ..Default::default() };
        assert!(!d.resolve(&u, 0, "", true).check("x.y").unwrap().0);
    }

    #[test]
    fn branches() {
        let mut d = data();
        d.groups.get_mut("vip").unwrap().nodes = vec![node("edit.*", true, 0, ""), node("edit.schem.*", false, 0, ""), node("*", false, 0, "")];
        let r = d.resolve(&Holder { parents: vec![node("vip", true, 0, "")], ..Default::default() }, 0, "", true);
        assert!(r.check("edit.set").unwrap().0 && !r.check("edit.schem.load").unwrap().0 && !r.check("tp").unwrap().0 && r.check("chat.color").is_some_and(|c| !c.0));
        assert!(r.check("world").unwrap().0); // точное право default главнее чужой «*»
    }

    #[test]
    fn look() {
        let d = data();
        let r = d.resolve(&d.user("bob"), 200, "sao", true);
        let s = d.style("Bob", &r);
        assert_eq!(s["tab"], "§9[Модератор] §9Bob§r");
        assert_eq!(s["chat"], "§9[Модератор] §9Bob§r §8» §f{msg}");
        assert_eq!(s["pre"], "§9[Мод] §9"); // длинная не влезла бы в 16 знаков вместе с цветом
        assert_eq!(s["order"], 440);
        // своя приставка главнее короткой приставки группы
        let mut u = d.user("bob");
        u.meta.insert("prefix".into(), Val { v: "&d[Боб] ".into(), until: 0 });
        assert_eq!(d.style("Bob", &d.resolve(&u, 200, "sao", true))["pre"], "§d[Боб] §9");
        for (g, _) in &d.groups {
            let r = d.resolve(&Holder { parents: vec![node(g, true, 0, "")], ..Default::default() }, 0, "", true);
            let p = d.style("x", &r)["pre"].as_str().unwrap().to_string();
            assert!(p.encode_utf16().count() <= 16 && (g == "default" || p.contains('[')), "{g}: {p}");
        }
        assert_eq!(paint("&#FF5050Я #00AA00 & &z"), "§cЯ §2 & &z");
    }

    #[test]
    fn core_and_tidy() {
        let mut d = data();
        let c = d.core(200, "sao", &["Newbie".into()]);
        assert_eq!(c["default"]["perms"]["world"], true);
        assert_eq!(c["players"]["bob"]["perms"]["ban"], false);
        assert_eq!(c["players"]["newbie"]["style"]["tab"], "§7Newbie§r");
        d.users.insert("old".into(), Holder { title: "Old".into(), parents: vec![node("vip", true, 5, "")], ..Default::default() });
        d.tidy(200);
        assert!(!d.users.contains_key("old") && d.users["bob"].parents.len() == 1);
        let j = serde_json::to_string(&d).unwrap();
        assert_eq!(serde_json::from_str::<Data>(&j).unwrap().users, d.users);
    }

    #[test]
    fn old_groups_come_along() {
        let d = Data::starter(&json!({ "groups": { "default": { "perms": ["world", "time"], "inherit": [] }, "Build": { "perms": ["edit.*"], "inherit": ["default", "vip"] } }, "players": { "bob": "Build", "x": "default" } }));
        assert!(d.groups["default"].nodes.iter().any(|n| n.k == "time"));
        assert_eq!(d.groups["build"].parents[0].k, "vip");
        assert_eq!(d.users["bob"].parents[0].k, "build");
        assert!(!d.users.contains_key("x"));
    }

    #[test]
    fn times() {
        assert_eq!(duration("30d"), Some(30 * 86400));
        assert_eq!(duration("1h30m"), Some(5400));
        assert_eq!((duration("7д"), duration("1mo")), (Some(7 * 86400), Some(30 * 86400)));
        assert!(duration("5").is_none() && duration("").is_none() && duration("xd").is_none());
        assert_eq!((left(90000), left(59), left(3600)), ("1 д 1 ч".into(), "59 с".into(), "1 ч".into()));
    }
}
