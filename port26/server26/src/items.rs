//! Свои предметы 5000–5999 (docs/ITEMS-V1.md; перенос server/src/items.rs 1.8.9, пакет W3-items-hands).
//! Реестр — server/items (общий с 1.8.9, вшит при сборке, build.rs) + папка MC26_ITEMS (или ./items) поверх;
//! пакет для загрузчика (loader26 Items.java) — тот же zlib JSON `{"hash","items":[…],"textures":{…}}`:
//! honoka:items целиком или honoka:itemsp частями (u16 номер, u16 всего, байты); клиент шлёт honoka:itemshave
//! (32 байта sha256 своего кэша, нули — нет) — другой хэш → пакет (один раз за соединение, потом /item reload).
//! Предмет 26.x — без своего реестра: бумага с компонентами item_model honoka:item_<id> (модель рисует загрузчик),
//! item_name и lore (как display.Name/Lore 1.8.9), max_stack_size, у инструмента max_damage/damage (полоска прочности)
//! и custom_data {mc189:{id,r,x,spd,dmax,kind}} — как NBT mc189 слота 1.8.9 (рамку редкости рисует загрузчик).
use crate::game::World;
use crate::lobby::bbmesh;
use azalea_inventory::ItemStack;
use serde_json::{Map, Value, json};
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, RwLock};

include!(concat!(env!("OUT_DIR"), "/items_embedded.rs"));

pub const FIRST_ID: i16 = 5000;
pub const LAST_ID: i16 = 5999;
/// базовый предмет 26.x под своими (без действия по ПКМ)
pub const BASE: &str = "minecraft:paper";
pub const CH: &str = "honoka:items";
pub const CH_PART: &str = "honoka:itemsp";
pub const CH_HAVE: &str = "honoka:itemshave";

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum ToolKind {
    Drill,
    Hammer,
}

impl ToolKind {
    pub fn name(self) -> &'static str {
        match self {
            ToolKind::Drill => "drill",
            ToolKind::Hammer => "hammer",
        }
    }
}

#[derive(Clone, Debug)]
pub struct Def {
    pub key: String,
    pub id: i16,
    pub name: String,
    /// None — материал (без редкости)
    pub tool: Option<ToolKind>,
    pub stack: u8,
    pub durability: u32,
    pub speed: f32,
    pub model: String,
    pub desc: String,
    /// вкладка творческого меню у клиента ("tacz" и т.п.); пусто — общая
    pub tab: String,
}

#[derive(Default)]
pub struct Registry {
    pub defs: Vec<Def>,
    by_id: HashMap<i16, usize>,
    by_key: HashMap<String, usize>,
    /// zlib-сжатый JSON для honoka:items
    pub bundle: Vec<u8>,
    pub hash: [u8; 32],
    /// замечания при загрузке (плохие записи, модели)
    pub errors: Vec<String>,
}

impl Registry {
    pub fn def(&self, id: i16) -> Option<&Def> {
        self.by_id.get(&id).map(|&i| &self.defs[i])
    }
    pub fn by_key(&self, key: &str) -> Option<&Def> {
        self.by_key.get(key).map(|&i| &self.defs[i])
    }
    pub fn hash_hex(&self) -> String {
        hex(&self.hash)
    }
}

fn hex(b: &[u8]) -> String {
    b.iter().map(|v| format!("{v:02x}")).collect()
}

// ---------- загрузка ----------

/// Папка предметов на томе: MC26_ITEMS (или MC189_ITEMS, как у 1.8.9), иначе ./items.
pub fn dir() -> PathBuf {
    PathBuf::from(std::env::var("MC26_ITEMS").or_else(|_| std::env::var("MC189_ITEMS")).unwrap_or_else(|_| "items".into()))
}

fn read_dir_files(d: &std::path::Path, rel: &str, out: &mut HashMap<String, Vec<u8>>) {
    let Ok(rd) = std::fs::read_dir(d) else { return };
    for e in rd.flatten() {
        let name = e.file_name().to_string_lossy().to_string();
        let r = if rel.is_empty() { name.clone() } else { format!("{rel}/{name}") };
        let p = e.path();
        if p.is_dir() {
            if rel.split('/').count() < 4 {
                read_dir_files(&p, &r, out);
            }
        } else if let Ok(b) = std::fs::read(&p) {
            out.insert(r, b);
        }
    }
}

/// Слить items.json: записи `items` по ключу (поздний перекрывает).
fn merge(base: &mut Value, over: Value) {
    if !base.is_object() {
        *base = json!({"items": []});
    }
    let mut items: Vec<Value> = base["items"].as_array().cloned().unwrap_or_default();
    for it in over["items"].as_array().into_iter().flatten() {
        let k = it["key"].as_str().unwrap_or("");
        match items.iter_mut().find(|e| e["key"].as_str() == Some(k)) {
            Some(e) => *e = it.clone(),
            None => items.push(it.clone()),
        }
    }
    base["items"] = Value::Array(items);
}

pub fn load() -> Registry {
    load_from(&dir())
}

fn load_from(d: &std::path::Path) -> Registry {
    let mut files: HashMap<String, Vec<u8>> = EMBEDDED.iter().map(|(k, v)| (k.to_string(), v.to_vec())).collect();
    let mut errors = Vec::new();
    let mut list = Value::Null;
    if let Some(b) = files.remove("items.json") {
        match serde_json::from_slice::<Value>(&b) {
            Ok(v) => merge(&mut list, v),
            Err(e) => errors.push(format!("встроенный items.json: {e}")),
        }
    }
    let mut over = HashMap::new();
    read_dir_files(d, "", &mut over);
    if let Some(b) = over.remove("items.json") {
        match serde_json::from_slice::<Value>(&b) {
            Ok(v) => merge(&mut list, v),
            Err(e) => errors.push(format!("items/items.json: {e}")),
        }
    }
    // модели без записи в items.json — предметы сами собой (§12); номера — в items/auto_ids.json
    let ids_file = d.join("auto_ids.json");
    let mut ids: std::collections::BTreeMap<String, i16> = std::fs::read(&ids_file).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
    let before = ids.clone();
    auto(&mut list, &mut over, &mut ids, true, &|b| bbmesh::convert(b).map(|_| ()), &mut errors);
    if ids != before {
        let tmp = d.join("auto_ids.json.tmp");
        if let Err(e) = std::fs::write(&tmp, serde_json::to_vec_pretty(&ids).unwrap_or_default()).and_then(|_| std::fs::rename(&tmp, &ids_file)) {
            errors.push(format!("items/auto_ids.json не записан: {e}"));
        }
    }
    files.extend(over);
    build(&list, &files, errors)
}

