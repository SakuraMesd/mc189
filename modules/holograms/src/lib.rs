//! Голограммы (docs/HOLO.md): панели, которые рисует загрузчик — текст с HEX/градиентами/радугой, свои шрифты,
//! фон (цвет, рамка, картинка), картинки в тексте, видео, анимации, поворот к игроку или неподвижно, страницы.
//! Хранятся в module/holograms/holograms.json; ресурсы — module/holograms/{fonts,images,videos}/ (TTF/OTF, PNG/JPG,
//! .mjv — tools/holo_video.py). Редактор в игре — /holo edit (MC189|HoloEd, право holograms.admin).
//! Холсты (style.board, docs/HOLO2.md): слои где угодно, рисунки кистью. Рисует их клиентский модуль modules189/holograms;
//! ядру и старым клиентам холст показан пустой панелью. Рисунки редактор присылает частями — images/paint_<id>_<слой>.png.
//! Подстановка в тексте: {online} — игроков онлайн (обновляется раз в секунду).
use mc189_module_api::*;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::Mutex;

const DIR: &str = "module/holograms";
const FILE: &str = "module/holograms/holograms.json";
const TPL_FILE: &str = "module/holograms/templates.json";
const MAX_TPL: usize = 100;
/// картинки для вида шаблона в списке: крупнее не показываем
const MAX_PIC: u64 = 1_500_000;
const PERM: &str = "holograms.admin";
const CH: &str = "MC189|HoloEd";
const MAX_LINES: usize = 32;
const MAX_STYLE: usize = 25000;
const MAX_UPLOAD: usize = 12 << 20;
/// высота холста, если не записана (Board.java)
const BOARD_H: f64 = 160.0;

#[derive(Serialize, Deserialize, Clone)]
struct Holo {
    world: u32,
    x: f64,
    y: f64,
    z: f64,
    /// стиль панели (docs/HOLO.md §2)
    #[serde(default)]
    style: Value,
    /// старый формат (строки на стойках) — переносится в style.lines при загрузке
    #[serde(default, skip_serializing)]
    lines: Vec<String>,
}

#[derive(Default)]
struct St {
    holos: BTreeMap<String, Holo>,
    handles: BTreeMap<String, u32>,
    online: usize,
    ticks: u64,
    /// шаблоны: название → стиль с холстом; рисунки у каждого свои
    tpls: BTreeMap<String, Value>,
    /// недокачанные картинки редактора: игрок → файл
    up: HashMap<Player, Up>,
}

struct Up {
    name: String,
    all: usize,
    data: String,
}

#[derive(Default)]
struct Holograms {
    st: Mutex<St>,
}

fn valid_id(id: &str) -> bool {
    !id.is_empty() && id.len() <= 32 && id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

/// Строки стиля (первая страница).
fn lines_of(style: &Value) -> Vec<String> {
    style.get("lines").and_then(Value::as_array).map_or_else(Vec::new, |a| a.iter().map(|l| l.as_str().unwrap_or("").to_string()).collect())
}

fn set_lines(style: &mut Value, lines: Vec<String>) {
    if !style.is_object() {
        *style = json!({});
    }
    style["lines"] = json!(lines);
    let first = style["lines"].clone();
    if let Some(pages) = style.get_mut("pages").and_then(Value::as_array_mut) {
        if !pages.is_empty() {
            pages[0] = first;
        }
    }
}

fn subst(v: &mut Value, online: usize) {
    match v {
        Value::String(s) if s.contains("{online}") => *s = s.replace("{online}", &online.to_string()),
        Value::Array(a) => a.iter_mut().for_each(|x| subst(x, online)),
        _ => {}
    }
}

fn board(style: &Value) -> Option<&Value> {
    style.get("board").filter(|b| b.is_object())
}

/// Слои всех страниц холста.
fn layers(board: &Value) -> impl Iterator<Item = &Value> {
    board["pages"].as_array().into_iter().flatten().flat_map(|p| p.as_array().into_iter().flatten())
}

/// Панель холста для ядра: сам холст, а файлы — там, где ядро ищет их в прежнем формате (строки второй страницы, которая не показывается).
fn board_panel(b: &Value, online: usize) -> Value {
    let (mut refs, mut video) = (Vec::new(), None);
    let mut add = |t: String| {
        if !refs.contains(&t) {
            refs.push(t);
        }
    };
    for l in layers(b) {
        let src = l["src"].as_str().unwrap_or("");
        match l["type"].as_str().unwrap_or("shape") {
            "image" | "paint" if !src.is_empty() => add(format!("<img:{src}>")),
            "video" if !src.is_empty() => video = Some(src.to_string()),
            "text" => {
                if let Some(f) = l["font"].as_str().filter(|f| !f.is_empty()) {
                    add(format!("<font:{f}>"));
                }
                for tag in ["<img:", "<font:"] {
                    for q in l["text"].as_str().unwrap_or("").split(tag).skip(1) {
                        add(format!("{tag}{}>", q.split(['>', ':']).next().unwrap_or("").trim()));
                    }
                }
            }
            _ => {}
        }
    }
    let mut p = json!({ "board": b, "online": online, "opacity": 0, "pages": [[], refs], "page_time": 1e9 });
    if let Some(v) = video {
        p["video"] = json!({ "src": v });
    }
    p
}

/// Куда повёрнута: в холсте и в прежнем стиле ключи разные.
fn pose(style: &mut Value, yaw: f64, pitch: f64, center: bool) {
    let yaw = ((yaw + 180.0).rem_euclid(360.0) - 180.0).round();
    if !style.is_object() {
        *style = json!({});
    }
    let is_board = board(style).is_some();
    let o = if is_board { &mut style["board"] } else { style };
    o[if is_board { "look" } else { "billboard" }] = json!("fixed");
    o["yaw"] = json!(yaw);
    o["pitch"] = json!(pitch);
    if is_board {
        o["roll"] = json!(0);
    }
    if center {
        o["anchor"] = json!("center");
    }
}

/// Сколько от точки голограммы до её середины.
fn half(style: &Value) -> f64 {
    let Some(b) = board(style) else { return if style["anchor"] == "center" { 0.0 } else { 0.4 } };
    if b["anchor"].as_str() == Some("bottom") {
        b["h"].as_f64().unwrap_or(BOARD_H) / b["ppb"].as_f64().unwrap_or(100.0).max(1.0) / 2.0
    } else {
        0.0
    }
}

fn dir(yaw: f64, pitch: f64) -> [f64; 3] {
    let (y, p) = (yaw.to_radians(), pitch.to_radians());
    [-y.sin() * p.cos(), -p.sin(), y.cos() * p.cos()]
}

/// Сторона поверхности по трём соседним точкам попадания (ступеньки и плиты — не кубы); None — край, не поймёшь.
fn normal(a: [f64; 3], b: [f64; 3], c: [f64; 3], d: [f64; 3]) -> Option<[f64; 3]> {
    // одна координата у всех трёх точек общая — поперёк неё и стоит поверхность
    let i = (0..3).find(|&i| d[i].abs() > 1e-6 && (b[i] - a[i]).abs() < 1e-6 && (c[i] - a[i]).abs() < 1e-6)?;
    let mut r = [0.0; 3];
    r[i] = -d[i].signum();
    Some(r)
}

/// Поворот голограммы, лежащей на поверхности: стены — по стороне, пол и потолок — как стоит игрок.
fn on_side(n: [f64; 3], yaw: f64) -> (f64, f64) {
    if n[1] != 0.0 {
        ((yaw / 90.0).round() * 90.0, 90.0 * n[1])
    } else if n[0] != 0.0 {
        (90.0 * n[0], 0.0)
    } else {
        (if n[2] > 0.0 { 180.0 } else { 0.0 }, 0.0)
    }
}

/// Имя картинки от редактора: только свои приставки — файлы, положенные на сервер руками, редактор не перезапишет.
fn upload_name(n: &str) -> bool {
    let l = n.to_ascii_lowercase();
    n.len() <= 90
        && ["paint_", "pic_", "paste_"].iter().any(|p| n.starts_with(p))
        && [".png", ".jpg"].iter().any(|e| l.ends_with(e))
        && n.bytes().all(|b| b.is_ascii_alphanumeric() || b"_-.".contains(&b))
        && !n.contains("..")
}

fn base64(s: &str) -> Option<Vec<u8>> {
    let s = s.trim_end_matches('=');
    let mut out = Vec::with_capacity(s.len() * 3 / 4);
    let (mut acc, mut bits) = (0u32, 0);
    for b in s.bytes() {
        let v = match b {
            b'A'..=b'Z' => b - b'A',
            b'a'..=b'z' => b - b'a' + 26,
            b'0'..=b'9' => b - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            _ => return None,
        };
        acc = acc << 6 | v as u32;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push((acc >> bits) as u8);
            acc &= (1 << bits) - 1;
        }
    }
    Some(out)
}

