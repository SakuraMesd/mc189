use serde::{Deserialize, Serialize};
use std::{collections::BTreeMap, fs::{self, OpenOptions}, io::{self, Write}, path::{Path, PathBuf}, sync::{Mutex, MutexGuard}, sync::atomic::{AtomicU64, Ordering}, time::{SystemTime, UNIX_EPOCH}};

pub const START: u64 = 0;
static NONCE: AtomicU64 = AtomicU64::new(0);

fn guard<T>(m: &Mutex<T>) -> MutexGuard<'_, T> { m.lock().unwrap_or_else(|e| e.into_inner()) }

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct Account { pub name: String, pub balance: u64 }

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct Ledger { pub version: u32, pub players: BTreeMap<String, Account> }
impl Default for Ledger { fn default() -> Self { Self { version: 1, players: BTreeMap::new() } } }

pub fn key(name: &str) -> Result<String, String> {
    if name.is_empty() || name.len() > 16 || !name.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_') {
        return Err("§cНекорректный ник игрока".into());
    }
    Ok(name.to_ascii_lowercase())
}

fn valid_amount(n: u64) -> Result<(), String> {
    if (1..=crate::MAX_AMOUNT).contains(&n) { Ok(()) } else { Err("§cСумма — целое число от 1 до 1 000 000 000".into()) }
}

fn valid(l: &Ledger) -> bool {
    l.version == 1 && l.players.iter().all(|(k, a)| key(&a.name).ok().as_deref() == Some(k.as_str()))
}

fn suffix() -> String {
    let ts = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_nanos();
    format!("{ts}-{}-{}", std::process::id(), NONCE.fetch_add(1, Ordering::Relaxed))
}

/// Только повреждённый или неподдерживаемый файл переносится в резервную копию.
fn load(path: &Path) -> Result<(Ledger, Option<PathBuf>), String> {
    let bytes = match fs::read(path) {
        Ok(v) => v,
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok((Ledger::default(), None)),
        Err(e) => return Err(format!("не удалось прочитать {}: {e}", path.display())),
    };
    match serde_json::from_slice::<Ledger>(&bytes) {
        Ok(v) if valid(&v) => Ok((v, None)),
        _ => {
            let bad = path.with_file_name(format!("credits.json.bad-{}", suffix()));
            fs::rename(path, &bad).map_err(|e| format!("не удалось сохранить повреждённый файл {}: {e}", path.display()))?;
            Ok((Ledger::default(), Some(bad)))
        }
    }
}

fn save(path: &Path, data: &Ledger) -> Result<(), String> {
    let bytes = serde_json::to_vec_pretty(data).map_err(|e| format!("ошибка JSON: {e}"))?;
    let tmp = path.with_file_name(format!("credits.json.tmp-{}", suffix()));
    let result = (|| -> io::Result<()> {
        let mut f = OpenOptions::new().write(true).create_new(true).open(&tmp)?;
        f.write_all(&bytes)?;
        f.write_all(b"\n")?;
        f.sync_all()?;
        drop(f);
        fs::rename(&tmp, path)?;
        Ok(())
    })();
    if let Err(e) = result { let _ = fs::remove_file(&tmp); return Err(format!("ошибка сохранения {}: {e}", path.display())); }
    Ok(())
}

/// Замок ОС на постоянном соседнем файле. Сам credits.json меняет inode при rename.
/// Закрытие дескриптора (в т.ч. при аварии процесса) освобождает замок. Файл не удалять.
fn exclusive(path: &Path) -> Result<fs::File, String> {
    let path = path.with_extension("json.lock");
    let file = OpenOptions::new().read(true).write(true).create(true).truncate(false).open(&path)
        .map_err(|e| format!("Не открыть замок {}: {e}", path.display()))?;
    file.lock().map_err(|e| format!("Не захватить замок {}: {e}", path.display()))?;
    Ok(file)
}

/// Только start вправе убрать битый файл в резерв. При ошибке в работе не заменять банк пустым.
fn current(path: &Path) -> Result<Ledger, String> {
    let bytes = fs::read(path).map_err(|e| format!("Не прочитать банк: {e}"))?;
    serde_json::from_slice::<Ledger>(&bytes).ok().filter(valid).ok_or_else(|| "Повреждён credits.json".into())
}

