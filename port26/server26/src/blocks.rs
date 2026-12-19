//! Справочник блоков 26.x: имя состояния ↔ номер. Источник — отчёт Mojang `blocks.json` из `port26/data26/`
//! (делает `port26/tools/gen_data26.py`; в git не лежит). Мир хранит блоки ИМЕНАМИ (`minecraft:oak_stairs[facing=east,…]`),
//! номера — только на проводе к клиенту: так смена версии Minecraft не ломает карты.
//!
//! Имя состояния — каноническое: свойства по алфавиту (`minecraft:grass_block[snowy=false]`); у блока без свойств — без скобок.
//! Неполное имя (не все свойства) дополняется свойствами состояния по умолчанию.

use std::{
    collections::{BTreeMap, HashMap},
    path::PathBuf,
    sync::OnceLock,
};

pub type State = u32;

pub struct Blocks {
    by_name: HashMap<String, State>,
    names: Vec<String>,
    defaults: HashMap<String, (State, BTreeMap<String, String>)>,
    /// блок, у которого состояние: имя без свойств
    block_of: Vec<u32>,
    block_names: Vec<String>,
}

static BLOCKS: OnceLock<Blocks> = OnceLock::new();

/// Наши блоки (`honoka:`): договор сервера и загрузчика `loader26` — тот же файл, тот же порядок (docs/PORT26-CODEX.md C3).
const OWN: &str = include_str!("../../tools/blocks26/own26.json");

/// Вид блоков с состояниями в 1.8.9 (`make_table.py` → look189.json, из STATIC/MP_STATIC генератора моделей 1.8.9):
/// мир пишет их без этих свойств, а по умолчанию 26.x выглядит иначе — лишайник без граней рисуется кубом из 6 граней,
/// у лепестков 1 цветок вместо 4, куст без ягод, точило на стене.
const LOOK_189: &str = include_str!("../../tools/blocks26/look189.json");

/// Папка данных: $MC26_DATA, иначе `data26/` рядом с текущей папкой или выше (запуск из port26/ или из target/).
pub fn data_dir() -> PathBuf {
    if let Ok(d) = std::env::var("MC26_DATA") {
        return d.into();
    }
    // от текущей папки и от папки программы — вверх до корня
    let starts = [std::env::current_dir().ok(), std::env::current_exe().ok().and_then(|p| p.parent().map(Into::into))];
    for mut here in starts.into_iter().flatten() {
        loop {
            let c = here.join("data26");
            if c.join("blocks.json").is_file() {
                return c;
            }
            if !here.pop() {
                break;
            }
        }
    }
    "data26".into()
}

pub fn get() -> &'static Blocks {
    BLOCKS.get_or_init(|| {
        let p = data_dir().join("blocks.json");
        let text = std::fs::read_to_string(&p)
            .unwrap_or_else(|e| panic!("{}: {e} — сделай данные: python port26/tools/gen_data26.py", p.display()));
        let mut b = Blocks::parse(&text);
        b.add_own(OWN);
        b
    })
}

impl Blocks {
    pub fn parse(text: &str) -> Self {
        let json: serde_json::Value = serde_json::from_str(text).expect("blocks.json");
        let obj = json.as_object().expect("blocks.json: объект");
        let mut b = Blocks { by_name: HashMap::new(), names: Vec::new(), defaults: HashMap::new(), block_of: Vec::new(), block_names: Vec::new() };
        for (bi, (name, v)) in obj.iter().enumerate() {
            b.block_names.push(name.clone());
            for s in v["states"].as_array().expect("states") {
                let id = s["id"].as_u64().unwrap() as State;
                let props: BTreeMap<String, String> = s["properties"]
                    .as_object()
                    .map(|o| o.iter().map(|(k, v)| (k.clone(), v.as_str().unwrap().to_string())).collect())
                    .unwrap_or_default();
                let full = canon(name, &props);
                if b.names.len() <= id as usize {
                    b.names.resize(id as usize + 1, String::new());
                    b.block_of.resize(id as usize + 1, 0);
                }
                b.names[id as usize] = full.clone();
                b.block_of[id as usize] = bi as u32;
                b.by_name.insert(full, id);
                if s["default"].as_bool() == Some(true) {
                    b.defaults.insert(name.clone(), (id, props));
                }
            }
        }
        // 1.8.9 не знала воды в блоках: неполное имя → waterlogged=false. У кораллов, вееров, морского огурца и
        // проводника по умолчанию waterlogged=true — клиент рисовал вокруг них воду кубами (миры sao26, cham26)
        for (name, (id, props)) in b.defaults.iter_mut() {
            if props.get("waterlogged").map(String::as_str) == Some("true") {
                props.insert("waterlogged".into(), "false".into());
                if let Some(&d) = b.by_name.get(&canon(name, props)) {
                    *id = d;
                }
            }
        }
        b.look_189(LOOK_189);
        b
    }

