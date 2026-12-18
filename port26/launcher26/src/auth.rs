pub const MIN_LEN: usize = 4;

pub fn key(nick: &str, password: &str) -> String {
    let mut k = [0u8; 32];
    pbkdf2::pbkdf2_hmac::<sha2::Sha256>(
        password.as_bytes(),
        format!("mc189:{}", nick.to_lowercase()).as_bytes(),
        100_000,
        &mut k,
    );
    k.iter().map(|b| format!("{b:02x}")).collect()
}
