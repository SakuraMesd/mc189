//! Команды /rg (docs/REGIONS.md §4): язык — как у WorldGuard. Ими же правит меню: проверки одни и те же.
use crate::data::*;
use crate::flags::{self, Group, Here, Kind};
use serde_json::{json, Value};
use std::collections::BTreeSet;

/// Кто правит.
#[derive(Clone, Default)]
pub struct Actor {
    pub who: Who,
    /// право regions.admin, оператор или консоль: можно всё
    pub admin: bool,
    /// право regions.claim: свои регионы в пределах
    pub claim: bool,
}

/// Что сделать над игроком после команды — это умеет только модуль.
#[derive(Debug, PartialEq, Clone)]
pub enum Act {
    Select([i32; 3], [i32; 3]),
    Pos(usize, [i32; 3]),
    /// добавить точку многоугольника; None — забыть все
    Point(Option<[i32; 3]>),
    Teleport([f64; 5], Option<String>),
    Wand,
    Show(Option<bool>),
    Bypass(Option<bool>),
    Menu,
    Reload,
}

#[derive(Default, Debug)]
pub struct Out {
    pub lines: Vec<String>,
    /// есть что сохранить
    pub changed: bool,
    pub act: Option<Act>,
}

/// Откуда пишут: мир, выделение, точки многоугольника, место и предмет.
#[derive(Default, Clone)]
pub struct Env {
    pub world: u32,
    pub sel: Option<([i32; 3], [i32; 3])>,
    pub points: Vec<[i32; 3]>,
    pub here: Here,
}

type R = Result<Out, String>;

fn say(s: impl Into<String>) -> R {
    Ok(Out { lines: vec![s.into()], ..Default::default() })
}
fn done(s: impl Into<String>) -> R {
    Ok(Out { lines: vec![format!("§a{}", s.into())], changed: true, act: None })
}
fn act(s: impl Into<String>, a: Act) -> R {
    let s = s.into();
    Ok(Out { lines: if s.is_empty() { vec![] } else { vec![s] }, changed: false, act: Some(a) })
}

pub const HELP: &[&str] = &[
    "§6Регионы §7(/rg — меню)",
    "§e/rg wand §7— топорик: ЛКМ и ПКМ по углам; §e/rg point §7— точки многоугольника",
    "§e/rg define <имя> [владельцы] §7[-v во всю высоту] [-r радиус вокруг меня] [--poly по точкам]",
    "§e/rg claim <имя> §7— свой регион; §e/rg redefine, remove, rename, copy",
    "§e/rg flag <имя> <флаг> [-g группа] [значение] §7— пусто: убрать; §e/rg flags [имя]",
    "§e/rg addmember, removemember, addowner, removeowner <имя> <ники, g:группа>",
    "§e/rg setpriority <имя> <число>, setparent <имя> [родитель]",
    "§e/rg info [имя], list [-p ник], tp <имя>, select <имя>, show, bypass",
    "§e/rg preset <имя> spawn|arena|home|closed|open",
];

/// Готовые наборы флагов: что это, флаги.
pub const PRESETS: &[(&str, &str, &[(&str, &str)])] = &[
    ("spawn", "Спавн: мирно, двери открыты, ломать нельзя", &[("pvp", "deny"), ("shoot", "deny"), ("invincible", "allow"), ("fall-damage", "deny"), ("use", "allow"), ("chest-access", "deny"), ("exp-drops", "deny")]),
    ("arena", "Арена: бой разрешён, вещи не теряются", &[("pvp", "allow"), ("shoot", "allow"), ("invincible", "deny"), ("keep-inventory", "allow"), ("fly", "deny"), ("use", "allow")]),
    ("home", "Дом: только для своих", &[("use", "deny"), ("chest-access", "deny"), ("pvp", "deny")]),
    ("closed", "Закрыто: чужие не войдут", &[("entry", "deny"), ("entry-deny-message", "&cСюда нельзя")]),
    ("open", "Открыто: строить может любой", &[("build", "allow")]),
];

struct Args<'a>(Vec<&'a str>);

impl<'a> Args<'a> {
    /// Ключ со значением (-g all) — достать из любого места.
    fn opt(&mut self, k: &str) -> Result<Option<&'a str>, String> {
        let Some(i) = self.0.iter().position(|a| *a == k) else { return Ok(None) };
        self.0.remove(i);
        if i < self.0.len() { Ok(Some(self.0.remove(i))) } else { Err(format!("После {k} нужно значение")) }
    }
    fn has(&mut self, k: &str) -> bool {
        let n = self.0.len();
        self.0.retain(|a| *a != k);
        n != self.0.len()
    }
    fn next(&mut self) -> Option<&'a str> {
        (!self.0.is_empty()).then(|| self.0.remove(0))
    }
    fn need(&mut self, what: &str) -> Result<&'a str, String> {
        self.next().ok_or_else(|| format!("Не хватает: {what}"))
    }
}

