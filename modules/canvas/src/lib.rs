//! Меню-холсты (docs/GPT-MENU.md): хранит готовые меню, показывает их игрокам и выполняет их кнопки. Рисует меню клиент
//! (loader Canvas.java), делает — плагин GPT на компьютере автора (tools/gpt-menu) через игру: его запросы приходят сюда
//! частями по каналу MC189|CanvasC и выполняются только с правом canvas.
//!
//! Папка module/canvas: menus/<id>.json, menus/<id>.bak (прошлое сохранение), images/<sha>, config.json.
use mc189_module_api::*;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};
use std::sync::Mutex;
use std::time::{Duration, Instant};

const DIR: &str = "module/canvas";
const PERM: &str = "canvas";
const MAX_JSON: usize = 200_000;
const MAX_IMAGE: usize = 1_500_000;
const MAX_IMAGES: usize = 1000;
const PART: usize = 256 * 1024;
/// Что разрешено кнопкам: первое слово команды. Команда и так идёт от имени игрока, с его правами; список — чтобы меню не
/// подсунуло оператору /op или /ban. Свой список — config.json "commands".
const COMMANDS: &[&str] = &[
    "ui", "menu", "modes", "hub", "spawn", "server", "dual", "cham", "case", "balance", "baltop", "credits", "info", "help", "skills", "hangar", "nav",
];
/// Части HUD игры, которые можно скрыть.
const PARTS: &[&str] = &["hotbar", "crosshair", "health", "armor", "food", "air", "mountHealth", "xp", "jump"];
const HUD: &str = "module/canvas/hud.json";
const TYPES: &[&str] = &["rect", "text", "image", "icon", "pixels", "line", "bar", "button"];

#[derive(Default)]
struct St {
    /// клиенты, которые умеют холст
    able: HashSet<Player>,
    /// какое меню открыто
    open: HashMap<Player, String>,
    clicks: HashMap<Player, Instant>,
    /// (игрок, номер запроса) → вид, всего, принятое, когда начат
    parts: HashMap<(Player, i32), (u8, usize, Vec<u8>, Instant)>,
}

mod dot;

#[derive(Default)]
struct Canvas {
    /// снимки экрана для Dot (dot.rs)
    shots: Mutex<dot::Shots>,
    st: Mutex<St>,
    /// запись файлов — по одному
    files: Mutex<()>,
}

fn valid_id(s: &str) -> bool {
    !s.is_empty() && s.len() <= 32 && s.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_' || b == b'-')
}