/// У копии и у переименованной — свои файлы рисунков.
fn own_paints(style: &mut Value, id: &str) {
    copy_paints(style, id, "");
}

/// Свои копии рисунков; mark — чтобы не задеть прежний файл этой же голограммы.
fn copy_paints(style: &mut Value, id: &str, mark: &str) {
    let Some(pages) = style.pointer_mut("/board/pages").and_then(Value::as_array_mut) else { return };
    for l in pages.iter_mut().filter_map(Value::as_array_mut).flatten() {
        if l["type"] != "paint" {
            continue;
        }
        let Some(src) = l["src"].as_str().filter(|s| upload_name(s)).map(str::to_string) else { continue };
        let to = format!("paint_{id}_{}{mark}.png", l["id"].as_str().unwrap_or("l"));
        if to != src && upload_name(&to) && std::fs::copy(format!("{DIR}/images/{src}"), format!("{DIR}/images/{to}")).is_ok() {
            l["src"] = json!(to);
        }
    }
}

/// Рисунки, которых неделю нет ни на одной голограмме (удалены, отменены), — убрать.
fn sweep(holos: &BTreeMap<String, Holo>, tpls: &BTreeMap<String, Value>) {
    let styles = holos.values().map(|h| &h.style).chain(tpls.values());
    let used: HashSet<&str> = styles.filter_map(board).flat_map(layers).filter_map(|l| l["src"].as_str()).collect();
    for n in files("images", &[".png"]).iter().filter(|n| n.starts_with("paint_") && !used.contains(n.as_str())) {
        let p = format!("{DIR}/images/{n}");
        let old = std::fs::metadata(&p).and_then(|m| m.modified()).ok().and_then(|t| t.elapsed().ok());
        if old.is_some_and(|d| d.as_secs() > 7 * 86400) {
            let _ = std::fs::remove_file(p);
        }
    }
}

fn spec(id: &str, h: &Holo, online: usize) -> String {
    let mut p = match board(&h.style) {
        Some(b) => board_panel(b, if uses_online(h) { online } else { 0 }),
        None if h.style.is_object() => h.style.clone(),
        None => json!({}),
    };
    for k in ["lines", "pages"] {
        if let Some(v) = p.get_mut(k) {
            subst(v, online);
        }
    }
    p["tag"] = json!(id);
    json!({ "type": "panel", "world": h.world, "x": h.x, "y": h.y, "z": h.z, "panel": p }).to_string()
}

fn uses_online(h: &Holo) -> bool {
    h.style.to_string().contains("{online}")
}

/// Название шаблона: любые буквы, без переносов и крайних пробелов.
fn tpl_name(n: &str) -> Option<String> {
    let n = n.trim();
    (!n.is_empty() && n.chars().count() <= 32 && !n.chars().any(char::is_control)).then(|| n.to_string())
}

/// Чьё имя в файлах рисунков шаблона: название может быть и русским.
fn tpl_key(name: &str) -> String {
    let h = name.bytes().fold(0xcbf2_9ce4_8422_2325u64, |h, b| (h ^ b as u64).wrapping_mul(0x100_0000_01b3));
    format!("tpl{h:016x}")
}

/// Метка, какой ещё не было.
fn mark() -> String {
    let t = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_millis());
    format!("_{t:x}")
}

fn load_tpls() -> Result<BTreeMap<String, Value>, String> {
    match std::fs::read_to_string(TPL_FILE) {
        Ok(t) => serde_json::from_str(&t).map_err(|e| format!("{TPL_FILE}: {e}")),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(BTreeMap::new()),
        Err(e) => Err(format!("{TPL_FILE}: {e}")),
    }
}

