//! Головы с текстурой (docs/HEADS.md): предмет 397:3 и блок 144, у которых своя картинка из базы голов.
//!
//! Предмет: x (четвёртое поле Item, как у своих предметов) = первые 16 hex-цифр хэша текстуры (`key`). Так голова живёт
//! везде, где живут предметы (инвентарь, сундуки, земля, сохранения), и разные головы не складываются в одну стопку. Хэш
//! целиком и название — в таблице: база `heads/heads.json` (TheSilentPro/heads, CC0, 86 тыс.) и выученные `heads/extra.json`
//! (головы, которые пришли от клиента или из модуля, а в базе их нет). Клиенту — NBT SkullOwner с текстурой
//! textures.minecraft.net/texture/<хэш>: картинку 1.8.9 качает сам.
//!
//! Блок: где стоит голова и какая — `skulls.json` в папке мира; игрокам рядом — 0x35 (Update Block Entity, действие 4).
use crate::proto::Buf;
use crate::{send, Shared};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::{OnceLock, RwLock};

pub const ITEM: i16 = 397;
pub const BLOCK: u16 = 144;
/// Голова игрока (вариант 397:3) — единственная с картинкой.
pub const PLAYER: i16 = 3;

const DIR: &str = "heads";

/// x головы по хэшу текстуры: первые 16 hex-цифр (0 зарезервирован — «без картинки»).
pub fn key(hash: &str) -> u64 {
    u64::from_str_radix(hash.get(..16).unwrap_or(""), 16).unwrap_or(0).max(1)
}

pub fn valid_hash(h: &str) -> bool {
    (40..=80).contains(&h.len()) && h.bytes().all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
}

struct Db {
    /// x → (хэш, название)
    by_x: HashMap<u64, (Box<str>, Box<str>)>,
    /// выученные (не из базы): хэш → название
    extra: HashMap<String, String>,
    dirty: bool,
}

fn db() -> &'static RwLock<Db> {
    static D: OnceLock<RwLock<Db>> = OnceLock::new();
    D.get_or_init(|| RwLock::new(load()))
}

fn load() -> Db {
    let mut d = Db { by_x: HashMap::new(), extra: HashMap::new(), dirty: false };
    let base = std::fs::read(format!("{DIR}/heads.json")).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok());
    for h in base.as_ref().and_then(Value::as_array).into_iter().flatten() {
        if let (Some(t), Some(n)) = (h["texture"].as_str(), h["name"].as_str()) {
            if valid_hash(t) {
                d.by_x.insert(key(t), (t.into(), n.into()));
            }
        }
    }
    let extra = std::fs::read(format!("{DIR}/extra.json")).ok().and_then(|b| serde_json::from_slice::<HashMap<String, String>>(&b).ok());
    for (t, n) in extra.into_iter().flatten() {
        if valid_hash(&t) {
            d.by_x.entry(key(&t)).or_insert_with(|| (t.as_str().into(), n.as_str().into()));
            d.extra.insert(t, n);
        }
    }
    println!("головы: в базе {}, выученных {}", d.by_x.len() - d.extra.len().min(d.by_x.len()), d.extra.len());
    d
}

/// Перечитать базу (после обновления файла).
pub fn reload() -> usize {
    let n = load();
    let len = n.by_x.len();
    *db().write().unwrap() = n;
    len
}

/// Хэш и название головы по x.
pub fn get(x: u64) -> Option<(String, String)> {
    db().read().unwrap().by_x.get(&x).map(|(h, n)| (h.to_string(), n.to_string()))
}

/// x головы с этой текстурой; новой в таблице нет — запомнить (`heads/extra.json`).
pub fn learn(hash: &str, name: &str) -> u64 {
    let x = key(hash);
    if !valid_hash(hash) {
        return 0;
    }
    {
        let d = db().read().unwrap();
        if d.by_x.get(&x).is_some_and(|(h, _)| &**h == hash) {
            return x;
        }
    }
    let mut d = db().write().unwrap();
    let name: String = name.chars().filter(|c| !c.is_control()).take(48).collect();
    d.by_x.insert(x, (hash.into(), name.as_str().into()));
    d.extra.insert(hash.to_string(), name);
    d.dirty = true;
    x
}

