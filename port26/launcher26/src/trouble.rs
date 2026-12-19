//! Понятные ошибки (как launcher/src/trouble.rs 1.8.9, docs/LAUNCHER-ERRORS.md): что случилось и что делать — по таблице
//! assets/troubles26.txt. Карточка: заголовок, совет, кнопки (действие + «Собрать отчёт»).
use crate::install::Paths;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::time::SystemTime;

const TABLE: &str = include_str!("../assets/troubles26.txt");
/// Вход в мир: загрузчик печатает это в вывод игры (loader26 Join.java).
pub const JOINED: &[u8] = b"[mc189] JOINED";

#[derive(Debug, PartialEq, Clone)]
pub struct Trouble {
    pub title: String,
    pub text: String,
    /// repair | settings | - (только отчёт)
    pub action: String,
}

impl Trouble {
    /// Кнопки карточки: (действие, подпись). Отчёт — всегда.
    pub fn buttons(&self) -> Vec<(&'static str, &'static str)> {
        let mut b = Vec::new();
        match self.action.as_str() {
            "repair" => b.push(("repair", "Проверить файлы")),
            "settings" => b.push(("settings", "Открыть настройки")),
            _ => {}
        }
        b.push(("report", "Собрать отчёт"));
        b
    }
}

pub(crate) fn find(kind: &str, s: &str) -> Option<Trouble> {
    let l = s.to_lowercase();
    TABLE.lines().filter(|r| !r.starts_with('#') && !r.is_empty()).find_map(|r| {
        let c: Vec<&str> = r.split('\t').collect();
        (c.len() == 5 && c[0] == kind && c[4].split(" ;; ").any(|n| l.contains(n))).then(|| Trouble {
            title: c[2].into(),
            text: c[3].into(),
            action: c[1].into(),
        })
    })
}

/// Не скачалось или не запустилось.
pub fn from_error(e: &str) -> Trouble {
    find("err", e).unwrap_or(Trouble {
        title: "Не получилось подготовить игру".into(),
        text: "Нажми «Проверить файлы». Если не помогло — собери отчёт и пришли его нам.".into(),
        action: "repair".into(),
    })
}

/// Игра закрылась: None — сама или игроком; иначе что это было. code — код выхода, joined — вошла ли в мир,
/// started — когда запущена (отчёты о сбое старше — не про этот запуск).
pub fn from_game(paths: &Paths, code: Option<i32>, joined: bool, started: SystemTime) -> Option<Trouble> {
    let log = tail(&paths.game_log(), 200_000);
    let fresh = |f: &PathBuf| f.metadata().and_then(|m| m.modified()).is_ok_and(|t| t >= started);
    let dumps: Vec<PathBuf> = crashes(paths).into_iter().chain(hs_errs(paths)).filter(fresh).collect();
    let crashed = !dumps.is_empty() || log.contains("Game crashed!") || log.contains("A fatal error has been detected by the Java");
    if !crashed && (joined || code == Some(0)) {
        return None;
    }
    // сначала сам отчёт о сбое: в журнале бывают чужие безобидные ошибки
    for f in &dumps {
        if let Some(t) = find("run", &head(f, 12_000)) {
            return Some(t);
        }
    }
    if dumps.is_empty() {
        if let Some(t) = find("run", &last(&log, 12_000)) {
            return Some(t);
        }
    }
    Some(Trouble {
        title: if joined { "Игра закрылась с ошибкой" } else { "Игра не запустилась" }.into(),
        text: "Запусти ещё раз. Если повторится — собери отчёт и пришли его нам.".into(),
        action: "-".into(),
    })
}

/// Ждать конца игры, отмечая вход в мир (метку JOINED в журнале вывода). set — строка состояния для окна.
/// Возвращает (код выхода, вошла ли).
pub fn watch(mut child: std::process::Child, log: &Path, set: impl Fn(String)) -> (Option<i32>, bool) {
    let mut seen = 0usize;
    let mut joined = false;
    loop {
        std::thread::sleep(std::time::Duration::from_millis(if joined { 1000 } else { 500 }));
        let closed = !matches!(child.try_wait(), Ok(None));
        if !joined {
            if let Ok(b) = std::fs::read(log) {
                let from = seen.saturating_sub(JOINED.len());
                if b.len() > from && b[from..].windows(JOINED.len()).any(|w| w == JOINED) {
                    joined = true;
                    set("Вы подключены, приятной игры!".to_string());
                }
                seen = b.len();
            }
        }
        if closed {
            set(String::new());
            return (child.wait().ok().and_then(|s| s.code()), joined);
        }
    }
}

