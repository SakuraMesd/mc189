//! Окно без окна: переходы входа и регистрации, запуск с поддельной игрой (печатает JOINED и выходит с кодом 0 или 1),
//! снимки страниц.
use super::*;
use std::process::Command;
use std::time::Duration;

fn tmp(n: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("cadance26-ui-{n}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&d);
    std::fs::create_dir_all(&d).unwrap();
    d
}

/// Поддельная игра: команда оболочки вместо Java.
fn fake(script: &str) -> Command {
    if cfg!(windows) {
        let mut c = Command::new("cmd");
        c.args(["/C", script]);
        c
    } else {
        let mut c = Command::new("sh");
        c.args(["-c", &script.replace(" & exit /b ", "; exit ")]);
        c
    }
}

fn play(script: &str, n: &str) -> (Run, Vec<String>) {
    let root = tmp(n);
    let run = Run::default();
    run.busy.store(true, Ordering::SeqCst);
    let paths = Paths { root: root.clone() };
    let s = script.to_string();
    launch(&run, &paths, move |_| Ok((fake(&s), None)));
    let log = run.prog.lock().unwrap().log.clone();
    let _ = std::fs::remove_dir_all(&root);
    (run, log)
}

#[test]
fn joined_then_closed() {
    for code in [0, 1] {
        let (run, log) = play(&format!("echo [mc189] JOINED & exit /b {code}"), &format!("j{code}"));
        assert!(log.iter().any(|l| l == STARTED), "{log:?}");
        assert!(log.iter().any(|l| l == JOINED), "{log:?}");
        // вошла и закрылась (сама или с ошибкой после входа без отчёта о сбое) — карточки нет
        assert!(run.trouble.lock().unwrap().is_none(), "код {code}");
        assert!(!run.busy.load(Ordering::SeqCst) && !run.wait.load(Ordering::SeqCst));
        assert_eq!(run.prog.lock().unwrap().status, "");
    }
}

#[test]
fn not_joined() {
    let (run, log) = play("echo starting & exit /b 1", "nj");
    assert!(!log.iter().any(|l| l == JOINED));
    let t = run.trouble.lock().unwrap().clone().expect("карточка");
    assert_eq!(t.title, "Игра не запустилась");
    // сам закрыл до входа с кодом 0 — тоже без карточки
    let (run, _) = play("echo bye & exit /b 0", "nj0");
    assert!(run.trouble.lock().unwrap().is_none());
}

#[test]
fn start_failed() {
    let run = Run::default();
    run.busy.store(true, Ordering::SeqCst);
    let root = tmp("fail");
    launch(&run, &Paths { root: root.clone() }, |_| Err("нет загрузчика loader26".into()));
    assert!(!run.busy.load(Ordering::SeqCst));
    assert!(run.trouble.lock().unwrap().is_some());
    assert_eq!(run.prog.lock().unwrap().status, "");
    let _ = std::fs::remove_dir_all(&root);
}

fn app() -> App {
    let mut a = App::new(Paths { root: tmp("app") }, true);
    a.session = None;
    a.show_auth();
    a
}

#[test]
fn auth_flow() {
    let mut a = app();
    assert_eq!(a.screen, Screen::Auth);
    // ник с экрана входа переносится в регистрацию
    a.a_nick = "Steve_1 ".into();
    a.show_registration(true);
    assert_eq!((a.screen, a.r_nick.as_str()), (Screen::Register, "Steve_1"));
    a.do_register();
    assert_eq!(a.r_msg, "Заполни все поля.");
    a.r_pass = "secret1".into();
    a.r_repeat = "secret2".into();
    a.do_register();
    assert_eq!(a.r_msg, "Пароли не совпадают.");
    assert!(a.asking.is_none());
    // ответ базы: зарегистрирован — сразу вход на главную
    a.asking = Some((true, std::thread::spawn(|| Ok(Session { nick: "Steve_1".into(), key: "k".into() }))));
    while !a.asking.as_ref().unwrap().1.is_finished() {
        std::thread::sleep(Duration::from_millis(5));
    }
    a.asked();
    assert_eq!((a.screen, a.page), (Screen::Main, "home"));
    assert_eq!(a.session.as_ref().unwrap().nick, "Steve_1");
    // ошибка входа — текст под полями
    a.show_auth();
    a.asking = Some((false, std::thread::spawn(|| Err(crate::remember::KEY_CHANGED.to_string()))));
    while !a.asking.as_ref().unwrap().1.is_finished() {
        std::thread::sleep(Duration::from_millis(5));
    }
    a.asked();
    assert_eq!((a.screen, a.a_msg.as_str()), (Screen::Auth, crate::remember::KEY_CHANGED));
    // смена пароля — из профиля и обратно
    a.screen = Screen::Main;
    a.page = "profile";
    a.show_change();
    assert!(a.changing && a.screen == Screen::Register);
    a.show_registration(false);
    assert_eq!((a.screen, a.page), (Screen::Main, "profile"));
}

/// Снимки всех страниц рисуются без окна; кнопка «Играть» и рамка — на месте.
#[test]
fn shots() {
    let d = tmp("shots");
    for page in ["auth", "register", "home", "trouble", "profile", "settings", "advanced"] {
        let f = d.join(format!("{page}.png"));
        shot_png(&f, page).unwrap();
        let im = image::open(&f).unwrap().to_rgb8();
        assert_eq!((im.width(), im.height()), (1180, 664));
        // угол окна — фон снимка (ступенчатая рамка), сам край — рамка
        assert_eq!(im.get_pixel(0, 0).0, [0x20, 0x20, 0x20]);
        assert_ne!(im.get_pixel(2, 300).0, [0x20, 0x20, 0x20]);
    }
    let home = image::open(d.join("home.png")).unwrap().to_rgb8();
    let c = home.get_pixel(320, 560).0; // светло-голубая кнопка «Играть»
    assert!(c[2] > 200 && c[0] > 80, "{c:?}");
    let _ = std::fs::remove_dir_all(&d);
}