fn save_tpls(t: &BTreeMap<String, Value>) -> Result<(), String> {
    let tmp = format!("{TPL_FILE}.tmp");
    std::fs::write(&tmp, serde_json::to_string_pretty(t).unwrap()).map_err(|e| e.to_string())?;
    std::fs::rename(&tmp, TPL_FILE).map_err(|e| e.to_string())
}

fn to_base64(d: &[u8]) -> String {
    const A: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut s = String::with_capacity(d.len().div_ceil(3) * 4);
    for c in d.chunks(3) {
        let v = (c[0] as u32) << 16 | (*c.get(1).unwrap_or(&0) as u32) << 8 | *c.get(2).unwrap_or(&0) as u32;
        for i in 0..4 {
            s.push(if i > c.len() { '=' } else { A[(v >> (18 - 6 * i) & 63) as usize] as char });
        }
    }
    s
}

fn load() -> Result<BTreeMap<String, Holo>, String> {
    let mut m: BTreeMap<String, Holo> = match std::fs::read_to_string(FILE) {
        Ok(t) => serde_json::from_str(&t).map_err(|e| format!("{FILE}: {e}"))?,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => BTreeMap::new(),
        Err(e) => return Err(format!("{FILE}: {e}")),
    };
    // старый формат: строки → панель с похожим видом (полупрозрачный фон, к игроку)
    for h in m.values_mut() {
        if !h.style.is_object() {
            h.style = json!({ "lines": std::mem::take(&mut h.lines), "bg": { "alpha": 0.25 } });
        }
    }
    Ok(m)
}

fn save(h: &BTreeMap<String, Holo>) -> Result<(), String> {
    std::fs::create_dir_all(DIR).map_err(|e| e.to_string())?;
    let tmp = format!("{FILE}.tmp");
    std::fs::write(&tmp, serde_json::to_string_pretty(h).unwrap()).map_err(|e| e.to_string())?;
    std::fs::rename(&tmp, FILE).map_err(|e| e.to_string())
}

fn files(kind: &str, ext: &[&str]) -> Vec<String> {
    let mut v: Vec<String> = std::fs::read_dir(format!("{DIR}/{kind}"))
        .map(|r| {
            r.flatten()
                .filter_map(|e| e.file_name().to_str().map(str::to_string))
                .filter(|n| !n.starts_with('.') && ext.iter().any(|x| n.to_ascii_lowercase().ends_with(x)))
                .collect()
        })
        .unwrap_or_default();
    v.sort();
    v
}

fn assets() -> Value {
    json!({
        "fonts": files("fonts", &[".ttf", ".otf"]),
        "images": files("images", &[".png", ".jpg", ".jpeg"]),
        "videos": files("videos", &[".mjv"]),
    })
}

/// Значение для /holo style: число, true/false, null («-»), иначе строка.
fn value_of(s: &str) -> Value {
    if s == "-" || s == "null" {
        Value::Null
    } else if s == "true" || s == "on" {
        Value::Bool(true)
    } else if s == "false" || s == "off" {
        Value::Bool(false)
    } else if let Ok(f) = s.parse::<f64>() {
        json!(f)
    } else {
        Value::String(s.to_string())
    }
}

impl Holograms {
    fn show(&self, s: &Server, st: &mut St, id: &str) {
        let Some(h) = st.holos.get(id) else {
            if let Some(handle) = st.handles.remove(id) {
                s.entity_remove(handle);
            }
            return;
        };
        let sp = spec(id, h, st.online);
        match st.handles.get(id) {
            Some(&handle) if s.entity_update(handle, &sp) => {}
            _ => {
                if let Some(handle) = st.handles.remove(id) {
                    s.entity_remove(handle);
                }
                if let Some(handle) = s.entity_create(&sp) {
                    st.handles.insert(id.to_string(), handle);
                }
            }
        }
    }

    fn show_all(&self, s: &Server, st: &mut St) {
        for (_, h) in std::mem::take(&mut st.handles) {
            s.entity_remove(h);
        }
        let ids: Vec<String> = st.holos.keys().cloned().collect();
        for id in ids {
            self.show(s, st, &id);
        }
    }

    /// Изменили id: показать, сохранить; ошибка сохранения — игроку.
    fn commit(&self, s: &Server, p: Player, st: &mut St, id: &str) -> bool {
        st.online = s.players().len();
        self.show(s, st, id);
        match save(&st.holos) {
            Ok(()) => true,
            Err(e) => {
                s.send_message(p, &format!("§cНе сохранено: {e}"));
                false
            }
        }
    }

    fn changed(&self, s: &Server, p: Player, st: &mut St, id: &str, msg: &str) {
        if self.commit(s, p, st, id) {
            s.send_message(p, &format!("§a{msg}"));
        }
    }

    fn reply(&self, s: &Server, p: Player, v: Value) {
        let d = v.to_string();
        if d.len() <= 32000 {
            s.send_plugin(p, CH, d.as_bytes());
        } else {
            s.send_plugin(p, CH, json!({ "msg": "ответ больше 32 КБ" }).to_string().as_bytes());
        }
    }

    fn state(&self, s: &Server, p: Player, st: &St, op: &str, sel: Option<&str>) -> Value {
        let mut v = json!({ "op": op, "ids": st.holos.keys().collect::<Vec<_>>(), "assets": assets() });
        if let Some(id) = sel.filter(|id| st.holos.contains_key(*id)) {
            v["id"] = json!(id);
            let h = &st.holos[id];
            v["style"] = h.style.clone();
            v["place"] = json!([h.world, h.x, h.y, h.z]);
        }
        if let Some(pos) = s.player_pos(p) {
            let far = |h: &Holo| (((h.x - pos.x).powi(2) + (h.y - pos.y).powi(2) + (h.z - pos.z).powi(2)).sqrt() * 10.0).round() / 10.0;
            v["far"] = st.holos.iter().filter(|(_, h)| h.world == pos.world).map(|(id, h)| (id.clone(), json!(far(h)))).collect::<serde_json::Map<_, _>>().into();
        }
        v
    }

    fn here(s: &Server, p: Player) -> Option<(u32, f64, f64, f64, f32)> {
        s.player_pos(p).map(|pos| (pos.world, pos.x, pos.y + 2.4, pos.z, pos.yaw))
    }

