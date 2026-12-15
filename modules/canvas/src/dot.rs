//! Студия для Dot (docs/DOT-STUDIO.md): облачный агент ChatGPT рисует меню и HUD в игре через HTTPS
//! (https://node.hoka.ink:8444/studio/…, nginx → порт сервера → ядро → сюда, ABI 9). Ключ выдаёт `/ui dot` (право canvas):
//! клиент сам кладёт в буфер обмена готовое сообщение для Dot. Черновик видит только сам игрок; сохранить — как из игры,
//! с правом canvas. Снимок экрана — клиент присылает по запросу (MC189|Canvas 7 → MC189|CanvasC 6).
use super::*;
use sha2::{Digest, Sha256};

pub const GUIDE: &str = include_str!("../dot_guide.md");
const BASE: &str = "https://node.hoka.ink:8444/studio";
/// Снимок экрана: больше — не принимаем
const MAX_SHOT: usize = 3_000_000;

fn hash(token: &str) -> String {
    Sha256::digest(token.as_bytes()).iter().map(|b| format!("{b:02x}")).collect()
}

/// 32 случайных hex-знака: /dev/urandom (сервер — Linux), иначе — случайные ключи хэш-таблиц.
fn new_token() -> String {
    let mut b = [0u8; 16];
    let ok = std::fs::File::open("/dev/urandom").and_then(|mut f| std::io::Read::read_exact(&mut f, &mut b)).is_ok();
    if !ok {
        use std::hash::{BuildHasher, Hasher};
        for c in b.chunks_mut(8) {
            let mut h = std::collections::hash_map::RandomState::new().build_hasher();
            h.write_u128(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_nanos()));
            c.copy_from_slice(&h.finish().to_le_bytes());
        }
    }
    b.iter().map(|x| format!("{x:02x}")).collect()
}

fn json_out(v: Value) -> (u16, &'static str, Vec<u8>) {
    let code = if v["ok"].as_bool() == Some(false) { 400 } else { 200 };
    (code, "application/json; charset=utf-8", v.to_string().into_bytes())
}

fn fail(code: u16, text: &str) -> (u16, &'static str, Vec<u8>) {
    (code, "application/json; charset=utf-8", json!({"ok": false, "error": text}).to_string().into_bytes())
}

/// Ждущие снимка: номер → (игрок, HTTP-запрос, всего, принятое, когда).
#[derive(Default)]
pub struct Shots {
    seq: u32,
    wait: HashMap<u32, (Player, u64, usize, Vec<u8>, Instant)>,
}

impl Canvas {
    /// `/ui dot` — новый ключ (прежний перестаёт работать), сообщение для Dot — в буфер обмена клиента.
    pub fn dot_key(&self, s: &Server, p: Player, off: bool) {
        let Some(nick) = s.player_name(p) else { return };
        let token = new_token();
        {
            let _g = self.files.lock().unwrap();
            let mut cfg = config();
            let mut m = cfg["dot"].as_object().cloned().unwrap_or_default();
            m.retain(|_, v| v.as_str().is_none_or(|n| !n.eq_ignore_ascii_case(&nick)));
            if !off {
                m.insert(hash(&token), json!(nick.to_lowercase()));
            }
            cfg["dot"] = Value::Object(m);
            if let Err(e) = write(&format!("{DIR}/config.json"), &serde_json::to_vec_pretty(&cfg).unwrap()) {
                s.send_message(p, &format!("§c{e}"));
                return;
            }
        }
        if off {
            s.send_message(p, "§7Ключ Dot отключён.");
            return;
        }
        let msg = format!(
            "Ты рисуешь меню и HUD прямо в моей игре Minecraft (сервер Honoka) через HTTPS со своего компьютера (curl).\n\
             Мой ключ: {token}\n\
             Сначала прочитай инструкцию и следуй ей:\n\
             curl -s -H \"Authorization: Bearer {token}\" {BASE}/guide\n\
             Ключ никому не показывай и не пиши в ответах."
        );
        if self.st.lock().unwrap().able.contains(&p) && self.send(s, p, 10, msg.as_bytes()) {
            s.send_message(p, "§aСообщение для Dot скопировано. §7Вставьте его в чат Dot (Ctrl+V). Новый ключ — /ui dot, отключить — /ui dot off");
        } else {
            s.send_message(p, "§eОбновите клиент, чтобы получить ключ для Dot.");
        }
        s.log(&format!("{nick}: новый ключ Dot"));
    }