    /// Состояние по умолчанию — как модель 1.8.9: свойства из look189.json поверх умолчаний 26.x.
    fn look_189(&mut self, json: &str) {
        let v: BTreeMap<String, BTreeMap<String, String>> = serde_json::from_str(json).expect("look189.json");
        for (name, kv) in v {
            let Some((id, props)) = self.defaults.get_mut(&name) else { continue };
            let mut p = props.clone();
            p.extend(kv);
            if let Some(&d) = self.by_name.get(&canon(&name, &p)) {
                (*id, *props) = (d, p);
            }
        }
    }

    /// Дописать наши блоки: номера с `first_state`; состояния — как у игры: свойства по имени, последнее меняется быстрее.
    pub fn add_own(&mut self, json: &str) {
        let v: serde_json::Value = serde_json::from_str(json).expect("own26.json");
        for b in v.as_array().expect("own26.json: список") {
            let name = b["name"].as_str().unwrap().to_string();
            let first = b["first_state"].as_u64().unwrap() as State;
            let props: Vec<(String, Vec<String>)> = b["properties"]
                .as_object()
                .map(|o| {
                    let mut v: Vec<_> = o.iter().map(|(k, vs)| (k.clone(), vs.as_array().unwrap().iter().map(|x| x.as_str().map(String::from).unwrap_or_else(|| x.to_string())).collect())).collect();
                    v.sort_by(|a: &(String, Vec<String>), b| a.0.cmp(&b.0));
                    v
                })
                .unwrap_or_default();
            let total: usize = props.iter().map(|p| p.1.len()).product::<usize>().max(1);
            let bi = self.block_names.len() as u32;
            self.block_names.push(name.clone());
            for i in 0..total {
                let mut rest = i;
                let mut m = BTreeMap::new();
                for (k, vals) in props.iter().rev() {
                    m.insert(k.clone(), vals[rest % vals.len()].clone());
                    rest /= vals.len();
                }
                let id = first + i as State;
                let full = canon(&name, &m);
                if self.names.len() <= id as usize {
                    self.names.resize(id as usize + 1, String::new());
                    self.block_of.resize(id as usize + 1, 0);
                }
                self.names[id as usize] = full.clone();
                self.block_of[id as usize] = bi;
                self.by_name.insert(full, id);
                if i == 0 {
                    self.defaults.insert(name.clone(), (id, m));
                }
            }
        }
    }

    /// Номер состояния по имени; неполное имя — со свойствами по умолчанию. None — такого блока/свойства нет.
    pub fn id(&self, name: &str) -> Option<State> {
        if let Some(&id) = self.by_name.get(name) {
            return Some(id);
        }
        let (block, given) = split(name)?;
        let (def_id, def) = self.defaults.get(&block)?;
        if given.is_empty() {
            return Some(*def_id);
        }
        let mut props = def.clone();
        for (k, v) in given {
            if !props.contains_key(&k) {
                return None;
            }
            props.insert(k, v);
        }
        self.by_name.get(&canon(&block, &props)).copied()
    }

    pub fn name(&self, id: State) -> Option<&str> {
        self.names.get(id as usize).map(String::as_str).filter(|s| !s.is_empty())
    }

    /// Имя блока без свойств (`minecraft:oak_stairs`).
    pub fn block_name(&self, id: State) -> Option<&str> {
        self.block_of.get(id as usize).and_then(|&b| self.block_names.get(b as usize)).map(String::as_str)
    }

    pub fn count(&self) -> usize {
        self.by_name.len()
    }
}

pub fn canon(name: &str, props: &BTreeMap<String, String>) -> String {
    if props.is_empty() {
        name.to_string()
    } else {
        let inner: Vec<String> = props.iter().map(|(k, v)| format!("{k}={v}")).collect();
        format!("{name}[{}]", inner.join(","))
    }
}

/// `minecraft:x[a=1,b=2]` → ("minecraft:x", {a:1,b:2}); без пространства имён — `minecraft:`.
pub fn split(s: &str) -> Option<(String, BTreeMap<String, String>)> {
    let (n, rest) = match s.find('[') {
        Some(i) => (&s[..i], Some(s[i + 1..].strip_suffix(']')?)),
        None => (s, None),
    };
    let n = if n.contains(':') { n.to_string() } else { format!("minecraft:{n}") };
    let mut props = BTreeMap::new();
    if let Some(r) = rest.filter(|r| !r.is_empty()) {
        for kv in r.split(',') {
            let (k, v) = kv.split_once('=')?;
            props.insert(k.trim().to_string(), v.trim().to_string());
        }
    }
    Some((n, props))
}

