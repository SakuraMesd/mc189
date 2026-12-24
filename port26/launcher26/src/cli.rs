//! Ключи без окна (как launcher-tauri main.rs `prepare_only` и launcher-jar Main/Play/Trouble 1.8.9):
//! `--version`, `--prepare-only [--verify]`, `--play [...]`, `--trouble-test`, `--help`. Вывод — в консоль, откуда запущен
//! (в PowerShell — `| Out-Host`, иначе окно-программу не ждут). Переменные: CADANCE26_HOME (своя папка данных),
//! CADANCE26_LOADER (свой loader26.jar), CADANCE_UPD=0 (без обновлений), CADANCE_UPD_BASE (свой адрес выпусков),
//! CADANCE_ACCOUNTS (свой адрес аккаунтов), CADANCE_PILOT (пилот и при запуске из окна).
use crate::install::{self, Paths, Res, Shared};
use std::collections::BTreeMap;
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;
use std::process::Command;
use std::time::{Duration, Instant};

pub const HELP: &str = "Cadance26 — ключи без окна:
  --version                      выпуск лаунчера и версия игры
  --prepare-only [--verify]      всё скачать и напечатать команду; --verify — классы игры через загрузчик (окна нет)
  --play [--settle 20] [--still 90] [--turn 60] [--fly 0] [--speed 10] [--minutes 15]
         [--opt renderDistance=8]... [--jvm -Xmx3000M]... [--gc g1|zgc] [--auto 0|1]
                                 прогон пилотом FPS под входом из лаунчера, итог — строки [pilot] итог
  --trouble-test                 карточки ошибок на образцах и пробный отчёт
  --shot <файл.png> [страница]   снимок страницы окна
  --self-update-only             проверка самообновления
Переменные: CADANCE26_HOME, CADANCE26_LOADER, CADANCE_UPD=0, CADANCE_UPD_BASE, CADANCE_ACCOUNTS, CADANCE_PILOT,
  CADANCE26_FAST=0 (без быстрого запуска: всегда сеть для выпусков, client.jar с подписью).";

/// Ключ без окна → код выхода; None — ключа нет, открыть окно.
pub fn run(args: &[String]) -> Option<i32> {
    let has = |k: &str| args.iter().any(|a| a == k);
    let known = ["--version", "--help", "--prepare-only", "--play", "--trouble-test"];
    if !known.iter().any(|k| has(k)) {
        return None;
    }
    console();
    if has("--version") {
        println!("Cadance26, выпуск {}, игра {}", upd26::build(), install::VERSION);
        return Some(0);
    }
    if has("--help") {
        println!("{HELP}");
        return Some(0);
    }
    let r = Paths::new().and_then(|paths| {
        if has("--trouble-test") {
            trouble_test(&paths)
        } else if has("--prepare-only") {
            prepare_only(&paths, has("--verify"))
        } else {
            play(&paths, &args[args.iter().position(|a| a == "--play").unwrap() + 1..])
        }
    });
    Some(r.unwrap_or_else(|e| {
        eprintln!("ОШИБКА: {e}");
        1
    }))
}

/// Окно-программа (windows_subsystem) без своей консоли: подцепиться к консоли родителя, если вывод никуда не направлен.
#[cfg(windows)]
fn console() {
    extern "system" {
        fn GetStdHandle(n: u32) -> isize;
        fn AttachConsole(pid: u32) -> i32;
    }
    // STD_OUTPUT_HANDLE = -11; ATTACH_PARENT_PROCESS = -1
    unsafe {
        let h = GetStdHandle(-11i32 as u32);
        if h == 0 || h == -1 {
            AttachConsole(u32::MAX);
        }
    }
}
#[cfg(not(windows))]
fn console() {}

fn quoted(c: &Command) -> String {
    std::iter::once(c.get_program())
        .chain(c.get_args())
        .map(|a| format!("\"{}\"", a.to_string_lossy()))
        .collect::<Vec<_>>()
        .join(" ")
}

/// `--prepare-only`: всё скачать (загрузчик — вшитый или CADANCE26_LOADER) и напечатать команду запуска (без ключа и
/// аккаунтов); `--verify` — та же команда с классом проверки loader26 ClientBootCheck вместо игры.
fn prepare_only(paths: &Paths, verify: bool) -> Res<i32> {
    let t0 = Instant::now();
    let p = Shared::default();
    let s = crate::settings::Settings::load(paths);
    let nick = if crate::auth::valid_nick(&s.nick) { s.nick.clone() } else { "TestPlayer".into() };
    let inst = install::install(&p, paths, None)?;
    let c = install::command(paths, &inst, &s.launch_opts(&paths.root, &nick));
    println!("{}", quoted(&c));
    println!("[time] установка {} мс ({})", t0.elapsed().as_millis(), inst.steps);
    let t1 = Instant::now();
    let (n, bad) = inst.verify.run();
    println!("[time] фоновая проверка {} мс: {n} файлов по штампу, испорчено {bad}", t1.elapsed().as_millis());
    if !verify {
        return Ok(0);
    }
    let mut v = verify_command(&c)?;
    let st = v.status().map_err(|e| format!("не запустить Java: {e}"))?;
    Ok(st.code().unwrap_or(1))
}