    /// Перед глазами, в двух с половиной блоках: (мир, точка, куда смотрит игрок).
    fn front(s: &Server, p: Player) -> Option<(u32, [f64; 3], f64)> {
        let pos = s.player_pos(p)?;
        let d = dir(pos.yaw as f64, 0.0);
        Some((pos.world, [pos.x + d[0] * 2.5, pos.y + 1.6, pos.z + d[2] * 2.5], pos.yaw as f64))
    }

    /// Поверхность в прицеле: (мир, точка, сторона, поворот игрока).
    fn surface(s: &Server, p: Player) -> Option<(u32, [f64; 3], [f64; 3], f64)> {
        let pos = s.player_pos(p)?;
        let (from, d) = ([pos.x, pos.y + 1.62, pos.z], dir(pos.yaw as f64, pos.pitch as f64));
        let ray = |d: [f64; 3]| Some(s.raycast(pos.world, from, d, 48.0, Some(p))).filter(|h| h.kind == 1);
        let h = ray(d)?;
        let at = [h.x, h.y, h.z];
        // два соседних луча: вбок и вверх
        let (a, b) = (dir(pos.yaw as f64 + 0.15, pos.pitch as f64), dir(pos.yaw as f64, pos.pitch as f64 + if pos.pitch > 0.0 { -0.15 } else { 0.15 }));
        let pt = |h: Hit| [h.x, h.y, h.z];
        let n = ray(a).zip(ray(b)).and_then(|(a, b)| normal(at, pt(a), pt(b), d)).unwrap_or_else(|| {
            let o = [at[0] - h.bx as f64, at[1] - h.by as f64, at[2] - h.bz as f64];
            let gap = |i: usize| if d[i] > 0.0 { o[i].abs() } else { (1.0 - o[i]).abs() };
            let i = (0..3).filter(|&i| d[i] != 0.0).min_by(|&a, &b| gap(a).total_cmp(&gap(b))).unwrap_or(2);
            let mut n = [0.0; 3];
            n[i] = -d[i].signum();
            n
        });
        Some((pos.world, at, n, pos.yaw as f64))
    }

    /// Кусок картинки от редактора; последний — сохранить и показать.
    fn upload(&self, s: &Server, p: Player, st: &mut St, v: &Value) {
        let (name, all, at) = (v["name"].as_str().unwrap_or(""), v["all"].as_u64().unwrap_or(0) as usize, v["at"].as_u64().unwrap_or(0) as usize);
        let data = v["data"].as_str().unwrap_or("");
        if !upload_name(name) || all == 0 || all > MAX_UPLOAD {
            return self.reply(s, p, json!({ "msg": "картинка не принята: имя или размер" }));
        }
        if at == 0 {
            st.up.insert(p, Up { name: name.to_string(), all, data: String::new() });
        }
        let Some(u) = st.up.get_mut(&p).filter(|u| u.name == name && u.all == all && u.data.len() == at && at + data.len() <= all) else {
            st.up.remove(&p);
            return self.reply(s, p, json!({ "msg": "картинка сбилась при отправке, попробуй ещё раз" }));
        };
        u.data.push_str(data);
        if u.data.len() < all {
            return;
        }
        let u = st.up.remove(&p).unwrap();
        let Some(d) = base64(&u.data).filter(|d| d.starts_with(b"\x89PNG") || d.starts_with(&[0xFF, 0xD8, 0xFF])) else {
            return self.reply(s, p, json!({ "msg": "это не PNG и не JPG" }));
        };
        let path = format!("{DIR}/images/{name}");
        let _ = std::fs::create_dir_all(format!("{DIR}/images"));
        if let Err(e) = std::fs::write(format!("{path}.tmp"), d).and_then(|_| std::fs::rename(format!("{path}.tmp"), &path)) {
            return self.reply(s, p, json!({ "msg": format!("картинка не сохранилась: {e}") }));
        }
        // тот же файл на голограммах — показать новый
        let ids: Vec<String> = st.holos.iter().filter(|(_, h)| board(&h.style).is_some_and(|b| layers(b).any(|l| l["src"] == name))).map(|(k, _)| k.clone()).collect();
        for id in ids {
            self.show(s, st, &id);
        }
        self.reply(s, p, json!({ "op": "uploaded", "name": name }));
    }

    /// Список шаблонов; done — что сделали: (название, слово).
    fn tpls(&self, s: &Server, p: Player, st: &St, done: Option<(&str, &str)>) {
        let mut v = json!({ "op": "tpls", "names": st.tpls.keys().collect::<Vec<_>>() });
        if let Some((name, how)) = done {
            v["changed"] = json!(name);
            (v["msg"], v["ok"]) = (json!(format!("Шаблон «{name}» {how}")), json!(true));
        }
        self.reply(s, p, v);
    }

    fn new_id(st: &St) -> String {
        (1..).map(|n| format!("holo{n}")).find(|id| !st.holos.contains_key(id)).unwrap()
    }