fn valid_id(s: &str) -> bool {
    (1..=32).contains(&s.chars().count()) && s.chars().all(|c| c.is_alphanumeric() || c == '_' || c == '-') && !s.starts_with('-') && !s.chars().all(|c| c.is_ascii_digit())
}

fn people(p: &mut People, words: &[&str], add: bool) -> Result<String, String> {
    let words: Vec<String> = words.iter().flat_map(|w| w.split(',')).map(|w| w.trim().to_lowercase()).filter(|w| !w.is_empty()).collect();
    if words.is_empty() {
        return Err("Кого? Ники или g:группа".into());
    }
    for w in &words {
        let (set, n) = match w.strip_prefix("g:") {
            Some(g) => (&mut p.groups, g),
            None => (&mut p.players, w.as_str()),
        };
        let ok = !n.is_empty() && n.len() <= 24 && n.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-');
        if !ok {
            return Err(format!("«{w}» — не ник и не g:группа"));
        }
        if add {
            set.insert(n.to_string());
        } else if !set.remove(n) {
            return Err(format!("{w} — там и нет"));
        }
        if set.len() > 200 {
            return Err("Слишком много имён".into());
        }
    }
    Ok(words.join(", "))
}

/// Рамка будущего региона из аргументов: -r радиус, --poly, выделение; -v — во всю высоту.
fn shape(a: &mut Args, e: &Env) -> Result<Region, String> {
    let (full, poly, r) = (a.has("-v"), a.has("--poly"), a.opt("-r")?);
    let mut g = Region { world: e.world, ..Default::default() };
    if let Some(r) = r {
        let r: i32 = r.parse().ok().filter(|r| (0..=2000).contains(r)).ok_or("Радиус: 0…2000")?;
        let p = e.here.pos.ok_or("Радиус — только из игры")?;
        let c = [p[1].floor() as i32, p[2].floor() as i32, p[3].floor() as i32];
        g.min = [c[0] - r, c[1] - r, c[2] - r];
        g.max = [c[0] + r, c[1] + r, c[2] + r];
    } else if poly {
        if e.points.len() < 3 {
            return Err("Нужно хотя бы 3 точки: /rg point на каждом углу".into());
        }
        g.points = e.points.iter().map(|p| [p[0], p[2]]).collect();
        let of = |i: usize, max: bool| e.points.iter().map(|p| p[i]).reduce(|a, b| if max { a.max(b) } else { a.min(b) }).unwrap();
        g.min = [of(0, false), of(1, false), of(2, false)];
        g.max = [of(0, true), of(1, true), of(2, true)];
        if g.min[1] == g.max[1] {
            g.max[1] += 3; // все точки на одной земле — хотя бы в рост человека
        }
        if g.area() < 2 {
            return Err("Точки лежат на одной линии".into());
        }
    } else {
        let (p, q) = e.sel.ok_or("Сначала выдели место: /rg wand, затем ЛКМ и ПКМ по углам (или -r 10 — вокруг меня)")?;
        for i in 0..3 {
            (g.min[i], g.max[i]) = (p[i].min(q[i]), p[i].max(q[i]));
        }
    }
    if full {
        (g.min[1], g.max[1]) = (MIN_Y, MAX_Y);
    }
    g.min[1] = g.min[1].clamp(MIN_Y, MAX_Y);
    g.max[1] = g.max[1].clamp(MIN_Y, MAX_Y);
    if g.min.iter().chain(&g.max).any(|v| v.abs() > 30_000_000) {
        return Err("Слишком далеко".into());
    }
    Ok(g)
}

fn size(r: &Region) -> String {
    let h = r.max[1] as i64 - r.min[1] as i64 + 1;
    let tall = if r.min[1] == MIN_Y && r.max[1] == MAX_Y { "вся высота".to_string() } else { format!("высота {h}") };
    if r.points.is_empty() {
        format!("{}×{}, {tall}", r.max[0] - r.min[0] + 1, r.max[2] - r.min[2] + 1)
    } else {
        format!("многоугольник, точек {}, площадь {}, {tall}", r.points.len(), r.area())
    }
}

