//! Стойки для брони (docs/STANDS.md): поставить, подвинуть, придать позу, одеть, покрасить кожаную броню, подписать. Всё — в окне
//! редактора (клиентский модуль modules189/stands), сюда приходят готовые правки; показывает стойки ядро (lobby.rs, тип stand).
//! Хранятся в module/stands/stands.json, свои позы игроков — в poses.json. Тяжесть по умолчанию выключена.
use mc189_module_api::*;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{BTreeMap, HashMap};
use std::sync::Mutex;
use std::time::{Duration, Instant};

const DIR: &str = "module/stands";
const FILE: &str = "module/stands/stands.json";
const POSES: &str = "module/stands/poses.json";
const PERM: &str = "stand.admin";
const CH: &str = "MC189|StandEd";
/// Предмет «Стойка для брони» — им и ставят.
const ITEM: i16 = 416;
const HEAD: i16 = 397;
const PARTS: [&str; 6] = ["head", "body", "larm", "rarm", "lleg", "rleg"];
const WEAR: [&str; 6] = ["hand", "off", "helmet", "chest", "legs", "boots"];
const MAX_NAME: usize = 64;
const MAX_POSES: usize = 60;
const UNDO: usize = 60;
/// Дальше этого от игрока стойку не правят и не двигают.
const REACH: f64 = 48.0;

fn yes() -> bool {
    true
}

#[derive(Serialize, Deserialize, Clone, PartialEq, Debug)]
struct Wear {
    id: i16,
    #[serde(default)]
    damage: i16,
    /// цвет кожаной брони RRGGBB
    #[serde(default, skip_serializing_if = "Option::is_none")]
    color: Option<u32>,
    #[serde(default)]
    glint: bool,
    /// голова с картинкой (397:3): хэш текстуры и название
    #[serde(default, skip_serializing_if = "Option::is_none")]
    head: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    label: Option<String>,
    /// как предмет держат: сдвиг x y z в блоках, поворот x y z в градусах, размер; ещё три числа — углы руки, от которой его
    /// отвязали (docs/STANDS.md). Рисует модуль клиента
    #[serde(default, skip_serializing_if = "Option::is_none")]
    fit: Option<Vec<f64>>,
}

#[derive(Serialize, Deserialize, Clone, PartialEq, Debug)]
struct Stand {
    world: u32,
    x: f64,
    y: f64,
    z: f64,
    #[serde(default)]
    yaw: f32,
    #[serde(default)]
    name: String,
    #[serde(default)]
    show_name: bool,
    /// углы частей в градусах
    #[serde(default)]
    pose: BTreeMap<String, [f32; 3]>,
    #[serde(default = "yes")]
    arms: bool,
    #[serde(default = "yes")]
    base: bool,
    #[serde(default)]
    small: bool,
    #[serde(default)]
    invisible: bool,
    /// без тела для клика: сквозь неё можно ходить и нажимать
    #[serde(default)]
    marker: bool,
    #[serde(default)]
    gravity: bool,
    #[serde(default)]
    wear: BTreeMap<String, Wear>,
}

impl Stand {
    fn new(world: u32, x: f64, y: f64, z: f64, yaw: f32) -> Stand {
        let pose = [("head", [0.0; 3]), ("body", [0.0; 3]), ("larm", [-10.0, 0.0, -10.0]), ("rarm", [-15.0, 0.0, 10.0]), ("lleg", [-1.0, 0.0, -1.0]), ("rleg", [1.0, 0.0, 1.0])];
        Stand {
            world,
            x,
            y,
            z,
            yaw,
            name: String::new(),
            show_name: false,
            pose: pose.iter().map(|(k, v)| (k.to_string(), *v)).collect(),
            arms: true,
            base: true,
            small: false,
            invisible: false,
            marker: false,
            gravity: false,
            wear: BTreeMap::new(),
        }
    }

    fn spec(&self) -> String {
        let mut v = serde_json::to_value(self).unwrap();
        v["type"] = json!("stand");
        v["name"] = json!(color(&self.name));
        v.to_string()
    }
}

