//! C API так, как его зовёт окно Mac (Swift): указатели на строки, JSON в ответ, события в callback. Поддельная база
//! аккаунтов (accounts::stub), ключи — в памяти (не связка ключей и не хранилище Windows), игра — команда оболочки.
use super::*;
use crate::accounts::stub;
use std::collections::HashMap;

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
static MEM: std::sync::OnceLock<Mem> = std::sync::OnceLock::new();
fn mem_keys() -> Box<dyn Keys> {
    Box::new(MEM.get_or_init(Mem::default).clone())
}

static EVENTS: Mutex<Vec<Value>> = Mutex::new(Vec::new());
extern "C" fn on_event(user: *mut c_void, s: *const c_char) {
    assert_eq!(user as usize, 0x5eed, "user из cad_init");
    let v: Value = serde_json::from_str(&arg(s)).expect("событие — JSON");
    EVENTS.lock().unwrap().push(v);
}

fn c(s: &str) -> CString {
    CString::new(s).unwrap()
}

/// Ответ ядра → JSON (и освободить, как Swift).
fn take(p: *mut c_char) -> Value {
    assert!(!p.is_null());
    let v = serde_json::from_str(&arg(p)).expect("ответ — JSON");
    cad_free(p);
    v
}

fn wait_until(what: &str, f: impl Fn() -> bool) {
    let end = Instant::now() + Duration::from_secs(20);
    while !f() {
        assert!(Instant::now() < end, "не дождались: {what}");
        std::thread::sleep(Duration::from_millis(20));
    }
}

fn idle() -> bool {
    let s = take(cad_state());
    s["busy"] == json!(false) && s["wait"] == json!(false)
}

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

fn game(script: &'static str, delay_ms: u64) {
    *TEST_START.lock().unwrap() = Some(Box::new(move |p: &Shared| {
        install::log(p, "подготовка (поддельная)");
        std::thread::sleep(Duration::from_millis(delay_ms));
        Ok((fake(script), None))
    }));
}

