//! Голограммы (docs/HOLO.md): панели, которые рисует загрузчик — текст с HEX/градиентами/радугой, свои шрифты,
//! фон (цвет, рамка, картинка), картинки в тексте, видео, анимации, поворот к игроку или неподвижно, страницы.
//! Хранятся в module/holograms/holograms.json; ресурсы — module/holograms/{fonts,images,videos}/ (TTF/OTF, PNG/JPG,
//! .mjv — tools/holo_video.py). Редактор в игре — /holo edit (MC189|HoloEd, право holograms.admin).
//! Подстановка в тексте: {online} — игроков онлайн (обновляется раз в секунду).
use mc189_module_api::*;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::BTreeMap;
use std::sync::Mutex;

const DIR: &str = "module/holograms";
const FILE: &str = "module/holograms/holograms.json";
const PERM: &str = "holograms.admin";
const CH: &str = "MC189|HoloEd";
const MAX_LINES: usize = 32;
const MAX_STYLE: usize = 24000;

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

fn spec(id: &str, h: &Holo, online: usize) -> String {
    let mut p = if h.style.is_object() { h.style.clone() } else { json!({}) };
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

    fn state(&self, st: &St, op: &str, sel: Option<&str>) -> Value {
        let mut v = json!({ "op": op, "ids": st.holos.keys().collect::<Vec<_>>(), "assets": assets() });
        if let Some(id) = sel.filter(|id| st.holos.contains_key(*id)) {
            v["id"] = json!(id);
            v["style"] = st.holos[id].style.clone();
        }
        v
    }

    fn here(s: &Server, p: Player) -> Option<(u32, f64, f64, f64, f32)> {
        s.player_pos(p).map(|pos| (pos.world, pos.x, pos.y + 2.4, pos.z, pos.yaw))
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
            "list" => self.reply(s, p, self.state(&st, "state", None)),
            "get" => self.reply(s, p, self.state(&st, "style", Some(&id))),
            "save" => {
                let style = v["style"].clone();
                if !style.is_object() || style.to_string().len() > MAX_STYLE {
                    return self.reply(s, p, json!({ "msg": "стиль не сохранён: не объект или больше 24 КБ" }));
                }
                let Some(h) = st.holos.get_mut(&id) else { return self.reply(s, p, json!({ "msg": "нет такой голограммы" })) };
                h.style = style;
                if !self.commit(s, p, &mut st, &id) {
                    self.reply(s, p, json!({ "msg": "ошибка сохранения" }));
                }
            }
            "create" => {
                let Some((world, x, y, z, _)) = Self::here(s, p) else { return };
                let nid = Self::new_id(&st);
                let style = json!({ "lines": ["<gradient:#7a5cff:#2ee6ff>Новая голограмма</gradient>"], "bg": { "alpha": 0.3 } });
                st.holos.insert(nid.clone(), Holo { world, x, y, z, style, lines: Vec::new() });
                self.commit(s, p, &mut st, &nid);
                self.reply(s, p, self.state(&st, "state", Some(&nid)));
            }
            "delete" => {
                st.holos.remove(&id);
                self.commit(s, p, &mut st, &id);
                let next = st.holos.keys().next().cloned();
                self.reply(s, p, self.state(&st, "state", next.as_deref()));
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
                            if !h.style.is_object() {
                                h.style = json!({});
                            }
                            // неподвижно, лицом к тому, кто нажал (как «к игроку по горизонтали» в этот момент)
                            h.style["billboard"] = json!("fixed");
                            h.style["yaw"] = json!(((yaw as f64 + 180.0).rem_euclid(360.0) - 180.0).round());
                            h.style["pitch"] = json!(0);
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
                    self.reply(s, p, self.state(&st, "style", Some(&id)));
                }
            }
            _ => {}
        }
    }
}

const HELP: &[&str] = &[
    "§e/holo edit [id] §7— редактор в игре (палитра, шрифты, фон, анимации, видео)",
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
        st.online = s.players().len();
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
                let sel = more.first().map(|x| x.to_string()).or_else(|| st.holos.keys().next().cloned());
                self.reply(s, p, self.state(&st, "open", sel.as_deref()));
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

module!(Holograms, "holograms", "0.2.0");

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