/// &a → §a.
fn color(s: &str) -> String {
    let c: Vec<char> = s.chars().collect();
    (0..c.len()).map(|i| if c[i] == '&' && c.get(i + 1).is_some_and(|n| "0123456789abcdefklmnorABCDEFKLMNOR".contains(*n)) { '§' } else { c[i] }).collect()
}

fn num(v: &Value) -> Option<f64> {
    v.as_f64().filter(|x| x.is_finite())
}

/// Угол в −180…180.
fn norm(a: f64) -> f32 {
    let r = (a + 180.0).rem_euclid(360.0) - 180.0;
    ((r * 10.0).round() / 10.0) as f32
}

fn wear(v: &Value) -> Result<Wear, String> {
    let id = v["id"].as_i64().filter(|i| (1..=32000).contains(i)).ok_or("предмет: не тот id")? as i16;
    let damage = v["damage"].as_i64().unwrap_or(0).clamp(0, 32767) as i16;
    let head = v["head"].as_str().filter(|h| id == HEAD && damage == 3 && (40..=80).contains(&h.len()) && h.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))).map(str::to_string);
    Ok(Wear {
        id,
        damage,
        label: v["label"].as_str().filter(|_| head.is_some()).map(|l| l.chars().filter(|c| !c.is_control()).take(48).collect()),
        head,
        fit: if v["fit"].is_null() { None } else { Some(fit(&v["fit"])?) },
        color: v["color"].as_u64().filter(|c| *c <= 0xFF_FFFF && (298..=301).contains(&id)).map(|c| c as u32),
        glint: v["glint"].as_bool().unwrap_or(false),
    })
}

/// Положение предмета в руке: в разумных пределах, иначе предмет улетит из виду.
fn fit(v: &Value) -> Result<Vec<f64>, String> {
    let a: Vec<f64> = v.as_array().into_iter().flatten().filter_map(num).collect();
    if v.as_array().is_none_or(|l| l.len() != a.len()) || !matches!(a.len(), 7 | 10) {
        return Err("положение предмета: нужны 7 или 10 чисел".into());
    }
    Ok(a.iter().enumerate().map(|(i, x)| match i {
        0..=2 => (x.clamp(-3.0, 3.0) * 1000.0).round() / 1000.0,
        6 => (x.clamp(0.05, 8.0) * 1000.0).round() / 1000.0,
        _ => (norm(*x) as f64 * 10.0).round() / 10.0,
    }).collect())
}

/// Правка из редактора: нет поля — остаётся как было; ошибка — стойка не меняется.
fn apply(s: &mut Stand, v: &Value) -> Result<(), String> {
    let mut m = s.clone();
    for (k, f) in [("x", &mut m.x), ("y", &mut m.y), ("z", &mut m.z)] {
        if let Some(n) = num(&v[k]) {
            *f = (n * 1000.0).round() / 1000.0;
        }
    }
    if let Some(n) = num(&v["yaw"]) {
        m.yaw = norm(n);
    }
    if let Some(n) = v["name"].as_str() {
        if n.chars().count() > MAX_NAME || n.chars().any(char::is_control) {
            return Err(format!("имя — до {MAX_NAME} знаков"));
        }
        m.name = n.replace('§', "&");
    }
    for (k, f) in [("show_name", &mut m.show_name), ("arms", &mut m.arms), ("base", &mut m.base), ("small", &mut m.small), ("invisible", &mut m.invisible), ("marker", &mut m.marker), ("gravity", &mut m.gravity)] {
        if let Some(b) = v[k].as_bool() {
            *f = b;
        }
    }
    if let Some(o) = v["pose"].as_object() {
        for (k, a) in o {
            if !PARTS.contains(&k.as_str()) {
                return Err(format!("части «{k}» нет"));
            }
            let (Some(x), Some(y), Some(z)) = (num(&a[0]), num(&a[1]), num(&a[2])) else { return Err(format!("{k}: нужны три угла")) };
            m.pose.insert(k.clone(), [norm(x), norm(y), norm(z)]);
        }
    }
    if let Some(o) = v["wear"].as_object() {
        for (k, w) in o {
            if !WEAR.contains(&k.as_str()) {
                return Err(format!("места «{k}» нет"));
            }
            if w.is_null() {
                m.wear.remove(k);
            } else {
                m.wear.insert(k.clone(), wear(w)?);
            }
        }
    }
    *s = m;
    Ok(())
}