/// Раз в полминуты: выученные — на диск.
pub fn save() {
    let mut d = db().write().unwrap();
    if !d.dirty {
        return;
    }
    d.dirty = false;
    let _ = std::fs::create_dir_all(DIR);
    let tmp = format!("{DIR}/extra.json.tmp");
    let ok = serde_json::to_vec_pretty(&d.extra).ok().and_then(|b| std::fs::write(&tmp, b).ok()).and_then(|_| std::fs::rename(&tmp, format!("{DIR}/extra.json")).ok());
    if ok.is_none() {
        println!("ВНИМАНИЕ: {DIR}/extra.json не сохранён");
        d.dirty = true;
    }
}

// ---------- NBT ----------

fn nbt_str(b: &mut Buf, s: &str) {
    b.u16(s.len() as u16).bytes(s.as_bytes());
}

fn tag(b: &mut Buf, ty: u8, name: &str) {
    b.u8(ty);
    nbt_str(b, name);
}

/// Base64 текстуры: {"textures":{"SKIN":{"url":"http://textures.minecraft.net/texture/<хэш>"}}}.
pub fn texture_value(hash: &str) -> String {
    b64(format!(r#"{{"textures":{{"SKIN":{{"url":"http://textures.minecraft.net/texture/{hash}"}}}}}}"#).as_bytes())
}

/// UUID профиля головы из хэша (постоянный: одна текстура — один профиль, клиент кэширует картинку по нему).
fn uuid(hash: &str) -> String {
    let h: String = hash.chars().chain(std::iter::repeat('0')).take(32).collect();
    format!("{}-{}-{}-{}-{}", &h[..8], &h[8..12], &h[12..16], &h[16..20], &h[20..32])
}

/// Составной тег профиля (Id, Name, Properties.textures) — без заголовка: имя тега пишет вызывающий.
pub fn profile(b: &mut Buf, hash: &str) {
    tag(b, 8, "Id");
    nbt_str(b, &uuid(hash));
    tag(b, 8, "Name");
    nbt_str(b, "Head"); // без имени 1.8.9 считает профиль неполным и полез бы за ним к Mojang
    tag(b, 10, "Properties");
    tag(b, 9, "textures");
    b.u8(10).i32(1);
    tag(b, 8, "Value");
    nbt_str(b, &texture_value(hash));
    b.u8(0); // конец элемента
    b.u8(0); // конец Properties
    b.u8(0); // конец профиля
}

/// NBT предмета-головы с картинкой (вместо `items::write_tag`); false — не наша голова.
pub fn write_item_tag(b: &mut Buf, it: crate::inventory::Item) -> bool {
    if it.0 != ITEM || it.2 != PLAYER || it.3 == 0 {
        return false;
    }
    let Some((hash, name)) = get(it.3) else { return false };
    tag(b, 10, "");
    tag(b, 10, "display");
    tag(b, 8, "Name");
    nbt_str(b, &format!("§r§e{name}"));
    b.u8(0);
    tag(b, 10, "SkullOwner");
    profile(b, &hash);
    b.u8(0);
    true
}

/// Хэш текстуры из base64 значения профиля (то, что клиент присылает в NBT головы).
pub fn hash_of_value(v: &str) -> Option<String> {
    let raw = unb64(v)?;
    let j: Value = serde_json::from_slice(&raw).ok()?;
    let url = j["textures"]["SKIN"]["url"].as_str()?;
    let h = url.rsplit('/').next()?.to_ascii_lowercase();
    (url.contains("textures.minecraft.net/texture/") && valid_hash(&h)).then_some(h)
}

const B64: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

fn b64(d: &[u8]) -> String {
    let mut o = String::with_capacity(d.len() * 4 / 3 + 4);
    for c in d.chunks(3) {
        let n = (c[0] as u32) << 16 | (*c.get(1).unwrap_or(&0) as u32) << 8 | *c.get(2).unwrap_or(&0) as u32;
        for i in 0..4 {
            o.push(if i <= c.len() { B64[(n >> (18 - 6 * i) & 63) as usize] as char } else { '=' });
        }
    }
    o
}

fn unb64(s: &str) -> Option<Vec<u8>> {
    let mut o = Vec::new();
    let (mut acc, mut bits) = (0u32, 0);
    for c in s.bytes().filter(|c| !c.is_ascii_whitespace() && *c != b'=') {
        let v = match c {
            b'A'..=b'Z' => c - b'A',
            b'a'..=b'z' => c - b'a' + 26,
            b'0'..=b'9' => c - b'0' + 52,
            b'+' | b'-' => 62,
            b'/' | b'_' => 63,
            _ => return None,
        } as u32;
        acc = acc << 6 | v;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            o.push((acc >> bits) as u8);
        }
        if o.len() > 4096 {
            return None;
        }
    }
    Some(o)
}

// ---------- головы-блоки ----------

pub type Pos = (usize, i32, i32, i32);
/// Какая голова стоит: вариант (0 скелет … 3 игрок, 4 крипер), x картинки, поворот 0..15 (на полу).
pub type Skull = (u8, u64, u8);

const RANGE: i32 = 64;

struct View {
    wid: usize,
    wy: i32,
    seen: HashSet<Pos>,
}

pub struct Skulls {
    map: HashMap<Pos, Skull>,
    dirs: Vec<PathBuf>,
    dirty: bool,
    views: HashMap<i32, View>,
    /// только что сломанные: что выпадет (ломание кладёт воздух раньше, чем считает добычу)
    broken: HashMap<Pos, Skull>,
}

impl Skulls {
    pub fn load(dirs: Vec<PathBuf>) -> Self {
        let mut map = HashMap::new();
        for (wid, d) in dirs.iter().enumerate() {
            let Some(v) = std::fs::read(d.join("skulls.json")).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()) else { continue };
            for s in v["skulls"].as_array().into_iter().flatten() {
                let a = |i: usize| s.get(i).and_then(Value::as_i64).unwrap_or(0);
                let x = s.get(4).and_then(Value::as_str).and_then(|h| u64::from_str_radix(h, 16).ok()).unwrap_or(0);
                map.insert((wid, a(0) as i32, a(1) as i32, a(2) as i32), ((a(3) & 7) as u8, x, (a(5) & 15) as u8));
            }
        }
        Skulls { map, dirs, dirty: false, views: HashMap::new(), broken: HashMap::new() }
    }

    fn save(&mut self) {
        if !self.dirty {
            return;
        }
        self.dirty = false;
        for (wid, d) in self.dirs.iter().enumerate() {
            let mut keys: Vec<&Pos> = self.map.keys().filter(|k| k.0 == wid).collect();
            keys.sort();
            let arr: Vec<Value> = keys.iter().map(|k| {
                let s = self.map[*k];
                json!([k.1, k.2, k.3, s.0, format!("{:016x}", s.1), s.2])
            }).collect();
            let path = d.join("skulls.json");
            if arr.is_empty() && !path.exists() {
                continue;
            }
            let tmp = d.join("skulls.json.tmp");
            let ok = serde_json::to_vec(&json!({ "version": 1, "skulls": arr })).ok().and_then(|b| std::fs::write(&tmp, b).ok()).and_then(|_| std::fs::rename(&tmp, &path).ok());
            if ok.is_none() {
                println!("ВНИМАНИЕ: {} не сохранён", path.display());
                self.dirty = true;
            }
        }
    }
}