#[cfg(test)]
mod tests {
    use super::*;

    const MINI: &str = r#"{
      "minecraft:air": {"states": [{"id": 0, "default": true}]},
      "minecraft:grass_block": {"properties": {"snowy": ["true","false"]},
        "states": [{"id": 8, "properties": {"snowy": "true"}}, {"id": 9, "default": true, "properties": {"snowy": "false"}}]},
      "minecraft:oak_stairs": {"states": [
        {"id": 100, "properties": {"facing": "north", "half": "top", "shape": "straight", "waterlogged": "true"}},
        {"id": 101, "default": true, "properties": {"facing": "north", "half": "bottom", "shape": "straight", "waterlogged": "false"}},
        {"id": 102, "properties": {"facing": "east", "half": "bottom", "shape": "straight", "waterlogged": "false"}}]}
    }"#;

    #[test]
    fn names_and_defaults() {
        let b = Blocks::parse(MINI);
        assert_eq!(b.id("minecraft:grass_block[snowy=false]"), Some(9));
        assert_eq!(b.id("grass_block"), Some(9));
        assert_eq!(b.id("minecraft:oak_stairs[facing=east]"), Some(102));
        assert_eq!(b.id("minecraft:oak_stairs[color=red]"), None);
        assert_eq!(b.name(102), Some("minecraft:oak_stairs[facing=east,half=bottom,shape=straight,waterlogged=false]"));
        assert_eq!(b.block_name(100), Some("minecraft:oak_stairs"));
        // по умолчанию с водой → без воды; с водой — только явно
        let c = Blocks::parse(r#"{"minecraft:sea_pickle": {"states": [
            {"id": 7, "default": true, "properties": {"pickles": "1", "waterlogged": "true"}},
            {"id": 8, "properties": {"pickles": "1", "waterlogged": "false"}}]}}"#);
        assert_eq!(c.id("minecraft:sea_pickle"), Some(8));
        assert_eq!(c.id("minecraft:sea_pickle[pickles=1]"), Some(8));
        assert_eq!(c.id("minecraft:sea_pickle[waterlogged=true]"), Some(7));
    }

    #[test]
    fn real_report_if_present() {
        let p = data_dir().join("blocks.json");
        let Ok(t) = std::fs::read_to_string(&p) else { return };
        let mut b = Blocks::parse(&t);
        assert_eq!(b.count(), 37840);
        b.add_own(OWN);
        assert_eq!(b.count(), 37945); // как у loader26 (C3): 37 840 + 105 наших
        assert_eq!(b.id("honoka:mc189_asteroid_basalt"), Some(37840));
        assert_eq!(b.id("honoka:mc189_hydrant[facing=south]"), Some(37858));
        assert_eq!(b.id("minecraft:bedrock"), Some(88));
        assert_eq!(b.id("minecraft:grass_block"), Some(9));
        // вид 1.8.9 (look189.json): лишайник на полу, а не куб из 6 граней; 4 лепестка; куст с ягодами; точило на полу
        let lichen = "minecraft:glow_lichen[down=true,east=false,north=false,south=false,up=false,waterlogged=false,west=false]";
        assert_eq!(b.name(b.id("minecraft:glow_lichen").unwrap()), Some(lichen));
        assert_eq!(b.name(b.id("minecraft:pink_petals[facing=east]").unwrap()), Some("minecraft:pink_petals[facing=east,flower_amount=4]"));
        assert_eq!(b.name(b.id("minecraft:sweet_berry_bush").unwrap()), Some("minecraft:sweet_berry_bush[age=3]"));
        assert!(b.name(b.id("minecraft:grindstone[facing=west]").unwrap()).unwrap().contains("face=floor"));
        assert!(b.name(b.id("minecraft:sculk_vein").unwrap()).unwrap().contains("down=true,east=false"));
        // явное состояние мира не трогаем
        assert_eq!(b.name(b.id("minecraft:sweet_berry_bush[age=0]").unwrap()), Some("minecraft:sweet_berry_bush[age=0]"));
        // все записи look189.json применимы к 26.x (иначе генератор и отчёт разошлись)
        let look: BTreeMap<String, BTreeMap<String, String>> = serde_json::from_str(LOOK_189).unwrap();
        for (name, kv) in look {
            let full = b.name(b.id(&name).unwrap()).unwrap().to_string();
            for (k, v) in kv {
                assert!(full.contains(&format!("{k}={v}")), "{full}: {k}={v}");
            }
        }
    }
}