/// Опора: блок, на котором стоят. Трава, цветы, вода, факелы, таблички и прочее — насквозь.
fn solid(block: u32) -> bool {
    let id = block >> 4;
    id != 0 && !matches!(id, 6 | 8..=11 | 27 | 28 | 30..=32 | 36..=40 | 50 | 51 | 55 | 59 | 63 | 66 | 68..=70 | 72 | 75..=77 | 83 | 90 | 104..=106 | 115 | 119 | 131 | 132 | 141..=143 | 147 | 148 | 157 | 175..=177)
}

#[derive(Serialize, Deserialize, Clone)]
struct Pose {
    name: String,
    pose: BTreeMap<String, [f32; 3]>,
}

/// Правки одного игрока: (номер стойки, какой она была; None — её не было).
#[derive(Default)]
struct Session {
    undo: Vec<(u32, Option<Stand>)>,
    redo: Vec<(u32, Option<Stand>)>,
    /// номер движения мыши: пока он тот же, снимок для «Отменить» один
    gesture: i64,
}

#[derive(Default)]
struct St {
    stands: BTreeMap<u32, Stand>,
    handles: HashMap<u32, u32>,
    poses: BTreeMap<String, Vec<Pose>>,
    sessions: HashMap<Player, Session>,
    dirty: bool,
    ticks: u64,
    /// когда игрок последний раз нажал на стойку или поставил её: тот же щелчок 1.8.9 шлёт ещё раз — как предмет в руке
    clicked: HashMap<Player, Instant>,
}

#[derive(Default)]
struct Stands {
    st: Mutex<St>,
}

fn load<T: for<'a> Deserialize<'a> + Default>(path: &str) -> Result<T, String> {
    match std::fs::read_to_string(path) {
        Ok(t) => serde_json::from_str(&t).map_err(|e| format!("{path}: {e}")),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(T::default()),
        Err(e) => Err(format!("{path}: {e}")),
    }
}

fn save<T: Serialize>(path: &str, v: &T) -> Result<(), String> {
    std::fs::create_dir_all(DIR).map_err(|e| e.to_string())?;
    let tmp = format!("{path}.tmp");
    std::fs::write(&tmp, serde_json::to_string_pretty(v).unwrap()).and_then(|_| std::fs::rename(&tmp, path)).map_err(|e| format!("{path}: {e}"))
}

impl Stands {
    fn show(&self, s: &Server, st: &mut St, id: u32) {
        let Some(n) = st.stands.get(&id) else {
            if let Some(h) = st.handles.remove(&id) {
                s.entity_remove(h);
            }
            return;
        };
        let sp = n.spec();
        if st.handles.get(&id).is_some_and(|h| s.entity_update(*h, &sp)) {
            return;
        }
        if let Some(h) = st.handles.remove(&id) {
            s.entity_remove(h);
        }
        if let Some(h) = s.entity_create(&sp) {
            st.handles.insert(id, h);
        }
    }

    fn show_all(&self, s: &Server, st: &mut St) {
        for (_, h) in std::mem::take(&mut st.handles) {
            s.entity_remove(h);
        }
        for id in st.stands.keys().copied().collect::<Vec<_>>() {
            self.show(s, st, id);
        }
    }

    fn near(p: &Pos, n: &Stand) -> f64 {
        if p.world != n.world {
            return f64::INFINITY;
        }
        ((n.x - p.x).powi(2) + (n.y - p.y).powi(2) + (n.z - p.z).powi(2)).sqrt()
    }

