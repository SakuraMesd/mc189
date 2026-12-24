//! C API ядра для окна Mac на Swift (port26/mac-app; заголовок port26/mac-app/core/cadance_core.h — менять вместе).
//!
//! Правила (ABI 1, только дописывать):
//! - строки на входе — UTF-8 с нулём в конце (NULL = пустая); на выходе — JSON, освобождать `cad_free`;
//! - `cad_init` — первым; повторный вызов заменяет ядро (проверки);
//! - долгие вызовы (вход, регистрация, отчёт, проверка обновлений) блокируют — звать не из главного потока;
//! - `cad_play` и `cad_repair` сразу возвращаются, ход — событиями в callback (из фонового потока! окну — перейти в
//!   главный) и снимком `cad_state`: `{"ev":"state",...}` при изменении, `{"ev":"log","line":...}` — новые строки
//!   журнала, `{"ev":"notice","text":...}` — самообновление;
//! - пароли не хранятся: ключ (PBKDF2) — в связке ключей macOS (remember.rs, служба Cadance26).
use crate::hero::{self, Pos2, Rect, Vec2};
use crate::install::{self, Paths, Res, Shared};
use crate::modes::{self, Mode};
use crate::play::{self, Hooks, Run};
use crate::remember::{Keyring, Keys, Session, Store};
use crate::settings::{self, Machine, Settings};
use crate::trouble::Trouble;
use crate::{effects, macupd, skin, splash};
use serde_json::{json, Value};
use std::ffi::{c_char, c_void, CStr, CString};
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// Номер C API: меняется только при несовместимой правке (тогда — и в cadance_core.h, и в Swift).
pub const ABI: u32 = 1;

/// Событие окну: user — что передали в cad_init, json — строка события (действует только на время вызова).
pub type Callback = Option<extern "C" fn(user: *mut c_void, json: *const c_char)>;

#[derive(Default)]
pub struct Mac {
    cb: Mutex<Option<(extern "C" fn(*mut c_void, *const c_char), usize)>>,
    /// «Отмена»: Java не запускать, когда подготовка кончится
    cancel: AtomicBool,
    /// часы окна загрузки (splash.rs), пока оно на экране
    boot: Mutex<Option<splash::Clock>>,
}

impl Mac {
    fn emit(&self, v: &Value) {
        let cb = *self.cb.lock().unwrap();
        if let Some((f, user)) = cb {
            if let Ok(s) = CString::new(v.to_string()) {
                f(user as *mut c_void, s.as_ptr());
            }
        }
    }
}

impl Hooks for Mac {
    fn ended(&self) {
        *self.boot.lock().unwrap() = None;
    }
}

struct Core {
    paths: Paths,
    run: Arc<Run<Mac>>,
    modes: Arc<Mutex<Vec<Mode>>>,
    session: Mutex<Option<Session>>,
    /// номер ядра: фоновые потоки прежнего (после повторного cad_init) заканчиваются
    gen: u64,
}

static CORE: Mutex<Option<Arc<Core>>> = Mutex::new(None);
static GEN: AtomicU64 = AtomicU64::new(0);

fn core() -> Option<Arc<Core>> {
    CORE.lock().unwrap().clone()
}

#[cfg(test)]
pub(crate) static TEST_KEYS: Mutex<Option<fn() -> Box<dyn Keys>>> = Mutex::new(None);
#[cfg(test)]
type Start = Box<dyn Fn(&Shared) -> Res<(Command, Option<install::VerifyLater>)> + Send + Sync>;
#[cfg(test)]
pub(crate) static TEST_START: Mutex<Option<Start>> = Mutex::new(None);

fn keys() -> Box<dyn Keys> {
    #[cfg(test)]
    if let Some(f) = *TEST_KEYS.lock().unwrap() {
        return f();
    }
    Box::new(Keyring)
}

impl Core {
    fn store(&self) -> Store {
        Store::with(&self.paths.root, keys())
    }
    fn settings(&self) -> Settings {
        Settings::load(&self.paths)
    }
}

// ---------------------------------------------------------------- строки

fn arg(p: *const c_char) -> String {
    if p.is_null() {
        return String::new();
    }
    // SAFETY: вызывающий передаёт строку с нулём в конце (правило заголовка)
    unsafe { CStr::from_ptr(p) }.to_string_lossy().into_owned()
}

fn out(v: Value) -> *mut c_char {
    CString::new(v.to_string()).unwrap_or_default().into_raw()
}