    /// Сообщение редактора (JSON).
    fn editor(&self, s: &Server, p: Player, v: &Value) {
        let op = v["op"].as_str().unwrap_or("");
        let id = v["id"].as_str().unwrap_or("").to_string();
        let mut st = self.st.lock().unwrap();
        match op {
            "list" => self.reply(s, p, self.state(s, p, &st, "state", None)),
            "get" => self.reply(s, p, self.state(s, p, &st, "style", Some(&id))),
            "save" => {
                let style = v["style"].clone();
                if !style.is_object() || style.to_string().len() > MAX_STYLE {
                    return self.reply(s, p, json!({ "msg": "не сохранено: голограмма слишком большая" }));
                }
                let Some(h) = st.holos.get_mut(&id) else { return self.reply(s, p, json!({ "msg": "нет такой голограммы" })) };
                h.style = style;
                if !self.commit(s, p, &mut st, &id) {
                    self.reply(s, p, json!({ "msg": "ошибка сохранения" }));
                }
            }
            "create" => {
                let nid = Self::new_id(&st);
                let tpl = v["tpl"].as_str().and_then(|n| st.tpls.get(n)).cloned();
                if v["tpl"].is_string() && tpl.is_none() {
                    return self.reply(s, p, json!({ "msg": "Такого шаблона уже нет" }));
                }
                let given = tpl.as_ref().or(Some(&v["style"])).filter(|x| board(x).is_some() && x.to_string().len() <= MAX_STYLE);
                let h = if let Some(style) = given {
                    let Some((world, at, yaw)) = Self::front(s, p) else { return };
                    let mut style = style.clone();
                    pose(&mut style, yaw, 0.0, false);
                    if let Some(t) = &tpl {
                        // из шаблона: как смотрит и крен — его, поворот — к игроку
                        for k in ["look", "roll"] {
                            match t["board"].get(k) {
                                Some(q) => style["board"][k] = q.clone(),
                                None => drop(style["board"].as_object_mut().map(|o| o.remove(k))),
                            }
                        }
                        copy_paints(&mut style, &nid, &mark());
                    }
                    Holo { world, x: at[0], y: at[1] - half(&style), z: at[2], style, lines: Vec::new() }
                } else {
                    let Some((world, x, y, z, _)) = Self::here(s, p) else { return };
                    let style = json!({ "lines": ["<gradient:#7a5cff:#2ee6ff>Новая голограмма</gradient>"], "bg": { "alpha": 0.3 } });
                    Holo { world, x, y, z, style, lines: Vec::new() }
                };
                st.holos.insert(nid.clone(), h);
                self.commit(s, p, &mut st, &nid);
                self.reply(s, p, self.state(s, p, &st, "state", Some(&nid)));
            }
            "delete" => {
                st.holos.remove(&id);
                self.commit(s, p, &mut st, &id);
                let next = st.holos.keys().next().cloned();
                self.reply(s, p, self.state(s, p, &st, "state", next.as_deref()));
            }
            "upload" => self.upload(s, p, &mut st, v),
            "tpls" => self.tpls(s, p, &st, None),
            "tpl_save" => {
                let Some(name) = tpl_name(v["name"].as_str().unwrap_or("")) else {
                    return self.reply(s, p, json!({ "msg": "Назови шаблон: до 32 знаков" }));
                };
                let mut style = json!({ "board": v["style"]["board"] });
                if board(&style).is_none() || style.to_string().len() > MAX_STYLE {
                    return self.reply(s, p, json!({ "msg": "Шаблон не сохранён: голограмма слишком большая" }));
                }
                if !st.tpls.contains_key(&name) && st.tpls.len() >= MAX_TPL {
                    return self.reply(s, p, json!({ "msg": format!("Больше {MAX_TPL} шаблонов нельзя — удали лишние") }));
                }
                copy_paints(&mut style, &tpl_key(&name), &mark());
                let was = st.tpls.insert(name.clone(), style);
                if let Err(e) = save_tpls(&st.tpls) {
                    match was {
                        Some(w) => st.tpls.insert(name, w),
                        None => st.tpls.remove(&name),
                    };
                    return self.reply(s, p, json!({ "msg": format!("Шаблон не сохранён: {e}") }));
                }
                self.tpls(s, p, &st, Some((&name, if was.is_some() { "заменён" } else { "сохранён" })));
            }
            "tpl_delete" => {
                let name = v["name"].as_str().unwrap_or("");
                let Some(was) = st.tpls.remove(name) else { return self.tpls(s, p, &st, None) };
                if let Err(e) = save_tpls(&st.tpls) {
                    st.tpls.insert(name.to_string(), was);
                    return self.reply(s, p, json!({ "msg": format!("Не удалилось: {e}") }));
                }
                self.tpls(s, p, &st, Some((name, "удалён")));
            }
            // вид для списка; use — поставить на голограмму id: у неё будут свои рисунки
            "tpl_get" => {
                let name = v["name"].as_str().unwrap_or("");
                let Some(mut style) = st.tpls.get(name).cloned() else { return self.tpls(s, p, &st, None) };
                let using = v["use"] == true && st.holos.contains_key(&id);
                if using {
                    copy_paints(&mut style, &id, &mark());
                }
                self.reply(s, p, json!({ "op": "tpl", "name": name, "style": style, "use": using, "for": id }));
            }
            "pic" => {
                let (name, at) = (v["name"].as_str().unwrap_or(""), v["at"].as_u64().unwrap_or(0) as usize);
                let path = format!("{DIR}/images/{name}");
                // только картинки из шаблонов
                let known = st.tpls.values().filter_map(board).flat_map(layers).any(|l| l["src"] == name);
                let fits = known && !name.contains(['/', '\\', ':']) && std::fs::metadata(&path).is_ok_and(|m| m.len() <= MAX_PIC);
                let d = if fits { std::fs::read(&path).unwrap_or_default() } else { Vec::new() };
                let part = d.get(at..(at + 18_000).min(d.len())).unwrap_or(&[]);
                self.reply(s, p, json!({ "op": "pic", "name": name, "at": at, "all": d.len(), "data": to_base64(part) }));
            }
            "dup" => {
                let Some(mut h) = st.holos.get(&id).cloned() else { return };
                let nid = Self::new_id(&st);
                own_paints(&mut h.style, &nid);
                // рядом: вправо от зрителя
                let yaw = board(&h.style).map_or(&h.style, |b| b)["yaw"].as_f64().unwrap_or(0.0).to_radians();
                let w = board(&h.style).map_or(2.0, |b| b["w"].as_f64().unwrap_or(240.0) / b["ppb"].as_f64().unwrap_or(100.0).max(1.0)) + 0.3;
                h.x -= yaw.cos() * w;
                h.z -= yaw.sin() * w;
                st.holos.insert(nid.clone(), h);
                self.commit(s, p, &mut st, &nid);
                let mut r = self.state(s, p, &st, "state", Some(&nid));
                (r["msg"], r["ok"]) = (json!(format!("Копия — {nid}, рядом справа")), json!(true));
                self.reply(s, p, r);
            }
            "rename" => {
                let to = v["to"].as_str().unwrap_or("").to_string();
                if !valid_id(&to) {
                    return self.reply(s, p, json!({ "msg": "Название: латиница, цифры, _ и -, до 32" }));
                }
                if st.holos.contains_key(&to) {
                    return self.reply(s, p, json!({ "msg": "Такое название уже есть" }));
                }
                let Some(mut h) = st.holos.remove(&id) else { return };
                own_paints(&mut h.style, &to);
                st.holos.insert(to.clone(), h);
                self.show(s, &mut st, &id);
                self.commit(s, p, &mut st, &to);
                let mut r = self.state(s, p, &st, "state", Some(&to));
                (r["msg"], r["ok"]) = (json!("Переименована"), json!(true));
                self.reply(s, p, r);
            }
            "place" => {
                let Some(h) = st.holos.get_mut(&id) else { return };
                let (Some(x), Some(y), Some(z)) = (v["x"].as_f64(), v["y"].as_f64(), v["z"].as_f64()) else { return };
                if ![x, y, z].iter().all(|c| c.is_finite() && c.abs() < 3e7) {
                    return;
                }
                (h.x, h.y, h.z) = (x, y, z);
                self.commit(s, p, &mut st, &id);
            }
            "wall" | "front" => {
                let Some(h) = st.holos.get_mut(&id) else { return };
                if op == "wall" {
                    let Some((world, at, n, yaw)) = Self::surface(s, p) else {
                        return self.reply(s, p, json!({ "msg": "Прицел ни на что не смотрит: закрой окно, наведись на стену и открой снова" }));
                    };
                    let (yaw, pitch) = on_side(n, yaw);
                    pose(&mut h.style, yaw, pitch, true);
                    (h.world, h.x, h.y, h.z) = (world, at[0] + n[0] * 0.02, at[1] + n[1] * 0.02, at[2] + n[2] * 0.02);
                } else {
                    let Some((world, at, yaw)) = Self::front(s, p) else { return };
                    pose(&mut h.style, yaw, 0.0, false);
                    (h.world, h.x, h.y, h.z) = (world, at[0], at[1] - half(&h.style), at[2]);
                }
                self.commit(s, p, &mut st, &id);
                let mut r = self.state(s, p, &st, "style", Some(&id));
                r["turn"] = json!(true);
                self.reply(s, p, r);
            }
            "goto" => {
                let Some(h) = st.holos.get(&id) else { return };
                let r = if s.player_pos(p).is_some_and(|q| q.world == h.world) {
                    let yaw = board(&h.style).map_or(&h.style, |b| b)["yaw"].as_f64().unwrap_or(0.0);
                    let d = dir(yaw, 0.0);
                    s.move_to(p, h.x - d[0] * 3.0, h.y, h.z - d[2] * 3.0);
                    json!({ "msg": "Ты у голограммы", "ok": true })
                } else {
                    json!({ "msg": "Она в другом мире" })
                };
                self.reply(s, p, r);
            }
            "movehere" | "face" | "nudge" => {
                let me = Self::here(s, p);
                let Some(h) = st.holos.get_mut(&id) else { return };
                match op {
                    "movehere" => {
                        if let Some((world, x, y, z, _)) = me {
                            (h.world, h.x, h.y, h.z) = (world, x, y, z);
                        }
                    }
                    "face" => {
                        if let Some((.., yaw)) = me {
                            // неподвижно, лицом к тому, кто нажал (как «к игроку по горизонтали» в этот момент)
                            pose(&mut h.style, yaw as f64, 0.0, false);
                        }
                    }
                    _ => {
                        let d = |k: &str| v[k].as_f64().unwrap_or(0.0).clamp(-16.0, 16.0);
                        h.x += d("dx");
                        h.y += d("dy");
                        h.z += d("dz");
                    }
                }
                self.commit(s, p, &mut st, &id);
                if op == "face" {
                    let mut r = self.state(s, p, &st, "style", Some(&id));
                    r["turn"] = json!(true);
                    self.reply(s, p, r);
                }
            }
            _ => {}
        }
    }
}