    /// Запомнить, какой стойка была; новая правка стирает «Вернуть».
    fn remember(st: &mut St, p: Player, id: u32) {
        let was = st.stands.get(&id).cloned();
        let q = st.sessions.entry(p).or_default();
        q.undo.push((id, was));
        if q.undo.len() > UNDO {
            q.undo.remove(0);
        }
        q.redo.clear();
    }

    fn put(&self, s: &Server, st: &mut St, id: u32, v: Option<Stand>) {
        match v {
            Some(v) => st.stands.insert(id, v),
            None => st.stands.remove(&id),
        };
        st.dirty = true;
        self.show(s, st, id);
    }

    fn create(&self, s: &Server, st: &mut St, p: Player, v: Stand) -> u32 {
        let id = st.stands.keys().next_back().copied().unwrap_or(0).max(st.sessions.values().flat_map(|q| q.undo.iter().chain(&q.redo)).map(|x| x.0).max().unwrap_or(0)) + 1;
        Self::remember(st, p, id);
        self.put(s, st, id, Some(v));
        id
    }

    fn send(&self, s: &Server, p: Player, v: &Value) {
        s.send_plugin(p, CH, v.to_string().as_bytes());
    }

    /// Состояние редактору: op — open (открыть окно) или state (обновить открытое).
    fn state(&self, s: &Server, st: &St, p: Player, op: &str, id: Option<u32>, msg: &str) {
        let who = s.player_name(p).unwrap_or_default().to_lowercase();
        let q = st.sessions.get(&p);
        let pos = s.player_pos(p);
        let mut around: Vec<(f64, u32, &Stand)> = st.stands.iter().filter_map(|(i, n)| pos.as_ref().map(|p| (Self::near(p, n), *i, n))).filter(|x| x.0 < REACH).collect();
        around.sort_by(|a, b| a.0.total_cmp(&b.0));
        self.send(
            s,
            p,
            &json!({
                "op": op, "id": id, "stand": id.and_then(|i| st.stands.get(&i)), "msg": msg,
                "poses": st.poses.get(&who), "undo": q.is_some_and(|q| !q.undo.is_empty()), "redo": q.is_some_and(|q| !q.redo.is_empty()),
                "near": around.iter().take(20).map(|(d, i, n)| json!({ "id": i, "name": n.name, "far": (d * 10.0).round() / 10.0 })).collect::<Vec<_>>(),
            }),
        );
    }

    fn nearest(st: &St, pos: &Pos, max: f64) -> Option<u32> {
        st.stands.iter().map(|(i, n)| (Self::near(pos, n), *i)).filter(|x| x.0 < max).min_by(|a, b| a.0.total_cmp(&b.0)).map(|x| x.1)
    }