fn err(e: impl Into<String>) -> Value {
    json!({"ok": false, "error": e.into()})
}

/// Вызов без паники через границу C: паника — ответ с ошибкой.
fn guard(f: impl FnOnce() -> Value) -> *mut c_char {
    match std::panic::catch_unwind(std::panic::AssertUnwindSafe(f)) {
        Ok(v) => out(v),
        Err(_) => out(err("внутренняя ошибка лаунчера")),
    }
}

fn with_core(f: impl FnOnce(&Arc<Core>) -> Value) -> *mut c_char {
    guard(|| match core() {
        Some(c) => f(&c),
        None => err("ядро не запущено (cad_init)"),
    })
}

/// Освободить строку, которую вернуло ядро.
#[no_mangle]
pub extern "C" fn cad_free(s: *mut c_char) {
    if !s.is_null() {
        // SAFETY: строка выдана CString::into_raw в out()
        drop(unsafe { CString::from_raw(s) });
    }
}

/// Освободить картинку cad_hero_texture.
#[no_mangle]
pub extern "C" fn cad_free_bytes(p: *mut u8, len: usize) {
    if !p.is_null() {
        // SAFETY: выдано Box<[u8]> длиной len в cad_hero_texture
        drop(unsafe { Box::from_raw(std::ptr::slice_from_raw_parts_mut(p, len)) });
    }
}

// ---------------------------------------------------------------- запуск ядра

/// {"version":"26.4.1","build":N,"abi":1}
#[no_mangle]
pub extern "C" fn cad_version() -> *mut c_char {
    guard(|| json!({"version": install::VERSION, "build": upd26::build(), "abi": ABI}))
}

/// Запустить ядро. root — папка данных (NULL/пусто — ~/Library/Application Support/Cadance26); resources — папка
/// ресурсов приложения (Contents/Resources: там loader26/loader26.jar и loader26/lib). Ответ: {"ok","root","game",
/// "session":ник|null,"nick"}.
#[no_mangle]
pub extern "C" fn cad_init(root: *const c_char, resources: *const c_char, cb: Callback, user: *mut c_void) -> *mut c_char {
    let (root, res, user) = (arg(root), arg(resources), user as usize);
    guard(move || {
        let paths = if root.is_empty() {
            match Paths::new() {
                Ok(p) => p,
                Err(e) => return err(e),
            }
        } else {
            Paths { root: PathBuf::from(root) }
        };
        if !res.is_empty() {
            let _ = install::BUNDLED_LOADER.set(Path::new(&res).join("loader26").join("loader26.jar"));
        }
        let _ = std::fs::create_dir_all(&paths.root);
        let gen = GEN.fetch_add(1, Ordering::SeqCst) + 1;
        let run: Arc<Run<Mac>> = Arc::new(Run::default());
        *run.ui.cb.lock().unwrap() = cb.map(|f| (f, user));
        let modes = modes::poll(paths.root.clone(), run.wait.clone());
        let store = Store::with(&paths.root, keys());
        let session = store.session();
        let c = Arc::new(Core { paths: paths.clone(), run, modes, session: Mutex::new(session.clone()), gen });
        *CORE.lock().unwrap() = Some(c.clone());
        ticker(c.clone());
        // при открытии — выпуски и загрузчик для «Играть» (FAST-START26), потом — нет ли нового приложения
        let bg = c.clone();
        std::thread::spawn(move || {
            if bg.settings().fast() {
                play::prefetch(&bg.paths.root);
            }
            if let Ok(u) = update_info(&bg.paths) {
                if u["newer"] == json!(true) {
                    let t = format!("Вышел новый лаунчер (выпуск {})", u["mac"]["build"]);
                    *bg.run.notice.lock().unwrap() = t.clone();
                    bg.run.ui.emit(&json!({"ev": "notice", "text": t, "update": u}));
                }
            }
        });
        let s = c.settings();
        json!({"ok": true, "root": paths.root, "game": paths.game(), "session": session.map(|s| s.nick), "nick": s.nick})
    })
}