/// Номера предметов, которые появились просто из файла модели.
const AUTO: std::ops::RangeInclusive<i16> = 5300..=5998;

/// Имя файла модели → ключ предмета: латиница, цифры, «_»; русские буквы — латиницей.
pub fn auto_key(stem: &str) -> String {
    const RU: [(char, &str); 33] = [
        ('а', "a"), ('б', "b"), ('в', "v"), ('г', "g"), ('д', "d"), ('е', "e"), ('ё', "e"), ('ж', "zh"), ('з', "z"), ('и', "i"), ('й', "y"),
        ('к', "k"), ('л', "l"), ('м', "m"), ('н', "n"), ('о', "o"), ('п', "p"), ('р', "r"), ('с', "s"), ('т', "t"), ('у', "u"), ('ф', "f"),
        ('х', "h"), ('ц', "c"), ('ч', "ch"), ('ш', "sh"), ('щ', "sch"), ('ъ', ""), ('ы', "y"), ('ь', ""), ('э', "e"), ('ю', "yu"), ('я', "ya"),
    ];
    let mut out = String::new();
    for c in stem.trim().chars().flat_map(char::to_lowercase) {
        match c {
            'a'..='z' | '0'..='9' => out.push(c),
            _ => match RU.iter().find(|r| r.0 == c) {
                Some(r) => out += r.1,
                None if !out.ends_with('_') => out.push('_'),
                None => {}
            },
        }
    }
    out.trim_matches('_').to_string()
}

/// Модели с тома (items/*.bbmodel или items/models/*.bbmodel), которых нет в items.json, — в список предметов.
/// ids — выданные номера (ключ → id), они не меняются и не переиспользуются; assign — можно выдавать новые.
fn auto(list: &mut Value, over: &mut HashMap<String, Vec<u8>>, ids: &mut std::collections::BTreeMap<String, i16>, assign: bool, check: &dyn Fn(&[u8]) -> Result<(), String>, errors: &mut Vec<String>) {
    let mut names: Vec<String> = over.keys().filter(|k| k.to_lowercase().ends_with(".bbmodel")).cloned().collect();
    names.sort();
    let have: Vec<Value> = list["items"].as_array().cloned().unwrap_or_default();
    let mut keys: HashSet<String> = have.iter().filter_map(|i| i["key"].as_str().map(String::from)).collect();
    let mut used: HashSet<i64> = have.iter().filter_map(|i| i["id"].as_i64()).chain(ids.values().map(|v| *v as i64)).collect();
    let mut add = Vec::new();
    for path in names {
        let file = path.strip_prefix("models/").unwrap_or(&path).to_string();
        if file.contains('/') || have.iter().any(|i| i["model"].as_str() == Some(&file)) {
            continue; // есть запись в items.json (своё имя, номер) — по ней
        }
        let stem = &file[..file.len() - ".bbmodel".len()];
        let key = auto_key(stem);
        if key.is_empty() || !keys.insert(key.clone()) {
            errors.push(format!("модель {file}: предмет с ключом «{key}» уже есть — переименуй файл"));
            continue;
        }
        if let Err(e) = check(&over[&path]) {
            errors.push(format!("модель {file}: {e}"));
            continue;
        }
        let id = match ids.get(&key) {
            Some(&id) => id,
            None if !assign => continue,
            None => {
                let Some(id) = AUTO.clone().find(|i| !used.contains(&(*i as i64))) else {
                    errors.push(format!("модель {file}: свободных номеров больше нет"));
                    continue;
                };
                used.insert(id as i64);
                ids.insert(key.clone(), id);
                id
            }
        };
        if path == file {
            if let Some(b) = over.remove(&path) {
                over.insert(format!("models/{file}"), b);
            }
        }
        add.push(json!({"key": key, "id": id, "name": stem.replace('_', " "), "kind": "material", "stack": 64, "model": file, "desc": ""}));
    }
    if !add.is_empty() {
        merge(list, json!({"items": add}));
    }
}

