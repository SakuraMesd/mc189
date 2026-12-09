//! Точки навигации (docs/NAV-V2.md §1): солнце, планеты, станции и свои точки админов.
//! Файл navpoints.json рядом с сервером (MC189_NAVPOINTS): массив
//! {"id","title","world","x","y","z","radius","color","kind","info"}; kind: 0 солнце, 1 планета, 2 станция, 4 точка.
//! Нет файла — создаётся: sun, planet0..planet8 (планеты v2), hub. Старые planet0..planet9 переносятся один раз. Правят операторы: /point (право navpoint).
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

/// Цвет по умолчанию для нового вида точки.
pub fn default_rgb(kind: u8) -> u32 {
    match kind {
        0 => 0xFFE07A,
        1 => 0x6A9F3C,
        2 => 0x55FFFF,
        _ => 0xFFFFFF,
    }
}

/// Опасность планеты по рангу (ближе к точке появления — безопаснее).
fn danger(rank: usize) -> &'static str {
    match rank {
        0 | 1 => "низкая",
        2..=4 => "средняя",
        5..=7 => "высокая",
        _ => "очень высокая",
    }
}

/// Дописка к описанию точки планеты (планеты v3: блочной поверхности в космосе нет).
const ENTRY_NOTE: &str = "Вход — кораблём.";

/// Точка планеты v2 (docs/PLANETS-V2.md §4): planet<ранг>, название, тип, ресурсы.
fn planet_point(rank: usize, b: &crate::space::Body) -> NavPoint {
    let t = b.ptype.expect("планета");
    NavPoint {
        id: format!("planet{rank}"), title: b.name.into(), world: SPACE, pos: [b.x as f64, b.y as f64, b.z as f64], radius: b.r as f64,
        rgb: b.rgb_a, kind: 1,
        info: format!("Планета: {}. Радиус {} км. Ресурсы: {}. Опасность: {}. {ENTRY_NOTE}", t.title(), b.r, t.resources(), danger(rank)),
    }
}

/// Точки по умолчанию: солнце, планеты (по рангу), станция-хаб (если хаб в космосе).
/// В режиме sao — пусто: космоса нет, точки ставят операторы (/point; docs/SAO-MODE.md §4).
pub fn defaults(hub: (usize, f64, f64, f64)) -> Vec<NavPoint> {
    defaults_in(crate::mode::get(), hub)
}

pub fn defaults_in(mode: crate::mode::Mode, hub: (usize, f64, f64, f64)) -> Vec<NavPoint> {
    let mut v = Vec::new();
    if mode == crate::mode::Mode::Sao {
        return v;
    }
    for b in crate::space::bodies().iter().filter(|b| b.kind == 0) {
        v.push(NavPoint {
            id: "sun".into(), title: "Солнце".into(), world: SPACE, pos: [b.x as f64, b.y as f64, b.z as f64], radius: b.r as f64, rgb: b.rgb_a, kind: 0,
            info: format!("Звезда системы. Радиус {} км.", b.r),
        });
    }
    for (rank, b) in crate::space::planets().enumerate() {
        v.push(planet_point(rank, b));
    }
    if hub.0 == SPACE {
        v.push(NavPoint {
            id: "hub".into(), title: "Станция-хаб".into(), world: SPACE, pos: [hub.1, hub.2, hub.3], radius: 0.0, rgb: 0x55FFFF, kind: 2,
            info: "Станция-хаб: торговля, верфь, обучение.".into(),
        });
    }
    v
}