/// Фоном раз в 120 мс: изменилось состояние — событие "state", новые строки журнала — "log".
fn ticker(c: Arc<Core>) {
    std::thread::spawn(move || {
        let (mut last, mut lines) = (String::new(), 0usize);
        while GEN.load(Ordering::SeqCst) == c.gen {
            let st = state(&c);
            let s = st.to_string();
            if s != last {
                last = s;
                let mut e = st;
                e["ev"] = "state".into();
                c.run.ui.emit(&e);
            }
            let new: Vec<String> = {
                let g = c.run.prog.lock().unwrap();
                let n = g.log.len();
                let v = if n > lines { g.log[lines..].to_vec() } else { vec![] };
                lines = n;
                v
            };
            for l in new {
                c.run.ui.emit(&json!({"ev": "log", "line": l}));
            }
            std::thread::sleep(Duration::from_millis(120));
        }
    });
}

fn trouble_json(t: &Trouble) -> Value {
    let b: Vec<Value> = t.buttons().into_iter().map(|(id, l)| json!({"id": id, "label": l})).collect();
    json!({"title": t.title, "text": t.text, "action": t.action, "buttons": b})
}

fn state(c: &Core) -> Value {
    let r = &c.run;
    let (done, total) = {
        let g = r.prog.lock().unwrap();
        (g.done, g.total)
    };
    let t = r.trouble.lock().unwrap().clone();
    json!({
        "busy": r.busy.load(Ordering::SeqCst),
        "wait": r.wait.load(Ordering::SeqCst),
        "status": r.status_text(),
        "done": done,
        "total": total,
        "trouble": t.as_ref().map(trouble_json),
        "boot": r.ui.boot.lock().unwrap().is_some(),
        "session": c.session.lock().unwrap().as_ref().map(|s| s.nick.clone()),
    })
}

/// Снимок: {"busy","wait","status","done","total","trouble":{title,text,action,buttons:[{id,label}]}|null,"boot","session"}.
#[no_mangle]
pub extern "C" fn cad_state() -> *mut c_char {
    with_core(|c| state(c))
}

/// Последние n строк журнала лаунчера (Дополнительно): {"lines":[...]}.
#[no_mangle]
pub extern "C" fn cad_log(n: u32) -> *mut c_char {
    with_core(|c| {
        let g = c.run.prog.lock().unwrap();
        json!({"lines": g.log[g.log.len().saturating_sub(n as usize)..]})
    })
}

// ---------------------------------------------------------------- аккаунты (remember.rs)

/// {"remembered":[ники строчными],"session":ник|null,"nick":последний набранный}
#[no_mangle]
pub extern "C" fn cad_accounts() -> *mut c_char {
    with_core(|c| {
        json!({"remembered": c.store().list(), "session": c.session.lock().unwrap().as_ref().map(|s| s.nick.clone()), "nick": c.settings().nick})
    })
}

/// 1 — пароль этого ника запомнен (подсказка «Пароль запомнен» и «Забыть»), 0 — нет.
#[no_mangle]
pub extern "C" fn cad_has_key(nick: *const c_char) -> i32 {
    let n = arg(nick);
    let n = n.trim();
    std::panic::catch_unwind(|| core().is_some_and(|c| !n.is_empty() && c.store().has(n)) as i32).unwrap_or(0)
}

fn entered(c: &Core, r: Result<Session, String>) -> Value {
    match r {
        Ok(s) => {
            let nick = s.nick.clone();
            *c.session.lock().unwrap() = Some(s);
            json!({"ok": true, "nick": nick})
        }
        Err(e) => err(e),
    }
}

/// Вход (пустой пароль — запомненный ключ). {"ok":true,"nick"} | {"ok":false,"error":текст для игрока}. Блокирует.
#[no_mangle]
pub extern "C" fn cad_login(nick: *const c_char, pass: *const c_char) -> *mut c_char {
    let (n, p) = (arg(nick), arg(pass));
    with_core(move |c| entered(c, c.store().login(n.trim(), &p)))
}

/// Регистрация и сразу вход. Блокирует.
#[no_mangle]
pub extern "C" fn cad_register(nick: *const c_char, pass: *const c_char, repeat: *const c_char) -> *mut c_char {
    let (n, p, r) = (arg(nick), arg(pass), arg(repeat));
    with_core(move |c| {
        if n.trim().is_empty() || p.is_empty() || r.is_empty() {
            return err("Заполни все поля.");
        }
        entered(c, c.store().register(n.trim(), &p, &r))
    })
}

/// Профиль → «Сменить пароль». Блокирует.
#[no_mangle]
pub extern "C" fn cad_change_pass(old: *const c_char, pass: *const c_char, repeat: *const c_char) -> *mut c_char {
    let (o, p, r) = (arg(old), arg(pass), arg(repeat));
    with_core(move |c| {
        if o.is_empty() || p.is_empty() || r.is_empty() {
            return err("Заполни все поля.");
        }
        match c.store().change_pass(&o, &p, &r) {
            Ok(s) => {
                *c.session.lock().unwrap() = Some(s);
                json!({"ok": true, "msg": "Пароль изменён."})
            }
            Err(e) => err(e),
        }
    })
}