fn valid_sha(s: &str) -> bool {
    s.len() == 64 && s.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

fn read(path: &str) -> Option<Value> {
    serde_json::from_slice(&std::fs::read(path).ok()?).ok()
}

fn write(path: &str, d: &[u8]) -> Result<(), String> {
    let tmp = format!("{path}.tmp");
    std::fs::write(&tmp, d).and_then(|_| std::fs::rename(&tmp, path)).map_err(|e| format!("не записать {path}: {e}"))
}

fn menu_path(id: &str) -> String {
    format!("{DIR}/menus/{id}.json")
}

fn load(id: &str) -> Option<Value> {
    valid_id(id).then(|| read(&menu_path(id))).flatten()
}

fn list() -> Vec<String> {
    let mut v: Vec<String> = std::fs::read_dir(format!("{DIR}/menus"))
        .map(|r| r.flatten().filter_map(|e| e.file_name().to_str()?.strip_suffix(".json").map(str::to_string)).filter(|s| valid_id(s)).collect())
        .unwrap_or_default();
    v.sort();
    v
}

fn config() -> Value {
    read(&format!("{DIR}/config.json")).unwrap_or_else(|| json!({}))
}

fn commands(cfg: &Value) -> Vec<String> {
    match cfg["commands"].as_array() {
        Some(a) => a.iter().filter_map(|c| c.as_str().map(str::to_lowercase)).collect(),
        None => COMMANDS.iter().map(|c| c.to_string()).collect(),
    }
}

/// Кому открыт вход для плагина (ники строчными).
fn authors(cfg: &Value) -> Vec<String> {
    cfg["studio"].as_array().into_iter().flatten().filter_map(|n| n.as_str().map(str::to_string)).collect()
}

/// Действие кнопки разрешено? Ошибка — словами для автора.
fn check_action(a: &str, allowed: &[String]) -> Result<(), String> {
    if a.is_empty() || a == "close" {
        return Ok(());
    }
    let (kind, rest) = a.split_once(':').unwrap_or((a, ""));
    if a.len() > 250 || a.chars().any(char::is_control) {
        return Err("действие длиннее 250 байт или с управляющими символами".into());
    }
    match kind {
        "tab" if !rest.is_empty() => Ok(()),
        "menu" if valid_id(rest) => Ok(()),
        "msg" if !rest.is_empty() => Ok(()),
        "cmd" => {
            let w = rest.trim().trim_start_matches('/').split(' ').next().unwrap_or("").to_lowercase();
            if allowed.contains(&w) {
                Ok(())
            } else {
                Err(format!("команда «{w}» кнопкам не разрешена; можно: {}", allowed.join(", ")))
            }
        }
        _ => Err(format!("действие «{a}» не понято: close, tab:<имя>, menu:<id>, cmd:<команда>, msg:<текст>")),
    }
}

/// Проверка меню перед сохранением: все ошибки сразу — автору (GPT) чинить.
fn check(doc: &Value, allowed: &[String]) -> Vec<String> {
    let mut e = Vec::new();
    if !doc["id"].as_str().is_some_and(valid_id) {
        e.push("id: строчная латиница, цифры, _ и -, до 32".into());
    }
    let Some(els) = doc["els"].as_array() else {
        e.push("нет списка els".into());
        return e;
    };
    if els.is_empty() || els.len() > 500 {
        e.push(format!("элементов {} (нужно 1…500)", els.len()));
    }
    let mut ids = HashSet::new();
    for (i, el) in els.iter().enumerate() {
        let id = el["id"].as_str().unwrap_or("");
        if id.is_empty() || id.len() > 64 || !ids.insert(id) {
            e.push(format!("элемент {i}: id «{id}» пустой, длинный или повторяется"));
        }
        let t = el["type"].as_str().unwrap_or("");
        if !TYPES.contains(&t) {
            e.push(format!("{id}: тип «{t}» не знаю; есть {}", TYPES.join(", ")));
        }
        if let Err(x) = check_action(el["action"].as_str().unwrap_or(""), allowed) {
            e.push(format!("{id}: {x}"));
        }
        if t == "image" && !el["img"].as_str().is_some_and(valid_sha) {
            e.push(format!("{id}: у image нет img"));
        }
        if e.len() > 20 {
            break;
        }
    }
    e
}

/// Проверка HUD: части, элементы (id меню не нужен, кнопок нет — HUD не нажимается).
fn check_hud(doc: &Value) -> Vec<String> {
    let mut e = Vec::new();
    for p in doc["hide"].as_array().into_iter().flatten() {
        if !p.as_str().is_some_and(|p| PARTS.contains(&p)) {
            e.push(format!("hide: части «{p}» нет; есть {}", PARTS.join(", ")));
        }
    }
    let els = doc["els"].as_array().cloned().unwrap_or_default();
    if els.len() > 300 {
        e.push(format!("элементов {} (предел 300)", els.len()));
    }
    let mut ids = HashSet::new();
    for (i, el) in els.iter().enumerate() {
        let id = el["id"].as_str().unwrap_or("");
        if id.is_empty() || !ids.insert(id.to_string()) {
            e.push(format!("элемент {i}: id «{id}» пустой или повторяется"));
        }
        let t = el["type"].as_str().unwrap_or("");
        if !TYPES.contains(&t) || t == "button" {
            e.push(format!("{id}: тип «{t}» в HUD нельзя; можно {}", TYPES.iter().filter(|t| **t != "button").cloned().collect::<Vec<_>>().join(", ")));
        }
        if t == "image" && !el["img"].as_str().is_some_and(valid_sha) {
            e.push(format!("{id}: у image нет img"));
        }
    }
    e
}

/// Картинки меню, которых ещё нет на сервере.
fn missing(doc: &Value) -> Vec<String> {
    let mut v: Vec<String> = doc["els"].as_array().into_iter().flatten().filter_map(|el| el["img"].as_str()).filter(|s| valid_sha(s)).map(str::to_string).collect();
    v.sort();
    v.dedup();
    v.retain(|s| !std::path::Path::new(&format!("{DIR}/images/{s}")).is_file());
    v
}

/// Подставить {player} и {online} во все тексты.
fn fill(doc: &mut Value, player: &str, online: usize) {
    for el in doc["els"].as_array_mut().into_iter().flatten() {
        if let Some(t) = el.get("text").and_then(Value::as_str).filter(|t| t.contains('{')) {
            el["text"] = json!(t.replace("{player}", player).replace("{online}", &online.to_string()));
        }
    }
}

fn color(s: &str) -> String {
    let c: Vec<char> = s.chars().collect();
    (0..c.len()).map(|i| if c[i] == '&' && c.get(i + 1).is_some_and(|n| "0123456789abcdefklmnor".contains(*n)) { '§' } else { c[i] }).collect()
}

fn packet(op: u8, d: &[u8]) -> Vec<u8> {
    let mut v = Vec::with_capacity(d.len() + 1);
    v.push(op);
    v.extend_from_slice(d);
    v
}

fn i32at(d: &[u8], p: usize) -> Option<i32> {
    Some(i32::from_be_bytes(d.get(p..p + 4)?.try_into().ok()?))
}

impl Canvas {
    fn send(&self, s: &Server, p: Player, op: u8, d: &[u8]) -> bool {
        s.send_plugin(p, "MC189|Canvas", &packet(op, d))
    }

    fn show(&self, s: &Server, p: Player, id: &str) {
        let Some(mut doc) = load(id) else {
            s.send_message(p, &format!("§cМеню «{id}» нет."));
            return;
        };
        if doc["perm"].as_str().is_some_and(|x| !x.is_empty() && !s.has_perm(p, x)) {
            s.send_message(p, "§cЭто меню вам недоступно.");
            return;
        }
        {
            let mut st = self.st.lock().unwrap();
            if !st.able.contains(&p) {
                drop(st);
                s.send_message(p, "§cЧтобы открыть это меню, обновите клиент: закройте игру и снова нажмите «Играть» в Cadance.");
                return;
            }
            st.open.insert(p, id.to_string());
        }
        fill(&mut doc, &s.player_name(p).unwrap_or_default(), s.players().len());
        self.send(s, p, 1, doc.to_string().as_bytes());
    }

    /// Свой HUD сервера — одному игроку (op 6; пусто — как по умолчанию).
    fn send_hud(&self, s: &Server, p: Player) {
        let d = std::fs::read(HUD).unwrap_or_default();
        self.send(s, p, 6, &d);
    }

    fn hud_all(&self, s: &Server) {
        let able: Vec<Player> = self.st.lock().unwrap().able.iter().copied().collect();
        for p in able {
            self.send_hud(s, p);
        }
    }

    /// Вход для плагина: автор из списка, с правом и новым клиентом.
    fn studio(&self, s: &Server, p: Player) {
        let on = s.has_perm(p, PERM) && s.player_name(p).is_some_and(|n| authors(&config()).contains(&n.to_lowercase()));
        if self.st.lock().unwrap().able.contains(&p) {
            self.send(s, p, 3, &[on as u8]);
        }
    }

    fn click(&self, s: &Server, p: Player, d: &[u8]) {
        let v: Value = serde_json::from_slice(d).unwrap_or_default();
        let (Some(menu), Some(el)) = (v["menu"].as_str(), v["el"].as_str()) else { return };
        {
            let mut st = self.st.lock().unwrap();
            if st.open.get(&p).map(String::as_str) != Some(menu) {
                return; // этого меню мы ему не открывали
            }
            let now = Instant::now();
            if st.clicks.insert(p, now).is_some_and(|t| now - t < Duration::from_millis(150)) {
                return;
            }
        }
        // действие берём из своего файла, а не из пакета игрока
        let Some(doc) = load(menu) else { return };
        let Some(a) = doc["els"].as_array().into_iter().flatten().find(|e| e["id"].as_str() == Some(el) && e["enabled"].as_bool() != Some(false)).and_then(|e| e["action"].as_str()) else {
            return;
        };
        if check_action(a, &commands(&config())).is_err() {
            s.send_message(p, "§cЭта кнопка сейчас не работает.");
            return;
        }
        let name = s.player_name(p).unwrap_or_default();
        match a.split_once(':') {
            Some(("menu", id)) => self.show(s, p, id),
            Some(("msg", t)) => {
                s.send_message(p, &color(&t.replace("{player}", &name)));
            }
            Some(("cmd", c)) => {
                // команда может открыть своё окно — холст убрать первым
                self.close(s, p, menu);
                s.run_command(Some(p), c.trim().trim_start_matches('/'));
            }
            _ => {}
        }
    }

    fn close(&self, s: &Server, p: Player, menu: &str) {
        self.st.lock().unwrap().open.remove(&p);
        self.send(s, p, 2, menu.as_bytes());
    }

    /// Часть запроса плагина. Собрали целиком — выполнить и ответить.
    fn part(&self, s: &Server, p: Player, d: &[u8]) {
        let (Some(&kind), Some(req), Some(off), Some(total)) = (d.first(), i32at(d, 1), i32at(d, 5), i32at(d, 9)) else { return };
        if !s.has_perm(p, PERM) {
            return self.reply(s, p, req, json!({"ok": false, "error": "нет права canvas на сервере"}));
        }
        let max = if kind == 1 { MAX_IMAGE } else { MAX_JSON + 4096 };
        if total <= 0 || total as usize > max {
            return self.reply(s, p, req, json!({"ok": false, "error": format!("слишком большой запрос: {total} байт (предел {max})")}));
        }
        let whole = {
            let mut st = self.st.lock().unwrap();
            st.parts.retain(|_, v| v.3.elapsed() < Duration::from_secs(60));
            if off == 0 {
                if st.parts.keys().filter(|k| k.0 == p).count() >= 4 {
                    return;
                }
                st.parts.insert((p, req), (kind, total as usize, Vec::with_capacity(total as usize), Instant::now()));
            }
            let Some(a) = st.parts.get_mut(&(p, req)) else { return };
            if a.2.len() != off as usize || a.0 != kind || a.1 != total as usize || a.2.len() + d.len() - 13 > a.1 {
                st.parts.remove(&(p, req));
                return;
            }
            a.2.extend_from_slice(&d[13..]);
            if a.2.len() < a.1 {
                return;
            }
            st.parts.remove(&(p, req)).unwrap().2
        };
        let r = if kind == 1 { self.image(&whole) } else { self.request(s, p, &whole) };
        self.reply(s, p, req, r.unwrap_or_else(|e| json!({"ok": false, "error": e})));
    }

    fn reply(&self, s: &Server, p: Player, req: i32, v: Value) {
        self.send(s, p, 4, format!("{req} {v}").as_bytes());
    }

    fn image(&self, d: &[u8]) -> Result<Value, String> {
        if !d.starts_with(b"\x89PNG\r\n\x1a\n") && !d.starts_with(&[0xFF, 0xD8, 0xFF]) {
            return Err("это не PNG и не JPG".into());
        }
        let _g = self.files.lock().unwrap();
        if std::fs::read_dir(format!("{DIR}/images")).map(|r| r.count()).unwrap_or(0) >= MAX_IMAGES {
            return Err(format!("на сервере уже {MAX_IMAGES} картинок — удалите ненужные из module/canvas/images"));
        }
        let sha: String = Sha256::digest(d).iter().map(|b| format!("{b:02x}")).collect();
        write(&format!("{DIR}/images/{sha}"), d)?;
        Ok(json!({"ok": true, "sha": sha}))
    }

    fn request(&self, s: &Server, p: Player, d: &[u8]) -> Result<Value, String> {
        let q: Value = serde_json::from_slice(d).map_err(|e| format!("JSON: {e}"))?;
        let id = q["id"].as_str().unwrap_or("");
        let who = s.player_name(p).unwrap_or_default();
        match q["op"].as_str().unwrap_or("") {
            "info" => Ok(json!({"ok": true, "player": who, "commands": commands(&config()), "menus": list()})),
            "load" => load(id).map(|doc| json!({"ok": true, "doc": doc})).ok_or(format!("меню «{id}» нет; есть: {}", list().join(", "))),
            "save" => {
                let doc = &q["doc"];
                let errors = check(doc, &commands(&config()));
                if !errors.is_empty() {
                    return Ok(json!({"ok": false, "error": "меню не сохранено", "errors": errors}));
                }
                let miss = missing(doc);
                if !miss.is_empty() {
                    return Ok(json!({"ok": false, "error": "нет картинок", "missing": miss}));
                }
                let id = doc["id"].as_str().unwrap();
                let b = serde_json::to_vec(doc).map_err(|e| e.to_string())?;
                if b.len() > MAX_JSON {
                    return Err("меню слишком большое".into());
                }
                let _g = self.files.lock().unwrap();
                let path = menu_path(id);
                let old = std::path::Path::new(&path).is_file();
                if old {
                    std::fs::copy(&path, format!("{DIR}/menus/{id}.bak")).map_err(|e| format!("прошлое меню не сберечь: {e}"))?;
                }
                write(&path, &b)?;
                s.log(&format!("{who}: меню {id} {}", if old { "обновлено" } else { "создано" }));
                Ok(json!({"ok": true, "open": format!("/ui {id}"), "replaced": old}))
            }
            "restore" => {
                if !valid_id(id) {
                    return Err("неверный id".into());
                }
                let _g = self.files.lock().unwrap();
                let (a, b) = (menu_path(id), format!("{DIR}/menus/{id}.bak"));
                let bak = std::fs::read(&b).map_err(|_| format!("у меню «{id}» нет прошлого сохранения"))?;
                if let Ok(now) = std::fs::read(&a) {
                    write(&b, &now)?;
                }
                write(&a, &bak)?;
                s.log(&format!("{who}: меню {id} — вернул прошлое сохранение"));
                Ok(json!({"ok": true}))
            }
            "hud_load" => Ok(json!({"ok": true, "doc": read(HUD)})),
            "hud_save" => {
                let doc = &q["doc"];
                let errors = check_hud(doc);
                if !errors.is_empty() {
                    return Ok(json!({"ok": false, "error": "HUD не сохранён", "errors": errors}));
                }
                let miss = missing(doc);
                if !miss.is_empty() {
                    return Ok(json!({"ok": false, "error": "нет картинок", "missing": miss}));
                }
                let b = serde_json::to_vec(doc).map_err(|e| e.to_string())?;
                if b.len() > MAX_JSON {
                    return Err("HUD слишком большой".into());
                }
                {
                    let _g = self.files.lock().unwrap();
                    if std::path::Path::new(HUD).is_file() {
                        std::fs::copy(HUD, format!("{HUD}.bak")).map_err(|e| format!("прошлый HUD не сберечь: {e}"))?;
                    }
                    write(HUD, &b)?;
                }
                s.log(&format!("{who}: свой HUD сохранён и разослан"));
                self.hud_all(s);
                Ok(json!({"ok": true}))
            }
            "hud_reset" => {
                {
                    let _g = self.files.lock().unwrap();
                    if std::path::Path::new(HUD).is_file() {
                        std::fs::rename(HUD, format!("{HUD}.bak")).map_err(|e| e.to_string())?;
                    }
                }
                s.log(&format!("{who}: HUD — как по умолчанию"));
                self.hud_all(s);
                Ok(json!({"ok": true}))
            }
            "hud_restore" => {
                let _g = self.files.lock().unwrap();
                let bak = std::fs::read(format!("{HUD}.bak")).map_err(|_| "прошлого HUD нет".to_string())?;
                if let Ok(now) = std::fs::read(HUD) {
                    write(&format!("{HUD}.bak"), &now)?;
                }
                write(HUD, &bak)?;
                drop(_g);
                s.log(&format!("{who}: HUD — вернул прошлый"));
                self.hud_all(s);
                Ok(json!({"ok": true}))
            }
            "npcs" => {
                // список ведёт модуль npc — только читаем его файл
                let v = read("module/npc/npcs.json").unwrap_or_default();
                let l: Vec<Value> = v.as_object().into_iter().flatten().map(|(k, n)| json!({"id": k, "label": n["lines"], "model": n["model"], "actions": n["actions"]})).collect();
                Ok(json!({"ok": true, "npcs": l}))
            }
            "bind" => {
                let npc = q["npc"].as_str().unwrap_or("");
                if load(id).is_none() {
                    return Err(format!("меню «{id}» ещё не сохранено на сервере"));
                }
                if npc.is_empty() || npc.len() > 32 || !npc.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-') {
                    return Err("неверный id НПС".into());
                }
                let have = read("module/npc/npcs.json").unwrap_or_default();
                if have.get(npc).is_none() {
                    return Err(format!("НПС «{npc}» нет; создать в игре: /npc create {npc}"));
                }
                // командами самого автора: права на НПС проверит модуль npc
                if q["replace"].as_bool() == Some(true) {
                    s.run_command(Some(p), &format!("npc action {npc} clear"));
                }
                s.run_command(Some(p), &format!("npc action {npc} add cmd:ui {id}"));
                Ok(json!({"ok": true, "sent": true}))
            }
            x => Err(format!("не знаю действия «{x}»")),
        }
    }
}