const HELP: &[&str] = &[
    "§e/holo edit [id] §7— редактор: холст, слои, кисть, картинки, образцы; без id — ближайшая",
    "§e/holo create <id> <текст> §7— голограмма над тобой | §e/holo delete <id> §7| §e/holo move <id>",
    "§e/holo add|set <id> [n] <текст> §7| §e/holo insert <id> <n> <текст> §7| §e/holo remove <id> <n>",
    "§e/holo style <id> <ключ> <значение> §7— например size 1.5, bg.alpha 0.4, billboard fixed, font Mono.ttf",
    "§e/holo list §7| §e/holo near §7| §e/holo files §7| §e/holo reload",
    "§7Цвета: &a, &#FF8800, <#FF8800>, <gradient:#f0f:#0ff>…</gradient>, <rainbow>, <b> <i> <u> <s> <wave> <shake>",
    "§7Картинки: <img:logo.png:2>, шрифт части текста: <font:Mono.ttf>…</font>. Подстановка {online}",
];

impl Module for Holograms {
    fn enable(&self, s: &Server) {
        s.register_command("holo", "голограммы (админ)");
        for d in ["fonts", "images", "videos"] {
            let _ = std::fs::create_dir_all(format!("{DIR}/{d}"));
        }
        let mut st = self.st.lock().unwrap();
        match load() {
            Ok(h) => st.holos = h,
            Err(e) => s.log(&format!("§c{e}")),
        }
        let mut whole = true;
        match load_tpls() {
            Ok(t) => st.tpls = t,
            Err(e) => {
                whole = false;
                s.log(&format!("§c{e}"));
            }
        }
        st.online = s.players().len();
        if whole {
            sweep(&st.holos, &st.tpls); // шаблоны не прочитались — их рисунки не трогать
        }
        self.show_all(s, &mut st);
        s.log(&format!("голограмм: {}", st.holos.len()));
    }

    fn tick(&self, s: &Server) {
        let mut st = self.st.lock().unwrap();
        st.ticks += 1;
        if st.ticks % 20 != 0 {
            return;
        }
        let online = s.players().len();
        if online == st.online {
            return;
        }
        st.online = online;
        let ids: Vec<String> = st.holos.iter().filter(|(_, h)| uses_online(h)).map(|(k, _)| k.clone()).collect();
        for id in ids {
            self.show(s, &mut st, &id);
        }
    }