/// Перенос точек на планеты v2 (один раз): точки planet0..planet9 с прежними координатами и прежним названием
/// заменяются новыми planet0..planet8 (на месте первой заменённой), лишние старые убираются; точки админов,
/// hub и свои — не трогаются. Повторно не срабатывает: у новых точек другие названия. true — список изменён.
pub fn migrate_planets_v2(list: &mut Vec<NavPoint>) -> bool {
    let old = crate::space::legacy_planets();
    let is_old = |p: &NavPoint| {
        old.iter().enumerate().any(|(i, o)| {
            p.id.eq_ignore_ascii_case(&format!("planet{i}"))
                && p.world == SPACE
                && (p.pos[0] - o.0 as f64).abs() < 1.0
                && (p.pos[1] - o.1 as f64).abs() < 1.0
                && (p.pos[2] - o.2 as f64).abs() < 1.0
                && p.title == crate::space::LEGACY_NAMES[i]
        })
    };
    let Some(at) = list.iter().position(is_old) else { return false };
    let before = list.len();
    list.retain(|p| !is_old(p));
    let removed = before - list.len();
    let mut add = Vec::new();
    for (rank, b) in crate::space::planets().enumerate() {
        let p = planet_point(rank, b);
        if list.iter().any(|q| q.id.eq_ignore_ascii_case(&p.id)) {
            println!("точки навигации: {} занята своей точкой — планета {} без точки", p.id, b.name);
            continue;
        }
        add.push(p);
    }
    let at = at.min(list.len());
    let added = add.len();
    list.splice(at..at, add);
    println!("точки навигации: планеты v2 — убрано старых {removed}, добавлено {added}");
    true
}