    fn editor(&self, s: &Server, p: Player, v: &Value) {
        let Some(pos) = s.player_pos(p) else { return };
        let mut g = self.st.lock().unwrap();
        let st = &mut *g;
        let id = v["id"].as_u64().unwrap_or(0) as u32;
        let op = v["op"].as_str().unwrap_or("");
        match op {
            "undo" | "redo" => {
                let Some(q) = st.sessions.get_mut(&p) else { return };
                let Some((i, was)) = (if op == "undo" { q.undo.pop() } else { q.redo.pop() }) else { return };
                let now = (i, st.stands.get(&i).cloned());
                if op == "undo" { q.redo.push(now) } else { q.undo.push(now) }
                q.gesture = 0;
                self.put(s, st, i, was);
                let show = if st.stands.contains_key(&i) { Some(i) } else { Self::nearest(st, &pos, REACH) };
                return self.state(s, st, p, "state", show, if op == "undo" { "Отменено" } else { "Возвращено" });
            }
            "create" => {
                let a = (pos.yaw as f64).to_radians();
                let mut n = Stand::new(pos.world, pos.x - a.sin() * 2.0, pos.y, pos.z + a.cos() * 2.0, norm(pos.yaw as f64 + 180.0));
                n.x = (n.x * 100.0).round() / 100.0;
                n.z = (n.z * 100.0).round() / 100.0;
                let i = self.create(s, st, p, n);
                return self.state(s, st, p, "state", Some(i), "Новая стойка");
            }
            "pose_save" | "pose_del" => {
                let who = s.player_name(p).unwrap_or_default().to_lowercase();
                let name: String = v["name"].as_str().unwrap_or("").trim().chars().take(24).collect();
                let l = st.poses.entry(who).or_default();
                if op == "pose_del" {
                    l.retain(|x| x.name != name);
                } else if let Some(n) = st.stands.get(&id).filter(|_| !name.is_empty()) {
                    let new = Pose { name: name.clone(), pose: n.pose.clone() };
                    match l.iter().position(|x| x.name == name) {
                        Some(i) => l[i] = new,
                        None if l.len() < MAX_POSES => l.push(new),
                        None => return self.state(s, st, p, "state", Some(id), "Своих поз уже 60 — удали лишние"),
                    }
                }
                let e = save(POSES, &st.poses).err();
                return self.state(s, st, p, "state", Some(id), e.as_deref().unwrap_or(if op == "pose_del" { "Поза удалена" } else { "Поза сохранена" }));
            }
            "pick" => return self.state(s, st, p, "state", st.stands.contains_key(&id).then_some(id), ""),
            _ => {}
        }
        let Some(n) = st.stands.get(&id).cloned() else { return self.state(s, st, p, "state", None, "Этой стойки уже нет") };
        if Self::near(&pos, &n) > REACH {
            return self.state(s, st, p, "state", Some(id), "Стойка слишком далеко — подойди ближе");
        }
        let mut m = n.clone();
        let mut msg = "";
        match op {
            "set" => {
                if let Err(e) = apply(&mut m, &v["stand"]) {
                    return self.state(s, st, p, "state", Some(id), &e);
                }
                if Self::near(&pos, &m) > REACH {
                    return self.state(s, st, p, "state", Some(id), "Дальше двигать нельзя — подойди ближе");
                }
                let q = st.sessions.entry(p).or_default();
                let g = v["g"].as_i64().unwrap_or(0);
                let same = g != 0 && g == q.gesture;
                q.gesture = g;
                if m == n {
                    return;
                }
                if !same {
                    Self::remember(st, p, id);
                }
                let first = !same;
                self.put(s, st, id, Some(m));
                if first {
                    self.state(s, st, p, "state", Some(id), ""); // кнопка «Отменить» ожила
                }
                return;
            }
            "hand" => {
                let slot = v["slot"].as_str().unwrap_or("");
                if !WEAR.contains(&slot) {
                    return;
                }
                let held = s.player_info(p).map_or(36, |i| 36 + i.held as i32);
                match s.get_slot(p, held).filter(|i| !i.is_empty()) {
                    Some(it) => {
                        let (head, label) = s.head_at(p, held).unzip();
                        let fit = m.wear.get(slot).and_then(|w| w.fit.clone());
                        m.wear.insert(slot.into(), Wear { id: it.id, damage: it.damage, color: None, glint: false, head, label, fit });
                        msg = "Взято из твоей руки";
                    }
                    None => return self.state(s, st, p, "state", Some(id), "В руке пусто"),
                }
            }
            "here" => (m.world, m.x, m.y, m.z) = (pos.world, pos.x, pos.y, pos.z),
            "face" => m.yaw = norm((m.x - pos.x).atan2(pos.z - m.z).to_degrees()),
            "center" => (m.x, m.z) = (m.x.floor() + 0.5, m.z.floor() + 0.5),
            "ground" => match ground(s, &m) {
                Some(y) => m.y = y,
                None => return self.state(s, st, p, "state", Some(id), "Под стойкой нет земли"),
            },
            "dup" => {
                let a = (pos.yaw as f64).to_radians();
                m.x += a.cos();
                m.z += a.sin();
                let i = self.create(s, st, p, m);
                return self.state(s, st, p, "state", Some(i), "Копия рядом");
            }
            "delete" => {
                Self::remember(st, p, id);
                self.put(s, st, id, None);
                let next = Self::nearest(st, &pos, 8.0);
                return self.state(s, st, p, "state", next, "Удалена. Вернуть — «Отменить»");
            }
            _ => return,
        }
        if m != n {
            Self::remember(st, p, id);
            self.put(s, st, id, Some(m));
        }
        self.state(s, st, p, "state", Some(id), msg);
    }