/// «Забыть»: ник — из запомненных, ключ — из связки ключей.
#[no_mangle]
pub extern "C" fn cad_forget(nick: *const c_char) -> *mut c_char {
    let n = arg(nick);
    with_core(move |c| match c.store().forget(n.trim()) {
        Ok(()) => json!({"ok": true}),
        Err(e) => err(e),
    })
}

/// «Выйти из аккаунта» (ник и ключ остаются запомненными). Идёт запуск — ошибка.
#[no_mangle]
pub extern "C" fn cad_logout() -> *mut c_char {
    with_core(|c| match c.store().logout(c.run.busy.load(Ordering::SeqCst)) {
        Ok(()) => {
            *c.session.lock().unwrap() = None;
            if !c.run.wait.load(Ordering::SeqCst) {
                c.run.prog.lock().unwrap().status.clear(); // прошлые надписи — не про следующий аккаунт
            }
            json!({"ok": true})
        }
        Err(e) => err(e),
    })
}

// ---------------------------------------------------------------- настройки, режимы, скин

fn fx_name(p: effects::Profile) -> &'static str {
    match p {
        effects::Profile::Original => "orig",
        effects::Profile::Balanced => "bal",
        effects::Profile::Low => "low",
        effects::Profile::Custom => "own",
    }
}

fn settings_json(c: &Core) -> Value {
    let s = c.settings();
    let m = Machine::get();
    let game = c.paths.game();
    let gc = s.gc_on(&m);
    let level = play::auto_level(&game);
    let mut v = serde_json::to_value(&s).unwrap_or(json!({}));
    v["view"] = json!({
        "mem": s.mem_on(&m),
        "gc": gc,
        "auto_level": level,
        "auto_text": play::auto_text(s.auto, level.as_deref()),
        "aot_text": play::aot_text(&s, &c.paths, gc == "g1"),
        "effects": fx_name(effects::current(&game)),
        "skin": skin::current(&game, false),
        "cape": skin::current(&game, true),
        "slim": skin::is_slim(&game),
        "game_dir": game,
    });
    v
}

/// Настройки (settings.json) и то, что окно показывает рядом: {..., "view":{mem,gc,auto_level,auto_text,aot_text,
/// effects:orig|bal|low|own,skin,cape,slim,game_dir}}.
#[no_mangle]
pub extern "C" fn cad_settings_get() -> *mut c_char {
    with_core(|c| settings_json(c))
}

/// Поменять настройки слиянием: {"mem_mb":3072,"mem_auto":false,...}; ещё "effects":"bal" (honoka-perf.json). Как окно
/// Windows: включили автонастройку — подбор с чистого листа, выключили кэш классов — он стирается. Ответ — как get.
#[no_mangle]
pub extern "C" fn cad_settings_set(patch: *const c_char) -> *mut c_char {
    let p = arg(patch);
    with_core(move |c| {
        let Ok(Value::Object(patch)) = serde_json::from_str::<Value>(&p) else { return err("нужен объект JSON") };
        let was = c.settings();
        let mut v = serde_json::to_value(&was).unwrap_or(json!({}));
        for (k, x) in &patch {
            if k == "effects" {
                let prof = match x.as_str() {
                    Some("orig") => Some(effects::Profile::Original),
                    Some("bal") => Some(effects::Profile::Balanced),
                    Some("low") => Some(effects::Profile::Low),
                    _ => None,
                };
                if let Some(pr) = prof {
                    if let Err(e) = effects::set(&c.paths.game(), pr) {
                        return err(e);
                    }
                }
            } else if v.get(k).is_some() {
                v[k] = x.clone();
            }
        }
        let Ok(mut s) = serde_json::from_value::<Settings>(v) else { return err("неверное значение настройки") };
        s.mem_mb = settings::mem_fix(s.mem_mb);
        if let Err(e) = s.save(&c.paths) {
            return err(e);
        }
        if s.auto && !was.auto {
            let _ = Settings::fresh(&c.paths);
        }
        if !s.aot_cache && was.aot_cache {
            crate::aot::clear(&c.paths);
        }
        let mut r = settings_json(c);
        r["ok"] = true.into();
        r
    })
}

