//! Точки навигации (docs/NAV-V2.md §1): солнце, планеты, станции и свои точки админов.
//! Файл navpoints.json рядом с сервером (MC189_NAVPOINTS): массив
//! {"id","title","world","x","y","z","radius","color","kind","info"}; kind: 0 солнце, 1 планета, 2 станция, 4 точка.
//! Нет файла — создаётся из прежних меток v2 (sun, planet0..planet9, hub). Правят операторы: /point (право navpoint).
//! Свои корабли игрока (kind 3) сюда не входят — их добавляет ships.rs динамически.
use crate::SPACE;
use serde_json::{json, Value};
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock};

#[derive(Clone, Debug, PartialEq)]
pub struct NavPoint {
    pub id: String,
    pub title: String,
    pub world: usize,
    pub pos: [f64; 3],
    pub radius: f64,
    pub rgb: u32,
    /// 0 солнце, 1 планета, 2 станция, 4 точка
    pub kind: u8,
    pub info: String,
}

/// Названия планет по типу (порядок KINDS в space.rs).
pub const PLANET_NAMES: [&str; 10] = ["Зелёная", "Пустынная", "Марс", "Ледяная", "Грибная", "Океан", "Вулканическая", "Энд", "Газовый гигант", "Кварцевая"];

/// Цвет по умолчанию для нового вида точки.
pub fn default_rgb(kind: u8) -> u32 {
    match kind {
        0 => 0xFFE07A,
        1 => 0x6A9F3C,
        2 => 0x55FFFF,
        _ => 0xFFFFFF,
    }
}

/// Точки, как были метки в v2: солнце, 10 планет, станция-хаб (если хаб в космосе).
pub fn defaults(hub: (usize, f64, f64, f64)) -> Vec<NavPoint> {
    let mut v = Vec::new();
    let mut planet = 0;
    for b in crate::space::bodies() {
        let pos = [b.x as f64, b.y as f64, b.z as f64];
        if b.kind == 0 {
            v.push(NavPoint {
                id: "sun".into(), title: "Солнце".into(), world: SPACE, pos, radius: b.r as f64, rgb: b.rgb_a, kind: 0,
                info: format!("Звезда системы. Радиус {} км.", b.r),
            });
        } else {
            let n = PLANET_NAMES.get(planet).copied().unwrap_or("Планета");
            v.push(NavPoint {
                id: format!("planet{planet}"), title: n.into(), world: SPACE, pos, radius: b.r as f64, rgb: b.rgb_a, kind: 1,
                info: format!("Планета: {n}. Радиус {} км.", b.r),
            });
            planet += 1;
        }
    }
    if hub.0 == SPACE {
        v.push(NavPoint {
            id: "hub".into(), title: "Станция-хаб".into(), world: SPACE, pos: [hub.1, hub.2, hub.3], radius: 0.0, rgb: 0x55FFFF, kind: 2,
            info: "Станция-хаб: торговля, верфь, обучение.".into(),
        });
    }
    v
}

/// id точки: латиница, цифры, _ — до 32 символов; ship<N> занято метками кораблей.
pub fn valid_id(id: &str) -> bool {
    let ok = !id.is_empty() && id.len() <= 32 && id.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_');
    // срез по байтам — только после проверки, что всё ASCII (иначе кириллица уронила бы обработку)
    let ship = ok && id.len() > 4 && id[..4].eq_ignore_ascii_case("ship") && id[4..].bytes().all(|c| c.is_ascii_digit());
    ok && !ship
}

/// Цвет «RRGGBB» (можно с # или 0x).
pub fn parse_rgb(s: &str) -> Option<u32> {
    let s = s.trim_start_matches('#').trim_start_matches("0x");
    if s.len() != 6 {
        return None;
    }
    u32::from_str_radix(s, 16).ok()
}

fn to_json(p: &NavPoint) -> Value {
    json!({
        "id": p.id, "title": p.title, "world": p.world, "x": p.pos[0], "y": p.pos[1], "z": p.pos[2],
        "radius": p.radius, "color": format!("{:06X}", p.rgb), "kind": p.kind, "info": p.info,
    })
}

fn from_json(v: &Value) -> Option<NavPoint> {
    let id = v["id"].as_str()?.to_string();
    let world = match &v["world"] {
        Value::String(s) if s == "space" => SPACE,
        Value::String(s) if s == "earth" => crate::EARTH,
        w => w.as_u64().unwrap_or(SPACE as u64) as usize,
    };
    let rgb = match &v["color"] {
        Value::String(s) => parse_rgb(s).unwrap_or(0xFFFFFF),
        c => c.as_u64().unwrap_or(0xFFFFFF) as u32 & 0xFFFFFF,
    };
    Some(NavPoint {
        title: v["title"].as_str().unwrap_or(&id).to_string(),
        id,
        world,
        pos: [v["x"].as_f64()?, v["y"].as_f64()?, v["z"].as_f64()?],
        radius: v["radius"].as_f64().unwrap_or(0.0).max(0.0),
        rgb,
        kind: v["kind"].as_u64().unwrap_or(4).min(4) as u8,
        info: v["info"].as_str().unwrap_or("").to_string(),
    })
}