pub(crate) fn last(s: &str, n: usize) -> String {
    let mut i = s.len().saturating_sub(n);
    while !s.is_char_boundary(i) {
        i += 1;
    }
    s[i..].into()
}

fn head(p: &Path, n: u64) -> String {
    let mut b = Vec::new();
    let _ = std::fs::File::open(p).and_then(|f| f.take(n).read_to_end(&mut b));
    String::from_utf8_lossy(&b).into_owned()
}

pub(crate) fn tail(p: &Path, n: u64) -> String {
    let mut b = Vec::new();
    if let Ok(mut f) = std::fs::File::open(p) {
        let len = f.metadata().map(|m| m.len()).unwrap_or(0);
        let _ = f.seek(SeekFrom::Start(len.saturating_sub(n)));
        let _ = f.take(n).read_to_end(&mut b);
    }
    String::from_utf8_lossy(&b).into_owned()
}

/// Файлы папки, свежие — первыми (до трёх).
fn newest(dir: PathBuf, ok: impl Fn(&str) -> bool) -> Vec<PathBuf> {
    let mut v: Vec<(SystemTime, PathBuf)> = std::fs::read_dir(dir)
        .into_iter()
        .flatten()
        .flatten()
        .filter(|e| ok(&e.file_name().to_string_lossy()))
        .filter_map(|e| Some((e.metadata().ok()?.modified().ok()?, e.path())))
        .collect();
    v.sort_by(|a, b| b.0.cmp(&a.0));
    v.into_iter().map(|x| x.1).take(3).collect()
}

pub(crate) fn crashes(p: &Paths) -> Vec<PathBuf> {
    newest(p.game().join("crash-reports"), |n| n.ends_with(".txt"))
}