/// Режимы справа (опрос раз в 30 с, пока игра не открыта): {"modes":[{id,name,desc,image,server,go,online}],"chosen":id}.
#[no_mangle]
pub extern "C" fn cad_modes() -> *mut c_char {
    with_core(|c| {
        let l = c.modes.lock().unwrap().clone();
        let want = c.settings().mode;
        let chosen = l.iter().find(|m| m.id == want).or(l.first()).map(|m| m.id.clone());
        let v: Vec<Value> = l
            .iter()
            .map(|m| json!({"id": m.id, "name": m.name, "desc": m.desc, "image": m.image, "server": m.server, "go": m.go, "online": m.online}))
            .collect();
        json!({"modes": v, "chosen": chosen})
    })
}

/// Скин (cape=0) или плащ (cape=1) из файла PNG: {"ok":true,"msg":"Готово — …"} | {"ok":false,"error"}.
#[no_mangle]
pub extern "C" fn cad_skin_set(path: *const c_char, cape: i32) -> *mut c_char {
    let f = arg(path);
    with_core(move |c| match skin::set(&c.paths.game(), Path::new(&f), cape != 0) {
        Ok(_) => json!({"ok": true, "msg": skin::DONE}),
        Err(e) => err(e),
    })
}

/// «Убрать» скин или плащ.
#[no_mangle]
pub extern "C" fn cad_skin_clear(cape: i32) -> *mut c_char {
    with_core(move |c| {
        skin::clear(&c.paths.game(), cape != 0);
        json!({"ok": true})
    })
}

/// «Тонкие руки».
#[no_mangle]
pub extern "C" fn cad_skin_slim(on: i32) -> *mut c_char {
    with_core(move |c| match skin::set_slim(&c.paths.game(), on != 0) {
        Ok(()) => json!({"ok": true}),
        Err(e) => err(e),
    })
}

/// Папка игры в Finder.
#[no_mangle]
pub extern "C" fn cad_open_game_dir() -> *mut c_char {
    with_core(|c| {
        play::open(&c.paths.game());
        json!({"ok": true})
    })
}

// ---------------------------------------------------------------- герой (hero.rs)

/// {"own":свой скин,"slim","cape":плащ есть} — для модели.
#[no_mangle]
pub extern "C" fn cad_hero_info() -> *mut c_char {
    with_core(|c| {
        let s = hero::prepare_from(&c.paths.game());
        json!({"own": s.own, "slim": s.slim, "cape": s.cape.is_some()})
    })
}

/// Текстура модели: which 0 — скин (свой или космонавт, всегда 64×64), 1 — плащ (NULL — нет). RGBA без готовой альфы,
/// строки сверху вниз; w, h, len — размеры. Освобождать cad_free_bytes(ptr, len).
#[no_mangle]
pub extern "C" fn cad_hero_texture(which: i32, w: *mut u32, h: *mut u32, len: *mut usize) -> *mut u8 {
    let r = std::panic::catch_unwind(|| {
        let c = core()?;
        let s = hero::prepare_from(&c.paths.game());
        if which == 0 { Some(s.skin) } else { s.cape }
    });
    let Ok(Some(im)) = r else { return std::ptr::null_mut() };
    let (iw, ih) = im.dimensions();
    let b = im.into_raw().into_boxed_slice();
    // SAFETY: указатели от вызывающего (могут быть NULL — тогда не пишем)
    unsafe {
        if !w.is_null() {
            *w = iw;
        }
        if !h.is_null() {
            *h = ih;
        }
        if !len.is_null() {
            *len = b.len();
        }
    }
    Box::into_raw(b) as *mut u8
}