/// Блок головы по грани клика: meta 1 — на полу, 2..5 — на стене; снизу (потолок) — нельзя. Поворот — по взгляду.
pub fn place(face: u8, yaw: f32) -> Option<(u16, u8)> {
    match face {
        1 => Some((1, ((yaw * 16.0 / 360.0 + 0.5).floor() as i32 & 15) as u8)),
        2..=5 => Some((face as u16, 0)),
        _ => None,
    }
}

pub fn placed(sh: &Shared, pos: Pos, s: Skull) {
    let mut k = sh.skulls.lock().unwrap();
    k.map.insert(pos, s);
    k.dirty = true;
    for v in k.views.values_mut() {
        v.seen.remove(&pos);
    }
}

/// Блок на месте головы сменился: забыть; что выпадет — помнится до `take_drop`.
pub fn removed(sh: &Shared, pos: Pos) {
    let mut k = sh.skulls.lock().unwrap();
    if let Some(s) = k.map.remove(&pos) {
        k.dirty = true;
        if k.broken.len() > 256 {
            k.broken.clear();
        }
        k.broken.insert(pos, s);
    }
}

/// Добыча сломанной головы: предмет с той же картинкой (None — головы тут не было).
pub fn take_drop(sh: &Shared, pos: Pos) -> Option<crate::inventory::Item> {
    let s = sh.skulls.lock().unwrap().broken.remove(&pos)?;
    Some((ITEM, 1, s.0 as i16, if s.0 as i16 == PLAYER { s.1 } else { 0 }))
}