#[test]
fn whole_window_flow() {
    let s = stub::get();
    let _g = stub::lock();
    *TEST_KEYS.lock().unwrap() = Some(mem_keys);
    std::env::set_var("CADANCE_UPD", "0"); // без сети к выпускам
    let root = std::env::temp_dir().join(format!("cadance26-capi-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&root);
    *s.status.lock().unwrap() = json!({"ok": true, "modes": [
        {"id": "sao", "name": "Лобби", "server": "127.0.0.1:25699", "online": 7},
        {"id": "cham", "name": "Хамелеон", "server": "127.0.0.1:25699", "go": "cham", "online": 1},
    ]});

    // до cad_init — ошибка, а не падение
    assert_eq!(take(cad_state())["ok"], json!(false));
    let v = take(cad_version());
    assert_eq!((v["version"].as_str(), v["abi"].as_u64()), (Some("26.4.1"), Some(ABI as u64)));

    let r = c(root.to_str().unwrap());
    let i = take(cad_init(r.as_ptr(), std::ptr::null(), Some(on_event), 0x5eed as *mut c_void));
    assert_eq!(i["ok"], json!(true), "{i}");
    assert!(i["session"].is_null());

    // без входа «Играть» не пускает
    assert_eq!(take(cad_play(c("{}").as_ptr()))["error"], json!(crate::remember::NO_SESSION));

    // регистрация → сразу вход; выход; вход запомненным ключом (пустой пароль)
    let (n, p1, p2) = (c("Capi_Mac"), c("secret1"), c("secret2"));
    assert_eq!(take(cad_register(n.as_ptr(), p1.as_ptr(), p2.as_ptr()))["error"], json!("Пароли не совпадают."));
    assert_eq!(take(cad_register(n.as_ptr(), p1.as_ptr(), std::ptr::null()))["error"], json!("Заполни все поля."));
    let reg = take(cad_register(n.as_ptr(), p1.as_ptr(), p1.as_ptr()));
    assert_eq!((reg["ok"].clone(), reg["nick"].clone()), (json!(true), json!("Capi_Mac")), "{reg}");
    let a = take(cad_accounts());
    assert_eq!((a["remembered"].clone(), a["session"].clone()), (json!(["capi_mac"]), json!("Capi_Mac")));
    assert_eq!(cad_has_key(c("capi_mac ").as_ptr()), 1);
    assert_eq!(cad_has_key(c("other").as_ptr()), 0);
    assert_eq!(take(cad_logout())["ok"], json!(true));
    assert!(take(cad_accounts())["session"].is_null());
    let wrong = take(cad_login(n.as_ptr(), c("badpass").as_ptr()));
    assert_eq!(wrong["ok"], json!(false), "{wrong}");
    assert_eq!(take(cad_login(n.as_ptr(), c("").as_ptr()))["nick"], json!("Capi_Mac"));
    // смена пароля
    let ch = take(cad_change_pass(p1.as_ptr(), c("secret3").as_ptr(), c("secret3").as_ptr()));
    assert_eq!(ch["msg"], json!("Пароль изменён."), "{ch}");

    // настройки слиянием: память к шагу 512, чужое поле не ломает
    let st = take(cad_settings_set(c(r#"{"mem_mb": 3000, "mem_auto": false, "gc": "g1", "gc_auto": false, "нет_такого": 1}"#).as_ptr()));
    assert_eq!((st["ok"].clone(), st["mem_mb"].clone(), st["view"]["mem"].clone(), st["view"]["gc"].clone()), (json!(true), json!(3072), json!(3072), json!("g1")), "{st}");
    assert_eq!(st["view"]["auto_text"], json!("Игра сама подберёт качество под этот компьютер"));
    assert_eq!(take(cad_settings_set(c(r#"{"effects": "low"}"#).as_ptr()))["view"]["effects"], json!("low"));
    assert_eq!(take(cad_settings_set(c("[1]").as_ptr()))["ok"], json!(false));
    assert_eq!(take(cad_settings_get())["nick"], json!("Capi_Mac"));

    // режимы — с базы (опрос сразу при cad_init)
    wait_until("режимы с базы", || take(cad_modes())["modes"][0]["online"] == json!(7));
    let m = take(cad_modes());
    assert_eq!((m["chosen"].clone(), m["modes"][1]["go"].clone()), (json!("sao"), json!("cham")));

    // герой: космонавт 64×64, кадр граней
    let (mut w, mut h, mut len) = (0u32, 0u32, 0usize);
    let px = cad_hero_texture(0, &mut w, &mut h, &mut len);
    assert!(!px.is_null() && (w, h, len) == (64, 64, 64 * 64 * 4));
    cad_free_bytes(px, len);
    assert!(cad_hero_texture(1, &mut w, &mut h, &mut len).is_null(), "плаща нет");
    assert_eq!(take(cad_hero_info()), json!({"own": false, "slim": false, "cape": false}));
    let mut buf = vec![0f32; 80 * QUAD];
    let nq = cad_hero_scene(0, 0, 0, 1.0, 0., 0., 195.5, 90.5, 575., 767., buf.as_mut_ptr(), 80);
    assert!(nq > 25 && nq < 60, "{nq}");
    assert_eq!(nq, cad_hero_scene(0, 0, 0, 1.0, 0., 0., 195.5, 90.5, 575., 767., std::ptr::null_mut(), 0));
    assert!(buf[..nq * QUAD].chunks(QUAD).all(|q| q[16] >= 0.6 && q[16] <= 1.0 && q[17] == 0.));
    let mut lk = [0f32; 2];
    cad_hero_look(900., 300., 195.5, 90.5, 575., 767., lk.as_mut_ptr());
    assert!(lk[0] > 0., "курсор справа — смотреть вправо");

    // «Играть»: вошла и закрылась — события состояния с «подключаемся» и «подключены», без карточки
    EVENTS.lock().unwrap().clear();
    game("echo [mc189] JOINED & exit /b 0", 400); // подготовка дольше шага тикера (120 мс): busy виден в событиях
    let pl = take(cad_play(c(r#"{"mode": "cham", "win": "10,20,1180,664"}"#).as_ptr()));
    assert_eq!(pl["ok"], json!(true), "{pl}");
    assert_eq!(take(cad_settings_get())["mode"], json!("cham"), "режим запомнен");
    assert_eq!(take(cad_play(c("{}").as_ptr()))["error"], json!("Подготовка уже идёт"));
    let b = take(cad_boot());
    assert_eq!(b["active"], json!(true), "{b}");
    assert!(b["portal"].as_f64().unwrap() < 1.);
    wait_until("игра закрылась", idle);
    wait_until("события дошли", || {
        let e = EVENTS.lock().unwrap();
        // строки состояния игры короткие (тикер может их пропустить) — в журнале они есть всегда
        e.iter().any(|e| e["ev"] == "log" && e["line"] == json!(play::JOINED))
            && e.iter().any(|e| e["ev"] == "log" && e["line"] == json!("подготовка (поддельная)"))
    });
    {
        let e = EVENTS.lock().unwrap();
        assert!(e.iter().any(|e| e["ev"] == "log" && e["line"] == json!(play::STARTED)), "{e:?}");
        assert!(e.iter().any(|e| e["ev"] == "state" && e["busy"] == json!(true)));
    }
    let s1 = take(cad_state());
    assert!(s1["trouble"].is_null(), "{s1}");
    assert_eq!(take(cad_boot())["active"], json!(false), "окно загрузки убрано по закрытии игры");

    // не вошла и упала — карточка с кнопками; крестик её убирает
    game("echo starting & exit /b 1", 0);
    assert_eq!(take(cad_play(c("{}").as_ptr()))["ok"], json!(true));
    wait_until("сбой", idle);
    let t = take(cad_state())["trouble"].clone();
    assert_eq!(t["title"], json!("Игра не запустилась"), "{t}");
    assert_eq!(t["buttons"].as_array().unwrap().last().unwrap()["id"], json!("report"));
    assert_eq!(take(cad_trouble_close())["ok"], json!(true));
    assert!(take(cad_state())["trouble"].is_null());

    // «Отмена» во время подготовки: Java не запускается, карточки нет
    game("echo [mc189] JOINED & exit /b 0", 400);
    assert_eq!(take(cad_play(c("{}").as_ptr()))["ok"], json!(true));
    assert_eq!(take(cad_cancel())["ok"], json!(true));
    wait_until("отмена", idle);
    let s2 = take(cad_state());
    assert_eq!((s2["status"].clone(), s2["trouble"].clone()), (json!(play::CANCELLED), Value::Null), "{s2}");
    assert_eq!(take(cad_cancel())["ok"], json!(false), "нечего отменять");

    // отчёт без ключей
    let rp = take(cad_report());
    assert_eq!(rp["ok"], json!(true), "{rp}");
    assert!(Path::new(rp["file"].as_str().unwrap()).is_file());
    assert!(take(cad_log(5))["lines"].as_array().unwrap().len() <= 5);

    // самообновление Mac через C API: без сети — нечего; итог прошлой замены — один раз; поставить нескачанное — отказ
    let st = take(cad_mac_state());
    assert!(st["ok"] == json!(true) && st["staged"].is_null() && st["last"].is_null(), "{st}");
    let mdir = root.join("upd26").join("mac");
    std::fs::create_dir_all(&mdir).unwrap();
    std::fs::write(mdir.join("result"), "fail 50 подпись копии не сошлась").unwrap();
    let st = take(cad_mac_state());
    assert_eq!((st["last"]["ok"].clone(), st["last"]["build"].clone()), (json!(false), json!(50)), "{st}");
    assert!(take(cad_mac_state())["last"].is_null());
    extern "C" fn no_progress(_: *mut c_void, _: u64, _: u64) {}
    let d = take(cad_mac_download(Some(no_progress), std::ptr::null_mut()));
    assert_eq!(d["ok"], json!(false), "{d}");
    let bad = c("Cadance26");
    assert!(take(cad_mac_apply(bad.as_ptr()))["error"].as_str().unwrap().contains("путь"));
    assert_eq!(take(cad_mac_check())["ok"], json!(false));

    // забыть: ключ стёрт
    assert_eq!(take(cad_logout())["ok"], json!(true));
    assert_eq!(take(cad_forget(n.as_ptr()))["ok"], json!(true));
    assert_eq!(cad_has_key(n.as_ptr()), 0);

    // новости через C API: поддельный сайт, ответ — JSON со списком; сайт пропал — сохранённая копия
    let (base, pages) = crate::news::fake::serve();
    pages.lock().unwrap().push(("/news.json".into(), 200, r#"{"v":1,"items":[{"title":"Т","when":"20 декабря"}]}"#.into()));
    std::env::set_var("CADANCE_NEWS", format!("{base}/news.json"));
    let nw = take(cad_news());
    assert_eq!((nw["ok"].clone(), nw["source"].clone(), nw["items"][0]["title"].clone()), (json!(true), json!("net"), json!("Т")), "{nw}");
    pages.lock().unwrap().clear();
    assert_eq!(take(cad_news())["source"], json!("cache"));
    std::env::remove_var("CADANCE_NEWS");

    *TEST_START.lock().unwrap() = None;
    *s.status.lock().unwrap() = json!({"ok": true, "modes": []});
    // остановить фоновые потоки этого ядра
    GEN.fetch_add(1, Ordering::SeqCst);
    *CORE.lock().unwrap() = None;
    std::env::remove_var("CADANCE_UPD");
    let _ = std::fs::remove_dir_all(&root);
}

#[test]
fn mac_update_entry() {
    let sha = "ab".repeat(32);
    let l = json!({"app": {"build": 44}, "loader_build": "l7", "app_mac": {"build": 45, "url": "https://mc-ru.org/Cadance26.dmg", "sha256": sha, "size": 9}});
    let v = mac_update(&l, 44);
    assert_eq!((v["newer"].clone(), v["mac"]["build"].clone(), v["latest"].clone()), (json!(true), json!(45), json!(44)));
    assert_eq!(v["mac"]["sha256"], json!(sha));
    assert_eq!(mac_update(&l, 45)["newer"], json!(false));
    for bad in ["http://mc-ru.org/x.dmg", "https://a b/x.dmg"] {
        let l = json!({"app_mac": {"build": 99, "url": bad, "sha256": sha, "size": 9}});
        assert!(mac_update(&l, 1)["mac"].is_null(), "{bad}");
    }
    // без sha256 и размера самообновление невозможно — записи нет
    assert!(mac_update(&json!({"app_mac": {"build": 99, "url": "https://mc-ru.org/x.dmg"}}), 1)["mac"].is_null());
    assert!(mac_update(&json!({}), 1)["mac"].is_null());
}
