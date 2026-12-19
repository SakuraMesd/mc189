//! Вход и запомненные аккаунты (docs/ACCOUNTS.md) — логика launcher-tauri main.rs 1.8.9 (login/register/change_pass/
//! forget/logout), без окна. Ключи — в системном хранилище (keyring: служба «Cadance26», имя — ник строчными), в
//! settings.json — только ники: «remembered» (запомненные, строчными) и «session» (кто сейчас вошёл; пусто — вышел).
//! Остальные поля settings.json не трогаем (их ведёт settings.rs), пишем слиянием.
use crate::{accounts, auth};
use serde_json::{json, Value};
use std::path::{Path, PathBuf};

/// Вошедший игрок: ник (как набран) и ключ — для HOKA26_NAME/HOKA26_KEY.
#[derive(Clone, Debug, PartialEq)]
pub struct Session {
    pub nick: String,
    pub key: String,
}

pub const NO_SESSION: &str = "Сначала войди в аккаунт";
pub const BUSY: &str = "Идёт запуск игры — подожди";
pub const KEY_CHANGED: &str = "Пароль этого аккаунта сменили — введи новый.";
pub const OLD_WRONG: &str = "Старый пароль неверный.";

/// Где лежат ключи (в проверках — в памяти, чтобы не трогать хранилище Windows).
pub trait Keys: Send + Sync {
    fn get(&self, nick: &str) -> Option<String>;
    fn set(&self, nick: &str, key: &str) -> Result<(), String>;
    fn del(&self, nick: &str) -> Result<(), String>;
}

/// Системное хранилище: Windows — диспетчер учётных данных, Mac — связка ключей.
pub struct Keyring;
const SERVICE: &str = "Cadance26";
fn entry(nick: &str) -> Result<keyring::Entry, String> {
    keyring::Entry::new(SERVICE, &nick.to_ascii_lowercase()).map_err(|e| e.to_string())
}
impl Keys for Keyring {
    fn get(&self, nick: &str) -> Option<String> {
        entry(nick).ok()?.get_password().ok().filter(|k| !k.is_empty())
    }
    fn set(&self, nick: &str, key: &str) -> Result<(), String> {
        entry(nick)?.set_password(key).map_err(|e| e.to_string())
    }
    fn del(&self, nick: &str) -> Result<(), String> {
        match entry(nick)?.delete_credential() {
            Ok(()) | Err(keyring::Error::NoEntry) => Ok(()),
            Err(e) => Err(e.to_string()),
        }
    }
}

pub struct Store {
    file: PathBuf,
    keys: Box<dyn Keys>,
}

impl Store {
    /// root — папка лаунчера (Paths::root), файл — root/settings.json.
    pub fn new(root: &Path) -> Self {
        Self::with(root, Box::new(Keyring))
    }
    pub fn with(root: &Path, keys: Box<dyn Keys>) -> Self {
        Self { file: root.join("settings.json"), keys }
    }

    fn read(&self) -> Value {
        let mut v = std::fs::read(&self.file)
            .ok()
            .and_then(|b| serde_json::from_slice::<Value>(&b).ok())
            .filter(Value::is_object)
            .unwrap_or_else(|| json!({}));
        // вход прежнего Cadance26 (галочка «Запомнить» и ключ в хранилище) — в запомненные, как «вошёл ещё до запомненных» 1.8.9
        if v.get("remembered").is_none() {
            let nick = v["nick"].as_str().unwrap_or("").to_string();
            let mut l = vec![];
            if v["remember"] == json!(true) && auth::valid_nick(&nick) && self.keys.get(&nick).is_some() {
                l.push(nick.to_lowercase());
                v["session"] = nick.into();
            }
            v["remembered"] = json!(l);
        }
        v
    }

    fn write(&self, v: &Value) -> Result<(), String> {
        if let Some(d) = self.file.parent() {
            std::fs::create_dir_all(d).map_err(|e| e.to_string())?;
        }
        let tmp = self.file.with_extension("json.part");
        std::fs::write(&tmp, serde_json::to_vec_pretty(v).unwrap()).map_err(|e| e.to_string())?;
        std::fs::rename(&tmp, &self.file).map_err(|e| e.to_string())
    }