/// Кадр модели (hero::scene): mode 0 — главная (смотрит на look), 1 — витрина (вращается); t — секунды; x,y,w,h —
/// место в окне (точки). В out — до cap граней по CAD_QUAD_FLOATS (18) чисел: 4 угла (x,y)×4, развёртка (u,v)×4
/// (0..1), свет 0..1, плащ (0/1); от дальних к ближним. Ответ — число граней.
#[no_mangle]
pub extern "C" fn cad_hero_scene(
    mode: i32,
    slim: i32,
    cape: i32,
    t: f32,
    look_x: f32,
    look_y: f32,
    x: f32,
    y: f32,
    w: f32,
    h: f32,
    out: *mut f32,
    cap: usize,
) -> usize {
    let m = if mode == 1 { hero::Mode::Show } else { hero::Mode::Home };
    let Ok(q) = std::panic::catch_unwind(|| hero::scene(m, slim != 0, cape != 0, t, [look_x, look_y], Rect::from_min_size(Pos2::new(x, y), Vec2::new(w, h)))) else {
        return 0;
    };
    if out.is_null() {
        return q.len();
    }
    let n = q.len().min(cap);
    // SAFETY: out — массив не меньше cap · 18 чисел (правило заголовка)
    let o = unsafe { std::slice::from_raw_parts_mut(out, n * QUAD) };
    for (i, f) in q.iter().take(n).enumerate() {
        let d = &mut o[i * QUAD..(i + 1) * QUAD];
        for k in 0..4 {
            d[k * 2] = f.pos[k].x;
            d[k * 2 + 1] = f.pos[k].y;
            d[8 + k * 2] = f.uv[k].x;
            d[8 + k * 2 + 1] = f.uv[k].y;
        }
        d[16] = f.light;
        d[17] = if f.cape { 1. } else { 0. };
    }
    n
}
const QUAD: usize = 18;

/// Куда смотреть голове на главной: курсор (px,py) при модели в x,y,w,h → out[2] (единицы модели); окно догоняет
/// плавно: look += (цель − look) · 0,18 за кадр.
#[no_mangle]
pub extern "C" fn cad_hero_look(px: f32, py: f32, x: f32, y: f32, w: f32, h: f32, out: *mut f32) {
    if out.is_null() {
        return;
    }
    let t = hero::look_target(Pos2::new(px, py), Rect::from_min_size(Pos2::new(x, y), Vec2::new(w, h)));
    // SAFETY: out — 2 числа
    unsafe {
        *out = t[0];
        *out.add(1) = t[1];
    }
}

// ---------------------------------------------------------------- играть

/// «Играть». args: {"mode":id (необязательно — выбранный),"win":"x,y,ш,в" (место окна загрузки в точках экрана, верх
/// слева; окно игры встанет туда же)}. {"ok":true,"boot":окно загрузки показывать} | {"ok":false,"error"}; дальше —
/// события.
#[no_mangle]
pub extern "C" fn cad_play(args: *const c_char) -> *mut c_char {
    let a = arg(args);
    with_core(move |c| {
        let a: Value = serde_json::from_str(&a).unwrap_or(json!({}));
        if c.run.busy.load(Ordering::SeqCst) {
            return err("Подготовка уже идёт");
        }
        let Some(ses) = c.session.lock().unwrap().clone() else { return err(crate::remember::NO_SESSION) };
        let mut s = c.settings();
        if let Some(m) = a["mode"].as_str().filter(|m| !m.is_empty()) {
            if s.mode != m {
                s.mode = m.to_string();
                let _ = s.save(&c.paths);
            }
        }
        c.run.busy.store(true, Ordering::SeqCst);
        c.run.ui.cancel.store(false, Ordering::SeqCst);
        let boot = splash::enabled(s.boot_screen);
        let win = (boot && !s.game_fullscreen).then(|| a["win"].as_str().map(str::to_string)).flatten();
        if boot {
            *c.run.ui.boot.lock().unwrap() = Some(splash::Clock::new(Instant::now(), splash::expected(&c.paths.root)));
        }
        let cc = c.clone();
        std::thread::spawn(move || {
            let (run, paths) = (&cc.run, &cc.paths);
            play::launch(run, paths, |p| {
                #[cfg(test)]
                let r = match TEST_START.lock().unwrap().as_ref() {
                    Some(f) => f(p),
                    None => start(p, paths, &ses, win),
                };
                #[cfg(not(test))]
                let r = start(p, paths, &ses, win);
                if run.ui.cancel.load(Ordering::SeqCst) {
                    return Err(play::CANCELLED.into());
                }
                r
            })
        });
        json!({"ok": true, "boot": boot})
    })
}

fn start(p: &Shared, paths: &Paths, ses: &Session, win: Option<String>) -> Res<(Command, Option<install::VerifyLater>)> {
    play::game_command_with(p, paths, ses, |o| {
        if let Some(w) = win.filter(|w| w.split(',').count() == 4 && w.bytes().all(|b| b.is_ascii_digit() || b == b',' || b == b'-')) {
            o.extra.push(format!("-Dhonoka.win={w}"));
        }
    })
}

