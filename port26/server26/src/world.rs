//! Мир server26: кубы 16³, как у `server/src/world.rs`, но блоки — ИМЕНАМИ через палитру куба (docs/PORT-26.md §2).
//! Хранятся только изменённые кубы (`c.X.Y.Z.bin` в папке мира), остальное — генератор (плоский мир SAO).
//!
//! Файл куба: zlib( "HK26" · u16 число имён · [u16 длина · UTF-8 имя]… · 4096 × u16 номер в палитре ), все числа LE;
//! порядок блоков — (y<<8)|(z<<4)|x, как в 1.8.9. Высота мира обычная: кубы cy −4…19 (y −64…319).
//!
//! Перевод карт 1.8.9: `server26 port-world <старый мир> <blocks26.json> <новый мир>` (`port_world`).

use std::{
    collections::HashMap,
    io::{Read, Write},
    path::{Path, PathBuf},
};

use flate2::{Compression, read::ZlibDecoder, write::ZlibEncoder};

use crate::chunk::{HEIGHT, MIN_Y};

pub const MAGIC: &[u8; 4] = b"HK26";
pub const CY_MIN: i32 = MIN_Y >> 4;
pub const CY_MAX: i32 = (MIN_Y + HEIGHT - 1) >> 4;

/// Куб: палитра имён и 4096 номеров в ней.
#[derive(Clone, Debug, PartialEq)]
pub struct Cube {
    pub palette: Vec<String>,
    pub idx: Vec<u16>,
}

impl Cube {
    pub fn encode(&self) -> Vec<u8> {
        let mut raw = Vec::with_capacity(8192 + self.palette.len() * 32);
        raw.extend_from_slice(MAGIC);
        raw.extend_from_slice(&(self.palette.len() as u16).to_le_bytes());
        for n in &self.palette {
            raw.extend_from_slice(&(n.len() as u16).to_le_bytes());
            raw.extend_from_slice(n.as_bytes());
        }
        for i in &self.idx {
            raw.extend_from_slice(&i.to_le_bytes());
        }
        let mut e = ZlibEncoder::new(Vec::new(), Compression::default());
        e.write_all(&raw).unwrap();
        e.finish().unwrap()
    }

    pub fn decode(z: &[u8]) -> Result<Self, String> {
        let mut raw = Vec::new();
        ZlibDecoder::new(z).read_to_end(&mut raw).map_err(|e| e.to_string())?;
        if raw.len() < 6 || &raw[..4] != MAGIC {
            return Err("не куб HK26".into());
        }
        let mut p = 4;
        let u16_at = |raw: &[u8], p: usize| u16::from_le_bytes([raw[p], raw[p + 1]]);
        let n = u16_at(&raw, p) as usize;
        p += 2;
        let mut palette = Vec::with_capacity(n);
        for _ in 0..n {
            let l = u16_at(&raw, p) as usize;
            p += 2;
            palette.push(String::from_utf8(raw.get(p..p + l).ok_or("обрыв имени")?.to_vec()).map_err(|e| e.to_string())?);
            p += l;
        }
        if raw.len() != p + 8192 {
            return Err(format!("куб: {} байт после палитры вместо 8192", raw.len() - p));
        }
        let idx: Vec<u16> = raw[p..].chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
        if idx.iter().any(|&i| i as usize >= n) {
            return Err("номер за пределами палитры".into());
        }
        Ok(Cube { palette, idx })
    }
}

/// Изменённые кубы мира с диска.
pub struct Store {
    pub dir: PathBuf,
    pub cubes: HashMap<(i32, i32, i32), Cube>,
}

impl Store {
    pub fn load(dir: &Path) -> Self {
        let mut cubes = HashMap::new();
        let mut bad = 0;
        for e in std::fs::read_dir(dir).into_iter().flatten().flatten() {
            let name = e.file_name().to_string_lossy().to_string();
            let Some(k) = cube_key(&name) else { continue };
            match std::fs::read(e.path()).map_err(|e| e.to_string()).and_then(|z| Cube::decode(&z)) {
                Ok(c) => {
                    cubes.insert(k, c);
                }
                Err(err) => {
                    bad += 1;
                    eprintln!("мир: {name}: {err}");
                }
            }
        }
        println!("мир {}: кубов {}{}", dir.display(), cubes.len(), if bad > 0 { format!(", битых {bad}") } else { String::new() });
        Store { dir: dir.into(), cubes }
    }
}

/// `c.X.Y.Z.bin` → (X, Y, Z).
pub fn cube_key(name: &str) -> Option<(i32, i32, i32)> {
    let mid = name.strip_prefix("c.")?.strip_suffix(".bin")?;
    let v: Vec<i32> = mid.split('.').map(|s| s.parse().ok()).collect::<Option<_>>()?;
    (v.len() == 3).then(|| (v[0], v[1], v[2]))
}

/// Итог перевода карты.
#[derive(Default, Debug)]
pub struct PortReport {
    pub cubes: usize,
    pub written: usize,
    pub out_of_height: Vec<(i32, i32, i32)>,
    pub unknown: HashMap<String, u64>,
    pub kinds: HashMap<String, u64>,
}