/// Реестр из списка (формат items.json) и файлов моделей ("models/<файл>").
pub fn build(list: &Value, files: &HashMap<String, Vec<u8>>, mut errors: Vec<String>) -> Registry {
    let mut reg = Registry::default();
    for e in list["items"].as_array().into_iter().flatten() {
        let key = e["key"].as_str().unwrap_or("").to_string();
        let id = e["id"].as_i64().unwrap_or(0);
        if key.is_empty() || !(FIRST_ID as i64..=LAST_ID as i64).contains(&id) {
            errors.push(format!("предмет {key:?}: id {id} вне 5000..5999 или нет ключа"));
            continue;
        }
        let id = id as i16;
        if reg.by_id.contains_key(&id) || reg.by_key.contains_key(&key) {
            errors.push(format!("предмет {key}: повтор id {id} или ключа"));
            continue;
        }
        let tool = match (e["kind"].as_str(), e["tool"].as_str()) {
            (Some("tool"), Some("hammer")) => Some(ToolKind::Hammer),
            (Some("tool"), _) => Some(ToolKind::Drill),
            _ => None,
        };
        let def = Def {
            name: e["name"].as_str().unwrap_or(&key).to_string(),
            key: key.clone(),
            id,
            tool,
            stack: if tool.is_some() { 1 } else { e["stack"].as_u64().unwrap_or(64).clamp(1, 64) as u8 },
            durability: e["durability"].as_u64().unwrap_or(if tool.is_some() { 500 } else { 0 }).min(1_000_000) as u32,
            speed: e["speed"].as_f64().unwrap_or(if tool.is_some() { 8.0 } else { 1.0 }) as f32,
            model: e["model"].as_str().unwrap_or("").to_string(),
            desc: e["desc"].as_str().unwrap_or("").to_string(),
            tab: e["tab"].as_str().unwrap_or("").to_string(),
        };
        reg.by_id.insert(id, reg.defs.len());
        reg.by_key.insert(key, reg.defs.len());
        reg.defs.push(def);
    }
    // пакет для клиентов: описания, сетки, текстуры
    let mut items = Vec::new();
    let mut textures = Map::new();
    for d in &reg.defs {
        let mut mesh = Value::Null;
        if !d.model.is_empty() {
            match files.get(&format!("models/{}", d.model)).ok_or_else(|| "нет файла".to_string()).and_then(|b| bbmesh::convert(b)) {
                Ok(m) => {
                    let names: Vec<String> = (0..m.textures.len()).map(|n| format!("items/{}_{n}", tex_key(&d.key))).collect();
                    for (n, png) in names.iter().zip(&m.textures) {
                        textures.insert(n.clone(), Value::String(bbmesh::b64_encode(png)));
                    }
                    mesh = bbmesh::mesh_json(&m, &names);
                }
                Err(e) => errors.push(format!("модель {} ({}): {e}", d.model, d.key)),
            }
        }
        let mut v = json!({"id": d.id, "key": d.key, "name": d.name, "stack": d.stack,
            "kind": if d.tool.is_some() { "tool" } else { "material" }, "desc": d.desc, "mesh": mesh});
        if let Some(t) = d.tool {
            v["tool"] = json!(t.name());
            v["durability"] = json!(d.durability);
            v["speed"] = json!(d.speed);
        }
        if !d.tab.is_empty() {
            v["tab"] = json!(d.tab);
        }
        if let Some(src) = files.get(&format!("models/{}", d.model)) {
            match anim_rig(src) {
                Ok(Some(r)) => v["rig"] = r,
                Ok(None) => {}
                Err(e) => errors.push(format!("анимация {} ({}): {e}", d.model, d.key)),
            }
        }
        items.push(v);
    }
    let content = json!({"items": items, "textures": textures}).to_string();
    let (text, hash) = bundle_text(&content);
    reg.hash = hash;
    let mut z = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::default());
    std::io::Write::write_all(&mut z, text.as_bytes()).unwrap();
    reg.bundle = z.finish().unwrap();
    reg.errors = errors;
    reg
}

/// Оснастка модели с анимациями для клиента (§14, ItemRigs); None — анимаций нет.
pub fn anim_rig(src: &[u8]) -> Result<Option<Value>, String> {
    let m: Value = serde_json::from_slice(src).map_err(|e| e.to_string())?;
    if m["animations"].as_array().is_none_or(|a| a.is_empty()) {
        return Ok(None);
    }
    let mut r = crate::lobby::rig::convert(src)?;
    if r["anims"].as_array().is_none_or(|a| a.is_empty()) {
        return Ok(None);
    }
    // как сетка (bbmesh): у свободной модели середина — в нуле
    let s = if m["meta"]["model_format"].as_str() != Some("java_block") { 8 } else { 0 };
    r["off"] = json!([s, 0, s]);
    Ok(Some(r))
}

/// Ключ предмета → часть имени текстуры: всё кроме a-z 0-9 _ - . заменяется на «_» (как 1.8.9).
pub fn tex_key(key: &str) -> String {
    key.chars().map(|c| if c.is_ascii_lowercase() || c.is_ascii_digit() || matches!(c, '_' | '-' | '.') { c } else { '_' }).collect()
}

/// Содержимое (JSON-объект без hash) → текст пакета `{"hash":"<hex>",…}` и sha256 содержимого.
/// Хэш проверяется так: убрать префикс `{"hash":"<64 hex>",`, вернуть `{` — sha256 этих байт.
pub fn bundle_text(content: &str) -> (String, [u8; 32]) {
    use sha2::Digest;
    let hash: [u8; 32] = sha2::Sha256::digest(content.as_bytes()).into();
    let rest = &content[1..];
    let sep = if rest.trim_start().starts_with('}') { "" } else { "," };
    (format!("{{\"hash\":\"{}\"{sep}{rest}", hex(&hash)), hash)
}

static REG: RwLock<Option<Arc<Registry>>> = RwLock::new(None);

/// Текущий реестр (первый вызов — загрузка).
pub fn get() -> Arc<Registry> {
    if let Some(r) = REG.read().unwrap().as_ref() {
        return r.clone();
    }
    let mut w = REG.write().unwrap();
    if w.is_none() {
        let r = load();
        for e in &r.errors {
            eprintln!("предметы: {e}");
        }
        println!("предметы: {} своих (5000–5999), пакет {} байт, хэш {}", r.defs.len(), r.bundle.len(), &r.hash_hex()[..12]);
        *w = Some(Arc::new(r));
    }
    w.as_ref().unwrap().clone()
}

/// Перечитать (встроенное + items/ на томе).
pub fn reload() -> Arc<Registry> {
    let r = Arc::new(load());
    *REG.write().unwrap() = Some(r.clone());
    r
}

/// Размер стопки (inv::max_stack).
pub fn stack_of(id: i16) -> Option<u8> {
    get().def(id).map(|d| d.stack)
}

/// Сообщения для клиента: (канал, тело) — honoka:items целиком, если до 1 000 000 байт, иначе honoka:itemsp частями:
/// u16 номер части (с 0), u16 всего частей, байты; склеенные части = тот же zlib-поток.
pub fn messages(reg: &Registry) -> Vec<(String, Vec<u8>)> {
    const PART: usize = 1_000_000;
    if reg.bundle.len() <= PART {
        return vec![(CH.into(), reg.bundle.clone())];
    }
    let parts: Vec<&[u8]> = reg.bundle.chunks(PART).collect();
    parts
        .iter()
        .enumerate()
        .map(|(i, p)| {
            let mut b = Vec::with_capacity(p.len() + 4);
            b.extend((i as u16).to_be_bytes());
            b.extend((parts.len() as u16).to_be_bytes());
            b.extend_from_slice(p);
            (CH_PART.into(), b)
        })
        .collect()
}