/// Команда игры → проверка без окна: java.exe вместо javaw (виден вывод), главный класс — ClientBootCheck.
fn verify_command(c: &Command) -> Res<Command> {
    let java = Path::new(c.get_program());
    let console_java = java.with_file_name(if cfg!(windows) { "java.exe" } else { "java" });
    let mut v = Command::new(if console_java.is_file() { console_java } else { java.to_path_buf() });
    let mut found = false;
    for a in c.get_args() {
        if a.to_string_lossy().starts_with("-Dlog4j.configurationFile=") {
            continue; // журнал проверки — простым текстом, не XML окна лаунчера
        }
        if a == "net.minecraft.client.main.Main" {
            found = true;
            v.arg("honoka.loader26.ClientBootCheck");
        } else {
            v.arg(a);
        }
    }
    if !found {
        return Err("в команде нет главного класса игры".into());
    }
    for (k, val) in c.get_envs() {
        match val {
            Some(val) => v.env(k, val),
            None => v.env_remove(k),
        };
    }
    if let Some(d) = c.get_current_dir() {
        v.current_dir(d);
    }
    Ok(v)
}

/// Ключи `--play` (как Play.java 1.8.9): пилот, время, options.txt на прогон, свои -X, сборщик, автонастройка.
#[derive(Debug, Default, PartialEq)]
pub struct PlayArgs {
    pub pilot: Vec<(String, u32)>,
    pub minutes: u64,
    pub opts: BTreeMap<String, String>,
    pub jvm: Vec<String>,
    pub gc: Option<String>,
    pub auto: bool,
}

pub fn play_args(av: &[String]) -> Res<PlayArgs> {
    let mut a = PlayArgs { minutes: 15, ..Default::default() }; // замеры сравнимы только при неизменном качестве: auto выкл.
    let mut i = 0;
    while i < av.len() {
        let k = av[i].as_str();
        let v = av.get(i + 1).ok_or_else(|| format!("нет значения у {k}"))?.as_str();
        let num = || v.parse::<u32>().map_err(|_| format!("не число: {k} {v}"));
        match k {
            "--settle" | "--still" | "--turn" | "--fly" | "--speed" => a.pilot.push((k[2..].into(), num()?)),
            "--minutes" => a.minutes = num()?.clamp(1, 180) as u64,
            "--opt" if v.split_once('=').is_some_and(|(n, x)| {
                !n.is_empty() && n.bytes().all(|b| b.is_ascii_alphanumeric() || b"_.".contains(&b)) && !x.contains(['\r', '\n'])
            }) =>
            {
                let (n, x) = v.split_once('=').unwrap();
                a.opts.insert(n.into(), x.into());
            }
            "--jvm" if v.starts_with("-X") && !v.contains("javaagent") => a.jvm.push(v.into()),
            "--gc" if v == "g1" || v == "zgc" => a.gc = Some(v.into()),
            "--auto" if v == "0" || v == "1" => a.auto = v == "1",
            _ => return Err(format!("не понимаю {k} {v} (--help)")),
        }
        i += 2;
    }
    Ok(a)
}

impl PlayArgs {
    /// -Dhonoka.pilot=settle=20,still=90,… (Bench.Pilot; пустой — значения по умолчанию)
    pub fn pilot_flag(&self) -> String {
        let conf: Vec<String> = self.pilot.iter().map(|(k, v)| format!("{k}={v}")).collect();
        format!("-Dhonoka.pilot={}", if conf.is_empty() { "settle=20".into() } else { conf.join(",") })
    }
}

/// options.txt 26.4.1 («ключ:значение»): заменить названные ключи.
pub fn patch_options(text: &str, opts: &BTreeMap<String, String>) -> String {
    let mut s = String::new();
    for l in text.lines() {
        if !l.is_empty() && !opts.contains_key(l.split(':').next().unwrap_or("")) {
            s += l;
            s.push('\n');
        }
    }
    for (k, v) in opts {
        s += &format!("{k}:{v}\n");
    }
    s
}

