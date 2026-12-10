//! Таблички 26.3 (блоки <порода>_sign / _hanging_sign / _wall_sign / _wall_hanging_sign из mc189_blocks.txt):
//! какую ставить по грани клика, что выпадает, и текст. В 1.8.9 у таких блоков нет сущности-таблички, поэтому
//! клиент (loader/src-mc/Mc189Sign.java) хранит текст сам по позиции и рисует его поверх модели. Пакеты — ванильные:
//! 0x36 открыть редактор (клиент сам заводит пустую табличку), 0x12 от клиента — строки, 0x33 — текст игрокам.
//! Хранение — signs.json в папке мира. Текст только обычный (без кликов и событий из JSON).
use crate::proto::Buf;
use crate::{send, Shared};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::OnceLock;

pub type Key = (usize, i32, i32, i32);

/// Сколько блоков вокруг игрока рассылать тексты.
const RANGE: i32 = 96;
/// Длина строки: в 1.8.9 редактор и так режет по ширине (90 точек), это — защита от чужого клиента.
const MAX_CHARS: usize = 32;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Type {
    Standing,
    Hanging,
    Wall,
    WallHanging,
}

struct Ids {
    /// id блока → (вид, id предмета: стоячей/висячей той же породы)
    by_id: HashMap<u16, (Type, u16)>,
    /// id стоячей → id настенной; id висячей → id настенной висячей
    wall_of: HashMap<u16, u16>,
}

fn ids() -> &'static Ids {
    static I: OnceLock<Ids> = OnceLock::new();
    I.get_or_init(|| {
        let mut by_id = HashMap::new();
        let mut wall_of = HashMap::new();
        for (id, name) in crate::blocks::all_names() {
            let (t, base, wall) = if let Some(w) = name.strip_suffix("_wall_hanging_sign") {
                (Type::WallHanging, format!("{w}_hanging_sign"), None)
            } else if let Some(w) = name.strip_suffix("_hanging_sign") {
                (Type::Hanging, name.clone(), Some(format!("{w}_wall_hanging_sign")))
            } else if let Some(w) = name.strip_suffix("_wall_sign") {
                (Type::Wall, format!("{w}_sign"), None)
            } else if name.ends_with("_sign") && crate::blocks::get(id).is_some() {
                let w = name.strip_suffix("_sign").unwrap();
                (Type::Standing, name.clone(), Some(format!("{w}_wall_sign")))
            } else {
                continue;
            };
            let Some(item) = crate::blocks::id_by_name(&base) else { continue };
            by_id.insert(id, (t, item));
            if let Some(wid) = wall.and_then(|w| crate::blocks::id_by_name(&w)) {
                wall_of.insert(id, wid);
            }
        }
        Ids { by_id, wall_of }
    })
}

pub fn kind(id: u16) -> Option<Type> {
    ids().by_id.get(&id).map(|v| v.0)
}

/// Что выпадает из таблички: настенная — предмет стоячей (висячей) той же породы.
pub fn item_of(id: u16) -> Option<u16> {
    ids().by_id.get(&id).map(|v| v.1)
}

pub fn rotation(yaw: f32) -> u16 {
    crate::blocks::rotation16(yaw)
}

/// Табличка из предмета `item` по грани клика `face`: (id блока, meta) или None — сюда нельзя
/// (стоячую — на потолок, висячую — на пол).
pub fn place(item: u16, face: u8, yaw: f32) -> Option<(u16, u16)> {
    let t = kind(item)?;
    let wall = ids().wall_of.get(&item).copied();
    let y = yaw.rem_euclid(360.0);
    match (t, face) {
        (Type::Standing, 1) | (Type::Hanging, 0) => Some((item, rotation(yaw))),
        // настенная смотрит от стены — в сторону грани (meta = индекс EnumFacing)
        (Type::Standing, 2..=5) => Some((wall?, face as u16)),
        // настенная висячая — поперёк стены (перекладина из стены), лицом к игроку
        (Type::Hanging, 2 | 3) => Some((wall?, if y > 0.0 && y < 180.0 { 5 } else { 4 })),
        (Type::Hanging, 4 | 5) => Some((wall?, if y > 90.0 && y < 270.0 { 3 } else { 2 })),
        _ => None,
    }
}