// ---------- редкость и свойства (§3) ----------

pub const FLAG: u64 = 1 << 63;
pub const RARITY: [&str; 6] = ["Обычный", "Необычный", "Редкий", "Эпический", "Легендарный", "Мифический"];
pub const RARITY_COLOR: [&str; 6] = ["§f", "§a", "§9", "§5", "§6", "§c"];
const RARITY_MULT: [f64; 6] = [1.0, 1.0, 1.15, 1.3, 1.5, 1.75];
/// шансы редкости при выдаче, ‰ (60 / 25 / 10 / 4 / 0.9 / 0.1 %)
const RARITY_ODDS: [u32; 6] = [600, 250, 100, 40, 9, 1];

pub const SPEED: u8 = 0;
pub const DURABILITY: u8 = 1;
pub const DOUBLE: u8 = 2;
pub const XP: u8 = 3;
pub const LUCK: u8 = 4;
pub const UNBREAKING: u8 = 5;
pub const MAGNET: u8 = 6;
pub const PROPS: usize = 7;
/// (имя, мин %, макс %)
pub const PROP_INFO: [(&str, f64, f64); PROPS] = [
    ("Скорость добычи", 10.0, 30.0),
    ("Прочность", 15.0, 50.0),
    ("Двойная добыча из руд", 3.0, 10.0),
    ("Опыт шахтёрства", 5.0, 25.0),
    ("Удача", 2.0, 8.0),
    ("Бережливость", 10.0, 40.0),
    ("Магнит", 0.0, 0.0),
];

/// x: биты 0..2 — редкость, 3..7 — число свойств, затем по 11 бит на свойство (младшие 5 — тип, старшие 6 —
/// бросок 0..63), бит 63 — «свой предмет».
pub fn pack(rarity: u8, props: &[(u8, u8)]) -> u64 {
    let mut x = FLAG | (rarity.min(5) as u64) | ((props.len().min(5) as u64) << 3);
    for (i, &(t, roll)) in props.iter().take(5).enumerate() {
        x |= (((t as u64) & 31) | (((roll as u64) & 63) << 5)) << (8 + 11 * i);
    }
    x
}

/// (редкость, [(тип, бросок)]). x без признака — None.
pub fn unpack(x: u64) -> Option<(u8, Vec<(u8, u8)>)> {
    if x & FLAG == 0 {
        return None;
    }
    let r = ((x & 7) as u8).min(5);
    let n = (((x >> 3) & 31) as usize).min(5);
    let props = (0..n)
        .map(|i| {
            let v = x >> (8 + 11 * i);
            ((v & 31) as u8, ((v >> 5) & 63) as u8)
        })
        .filter(|&(t, _)| (t as usize) < PROPS)
        .collect();
    Some((r, props))
}

/// Значение свойства, % (магнит — 0).
pub fn prop_value(t: u8, roll: u8, rarity: u8) -> f64 {
    let Some(&(_, lo, hi)) = PROP_INFO.get(t as usize) else { return 0.0 };
    (lo + (hi - lo) * roll.min(63) as f64 / 63.0) * RARITY_MULT[rarity.min(5) as usize]
}

/// Случайное 0..1 (без своей зависимости: хэш от времени и счётчика).
pub fn rnd() -> f64 {
    use std::hash::{BuildHasher, Hasher};
    static N: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
    let mut h = std::collections::hash_map::RandomState::new().build_hasher();
    h.write_u64(N.fetch_add(1, std::sync::atomic::Ordering::Relaxed));
    h.write_u128(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_nanos()).unwrap_or(0));
    (h.finish() >> 11) as f64 / (1u64 << 53) as f64
}

pub fn roll_rarity(r: f64) -> u8 {
    let mut k = (r * 1000.0) as u32;
    for (i, &o) in RARITY_ODDS.iter().enumerate() {
        if k < o {
            return i as u8;
        }
        k -= o;
    }
    0
}

/// Новый x инструмента: редкость (None — по шансам), столько же разных свойств со случайными бросками.
pub fn roll_x(rarity: Option<u8>) -> u64 {
    roll_x_with(rarity, &mut rnd)
}

pub fn roll_x_with(rarity: Option<u8>, rng: &mut dyn FnMut() -> f64) -> u64 {
    let r = rarity.unwrap_or_else(|| roll_rarity(rng())).min(5);
    let mut pool: Vec<u8> = (0..PROPS as u8).collect();
    let mut props = Vec::new();
    for _ in 0..r {
        let t = pool.remove(((rng() * pool.len() as f64) as usize).min(pool.len() - 1));
        props.push((t, ((rng() * 64.0) as u8).min(63)));
    }
    pack(r, &props)
}

/// Что даёт инструмент сейчас (с учётом свойств и поломки).
#[derive(Clone, Debug, Default)]
pub struct ToolStats {
    pub kind: Option<ToolKind>,
    pub rarity: u8,
    /// (тип, значение %)
    pub props: Vec<(u8, f64)>,
    pub spd: f32,
    pub dmax: i32,
    pub broken: bool,
    pub double: f64,
    pub xp: f64,
    pub luck: f64,
    pub unbreaking: f64,
    pub magnet: bool,
}

/// Предмет как у 1.8.9: (id, количество, урон, x).
pub type Item = (i16, u8, i16, u64);

pub fn tool_stats(d: &Def, it: Item) -> ToolStats {
    let (rarity, raw) = unpack(it.3).unwrap_or((0, vec![]));
    let props: Vec<(u8, f64)> = raw.iter().map(|&(t, r)| (t, prop_value(t, r, rarity))).collect();
    let get = |t: u8| props.iter().filter(|p| p.0 == t).map(|p| p.1).sum::<f64>();
    let dmax = ((d.durability as f64) * (1.0 + get(DURABILITY) / 100.0)).round().max(1.0) as i32;
    let broken = it.2 as i32 >= dmax;
    let mut s = ToolStats { kind: d.tool, rarity, props: props.clone(), dmax, broken, spd: 1.0, ..Default::default() };
    if !broken {
        s.spd = d.speed * (1.0 + get(SPEED) / 100.0) as f32;
        s.double = get(DOUBLE);
        s.xp = get(XP);
        s.luck = get(LUCK);
        s.unbreaking = get(UNBREAKING);
        s.magnet = props.iter().any(|p| p.0 == MAGNET);
    }
    s
}

