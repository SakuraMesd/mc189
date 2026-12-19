//! Вшивает в Cadance26.exe собранный лаунчер (как CadanceApp26.exe) и запасной загрузчик loader26.jar с lib/*.jar — одним
//! сжатым пакетом — и значок-логотип. Сначала собрать loader26 (build.ps1) и launcher26 (cargo build --release).
//! CADANCE_APP — путь к Cadance26.exe лаунчера (иначе ../target/release/Cadance26.exe), CADANCE26_LOADER — к loader26.jar
//! (иначе ../../loader26/dist/loader26.jar; lib/ — рядом с ним).
use std::io::Write;
use std::path::{Path, PathBuf};

fn read(p: &Path) -> Vec<u8> {
    println!("cargo:rerun-if-changed={}", p.display());
    std::fs::read(p).unwrap_or_else(|e| panic!("нет {} ({e}): сначала собрать launcher26 и loader26", p.display()))
}

fn main() {
    let manifest = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap());
    let app = std::env::var("CADANCE_APP").map(PathBuf::from).unwrap_or_else(|_| manifest.join("../target/release/Cadance26.exe"));
    let loader = std::env::var("CADANCE26_LOADER")
        .map(PathBuf::from)
        .unwrap_or_else(|_| manifest.join("../../loader26/dist/loader26.jar"));
    // (имя в папке, байты): лаунчер, загрузчик, его библиотеки
    let mut files = vec![("CadanceApp26.exe".to_string(), read(&app)), ("loader26.jar".to_string(), read(&loader))];
    let lib = loader.parent().unwrap().join("lib");
    let mut libs: Vec<PathBuf> = std::fs::read_dir(&lib)
        .unwrap_or_else(|e| panic!("нет {} ({e})", lib.display()))
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.extension().is_some_and(|x| x == "jar"))
        .collect();
    libs.sort();
    for p in libs {
        files.push((format!("lib/{}", p.file_name().unwrap().to_string_lossy()), read(&p)));
    }
    // пакет: [длина имени u16][имя][длина u64][байты]…, сжат zlib; хэш (FNV-1a) — имя папки распаковки
    let mut raw = Vec::new();
    let mut hash: u64 = 0xcbf29ce484222325;
    for (name, data) in &files {
        raw.extend((name.len() as u16).to_le_bytes());
        raw.extend(name.as_bytes());
        raw.extend((data.len() as u64).to_le_bytes());
        raw.extend(data);
    }
    for b in &raw {
        hash = (hash ^ *b as u64).wrapping_mul(0x100000001b3);
    }
    let mut z = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::best());
    z.write_all(&raw).unwrap();
    let out = PathBuf::from(std::env::var("OUT_DIR").unwrap());
    std::fs::write(out.join("pack.z"), z.finish().unwrap()).unwrap();
    println!("cargo:rustc-env=CADANCE_HASH={hash:016x}");
    println!("cargo:rustc-env=CADANCE_BUILD={}", std::env::var("CADANCE_BUILD").unwrap_or_else(|_| "0".into()));
    for v in ["CADANCE_BUILD", "CADANCE_APP", "CADANCE26_LOADER"] {
        println!("cargo:rerun-if-env-changed={v}");
    }
    println!("cargo:rerun-if-changed={}", lib.display());
    println!("cargo:rerun-if-changed=cadance26.rc");
    println!("cargo:rerun-if-changed=../icons/icon.ico");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows") {
        embed_resource::compile("cadance26.rc", embed_resource::NONE).manifest_optional().unwrap();
    }
}