    fn who(&self, s: &Server, auth: &str) -> Result<Player, (u16, &'static str, Vec<u8>)> {
        let token = auth.strip_prefix("Bearer ").unwrap_or("").trim();
        if token.len() != 32 {
            return Err(fail(401, "нужен заголовок Authorization: Bearer <ключ>. Ключ выдаёт в игре команда /ui dot"));
        }
        let nick = config()["dot"][hash(token)].as_str().map(str::to_string).ok_or_else(|| fail(401, "ключ не подходит: его отключили или выдали новый (/ui dot)"))?;
        let p = s.find_player(&nick).ok_or_else(|| fail(409, &format!("игрок {nick} сейчас не в игре на SAO: пусть зайдёт, тогда рисуйте")))?;
        if !s.has_perm(p, PERM) {
            return Err(fail(401, "у игрока нет права canvas"));
        }
        if !self.st.lock().unwrap().able.contains(&p) {
            return Err(fail(409, "клиент игрока старый: пусть перезапустит Cadance (обновится сам)"));
        }
        Ok(p)
    }

    /// Запрос /studio/…; false — не наш путь.
    pub fn dot_http(&self, s: &Server, id: u64, method: &str, path: &str, auth: &str, body: &[u8]) -> bool {
        let (route, query) = path.split_once('?').unwrap_or((path, ""));
        let arg = |k: &str| query.split('&').find_map(|kv| kv.strip_prefix(k).and_then(|v| v.strip_prefix('='))).unwrap_or("").to_string();
        let reply = |o: (u16, &str, Vec<u8>)| {
            s.http_reply(id, o.0, o.1, &o.2);
        };
        if route == "/studio/guide" {
            reply((200, "text/plain; charset=utf-8", GUIDE.replace("{BASE}", BASE).into_bytes()));
            return true;
        }
        let p = match self.who(s, auth) {
            Ok(p) => p,
            Err(e) => {
                reply(e);
                return true;
            }
        };
        let doc = || serde_json::from_slice::<Value>(body).map_err(|e| fail(400, &format!("тело — JSON меню: {e}")));
        let ask = |q: Value| json_out(self.request(s, p, q.to_string().as_bytes()).unwrap_or_else(|e| json!({"ok": false, "error": e})));
        let out = match (method, route) {
            ("GET", "/studio/status") => {
                let i = self.request(s, p, br#"{"op":"info"}"#).unwrap_or_default();
                json_out(json!({"ok": true, "player": i["player"], "menus": i["menus"], "commands": i["commands"], "hud_saved": std::path::Path::new(HUD).is_file()}))
            }
            ("POST", "/studio/menu/show") => match doc() {
                Err(e) => e,
                Ok(mut d) if d.is_object() && body.len() <= MAX_JSON => {
                    d["draft"] = json!(true);
                    let warn = check(&d, &commands(&config()));
                    self.send(s, p, 1, d.to_string().as_bytes());
                    json_out(json!({"ok": true, "shown": true, "check": warn}))
                }
                Ok(_) => fail(400, "меню — объект JSON до 200 КБ"),
            },
            ("POST", "/studio/menu/save") => match doc() {
                Err(e) => e,
                Ok(d) => ask(json!({"op": "save", "doc": d})),
            },
            ("GET", "/studio/menu/load") => ask(json!({"op": "load", "id": arg("id")})),
            ("POST", "/studio/menu/restore") => ask(json!({"op": "restore", "id": arg("id")})),
            ("POST", "/studio/hud/show") => match doc() {
                Err(e) => e,
                Ok(d) if d.is_object() && body.len() <= MAX_JSON => {
                    let warn = check_hud(&d);
                    self.send(s, p, 8, d.to_string().as_bytes());
                    json_out(json!({"ok": true, "shown": true, "check": warn}))
                }
                Ok(_) => fail(400, "HUD — объект JSON до 200 КБ"),
            },
            ("POST", "/studio/hud/save") => match doc() {
                Err(e) => e,
                Ok(d) => {
                    let r = ask(json!({"op": "hud_save", "doc": d}));
                    if r.0 == 200 {
                        self.send(s, p, 8, b""); // черновик убрать — теперь у всех сохранённый
                    }
                    r
                }
            },
            ("GET", "/studio/hud/load") => ask(json!({"op": "hud_load"})),
            ("POST", "/studio/hud/reset") => ask(json!({"op": "hud_reset"})),
            ("POST", "/studio/hud/restore") => ask(json!({"op": "hud_restore"})),
            ("POST", "/studio/close") => {
                self.send(s, p, 9, b"");
                json_out(json!({"ok": true}))
            }
            ("POST", "/studio/image") => json_out(self.image(body).unwrap_or_else(|e| json!({"ok": false, "error": e}))),
            ("GET", "/studio/npcs") => ask(json!({"op": "npcs"})),
            ("POST", "/studio/npc/bind") => match doc() {
                Err(e) => e,
                Ok(d) => ask(json!({"op": "bind", "id": d["menu"], "npc": d["npc"], "replace": d["replace"]})),
            },
            ("GET", "/studio/shot") => {
                let hud = arg("hud") == "1";
                let req = {
                    let mut sh = self.shots.lock().unwrap();
                    sh.wait.retain(|_, w| w.4.elapsed() < Duration::from_secs(30));
                    if sh.wait.values().filter(|w| w.0 == p).count() >= 2 {
                        reply(fail(429, "снимок уже делается — подождите"));
                        return true;
                    }
                    sh.seq = sh.seq.wrapping_add(1);
                    let r = sh.seq;
                    sh.wait.insert(r, (p, id, 0, Vec::new(), Instant::now()));
                    r
                };
                let mut d = req.to_be_bytes().to_vec();
                d.push(hud as u8);
                self.send(s, p, 7, &d);
                return true; // ответим, когда клиент пришлёт картинку
            }
            _ => fail(404, "нет такого действия: см. /studio/guide"),
        };
        reply(out);
        true
    }

    /// MC189|CanvasC 6: кусок снимка — i32 номер, i32 смещение, i32 всего, байты (всего 0 — не получилось, далее текст).
    pub fn dot_shot_part(&self, s: &Server, p: Player, d: &[u8]) {
        let (Some(req), Some(off), Some(total)) = (i32at(d, 0), i32at(d, 4), i32at(d, 8)) else { return };
        let mut sh = self.shots.lock().unwrap();
        let Some(w) = sh.wait.get_mut(&(req as u32)).filter(|w| w.0 == p) else { return };
        if total <= 0 {
            let why = String::from_utf8_lossy(&d[12..]).to_string();
            let id = w.1;
            sh.wait.remove(&(req as u32));
            drop(sh);
            let o = fail(409, if why.is_empty() { "снимок не получился" } else { &why });
            s.http_reply(id, o.0, o.1, &o.2);
            return;
        }
        if total as usize > MAX_SHOT || off as usize != w.3.len() {
            let id = w.1;
            sh.wait.remove(&(req as u32));
            drop(sh);
            let o = fail(400, "снимок пришёл с ошибкой");
            s.http_reply(id, o.0, o.1, &o.2);
            return;
        }
        w.2 = total as usize;
        w.3.extend_from_slice(&d[12..]);
        if w.3.len() >= w.2 {
            let (_, id, _, png, _) = sh.wait.remove(&(req as u32)).unwrap();
            drop(sh);
            s.http_reply(id, 200, "image/png", &png);
        }
    }
}