/// Строка свойства для описания.
pub fn prop_line(t: u8, v: f64) -> String {
    let name = PROP_INFO.get(t as usize).map_or("?", |p| p.0);
    if t == MAGNET {
        return format!("§7{name} — добыча сразу в инвентарь");
    }
    if v < 10.0 { format!("§7{name} +{v:.1} %") } else { format!("§7{name} +{v:.0} %") }
}

/// Перенос длинного описания по словам (~40 символов в строке).
fn wrap(s: &str, w: usize) -> Vec<String> {
    let mut out = Vec::new();
    let mut cur = String::new();
    for word in s.split_whitespace() {
        if !cur.is_empty() && cur.chars().count() + 1 + word.chars().count() > w {
            out.push(std::mem::take(&mut cur));
        }
        if !cur.is_empty() {
            cur.push(' ');
        }
        cur += word;
    }
    if !cur.is_empty() {
        out.push(cur);
    }
    out
}

/// Имя и строки описания предмета (как в NBT display 1.8.9).
pub fn display(d: &Def, it: Item) -> (String, Vec<String>) {
    match d.tool {
        None => (format!("§f{}", d.name), wrap(&d.desc, 40).into_iter().map(|l| format!("§7{l}")).collect()),
        Some(_) => {
            let s = tool_stats(d, it);
            let c = RARITY_COLOR[s.rarity as usize];
            let mut lore = vec![format!("{c}{}", RARITY[s.rarity as usize])];
            lore.extend(s.props.iter().map(|&(t, v)| prop_line(t, v)));
            lore.extend(wrap(&d.desc, 40).into_iter().map(|l| format!("§8{l}")));
            if s.broken {
                lore.push("§cСломан — нужен ремонт".into());
            }
            lore.push(format!("§8Прочность {} / {}", (s.dmax - it.2 as i32).max(0), s.dmax));
            (format!("{c}{}", d.name), lore)
        }
    }
}

/// Новый предмет для выдачи: у инструмента — свой x (редкость по шансам или заданная), у материала — 0.
pub fn new_item(d: &Def, n: u8, rarity: Option<u8>) -> Item {
    match d.tool {
        Some(_) => (d.id, 1, 0, roll_x(rarity)),
        None => (d.id, n.clamp(1, d.stack), 0, 0),
    }
}

// ---------- предмет 26.x ----------

fn base_kind() -> Option<azalea_registry::builtin::ItemKind> {
    BASE.parse().ok()
}

/// Свой предмет 26.x: бумага + компоненты (модель, имя, описание, стопка, прочность, mc189). Нет в реестре — «Неизвестный
/// предмет» с кубиком-заглушкой (как Mc189Item без описания).
pub fn stack(it: Item) -> Option<ItemStack> {
    use azalea_registry::item::components::{CustomData, Damage, ItemModel, ItemName, Lore, MaxDamage, MaxStackSize};
    use simdnbt::owned::{NbtCompound, NbtTag};
    if !(FIRST_ID..=LAST_ID).contains(&it.0) || it.1 == 0 {
        return None;
    }
    let reg = get();
    let def = reg.def(it.0);
    let mut st = ItemStack::Present(azalea_inventory::ItemStackData { count: it.1 as i32, kind: base_kind()?, component_patch: Default::default() });
    st = st.with_component(ItemModel { resource_location: azalea_core::identifier::Identifier::new(format!("honoka:item_{}", it.0)) });
    let (name, lore, stack, tag) = match def {
        None => ("§fНеизвестный предмет".to_string(), Vec::new(), 64, (-1i8, 0u64, 1.0f32, 0i32, "")),
        Some(d) => {
            let (n, l) = display(d, it);
            let tag = match d.tool {
                Some(k) => {
                    let s = tool_stats(d, it);
                    (s.rarity as i8, it.3, s.spd, s.dmax, k.name())
                }
                None => (-1, 0, 1.0, 0, "material"),
            };
            (n, l, d.stack, tag)
        }
    };
    // «§r» — как в 1.8.9: имя и строки описания без курсива и фиолетового цвета описаний 26
    st = st.with_component(ItemName { name: crate::menus::text(&name) });
    if !lore.is_empty() {
        st = st.with_component(Lore { lines: lore.iter().map(|l| crate::menus::text(&format!("§r{l}"))).collect() });
    }
    st = st.with_component(MaxStackSize { count: stack.clamp(1, 64) as i32 });
    if tag.3 > 0 {
        st = st.with_component(MaxDamage { amount: tag.3 });
        st = st.with_component(Damage { amount: (it.2 as i32).clamp(0, tag.3) });
    }
    let mc = NbtCompound::from_values(vec![
        ("id".into(), NbtTag::Int(it.0 as i32)),
        ("r".into(), NbtTag::Byte(tag.0)),
        ("x".into(), NbtTag::Long(tag.1 as i64)),
        ("spd".into(), NbtTag::Float(tag.2)),
        ("dmax".into(), NbtTag::Int(tag.3)),
        ("kind".into(), NbtTag::String(tag.4.into())),
    ]);
    st = st.with_component(CustomData(NbtCompound::from_values(vec![("mc189".into(), NbtTag::Compound(mc))])));
    Some(st)
}

/// Свой предмет 26.x → (id, урон, x) по custom_data mc189 (творческий режим, клики); None — не свой.
pub fn old_of(st: &ItemStack) -> Option<(i16, i16, u64)> {
    use azalea_registry::item::components::{CustomData, Damage};
    let d = st.as_present()?;
    let mc = d.component_patch.get::<CustomData>()?.0.compound("mc189")?;
    let id = mc.int("id")? as i16;
    (FIRST_ID..=LAST_ID).contains(&id).then(|| (id, d.component_patch.get::<Damage>().map_or(0, |v| v.amount) as i16, mc.long("x").unwrap_or(0) as u64))
}

