//! cadance-sign keygen <закрытый.key> — новый ключ (32 байта в hex), открытый печатается (его вшивают в лаунчеры)
//! cadance-sign pub <закрытый.key>       — напечатать открытый ключ
//! cadance-sign sign <закрытый.key> <файл> — подпись файла (64 байта в hex) в stdout
//! cadance-sign verify <открытый hex> <файл> <подпись hex> — проверка (код выхода 0 — верно)
use ed25519_dalek::{Signature, Signer, SigningKey, Verifier, VerifyingKey};

fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

fn unhex(s: &str) -> Vec<u8> {
    let s = s.trim();
    (0..s.len() / 2).map(|i| u8::from_str_radix(&s[2 * i..2 * i + 2], 16).expect("hex")).collect()
}

fn key(path: &str) -> SigningKey {
    let b = unhex(&std::fs::read_to_string(path).expect("нет файла ключа"));
    SigningKey::from_bytes(&b.try_into().expect("ключ — 32 байта"))
}

fn main() {
    let a: Vec<String> = std::env::args().collect();
    match a.get(1).map(String::as_str) {
        Some("keygen") => {
            let p = &a[2];
            if std::path::Path::new(p).exists() {
                eprintln!("{p} уже есть — не перезаписываю");
                std::process::exit(1);
            }
            let mut b = [0u8; 32];
            getrandom::getrandom(&mut b).expect("случайные байты");
            std::fs::write(p, hex(&b)).unwrap();
            println!("{}", hex(SigningKey::from_bytes(&b).verifying_key().as_bytes()));
        }
        Some("pub") => println!("{}", hex(key(&a[2]).verifying_key().as_bytes())),
        Some("sign") => {
            let data = std::fs::read(&a[3]).unwrap();
            println!("{}", hex(&key(&a[2]).sign(&data).to_bytes()));
        }
        Some("verify") => {
            let pk = VerifyingKey::from_bytes(&unhex(&a[2]).try_into().unwrap()).unwrap();
            let sig = Signature::from_bytes(&unhex(&a[4]).try_into().unwrap());
            let ok = pk.verify(&std::fs::read(&a[3]).unwrap(), &sig).is_ok();
            println!("{}", if ok { "верно" } else { "НЕВЕРНО" });
            std::process::exit(if ok { 0 } else { 1 });
        }
        _ => {
            eprintln!("keygen <key> | pub <key> | sign <key> <файл> | verify <pub> <файл> <подпись>");
            std::process::exit(2);
        }
    }
}
