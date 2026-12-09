//! Окна интерфейса v1 (docs/UI-V1.md): сервер описывает окно JSON-ом, клиент рисует (Mc189Screen + Ui.java).
//!
//! Каналы (custom payload, строки — как Buf::string / varint-длина + UTF-8):
//!   сервер → клиент "MC189|Ui", первый байт — операция:
//!     1 SHOW   string json — открыть окно (или обновить, если окно с тем же id открыто)
//!     2 CLOSE  string id — закрыть, если открыто это окно
//!     3 NATIVE string id — открыть окно клиента ("navigator")
//!   клиент → сервер "MC189|UiC":
//!     1 OPEN   string id — попросить окно ("hangar")
//!     2 SELECT string окно, string ключ — выбрали строку списка (сервер шлёт SHOW с подробностями)
//!     3 BUTTON string окно, string кнопка, string выбранный ключ ("" — нет) — нажата кнопка (вкладка: "tab:<id>")
//!     4 CLOSED string окно — игрок закрыл окно
//! JSON — не длиннее 30000 байт.
//!
//! Окна: «Ангар» (данные — ships::hangar_window) и «Навыки» (skills::window, docs/SKILLS.md §5; вкладка и чей
//! просмотр — skills::view_*). Пока окно открыто, тикер раз в секунду шлёт
//! SHOW, если окно изменилось (состояние, прочность, щит, таймеры).
use crate::proto::*;
use crate::{send, Conn, Shared};
use anyhow::Result;
use serde_json::Value;
use std::collections::HashMap;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;

/// Предел JSON окна (байт).
pub const MAX_JSON: usize = 30000;

/// Открытое у игрока окно сервера.
struct Open {
    /// id окна ("hangar")
    window: String,
    /// выбранный ключ списка
    selected: String,
    /// последний отправленный JSON (тикер шлёт только изменения)
    last: String,
}

/// Открытые окна: eid → окно (у игрока одно окно сервера за раз).
fn open() -> &'static Mutex<HashMap<i32, Open>> {
    static O: OnceLock<Mutex<HashMap<i32, Open>>> = OnceLock::new();
    O.get_or_init(|| Mutex::new(HashMap::new()))
}

/// Счётчик сообщений окон за текущую секунду: eid → (начало секунды, сколько).
fn rate() -> &'static Mutex<HashMap<i32, (std::time::Instant, u32)>> {
    static R: OnceLock<Mutex<HashMap<i32, (std::time::Instant, u32)>>> = OnceLock::new();
    R.get_or_init(|| Mutex::new(HashMap::new()))
}

fn ui_pkt(op: u8) -> Buf {
    let mut b = Buf::packet(0x3F);
    b.string("MC189|Ui").u8(op);
    b
}

/// JSON окна строкой не длиннее MAX_JSON: длинный список урезается с конца.
pub fn window_text(v: &Value) -> String {
    let mut t = v.to_string();
    if t.len() <= MAX_JSON {
        return t;
    }
    let mut v = v.clone();
    while t.len() > MAX_JSON {
        let Some(items) = v["items"].as_array_mut().filter(|a| !a.is_empty()) else { break };
        items.pop();
        t = v.to_string();
    }
    t
}

pub fn show_msg(json: &str) -> Vec<u8> {
    ui_pkt(1).string(json).take()
}

/// CLOSE — пока окна закрывает только игрок; для будущих окон (смерть, смена мира…).
#[allow(dead_code)]
pub fn close_msg(id: &str) -> Vec<u8> {
    ui_pkt(2).string(id).take()
}

pub fn native_msg(id: &str) -> Vec<u8> {
    ui_pkt(3).string(id).take()
}

/// Окно id игрока eid с выбранным ключом (None — такого окна сервер не знает).
fn build(sh: &Shared, eid: i32, id: &str, selected: &str) -> Option<Value> {
    match id {
        "hangar" => sh.hangar_json(eid, selected),
        "skills" => sh.skills_json(eid, selected),
        _ => None,
    }
}

/// Игрок ушёл — его окно забыть.
pub fn forget(eid: i32) {
    open().lock().unwrap().remove(&eid);
    crate::skills::view_forget(eid);
}

/// Игрок вышел: окно и счётчик сообщений — забыть.
pub fn gone(eid: i32) {
    forget(eid);
    rate().lock().unwrap().remove(&eid);
}

/// Тикер (раз в секунду): открытые окна пересобрать, изменившиеся — SHOW.
pub fn spawn_ticker(sh: Arc<Shared>) {
    tokio::spawn(async move {
        let mut t = tokio::time::interval(Duration::from_secs(1));
        loop {
            t.tick().await;
            let list: Vec<(i32, String, String)> = open().lock().unwrap().iter().map(|(e, o)| (*e, o.window.clone(), o.selected.clone())).collect();
            for (eid, window, selected) in list {
                let Some(v) = build(&sh, eid, &window, &selected) else {
                    gone(eid); // игрока нет
                    continue;
                };
                let text = window_text(&v);
                let changed = {
                    let mut o = open().lock().unwrap();
                    match o.get_mut(&eid).filter(|o| o.window == window) {
                        Some(o) if o.last != text => {
                            o.last = text.clone();
                            o.selected = v["selected"].as_str().unwrap_or("").to_string();
                            true
                        }
                        _ => false, // не изменилось или окно уже закрыто
                    }
                };
                if changed {
                    if let Some(p) = sh.players.lock().unwrap().get(&eid) {
                        send(&p.tx, show_msg(&text));
                    }
                }
            }
        }
    });
}