pub(crate) fn hs_errs(p: &Paths) -> Vec<PathBuf> {
    newest(p.game(), |n| n.starts_with("hs_err"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    #[test]
    fn words() {
        for (e, t) in [
            ("запись: There is not enough space on the disk. (os error 112)", "Нет места на диске"),
            ("сайт Mojang не найден (DNS) — x — https://piston-meta.mojang.com/a.json", "Нет интернета или сайт Mojang недоступен"),
            ("проверь дату на ПК и антивирус — invalid peer certificate — https://x", "Не проверить сайт загрузки"),
            ("после скачивания нет java: C:/x/bin/javaw.exe", "Не запустилась Java"),
            ("нет загрузчика loader26 — соберите loader26", "Нет загрузчика игры"),
            ("Проверьте адрес и порт", "Неверный адрес сервера"),
            ("индекс ресурсов: json EOF while parsing", "Файлы игры повреждены"),
            ("что-то новое", "Не получилось подготовить игру"),
        ] {
            assert_eq!(from_error(e).title, t, "{e}");
        }
        assert!(TABLE.lines().filter(|l| !l.starts_with('#') && !l.is_empty()).all(|l| l.split('\t').count() == 5));
    }

    /// Образцы: crash-report и hs_err 1.8.9 (приметы те же) и придуманные для 26.4.1 (LWJGL 3, GLFW, Java 25).
    #[test]
    fn samples() {
        let s = [
            // 1.8.9: OptiFine/LWJGL 2 — нехватка памяти в отчёте о сбое
            ("---- Minecraft Crash Report ----\n// Shall we play a game?\nTime: 12.12.25 21:04\nDescription: Unexpected error\n\njava.lang.OutOfMemoryError: Java heap space\n\tat java.util.Arrays.copyOf(Arrays.java:3332)\n\tat net.minecraft.client.Minecraft.run(Minecraft.java:421)", "Игре не хватило памяти", "settings"),
            // 1.8.9 hs_err: драйвер NVIDIA
            ("#\n# A fatal error has been detected by the Java Runtime Environment:\n#\n#  EXCEPTION_ACCESS_VIOLATION (0xc0000005) at pc=0x000000006a8e5bd0, pid=1234, tid=5678\n#\n# Problematic frame:\n# C  [nvoglv64.DLL+0xd55bd0]\n", "Сбой драйвера видеокарты", "-"),
            // 1.8.9: мало ОЗУ у ПК
            ("Error occurred during initialization of VM\nCould not reserve enough space for 4194304KB object heap\n", "На компьютере мало свободной памяти", "settings"),
            // 26.4.1: GLFW без OpenGL (старый драйвер Intel)
            ("[21:00:01] [Render thread/ERROR]: GLFW error 65542: WGL: The driver does not appear to support OpenGL\n---- Minecraft Crash Report ----\nDescription: Initializing game\n\njava.lang.IllegalStateException: GLFW error before init: [0x10007]Requested OpenGL version 3.2, got version 1.1", "Видеокарта не дала запустить игру", "-"),
            // 26.4.1 hs_err: драйвер Intel в Java 25
            ("# A fatal error has been detected by the Java Runtime Environment:\n#  EXCEPTION_ACCESS_VIOLATION (0xc0000005) at pc=0x00007ffb1c2d1a20\n# JRE version: OpenJDK Runtime Environment Microsoft-11371464 (25.0.1+8)\n# Problematic frame:\n# C  [ig9icd64.dll+0x81a20]\n\nDynamic libraries:\n0x00007ffb lwjgl.dll\n", "Сбой драйвера видеокарты", "-"),
            // 26.4.1: LWJGL 3 не нашёл свои natives
            ("java.lang.UnsatisfiedLinkError: Failed to locate library: lwjgl.dll\n\tat org.lwjgl.system.Library.loadSystem(Library.java:197)", "Не загрузились библиотеки игры", "repair"),
            // 26.4.1: испорченный client.jar
            ("Error: Could not find or load main class net.minecraft.client.main.Main\nCaused by: java.lang.ClassNotFoundException: net.minecraft.client.main.Main", "Файлы игры повреждены", "repair"),
            // 26.4.1: прямой буфер LWJGL (MemoryUtil) — память ПК
            ("java.lang.OutOfMemoryError: Direct buffer memory\n\tat org.lwjgl.system.MemoryUtil.memAlloc", "На компьютере мало свободной памяти", "settings"),
            ("# C  [OpenAL.dll+0x1234]\n# C  [soft_oal.dll+0x9]", "Звук остановил игру", "-"),
        ];
        for (text, title, act) in s {
            let t = find("run", text).unwrap_or_else(|| panic!("нет приметы: {text}"));
            assert_eq!((t.title.as_str(), t.action.as_str()), (title, act), "{text}");
        }
        assert!(find("run", "[22:00] [Render thread/INFO]: Backend library: LWJGL version 3.3.3").is_none());
        let t = from_error("sha1 не совпал");
        assert_eq!(t.buttons(), [("repair", "Проверить файлы"), ("report", "Собрать отчёт")]);
    }

    #[test]
    fn game_closed() {
        let root = std::env::temp_dir().join(format!("cadance26-trouble-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        let p = Paths { root: root.clone() };
        std::fs::create_dir_all(p.game().join("crash-reports")).unwrap();
        std::fs::create_dir_all(p.game().join("logs")).unwrap();
        let t0 = SystemTime::now() - Duration::from_secs(5);
        let log = p.game_log();
        std::fs::write(&log, "ok\n").unwrap();
        assert_eq!(from_game(&p, Some(0), false, t0), None); // закрыли сами
        assert_eq!(from_game(&p, Some(1), true, t0), None); // сняли задачу после входа
        assert_eq!(from_game(&p, Some(1), false, t0).unwrap().title, "Игра не запустилась"); // код до входа
        std::fs::write(&log, "Error occurred during initialization of VM\nCould not reserve enough space for object heap\n").unwrap();
        assert_eq!(from_game(&p, Some(1), false, t0).unwrap().title, "На компьютере мало свободной памяти");
        // безобидная ошибка в журнале не путает: смотрим сам отчёт о сбое
        std::fs::write(&log, "NoClassDefFoundError\nGame crashed!\n").unwrap();
        std::fs::write(p.game().join("crash-reports").join("crash-1.txt"), "java.lang.NullPointerException: x").unwrap();
        assert_eq!(from_game(&p, Some(255), true, t0).unwrap().title, "Игра закрылась с ошибкой");
        std::fs::write(p.game().join("hs_err_pid42.log"), "# Problematic frame:\n# C  [atio6axx.dll+0x1]\n").unwrap();
        assert_eq!(from_game(&p, Some(1), true, t0).unwrap().title, "Сбой драйвера видеокарты");
        // старый отчёт о сбое — не про этот запуск
        std::fs::write(&log, "ok\n").unwrap();
        assert_eq!(from_game(&p, Some(0), true, SystemTime::now() + Duration::from_secs(60)), None);
        let _ = std::fs::remove_dir_all(root);
    }
}
