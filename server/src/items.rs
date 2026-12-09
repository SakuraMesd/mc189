//! Свои предметы (docs/ITEMS-V1.md): реестр (server/items, вшитый при сборке, + папка items/ на томе),
//! редкость и свойства инструментов (упаковка в x), NBT слота, пакет MC189|Items для клиента, команда /item.
use crate::bbmesh;
use crate::inventory::Item;
use crate::proto::Buf;
use serde_json::{json, Map, Value};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, RwLock};

include!(concat!(env!("OUT_DIR"), "/items_embedded.rs"));

pub const FIRST_ID: i16 = 5000;
pub const LAST_ID: i16 = 5999;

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
    /// id блока руды → предмет-сырьё
    ores: HashMap<u16, usize>,
    /// zlib-сжатый JSON для MC189|Items
    pub bundle: Vec<u8>,
    pub hash: [u8; 32],
    /// замечания при загрузке (плохие записи, модели)
    pub errors: Vec<String>,
    /// рецепты (recipes.json, docs/CRAFT-V1.md)
    pub recipes: crate::craft::Recipes,
}

impl Registry {
    pub fn def(&self, id: i16) -> Option<&Def> {
        self.by_id.get(&id).map(|&i| &self.defs[i])
    }
    pub fn by_key(&self, key: &str) -> Option<&Def> {
        self.by_key.get(key).map(|&i| &self.defs[i])
    }
    /// Что падает из руды (блок id без meta).
    pub fn ore_drop(&self, block: u16) -> Option<&Def> {
        self.ores.get(&block).map(|&i| &self.defs[i])
    }
    pub fn hash_hex(&self) -> String {
        hex(&self.hash)
    }
}

fn hex(b: &[u8]) -> String {
    b.iter().map(|v| format!("{v:02x}")).collect()
}

// ---------- загрузка ----------