impl Module for Canvas {
    fn enable(&self, s: &Server) {
        for d in ["menus", "images"] {
            if let Err(e) = std::fs::create_dir_all(format!("{DIR}/{d}")) {
                s.log(&format!("папка {DIR}/{d}: {e}"));
            }
        }
        s.register_command("ui", "меню сервера: /ui <название>");
        // модуль перезагрузили на ходу: спросить клиентов заново (HELLO они шлют только при входе)
        for p in s.players() {
            self.send(s, p, 5, &[]);
        }
    }

    fn join(&self, s: &Server, p: Player) {
        self.studio(s, p);
    }

    fn quit(&self, _s: &Server, p: Player) {
        let mut st = self.st.lock().unwrap();
        st.able.remove(&p);
        st.open.remove(&p);
        st.clicks.remove(&p);
        st.parts.retain(|k, _| k.0 != p);
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if name != "ui" {
            return false;
        }
        let a: Vec<&str> = args.split_whitespace().collect();
        let boss = s.has_perm(p, PERM);
        match a.as_slice() {
            ["dot"] if boss => self.dot_key(s, p, false),
            ["dot", "off"] if boss => self.dot_key(s, p, true),
            ["studio", v @ ("on" | "off")] if boss => {
                let Some(n) = s.player_name(p).map(|n| n.to_lowercase()) else { return true };
                {
                    let _g = self.files.lock().unwrap();
                    let mut cfg = config();
                    let mut l = authors(&cfg);
                    l.retain(|x| *x != n);
                    if *v == "on" {
                        l.push(n);
                    }
                    cfg["studio"] = json!(l);
                    if let Err(e) = write(&format!("{DIR}/config.json"), &serde_json::to_vec_pretty(&cfg).unwrap()) {
                        s.send_message(p, &format!("§c{e}"));
                        return true;
                    }
                }
                let able = self.st.lock().unwrap().able.contains(&p);
                self.studio(s, p);
                s.send_message(
                    p,
                    match (*v, able) {
                        ("on", true) => "§aGPT подключён к игре. §7Пишите ему в Codex. Выключить: /ui studio off",
                        ("on", false) => "§eВключено, но клиент старый: обновите его и зайдите снова.",
                        _ => "§7GPT отключён от игры.",
                    },
                );
            }
            ["list"] | [] if boss => {
                let l = list();
                s.send_message(p, &format!("§6Меню ({}): §f{}", l.len(), if l.is_empty() { "пока нет".into() } else { l.join(", ") }));
                s.send_message(p, "§7/ui <название> — открыть | /ui delete <название> | /ui studio on|off — GPT в Codex | /ui dot — ключ для Dot");
            }
            ["delete", id] if boss => {
                let _g = self.files.lock().unwrap();
                // не насовсем: остаётся .bak
                let ok = valid_id(id) && std::fs::rename(menu_path(id), format!("{DIR}/menus/{id}.bak")).is_ok();
                s.send_message(p, &if ok { format!("§aМеню {id} удалено.") } else { format!("§cМеню «{id}» нет.") });
                if ok {
                    s.log(&format!("{}: меню {id} удалено", s.player_name(p).unwrap_or_default()));
                }
            }
            [id] => self.show(s, p, &id.to_lowercase()),
            _ => {
                s.send_message(p, "§7/ui <название> — открыть меню");
            }
        }
        true
    }