/// Регион по имени (в этом мире); `.` — где стою.
fn find(d: &Data, e: &Env, w: &Who, id: &str) -> Result<String, String> {
    if id == "." {
        let p = e.here.pos.ok_or("«.» — только из игры")?;
        let s = d.at(e.world, p[1].floor() as i32, p[2].floor() as i32, p[3].floor() as i32);
        return s.keys().into_iter().find(|k| d.member(k, w)).or_else(|| s.keys().into_iter().next()).ok_or_else(|| "Здесь нет регионов".into());
    }
    let k = key(e.world, id);
    if d.regions.contains_key(&k) { Ok(k) } else { Err(format!("Нет региона «{id}». Список: /rg list")) }
}

fn title(d: &Data, k: &str) -> String {
    d.regions.get(k).map(|r| r.title.clone()).filter(|t| !t.is_empty()).unwrap_or_else(|| name_of(k).to_string())
}

/// Поставить или убрать один флаг.
fn set_flag(d: &mut Data, a: &Actor, k: &str, f: &str, group: Option<&str>, text: &str, here: &Here) -> Result<String, String> {
    let def = flags::get(f).ok_or_else(|| format!("Нет флага «{f}». Все флаги: /rg flags"))?;
    if !a.admin && !d.settings.owner_flags.contains(def.k) {
        return Err(format!("Флаг {} меняет только администратор", def.k));
    }
    let group = group.map(|g| Group::parse(g).ok_or_else(|| "Группа: all, members, owners, nonmembers, nonowners".to_string())).transpose()?;
    let r = d.regions.get_mut(k).unwrap();
    if text.trim().is_empty() {
        if let (Some(g), Some(v)) = (group, r.flags.get_mut(def.k)) {
            v.g = (g != def.group).then(|| g.key().to_string()); // «flag x pvp -g members» без значения — только группа
            return Ok(format!("{}: действует на {}", def.k, g.key()));
        }
        return match r.flags.remove(def.k) {
            Some(_) => Ok(format!("{}: флаг убран", def.k)),
            None => Err(format!("Флага {} тут и нет", def.k)),
        };
    }
    let v = flags::parse(def, text, here)?;
    // «закрыл дверь и остался внутри с запретом выйти» — предупреждать не о чем: решает сам
    let g = match group {
        Some(g) => (g != def.group).then(|| g.key().to_string()),
        None => r.flags.get(def.k).and_then(|x| x.g.clone()),
    };
    let shown = flags::show(def, &v);
    r.flags.insert(def.k.into(), Flag { v, g });
    let later = if def.cat == flags::NOT_YET { " §7(на сервере этой механики пока нет — флаг подождёт)" } else { "" };
    Ok(format!("{}: {shown}{later}", def.k))
}