impl Conn {
    /// Открыть (или обновить) окно сервера id: SHOW. Выбор — прежний, если окно уже открыто.
    pub fn ui_open(&mut self, id: &str) {
        let selected = open().lock().unwrap().get(&self.eid).filter(|o| o.window == id).map(|o| o.selected.clone()).unwrap_or_default();
        self.ui_show_ex(id, &selected, true);
    }

    /// SHOW окна id с выбором selected; окно запоминается открытым. Тот же текст, что уже отправлен, — не шлём.
    /// Действие игрока (выбор, кнопка) — ответ всегда, даже если окно не изменилось (клиент ждёт).
    fn ui_show(&mut self, id: &str, selected: &str) {
        self.ui_show_ex(id, selected, true);
    }

    /// force — слать, даже если окно не изменилось (явное открытие игроком).
    fn ui_show_ex(&mut self, id: &str, selected: &str, force: bool) {
        let Some(v) = build(&self.sh, self.eid, id, selected) else { return };
        let text = window_text(&v);
        let same = {
            let mut o = open().lock().unwrap();
            let same = o.get(&self.eid).is_some_and(|w| w.window == id && w.last == text);
            o.insert(self.eid, Open { window: id.to_string(), selected: v["selected"].as_str().unwrap_or("").to_string(), last: text.clone() });
            same
        };
        if force || !same {
            self.send(show_msg(&text));
        }
    }

    /// Окно id открыто у меня?
    fn ui_is_open(&self, id: &str) -> bool {
        open().lock().unwrap().get(&self.eid).is_some_and(|o| o.window == id)
    }

    /// MC189|UiC от клиента.
    pub fn on_ui_packet(&mut self, d: &[u8]) -> Result<()> {
        // не чаще 20 сообщений окон в секунду (каждое собирает окно заново) — лишние молча отбрасываем
        {
            let mut rl = rate().lock().unwrap();
            let e = rl.entry(self.eid).or_insert((std::time::Instant::now(), 0));
            if e.0.elapsed() >= std::time::Duration::from_secs(1) {
                *e = (std::time::Instant::now(), 0);
            }
            e.1 += 1;
            if e.1 > 20 {
                return Ok(());
            }
        }
        let mut r = Reader::new(d);
        match r.u8()? {
            1 => {
                let id = r.string(32)?;
                // "navigator" — окно клиента, сервер его не описывает
                if id == "hangar" {
                    self.ui_open(&id);
                } else if id == "builder" {
                    self.builder_open();
                } else if id == "skills" {
                    // клавиша K — свои навыки (вкладка «Все»)
                    crate::skills::view_set(self.eid, None);
                    self.ui_open(&id);
                }
            }
            2 => {
                let (window, key) = (r.string(32)?, r.string(64)?);
                if window == "builder" { self.builder_select(&key); return Ok(()); }
                // клик в окне, которое сервер уже забыл (запоздалый SHOW открыл его снова), — как открытое
                if self.ui_is_open(&window) || window == "hangar" || window == "skills" {
                    self.ui_show(&window, &key);
                }
            }
            3 => {
                let (window, button, key) = (r.string(32)?, r.string(64)?, r.string(64)?);
                if window == "builder" { self.builder_button(&button, &key); return Ok(()); }
                if self.ui_is_open(&window) || window == "hangar" || window == "skills" {
                    self.ui_button(&window, &button, &key);
                }
            }
            4 => {
                let window = r.string(32)?;
                if window == "builder" { self.edit.panel_open = false; self.edit.confirm_action = None; }
                let mut o = open().lock().unwrap();
                if o.get(&self.eid).is_some_and(|o| o.window == window) {
                    o.remove(&self.eid);
                    crate::skills::view_forget(self.eid);
                }
            }
            _ => {}
        }
        Ok(())
    }

    /// Кнопка окна: то же, что команда (тот же текст в чат), потом обновлённый SHOW.
    fn ui_button(&mut self, window: &str, button: &str, key: &str) {
        match (window, button) {
            ("hangar" | "skills", "close") => {
                forget(self.eid);
                return;
            }
            ("skills", b) if b.starts_with("tab:") => crate::skills::view_tab(self.eid, &b[4..]),
            ("hangar", "call" | "store" | "route") => {
                let Some(id) = key.strip_prefix("ship").and_then(|n| n.parse::<i32>().ok()) else {
                    return self.ui_show(window, key);
                };
                let n = id.to_string();
                match button {
                    "call" => self.ship_command(&["call", &n]),
                    "store" => self.ship_command(&["store", &n]),
                    _ => self.nav_command(&[key]),
                }
            }
            _ => {} // вкладки ("tab:<id>") и неизвестные кнопки — просто обновить окно
        }
        self.ui_show(window, key);
    }
}
