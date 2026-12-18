//! Профиль игрока — ТОТ ЖЕ файл, что у сервера 1.8.9 (`players/<ник>.json`, server/src/accounts.rs load/save_profile):
//! мир, место, поворот, режим игры, инвентарь (номерами 1.8.9), здоровье, кредиты, навыки… При переезде профили просто
//! копируются. server26 меняет только то, что знает (место, мир, режим, инвентарь); прочие поля сохраняет как были.
//! Папка — $MC26_PLAYERS, иначе `players` рядом с сервером.

use std::path::PathBuf;

use serde_json::{Value, json};

pub fn dir() -> PathBuf {
    std::env::var("MC26_PLAYERS").unwrap_or_else(|_| "players".into()).into()
}

fn path(name: &str) -> PathBuf {
    dir().join(format!("{}.json", name.to_ascii_lowercase()))
}

pub struct Profile {
    pub raw: Value,
}

impl Profile {
    pub fn load(name: &str) -> Option<Profile> {
        let v: Value = serde_json::from_str(&std::fs::read_to_string(path(name)).ok()?).ok()?;
        v.is_object().then_some(Profile { raw: v })
    }
    pub fn new(name: &str) -> Profile {
        Profile { raw: json!({ "name": name, "world": 0, "gamemode": 0, "health": 20.0, "credits": 0, "inventory": [], "skills": {}, "visited": [] }) }
    }
    pub fn place(&self) -> Option<(u32, f64, f64, f64, f32, f32)> {
        let r = &self.raw;
        Some((r["world"].as_u64()? as u32, r["x"].as_f64()?, r["y"].as_f64()?, r["z"].as_f64()?, r["yaw"].as_f64().unwrap_or(0.0) as f32, r["pitch"].as_f64().unwrap_or(0.0) as f32))
    }
    pub fn gamemode(&self) -> u8 {
        self.raw["gamemode"].as_u64().unwrap_or(0).min(3) as u8
    }
    /// Инвентарь 1.8.9: [[ячейка, id, количество, урон, x], …].
    pub fn inventory(&self) -> Vec<(usize, i16, u8, i16)> {
        self.raw["inventory"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|e| Some((e[0].as_u64()? as usize, e[1].as_i64()? as i16, e[2].as_u64()? as u8, e[3].as_i64().unwrap_or(0) as i16)))
            .collect()
    }
    pub fn set_place(&mut self, wid: u32, x: f64, y: f64, z: f64, yaw: f32, pitch: f32) {
        let r = self.raw.as_object_mut().unwrap();
        r.insert("world".into(), json!(wid));
        r.insert("x".into(), json!(x));
        r.insert("y".into(), json!(y));
        r.insert("z".into(), json!(z));
        r.insert("yaw".into(), json!(yaw));
        r.insert("pitch".into(), json!(pitch));
    }
    pub fn set_gamemode(&mut self, g: u8) {
        self.raw.as_object_mut().unwrap().insert("gamemode".into(), json!(g));
    }
    pub fn set_inventory(&mut self, items: &[(usize, i16, u8, i16)]) {
        let a: Vec<Value> = items.iter().map(|(s, id, c, d)| json!([s, id, c, d, "0"])).collect();
        self.raw.as_object_mut().unwrap().insert("inventory".into(), Value::Array(a));
    }
    /// Запись целиком: во временный файл и переименование (оборванная запись не оставит половину профиля).
    pub fn save(&self, name: &str) {
        let p = path(name);
        let _ = std::fs::create_dir_all(dir());
        let tmp = p.with_extension("tmp");
        if std::fs::write(&tmp, serde_json::to_vec_pretty(&self.raw).unwrap_or_default()).is_ok() {
            let _ = std::fs::rename(&tmp, &p);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_unknown_fields() {
        let mut p = Profile { raw: json!({"name": "oculus", "world": 0, "x": 1.0, "y": 9.0, "z": 2.0, "yaw": 180.0, "pitch": 0.0, "gamemode": 1, "credits": 77, "skills": {"mining": 5}, "inventory": [[36, 345, 1, 0, "5498696346843492821"]]}) };
        assert_eq!(p.place(), Some((0, 1.0, 9.0, 2.0, 180.0, 0.0)));
        assert_eq!(p.gamemode(), 1);
        assert_eq!(p.inventory(), vec![(36, 345, 1, 0)]);
        p.set_place(12, 5.0, 6.0, 7.0, 0.0, 0.0);
        assert_eq!(p.raw["credits"], 77);
        assert_eq!(p.raw["skills"]["mining"], 5);
        assert_eq!(p.place().unwrap().0, 12);
    }
}
