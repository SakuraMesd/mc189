//! Профиль игрока — ТОТ ЖЕ файл, что у сервера 1.8.9 (`players/<ник>.json`, server/src/accounts.rs load/save_profile):
//! мир, место, поворот, режим игры, инвентарь (номерами 1.8.9), здоровье, кредиты, навыки… При переезде профили просто
//! копируются. server26 меняет только то, что знает (место, мир, режим, инвентарь); прочие поля сохраняет как были.
//! Папка — $MC26_PLAYERS, иначе `players` рядом с сервером. Общая с 1.8.9: MC26_PLAYERS = папка players сервера 1.8.9
//! (server26/README.md); запись — под замком и только своих полей, чужие (кредиты, навыки) берутся с диска.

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
    /// Запись: под замком `<ник>.json.lock` перечитать файл с диска (его мог поменять сервер 1.8.9 — кредиты, навыки,
    /// посещённое) и заменить в нём только свои поля (OWN); дальше — во временный файл этого процесса и переименование
    /// (оборванная запись не оставит половину профиля, два процесса не пишут в один временный файл).
    pub fn save(&mut self, name: &str) {
        let p = path(name);
        let _ = std::fs::create_dir_all(dir());
        let _lock = Lock::take(&p);
        if let Some(Value::Object(mut disk)) = std::fs::read_to_string(&p).ok().and_then(|t| serde_json::from_str(&t).ok()) {
            for k in OWN {
                if let Some(v) = self.raw.get(k) {
                    disk.insert(k.into(), v.clone());
                }
            }
            self.raw = Value::Object(disk);
        }
        let tmp = p.with_extension(format!("json.tmp-{}", std::process::id()));
        if std::fs::write(&tmp, serde_json::to_vec_pretty(&self.raw).unwrap_or_default()).is_ok() && std::fs::rename(&tmp, &p).is_err() {
            let _ = std::fs::remove_file(&tmp);
        }
    }
}

/// Поля профиля, которыми владеет server26; остальные при записи берутся из файла на диске.
const OWN: [&str; 9] = ["world", "x", "y", "z", "yaw", "pitch", "gamemode", "health", "inventory"];

/// Замок записи профиля между процессами (server26 и другие экземпляры): файл `.lock`, создаётся только если его нет.
/// Брошенный (старше 10 с — процесс упал) снимается; не дождались за 2 с — пишем без замка (сохранить важнее).
struct Lock(Option<PathBuf>);

impl Lock {
    fn take(p: &std::path::Path) -> Lock {
        let l = p.with_extension("json.lock");
        for _ in 0..50 {
            if std::fs::OpenOptions::new().write(true).create_new(true).open(&l).is_ok() {
                return Lock(Some(l));
            }
            let old = std::fs::metadata(&l).and_then(|m| m.modified()).ok().and_then(|t| t.elapsed().ok());
            if old.is_some_and(|d| d.as_secs() >= 10) {
                let _ = std::fs::remove_file(&l);
                continue;
            }
            std::thread::sleep(std::time::Duration::from_millis(40));
        }
        Lock(None)
    }
}

impl Drop for Lock {
    fn drop(&mut self) {
        if let Some(l) = &self.0 {
            let _ = std::fs::remove_file(l);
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

    /// Общая папка с 1.8.9: пока игрок на 26, другой процесс поменял кредиты в файле — запись 26 их не затирает;
    /// два процесса пишут один профиль одновременно — файл всегда целый JSON, свои поля каждого на месте.
    #[test]
    fn save_keeps_other_writers_fields() {
        let d = std::env::temp_dir().join(format!("profile26-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        // SAFETY: другие тесты MC26_PLAYERS не читают
        unsafe { std::env::set_var("MC26_PLAYERS", &d) };
        let mut p = Profile::new("BotK");
        p.set_place(0, 1.0, 9.0, 2.0, 0.0, 0.0);
        p.save("BotK");
        // «сервер 1.8.9» начислил кредиты в файл
        let mut v: Value = serde_json::from_str(&std::fs::read_to_string(path("BotK")).unwrap()).unwrap();
        v["credits"] = json!(150);
        v["skills"] = json!({"mining": 3});
        std::fs::write(path("BotK"), v.to_string()).unwrap();
        p.set_place(0, 5.0, 9.0, 5.0, 0.0, 0.0);
        p.set_inventory(&[(45, 1, 5, 0)]);
        p.save("BotK");
        let q = Profile::load("BotK").unwrap();
        assert_eq!(q.raw["credits"], 150);
        assert_eq!(q.raw["skills"]["mining"], 3);
        assert_eq!(q.place().unwrap().1, 5.0);
        assert_eq!(q.inventory(), vec![(45, 1, 5, 0)]);
        assert_eq!(p.raw["credits"], 150); // и в памяти — свежие
        // одновременная запись из потоков: каждый раз целый JSON, замок снят
        let hs: Vec<_> = (0..8)
            .map(|i| {
                std::thread::spawn(move || {
                    let mut p = Profile::load("BotK").unwrap();
                    p.set_gamemode(i % 3);
                    p.save("BotK");
                })
            })
            .collect();
        hs.into_iter().for_each(|h| h.join().unwrap());
        let q = Profile::load("BotK").unwrap();
        assert_eq!(q.raw["credits"], 150);
        assert!(!path("BotK").with_extension("json.lock").exists());
        let _ = std::fs::remove_dir_all(&d);
    }
}