/// `--play`: прогон пилотом (W2-perf, -Dhonoka.pilot) под входом, сохранённым окном; ждёт «[pilot] конец», печатает
/// строки [pilot]. options.txt меняется только на прогон.
fn play(paths: &Paths, av: &[String]) -> Res<i32> {
    let a = play_args(av)?;
    let ses = crate::remember::Store::new(&paths.root)
        .session()
        .ok_or("в лаунчере ещё не вошли в аккаунт — войдите в окне Cadance26")?;
    let p = Shared::default();
    let (mut c, verify) = crate::play::game_command_with(&p, paths, &ses, |o| {
        o.auto = a.auto;
        if let Some(g) = &a.gc {
            o.gc = g.clone();
        }
        o.extra.retain(|f| !f.starts_with("-Dhonoka.pilot="));
        o.extra.push(a.pilot_flag());
        o.extra.extend(a.jvm.iter().cloned());
    })?;
    let of = paths.game().join("options.txt");
    let keep = paths.game().join("options.txt.pilot");
    if keep.is_file() {
        std::fs::rename(&keep, &of).map_err(|e| e.to_string())?; // прошлый прогон оборвался
    }
    if !a.opts.is_empty() {
        let was = std::fs::read_to_string(&of).unwrap_or_default();
        std::fs::write(&keep, &was).map_err(|e| e.to_string())?;
        std::fs::write(&of, patch_options(&was, &a.opts)).map_err(|e| e.to_string())?;
    }
    let r = (|| {
        let (out, log) = crate::home::game_log(paths)?;
        let err = out.try_clone().map_err(|e| e.to_string())?;
        c.stdout(out).stderr(err);
        let mut g = c.spawn().map_err(|e| format!("не запустить Java: {e}"))?;
        drop(verify);
        say(&format!("игра запущена: {} {:?} {:?}", a.pilot_flag(), a.opts, a.jvm));
        let r = watch(&mut g, &log, a.minutes);
        if matches!(g.try_wait(), Ok(None)) {
            let _ = g.kill();
            let _ = g.wait();
        }
        r
    })();
    if keep.is_file() {
        let _ = std::fs::rename(&keep, &of);
    }
    let code = r?;
    if let Some(f) = newest(&paths.game().join("honoka-bench")) {
        say(&format!("отчёт замера: {}", f.display()));
    }
    Ok(code)
}

/// Ждать конца: игра закрылась, написала «[pilot] конец» (даём 20 с закрыться) или вышло время. Строки [pilot] — в вывод.
fn watch(g: &mut std::process::Child, log: &Path, minutes: u64) -> Res<i32> {
    let end = Instant::now() + Duration::from_secs(minutes * 60);
    let (mut seen, mut done_at, mut failed) = (0u64, None, false);
    loop {
        std::thread::sleep(Duration::from_millis(500));
        let (text, len) = grow(log, seen);
        seen = len;
        for l in text.lines().filter_map(|l| l.find("[pilot]").map(|i| &l[i..])) {
            say(l);
            failed |= l.starts_with("[pilot] ОШИБКА");
            if l.starts_with("[pilot] конец") {
                done_at.get_or_insert_with(Instant::now);
            }
        }
        if let Ok(Some(st)) = g.try_wait() {
            if done_at.is_some() {
                return Ok(failed as i32);
            }
            return Err(format!("игра закрылась раньше времени, код {:?} (журнал {})", st.code(), log.display()));
        }
        if done_at.is_some_and(|t| t.elapsed() > Duration::from_secs(20)) {
            return Ok(failed as i32);
        }
        if Instant::now() > end {
            return Err(format!("прогон не уложился в {minutes} мин"));
        }
    }
}

/// Новое в журнале с позиции from (целыми строками): (текст, новая позиция).
fn grow(log: &Path, from: u64) -> (String, u64) {
    let mut b = Vec::new();
    if let Ok(mut f) = std::fs::File::open(log) {
        let _ = f.seek(SeekFrom::Start(from));
        let _ = f.read_to_end(&mut b);
    }
    let cut = b.iter().rposition(|&x| x == b'\n').map_or(0, |i| i + 1);
    (String::from_utf8_lossy(&b[..cut]).into_owned(), from + cut as u64)
}

fn newest(dir: &Path) -> Option<std::path::PathBuf> {
    std::fs::read_dir(dir)
        .ok()?
        .flatten()
        .filter_map(|e| Some((e.metadata().ok()?.modified().ok()?, e.path())))
        .max_by_key(|x| x.0)
        .map(|x| x.1)
}

fn say(s: &str) {
    use std::io::Write;
    println!("[play] {s}");
    let _ = std::io::stdout().flush();
}

