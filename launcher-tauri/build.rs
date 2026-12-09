//! Вшивает OptiFine в Cadance (разрешение автора OptiFine получено юзером по почте 9 дек 2026).
//! Файла в git нет: положить OptiFine_1.8.9_HD_U_M5.jar в launcher-tauri/optifine/ (папка в .gitignore)
//! или указать путь в CADANCE_OPTIFINE. Нет файла — сборка без OptiFine (как раньше: игрок качает сам).
use std::path::PathBuf;

const OF_SHA1: &str = "d362d58a28f5373b141b9e426e8e160638bfafcd"; // OptiFine_1.8.9_HD_U_M5.jar с optifine.net

fn main() {
    let manifest = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap());
    let src = std::env::var("CADANCE_OPTIFINE")
        .map(PathBuf::from)
        .unwrap_or_else(|_| manifest.join("optifine/OptiFine_1.8.9_HD_U_M5.jar"));
    println!("cargo:rerun-if-changed={}", src.display());
    println!("cargo:rerun-if-env-changed=CADANCE_OPTIFINE");
    let out = PathBuf::from(std::env::var("OUT_DIR").unwrap()).join("optifine.jar");
    let data = match std::fs::read(&src) {
        Ok(d) => {
            let sha = sha1_smol::Sha1::from(&d).digest().to_string();
            assert!(sha == OF_SHA1, "{}: sha1 {sha}, ждали {OF_SHA1} (OptiFine_1.8.9_HD_U_M5.jar)", src.display());
            d
        }
        Err(_) => {
            println!("cargo:warning=OptiFine не вшит: нет {}", src.display());
            Vec::new()
        }
    };
    std::fs::write(out, data).unwrap();
    tauri_build::build()
}