/// После Profile::set_inventory и до Profile::save. В том же профиле и под тем же замком,
/// без отдельной базы: пятое поле 1.8.9 — десятичная строка u64 (включая старший бит).
pub fn save_x(invs: &crate::inv::Invs, eid: i32, profile: &mut crate::profile::Profile) {
    let Some(rows) = profile.raw["inventory"].as_array_mut() else { return };
    let stacks = invs.all_stacks(eid);
    for row in rows {
        let Some(slot) = row[0].as_u64().and_then(|n| usize::try_from(n).ok()) else { continue };
        let Some((id, damage, x)) = stacks.get(slot).and_then(old_of) else { continue };
        if row[1] == id && row[3] == damage && row.get(4).is_some() {
            row[4] = Value::String(x.to_string());
        }
    }
}

/// После set_old всех слотов при входе: восстановить свойства до отправки полного окна.
/// Никаких дополнительных предметов, только уже принятые профилем ячейки с тем же id и уроном.
pub fn restore_x(invs: &crate::inv::Invs, eid: i32, profile: &crate::profile::Profile) -> bool {
    let Some(rows) = profile.raw["inventory"].as_array() else { return false };
    let mut changed = false;
    for row in rows {
        let Some(slot) = row[0].as_u64().and_then(|n| usize::try_from(n).ok()).filter(|&s| s < crate::inv::SLOTS) else { continue };
        let Some(x) = row[4].as_u64().or_else(|| row[4].as_str()?.parse().ok()).filter(|&x| x != 0) else { continue };
        let Some((id, count, damage)) = invs.get(eid, slot).flatten() else { continue };
        if row[1] == id && row[3] == damage && row[2] == count && !invs.is_locked(eid, slot)
            && let Some(st) = stack((id, count, damage, x))
        {
            invs.set_from_client(eid, slot, st);
            changed = true;
        }
    }
    changed
}

// ---------- honoka:itemshave, рассылка, слежение за папкой ----------

/// Кому уже ответили на honoka:itemshave (им же — новые пакеты после /item reload и смены папки).
static HAVE: Mutex<Option<HashSet<i32>>> = Mutex::new(None);

fn with_have<R>(f: impl FnOnce(&mut HashSet<i32>) -> R) -> R {
    f(HAVE.lock().unwrap().get_or_insert_with(HashSet::new))
}

/// honoka:itemshave: хэш (32 байта) пакета в кэше клиента; другой — шлём пакет. Один раз за соединение.
pub fn have(world: &World, eid: i32, d: &[u8]) {
    if !with_have(|h| h.insert(eid)) {
        return;
    }
    let reg = get();
    if d.len() >= 32 && d[..32] == reg.hash {
        println!("предметы: у {eid} кэш свежий ({})", &reg.hash_hex()[..12]);
        return;
    }
    for (ch, b) in messages(&reg) {
        world.send_to(eid, crate::game::Out::Payload(ch, b));
    }
    // имена и описания в слотах — заново (клиент теперь знает предметы)
    if let Some(pk) = world.invs.restack(eid) {
        world.send_to(eid, crate::game::Out::Packets(vec![pk]));
    }
}

pub fn quit(eid: i32) {
    with_have(|h| h.remove(&eid));
}

/// Разослать предметы всем, кто их понимает (после reload). Сколько игроков получили.
pub fn broadcast(world: &World, reg: &Registry) -> usize {
    let msgs = messages(reg);
    let who: Vec<i32> = with_have(|h| h.iter().copied().collect());
    let mut n = 0;
    for eid in who {
        for (ch, b) in &msgs {
            world.send_to(eid, crate::game::Out::Payload(ch.clone(), b.clone()));
        }
        if let Some(pk) = world.invs.restack(eid) {
            world.send_to(eid, crate::game::Out::Packets(vec![pk]));
        }
        n += 1;
    }
    n
}

/// Что лежит в папке items/: (путь, размер, время) — заметить новую или изменённую модель.
fn signature(d: &std::path::Path, depth: u32, out: &mut Vec<(PathBuf, u64, Option<std::time::SystemTime>)>) {
    for e in std::fs::read_dir(d).into_iter().flatten().flatten() {
        let p = e.path();
        if p.is_dir() {
            if depth < 4 {
                signature(&p, depth + 1, out);
            }
        } else if let Ok(m) = e.metadata() {
            let n = e.file_name().to_string_lossy().to_lowercase();
            if (n.ends_with(".bbmodel") || n.ends_with(".json")) && n != "auto_ids.json" {
                out.push((p, m.len(), m.modified().ok()));
            }
        }
    }
}

/// Следить за папкой items/: положили или поменяли модель — предметы перечитываются и уходят игрокам сами (без перезапуска).
pub fn watch(world: Arc<World>) {
    let look = || {
        let mut v = Vec::new();
        signature(&dir(), 0, &mut v);
        v.sort();
        v
    };
    let mut seen = look();
    std::thread::spawn(move || {
        let mut last = seen.clone();
        loop {
            std::thread::sleep(std::time::Duration::from_secs(1));
            let now = look();
            // файл ещё заливается — подождать, пока перестанет меняться
            let settled = now == last;
            last = now.clone();
            if !settled || now == seen {
                continue;
            }
            seen = now;
            let old = get();
            let reg = reload();
            if reg.hash == old.hash {
                continue;
            }
            let n = broadcast(&world, &reg);
            let fresh: Vec<String> = reg.defs.iter().filter(|d| old.by_key(&d.key).is_none()).map(|d| format!("{} (/item give {})", d.name, d.key)).collect();
            let text = if fresh.is_empty() { "§aМодели предметов обновлены".to_string() } else { format!("§aНовые предметы: §f{}", fresh.join(", ")) };
            println!("{} — разослано игрокам: {n}", strip(&text));
            let mut lines = vec![text];
            for e in reg.errors.iter().filter(|e| !old.errors.contains(e)) {
                println!("  предметы: {e}");
                lines.push(format!("§e{e}"));
            }
            for p in world.player_ids() {
                if world.has_perm(p, "item.admin") {
                    for l in &lines {
                        world.send_to(p, crate::game::Out::System(l.clone()));
                    }
                }
            }
        }
    });
}