/// Образцы карточек (как Trouble.test 1.8.9): (вид, текст, ожидаемый заголовок).
pub const SAMPLES: [(&str, &str, &str); 12] = [
    ("err", "запись: There is not enough space on the disk. (os error 112)", "Нет места на диске"),
    ("err", "сайт Mojang не найден (DNS) — x — https://piston-meta.mojang.com/a.json", "Нет интернета или сайт Mojang недоступен"),
    ("err", "проверь дату на ПК и антивирус — invalid peer certificate — https://x", "Не проверить сайт загрузки"),
    ("err", "после скачивания нет java: C:/x/bin/javaw.exe", "Не запустилась Java"),
    ("err", "нет загрузчика loader26 — соберите loader26", "Нет загрузчика игры"),
    ("err", "Проверьте адрес и порт", "Неверный адрес сервера"),
    ("run", "java.lang.OutOfMemoryError: Java heap space", "Игре не хватило памяти"),
    ("run", "# Problematic frame:\n# C  [nvoglv64.DLL+0xd55bd0]", "Сбой драйвера видеокарты"),
    ("run", "Could not reserve enough space for 4194304KB object heap", "На компьютере мало свободной памяти"),
    ("run", "GLFW error 65542: WGL: The driver does not appear to support OpenGL", "Видеокарта не дала запустить игру"),
    ("run", "java.lang.UnsatisfiedLinkError: Failed to locate library: lwjgl.dll", "Не загрузились библиотеки игры"),
    ("run", "Error: Could not find or load main class net.minecraft.client.main.Main", "Файлы игры повреждены"),
];

/// `--trouble-test`: карточки на образцах и пробный отчёт; код выхода — число неверных.
fn trouble_test(paths: &Paths) -> Res<i32> {
    let mut bad = 0;
    for (kind, text, want) in SAMPLES {
        let got = if kind == "err" { Some(crate::trouble::from_error(text)) } else { crate::trouble::find(kind, text) };
        let title = got.as_ref().map_or("нет", |t| t.title.as_str());
        let ok = title == want;
        bad += !ok as i32;
        println!("{}{} → {title}", if ok { "верно: " } else { "НЕВЕРНО: " }, text.lines().last().unwrap_or(""));
    }
    let r = crate::report::report(paths, &["строка".into()], &format!("Cadance26, выпуск {} (--trouble-test)\n", upd26::build()), &[])?;
    println!("отчёт: {} {}", r.display(), r.metadata().map(|m| m.len()).unwrap_or(0));
    Ok(bad)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn v(s: &str) -> Vec<String> {
        s.split_whitespace().map(String::from).collect()
    }

    #[test]
    fn args() {
        let a = play_args(&v("--still 30 --turn 20 --minutes 5 --opt renderDistance=12 --jvm -Xmx3000M --gc g1 --auto 1")).unwrap();
        assert_eq!(a.pilot_flag(), "-Dhonoka.pilot=still=30,turn=20");
        assert_eq!((a.minutes, a.jvm.as_slice(), a.gc.as_deref(), a.auto), (5, &["-Xmx3000M".to_string()][..], Some("g1"), true));
        assert_eq!(play_args(&[]).unwrap().pilot_flag(), "-Dhonoka.pilot=settle=20");
        assert!(!play_args(&[]).unwrap().auto);
        for bad in ["--still", "--still x", "--jvm -javaagent:x.jar", "--jvm -Dx=1", "--opt =1", "--gc cms", "--what 1"] {
            assert!(play_args(&v(bad)).is_err(), "{bad}");
        }
    }

    #[test]
    fn options() {
        let o = BTreeMap::from([("renderDistance".to_string(), "4".to_string())]);
        assert_eq!(patch_options("lang:ru_ru\nrenderDistance:12\n", &o), "lang:ru_ru\nrenderDistance:4\n");
    }

    #[test]
    fn samples() {
        for (kind, text, want) in SAMPLES {
            let t = if kind == "err" { Some(crate::trouble::from_error(text)) } else { crate::trouble::find(kind, text) };
            assert_eq!(t.map(|t| t.title), Some(want.to_string()), "{text}");
        }
    }

    #[test]
    fn verify_swaps_main() {
        let mut c = Command::new("C:/j/bin/javaw.exe");
        c.args(["-Xmx1G", "-Dlog4j.configurationFile=x.xml", "-cp", "a.jar", "net.minecraft.client.main.Main", "--username", "x"]).env("HOKA26_HOSTS", "h");
        let v = verify_command(&c).unwrap();
        let a: Vec<_> = v.get_args().map(|a| a.to_string_lossy().into_owned()).collect();
        assert_eq!(a, ["-Xmx1G", "-cp", "a.jar", "honoka.loader26.ClientBootCheck", "--username", "x"]);
        assert!(v.get_envs().any(|(k, _)| k == "HOKA26_HOSTS"));
        assert!(verify_command(&Command::new("java")).is_err());
    }
}
