//! Счета кредитов. Каждое изменение последовательно сохраняется до подтверждения игроку.
mod bank;
use bank::Bank;
use mc189_module_api::*;
use std::path::PathBuf;

const MAX_AMOUNT: u64 = 1_000_000_000;
const ADMIN: &str = "credits.admin";

fn amount(s: &str) -> Result<u64, &'static str> {
    if s.is_empty() || !s.bytes().all(|c| c.is_ascii_digit()) { return Err("§cСумма — целое число от 1 до 1 000 000 000"); }
    s.parse::<u64>().ok().filter(|n| (1..=MAX_AMOUNT).contains(n)).ok_or("§cСумма — целое число от 1 до 1 000 000 000")
}
fn fmt(n: u64) -> String {
    let s = n.to_string();
    let mut out = String::new();
    for (i, c) in s.chars().enumerate() {
        if i > 0 && (s.len() - i) % 3 == 0 { out.push(' '); }
        out.push(c);
    }
    out
}

struct Credits { bank: Bank }
impl Default for Credits { fn default() -> Self { Self { bank: Bank::new(std::env::var_os("MC189_CREDITS").filter(|p| !p.is_empty()).map(PathBuf::from).unwrap_or_else(|| PathBuf::from("credits.json"))) } } }
impl Credits {
    fn error(&self, s: &Server, p: Player, e: &str) {
        if e.contains("сохранить банк") || e.contains("ошибка загрузки") { s.log(e); }
        s.send_message(p, e);
    }
}
impl Module for Credits {
    fn enable(&self, s: &Server) {
        for (cmd, help) in [("balance", "показать кредиты"), ("pay", "перевести кредиты игроку"), ("baltop", "самые богатые игроки"), ("credits", "управление кредитами") ] { s.register_command(cmd, help); }
        match self.bank.start() {
            Ok(Some(p)) => s.log(&format!("повреждённый или неподдерживаемый credits.json сохранён как {}; банк пуст", p.display())),
            Ok(None) => {},
            Err(e) => { s.log(&format!("банк отключён: {e}")); return; }
        }
        // При module reload игроки уже в сети и событие join не вызывается повторно.
        for p in s.players() {
            if let Some(name) = s.player_name(p) {
                if let Err(e) = self.bank.join(&name) { s.log(&format!("учёт игрока {name}: {e}")); }
            }
        }
    }
    fn join(&self, s: &Server, p: Player) {
        if let Some(name) = s.player_name(p) {
            match self.bank.join(&name) {
                Ok(n) => { s.send_message(p, &format!("§6Кредиты: §f{}", fmt(n))); }
                Err(e) => self.error(s, p, &e),
            }
        }
    }
    fn command(&self, s: &Server, p: Player, cmd: &str, args: &str) -> bool {
        if !matches!(cmd, "balance" | "pay" | "baltop" | "credits") { return false; }
        let Some(me) = s.player_name(p) else { return true };
        let a: Vec<_> = args.split_whitespace().collect();
        match cmd {
            "balance" => {
                let target = match a.as_slice() {
                    [] => me.as_str(),
                    [name] => { if !s.has_perm(p, ADMIN) { s.send_message(p, "§cНет прав"); return true; } name },
                    _ => { s.send_message(p, "§e/balance [ник]"); return true; }
                };
                let value = match self.bank.balance(target) {
                    Err(_) if target.eq_ignore_ascii_case(&me) => self.bank.join(&me),
                    other => other,
                };
                match value { Ok(n) => { s.send_message(p, &format!("§6Кредиты: §f{}", fmt(n))); }, Err(e) => self.error(s, p, &e) }
            }
            "pay" => {
                let [target, number] = a.as_slice() else { s.send_message(p, "§e/pay <ник> <сумма>"); return true };
                let n = match amount(number) { Ok(n) => n, Err(e) => { s.send_message(p, e); return true } };
                let recipient = s.find_player(target);
                let online_name = recipient.and_then(|id| s.player_name(id));
                match self.bank.pay(&me, target, n, online_name.as_deref()) {
                    Ok((left, display)) => {
                        s.send_message(p, &format!("§aПереведено {} кредитов игроку {display}. Остаток: {}", fmt(n), fmt(left)));
                        if let Some(id) = recipient { s.send_message(id, &format!("§aПолучено {} кредитов от {me}", fmt(n))); }
                    }
                    Err(e) => self.error(s, p, &e),
                }
            }
            "baltop" => {
                if !a.is_empty() { s.send_message(p, "§e/baltop"); return true; }
                match self.bank.top() {
                    Ok(top) => { s.send_message(p, "§6Самые богатые игроки:"); for (i, account) in top.iter().enumerate() { s.send_message(p, &format!("§e{}. §f{} §7— §6{}", i + 1, account.name, fmt(account.balance))); } }
                    Err(e) => self.error(s, p, &e),
                }
            }
            "credits" => {
                if !s.has_perm(p, ADMIN) { s.send_message(p, "§cНет прав"); return true; }
                match a.as_slice() {
                    ["reset", name] => match self.bank.reset(name) { Ok(()) => { s.send_message(p, &format!("§aСчёт {name} удалён")); }, Err(e) => self.error(s, p, &e) },
                    [op @ ("give" | "take" | "set"), name, number] => {
                        let n = match amount(number) { Ok(n) => n, Err(e) => { s.send_message(p, e); return true } };
                        match self.bank.adjust(name, op, n) {
                            Ok(done) => { let action = match *op { "give" => "Выдано", "take" => "Снято", _ => "Установлено" }; s.send_message(p, &format!("§a{action} {} кредитов: {name}", fmt(done))); }
                            Err(e) => self.error(s, p, &e),
                        }
                    }
                    _ => { s.send_message(p, "§e/credits give|take|set <ник> <сумма> | /credits reset <ник>"); }
                }
            }
            _ => {}
        }
        true
    }
}
module!(Credits, "credits", "0.1.0");