struct View {
    wid: usize,
    wy: i32,
    seen: HashSet<Key>,
}

pub struct Signs {
    map: HashMap<Key, [String; 4]>,
    dirs: Vec<PathBuf>,
    dirty: bool,
    views: HashMap<i32, View>,
}

impl Signs {
    pub fn load(dirs: Vec<PathBuf>) -> Self {
        let mut map = HashMap::new();
        for (wid, d) in dirs.iter().enumerate() {
            let Some(v) = std::fs::read(d.join("signs.json")).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()) else { continue };
            for s in v["signs"].as_array().into_iter().flatten() {
                let a = |i: usize| s.get(i).and_then(Value::as_i64).unwrap_or(0) as i32;
                let l = |i: usize| s.get(3 + i).and_then(Value::as_str).unwrap_or("").to_string();
                map.insert((wid, a(0), a(1), a(2)), [l(0), l(1), l(2), l(3)]);
            }
        }
        Self { map, dirs, dirty: false, views: HashMap::new() }
    }

    fn save(&mut self) {
        if !self.dirty {
            return;
        }
        self.dirty = false;
        for (wid, d) in self.dirs.iter().enumerate() {
            let mut keys: Vec<&Key> = self.map.keys().filter(|k| k.0 == wid).collect();
            keys.sort();
            let arr: Vec<Value> = keys
                .iter()
                .map(|k| {
                    let l = &self.map[*k];
                    json!([k.1, k.2, k.3, l[0], l[1], l[2], l[3]])
                })
                .collect();
            let path = d.join("signs.json");
            if arr.is_empty() && !path.exists() {
                continue;
            }
            let tmp = d.join("signs.json.tmp");
            let ok = serde_json::to_vec_pretty(&json!({ "version": 1, "signs": arr }))
                .ok()
                .and_then(|b| std::fs::write(&tmp, b).ok())
                .and_then(|_| std::fs::rename(&tmp, &path).ok());
            if ok.is_none() {
                println!("ВНИМАНИЕ: {} не сохранён", path.display());
                self.dirty = true;
            }
        }
    }
}

/// Строка из JSON клиента → чистый текст (берём только «text» и «extra», без событий).
fn plain(raw: &str) -> String {
    fn walk(v: &Value, out: &mut String) {
        match v {
            Value::String(s) => out.push_str(s),
            Value::Object(o) => {
                if let Some(t) = o.get("text") {
                    walk(t, out);
                }
                for e in o.get("extra").and_then(Value::as_array).into_iter().flatten() {
                    walk(e, out);
                }
            }
            Value::Array(a) => a.iter().for_each(|e| walk(e, out)),
            _ => {}
        }
    }
    let mut s = String::new();
    match serde_json::from_str::<Value>(raw) {
        Ok(v) => walk(&v, &mut s),
        Err(_) => s.push_str(raw),
    }
    s.chars().filter(|c| !c.is_control() && *c != '§').take(MAX_CHARS).collect()
}

fn packet(x: i32, y: i32, z: i32, l: &[String; 4]) -> Vec<u8> {
    let mut b = Buf::packet(0x33);
    b.position(x, y, z);
    for s in l {
        b.string(&json!({ "text": s }).to_string());
    }
    b.take()
}

