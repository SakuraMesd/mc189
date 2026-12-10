//! Вшивает в Cadance.exe собранные CadanceApp.exe и WebView2Loader.dll (сжатые) и иконку-логотип.
//! Сначала `cargo build --release -p cadance-launcher`, потом `cargo build --release -p cadance-stub`.
use std::io::Write;
use std::path::PathBuf;

fn main() {
    let manifest = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap());
    let dir = std::env::var("CADANCE_APP_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|_| manifest.join("../../target/release"));
    let out = PathBuf::from(std::env::var("OUT_DIR").unwrap());
    let mut hash: u64 = 0xcbf29ce484222325;
    for (src, dst) in [("CadanceApp.exe", "app.z"), ("WebView2Loader.dll", "wv2.z")] {
        let p = dir.join(src);
        println!("cargo:rerun-if-changed={}", p.display());
        let data = std::fs::read(&p).unwrap_or_else(|e| {
            panic!("нет {} ({e}): сначала cargo build --release -p cadance-launcher", p.display())
        });
        for b in &data {
            hash = (hash ^ *b as u64).wrapping_mul(0x100000001b3);
        }
        let mut z = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::best());
        z.write_all(&data).unwrap();
        std::fs::write(out.join(dst), z.finish().unwrap()).unwrap();
    }
    println!("cargo:rustc-env=CADANCE_HASH={hash:016x}");
    println!("cargo:rustc-env=CADANCE_BUILD={}", std::env::var("CADANCE_BUILD").unwrap_or_else(|_| "0".into()));
    println!("cargo:rerun-if-env-changed=CADANCE_BUILD");
    println!("cargo:rerun-if-changed=cadance.rc");
    println!("cargo:rerun-if-changed=../icons/icon.ico");
    println!("cargo:rerun-if-env-changed=CADANCE_APP_DIR");
    embed_resource::compile("cadance.rc", embed_resource::NONE).manifest_optional().unwrap();
}