    fn http(&self, s: &Server, id: u64, method: &str, path: &str, auth: &str, body: &[u8]) -> bool {
        self.dot_http(s, id, method, path, auth, body)
    }

    fn plugin_message(&self, s: &Server, p: Player, channel: &str, d: &[u8]) -> bool {
        // ядро: /modes, /menu — открыть меню «modes» из студии вместо встроенного, если оно есть и клиент умеет холст
        if channel == "MC189|ModesOpen" {
            if load("modes").is_none() || !self.st.lock().unwrap().able.contains(&p) {
                return false;
            }
            self.show(s, p, "modes");
            return true;
        }
        if channel != "MC189|CanvasC" || d.is_empty() {
            return false;
        }
        match d[0] {
            0 => {
                self.st.lock().unwrap().able.insert(p);
                self.studio(s, p);
                self.send_hud(s, p);
            }
            1 => {
                // как MC189|AssetC у ядра: длина, sha, i32 смещение → MC189|Asset 2 PART
                if d.len() != 70 || d[1] != 64 {
                    return true;
                }
                let sha = std::str::from_utf8(&d[2..66]).unwrap_or("");
                let off = i32at(d, 66).unwrap_or(-1);
                if !valid_sha(sha) || off < 0 {
                    return true;
                }
                if let Ok(f) = std::fs::read(format!("{DIR}/images/{sha}")) {
                    let off = off as usize;
                    if off <= f.len() {
                        let mut v = vec![2, 64];
                        v.extend_from_slice(sha.as_bytes());
                        v.extend_from_slice(&(off as i32).to_be_bytes());
                        v.extend_from_slice(&(f.len() as i32).to_be_bytes());
                        v.extend_from_slice(&f[off..(off + PART).min(f.len())]);
                        s.send_plugin(p, "MC189|Asset", &v);
                    }
                }
            }
            2 => self.click(s, p, &d[1..]),
            3 => {
                let mut st = self.st.lock().unwrap();
                if st.open.get(&p).is_some_and(|m| m.as_bytes() == &d[1..]) {
                    st.open.remove(&p);
                }
            }
            4 => self.part(s, p, &d[1..]),
            6 => self.dot_shot_part(s, p, &d[1..]),
            _ => {}
        }
        true
    }
}