pub fn run(d: &mut Data, a: &Actor, e: &Env, line: &str) -> R {
    let mut e = e.clone();
    let mut w = Args(line.split_whitespace().collect());
    let Some(sub) = w.next().map(str::to_lowercase) else { return act("", Act::Menu) };
    if let Some(n) = w.opt("-w")? {
        e.world = n.parse().map_err(|_| "Мир — номер: 0 — основной")?;
    }
    let me = &a.who;
    let admin = || if a.admin { Ok(()) } else { Err("Нет прав (regions.admin)".to_string()) };
    // свой регион: владелец правит его сам
    let mine = |d: &Data, k: &str| if a.admin || d.owner(k, me) { Ok(()) } else { Err("Это не твой регион".to_string()) };

    match sub.as_str() {
        "menu" | "gui" => act("", Act::Menu),
        "help" | "?" => Ok(Out { lines: HELP.iter().map(|s| s.to_string()).collect(), ..Default::default() }),
        "wand" => act("§7ЛКМ по блоку — первый угол, ПКМ — второй", Act::Wand),
        "bypass" | "toggle-bypass" => {
            admin()?;
            let on = match w.next() {
                Some("on") => Some(true),
                Some("off") => Some(false),
                _ => None,
            };
            act("", Act::Bypass(on))
        }
        "show" | "borders" => act("", Act::Show(match w.next() { Some("on") => Some(true), Some("off") => Some(false), _ => None })),
        "reload" | "load" => {
            admin()?;
            act("", Act::Reload)
        }
        "pos1" | "pos2" => {
            let p = e.here.pos.ok_or("Только из игры")?;
            let c = [p[1].floor() as i32, p[2].floor() as i32, p[3].floor() as i32];
            act(format!("§dТочка {}: {} {} {}", &sub[3..], c[0], c[1], c[2]), Act::Pos((sub == "pos2") as usize, c))
        }
        "point" | "points" => {
            if matches!(w.next(), Some("clear" | "reset")) {
                return act("§7Точки многоугольника забыты", Act::Point(None));
            }
            if e.points.len() >= 200 {
                return Err("Не больше 200 точек".into());
            }
            let p = e.here.pos.ok_or("Только из игры")?;
            let c = [p[1].floor() as i32, p[2].floor() as i32, p[3].floor() as i32];
            act(format!("§dТочка многоугольника {}: {} {}", e.points.len() + 1, c[0], c[2]), Act::Point(Some(c)))
        }
        "define" | "create" | "def" | "d" => {
            admin()?;
            let id = w.need("имя региона")?;
            if !valid_id(id) {
                return Err("Имя: буквы, цифры, _ и -, до 32 знаков, не одни цифры".into());
            }
            let k = key(e.world, id);
            if d.regions.contains_key(&k) {
                return Err(format!("«{id}» уже есть. Сменить границы: /rg redefine {id}"));
            }
            let mut r = shape(&mut w, &e)?;
            if !w.0.is_empty() {
                people(&mut r.owners, &w.0, true)?;
            }
            r.title = id.into();
            let s = size(&r);
            d.regions.insert(k, r);
            done(format!("Регион «{id}» создан: {s}"))
        }
        "claim" => {
            if !a.claim && !a.admin {
                return Err("Нет прав (regions.claim)".into());
            }
            let id = w.need("имя региона")?;
            if !valid_id(id) {
                return Err("Имя: буквы, цифры, _ и -, до 32 знаков, не одни цифры".into());
            }
            let k = key(e.world, id);
            if d.regions.contains_key(&k) {
                return Err(format!("Имя «{id}» занято"));
            }
            let mut r = shape(&mut w, &e)?;
            if !a.admin {
                let (have, l) = limit(d, me);
                if have >= l.count {
                    return Err(format!("У тебя уже {have} из {} регионов", l.count));
                }
                if r.area() > l.area {
                    return Err(format!("Слишком большой: {} блоков по земле, можно {}", r.area(), l.area));
                }
                (r.min[1], r.max[1]) = (MIN_Y, MAX_Y); // свой участок — сразу во всю высоту, чтобы не строили над и под домом
                // чужое задевать нельзя; общий регион мира не в счёт
                if let Some((q, _)) = d.over(e.world, r.min, r.max).v.iter().find(|(q, _)| name_of(q) != GLOBAL && !d.owner(q, me)) {
                    return Err(format!("Задевает чужой регион «{}»", title(d, q)));
                }
            }
            r.title = id.into();
            r.owners.players.insert(me.name.clone());
            let s = size(&r);
            d.regions.insert(k, r);
            done(format!("Регион «{id}» твой: {s}"))
        }
        "redefine" | "update" | "move" => {
            admin()?;
            let id = w.need("имя региона")?;
            let k = find(d, &e, me, id)?;
            if name_of(&k) == GLOBAL {
                return Err("У общего региона нет границ".into());
            }
            let s = shape(&mut w, &e)?;
            let r = d.regions.get_mut(&k).unwrap();
            (r.min, r.max, r.points) = (s.min, s.max, s.points);
            done(format!("Границы «{}» новые: {}", name_of(&k), size(&d.regions[&k])))
        }
        "remove" | "delete" | "del" | "rem" => {
            let force = w.has("-f");
            w.has("-u");
            let k = find(d, &e, me, w.need("имя региона")?)?;
            mine(d, &k)?;
            let kids: Vec<String> = d.regions.iter().filter(|(q, r)| r.parent.as_deref().is_some_and(|p| key(r.world, p) == k) && **q != k).map(|(q, _)| q.clone()).collect();
            let t = title(d, &k);
            d.regions.remove(&k);
            for q in &kids {
                if force {
                    d.regions.remove(q);
                } else if let Some(r) = d.regions.get_mut(q) {
                    r.parent = None;
                }
            }
            done(format!("Регион «{t}» удалён{}", if kids.is_empty() { String::new() } else { format!(", дочерних {}: {}", kids.len(), if force { "удалены тоже" } else { "остались без родителя" }) }))
        }
        "rename" => {
            admin()?;
            let k = find(d, &e, me, w.need("имя региона")?)?;
            let to = w.need("новое имя")?;
            let n = key(e.world, to);
            if !valid_id(to) || name_of(&k) == GLOBAL || (n != k && d.regions.contains_key(&n)) {
                return Err("Имя занято или не подходит".into());
            }
            let mut r = d.regions.remove(&k).unwrap();
            r.title = to.into();
            let old = name_of(&k).to_string();
            for q in d.regions.values_mut().filter(|q| q.world == r.world && q.parent.as_deref() == Some(&old)) {
                q.parent = Some(to.to_lowercase());
            }
            d.regions.insert(n, r);
            done(format!("«{old}» теперь «{to}»"))
        }
        "copy" => {
            admin()?;
            let from = find(d, &e, me, w.need("откуда")?)?;
            let to = find(d, &e, me, w.need("куда")?)?;
            let f = d.regions[&from].flags.clone();
            let n = f.len();
            d.regions.get_mut(&to).unwrap().flags.extend(f);
            done(format!("Флаги «{}» → «{}»: {n}", name_of(&from), name_of(&to)))
        }
        "addowner" | "ao" | "removeowner" | "ro" | "addmember" | "addmem" | "am" | "removemember" | "rm" | "remmember" | "removemem" => {
            let k = find(d, &e, me, w.need("имя региона")?)?;
            mine(d, &k)?;
            let (add, own) = (sub.starts_with('a'), matches!(sub.as_str(), "addowner" | "ao" | "removeowner" | "ro"));
            if !a.admin && w.0.iter().any(|x| x.contains("g:")) {
                return Err("Группы добавляет администратор".into());
            }
            if !a.admin && own && !add && d.regions[&k].owners.players.len() == 1 {
                return Err("Последнего владельца не убрать".into());
            }
            let r = d.regions.get_mut(&k).unwrap();
            let names = people(if own { &mut r.owners } else { &mut r.members }, &w.0, add)?;
            done(format!("«{}»: {} {} {names}", name_of(&k), if add { "добавлены" } else { "убраны" }, if own { "владельцы" } else { "жители" }))
        }
        "setpriority" | "priority" | "pri" => {
            admin()?;
            let k = find(d, &e, me, w.need("имя региона")?)?;
            let p: i32 = w.need("число")?.parse().ok().filter(|p| (-10000..=10000).contains(p)).ok_or("Приоритет: −10000…10000")?;
            if name_of(&k) == GLOBAL {
                return Err("Общий регион всегда последний".into());
            }
            d.regions.get_mut(&k).unwrap().priority = p;
            done(format!("«{}»: приоритет {p}", name_of(&k)))
        }
        "setparent" | "parent" | "par" => {
            admin()?;
            let k = find(d, &e, me, w.need("имя региона")?)?;
            let Some(p) = w.next() else {
                d.regions.get_mut(&k).unwrap().parent = None;
                return done(format!("«{}»: родителя нет", name_of(&k)));
            };
            let pk = find(d, &e, me, p)?;
            if !d.can_parent(&k, name_of(&pk)) {
                return Err("Так нельзя: выйдет круг, или это общий регион".into());
            }
            d.regions.get_mut(&k).unwrap().parent = Some(name_of(&pk).to_string());
            done(format!("«{}»: родитель — «{}»", name_of(&k), name_of(&pk)))
        }
        "flag" | "f" => {
            let id = w.need("имя региона")?;
            // общий регион создаётся сам, когда понадобился
            if id == GLOBAL && a.admin && !d.regions.contains_key(&key(e.world, GLOBAL)) {
                d.regions.insert(key(e.world, GLOBAL), Region { title: "Весь мир".into(), world: e.world, ..Default::default() });
            }
            let k = find(d, &e, me, id)?;
            mine(d, &k)?;
            let f = w.need("флаг (все: /rg flags)")?;
            let g = w.opt("-g")?;
            // текст — как написан, с пробелами
            let text = match flags::get(f).map(|f| f.kind) {
                Some(Kind::Text) => tail(line, f, g),
                _ => w.0.join(" "),
            };
            let s = set_flag(d, a, &k, f, g, &text, &e.here)?;
            done(format!("«{}»: {s}", name_of(&k)))
        }
        "preset" => {
            admin()?;
            let k = find(d, &e, me, w.need("имя региона")?)?;
            let n = w.next().unwrap_or("");
            let Some(p) = PRESETS.iter().find(|p| p.0 == n) else {
                return Ok(Out { lines: PRESETS.iter().map(|p| format!("§e/rg preset {} {} §7— {}", name_of(&k), p.0, p.1)).collect(), ..Default::default() });
            };
            for (f, v) in p.2 {
                set_flag(d, a, &k, f, None, v, &e.here)?;
            }
            done(format!("«{}»: {}", name_of(&k), p.1))
        }
        "flags" => {
            let Some(id) = w.next() else {
                let mut out: Vec<String> = Vec::new();
                let cats: Vec<&str> = flags::LIST.iter().fold(Vec::new(), |mut v, f| { if !v.contains(&f.cat) { v.push(f.cat) } v });
                for c in cats {
                    out.push(format!("§6{c}: §f{}", flags::LIST.iter().filter(|f| f.cat == c).map(|f| f.k).collect::<Vec<_>>().join("§7, §f")));
                }
                return Ok(Out { lines: out, ..Default::default() });
            };
            let k = find(d, &e, me, id)?;
            if !a.admin && !d.member(&k, me) {
                return Err("Это не твой регион".into());
            }
            Ok(Out { lines: info(d, &k), ..Default::default() })
        }
        "info" | "i" => {
            let k = find(d, &e, me, w.next().unwrap_or("."))?;
            if !a.admin && !d.member(&k, me) {
                return say(format!("§7Регион «{}», владельцы: {}", title(d, &k), d.regions[&k].owners.list()));
            }
            Ok(Out { lines: info(d, &k), ..Default::default() })
        }
        "list" | "l" => {
            let p = w.opt("-p")?.map(str::to_lowercase);
            let p = if a.admin { p } else { Some(me.name.clone()) };
            let v: Vec<&str> = d.regions.iter().filter(|(_, r)| r.world == e.world && p.as_ref().map_or(true, |p| r.owners.players.contains(p) || r.members.players.contains(p))).map(|(k, _)| name_of(k)).collect();
            say(format!("§7Регионов {}: §f{}", v.len(), v.join("§7, §f")))
        }
        "select" | "sel" => {
            let k = find(d, &e, me, w.next().unwrap_or("."))?;
            mine(d, &k)?;
            let r = &d.regions[&k];
            if name_of(&k) == GLOBAL {
                return Err("У общего региона нет границ".into());
            }
            act(format!("§dВыделено: «{}», {}", name_of(&k), size(r)), Act::Select(r.min, r.max))
        }
        "teleport" | "tp" => {
            let k = find(d, &e, me, w.need("имя региона")?)?;
            if !a.admin && !d.member(&k, me) {
                return Err("Это не твой регион".into());
            }
            let msg = d.flag(&k, "teleport-message", me).and_then(Value::as_str).map(str::to_string);
            let p = match d.regions[&k].flags.get("teleport").or_else(|| d.regions[&k].flags.get("spawn")) {
                Some(f) => serde_json::from_value::<[f64; 5]>(f.v.clone()).map_err(|_| "Точка телепорта испорчена")?,
                None if a.admin && name_of(&k) != GLOBAL => {
                    let r = &d.regions[&k];
                    let mid = |i: usize| (r.min[i] as f64 + r.max[i] as f64 + 1.0) / 2.0;
                    let y = e.here.pos.map_or(64.0, |p| p[2]).clamp(r.min[1] as f64, r.max[1] as f64 + 1.0);
                    let (x, z) = if r.points.is_empty() || r.has(mid(0) as i32, r.min[1], mid(2) as i32) { (mid(0), mid(2)) } else { (r.points[0][0] as f64 + 0.5, r.points[0][1] as f64 + 0.5) };
                    [r.world as f64, x, y, z, 0.0]
                }
                None => return Err(format!("Точки нет. Поставить: /rg flag {} teleport here", name_of(&k))),
            };
            act("", Act::Teleport(p, msg))
        }
        "limits" => {
            admin()?;
            let who = w.need("default или группа ролей")?.to_lowercase();
            let mut l = if who == "default" { d.settings.claim.clone() } else { d.settings.claim_groups.get(&who).cloned().unwrap_or_default() };
            let Some(n) = w.next() else { return say(format!("§7{who}: регионов {}, площадь до {}", l.count, l.area)) };
            if n == "remove" && who != "default" {
                d.settings.claim_groups.remove(&who);
                return done(format!("{who}: как у всех"));
            }
            l.count = n.parse().ok().filter(|n| *n <= 1000).ok_or("/rg limits <группа> <сколько> <площадь>")?;
            l.area = w.need("площадь")?.parse().ok().filter(|n| (1..=100_000_000).contains(n)).ok_or("Площадь — число блоков")?;
            if who == "default" {
                d.settings.claim = l;
            } else {
                if !valid_id(&who) || d.settings.claim_groups.len() >= 50 {
                    return Err("Нет такой группы".into());
                }
                d.settings.claim_groups.insert(who.clone(), l);
            }
            done(format!("{who}: пределы изменены"))
        }
        "ownerflag" => {
            admin()?;
            let f = flags::get(w.need("флаг")?).ok_or("Нет такого флага")?;
            let set: &mut BTreeSet<String> = &mut d.settings.owner_flags;
            let on = !set.remove(f.k);
            if on {
                set.insert(f.k.into());
            }
            done(format!("{}: {}", f.k, if on { "владельцы меняют сами" } else { "только администратор" }))
        }
        "deny" => {
            admin()?;
            let t = line.trim_start()[4..].trim();
            if t.is_empty() || t.chars().count() > 200 {
                return Err("Текст: до 200 знаков; %what% — что запрещено".into());
            }
            d.settings.deny = t.into();
            done("Ответ на запрет изменён")
        }
        s => Err(format!("Нет команды «{s}». /rg help")),
    }
}

