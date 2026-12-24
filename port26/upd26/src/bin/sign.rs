//! upd26-sign — подпись выпусков Cadance 26 (как tools/cadance-sign 1.8.9) и проверка папки выпуска тем же crate.
//!   keygen <закрытый.key>                — новый ключ (32 байта в hex; файл не перезаписывается), открытый — в stdout
//!   pub <закрытый.key>                   — открытый ключ
//!   sign <закрытый.key> <файл>           — подпись файла (64 байта в hex) в stdout
//!   verify <открытый hex> <файл> <подпись hex> — код выхода 0 — верно
//!   check <открытый hex> <папка>         — папка выпуска (publish_client26.py --dry): подпись списка, sha256 и размер файлов
//!   fetch <открытый hex> <адрес> <данные> — как лаунчер: список с адреса, все файлы и папка загрузчика в <данные>/upd26
use ed25519_dalek::{Signer, SigningKey};
use sha2::{Digest, Sha256};
use upd26::{hex, unhex, verify_with, Upd};

fn key(path: &str) -> SigningKey {
    let b = unhex(&std::fs::read_to_string(path).expect("нет файла ключа")).expect("ключ — hex");
    SigningKey::from_bytes(&b.try_into().expect("ключ — 32 байта"))
}

fn pubkey(s: &str) -> [u8; 32] {
    unhex(s).and_then(|b| b.try_into().ok()).expect("открытый ключ — 32 байта hex")
}

fn die(msg: String) -> ! {
    eprintln!("{msg}");
    std::process::exit(1)
}

fn main() {
    let a: Vec<String> = std::env::args().collect();
    let arg = |i: usize| a.get(i).cloned().unwrap_or_else(|| die("не хватает аргументов".into()));
    match a.get(1).map(String::as_str) {
        Some("keygen") => {
            let p = arg(2);
            if std::path::Path::new(&p).exists() {
                die(format!("{p} уже есть — не перезаписываю"));
            }
            let mut b = [0u8; 32];
            getrandom::getrandom(&mut b).expect("случайные байты");
            std::fs::write(&p, hex(&b)).unwrap();
            println!("{}", hex(SigningKey::from_bytes(&b).verifying_key().as_bytes()));
        }
        Some("pub") => println!("{}", hex(key(&arg(2)).verifying_key().as_bytes())),
        Some("sign") => {
            let data = std::fs::read(arg(3)).unwrap_or_else(|e| die(e.to_string()));
            println!("{}", hex(&key(&arg(2)).sign(&data).to_bytes()));
        }
        Some("verify") => {
            let ok = verify_with(&pubkey(&arg(2)), &std::fs::read(arg(3)).unwrap(), &arg(4));
            println!("{}", if ok { "верно" } else { "НЕВЕРНО" });
            std::process::exit(if ok { 0 } else { 1 });
        }
        Some("check") => {
            let d = std::path::PathBuf::from(arg(3));
            let data = std::fs::read(d.join("manifest.json")).unwrap_or_else(|e| die(format!("manifest.json: {e}")));
            let sig = std::fs::read_to_string(d.join("manifest.sig")).unwrap_or_default();
            if !verify_with(&pubkey(&arg(2)), &data, &sig) {
                die("подпись списка НЕВЕРНА".into());
            }
            let m: serde_json::Value = serde_json::from_slice(&data).unwrap_or_else(|e| die(e.to_string()));
            let files = m["files"].as_object().unwrap_or_else(|| die("нет files".into()));
            for (name, e) in files {
                let sha = e["sha256"].as_str().unwrap_or("");
                let b = std::fs::read(d.join("files").join(sha)).unwrap_or_else(|_| die(format!("{name}: нет files/{sha}")));
                if hex(&Sha256::digest(&b)) != sha || e["size"].as_u64() != Some(b.len() as u64) {
                    die(format!("{name}: sha256 или размер не сошлись"));
                }
            }
            println!("выпуск {}: подпись верна, файлов {} — OK", m["seq"], files.len());
        }
        Some("fetch") => {
            let u = Upd::new(std::path::Path::new(&arg(4))).with_key(pubkey(&arg(2))).with_bases(vec![arg(3)]).with_floor(0);
            let m = u.fetch().unwrap_or_else(|e| die(e));
            let names: Vec<String> = m.json["files"].as_object().map(|f| f.keys().cloned().collect()).unwrap_or_default();
            for n in &names {
                u.file(&m, n).unwrap_or_else(|e| die(e));
            }
            let l = u.loader(&m).unwrap_or_else(|e| die(e));
            println!("выпуск {}: файлов {}, загрузчик {:?}, метка {}", m.seq, names.len(), l, m.loader_build());
        }
        _ => die("keygen <key> | pub <key> | sign <key> <файл> | verify <pub> <файл> <подпись> | check <pub> <папка> | fetch <pub> <адрес> <данные>".into()),
    }
}