pub struct NavPoints {
    path: Option<PathBuf>,
    pub list: Vec<NavPoint>,
}

impl NavPoints {
    fn load() -> Self {
        if cfg!(test) {
            // в тестах файла нет — только точки по умолчанию
            return NavPoints { path: None, list: defaults((SPACE, crate::world::SPACE_SPAWN.0, crate::world::SPACE_SPAWN.1, crate::world::SPACE_SPAWN.2)) };
        }
        let path = PathBuf::from(std::env::var("MC189_NAVPOINTS").unwrap_or_else(|_| "navpoints.json".into()));
        // точки по умолчанию — только если файла нет; испорченный файл не затираем (точки админов потерялись бы)
        let parsed: Result<Vec<NavPoint>, String> = match std::fs::read(&path) {
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Err(String::new()),
            Err(e) => Err(format!("не прочитать: {e}")),
            Ok(b) => match serde_json::from_slice::<Value>(&b) {
                Err(e) => Err(format!("ошибка JSON: {e}")),
                Ok(v) => match v.as_array() {
                    None => Err("в файле не массив".into()),
                    Some(a) => {
                        let list: Vec<NavPoint> = a.iter().filter_map(from_json).collect();
                        if list.len() < a.len() {
                            println!("точки навигации: пропущено {} записей без координат", a.len() - list.len());
                        }
                        Ok(list)
                    }
                },
            },
        };
        match parsed {
            Ok(list) => {
                println!("точки навигации: {} ({})", list.len(), path.display());
                NavPoints { path: Some(path), list }
            }
            Err(why) if !why.is_empty() => {
                let bad = path.with_extension(format!("bad-{}", std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)));
                let _ = std::fs::copy(&path, &bad);
                println!("ВНИМАНИЕ: точки навигации {} — {why}. Копия: {}. Работаем на точках по умолчанию, файл не трогаем — почини и перезапусти", path.display(), bad.display());
                let h = crate::hub();
                NavPoints { path: None, list: defaults((h.0, h.1, h.2, h.3)) }
            }
            Err(_) => {
                let h = crate::hub();
                let p = NavPoints { path: Some(path), list: defaults((h.0, h.1, h.2, h.3)) };
                p.save();
                println!("точки навигации: создан {} ({} точек)", p.path.as_ref().unwrap().display(), p.list.len());
                p
            }
        }
    }

    /// Атомарная запись файла.
    pub fn save(&self) {
        let Some(path) = &self.path else { return };
        let v = Value::Array(self.list.iter().map(to_json).collect());
        let tmp = path.with_extension("tmp");
        let r = std::fs::write(&tmp, serde_json::to_vec_pretty(&v).unwrap()).and_then(|_| std::fs::rename(&tmp, path));
        if let Err(e) = r {
            println!("ВНИМАНИЕ: точки навигации не сохранены ({}): {e}", path.display());
        }
    }

    pub fn get(&self, id: &str) -> Option<&NavPoint> {
        self.list.iter().find(|p| p.id.eq_ignore_ascii_case(id))
    }

    pub fn get_mut(&mut self, id: &str) -> Option<&mut NavPoint> {
        self.list.iter_mut().find(|p| p.id.eq_ignore_ascii_case(id))
    }
}

/// Все точки (загрузка при первом обращении). Порядок замков: корабли → точки.
pub fn points() -> &'static Mutex<NavPoints> {
    static P: OnceLock<Mutex<NavPoints>> = OnceLock::new();
    P.get_or_init(|| Mutex::new(NavPoints::load()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn defaults_like_v2() {
        let v = defaults((SPACE, 0.5, 65.0, 0.5));
        assert_eq!(v[0].id, "sun");
        assert!(v[0].info.starts_with("Звезда системы. Радиус 6000 км."));
        assert_eq!(v.iter().filter(|p| p.kind == 1).count(), 10);
        assert_eq!(v[1].info, format!("Планета: Зелёная. Радиус {} км.", v[1].radius));
        assert_eq!(v.last().unwrap().id, "hub");
        assert!(!defaults((crate::EARTH, 0.0, 0.0, 0.0)).iter().any(|p| p.id == "hub"));
        // запись → чтение без потерь
        for p in &v {
            assert_eq!(from_json(&to_json(p)).as_ref(), Some(p));
        }
    }

    #[test]
    fn ids_and_colors() {
        assert!(!valid_id("корабль"));
        assert!(!valid_id("ш1"));
        assert!(valid_id("base_1"));
        assert!(!valid_id("ship3"));
        assert!(valid_id("shipyard"));
        assert!(!valid_id("точка"));
        assert!(!valid_id(&"a".repeat(33)));
        assert_eq!(parse_rgb("#FF8000"), Some(0xFF8000));
        assert_eq!(parse_rgb("12345"), None);
    }
}
