use hmac::{Hmac, KeyInit, Mac};
use sha2::Sha256;
use std::path::{Path, PathBuf};

pub type Refusal = &'static str;
const INVALID: Refusal = "Неверное имя или ключ Honoka. Войдите заново в лаунчере.";
const UNAVAILABLE: Refusal = "Проверка аккаунта временно недоступна.";

pub struct Challenge([u8; 16]);
impl Challenge {
    pub fn new() -> Result<Self, Refusal> {
        let mut nonce = [0; 16];
        getrandom::fill(&mut nonce).map_err(|_| UNAVAILABLE)?;
        Ok(Self(nonce))
    }
    pub fn bytes(&self) -> &[u8; 16] {
        &self.0
    }
}

pub struct Accounts(PathBuf);
impl Accounts {
    pub fn new(file: impl AsRef<Path>) -> Self {
        Self(file.as_ref().to_owned())
    }

    /// Synchronous read of the proxy's atomic snapshot. Call on a blocking worker.
    pub fn verify(&self, name: &str, challenge: Challenge, answer: &[u8]) -> Result<(), Refusal> {
        let bytes = std::fs::read(&self.0).map_err(|_| UNAVAILABLE)?;
        verify_snapshot(&bytes, name, challenge, answer)
    }
}

fn verify_snapshot(
    bytes: &[u8],
    name: &str,
    challenge: Challenge,
    answer: &[u8],
) -> Result<(), Refusal> {
    if answer.len() != 32
        || !(3..=16).contains(&name.len())
        || !name.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
    {
        return Err(INVALID);
    }
    let db: serde_json::Value = serde_json::from_slice(bytes).map_err(|_| UNAVAILABLE)?;
    let nickname = name.to_ascii_lowercase();
    let hex = db[&nickname]["key"].as_str().ok_or(INVALID)?;
    if hex.len() != 64 || !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(UNAVAILABLE);
    }
    let mut key = [0u8; 32];
    for (i, b) in key.iter_mut().enumerate() {
        *b = u8::from_str_radix(&hex[2 * i..2 * i + 2], 16).map_err(|_| UNAVAILABLE)?;
    }
    let mut mac = Hmac::<Sha256>::new_from_slice(&key).map_err(|_| UNAVAILABLE)?;
    mac.update(b"honoka:auth/v1\0");
    mac.update(nickname.as_bytes());
    mac.update(&[0]);
    mac.update(challenge.bytes());
    mac.verify_slice(answer).map_err(|_| INVALID)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn verify_java_vector() {
        let key = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";
        let db = serde_json::json!({"alice":{"key":key},"clara":{"key":key}}).to_string();
        let sig = "3f95f99c3eaf4430f9093299f4100dad6f563c06213ff31c20e19b8b24484df4";
        let answer: Vec<u8> = (0..64)
            .step_by(2)
            .map(|i| u8::from_str_radix(&sig[i..i + 2], 16).unwrap())
            .collect();
        let nonce = || Challenge(std::array::from_fn(|i| i as u8));
        assert_eq!(
            verify_snapshot(db.as_bytes(), "Alice", nonce(), &answer),
            Ok(())
        );
        for n in ["Clara", "Missing", ""] {
            assert_eq!(
                verify_snapshot(db.as_bytes(), n, nonce(), &answer),
                Err(INVALID)
            );
        }
        assert_eq!(
            verify_snapshot(db.as_bytes(), "Alice", Challenge([0; 16]), &answer),
            Err(INVALID)
        );
        assert_eq!(
            verify_snapshot(
                db.replace(key, &"00".repeat(32)).as_bytes(),
                "Alice",
                nonce(),
                &answer
            ),
            Err(INVALID)
        );
        assert_eq!(
            verify_snapshot(db.as_bytes(), "Alice", nonce(), &answer[..31]),
            Err(INVALID)
        );
        assert_ne!(
            Challenge::new().unwrap().bytes(),
            Challenge::new().unwrap().bytes()
        );
    }
}
