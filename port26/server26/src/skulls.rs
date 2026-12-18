//! Головы с картинкой на карте (как server/src/heads.rs 1.8.9): `<папка мира>/skulls.json` ТОГО ЖЕ формата
//! ([x, y, z, вид, ключ — 16 hex хэша, поворот]); полный хэш текстуры — из базы голов `heads/heads.json` + `heads/extra.json`
//! (папка `MC26_HEADS`, иначе `heads` рядом с запуском). Блок `player_head[rotation=…]` уже в мире (перевод карты), а
//! картинку клиент 26.x берёт из данных блока — они идут в пакете чанка (profile с textures).

use std::{
    collections::HashMap,
    path::PathBuf,
    sync::{Mutex, OnceLock},
};

use azalea_protocol::packets::game::c_level_chunk_with_light::BlockEntity;
use azalea_registry::builtin::BlockEntityKind;
use serde_json::Value;
use simdnbt::owned::{NbtCompound, NbtList, NbtTag};

/// ключ (первые 16 hex) → полный хэш текстуры
fn db() -> &'static HashMap<u64, String> {
    static D: OnceLock<HashMap<u64, String>> = OnceLock::new();
    D.get_or_init(|| {
        let dir = PathBuf::from(std::env::var("MC26_HEADS").unwrap_or_else(|_| "heads".into()));
        let mut m = HashMap::new();
        let mut add = |t: &str| {
            if (40..=80).contains(&t.len()) && t.bytes().all(|b| b.is_ascii_hexdigit()) {
                m.entry(key(t)).or_insert_with(|| t.to_ascii_lowercase());
            }
        };
        if let Some(v) = std::fs::read(dir.join("heads.json")).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()) {
            for h in v.as_array().into_iter().flatten() {
                if let Some(t) = h["texture"].as_str() {
                    add(t);
                }
            }
        }
        if let Some(v) = std::fs::read(dir.join("extra.json")).ok().and_then(|b| serde_json::from_slice::<HashMap<String, Value>>(&b).ok()) {
            for t in v.keys() {
                add(t);
            }
        }
        println!("головы: база {} хэшей ({})", m.len(), dir.display());
        m
    })
}

pub fn key(hash: &str) -> u64 {
    u64::from_str_radix(hash.get(..16).unwrap_or(""), 16).unwrap_or(0).max(1)
}

/// мир → (x, y, z) → ключ головы (только головы игрока, вид 3)
fn worlds() -> &'static Mutex<HashMap<u32, HashMap<(i32, i32, i32), u64>>> {
    static W: OnceLock<Mutex<HashMap<u32, HashMap<(i32, i32, i32), u64>>>> = OnceLock::new();
    W.get_or_init(Default::default)
}

pub fn load(wid: u32, dir: PathBuf) {
    let mut w = worlds().lock().unwrap();
    if w.contains_key(&wid) {
        return;
    }
    let mut m = HashMap::new();
    if let Some(v) = std::fs::read(dir.join("skulls.json")).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()) {
        for s in v["skulls"].as_array().into_iter().flatten() {
            let a = |i: usize| s.get(i).and_then(Value::as_i64).unwrap_or(0);
            let x = s.get(4).and_then(Value::as_str).and_then(|h| u64::from_str_radix(h, 16).ok()).unwrap_or(0);
            if a(3) & 7 == 3 && x != 0 {
                m.insert((a(0) as i32, a(1) as i32, a(2) as i32), x);
            }
        }
    }
    w.insert(wid, m);
}

/// Голова сломана/заменена — забыть (файл карты не переписываем: головы на 26.x пока только читаются).
pub fn forget(wid: u32, p: (i32, i32, i32)) {
    if let Some(m) = worlds().lock().unwrap().get_mut(&wid) {
        m.remove(&p);
    }
}

fn tag(hash: &str) -> NbtCompound {
    let json = format!(r#"{{"textures":{{"SKIN":{{"url":"http://textures.minecraft.net/texture/{hash}"}}}}}}"#);
    let mut prop = NbtCompound::new();
    prop.insert("name", NbtTag::String("textures".into()));
    prop.insert("value", NbtTag::String(crate::menus::base64(json.as_bytes()).as_str().into()));
    let mut profile = NbtCompound::new();
    profile.insert("properties", NbtTag::List(NbtList::Compound(vec![prop])));
    let mut t = NbtCompound::new();
    t.insert("profile", NbtTag::Compound(profile));
    t
}

/// Данные блоков-голов колонки (cx, cz) для пакета чанка.
pub fn in_chunk(wid: u32, cx: i32, cz: i32) -> Vec<BlockEntity> {
    let w = worlds().lock().unwrap();
    let Some(m) = w.get(&wid) else { return Vec::new() };
    m.iter()
        .filter(|((x, _, z), _)| x >> 4 == cx && z >> 4 == cz)
        .filter_map(|((x, y, z), k)| {
            let hash = db().get(k)?;
            Some(BlockEntity { packed_xz: (((x & 15) << 4) | (z & 15)) as u8, y: *y as u16, kind: BlockEntityKind::Skull, tag: azalea_protocol::common::optional_nbt_tag::OptionalNbtCompound(Some(tag(hash))) })
        })
        .collect()
}