/// «Отмена» подготовки: игра не запустится, когда установка дойдёт до конца (скачивание идёт до конца шага).
#[no_mangle]
pub extern "C" fn cad_cancel() -> *mut c_char {
    with_core(|c| {
        let on = c.run.busy.load(Ordering::SeqCst);
        if on {
            c.run.ui.cancel.store(true, Ordering::SeqCst);
            c.run.status("Отменяем…");
        }
        json!({"ok": on})
    })
}

/// Окно загрузки сейчас (звать каждый кадр, пока "active"): {"active","portal","show","alpha","ring","done",
/// "frame":первый кадр игры был,"game":[x,y,ш,в]|null,"status"}. done — окну раствориться и свернуться.
#[no_mangle]
pub extern "C" fn cad_boot() -> *mut c_char {
    with_core(|c| {
        let mut g = c.run.ui.boot.lock().unwrap();
        let Some(b) = g.as_mut() else { return json!({"active": false}) };
        let now = Instant::now();
        splash::step(b, &c.paths.game_log(), &c.paths.root, now);
        let lk = splash::look(b, now);
        let frame = b.frame.is_some();
        let game = b.game;
        if lk.done {
            *g = None;
        }
        drop(g);
        let status = if c.run.busy.load(Ordering::SeqCst) { c.run.prog.lock().unwrap().status.clone() } else { String::new() };
        json!({"active": true, "portal": lk.portal, "show": lk.show, "alpha": lk.alpha, "ring": lk.ring, "done": lk.done,
               "frame": frame, "game": game, "status": status})
    })
}

/// «Проверить файлы» (фоном, ход — событиями). {"ok":false} — уже идёт подготовка.
#[no_mangle]
pub extern "C" fn cad_repair() -> *mut c_char {
    with_core(|c| {
        if c.run.busy.swap(true, Ordering::SeqCst) {
            return err("Подготовка уже идёт");
        }
        let cc = c.clone();
        std::thread::spawn(move || play::repair(&cc.run, &cc.paths));
        json!({"ok": true})
    })
}

/// «Собрать отчёт»: zip в game/reports, выделить в Finder. {"ok":true,"file"} | {"ok":false,"error"}. Блокирует.
#[no_mangle]
pub extern "C" fn cad_report() -> *mut c_char {
    with_core(|c| {
        let key = c.session.lock().unwrap().as_ref().map(|s| s.key.clone()).unwrap_or_default();
        match play::report(&c.run, &c.paths, &key) {
            Ok(f) => {
                play::show_file(&f);
                json!({"ok": true, "file": f})
            }
            Err(e) => err(e),
        }
    })
}

/// Крестик карточки ошибки.
#[no_mangle]
pub extern "C" fn cad_trouble_close() -> *mut c_char {
    with_core(|c| {
        *c.run.trouble.lock().unwrap() = None;
        json!({"ok": true})
    })
}

// ---------------------------------------------------------------- обновления

/// Выпуски (upd26, подписанный список): свой выпуск, выпуск лаунчера в списке и запись "app_mac" для приложения Mac:
/// {"build":N,"latest":N|null,"loader":метка,"mac":{"build","url","sha256","size"}|null,"newer":есть новее}.
fn update_info(paths: &Paths) -> Res<Value> {
    let m = upd26::Upd::new(&paths.root).fetch()?;
    Ok(mac_update(&m.json, upd26::build()))
}

/// Разбор "app_mac" из списка выпусков (macupd::MacApp: номер, sha256, размер, адрес только https; сам список подписан).
pub fn mac_update(list: &Value, build: u64) -> Value {
    let mac = macupd::MacApp::from_list(list);
    let newer = mac.as_ref().is_some_and(|m| m.build > build);
    json!({"build": build, "latest": list["app"]["build"], "loader": list["loader_build"], "mac": mac.map(|m| m.json()), "newer": newer})
}

/// Проверить обновления (сеть, блокирует): ответ update_info | {"ok":false,"error"}.
#[no_mangle]
pub extern "C" fn cad_update() -> *mut c_char {
    with_core(|c| match update_info(&c.paths) {
        Ok(mut v) => {
            v["ok"] = true.into();
            v
        }
        Err(e) => err(e),
    })
}

// ---------------------------------------------------------------- самообновление приложения Mac (macupd.rs)

/// Ход загрузки: user — что передали, done/total — байты. Зовётся из потока, который вызвал cad_mac_download.
pub type Progress = Option<extern "C" fn(user: *mut c_void, done: u64, total: u64)>;

