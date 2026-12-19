//! Сборка: вшить server/items (items.json и models/*.bbmodel — общие с сервером 1.8.9) в server26 — свои предметы
//! 5000–5999 (src/items.rs, docs/ITEMS-V1.md §2). Папки может не быть — тогда только items/ на томе (MC26_ITEMS).
use std::path::Path;

fn walk(dir: &Path, rel: &str, out: &mut Vec<(String, String)>) {
    let Ok(rd) = std::fs::read_dir(dir) else { return };
    let mut es: Vec<_> = rd.flatten().collect();
    es.sort_by_key(|e| e.file_name());
    for e in es {
        let name = e.file_name().to_string_lossy().to_string();
        let r = if rel.is_empty() { name.clone() } else { format!("{rel}/{name}") };
        let p = e.path();
        if p.is_dir() {
            walk(&p, &r, out);
        } else if name.ends_with(".json") || name.ends_with(".bbmodel") || name.ends_with(".png") {
            out.push((r, p.to_string_lossy().replace('\\', "/")));
        }
    }
}

fn main() {
    let dir = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../server/items");
    println!("cargo:rerun-if-changed=build.rs");
    println!("cargo:rerun-if-changed={}", dir.display());
    let mut files = Vec::new();
    walk(&dir, "", &mut files);
    let mut s = String::from("/// Встроенные файлы server/items: (путь от папки, содержимое).\npub static EMBEDDED: &[(&str, &[u8])] = &[\n");
    for (rel, abs) in &files {
        s += &format!("    ({rel:?}, include_bytes!({abs:?})),\n");
    }
    s += "];\n";
    let out = Path::new(&std::env::var("OUT_DIR").unwrap()).join("items_embedded.rs");
    std::fs::write(out, s).unwrap();
}