/// Игрок дописал табличку (0x12). Ключ — мировые координаты. false — не табличка (отказ).
pub fn set(sh: &Shared, key: Key, raw: [String; 4]) -> bool {
    let b = sh.worlds[key.0].lock().unwrap().get(key.1, key.2, key.3);
    if kind(b >> 4).is_none() {
        return false;
    }
    let l = [plain(&raw[0]), plain(&raw[1]), plain(&raw[2]), plain(&raw[3])];
    let mut s = sh.signs.lock().unwrap();
    s.map.insert(key, l);
    s.dirty = true;
    // разослать заново всем, кто её видел
    for v in s.views.values_mut() {
        v.seen.remove(&key);
    }
    true
}

/// Блок на месте таблички сменился: текст забываем (клиент сам перестанет рисовать — блока нет).
pub fn removed(sh: &Shared, key: Key) {
    let mut s = sh.signs.lock().unwrap();
    if s.map.remove(&key).is_some() {
        s.dirty = true;
        for v in s.views.values_mut() {
            v.seen.remove(&key);
        }
    }
}

/// Раз в полсекунды: тексты табличек рядом — тем, кто их ещё не получил; раз в 30 с — запись.
pub fn tick(sh: &Shared, n: u64) {
    let eyes: Vec<_> = sh.player_eyes();
    let mut out = Vec::new();
    {
        let mut s = sh.signs.lock().unwrap();
        s.views.retain(|eid, _| eyes.iter().any(|e| e.0 == *eid));
        let Signs { map, views, .. } = &mut *s;
        for (eid, wid, wy, x, z, tx) in &eyes {
            let v = views.entry(*eid).or_insert(View { wid: *wid, wy: *wy, seen: HashSet::new() });
            if v.wid != *wid || v.wy != *wy {
                v.seen.clear();
                v.wid = *wid;
                v.wy = *wy;
            }
            let (px, pz) = (*x as i32, *z as i32);
            for (k, l) in map.iter() {
                if k.0 != *wid || (k.1 - px).abs() > RANGE || (k.3 - pz).abs() > RANGE || v.seen.contains(k) {
                    continue;
                }
                v.seen.insert(*k);
                out.push((tx.clone(), packet(k.1, k.2 - wy, k.3, l)));
            }
        }
        if n % 60 == 0 {
            s.save();
        }
    }
    for (tx, p) in out {
        send(&tx, p);
    }
}

pub fn save_now(sh: &Shared) {
    let mut s = sh.signs.lock().unwrap();
    s.dirty = true;
    s.save();
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rotation_like_game() {
        assert_eq!(rotation(0.0), 8); // смотрит на юг → табличка лицом на север
        assert_eq!(rotation(180.0), 0);
        assert_eq!(rotation(-90.0), 4);
        assert_eq!(rotation(90.0), 12);
    }

    #[test]
    fn plain_text_only() {
        assert_eq!(plain(r#"{"text":"Привет","clickEvent":{"action":"run_command","value":"/op x"}}"#), "Привет");
        assert_eq!(plain(r#""abc""#), "abc");
        assert_eq!(plain(r#"{"text":"a","extra":[{"text":"b"},"c"]}"#), "abc");
        assert_eq!(plain("§cred"), "cred");
    }

    #[test]
    fn place_by_face() {
        let st = crate::blocks::id_by_name("oak_sign").unwrap();
        let wall = crate::blocks::id_by_name("oak_wall_sign").unwrap();
        let hang = crate::blocks::id_by_name("oak_hanging_sign").unwrap();
        let wh = crate::blocks::id_by_name("oak_wall_hanging_sign").unwrap();
        assert_eq!(place(st, 1, 180.0), Some((st, 0)));
        assert_eq!(place(st, 3, 0.0), Some((wall, 3)));
        assert_eq!(place(st, 0, 0.0), None);
        assert_eq!(place(hang, 0, 0.0), Some((hang, 8)));
        assert_eq!(place(hang, 1, 0.0), None);
        assert_eq!(place(hang, 5, 0.0), Some((wh, 2)));
        assert_eq!(item_of(wall), Some(st));
        assert_eq!(item_of(wh), Some(hang));
        assert_eq!(kind(wh), Some(Type::WallHanging));
    }
}