/// Скачанное и итог прошлой замены: {"build","staged":{…}|null,"last":{"ok","build","why"}|null}.
fn mac_local(c: &Core) -> Value {
    let st = macupd::Stage::new(&c.paths.root);
    let build = upd26::build();
    let staged = st.staged().filter(|a| a.build > build).map(|a| a.json());
    json!({"build": build, "staged": staged, "last": st.last().map(|l| l.json())})
}

/// Без сети: скачан ли новый лаунчер и чем кончилась прошлая замена (`last` — один раз, при следующем вызове null).
/// Звать при запуске окна: last.ok=false — показать причину и «скачать вручную».
#[no_mangle]
pub extern "C" fn cad_mac_state() -> *mut c_char {
    with_core(|c| {
        let mut v = mac_local(c);
        v["ok"] = true.into();
        v
    })
}

/// Проверить (сеть, блокирует): как cad_update + "staged" и "last" из cad_mac_state.
#[no_mangle]
pub extern "C" fn cad_mac_check() -> *mut c_char {
    with_core(|c| match update_info(&c.paths) {
        Ok(mut v) => {
            let l = mac_local(c);
            v["staged"] = l["staged"].clone();
            v["last"] = l["last"].clone();
            v["ok"] = true.into();
            v
        }
        Err(e) => err(e),
    })
}

/// Скачать новый лаунчер (сеть, блокирует; ход — cb). Список выпусков — свежий, без связи — последний принятый
/// (подпись проверяется всегда). Ответ: {"ok","build","dmg","size"} | {"ok":false,"error"}.
#[no_mangle]
pub extern "C" fn cad_mac_download(cb: Progress, user: *mut c_void) -> *mut c_char {
    let user = user as usize;
    with_core(move |c| {
        let u = upd26::Upd::new(&c.paths.root);
        let m = match u.latest() {
            Ok((m, _)) => m,
            Err(e) => return err(e),
        };
        let Some(app) = macupd::MacApp::from_list(&m.json) else { return err("в списке выпусков нет лаунчера для Mac") };
        if app.build <= upd26::build() {
            return err(format!("у тебя уже последний выпуск ({})", upd26::build()));
        }
        let mut urls = u.file_urls(&m, &app.sha256);
        urls.push(app.url.clone());
        let mut tell = |d: u64, t: u64| {
            if let Some(f) = cb {
                f(user as *mut c_void, d, t);
            }
        };
        match macupd::Stage::new(&c.paths.root).download(&app, &urls, &mut tell) {
            Ok(p) => json!({"ok": true, "build": app.build, "dmg": p, "size": app.size}),
            Err(e) => err(e),
        }
    })
}

/// Поставить скачанный лаунчер: app_path — где лежит это приложение (Bundle.main.bundlePath). Запускает помощника
/// (apply.sh), который дождётся закрытия окна, заменит приложение и откроет его снова. ok — окну сразу выйти
/// (NSApp.terminate). Пока идёт подготовка или игра — отказ.
#[no_mangle]
pub extern "C" fn cad_mac_apply(app_path: *const c_char) -> *mut c_char {
    let app_path = arg(app_path);
    with_core(move |c| {
        if c.run.busy.load(Ordering::SeqCst) || c.run.wait.load(Ordering::SeqCst) {
            return err("дождись конца игры — потом обновим");
        }
        let st = macupd::Stage::new(&c.paths.root);
        let (a, argv) = match st.apply_cmd(&app_path, std::process::id()) {
            Ok(v) => v,
            Err(e) => return err(e),
        };
        match macupd::spawn(&argv, st.dir()) {
            Ok(pid) => {
                install::log(&c.run.prog, &format!("самообновление: ставлю выпуск {} (помощник {pid})", a.build));
                json!({"ok": true, "build": a.build, "pid": pid})
            }
            Err(e) => err(e),
        }
    })
}

// ---------------------------------------------------------------- новости

/// Новости с сайта (news.rs; сеть, блокирует до ~8 с на адрес — звать не из главного потока): {"ok":true,"items":
/// [{"title","date"?,"when"?,"text"?,"image"?}],"source":"net"|"cache","fetched"} | {"ok":false,"error","items":[]}.
/// Без сети — сохранённая копия; новостей нет нигде — пустой список.
#[no_mangle]
pub extern "C" fn cad_news() -> *mut c_char {
    with_core(|c| crate::news::load(&c.paths.root, &crate::news::urls()))
}

#[cfg(test)]
mod tests;