    fn plugin_message(&self, s: &Server, p: Player, channel: &str, data: &[u8]) -> bool {
        if channel != CH {
            return false;
        }
        if !s.has_perm(p, PERM) {
            self.reply(s, p, json!({ "msg": "нет прав (holograms.admin)" }));
            return true;
        }
        if let Ok(v) = serde_json::from_slice::<Value>(data) {
            self.editor(s, p, &v);
        }
        true
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if name != "holo" && name != "hologram" {
            return false;
        }
        if !s.has_perm(p, PERM) {
            s.send_message(p, "§cНет прав (holograms.admin)");
            return true;
        }
        let a: Vec<&str> = args.split_whitespace().collect();
        let rest = |n: usize| -> String { args.split_whitespace().skip(n).collect::<Vec<_>>().join(" ") };
        let mut st = self.st.lock().unwrap();
        let msg = |t: &str| {
            s.send_message(p, t);
        };
        match a.as_slice() {
            ["edit", more @ ..] => {
                if let Some(id) = more.first().filter(|id| !st.holos.contains_key(**id)) {
                    msg(&format!("§cНет голограммы {id}"));
                    return true;
                }
                let sel = more.first().map(|x| x.to_string()).or_else(|| {
                    let pos = s.player_pos(p)?;
                    let far = |h: &Holo| (h.x - pos.x).powi(2) + (h.y - pos.y).powi(2) + (h.z - pos.z).powi(2);
                    st.holos.iter().filter(|(_, h)| h.world == pos.world).min_by(|a, b| far(a.1).total_cmp(&far(b.1))).map(|(k, _)| k.clone())
                });
                self.reply(s, p, self.state(s, p, &st, "open", sel.as_deref()));
            }
            ["create", id, ..] if a.len() >= 3 => {
                if !valid_id(id) {
                    msg("§cid: латиница, цифры, _ и -, до 32");
                } else if st.holos.contains_key(*id) {
                    msg("§cТакая уже есть");
                } else if let Some((world, x, y, z, _)) = Self::here(s, p) {
                    st.holos.insert(id.to_string(), Holo { world, x, y, z, style: json!({ "lines": [rest(2)], "bg": { "alpha": 0.3 } }), lines: Vec::new() });
                    self.changed(s, p, &mut st, id, &format!("Голограмма {id} создана. Редактор: /holo edit {id}"));
                } else {
                    msg("§cТолько в игре");
                }
            }
            ["add" | "set" | "insert" | "remove", id, ..] if st.holos.get(*id).is_some_and(|h| board(&h.style).is_some()) => {
                msg(&format!("§cЭто холст: текст — в редакторе, /holo edit {id}"));
            }
            ["add", id, ..] if a.len() >= 3 => match st.holos.get_mut(*id) {
                Some(h) => {
                    let mut l = lines_of(&h.style);
                    if l.len() >= MAX_LINES {
                        msg("§cСлишком много строк");
                        return true;
                    }
                    l.push(rest(2));
                    set_lines(&mut h.style, l);
                    self.changed(s, p, &mut st, id, "Строка добавлена");
                }
                None => msg("§cНет такой"),
            },
            [op @ ("set" | "insert"), id, n, ..] if a.len() >= 4 => {
                let text = rest(3);
                let n = n.parse::<usize>().unwrap_or(0);
                let Some(h) = st.holos.get_mut(*id) else {
                    msg("§cНет такой");
                    return true;
                };
                let mut l = lines_of(&h.style);
                let ok = if *op == "set" && (1..=l.len()).contains(&n) {
                    l[n - 1] = text;
                    true
                } else if *op == "insert" && (1..=l.len() + 1).contains(&n) && l.len() < MAX_LINES {
                    l.insert(n - 1, text);
                    true
                } else {
                    false
                };
                if ok {
                    set_lines(&mut h.style, l);
                    self.changed(s, p, &mut st, id, "Готово");
                } else {
                    msg("§cНет такой строки (с 1)");
                }
            }
            ["remove", id, n] => {
                let n = n.parse::<usize>().unwrap_or(0);
                let Some(h) = st.holos.get_mut(*id) else {
                    msg("§cНет такой");
                    return true;
                };
                let mut l = lines_of(&h.style);
                if (1..=l.len()).contains(&n) && l.len() > 1 {
                    l.remove(n - 1);
                    set_lines(&mut h.style, l);
                    self.changed(s, p, &mut st, id, "Строка убрана");
                } else {
                    msg("§cНет такой строки (последнюю не убрать — /holo delete)");
                }
            }
            ["style", id, key, value @ ..] if !value.is_empty() => {
                let Some(h) = st.holos.get_mut(*id) else {
                    msg("§cНет такой");
                    return true;
                };
                if !h.style.is_object() {
                    h.style = json!({});
                }
                let val = value_of(&value.join(" "));
                let parts: Vec<&str> = key.split('.').collect();
                let mut cur = &mut h.style;
                for (i, k) in parts.iter().enumerate() {
                    if i + 1 == parts.len() {
                        if val.is_null() {
                            if let Some(o) = cur.as_object_mut() {
                                o.remove(*k);
                            }
                        } else {
                            cur[*k] = val.clone();
                        }
                    } else {
                        if !cur[*k].is_object() {
                            cur[*k] = json!({});
                        }
                        cur = &mut cur[*k];
                    }
                }
                self.changed(s, p, &mut st, id, &format!("{key} = {val}"));
            }
            ["move", id] => match (st.holos.contains_key(*id), Self::here(s, p)) {
                (true, Some((world, x, y, z, _))) => {
                    let h = st.holos.get_mut(*id).unwrap();
                    (h.world, h.x, h.y, h.z) = (world, x, y, z);
                    self.changed(s, p, &mut st, id, "Перенесена");
                }
                _ => msg("§cНет такой"),
            },
            ["delete", id] => {
                if st.holos.remove(*id).is_some() {
                    self.changed(s, p, &mut st, id, &format!("Голограмма {id} удалена"));
                } else {
                    msg("§cНет такой");
                }
            }
            ["list"] => {
                msg(&format!("§6Голограммы ({}):", st.holos.len()));
                for (id, h) in &st.holos {
                    let first = lines_of(&h.style).into_iter().next().unwrap_or_default();
                    msg(&format!("§e{id} §7мир {} {:.0} {:.0} {:.0} — §f{}", h.world, h.x, h.y, h.z, first.chars().take(40).collect::<String>()));
                }
            }
            ["near"] => {
                let Some(pos) = s.player_pos(p) else { return true };
                let mut v: Vec<(f64, &String)> =
                    st.holos.iter().filter(|(_, h)| h.world == pos.world).map(|(id, h)| (((h.x - pos.x).powi(2) + (h.z - pos.z).powi(2)).sqrt(), id)).collect();
                v.sort_by(|a, b| a.0.total_cmp(&b.0));
                for (d, id) in v.into_iter().take(5) {
                    msg(&format!("§e{id} §7— {d:.1} бл."));
                }
            }
            ["files"] => {
                let a = assets();
                for k in ["fonts", "images", "videos"] {
                    let l: Vec<String> = a[k].as_array().unwrap().iter().map(|x| x.as_str().unwrap_or("").to_string()).collect();
                    msg(&format!("§6{k}: §f{}", if l.is_empty() { "(пусто)".to_string() } else { l.join(", ") }));
                }
                msg(&format!("§7Папки: {DIR}/fonts|images|videos (видео → .mjv: tools/holo_video.py)"));
            }
            ["reload"] => match load() {
                Ok(h) => {
                    st.holos = h;
                    match load_tpls() {
                        Ok(t) => st.tpls = t,
                        Err(e) => msg(&format!("§c{e}")),
                    }
                    self.show_all(s, &mut st);
                    msg(&format!("§aПеречитано: {}", st.holos.len()));
                }
                Err(e) => msg(&format!("§c{e}")),
            },
            _ => {
                for l in HELP {
                    msg(l);
                }
            }
        }
        true
    }
}