#[cfg(test)]
mod tests {
    use super::*;
    use std::{fs, sync::Arc, thread, time::{SystemTime, UNIX_EPOCH}};
    fn temp() -> PathBuf {
        let p = std::env::temp_dir().join(format!("credits-test-{}-{}", std::process::id(), SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos()));
        fs::create_dir_all(&p).unwrap(); p
    }
    fn bank(p: &std::path::Path) -> Bank { let b = Bank::new(p.join("credits.json")); b.start().unwrap(); b }
    #[test]
    fn amounts_and_formatting() {
        assert_eq!(amount("1"), Ok(1)); assert_eq!(amount("1000000000"), Ok(MAX_AMOUNT));
        for s in ["", "0", "-1", "+1", "1.5", "1e9", "1000000001", "18446744073709551616", "мусор"] { assert!(amount(s).is_err(), "{s}"); }
        assert_eq!(fmt(0), "0"); assert_eq!(fmt(1_250_000), "1 250 000"); assert_eq!(fmt(u64::MAX), "18 446 744 073 709 551 615");
    }
    #[test]
    fn transfer_rules_and_overflow_are_atomic() {
        let p = temp(); let b = bank(&p);
        b.join("Alice").unwrap(); b.join("BoB").unwrap(); b.adjust("ALICE", "set", 100).unwrap();
        assert_eq!(b.pay("alice", "bob", 30, None).unwrap(), (70, "BoB".into()));
        assert_eq!(b.balance("ALICE").unwrap(), 70); assert_eq!(b.balance("BOB").unwrap(), 30);
        assert!(b.pay("Alice", "ALICE", 1, None).is_err());
        assert!(b.pay("Alice", "Bob", 71, None).is_err());
        assert!(b.pay("Alice", "Unknown", 1, None).is_err());
        assert!(b.pay("Alice", "Newbie", 1, Some("Newbie")).is_ok());
        assert!(b.pay("Alice", "Bob", 0, None).is_err()); assert!(b.adjust("Alice", "give", MAX_AMOUNT + 1).is_err());
        let overflow_path = temp();
        let raw = format!(r#"{{"version":1,"players":{{"alice":{{"name":"Alice","balance":70}},"bob":{{"name":"BoB","balance":{}}}}}}}"#, u64::MAX);
        fs::write(overflow_path.join("credits.json"), raw).unwrap();
        let overflow = bank(&overflow_path);
        assert!(overflow.pay("Alice", "Bob", 1, None).is_err());
        assert_eq!(overflow.balance("Alice").unwrap(), 70); assert_eq!(overflow.balance("Bob").unwrap(), u64::MAX);
    }
    #[test]
    fn administration_and_case() {
        let p = temp(); let b = bank(&p);
        b.join("Foo").unwrap(); b.join("fOO").unwrap();
        assert_eq!(b.adjust("FOO", "give", 100).unwrap(), 100);
        assert_eq!(b.adjust("Foo", "take", 300).unwrap(), 100);
        assert_eq!(b.balance("foo").unwrap(), 0);
        b.adjust("foo", "set", 12).unwrap(); assert_eq!(b.balance("FOO").unwrap(), 12);
        assert_eq!(b.top().unwrap()[0].name, "fOO"); b.reset("foo").unwrap(); assert!(b.balance("foo").is_err());
    }
    #[test]
    fn persistence_and_corrupt_backup() {
        let p = temp(); let path = p.join("credits.json"); let b = bank(&p);
        b.join("Alice").unwrap(); b.adjust("Alice", "give", 1250).unwrap();
        let b2 = Bank::new(path.clone()); assert!(b2.start().unwrap().is_none()); assert_eq!(b2.balance("alice").unwrap(), 1250);
        let broken = b"{bad json"; fs::write(&path, broken).unwrap();
        let b3 = Bank::new(path.clone()); let backup = b3.start().unwrap().unwrap(); assert_eq!(fs::read(backup).unwrap(), broken);
        assert!(!path.exists()); assert!(b3.balance("alice").is_err());
        fs::write(&path, br#"{"version":2,"players":{}}"#).unwrap();
        let b4 = Bank::new(path); assert!(b4.start().unwrap().is_some());
    }
    #[test]
    fn top_is_sorted_and_limited() {
        let p = temp(); let b = bank(&p);
        for i in 0..12 { let n = format!("p{i:02}"); b.join(&n).unwrap(); b.adjust(&n, "set", if i < 2 { 99 } else { i }).unwrap(); }
        let top = b.top().unwrap(); assert_eq!(top.len(), 10); assert_eq!(top[0].name, "p00"); assert_eq!(top[1].name, "p01");
    }
    #[test]
    fn failed_write_does_not_change_live_balance() {
        let p = temp(); let b = bank(&p); b.join("Alice").unwrap(); b.adjust("Alice", "set", 42).unwrap();
        fs::remove_file(p.join("credits.json")).unwrap(); fs::remove_file(p.join("credits.json.lock")).unwrap(); fs::remove_dir(&p).unwrap();
        assert!(b.adjust("Alice", "give", 5).is_err()); assert_eq!(b.balance("Alice").unwrap(), 42);
    }
    #[test]
    fn two_processes() {
        if let Some(dir) = std::env::var_os("HONOKA_CREDITS_RACE_DIR") {
            let path = PathBuf::from(dir);
            let b = bank(&path);
            let side = std::env::var("HONOKA_CREDITS_SIDE").unwrap();
            fs::write(path.join(&side), []).unwrap();
            let start = std::time::Instant::now();
            while !path.join("A").exists() || !path.join("B").exists() {
                assert!(start.elapsed().as_secs() < 15);
                thread::sleep(std::time::Duration::from_millis(5));
            }
            for _ in 0..50 {
                b.adjust("Alice", "give", 3).unwrap();
                b.pay("Alice", &side, 2, None).unwrap();
            }
            return;
        }
        let p = temp();
        let observer = bank(&p);
        for n in ["Alice","A","B"] { observer.join(n).unwrap(); }
        let mut children: Vec<_> = ["A","B"].iter().map(|side|
            std::process::Command::new(std::env::current_exe().unwrap())
                .args(["--exact","tests::two_processes"])
                .env("HONOKA_CREDITS_RACE_DIR", &p).env("HONOKA_CREDITS_SIDE", side)
                .spawn().unwrap()).collect();
        for child in &mut children { assert!(child.wait().unwrap().success()); }
        for b in [observer, bank(&p)] {
            for n in ["Alice","A","B"] { assert_eq!(b.balance(n).unwrap(), 100); }
        }
    }
    #[test]
    fn concurrent_transfers_survive_reload() {
        let p = temp(); let b = Arc::new(bank(&p)); b.join("Alice").unwrap(); b.join("Bob").unwrap(); b.adjust("Alice", "set", 100).unwrap();
        let mut threads = Vec::new();
        for _ in 0..4 { let bank = Arc::clone(&b); threads.push(thread::spawn(move || { for _ in 0..10 { bank.pay("Alice", "Bob", 1, None).unwrap(); } })); }
        for t in threads { t.join().unwrap(); }
        let reread = bank(&p); assert_eq!(reread.balance("Alice").unwrap(), 60); assert_eq!(reread.balance("Bob").unwrap(), 40);
    }
}