    fn flush(&self, s: &Server, st: &mut St) {
        if !st.dirty {
            return;
        }
        match save(FILE, &st.stands) {
            Ok(()) => st.dirty = false,
            Err(e) => s.log(&format!("стойки не сохранены: {e}")),
        }
    }
}

/// Земля под стойкой (до 64 блоков вниз).
fn ground(s: &Server, n: &Stand) -> Option<f64> {
    let (x, z) = (n.x.floor() as i32, n.z.floor() as i32);
    let top = (n.y - 0.001).floor() as i32;
    (0..64).map(|d| top - d).find(|y| solid(s.get_block(n.world, x, *y, z))).map(|y| y as f64 + 1.0)
}

const HELP: &str = "§e/stand §7— редактор ближней стойки (или ПКМ по ней) | §e/stand new §7— поставить | §e/stand list §7| §e/stand tp <номер> §7| §e/stand reload§7. Ещё — предметом «Стойка для брони»";

impl Module for Stands {
    fn enable(&self, s: &Server) {
        s.register_command("stand", "стойки для брони: редактор поз, брони и предметов");
        let mut st = self.st.lock().unwrap();
        match load(FILE) {
            Ok(v) => st.stands = v,
            Err(e) => s.log(&format!("§c{e}")),
        }
        match load(POSES) {
            Ok(v) => st.poses = v,
            Err(e) => s.log(&format!("§c{e}")),
        }
        self.show_all(s, &mut st);
        s.log(&format!("стоек: {}", st.stands.len()));
    }

    fn disable(&self, s: &Server) {
        let mut st = self.st.lock().unwrap();
        self.flush(s, &mut st);
    }

    fn quit(&self, _s: &Server, p: Player) {
        let mut st = self.st.lock().unwrap();
        st.sessions.remove(&p);
        st.clicked.remove(&p);
    }

    fn tick(&self, s: &Server) {
        let mut g = self.st.lock().unwrap();
        let st = &mut *g;
        st.ticks += 1;
        if st.ticks % 2 == 0 {
            // падают только те, кому включили тяжесть
            let fall: Vec<(u32, f64)> = st.stands.iter().filter(|(_, n)| n.gravity).filter_map(|(i, n)| ground(s, n).filter(|y| *y < n.y - 0.001).map(|y| (*i, y.max(n.y - 0.6)))).collect();
            for (i, y) in fall {
                if let Some(n) = st.stands.get_mut(&i) {
                    n.y = y;
                }
                st.dirty = true;
                self.show(s, st, i);
            }
        }
        if st.ticks % 40 == 0 {
            self.flush(s, st);
        }
    }

    /// ПКМ предметом «Стойка для брони» по блоку.
    fn use_item(&self, s: &Server, p: Player, kind: u32, slot: i32, item: Item) -> bool {
        if item.id != ITEM || kind != use_kind::RIGHT {
            return false;
        }
        if !s.has_perm(p, PERM) {
            s.action_bar(p, "§cСтойки ставят администраторы");
            return true;
        }
        let now = Instant::now();
        if self.st.lock().unwrap().clicked.insert(p, now).is_some_and(|t| now - t < Duration::from_millis(600)) {
            return true;
        }
        let Some(pos) = s.player_pos(p) else { return true };
        let (yaw, pitch) = ((pos.yaw as f64).to_radians(), (pos.pitch as f64).to_radians());
        let dir = [-yaw.sin() * pitch.cos(), -pitch.sin(), yaw.cos() * pitch.cos()];
        let hit = s.raycast(pos.world, [pos.x, pos.y + 1.62, pos.z], dir, 5.0, Some(p));
        if hit.kind != 1 {
            return true;
        }
        let mut n = Stand::new(pos.world, (hit.x * 100.0).round() / 100.0, hit.y, (hit.z * 100.0).round() / 100.0, 0.0);
        n.y = ground(s, &Stand { y: hit.y + 0.6, ..n.clone() }).filter(|y| (*y - hit.y).abs() < 1.5).unwrap_or(hit.y);
        n.yaw = norm(((pos.yaw as f64 + 180.0) / 45.0).round() * 45.0);
        let mut st = self.st.lock().unwrap();
        let id = self.create(s, &mut st, p, n);
        self.state(s, &st, p, "open", Some(id), "Стойка поставлена");
        drop(st);
        if s.player_info(p).is_some_and(|i| i.gamemode == 0) {
            let left = if item.count > 1 { Item { count: item.count - 1, ..item } } else { Item::EMPTY };
            s.set_slot(p, slot, Some(ITEM), left);
        }
        true
    }