/// Остаток строки после флага (и -g группа) — с пробелами, как написан.
fn tail(line: &str, flag: &str, g: Option<&str>) -> String {
    let after = |s: &str, w: &str| -> Option<String> {
        let mut at = 0;
        while let Some(i) = s[at..].find(w) {
            let (a, b) = (at + i, at + i + w.len());
            let edge = |c: Option<char>| c.map_or(true, char::is_whitespace);
            if edge(s[..a].chars().next_back()) && edge(s[b..].chars().next()) {
                return Some(s[b..].to_string());
            }
            at = b;
        }
        None
    };
    // имя региона может совпасть с именем флага: отступаем от команды и имени
    let mut it = line.trim_start().splitn(3, char::is_whitespace);
    it.next();
    it.next();
    let rest = it.next().unwrap_or("");
    let mut t = after(rest, flag).unwrap_or_default();
    if let Some(g) = g {
        if let Some((i, _)) = t.match_indices("-g").next() {
            if let Some(x) = after(&t[i + 2..], g) {
                t = format!("{}{x}", &t[..i]);
            }
        }
    }
    t.trim().to_string()
}

pub fn info(d: &Data, k: &str) -> Vec<String> {
    let r = &d.regions[k];
    let mut out = vec![format!("§6Регион «{}» §7приоритет {}{}", title(d, k), r.priority, r.parent.as_ref().map_or(String::new(), |p| format!(", родитель «{p}»")))];
    if name_of(k) != GLOBAL {
        out.push(format!("§7{}: {} {} {} … {} {} {}", size(r), r.min[0], r.min[1], r.min[2], r.max[0], r.max[1], r.max[2]));
    }
    out.push(format!("§7Владельцы: §f{}", if r.owners.is_empty() { "нет".into() } else { r.owners.list() }));
    out.push(format!("§7Жители: §f{}", if r.members.is_empty() { "нет".into() } else { r.members.list() }));
    let f: Vec<String> = r.flags.iter().filter_map(|(f, v)| Some(format!("§f{f}{}: §7{}", v.g.as_ref().map_or(String::new(), |g| format!("§8 ({g})")), flags::show(flags::get(f)?, &v.v)))).collect();
    out.push(format!("§7Флаги: {}", if f.is_empty() { "нет".into() } else { f.join("§7, ") }));
    out
}