fn strip(s: &str) -> String {
    let mut out = String::new();
    let mut it = s.chars();
    while let Some(c) = it.next() {
        if c == '§' {
            it.next();
        } else {
            out.push(c);
        }
    }
    out
}

/// Перечитать свои предметы и разослать игрокам. Строки ответа — с цветами.
pub fn reload_all(world: &World) -> Vec<String> {
    let reg = reload();
    let n = broadcast(world, &reg);
    let mut out = vec![format!("§aПредметы перечитаны: {}, хэш {}; разослано игрокам: {n}", reg.defs.len(), &reg.hash_hex()[..12])];
    out.extend(reg.errors.iter().map(|e| format!("§e{e}")));
    out
}

/// /item list | info | give <ключ|id> [кол-во] [редкость 0..5] | reload — как 1.8.9 (give и reload — право item.admin).
pub fn command(world: &World, eid: i32, held: usize, args: &str) {
    let a: Vec<&str> = args.split_whitespace().collect();
    let msg = |m: String| {
        if eid < 0 {
            println!("{}", strip(&m));
        } else {
            world.send_to(eid, crate::game::Out::System(m));
        }
    };
    if matches!(a.first().copied(), Some("give" | "reload")) && !world.has_perm(eid, "item.admin") {
        return msg("§cНет права item.admin".into());
    }
    let reg = get();
    match a.as_slice() {
        ["list", ..] => {
            if reg.defs.is_empty() {
                return msg("§7Своих предметов нет (server/items, items/ на томе)".into());
            }
            for d in &reg.defs {
                let kind = match d.tool {
                    Some(t) => format!("инструмент {}, прочность {}, скорость {}", t.name(), d.durability, d.speed),
                    None => format!("материал, стопка {}", d.stack),
                };
                msg(format!("§f{} §7{} — {} ({kind})", d.id, d.key, d.name));
            }
        }
        ["reload", ..] => {
            for l in reload_all(world) {
                msg(l);
            }
        }
        ["info", ..] => {
            let st = world.invs.stack(eid, crate::inv::HOTBAR + held.min(8));
            let Some((id, dmg, x)) = old_of(&st) else {
                return msg(match world.invs.get(eid, crate::inv::HOTBAR + held.min(8)).flatten() {
                    Some(o) => format!("§7{}:{} ×{} — не свой предмет", o.0, o.2, o.1),
                    None => "§7В руке пусто".into(),
                });
            };
            let n = st.as_present().map_or(1, |d| d.count) as u8;
            let Some(d) = reg.def(id) else { return msg(format!("§7{id} — неизвестный предмет (нет в реестре)")) };
            let it = (id, n, dmg, x);
            let (name, lore) = display(d, it);
            msg(format!("§7{} ({}, id {}) ×{}, x {} (0x{:x})", name, d.key, d.id, n, x, x));
            if d.tool.is_some() {
                let s = tool_stats(d, it);
                msg(format!("§7редкость {} {}, прочность {}/{}, скорость копания {:.2}{}", s.rarity, RARITY[s.rarity as usize], (s.dmax - dmg as i32).max(0), s.dmax, s.spd, if s.broken { " §c(сломан)" } else { "" }));
            }
            for l in lore {
                msg(format!("  {l}"));
            }
        }
        ["give", key, rest @ ..] => {
            let Some(d) = reg.by_key(key).or_else(|| key.parse::<i16>().ok().and_then(|i| reg.def(i))) else {
                return msg(format!("§cНет предмета {key}. /item list"));
            };
            let n = rest.first().and_then(|v| v.parse::<u32>().ok()).unwrap_or(1).clamp(1, 64 * 36);
            let rarity = match rest.get(1).map(|v| v.parse::<u8>()) {
                None => None,
                Some(Ok(r)) if r <= 5 => Some(r),
                _ => return msg("§cРедкость 0..5".into()),
            };
            let mut left = n;
            let mut pk = Vec::new();
            while left > 0 {
                let it = new_item(d, left.min(d.stack as u32) as u8, rarity);
                left -= it.1 as u32;
                let (rest, p) = world.invs.add_custom(eid, it);
                pk.extend(p);
                if rest > 0 {
                    msg(format!("§eНе влезло: {rest}"));
                    break;
                }
            }
            if !pk.is_empty() {
                world.send_to(eid, crate::game::Out::Packets(pk));
            }
            msg(format!("§aВыдано: {} ×{n}", d.name));
        }
        _ => msg("§7/item list, /item info, /item give <ключ> [кол-во] [редкость 0..5], /item reload".into()),
    }
}

#[cfg(test)]
pub mod tests {
    use super::*;

    #[test]
    fn auto_items_from_files() {
        assert_eq!(auto_key("Золотой Меч 2"), "zolotoy_mech_2");
        assert_eq!(auto_key("  big-Sword.v2 "), "big_sword_v2");
        let mut list = json!({"items": [{"key": "a", "id": 5300, "model": "listed.bbmodel"}]});
        let mut over: HashMap<String, Vec<u8>> = ["listed.bbmodel", "Меч.bbmodel", "models/axe.bbmodel", "sub/x.bbmodel"].iter().map(|k| (k.to_string(), vec![1])).collect();
        let (mut ids, mut err) = (Default::default(), vec![]);
        auto(&mut list, &mut over, &mut ids, true, &|b| if b == [1] { Ok(()) } else { Err("битая".into()) }, &mut err);
        let items = list["items"].as_array().unwrap();
        assert!(err.is_empty() && items.len() == 3, "{err:?} {items:?}");
        assert_eq!((ids["axe"], ids["mech"]), (5301, 5302));
    }