    fn entity_click(&self, s: &Server, p: Player, handle: u32, act: u32) -> bool {
        let mut st = self.st.lock().unwrap();
        st.clicked.insert(p, Instant::now());
        let Some(id) = st.handles.iter().find(|(_, h)| **h == handle).map(|(i, _)| *i) else { return false };
        if act == click::RIGHT && s.has_perm(p, PERM) {
            self.state(s, &st, p, "open", Some(id), "");
        }
        true
    }

    fn plugin_message(&self, s: &Server, p: Player, channel: &str, data: &[u8]) -> bool {
        if channel != CH {
            return false;
        }
        if !s.has_perm(p, PERM) || data.len() > 30000 {
            return true;
        }
        if let Ok(v) = serde_json::from_slice::<Value>(data) {
            self.editor(s, p, &v);
        }
        true
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if name != "stand" {
            return false;
        }
        if !s.has_perm(p, PERM) {
            s.send_message(p, "§cНет прав (stand.admin)");
            return true;
        }
        let a: Vec<&str> = args.split_whitespace().collect();
        match a.as_slice() {
            ["reload"] => {
                let mut st = self.st.lock().unwrap();
                match load(FILE) {
                    Ok(v) => {
                        st.stands = v;
                        st.sessions.clear();
                        st.dirty = false;
                        self.show_all(s, &mut st);
                        s.send_message(p, &format!("§aСтоек: {}", st.stands.len()));
                    }
                    Err(e) => {
                        s.send_message(p, &format!("§c{e}"));
                    }
                }
            }
            ["list"] => {
                let st = self.st.lock().unwrap();
                s.send_message(p, &format!("§6Стоек: {}", st.stands.len()));
                for (i, n) in st.stands.iter().take(40) {
                    s.send_message(p, &format!("§e{i} §f{} §7мир {} {:.0} {:.0} {:.0}", color(&n.name), n.world, n.x, n.y, n.z));
                }
            }
            ["tp", n] => {
                let st = self.st.lock().unwrap();
                let to = n.parse::<u32>().ok().and_then(|i| st.stands.get(&i)).map(|n| (n.world, n.x, n.y, n.z));
                drop(st);
                match (to, s.player_pos(p)) {
                    (Some((w, x, y, z)), Some(pos)) if w == pos.world => {
                        s.move_to(p, x, y, z);
                    }
                    (Some(_), Some(_)) => {
                        s.send_message(p, "§cОна в другом мире");
                    }
                    _ => {
                        s.send_message(p, "§cНет такой стойки (/stand list)");
                    }
                }
            }
            [] | ["new"] => {
                let Some(pos) = s.player_pos(p) else {
                    s.send_message(p, HELP);
                    return true;
                };
                let near = if a.is_empty() { Self::nearest(&self.st.lock().unwrap(), &pos, 12.0) } else { None };
                if near.is_none() {
                    self.editor(s, p, &json!({ "op": "create" }));
                }
                let st = self.st.lock().unwrap();
                let id = near.or_else(|| st.sessions.get(&p).and_then(|q| q.undo.last()).map(|x| x.0));
                self.state(s, &st, p, "open", id, if near.is_none() { "Новая стойка" } else { "" });
            }
            _ => {
                s.send_message(p, HELP);
            }
        }
        true
    }
}