pub fn presets() -> Value {
    PRESETS.iter().map(|p| json!([p.0, p.1])).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::data::tests::who;

    fn admin() -> Actor {
        Actor { who: who("boss"), admin: true, claim: true }
    }
    fn env() -> Env {
        Env { sel: Some(([10, 0, 10], [0, 20, 0])), here: Here { pos: Some([0.0, 5.5, 1.0, 5.5, 90.0]), held: Some(4) }, ..Default::default() }
    }
    fn go(d: &mut Data, a: &Actor, l: &str) -> Result<Out, String> {
        let r = run(d, a, &env(), l);
        assert!(d.clone().repair().is_empty(), "{l}");
        r
    }

    #[test]
    fn whole_life_of_a_region() {
        let (mut d, a) = (Data::default(), admin());
        assert!(go(&mut d, &a, "define spawn Anna g:vip").unwrap().changed);
        let r = &d.regions["0/spawn"];
        assert_eq!((r.min, r.max), ([0, 0, 0], [10, 20, 10]));
        assert!(r.owners.players.contains("anna") && r.owners.groups.contains("vip"));
        assert!(go(&mut d, &a, "define Spawn").is_err() && go(&mut d, &a, "define 12").is_err() && go(&mut d, &a, "define a/b").is_err());
        go(&mut d, &a, "define Дом -r 3 -v").unwrap();
        assert_eq!((d.regions["0/дом"].min, d.regions["0/дом"].max), ([2, MIN_Y, 2], [8, MAX_Y, 8]));
        assert!(go(&mut d, &a, "define p --poly").is_err());
        go(&mut d, &a, "setparent дом spawn").unwrap();
        assert!(go(&mut d, &a, "setparent spawn дом").is_err() && go(&mut d, &a, "setparent spawn spawn").is_err());
        go(&mut d, &a, "setpriority дом 7").unwrap();
        go(&mut d, &a, "am дом vera,boris").unwrap();
        go(&mut d, &a, "rm дом vera").unwrap();
        assert!(go(&mut d, &a, "rm дом vera").is_err());
        go(&mut d, &a, "rename spawn Lobby").unwrap();
        assert_eq!(d.regions["0/дом"].parent.as_deref(), Some("lobby"));
        go(&mut d, &a, "flag lobby pvp deny").unwrap();
        go(&mut d, &a, "copy lobby дом").unwrap();
        assert!(d.regions["0/дом"].flags.contains_key("pvp"));
        assert_eq!(go(&mut d, &a, "select lobby").unwrap().act, Some(Act::Select([0, 0, 0], [10, 20, 10])));
        assert!(matches!(go(&mut d, &a, "tp lobby").unwrap().act, Some(Act::Teleport(p, None)) if p == [0.0, 5.5, 1.0, 5.5, 0.0]));
        go(&mut d, &a, "remove lobby").unwrap();
        assert_eq!(d.regions["0/дом"].parent, None);
        assert!(go(&mut d, &a, "info").unwrap().lines[0].contains("Дом"), "где стою");
    }

    #[test]
    fn flags_by_command() {
        let (mut d, a) = (Data::default(), admin());
        go(&mut d, &a, "define greeting").unwrap();
        go(&mut d, &a, "flag greeting greeting -g members &aПривет,  %player%!").unwrap();
        let f = &d.regions["0/greeting"].flags["greeting"];
        assert_eq!((f.v.as_str(), f.g.as_deref()), (Some("&aПривет,  %player%!"), Some("members")));
        go(&mut d, &a, "flag greeting entry deny").unwrap();
        assert_eq!(d.regions["0/greeting"].flags["entry"].g, None);
        go(&mut d, &a, "flag greeting entry -g all").unwrap();
        assert_eq!(d.regions["0/greeting"].flags["entry"].g.as_deref(), Some("all"));
        go(&mut d, &a, "flag greeting entry deny").unwrap();
        assert_eq!(d.regions["0/greeting"].flags["entry"].g.as_deref(), Some("all"), "группа остаётся");
        go(&mut d, &a, "flag greeting entry").unwrap();
        assert!(!d.regions["0/greeting"].flags.contains_key("entry") && go(&mut d, &a, "flag greeting entry").is_err());
        go(&mut d, &a, "flag greeting allow-block-break hand").unwrap();
        go(&mut d, &a, "flag greeting spawn here").unwrap();
        assert!(go(&mut d, &a, "flag greeting tnt deny").unwrap().lines[0].contains("пока нет"));
        assert!(go(&mut d, &a, "flag greeting чепуха deny").is_err());
        go(&mut d, &a, "flag __global__ pvp deny").unwrap();
        assert!(d.regions.contains_key("0/__global__"));
        for p in PRESETS {
            go(&mut d, &a, &format!("preset greeting {}", p.0)).unwrap();
        }
    }

    #[test]
    fn players_keep_to_their_own() {
        let (mut d, boss) = (Data::default(), admin());
        let vera = Actor { who: who("vera"), admin: false, claim: true };
        for l in ["define x", "bypass", "setpriority x 1", "flag __global__ pvp deny", "reload", "limits default 9 9"] {
            assert!(go(&mut d, &vera, l).is_err(), "{l}");
        }
        go(&mut d, &vera, "claim дом").unwrap();
        assert_eq!((d.regions["0/дом"].min[1], d.regions["0/дом"].max[1]), (MIN_Y, MAX_Y));
        go(&mut d, &vera, "flag дом greeting Привет").unwrap();
        assert!(go(&mut d, &vera, "flag дом fly allow").is_err(), "не из разрешённых");
        go(&mut d, &vera, "am дом boris").unwrap();
        assert!(go(&mut d, &vera, "am дом g:default").is_err() && go(&mut d, &vera, "ro дом vera").is_err());
        let boris = Actor { who: who("boris"), admin: false, claim: true };
        assert!(go(&mut d, &boris, "flag дом greeting Моё").is_err() && go(&mut d, &boris, "remove дом").is_err());
        assert!(go(&mut d, &boris, "claim рядом").unwrap_err().contains("чужой"));
        go(&mut d, &vera, "claim дом2").unwrap();
        assert!(go(&mut d, &vera, "claim дом3").unwrap_err().contains("уже 2"));
        go(&mut d, &vera, "remove дом2").unwrap();
        go(&mut d, &boss, "limits default 5 4").unwrap();
        assert!(go(&mut d, &vera, "claim дом3").unwrap_err().contains("большой"));
        let none = Actor { who: who("x"), ..Default::default() };
        assert!(go(&mut d, &none, "claim q").is_err());
        assert!(go(&mut d, &none, "info дом").unwrap().lines[0].contains("vera"));
    }
}
