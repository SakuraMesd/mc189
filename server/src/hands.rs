//! Положение предметов в руке, слоте и на земле (docs/ITEMS-V1.md §13): игрок с правом item.admin настраивает его
//! в окне клиента (/hand), сервер хранит в items/poses.json и шлёт всем — MC189|Hands.
use crate::proto::Buf;
use serde_json::{json, Map, Value};
use std::path::PathBuf;
use std::sync::Mutex;

/// Виды: в руке у всех, в руке у себя, на голове, в слоте, на земле, в рамке.
const SLOTS: [&str; 6] = ["third", "first", "head", "gui", "ground", "fixed"];
const MAX_ITEMS: usize = 1000;

static POSES: Mutex<Option<Map<String, Value>>> = Mutex::new(None);

fn path() -> PathBuf {
    crate::items::dir().join("poses.json")
}

/// Файл с диска; нет файла — пусто. Err — есть, но не читается (тогда не затирать).
fn read() -> Result<Map<String, Value>, String> {
    let b = match std::fs::read(path()) {
        Ok(b) => b,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(Map::new()),
        Err(e) => return Err(e.to_string()),
    };
    let m: Map<String, Value> = serde_json::from_slice(&b).map_err(|e| format!("poses.json: {e}"))?;
    Ok(m.into_iter()
        .filter_map(|(k, v)| clean(&v).filter(|v| valid(&k) && v.as_object().is_some_and(|o| !o.is_empty())).map(|v| (k, v)))
        .take(MAX_ITEMS)
        .collect())
}

/// Имя модели предмета у клиента: «minecraft:diamond_sword#inventory».
fn valid(k: &str) -> bool {
    !k.is_empty() && k.len() <= 128 && k.bytes().all(|b| b.is_ascii_alphanumeric() || b"_:./#=,-".contains(&b))
}

/// Настройка одного предмета: {вид: [поворот x y z (градусы), сдвиг x y z (точки, 16 на блок), размер x y z]} — в
/// разумных пределах. None — не то.
fn clean(v: &Value) -> Option<Value> {
    let mut out = Map::new();
    for (k, a) in v.as_object()? {
        let a = a.as_array().filter(|a| a.len() == 9)?;
        if !SLOTS.contains(&k.as_str()) {
            return None;
        }
        let mut n = Vec::new();
        for (i, x) in a.iter().enumerate() {
            let x = x.as_f64().filter(|x| x.is_finite())?;
            let x = match i {
                0..=2 => x % 360.0,
                3..=5 => x.clamp(-80.0, 80.0),
                _ => x.clamp(0.01, 8.0),
            };
            n.push(json!((x * 1000.0).round() / 1000.0));
        }
        out.insert(k.clone(), Value::Array(n));
    }
    Some(Value::Object(out))
}

fn message(m: &Map<String, Value>) -> Vec<u8> {
    Buf::packet(0x3F).string("MC189|Hands").bytes(Value::Object(m.clone()).to_string().as_bytes()).take()
}

/// Все настройки — клиенту при входе.
pub fn current() -> Vec<u8> {
    message(POSES.lock().unwrap().get_or_insert_with(|| read().unwrap_or_default()))
}

fn broadcast(sh: &crate::Shared, pkt: &[u8]) {
    for p in sh.players.lock().unwrap().values().filter(|p| p.items) {
        crate::send(&p.tx, pkt.to_vec());
    }
}

/// Файл на диске изменился (настроили на другом сервере) — перечитать и разослать.
pub fn refresh(sh: &crate::Shared) {
    let now = match read() {
        Ok(m) => m,
        Err(e) => return println!("положение предметов: {e}"),
    };
    let pkt = {
        let mut g = POSES.lock().unwrap();
        if g.as_ref() == Some(&now) {
            return;
        }
        let pkt = message(&now);
        *g = Some(now);
        pkt
    };
    broadcast(sh, &pkt);
}

/// Правка: {"loc": модель, "pose": {…}} — пустая настройка возвращает положение самой модели.
fn apply(m: &mut Map<String, Value>, d: &[u8]) -> Result<String, &'static str> {
    if d.len() > 4000 {
        return Err("слишком длинно");
    }
    let v: Value = serde_json::from_slice(d).map_err(|_| "не разобрать")?;
    let loc = v["loc"].as_str().filter(|l| valid(l)).ok_or("нет предмета")?.to_string();
    let pose = clean(&v["pose"]).ok_or("неверные числа")?;
    if pose.as_object().is_some_and(|o| o.is_empty()) {
        m.remove(&loc);
    } else if m.len() >= MAX_ITEMS && !m.contains_key(&loc) {
        return Err("настроено слишком много предметов");
    } else {
        m.insert(loc.clone(), pose);
    }
    Ok(loc)
}

/// Применить правку и записать на диск. Ответ — (модель, сообщение всем).
fn save(d: &[u8]) -> Result<(String, Vec<u8>), String> {
    let mut g = POSES.lock().unwrap();
    // свежее с диска: рядом могли настроить на другом сервере
    let mut m = read()?;
    let loc = apply(&mut m, d)?;
    let dir = crate::items::dir();
    let tmp = dir.join("poses.json.tmp");
    std::fs::create_dir_all(&dir)
        .and_then(|_| std::fs::write(&tmp, serde_json::to_vec_pretty(&m).unwrap_or_default()))
        .and_then(|_| std::fs::rename(&tmp, path()))
        .map_err(|e| format!("не записано: {e}"))?;
    let pkt = message(&m);
    *g = Some(m);
    Ok((loc, pkt))
}

impl crate::Conn {
    /// /hand — открыть окно настройки у игрока.
    pub fn hand_open(&self) {
        self.send(Buf::packet(0x3F).string("MC189|HandEd").take());
    }

    /// MC189|HandC — сохранить положение предмета для всех.
    pub fn on_hand(&mut self, d: &[u8]) {
        if !self.can("item.admin") {
            return self.msg("§cНет права item.admin");
        }
        match save(d) {
            Ok((loc, pkt)) => {
                println!("{}: положение предмета {loc}", self.name);
                broadcast(&self.sh, &pkt);
                let t = json!({"kind": "good", "title": "Сохранено", "text": "Положение предмета изменено для всех."}).to_string();
                self.send(Buf::packet(0x3F).string("MC189|Toast").bytes(t.as_bytes()).take());
            }
            Err(e) => self.msg(&format!("§cПоложение предмета не сохранено: {e}")),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn edit_and_clean() {
        let mut m = Map::new();
        let d = br#"{"loc":"minecraft:mc189_item_5300#inventory","pose":{"first":[0,370,0,1,-200,3,1,0,99]}}"#;
        apply(&mut m, d).unwrap();
        assert_eq!(m["minecraft:mc189_item_5300#inventory"]["first"], json!([0.0, 10.0, 0.0, 1.0, -80.0, 3.0, 1.0, 0.01, 8.0]));
        for bad in [
            &br#"{"loc":"a b","pose":{}}"#[..],
            br#"{"loc":"a","pose":{"x":[0,0,0,0,0,0,1,1,1]}}"#,
            br#"{"loc":"a","pose":{"gui":[1]}}"#,
            br#"{"loc":"a","pose":{"gui":[0,0,0,0,0,0,1,1,"x"]}}"#,
            b"x",
        ] {
            assert!(apply(&mut m, bad).is_err());
        }
        assert_eq!(m.len(), 1);
        apply(&mut m, br#"{"loc":"minecraft:mc189_item_5300#inventory","pose":{}}"#).unwrap();
        assert!(m.is_empty());
    }
}