    #[test]
    fn profile_rare_relogin() {
        let inv = crate::inv::Invs::default();
        inv.join(7);
        let id = get().defs.iter().find(|d| d.tool.is_some()).unwrap().id;
        let x = pack(5, &[(SPEED, 42), (LUCK, 19)]);
        inv.set_from_client(7, 36, stack((id, 1, 41, x)).unwrap());
        let mut p = crate::profile::Profile::new("BotItems");
        p.set_inventory(&[(36, id, 1, 41)]);
        save_x(&inv, 7, &mut p);
        assert_eq!(p.raw["inventory"][0][4], x.to_string());
        inv.quit(7);
        let p = crate::profile::Profile { raw: serde_json::from_slice(&serde_json::to_vec(&p.raw).unwrap()).unwrap() };
        inv.join(8);
        for (slot, id, n, dmg) in p.inventory() {
            inv.set_old(8, slot, i32::MIN, Some((id, n, dmg)));
        }
        assert!(restore_x(&inv, 8, &p));
        assert_eq!(old_of(&inv.stack(8, 36)), Some((id, 41, x)));
    }

    #[test]
    fn pack_roundtrip() {
        let props = [(0u8, 63u8), (5, 0), (6, 17), (2, 31), (4, 1)];
        for r in 0..=5u8 {
            let p = &props[..r as usize];
            assert_eq!(unpack(pack(r, p)), Some((r, p.to_vec())));
        }
        assert_eq!(unpack(0), None);
        for _ in 0..200 {
            let (r, p) = unpack(roll_x(None)).unwrap();
            assert_eq!(p.len(), r as usize);
        }
    }

    #[test]
    fn values() {
        assert!((prop_value(SPEED, 63, 0) - 30.0).abs() < 1e-9);
        assert_eq!(roll_rarity(0.9995), 5);
        let d = Def { key: "t".into(), id: 5100, name: "Бур".into(), tool: Some(ToolKind::Drill), stack: 1, durability: 1000, speed: 10.0, model: String::new(), desc: String::new(), tab: String::new() };
        let x = pack(2, &[(SPEED, 63), (DURABILITY, 0)]);
        let s = tool_stats(&d, (5100, 1, 0, x));
        assert_eq!(s.dmax, (1000.0f64 * (1.0 + 15.0 * 1.15 / 100.0)).round() as i32);
        let (name, lore) = display(&d, (5100, 1, 10, x));
        assert_eq!(name, "§9Бур");
        assert_eq!(lore[3], format!("§8Прочность {} / {}", s.dmax - 10, s.dmax));
    }

    /// Пакет из настоящих server/items: все модели переводятся, хэш сходится, у материалов и инструментов — сетки.
    /// MC26_ITEMS_OUT=<папка> — положить туда bundle.z (для ItemsCheck загрузчика).
    #[test]
    fn real_bundle() {
        let reg = load_from(std::path::Path::new("нет-такой-папки"));
        assert!(reg.errors.is_empty(), "{:?}", reg.errors);
        assert!(reg.defs.len() >= 40, "{}", reg.defs.len());
        let mut text = String::new();
        std::io::Read::read_to_string(&mut flate2::read::ZlibDecoder::new(&reg.bundle[..]), &mut text).unwrap();
        let rest = text.strip_prefix(&format!("{{\"hash\":\"{}\",", reg.hash_hex())).unwrap();
        use sha2::Digest;
        let h: [u8; 32] = sha2::Sha256::digest(format!("{{{rest}").as_bytes()).into();
        assert_eq!(h, reg.hash);
        let v: Value = serde_json::from_str(&text).unwrap();
        let meshes = v["items"].as_array().unwrap().iter().filter(|i| i["mesh"]["quads"].as_array().is_some_and(|q| !q.is_empty())).count();
        assert_eq!(meshes, reg.defs.len(), "у каждого предмета сетка");
        assert_eq!(messages(&reg).len(), 1, "пакет {} байт — одним сообщением", reg.bundle.len());
        if let Ok(out) = std::env::var("MC26_ITEMS_OUT") {
            std::fs::create_dir_all(&out).unwrap();
            std::fs::write(std::path::Path::new(&out).join("bundle.z"), &reg.bundle).unwrap();
        }
    }

    /// Части honoka:itemsp склеиваются в тот же поток.
    #[test]
    fn parts() {
        let reg = Registry { bundle: (0..2_500_000u32).map(|i| (i * 7) as u8).collect(), ..Default::default() };
        let m = messages(&reg);
        assert_eq!(m.len(), 3);
        let mut all = Vec::new();
        for (i, (ch, b)) in m.iter().enumerate() {
            assert_eq!(ch, CH_PART);
            assert_eq!((u16::from_be_bytes([b[0], b[1]]), u16::from_be_bytes([b[2], b[3]])), (i as u16, 3));
            all.extend_from_slice(&b[4..]);
        }
        assert_eq!(all, reg.bundle);
    }

    /// Предмет 26.x: модель, имя, стопка, прочность и mc189 — и обратно (old_of).
    #[test]
    fn stack_components() {
        use azalea_registry::item::components::{ItemModel, ItemName, MaxDamage, MaxStackSize};
        let reg = get();
        let drill = reg.defs.iter().find(|d| d.tool.is_some()).expect("инструмент в server/items");
        let x = pack(3, &[(SPEED, 10), (LUCK, 40), (XP, 2)]);
        let st = stack((drill.id, 1, 7, x)).unwrap();
        let d = st.as_present().unwrap();
        assert_eq!(d.kind.to_string(), BASE);
        assert_eq!(d.component_patch.get::<ItemModel>().unwrap().resource_location.to_string(), format!("honoka:item_{}", drill.id));
        assert_eq!(d.component_patch.get::<MaxStackSize>().unwrap().count, 1);
        assert_eq!(d.component_patch.get::<MaxDamage>().unwrap().amount, tool_stats(drill, (drill.id, 1, 7, x)).dmax);
        assert!(d.component_patch.get::<ItemName>().unwrap().name.to_string().contains(&drill.name));
        assert_eq!(old_of(&st), Some((drill.id, 7, x)));
        let mat = reg.defs.iter().find(|d| d.tool.is_none()).unwrap();
        let st = stack((mat.id, 5, 0, 0)).unwrap();
        assert_eq!(st.as_present().unwrap().component_patch.get::<MaxStackSize>().unwrap().count, mat.stack as i32);
        assert!(st.as_present().unwrap().component_patch.get::<MaxDamage>().is_none());
        assert!(stack((5998, 1, 0, 0)).is_some(), "неизвестный предмет — заглушка");
        assert!(stack((4999, 1, 0, 0)).is_none());
    }
}