    fn names(v: &Value) -> Vec<String> {
        v["remembered"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|n| n.as_str().map(str::to_lowercase))
            .collect()
    }

    /// Запомненные ники (строчными) — подсказка «Пароль запомнен» и кнопка «Забыть» на экране входа.
    pub fn list(&self) -> Vec<String> {
        Self::names(&self.read())
    }

    /// Пароль этого ника запомнен на этом компьютере (вводить не нужно).
    pub fn has(&self, nick: &str) -> bool {
        let n = nick.trim().to_lowercase();
        self.list().contains(&n) && self.keys.get(&n).is_some()
    }

    /// Кто вошёл (has_key 1.8.9): без входа «Играть» не пускает — показать экран входа.
    pub fn session(&self) -> Option<Session> {
        let v = self.read();
        let nick = v["session"].as_str().unwrap_or("").to_string();
        if !auth::valid_nick(&nick) {
            return None;
        }
        let key = self.keys.get(&nick)?;
        Some(Session { nick, key })
    }

    /// Записать вход: ник — в запомненные и в «вошёл», ключ — в хранилище.
    fn enter(&self, nick: &str, key: &str) -> Result<Session, String> {
        self.keys.set(nick, key)?;
        let mut v = self.read();
        let n = nick.to_lowercase();
        let mut l = Self::names(&v);
        if !l.contains(&n) {
            l.push(n);
        }
        v["remembered"] = json!(l);
        v["session"] = nick.into();
        v["nick"] = nick.into();
        self.write(&v)?;
        Ok(Session { nick: nick.into(), key: key.into() })
    }

    /// Убрать ник из запомненных и его ключ из хранилища.
    fn drop_nick(&self, nick: &str) -> Result<(), String> {
        let n = nick.trim().to_lowercase();
        let mut v = self.read();
        let l: Vec<String> = Self::names(&v).into_iter().filter(|x| *x != n).collect();
        v["remembered"] = json!(l);
        if v["session"].as_str().is_some_and(|s| s.eq_ignore_ascii_case(&n)) {
            v["session"] = "".into();
        }
        self.write(&v)?;
        self.keys.del(&n)
    }

    /// Вход: пароль сверяет общая база; пустой пароль — запомненный на этом компьютере.
    pub fn login(&self, nick: &str, pass: &str) -> Result<Session, String> {
        let nick = nick.trim();
        if !auth::valid_nick(nick) {
            return Err(accounts::text("nick"));
        }
        let saved = if pass.is_empty() && self.list().contains(&nick.to_lowercase()) {
            self.keys.get(nick)
        } else {
            None
        };
        if saved.is_none() && pass.chars().count() < auth::MIN_LEN {
            return Err(if pass.is_empty() { auth::EMPTY.into() } else { auth::short(auth::MIN_LEN) });
        }
        let old = saved.is_some();
        let key = saved.unwrap_or_else(|| auth::key(nick, pass));
        match accounts::ask("login", json!({"nick": nick, "key": key})) {
            Ok(()) => {}
            Err(e) if old && e == "net" => {} // вход запомнен, а базы не слышно — пароль проверит сервер игры
            Err(e) => {
                if old && (e == "wrong" || e == "none") {
                    self.drop_nick(nick)?;
                    if e == "wrong" {
                        return Err(KEY_CHANGED.into());
                    }
                }
                return Err(accounts::text(&e));
            }
        }
        self.enter(nick, &key)
    }

    /// Регистрация: ник занимается сразу, в общей базе всех режимов. repeat — «Повтори пароль».
    pub fn register(&self, nick: &str, pass: &str, repeat: &str) -> Result<Session, String> {
        auth::same(pass, repeat)?;
        let nick = nick.trim();
        if !auth::valid_nick(nick) {
            return Err(accounts::text("nick"));
        }
        if pass.chars().count() < auth::NEW_LEN {
            return Err(auth::short(auth::NEW_LEN));
        }
        let key = auth::key(nick, pass);
        accounts::ask("register", json!({"nick": nick, "key": key})).map_err(|e| accounts::text(&e))?;
        self.enter(nick, &key)
    }