module!(Holograms, "holograms", "1.1.0");

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn legacy_migrates_and_spec_is_panel() {
        let mut h: Holo = serde_json::from_str(r#"{"world":0,"x":1,"y":2,"z":3,"lines":["&aОнлайн: {online}"]}"#).unwrap();
        assert!(!h.style.is_object());
        h.style = json!({ "lines": std::mem::take(&mut h.lines) });
        let v: Value = serde_json::from_str(&spec("lobby", &h, 7)).unwrap();
        assert_eq!(v["type"], "panel");
        assert_eq!(v["panel"]["lines"][0], "&aОнлайн: 7");
        assert_eq!(v["panel"]["tag"], "lobby");
    }
    #[test]
    fn board_goes_with_its_files() {
        let h: Holo = serde_json::from_value(json!({ "world": 0, "x": 0, "y": 0, "z": 0, "style": { "board": { "w": 200, "h": 100, "pages": [[
            { "type": "paint", "src": "paint_a_l1.png" }, { "type": "video", "src": "v.mjv" },
            { "type": "text", "font": "Mono.ttf", "text": "{online} <img:logo.png:2> <font:B.ttf>x</font>" }, { "type": "image", "src": "paint_a_l1.png" }]] } } })).unwrap();
        let v: Value = serde_json::from_str(&spec("a", &h, 3)).unwrap();
        assert_eq!(v["panel"]["pages"], json!([[], ["<img:paint_a_l1.png>", "<font:Mono.ttf>", "<img:logo.png>", "<font:B.ttf>"]]));
        assert_eq!((v["panel"]["video"]["src"].as_str(), v["panel"]["online"].as_u64(), v["panel"]["opacity"].as_u64()), (Some("v.mjv"), Some(3), Some(0)));
        assert_eq!(v["panel"]["board"], h.style["board"]);
    }
    #[test]
    fn walls_floor_ceiling() {
        // лицо голограммы (World.normal) смотрит туда же, куда сторона блока
        for n in [[1.0, 0.0, 0.0], [-1.0, 0.0, 0.0], [0.0, 0.0, 1.0], [0.0, 0.0, -1.0], [0.0, 1.0, 0.0], [0.0, -1.0, 0.0]] {
            let (y, p) = on_side(n, 37.0);
            let (y, p) = (y.to_radians(), p.to_radians());
            let f = [p.cos() * y.sin(), p.sin(), -p.cos() * y.cos()];
            assert!((0..3).all(|i| (f[i] - n[i]).abs() < 1e-9), "{n:?} {f:?}");
        }
        assert_eq!(normal([0.0, 0.0, 5.0], [0.1, 0.0, 5.0], [0.0, 0.1, 5.0], dir(0.0, 0.0)), Some([-0.0, 0.0, -1.0]));
        assert_eq!(normal([0.0, 0.0, 5.0], [0.1, 0.0, 6.0], [0.0, 0.1, 5.0], dir(0.0, 0.0)), None);
    }
    #[test]
    fn uploads() {
        assert!(upload_name("paint_holo1_l2.png") && upload_name("pic_My-cat.jpg"));
        assert!(!upload_name("image.png") && !upload_name("paint_../x.png") && !upload_name("paint_a/b.png") && !upload_name("pic_x.exe"));
        assert_eq!(base64("iVBORw==").unwrap(), b"\x89PNG");
        assert_eq!(base64("TWE=").unwrap(), b"Ma");
        assert!(base64("a b").is_none());
        for d in [&b""[..], b"M", b"Ma", b"Man", b"\x89PNG\xff\x00"] {
            assert_eq!(base64(&to_base64(d)).unwrap(), d);
        }
    }
    #[test]
    fn template_names() {
        assert_eq!(tpl_name("  Вывеска спавна "), Some("Вывеска спавна".into()));
        assert!(tpl_name(" ").is_none() && tpl_name("a\nb").is_none() && tpl_name(&"ы".repeat(33)).is_none());
        assert_ne!(tpl_key("А"), tpl_key("Б"));
        assert!(upload_name(&format!("paint_{}_layer12{}.png", tpl_key("А"), mark())));
    }
    #[test]
    fn style_values() {
        assert_eq!(value_of("1.5"), json!(1.5));
        assert_eq!(value_of("on"), json!(true));
        assert_eq!(value_of("#FF0000"), json!("#FF0000"));
        assert!(value_of("-").is_null());
    }
    #[test]
    fn set_lines_keeps_first_page_in_sync() {
        let mut s = json!({ "pages": [["a"], ["b"]] });
        set_lines(&mut s, vec!["x".into()]);
        assert_eq!(s["pages"][0][0], "x");
        assert_eq!(s["pages"][1][0], "b");
    }
}