/// Планеты v3 (один раз): в описание точек planetN (место — на теле planetN, описание «Планета: …») дописать «Вход — кораблём.».
/// Повторно не срабатывает (уже дописано). Описания, которые админ переписал не с «Планета:», не трогаются. true — изменено.
pub fn migrate_planets_v3(list: &mut [NavPoint]) -> bool {
    let mut changed = false;
    for (rank, b) in crate::space::planets().enumerate() {
        let id = format!("planet{rank}");
        let Some(p) = list.iter_mut().find(|p| p.id.eq_ignore_ascii_case(&id)) else { continue };
        let here = p.world == SPACE && (p.pos[0] - b.x as f64).abs() < 1.0 && (p.pos[1] - b.y as f64).abs() < 1.0 && (p.pos[2] - b.z as f64).abs() < 1.0;
        if here && p.info.starts_with("Планета:") && !p.info.contains(ENTRY_NOTE) {
            p.info = format!("{} {ENTRY_NOTE}", p.info.trim_end());
            changed = true;
        }
    }
    if changed {
        println!("точки навигации: планеты v3 — в описание точек планет дописано «{ENTRY_NOTE}»");
    }
    changed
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
            Ok(mut list) => {
                println!("точки навигации: {} ({})", list.len(), path.display());
                // переносы планет — только космосу (в sao планет нет, чужие точки не трогаем)
                let space = !crate::mode::sao();
                let migrated = space && migrate_planets_v2(&mut list);
                let migrated = (space && migrate_planets_v3(&mut list)) || migrated;
                let p = NavPoints { path: Some(path), list };
                if migrated {
                    p.save();
                }
                p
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
        assert_eq!(v.iter().filter(|p| p.kind == 1).count(), 9);
        assert_eq!(v[1].id, "planet0");
        assert_eq!(v[1].title, "Гея");
        assert!(v[1].info.starts_with(&format!("Планета: живая. Радиус {} км. Ресурсы: ", v[1].radius)), "{}", v[1].info);
        assert_eq!(v[9].title, "Нексус");
        assert_eq!(v.last().unwrap().id, "hub");
        assert!(!defaults((crate::EARTH, 0.0, 0.0, 0.0)).iter().any(|p| p.id == "hub"));
        // запись → чтение без потерь
        for p in &v {
            assert_eq!(from_json(&to_json(p)).as_ref(), Some(p));
        }
    }

    /// Прежние точки (как создавались до планет v2) + свои точки админов.
    fn legacy_list() -> Vec<NavPoint> {
        let mut v = vec![NavPoint { id: "sun".into(), title: "Солнце".into(), world: SPACE, pos: [0.0, 8000.0, 45000.0], radius: 6000.0, rgb: 0xFFE07A, kind: 0, info: "Звезда".into() }];
        for (i, o) in crate::space::legacy_planets().iter().enumerate() {
            let n = crate::space::LEGACY_NAMES[i];
            v.push(NavPoint { id: format!("planet{i}"), title: n.into(), world: SPACE, pos: [o.0 as f64, o.1 as f64, o.2 as f64], radius: o.3 as f64, rgb: 0x6A9F3C, kind: 1, info: format!("Планета: {n}. Радиус {} км.", o.3) });
        }
        v.push(NavPoint { id: "hub".into(), title: "Станция-хаб".into(), world: SPACE, pos: [0.5, 65.0, 0.5], radius: 0.0, rgb: 0x55FFFF, kind: 2, info: String::new() });
        v.push(NavPoint { id: "base".into(), title: "Моя база".into(), world: SPACE, pos: [10.0, 70.0, 10.0], radius: 0.0, rgb: 0xFFFFFF, kind: 4, info: String::new() });
        v
    }

    #[test]
    fn migrate_v2() {
        let mut v = legacy_list();
        assert!(migrate_planets_v2(&mut v));
        let planets: Vec<&NavPoint> = v.iter().filter(|p| p.kind == 1).collect();
        assert_eq!(planets.len(), 9);
        assert_eq!(v[1].id, "planet0");
        assert_eq!(v[1].title, "Гея");
        assert!(!v.iter().any(|p| p.id == "planet9"));
        for (rank, b) in crate::space::planets().enumerate() {
            let p = v.iter().find(|p| p.id == format!("planet{rank}")).unwrap();
            assert_eq!((p.title.as_str(), p.pos, p.radius), (b.name, [b.x as f64, b.y as f64, b.z as f64], b.r as f64));
            assert!(p.info.starts_with(&format!("Планета: {}. Радиус {} км.", b.ptype.unwrap().title(), b.r)));
        }
        assert!(v.iter().any(|p| p.id == "hub") && v.iter().any(|p| p.id == "base" && p.title == "Моя база") && v[0].id == "sun");
        assert_eq!(v.len(), 1 + 9 + 2);
        // второй раз — ничего
        let again = v.clone();
        assert!(!migrate_planets_v2(&mut v));
        assert_eq!(v, again);
        // точка, которую админ переименовал (planet3), не трогается, и новая planet3 не добавляется
        let mut v = legacy_list();
        v[4].title = "Колония".into();
        assert!(migrate_planets_v2(&mut v));
        assert!(v.iter().any(|p| p.id == "planet3" && p.title == "Колония"));
        assert_eq!(v.iter().filter(|p| p.id == "planet3").count(), 1);
        assert_eq!(v.iter().filter(|p| p.kind == 1).count(), 9); // 8 новых + переименованная
    }

    #[test]
    fn migrate_v3_adds_entry_note_once() {
        let mut v = legacy_list();
        migrate_planets_v2(&mut v);
        // v2-точки уже с «Вход — кораблём.» (новые из planet_point): убираем, как было до v3
        for p in v.iter_mut().filter(|p| p.kind == 1) {
            p.info = p.info.replace(" Вход — кораблём.", "");
        }
        v[2].info = "Моё описание".into(); // переписанное админом — не трогаем
        assert!(migrate_planets_v3(&mut v));
        assert!(v[1].info.ends_with("Вход — кораблём.") && v[1].info.starts_with("Планета:"));
        assert_eq!(v[2].info, "Моё описание");
        let again = v.clone();
        assert!(!migrate_planets_v3(&mut v));
        assert_eq!(v, again);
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

    #[test]
    fn sao_defaults_empty() {
        assert!(defaults_in(crate::mode::Mode::Sao, (0, 0.5, 4.0, 0.5)).is_empty());
        assert!(!defaults_in(crate::mode::Mode::Space, (SPACE, 0.5, 65.0, 0.5)).is_empty());
    }
}