    /// Сменить пароль своего аккаунта (профиль; нужен старый).
    pub fn change_pass(&self, old: &str, pass: &str, repeat: &str) -> Result<Session, String> {
        auth::same(pass, repeat)?;
        if pass.chars().count() < auth::NEW_LEN {
            return Err(auth::short_new());
        }
        let nick = self.read()["session"].as_str().unwrap_or("").to_string();
        if !auth::valid_nick(&nick) {
            return Err(NO_SESSION.into());
        }
        let key = auth::key(&nick, pass);
        accounts::change(&nick, &auth::key(&nick, old), &key)
            .map_err(|e| if e == "wrong" { OLD_WRONG.into() } else { accounts::text(&e) })?;
        self.enter(&nick, &key)
    }

    /// «Забыть» запомненный пароль этого ника (рядом с полем пароля).
    pub fn forget(&self, nick: &str) -> Result<(), String> {
        self.drop_nick(nick)
    }

    /// Выйти: ник и пароль остаются запомненными на экране входа; забыть — там же (forget). busy — идёт запуск игры.
    pub fn logout(&self, busy: bool) -> Result<(), String> {
        if busy {
            return Err(BUSY.into());
        }
        let mut v = self.read();
        v["session"] = "".into();
        self.write(&v)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::accounts::stub;
    use std::collections::HashMap;
    use std::sync::atomic::Ordering;
    use std::sync::{Arc, Mutex};

    #[derive(Clone, Default)]
    struct Mem(Arc<Mutex<HashMap<String, String>>>);
    impl Keys for Mem {
        fn get(&self, n: &str) -> Option<String> {
            self.0.lock().unwrap().get(&n.to_lowercase()).cloned()
        }
        fn set(&self, n: &str, k: &str) -> Result<(), String> {
            self.0.lock().unwrap().insert(n.to_lowercase(), k.into());
            Ok(())
        }
        fn del(&self, n: &str) -> Result<(), String> {
            self.0.lock().unwrap().remove(&n.to_lowercase());
            Ok(())
        }
    }

    fn dir(t: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("cadance26-rem-{t}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    fn file(d: &Path) -> Value {
        serde_json::from_slice(&std::fs::read(d.join("settings.json")).unwrap()).unwrap()
    }

    /// Регистрация, вход, запомненный, смена, выход, «Забыть» — как accounts_flow 1.8.9, на поддельной базе.
    #[test]
    fn flow() {
        let s = stub::get();
        let _g = stub::lock();
        let d = dir("flow");
        std::fs::write(d.join("settings.json"), r#"{"server":"x:1","mem_mb":3072}"#).unwrap();
        let mem = Mem::default();
        let st = Store::with(&d, Box::new(mem.clone()));
        let n = "Rem_Flow";
        assert!(st.login(n, "secret1").unwrap_err().contains("Такого аккаунта нет"));
        assert_eq!(st.register(n, "secret1", "secret2").unwrap_err(), "Пароли не совпадают.");
        assert_eq!(st.register(n, "12345", "12345").unwrap_err(), "Пароль: не короче 6 символов");
        assert_eq!(st.register("a b", "secret1", "secret1").unwrap_err(), "Ник: от 3 до 16 латинских букв, цифр или _");
        let ss = st.register(n, "secret1", "secret1").unwrap();
        assert_eq!(ss, Session { nick: n.into(), key: auth::key(n, "secret1") });
        assert!(st.register("rem_flow", "secret2", "secret2").unwrap_err().contains("занят"));
        assert_eq!(st.session(), Some(ss.clone()));
        // ключа в файле нет, чужие поля целы
        let v = file(&d);
        assert_eq!((v["remembered"].clone(), v["session"].as_str(), v["mem_mb"].as_i64()), (json!(["rem_flow"]), Some(n), Some(3072)));
        assert!(!std::fs::read_to_string(d.join("settings.json")).unwrap().contains(&ss.key));
        // выход: ник и ключ запомнены, вход без пароля
        assert_eq!(st.logout(true).unwrap_err(), BUSY);
        st.logout(false).unwrap();
        assert_eq!(st.session(), None);
        assert!(st.has("REM_FLOW ") && st.list() == vec!["rem_flow".to_string()]);
        assert_eq!(st.login(n, "").unwrap(), ss);
        assert!(st.login(n, "чужой-пароль").unwrap_err().contains("Неверный"));
        assert_eq!(st.login(n, "abc").unwrap_err(), "Пароль: не короче 4 символов");
        // смена
        assert_eq!(st.change_pass("не тот", "secret3", "secret3").unwrap_err(), OLD_WRONG);
        assert_eq!(st.change_pass("secret1", "12345", "12345").unwrap_err(), "Новый пароль: не короче 6 символов");
        st.change_pass("secret1", "secret3", "secret3").unwrap();
        assert!(st.login(n, "secret1").is_err());
        st.login(n, "secret3").unwrap();
        // база молчит: с запомненным пускаем, с паролем — нет
        st.logout(false).unwrap();
        s.down.store(true, Ordering::SeqCst);
        let r1 = st.login(n, "");
        let r2 = st.login(n, "secret3");
        s.down.store(false, Ordering::SeqCst);
        assert_eq!(r1.unwrap().key, auth::key(n, "secret3"));
        assert_eq!(r2.unwrap_err(), accounts::text("net"));
        // «Забыть»
        st.forget(n).unwrap();
        assert!(!st.has(n) && st.list().is_empty() && mem.get(n).is_none() && st.session().is_none());
        assert_eq!(st.login(n, "").unwrap_err(), "Введи пароль");
        let _ = std::fs::remove_dir_all(&d);
    }

    /// Пароль сменили на другом компьютере: запомненный ключ устарел — забыть и сказать.
    #[test]
    fn stale_key() {
        let _ = stub::get();
        let _g = stub::lock();
        let d = dir("stale");
        let mem = Mem::default();
        let st = Store::with(&d, Box::new(mem.clone()));
        let (a, b) = ("Rem_Stale", "Rem_Other");
        st.register(a, "secret1", "secret1").unwrap();
        st.register(b, "secret1", "secret1").unwrap();
        assert_eq!(st.list(), vec!["rem_stale".to_string(), "rem_other".to_string()]); // несколько ников
        stub::set_key(a, &auth::key(a, "elsewhere"));
        st.logout(false).unwrap();
        assert_eq!(st.login(a, "").unwrap_err(), KEY_CHANGED);
        assert!(!st.has(a) && mem.get(a).is_none() && st.has(b));
        // аккаунт удалили в базе — тоже забыть
        stub::get().keys.lock().unwrap().remove("rem_other");
        assert!(st.login(b, "").unwrap_err().contains("Такого аккаунта нет"));
        assert!(st.list().is_empty());
        let _ = std::fs::remove_dir_all(&d);
    }

    /// Вход прежнего Cadance26 (remember:true и ключ в хранилище) переезжает в запомненные.
    #[test]
    fn old_settings() {
        let d = dir("old");
        std::fs::write(d.join("settings.json"), r#"{"nick":"Old_One","server":"127.0.0.1:25699","remember":true}"#).unwrap();
        let mem = Mem::default();
        mem.set("Old_One", "k").unwrap();
        let st = Store::with(&d, Box::new(mem));
        assert_eq!(st.list(), vec!["old_one".to_string()]);
        assert_eq!(st.session().unwrap().key, "k");
        std::fs::write(d.join("settings.json"), r#"{"nick":"Old_One","remember":false}"#).unwrap();
        assert!(st.list().is_empty() && st.session().is_none());
        let _ = std::fs::remove_dir_all(&d);
    }
}