pub struct Bank { path: PathBuf, gate: Mutex<()>, data: Mutex<Option<Ledger>> }
impl Bank {
    pub fn new(path: PathBuf) -> Self { Self { path, gate: Mutex::new(()), data: Mutex::new(None) } }
    pub fn start(&self) -> Result<Option<PathBuf>, String> {
        let _serial = guard(&self.gate);
        let _lock = exclusive(&self.path)?;
        let (ledger, backup) = load(&self.path)?;
        *guard(&self.data) = Some(ledger);
        Ok(backup)
    }
    fn read<T>(&self, f: impl FnOnce(&Ledger) -> Result<T, String>) -> Result<T, String> {
        let _serial = guard(&self.gate);
        let mut d = guard(&self.data);
        let ledger = d.as_mut().ok_or("§cБанк недоступен: ошибка загрузки")?;
        // Баланс и топ должны видеть чужие операции. При сбое диска доступен последний успешный снимок.
        if let Ok(_lock) = exclusive(&self.path) {
            if let Ok(fresh) = current(&self.path) { *ledger = fresh; }
        }
        f(ledger)
    }
    fn change<T>(&self, f: impl FnOnce(&mut Ledger) -> Result<T, String>) -> Result<T, String> {
        let _serial = guard(&self.gate);
        if guard(&self.data).is_none() { return Err("§cБанк недоступен: ошибка загрузки".into()); }
        let _lock = exclusive(&self.path)?;
        // До первой операции (в том числе после резервирования битого файла) банк ещё пуст.
        // Исчезновение непустой базы не должно приводить к перезаписи её устаревшей копией.
        let mut next = if !self.path.try_exists().map_err(|e| e.to_string())?
            && guard(&self.data).as_ref().is_some_and(|l| l.players.is_empty()) {
            Ledger::default()
        } else { current(&self.path)? };
        let result = f(&mut next)?;
        save(&self.path, &next).map_err(|e| format!("§cНе удалось сохранить банк: {e}"))?;
        *guard(&self.data) = Some(next);
        Ok(result)
    }
    pub fn join(&self, name: &str) -> Result<u64, String> {
        let k = key(name)?;
        self.change(|d| { let a = d.players.entry(k).or_insert_with(|| Account { name: name.into(), balance: START }); a.name = name.into(); Ok(a.balance) })
    }
    pub fn balance(&self, name: &str) -> Result<u64, String> {
        let k = key(name)?;
        self.read(|d| d.players.get(&k).map(|a| a.balance).ok_or_else(|| "§cИгрок неизвестен банку".into()))
    }
    pub fn pay(&self, from: &str, to: &str, n: u64, online: Option<&str>) -> Result<(u64, String), String> {
        valid_amount(n)?;
        let (a, b) = (key(from)?, key(to)?);
        if a == b { return Err("§cНельзя переводить кредиты самому себе".into()); }
        self.change(|d| {
            let source = d.players.get(&a).map(|x| x.balance).unwrap_or(START);
            if source < n { return Err("§cНе хватает кредитов".into()); }
            let dest = match d.players.get(&b) {
                Some(x) => x.clone(),
                None => match online { Some(name) if key(name).ok().as_deref() == Some(b.as_str()) => Account { name: name.into(), balance: START }, _ => return Err("§cПолучатель неизвестен банку".into()) },
            };
            let total = dest.balance.checked_add(n).ok_or("§cПереполнение счёта получателя")?;
            d.players.entry(a).or_insert_with(|| Account { name: from.into(), balance: START }).balance = source - n;
            let display = dest.name.clone();
            d.players.insert(b, Account { balance: total, ..dest });
            Ok((source - n, display))
        })
    }
    pub fn adjust(&self, name: &str, op: &str, n: u64) -> Result<u64, String> {
        valid_amount(n)?;
        let k = key(name)?;
        self.change(|d| {
            let a = d.players.entry(k).or_insert_with(|| Account { name: name.into(), balance: START });
            match op {
                "give" => { a.balance = a.balance.checked_add(n).ok_or("§cПереполнение счёта")?; Ok(n) }
                "take" => { let taken = a.balance.min(n); a.balance -= taken; Ok(taken) }
                "set" => { a.balance = n; Ok(n) }
                _ => Err("§cНеизвестная операция".into()),
            }
        })
    }
    pub fn reset(&self, name: &str) -> Result<(), String> { let k = key(name)?; self.change(|d| { d.players.remove(&k); Ok(()) }) }
    pub fn top(&self) -> Result<Vec<Account>, String> {
        self.read(|d| { let mut a: Vec<_> = d.players.values().cloned().collect(); a.sort_by(|x,y| y.balance.cmp(&x.balance).then_with(|| x.name.to_ascii_lowercase().cmp(&y.name.to_ascii_lowercase()))); a.truncate(10); Ok(a) })
    }
}