module!(Canvas, "canvas", "0.1.0");

#[cfg(test)]
mod tests {
    use super::*;

    fn allowed() -> Vec<String> {
        commands(&json!({}))
    }

    #[test]
    fn actions() {
        for a in ["", "close", "tab:guns", "menu:shop", "cmd:menu", "cmd:/case open gold", "msg:&aПривет"] {
            assert!(check_action(a, &allowed()).is_ok(), "{a}");
        }
        for a in ["cmd:op Bob", "cmd:/OP Bob", "cmd: ban x", "console:stop", "menu:../x", "cmd:", "cmd:menu\nop x", "tab:", "что-то"] {
            assert!(check_action(a, &allowed()).is_err(), "{a}");
        }
        assert!(check_action("cmd:buy ak", &commands(&json!({"commands": ["buy"]}))).is_ok());
        assert!(check_action("cmd:menu", &commands(&json!({"commands": ["buy"]}))).is_err());
    }

    #[test]
    fn demo_passes_and_mistakes_are_listed() {
        let doc: Value = serde_json::from_str(include_str!("../../../loader/res/mc189_gui/canvas_demo.json")).unwrap();
        assert_eq!(check(&doc, &allowed()), Vec::<String>::new());
        let bad = json!({"id": "Плохо", "els": [{"id": "a", "type": "rect"}, {"id": "a", "type": "круг"}, {"id": "b", "type": "button", "action": "cmd:op x"}, {"id": "c", "type": "image", "img": "../../x"}]});
        assert_eq!(check(&bad, &allowed()).len(), 5);
    }

    #[test]
    fn hud_checked() {
        assert!(check_hud(&json!({"hide": ["health", "xp"], "els": [{"id": "a", "type": "bar", "value": "{health}"}]})).is_empty());
        assert!(check_hud(&json!({})).is_empty());
        assert_eq!(check_hud(&json!({"hide": ["сердца"], "els": [{"id": "a", "type": "button"}, {"id": "a", "type": "rect"}]})).len(), 3);
    }

    #[test]
    fn names_filled() {
        let mut d = json!({"els": [{"id": "t", "text": "{player}, онлайн {online}"}, {"id": "r"}]});
        fill(&mut d, "Bob", 3);
        assert_eq!(d["els"][0]["text"], "Bob, онлайн 3");
        assert!(d["els"][1].get("text").is_none());
    }
}