module!(Stands, "stands", "0.1.0");

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn new_has_no_gravity_and_spec_is_full() {
        let mut n = Stand::new(0, 1.5, 4.0, 2.5, 90.0);
        assert!(!n.gravity && n.arms && n.base && !n.show_name);
        apply(&mut n, &json!({ "name": "&aИмя", "show_name": true, "wear": { "chest": { "id": 299, "color": 0xFF00AA, "glint": true }, "hand": { "id": 276, "color": 5 } } })).unwrap();
        let v: Value = serde_json::from_str(&n.spec()).unwrap();
        assert_eq!((v["type"].as_str(), v["name"].as_str()), (Some("stand"), Some("§aИмя")));
        assert_eq!(v["wear"]["chest"]["color"], 0xFF00AA);
        assert!(v["wear"]["hand"].get("color").is_none()); // меч не красится
        assert_eq!(v["pose"]["rarm"], json!([-15.0, 0.0, 10.0]));
        // сохранение и чтение — то же самое
        let t = serde_json::to_string(&BTreeMap::from([(7u32, n.clone())])).unwrap();
        assert_eq!(serde_json::from_str::<BTreeMap<u32, Stand>>(&t).unwrap()[&7], n);
    }

    #[test]
    fn edits_are_checked() {
        let n = Stand::new(0, 0.0, 4.0, 0.0, 0.0);
        for bad in [json!({ "pose": { "tail": [0, 0, 0] } }), json!({ "pose": { "head": [0, "x", 0] } }), json!({ "wear": { "ring": { "id": 1 } } }), json!({ "wear": { "hand": { "id": 0 } } }), json!({ "name": "a".repeat(65) }), json!({ "name": "a\nb" })] {
            let mut m = n.clone();
            assert!(apply(&mut m, &bad).is_err(), "{bad}");
            assert_eq!(m, n);
        }
        let mut m = n.clone();
        apply(&mut m, &json!({ "pose": { "head": [370, -190, 12.34] }, "yaw": 270, "x": 1.23456, "y": f64::NAN, "name": "§cX", "gravity": true })).unwrap();
        assert_eq!(m.pose["head"], [10.0, 170.0, 12.3]);
        assert_eq!((m.yaw, m.x, m.y, m.name.as_str(), m.gravity), (-90.0, 1.235, 4.0, "&cX", true));
        apply(&mut m, &json!({ "wear": { "hand": { "id": 276 } } })).unwrap();
        apply(&mut m, &json!({ "wear": { "hand": null } })).unwrap();
        assert!(m.wear.is_empty());
    }

    #[test]
    fn heads_and_fit() {
        let hash = "0123456789abcdef".repeat(4);
        let mut m = Stand::new(0, 0.0, 4.0, 0.0, 0.0);
        apply(&mut m, &json!({ "wear": { "hand": { "id": 397, "damage": 3, "head": hash, "label": "Cat", "fit": [9, 0.12345, -1, 270, 0, 0, 100, 10, 20, 30] }, "off": { "id": 276, "head": hash, "label": "x" } } })).unwrap();
        assert_eq!(m.wear["hand"].fit, Some(vec![3.0, 0.123, -1.0, -90.0, 0.0, 0.0, 8.0, 10.0, 20.0, 30.0]));
        assert_eq!((m.wear["hand"].head.as_deref(), m.wear["hand"].label.as_deref()), (Some(hash.as_str()), Some("Cat")));
        assert!(m.wear["off"].head.is_none() && m.wear["off"].label.is_none());
        for bad in [json!([1, 2, 3]), json!([0, 0, 0, 0, 0, 0, "x"]), json!("big")] {
            assert!(apply(&mut m, &json!({ "wear": { "hand": { "id": 1, "fit": bad } } })).is_err());
        }
    }

    #[test]
    fn ground_blocks() {
        assert!(solid(1 << 4) && solid(5000 << 4) && !solid(0) && !solid(31 << 4 | 1) && !solid(9 << 4));
    }
}