/// 0x35 (Update Block Entity, действие 4 — голова) в координатах клиента.
pub fn packet(x: i32, cy: i32, z: i32, s: Skull) -> Vec<u8> {
    let mut b = Buf::packet(0x35);
    b.position(x, cy, z).u8(4);
    tag(&mut b, 10, "");
    tag(&mut b, 8, "id");
    nbt_str(&mut b, "Skull");
    for (n, v) in [("x", x), ("y", cy), ("z", z)] {
        tag(&mut b, 3, n);
        b.i32(v);
    }
    tag(&mut b, 1, "SkullType");
    b.i8(s.0 as i8);
    tag(&mut b, 1, "Rot");
    b.i8(s.2 as i8);
    if let Some((hash, _)) = (s.0 as i16 == PLAYER && s.1 != 0).then(|| get(s.1)).flatten() {
        tag(&mut b, 10, "Owner");
        profile(&mut b, &hash);
    }
    b.u8(0);
    b.take()
}

/// Раз в полсекунды: головы рядом — тем, кто их ещё не получил; ушёл далеко — забываем, вернётся — пришлём снова
/// (клиент выгружает чанк и вместе с ним картинку). Раз в 30 с — запись.
pub fn tick(sh: &Shared, n: u64) {
    let eyes = sh.player_eyes();
    let mut out = Vec::new();
    {
        let mut s = sh.skulls.lock().unwrap();
        s.views.retain(|eid, _| eyes.iter().any(|e| e.0 == *eid));
        let Skulls { map, views, .. } = &mut *s;
        for (eid, wid, wy, x, z, tx) in &eyes {
            let v = views.entry(*eid).or_insert(View { wid: *wid, wy: *wy, seen: HashSet::new() });
            if v.wid != *wid || v.wy != *wy {
                v.seen.clear();
                v.wid = *wid;
                v.wy = *wy;
            }
            let (px, pz) = (*x as i32, *z as i32);
            v.seen.retain(|k| (k.1 - px).abs() <= RANGE + 32 && (k.3 - pz).abs() <= RANGE + 32);
            for (k, sk) in map.iter() {
                if k.0 != *wid || (k.1 - px).abs() > RANGE || (k.3 - pz).abs() > RANGE || v.seen.contains(k) {
                    continue;
                }
                v.seen.insert(*k);
                out.push((tx.clone(), packet(k.1, k.2 - wy, k.3, *sk)));
            }
        }
        if n % 60 == 0 {
            s.save();
        }
    }
    if n % 60 == 30 {
        save();
    }
    for (tx, p) in out {
        send(&tx, p);
    }
}

pub fn save_now(sh: &Shared) {
    let mut s = sh.skulls.lock().unwrap();
    s.dirty = true;
    s.save();
    drop(s);
    save();
}

#[cfg(test)]
mod tests {
    use super::*;

    const H: &str = "9636dee806ba47a2c40e95b57a12f37de6c2e677f2160132a07e24eeffa6";

    #[test]
    fn value_round_trip() {
        assert_eq!(hash_of_value(&texture_value(H)).as_deref(), Some(H));
        // как пишут сайты: https и с пробелами в JSON
        let v = b64(br#"{ "textures" : { "SKIN" : { "url" : "http://textures.minecraft.net/texture/ABCDEF0123456789abcdef0123456789abcdef0123456789" } } }"#);
        assert_eq!(hash_of_value(&v).as_deref(), Some("abcdef0123456789abcdef0123456789abcdef0123456789"));
        assert!(hash_of_value(&b64(br#"{"textures":{"SKIN":{"url":"http://evil.example/texture/abcdef0123456789abcdef0123456789abcdef01"}}}"#)).is_none());
        assert!(hash_of_value("!!!").is_none());
    }

    #[test]
    fn keys_and_uuid() {
        assert_eq!(key(H), 0x9636dee806ba47a2);
        assert_eq!(key("0000000000000000aa"), 1);
        assert_eq!(uuid(H), "9636dee8-06ba-47a2-c40e-95b57a12f37d");
        assert_eq!(b64(b"Ma"), "TWE=");
        assert_eq!(unb64("TWE=").unwrap(), b"Ma");
    }

    #[test]
    fn placement() {
        assert_eq!(place(1, 180.0), Some((1, 8)));
        assert_eq!(place(3, 0.0), Some((3, 0)));
        assert_eq!(place(0, 0.0), None);
    }
}