/// Перевод мира 1.8.9 (кубы u16 = id<<4|meta) в мир server26 по таблице «id:meta → имя состояния 26.x».
/// Кубы вне высоты 26.x не теряются молча — они в отчёте. Неизвестный id:meta → воздух + в отчёт.
pub fn port_world(old: &Path, table: &HashMap<String, String>, out: &Path) -> Result<PortReport, String> {
    std::fs::create_dir_all(out).map_err(|e| e.to_string())?;
    // данные мира рядом с кубами — того же формата, переносятся как есть (сундуки, головы, таблички, печи, точка появления)
    for f in ["chests.json", "skulls.json", "signs.json", "furnaces.json", "spawn.json"] {
        // spawn.json у SAO лежит уровнем выше папки кубов (worlds/sao/spawn.json при кубах в worlds/sao/world)
        let src = [old.join(f), old.parent().filter(|_| old.file_name().is_some_and(|n| n == "world")).map(|p| p.join(f)).unwrap_or_default()].into_iter().find(|p| p.is_file());
        if let Some(src) = src.filter(|_| !out.join(f).exists()) {
            std::fs::copy(&src, out.join(f)).map_err(|e| format!("{f}: {e}"))?;
        }
    }
    let mut rep = PortReport::default();
    let mut files: Vec<_> = std::fs::read_dir(old).map_err(|e| e.to_string())?.flatten().collect();
    files.sort_by_key(|e| e.file_name());
    for e in files {
        let name = e.file_name().to_string_lossy().to_string();
        let Some(k) = cube_key(&name) else { continue };
        let z = std::fs::read(e.path()).map_err(|e| e.to_string())?;
        let mut raw = Vec::new();
        ZlibDecoder::new(&z[..]).read_to_end(&mut raw).map_err(|e| format!("{name}: {e}"))?;
        if raw.len() != 8192 {
            return Err(format!("{name}: {} байт вместо 8192 (старый формат столбцов? сначала открыть старым сервером)", raw.len()));
        }
        rep.cubes += 1;
        if !(CY_MIN..=CY_MAX).contains(&k.1) {
            rep.out_of_height.push(k);
            continue;
        }
        let mut palette: Vec<String> = Vec::new();
        let mut map: HashMap<u16, u16> = HashMap::new();
        let mut idx = Vec::with_capacity(4096);
        for c in raw.chunks_exact(2) {
            let v = u16::from_le_bytes([c[0], c[1]]);
            let i = *map.entry(v).or_insert_with(|| {
                let key = format!("{}:{}", v >> 4, v & 15);
                let n = if v == 0 {
                    "minecraft:air".to_string()
                } else {
                    match table.get(&key) {
                        Some(n) => n.clone(),
                        None => {
                            *rep.unknown.entry(key).or_default() += 0;
                            "minecraft:air".to_string()
                        }
                    }
                };
                palette.push(n);
                (palette.len() - 1) as u16
            });
            idx.push(i);
            let n = &palette[i as usize];
            if v != 0 {
                *rep.kinds.entry(n.clone()).or_default() += 1;
                if !table.contains_key(&format!("{}:{}", v >> 4, v & 15)) {
                    *rep.unknown.entry(format!("{}:{}", v >> 4, v & 15)).or_default() += 1;
                }
            }
        }
        let cube = Cube { palette, idx };
        std::fs::write(out.join(&name), cube.encode()).map_err(|e| e.to_string())?;
        rep.written += 1;
    }
    Ok(rep)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cube_roundtrip() {
        let mut idx = vec![0u16; 4096];
        idx[5] = 1;
        let c = Cube { palette: vec!["minecraft:air".into(), "minecraft:oak_stairs[facing=east]".into()], idx };
        assert_eq!(Cube::decode(&c.encode()).unwrap(), c);
        assert!(Cube::decode(b"junk").is_err());
    }

    #[test]
    fn port_small_world() {
        let base = std::env::temp_dir().join(format!("port26-{}", std::process::id()));
        let (old, out) = (base.join("old"), base.join("new"));
        std::fs::create_dir_all(&old).unwrap();
        let mut raw = vec![0u8; 8192];
        raw[0..2].copy_from_slice(&(1u16 << 4).to_le_bytes()); // камень в (0,0,0)
        raw[2..4].copy_from_slice(&(4000u16 << 4).to_le_bytes()); // неизвестный
        let mut e = ZlibEncoder::new(Vec::new(), Compression::default());
        e.write_all(&raw).unwrap();
        let z = e.finish().unwrap();
        std::fs::write(old.join("c.0.0.0.bin"), &z).unwrap();
        std::fs::write(old.join("c.0.37.0.bin"), &z).unwrap(); // выше 319 — в отчёт
        let table = HashMap::from([("1:0".to_string(), "minecraft:stone".to_string())]);
        let rep = port_world(&old, &table, &out).unwrap();
        assert_eq!((rep.cubes, rep.written), (2, 1));
        assert_eq!(rep.out_of_height, vec![(0, 37, 0)]);
        assert_eq!(rep.unknown.get("4000:0"), Some(&1));
        let c = Cube::decode(&std::fs::read(out.join("c.0.0.0.bin")).unwrap()).unwrap();
        assert_eq!(c.palette[c.idx[0] as usize], "minecraft:stone");
        assert_eq!(c.palette[c.idx[1] as usize], "minecraft:air");
        let _ = std::fs::remove_dir_all(&base);
    }
}