/// Папка items/ на томе (рядом с сервером): MC189_ITEMS или ./items.
pub fn dir() -> PathBuf {
    PathBuf::from(std::env::var("MC189_ITEMS").unwrap_or_else(|_| "items".into()))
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

/// Слить items.json: записи `items` по ключу (поздний перекрывает), `ores` по id блока.
fn merge(base: &mut Value, over: Value) {
    if !base.is_object() {
        *base = json!({"items": [], "ores": {}});
    }
    let mut items: Vec<Value> = base["items"].as_array().cloned().unwrap_or_default();
    for it in over["items"].as_array().into_iter().flatten() {
        let k = it["key"].as_str().unwrap_or("");
        match items.iter_mut().find(|e| e["key"].as_str() == Some(k)) {
            Some(e) => *e = it.clone(),
            None => items.push(it.clone()),
        }
    }
    let mut ores: Map<String, Value> = base["ores"].as_object().cloned().unwrap_or_default();
    for (k, v) in over["ores"].as_object().into_iter().flatten() {
        ores.insert(k.clone(), v.clone());
    }
    base["items"] = Value::Array(items);
    base["ores"] = Value::Object(ores);
}

pub fn load() -> Registry {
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
    read_dir_files(&dir(), "", &mut over);
    if let Some(b) = over.remove("items.json") {
        match serde_json::from_slice::<Value>(&b) {
            Ok(v) => merge(&mut list, v),
            Err(e) => errors.push(format!("items/items.json: {e}")),
        }
    }
    // рецепты: встроенные, поверх — с тома (по "id")
    let mut rj = Value::Null;
    for (src, b) in [("встроенный recipes.json", files.remove("recipes.json")), ("items/recipes.json", over.remove("recipes.json"))] {
        if let Some(b) = b {
            match serde_json::from_slice::<Value>(&b) {
                Ok(v) => crate::craft::merge(&mut rj, v),
                Err(e) => errors.push(format!("{src}: {e}")),
            }
        }
    }
    files.extend(over);
    let mut reg = build(&list, &files, errors);
    let mut rerr = Vec::new();
    reg.recipes = crate::craft::build(&rj, &reg, &mut rerr);
    reg.errors.extend(rerr);
    reg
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
    for (b, k) in list["ores"].as_object().into_iter().flatten() {
        match (b.parse::<u16>(), k.as_str().and_then(|k| reg.by_key.get(k))) {
            (Ok(b), Some(&i)) => {
                reg.ores.insert(b, i);
            }
            _ => errors.push(format!("ores: {b} → {k} — нет такого блока или предмета")),
        }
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

/// Ключ предмета → часть имени текстуры: клиент кладёт её файлом textures/<имя>.png и ресурсом игры, поэтому
/// всё кроме a-z 0-9 _ - . (например «:» в «taczfork:ak-47») заменяется на «_». Старые ключи не меняются.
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
        *w = Some(Arc::new(load()));
    }
    w.as_ref().unwrap().clone()
}

/// Перечитать (встроенное + items/ на томе).
pub fn reload() -> Arc<Registry> {
    let r = Arc::new(load());
    *REG.write().unwrap() = Some(r.clone());
    r
}

/// Размер стопки для inventory::max_stack.
pub fn stack_of(id: i16) -> Option<u8> {
    get().def(id).map(|d| d.stack)
}

/// Пакеты MC189|Items (zlib JSON) — одним, если до 1 000 000 байт, иначе частями MC189|ItemsP:
/// u16 номер части (с 0), u16 всего частей, байты; склеенные части = тот же zlib-поток.
pub fn messages(reg: &Registry) -> Vec<Vec<u8>> {
    const PART: usize = 1_000_000;
    if reg.bundle.len() <= PART {
        return vec![Buf::packet(0x3F).string("MC189|Items").bytes(&reg.bundle).take()];
    }
    let parts: Vec<&[u8]> = reg.bundle.chunks(PART).collect();
    parts.iter().enumerate().map(|(i, p)| Buf::packet(0x3F).string("MC189|ItemsP").u16(i as u16).u16(parts.len() as u16).bytes(p).take()).collect()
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

pub fn rnd() -> f64 {
    let mut b = [0u8; 4];
    let _ = getrandom::getrandom(&mut b);
    u32::from_le_bytes(b) as f64 / (u32::MAX as f64 + 1.0)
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

/// То же со своим источником случайных чисел 0..1 (лут руин: детерминированно от зерна).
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

/// Свой инструмент в руке: описание и что он даёт.
pub fn held_tool(it: Option<Item>) -> Option<(Def, ToolStats)> {
    let it = it?;
    let reg = get();
    let d = reg.def(it.0)?;
    d.tool?;
    Some((d.clone(), tool_stats(d, it)))
}

/// Строка свойства для описания.
pub fn prop_line(t: u8, v: f64) -> String {
    let name = PROP_INFO.get(t as usize).map_or("?", |p| p.0);
    if t == MAGNET {
        return format!("§7{name} — добыча сразу в инвентарь");
    }
    if v < 10.0 {
        format!("§7{name} +{v:.1} %")
    } else {
        format!("§7{name} +{v:.0} %")
    }
}

// ---------- NBT слота (§4) ----------

fn nbt_name(b: &mut Buf, ty: u8, name: &str) {
    b.u8(ty).u16(name.len() as u16).bytes(name.as_bytes());
}

fn nbt_str(b: &mut Buf, s: &str) {
    let s = if s.len() > 30000 { &s[..s.char_indices().take_while(|(i, _)| *i < 30000).last().map_or(0, |(i, _)| i)] } else { s };
    b.u16(s.len() as u16).bytes(s.as_bytes());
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

/// Имя и строки описания предмета (как в NBT display).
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

/// NBT слота после (id, количество, урон): 0 — нет; у своих предметов из реестра — display + mc189.
pub fn write_tag(b: &mut Buf, it: Item) {
    if !(FIRST_ID..=LAST_ID).contains(&it.0) {
        b.u8(0);
        return;
    }
    let reg = get();
    let Some(d) = reg.def(it.0) else {
        b.u8(0);
        return;
    };
    let (name, lore) = display(d, it);
    nbt_name(b, 10, "");
    nbt_name(b, 10, "display");
    nbt_name(b, 8, "Name");
    nbt_str(b, &name);
    nbt_name(b, 9, "Lore");
    b.u8(8).i32(lore.len() as i32);
    for l in &lore {
        nbt_str(b, l);
    }
    b.u8(0); // конец display
    nbt_name(b, 10, "mc189");
    let (r, x, spd, dmax, kind) = match d.tool {
        Some(k) => {
            let s = tool_stats(d, it);
            (s.rarity as i8, it.3, s.spd, s.dmax, k.name())
        }
        None => (-1, 0, 1.0, 0, "material"),
    };
    nbt_name(b, 1, "r");
    b.i8(r);
    nbt_name(b, 4, "x");
    b.i64(x as i64);
    nbt_name(b, 5, "spd");
    b.f32(spd);
    nbt_name(b, 3, "dmax");
    b.i32(dmax);
    nbt_name(b, 8, "kind");
    nbt_str(b, kind);
    b.u8(0); // конец mc189
    b.u8(0); // конец корня
}

/// Новый предмет для выдачи: у инструмента — свой x (редкость по шансам или заданная), у материала — 0.
pub fn new_item(d: &Def, n: u8, rarity: Option<u8>) -> Item {
    new_item_with(d, n, rarity, &mut rnd)
}

pub fn new_item_with(d: &Def, n: u8, rarity: Option<u8>, rng: &mut dyn FnMut() -> f64) -> Item {
    match d.tool {
        Some(_) => (d.id, 1, 0, roll_x_with(rarity, rng)),
        None => (d.id, n.clamp(1, d.stack), 0, 0),
    }
}

// ---------- удача (§5): второй, редкий предмет из руды ----------

/// Ключи-кандидаты по имени блока руды (первый найденный в реестре). Таблица сервера (docs/ITEMS-V1.md §3, свойство 4).
fn luck_candidates(block: &str) -> &'static [&'static str] {
    const QUARTZ: &[&str] = &["solar_quartz", "solar_quartz_crystal", "quartz_solar"];
    const PLASMA: &[&str] = &["plasma_crystal", "plasma_crystals", "crystal_plasma"];
    const CRYO: &[&str] = &["cryo_ice", "cryo_crystal", "cryoice"];
    const CHIP: &[&str] = &["nanochip", "nano_chip", "nanochips"];
    const CORE: &[&str] = &["ai_core", "core_ai"];
    const SCRAP: &[&str] = &["scrap", "ai_scrap", "tech_scrap"];
    match block.trim_start_matches("mc189_") {
        "uranium_ore" | "rare_earth_ore" | "solar_quartz_ore" | "obsidian_shale" | "tungsten_ore" => PLASMA,
        "plasma_crystal_ore" => CRYO,
        "cryo_ice" | "asteroid_ice" => QUARTZ,
        "ai_scrap" | "ai_plating" | "ai_conduit" => CHIP,
        "nanochip_node" | "ai_core" => CORE,
        "meteorite_iron" | "meteorite_pallasite" | "meteorite_charred" => PLASMA,
        "biomass" | "healing_herb" | "toxic_mushroom" => SCRAP,
        _ => QUARTZ, // титан, железо, медь, никель, кобальт, платина, серебро…
    }
}

fn block_name(id: u16) -> Option<&'static str> {
    static T: std::sync::OnceLock<HashMap<u16, String>> = std::sync::OnceLock::new();
    T.get_or_init(|| {
        include_str!("../../loader/res/mc189_blocks.txt")
            .lines()
            .filter_map(|l| {
                let p: Vec<&str> = l.trim().split(';').collect();
                Some((p.first()?.parse().ok()?, p.get(1)?.to_string()))
            })
            .collect()
    })
    .get(&id)
    .map(String::as_str)
}

impl Registry {
    /// Предмет удачи для руды (блок id без meta).
    pub fn luck_drop(&self, block: u16) -> Option<&Def> {
        let name = block_name(block).unwrap_or("");
        for k in luck_candidates(name) {
            if let Some(d) = self.by_key(k) {
                return Some(d);
            }
        }
        // ни одного из ключей: первый материал-«кристалл» по id
        let mut ds: Vec<&Def> = self.defs.iter().filter(|d| d.tool.is_none() && ["crystal", "quartz", "core", "chip"].iter().any(|w| d.key.contains(w))).collect();
        ds.sort_by_key(|d| d.id);
        ds.first().copied()
    }
}

// ---------- команда /item и MC189|ItemsHave ----------

/// Право для /item …: выдача и перечитывание — item.admin, список и «что в руке» — всем.
pub fn item_perm(args: &[&str]) -> Option<&'static str> {
    match args.first().copied() {
        Some("give" | "reload") => Some("item.admin"),
        _ => None,
    }
}

impl crate::Conn {
    /// MC189|ItemsHave: хэш (32 байта) пакета в кэше клиента; другой — шлём MC189|Items.
    pub fn on_items_have(&mut self, d: &[u8]) {
        // отвечаем один раз за соединение (иначе клиент может просить пакет без конца); потом — /item reload
        let first = match self.sh.players.lock().unwrap().get_mut(&self.eid) {
            Some(p) => !std::mem::replace(&mut p.items, true),
            None => false,
        };
        if !first {
            return;
        }
        let reg = get();
        if d.len() >= 32 && d[..32] == reg.hash {
            return;
        }
        for m in messages(&reg) {
            self.send(m);
        }
        // имена и описания в слотах — заново (клиент теперь знает предметы)
        self.inv_changed();
    }

    pub fn item_command(&mut self, args: &[&str]) {
        let reg = get();
        match args {
            ["list", ..] => {
                if reg.defs.is_empty() {
                    return self.msg("§7Своих предметов нет (server/items, items/ на томе)");
                }
                for d in &reg.defs {
                    let kind = match d.tool {
                        Some(t) => format!("инструмент {}, прочность {}, скорость {}", t.name(), d.durability, d.speed),
                        None => format!("материал, стопка {}", d.stack),
                    };
                    self.msg(&format!("§f{} §7{} — {} ({kind})", d.id, d.key, d.name));
                }
            }
            ["reload", ..] => {
                let reg = reload();
                let rt = crate::ruins::reload();
                let msgs = messages(&reg);
                let n = {
                    let ps = self.sh.players.lock().unwrap();
                    let mut n = 0;
                    for p in ps.values().filter(|p| p.items) {
                        for m in &msgs {
                            crate::send(&p.tx, m.clone());
                        }
                        // имена и описания в слотах — по новым данным (копия инвентаря в Player)
                        crate::send(&p.tx, crate::survival::window_items(&p.inv));
                        n += 1;
                    }
                    n
                };
                self.msg(&format!("§aПредметы перечитаны: {}, хэш {}; разослано игрокам: {n}", reg.defs.len(), &reg.hash_hex()[..12]));
                for e in reg.errors.iter().chain(rt.errors.iter()) {
                    self.msg(&format!("§e{e}"));
                }
                self.inv_changed();
            }
            ["info", ..] => {
                let Some(it) = self.inv.held(self.held) else { return self.msg("§7В руке пусто") };
                let Some(d) = reg.def(it.0) else {
                    return self.msg(&format!("§7{}:{} ×{} — не свой предмет (x {})", it.0, it.2, it.1, it.3));
                };
                let (name, lore) = display(d, it);
                self.msg(&format!("§7{} ({}, id {}) ×{}, x {} (0x{:x})", name, d.key, d.id, it.1, it.3, it.3));
                if d.tool.is_some() {
                    let s = tool_stats(d, it);
                    self.msg(&format!("§7редкость {} {}, прочность {}/{}, скорость копания {:.2}{}", s.rarity, RARITY[s.rarity as usize], (s.dmax - it.2 as i32).max(0), s.dmax, s.spd, if s.broken { " §c(сломан)" } else { "" }));
                }
                for l in lore {
                    self.msg(&format!("  {l}"));
                }
            }
            ["give", key, rest @ ..] => {
                let Some(d) = reg.by_key(key).or_else(|| key.parse::<i16>().ok().and_then(|i| reg.def(i))) else {
                    return self.msg(&format!("§cНет предмета {key}. /item list"));
                };
                let n = rest.first().and_then(|v| v.parse::<u32>().ok()).unwrap_or(1).clamp(1, 64 * 36);
                let rarity = match rest.get(1).map(|v| v.parse::<u8>()) {
                    None => None,
                    Some(Ok(r)) if r <= 5 => Some(r),
                    _ => return self.msg("§cРедкость 0..5"),
                };
                let mut left = n;
                let mut dropped = Vec::new();
                while left > 0 {
                    let it = new_item(d, left.min(d.stack as u32) as u8, rarity);
                    left -= it.1 as u32;
                    let rest = self.inv.add(it);
                    if rest > 0 {
                        dropped.push((it.0, rest, it.2, it.3));
                    }
                }
                self.throw_items(dropped);
                self.inv_changed();
                self.msg(&format!("§aВыдано: {} ×{n}", d.name));
            }
            _ => self.msg("§7/item list, /item info, /item give <ключ> [кол-во] [редкость 0..5], /item reload"),
        }
    }
}

#[cfg(test)]
pub mod tests {
    use super::*;

    #[test]
    fn pack_roundtrip() {
        let props = [(0u8, 63u8), (5, 0), (6, 17), (2, 31), (4, 1)];
        for r in 0..=5u8 {
            let p = &props[..r as usize];
            let x = pack(r, p);
            assert!(x & FLAG != 0);
            assert_eq!(unpack(x), Some((r, p.to_vec())));
        }
        assert_eq!(unpack(0), None);
        assert_eq!(pack(0, &[]), FLAG);
        for _ in 0..200 {
            let x = roll_x(None);
            let (r, p) = unpack(x).unwrap();
            assert_eq!(p.len(), r as usize);
            let mut t: Vec<u8> = p.iter().map(|v| v.0).collect();
            t.sort();
            t.dedup();
            assert_eq!(t.len(), r as usize, "свойства без повторов");
            assert_eq!(unpack(roll_x(Some(3))).unwrap().1.len(), 3);
        }
    }

    #[test]
    fn values() {
        assert!((prop_value(SPEED, 0, 0) - 10.0).abs() < 1e-9);
        assert!((prop_value(SPEED, 63, 0) - 30.0).abs() < 1e-9);
        assert!((prop_value(DURABILITY, 63, 5) - 50.0 * 1.75).abs() < 1e-9);
        assert!((prop_value(LUCK, 0, 2) - 2.0 * 1.15).abs() < 1e-9);
        assert!((prop_value(UNBREAKING, 21, 3) - (10.0 + 30.0 * 21.0 / 63.0) * 1.3).abs() < 1e-9);
        assert_eq!(roll_rarity(0.0), 0);
        assert_eq!(roll_rarity(0.6), 1);
        assert_eq!(roll_rarity(0.85), 2);
        assert_eq!(roll_rarity(0.95), 3);
        assert_eq!(roll_rarity(0.99), 4);
        assert_eq!(roll_rarity(0.9995), 5);
        let d = Def { key: "t".into(), id: 5100, name: "Бур".into(), tool: Some(ToolKind::Drill), stack: 1, durability: 1000, speed: 10.0, model: String::new(), desc: String::new(), tab: String::new() };
        let x = pack(2, &[(SPEED, 63), (DURABILITY, 0)]);
        let s = tool_stats(&d, (5100, 1, 0, x));
        assert_eq!(s.dmax, (1000.0f64 * (1.0 + 15.0 * 1.15 / 100.0)).round() as i32);
        assert!((s.spd - 10.0 * (1.0 + 30.0 * 1.15 / 100.0) as f32).abs() < 1e-4);
        let b = tool_stats(&d, (5100, 1, s.dmax as i16, x));
        assert!(b.broken && b.spd == 1.0);
        let (name, lore) = display(&d, (5100, 1, 10, x));
        assert_eq!(name, "§9Бур");
        assert_eq!(lore.len(), 4);
        assert_eq!(lore[0], "§9Редкий");
        assert_eq!(lore[3], format!("§8Прочность {} / {}", s.dmax - 10, s.dmax));
    }

    /// Простая .bbmodel (один куб 16×16, текстура 1×1 непрозрачная) — для тестов.
    pub fn tiny_bbmodel() -> Vec<u8> {
        let raw = [0u8, 200, 100, 50, 255];
        let mut z = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::default());
        std::io::Write::write_all(&mut z, &raw).unwrap();
        let idat = z.finish().unwrap();
        let mut png = b"\x89PNG\r\n\x1a\n".to_vec();
        for (t, d) in [(&b"IHDR"[..], vec![0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0]), (b"IDAT", idat), (b"IEND", vec![])] {
            png.extend((d.len() as u32).to_be_bytes());
            png.extend(t);
            png.extend(&d);
            png.extend([0u8; 4]);
        }
        let f = json!({"uv": [0, 0, 16, 16], "texture": 0});
        json!({"meta": {"model_format": "free"}, "resolution": {"width": 16, "height": 16},
            "elements": [{"uuid": "a", "from": [-2, 0, -2], "to": [2, 8, 2],
                "faces": {"north": f, "east": f, "south": f, "west": f, "up": f, "down": f}}],
            "outliner": ["a"], "textures": [{"source": format!("data:image/png;base64,{}", bbmesh::b64_encode(&png))}],
            "display": {"gui": {"rotation": [30, 45, 0]}}})
        .to_string()
        .into_bytes()
    }

    #[test]
    fn registry_and_bundle() {
        let list = json!({"items": [
            {"key": "raw_titanium", "id": 5000, "name": "Сырой титан", "kind": "material", "stack": 64, "model": "raw.bbmodel", "desc": "Плавится."},
            {"key": "laser_drill", "id": 5100, "name": "Лазерный бур", "kind": "tool", "tool": "drill", "durability": 1200, "speed": 14.0, "model": "nope.bbmodel"},
            {"key": "bad", "id": 42}],
            "ores": {"1028": "raw_titanium", "9": "nothing"}});
        let files: HashMap<String, Vec<u8>> = [("models/raw.bbmodel".to_string(), tiny_bbmodel())].into();
        let reg = build(&list, &files, vec![]);
        assert_eq!(reg.defs.len(), 2);
        assert_eq!(reg.ore_drop(1028).unwrap().key, "raw_titanium");
        assert_eq!(reg.errors.len(), 3, "{:?}", reg.errors); // bad id, ore 9, нет модели бура
        let mut text = String::new();
        std::io::Read::read_to_string(&mut flate2::read::ZlibDecoder::new(&reg.bundle[..]), &mut text).unwrap();
        let v: Value = serde_json::from_str(&text).unwrap();
        assert_eq!(v["hash"].as_str().unwrap(), reg.hash_hex());
        // проверка хэша, как у клиента/бота
        let rest = text.strip_prefix(&format!("{{\"hash\":\"{}\",", reg.hash_hex())).unwrap();
        use sha2::Digest;
        let h: [u8; 32] = sha2::Sha256::digest(format!("{{{rest}").as_bytes()).into();
        assert_eq!(h, reg.hash);
        let m = &v["items"][0]["mesh"];
        assert_eq!(m["tex"][0], "items/raw_titanium_0");
        assert_eq!(m["quads"].as_array().unwrap().len(), 6);
        assert_eq!(m["display"]["gui"]["rotation"][0], 30);
        assert!(v["textures"]["items/raw_titanium_0"].as_str().unwrap().len() > 10);
        assert!(v["items"][1]["mesh"].is_null());
        assert_eq!(v["items"][1]["tool"], "drill");
    }

    /// Слот с NBT (как пишет сервер / шлёт клиент в творческом) → Reader.slot берёт mc189.x, прочее пропускает.
    #[test]
    fn slot_nbt_x() {
        let x = pack(4, &[(SPEED, 5), (LUCK, 60), (MAGNET, 0), (XP, 1)]);
        let mut b = Buf::default();
        b.i16(5100).u8(1).i16(7);
        nbt_name(&mut b, 10, "");
        nbt_name(&mut b, 10, "display");
        nbt_name(&mut b, 8, "Name");
        nbt_str(&mut b, "§6Бур");
        nbt_name(&mut b, 9, "Lore");
        b.u8(8).i32(1);
        nbt_str(&mut b, "§6Легендарный");
        b.u8(0);
        nbt_name(&mut b, 4, "x"); // x не внутри mc189 — не считается
        b.i64(123);
        nbt_name(&mut b, 10, "mc189");
        nbt_name(&mut b, 1, "r");
        b.i8(4);
        nbt_name(&mut b, 4, "x");
        b.i64(x as i64);
        nbt_name(&mut b, 11, "arr");
        b.i32(2).i32(1).i32(2);
        b.u8(0);
        b.u8(0);
        b.i16(1).u8(3).i16(0).u8(0); // следующий слот без NBT
        let mut r = crate::proto::Reader::new(&b.0);
        assert_eq!(r.slot().unwrap(), Some((5100, 1, 7, x)));
        assert_eq!(r.slot().unwrap(), Some((1, 3, 0, 0)));
        // тег, написанный сервером, читается обратно (x сохраняется)
        if get().def(5100).is_some() {
            let mut b = Buf::default();
            let it = (5100, 1, 2, x);
            b.i16(it.0).u8(it.1).i16(it.2);
            write_tag(&mut b, it);
            assert_eq!(crate::proto::Reader::new(&b.0).slot().unwrap(), Some(it));
        }
    }

    #[test]
    fn merge_override() {
        let mut base = json!({"items": [{"key": "a", "id": 5000}, {"key": "b", "id": 5001}], "ores": {"1": "a"}});
        merge(&mut base, json!({"items": [{"key": "b", "id": 5001, "name": "Новое"}, {"key": "c", "id": 5002}], "ores": {"1": "c"}}));
        assert_eq!(base["items"].as_array().unwrap().len(), 3);
        assert_eq!(base["items"][1]["name"], "Новое");
        assert_eq!(base["ores"]["1"], "c");
    }
}
