//! Роли и права (docs/ROLES.md): группы привилегий с наследованием и весом, права с запретами, сроками и режимами, приставки, окончания и
//! цвет ника, лестницы повышения. Аналог LuckPerms: команды /lp с тем же языком и меню в игре (клиентский модуль modules189/roles).
//! Решение по правам принимает ядро (perms.rs): модуль после каждой правки отдаёт ему готовые карты прав и вид ников (roles_set, ABI 12).
//! Файл — module/roles/roles.json, общий для режимов (tools/mc189-items-sync.sh): правка на одном видна на других через пару секунд.
mod cmd;
mod data;
mod known;

use cmd::{Actor, Env};
use data::{Data, Holder, Node};
use mc189_module_api::*;
use serde_json::{json, Value};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

const DIR: &str = "module/roles";
const FILE: &str = "module/roles/roles.json";
const SEEN: &str = "module/roles/seen.json";
const PERM: &str = "roles.admin";
const CH: &str = "MC189|Roles";
const PART: usize = 30000;
const SEEN_MAX: usize = 2000;

#[derive(Default)]
struct St {
    d: Data,
    /// файл испорчен: права — последние удачные, править нельзя, чтобы не затереть
    broken: Option<String>,
    mtime: Option<SystemTime>,
    ticks: u64,
    /// когда что-то закончится — пересчитать
    next: Option<u64>,
    online: Vec<String>,
    /// у кого открыто меню и что выбрано
    viewers: HashMap<Player, (String, String)>,
    /// кому запрещено ломать и ставить
    no_break: HashSet<String>,
    no_place: HashSet<String>,
    /// кто заходил: ник → когда
    seen: BTreeMap<String, u64>,
}

#[derive(Default)]
struct Roles {
    st: Mutex<St>,
}

fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

fn mtime() -> Option<SystemTime> {
    std::fs::metadata(FILE).and_then(|m| m.modified()).ok()
}

fn write(path: &str, text: &str) -> Result<(), String> {
    std::fs::create_dir_all(DIR).map_err(|e| e.to_string())?;
    let tmp = format!("{path}.tmp");
    std::fs::write(&tmp, text).and_then(|_| std::fs::rename(&tmp, path)).map_err(|e| e.to_string())
}

fn is_bot(n: &str) -> bool {
    matches!(n, "BotA" | "BotB" | "BotC" | "BotE" | "BotFix" | "BotN" | "BotS" | "BotT" | "BotV" | "BotW")
}

fn core_info(s: &Server) -> Value {
    serde_json::from_str(&s.roles_info()).unwrap_or(Value::Null)
}

fn server_id(info: &Value) -> String {
    info["server"].as_str().filter(|s| !s.is_empty()).unwrap_or("sao").to_string()
}

fn ops(info: &Value) -> Vec<String> {
    info["ops"].as_array().into_iter().flatten().filter_map(|x| x.as_str().map(str::to_string)).collect()
}

impl St {
    fn load(&mut self, s: &Server) {
        match std::fs::read_to_string(FILE) {
            Ok(t) => match serde_json::from_str::<Data>(&t) {
                Ok(mut d) => {
                    d.repair();
                    self.d = d;
                    self.broken = None;
                }
                Err(e) => {
                    s.log(&format!("§c{FILE}: {e} — права остались прежние, правки не сохраняются, пока файл не исправят"));
                    self.broken = Some(e.to_string());
                    self.d.repair();
                }
            },
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                self.d = Data::starter(&core_info(s));
                self.broken = None;
                match self.save() {
                    Ok(()) => s.log("первый запуск: созданы группы default, vip, premium, helper, moder, admin, owner"),
                    Err(e) => s.log(&format!("§cне сохранено: {e}")),
                }
            }
            Err(e) => self.broken = Some(e.to_string()),
        }
        self.mtime = mtime();
    }

    fn save(&mut self) -> Result<(), String> {
        if let Some(e) = &self.broken {
            return Err(format!("файл ролей испорчен ({e}) — исправь {FILE} и набери /lp reload"));
        }
        write(FILE, &serde_json::to_string_pretty(&self.d).map_err(|e| e.to_string())?)?;
        self.mtime = mtime();
        Ok(())
    }

    /// Отдать ядру права и вид ников.
    fn push(&mut self, s: &Server) {
        self.online = s.players().into_iter().filter_map(|p| s.player_name(p)).collect();
        let t = now();
        let info = core_info(s);
        let v = self.d.core(t, &server_id(&info), &self.online);
        self.next = self.d.next_end(t);
        let off = |k: &str| -> HashSet<String> {
            v["players"].as_object().into_iter().flatten().filter(|(_, p)| denied(&p["perms"], k)).map(|(n, _)| n.clone()).collect()
        };
        (self.no_break, self.no_place) = (off("world.break"), off("world.place"));
        if !s.roles_set(&v.to_string()) {
            s.log("§cядро не приняло роли: нужен сервер с ABI 12");
        }
    }

    fn actor(&self, s: &Server, p: Player, info: &Value) -> Actor {
        let name = s.player_name(p).unwrap_or_default();
        let srv = server_id(info);
        let root = p < 0 || ops(info).iter().any(|o| o.eq_ignore_ascii_case(&name));
        Actor { root, weight: if root { i32::MAX } else { self.d.weight_of(&name, now(), &srv) }, own: self.d.resolve(&self.d.user(&name), now(), &srv, true), name }
    }

    /// Выполнить строку /lp; правка — сохранить, отдать ядру и показать всем, у кого открыто меню.
    fn run(&mut self, s: &Server, p: Player, line: &str) -> Result<Vec<String>, String> {
        let info = core_info(s);
        let a = self.actor(s, p, &info);
        let was = self.d.clone();
        let online = self.online.clone();
        let out = cmd::run(&mut self.d, &a, line, &Env { now: now(), server: &server_id(&info), online: &online })?;
        if out.changed {
            if let Err(e) = self.save() {
                self.d = was; // не сохранилось — не делать вид, что сделано
                return Err(format!("Не сохранено: {e}"));
            }
            self.push(s);
            s.log(&format!("{}: {line}", a.name));
        }
        Ok(out.lines)
    }

    // ---------- меню ----------

    /// Всё для меню; sel — что выбрано: ("user"|"group", имя).
    fn state(&self, s: &Server, p: Player, op: &str) -> Value {
        let info = core_info(s);
        let (t, srv) = (now(), server_id(&info));
        let a = self.actor(s, p, &info);
        let users: Vec<Value> = self
            .d
            .users
            .iter()
            .take(1000)
            .map(|(k, u)| json!({ "id": k, "n": u.title, "g": u.parents.iter().filter(|x| x.live(t, &srv)).map(|x| &x.k).collect::<Vec<_>>(), "x": u.nodes.len() }))
            .collect();
        let mut v = json!({
            "op": op, "now": t, "server": srv, "me": { "name": a.name, "root": a.root, "weight": a.weight },
            "groups": self.d.groups, "tracks": self.d.tracks, "settings": self.d.settings, "users": users,
            "online": s.players().into_iter().filter_map(|p| s.player_name(p)).collect::<Vec<_>>(), "ops": ops(&info), "broken": self.broken,
        });
        if let Some((kind, id)) = self.viewers.get(&p) {
            v["sel"] = self.selected(kind, id, t, &srv);
        }
        v
    }

    fn selected(&self, kind: &str, id: &str, t: u64, srv: &str) -> Value {
        let user = kind == "user";
        let h = if user { Some(self.d.user(id)) } else { self.d.groups.get(id).cloned() };
        let Some(mut h) = h else { return Value::Null };
        if let Some(n) = self.online.iter().find(|n| user && n.eq_ignore_ascii_case(id)) {
            h.title = n.clone();
        }
        let r = self.d.resolve(&h, t, srv, user);
        // вид группы — на примере игрока в ней
        let look = if user { self.d.style(&h.title, &r) } else { self.d.style("Игрок", &self.d.resolve(&Holder { parents: vec![Node::new(id)], ..Default::default() }, t, srv, true)) };
        let members: Vec<Value> = self.d.users.values().filter_map(|u| u.parents.iter().find(|p| !user && p.k == id && p.live(t, "*")).map(|p| json!([u.title, p.until]))).take(300).collect();
        json!({
            "kind": kind, "id": id, "h": h, "groups": r.groups, "style": look, "members": members,
            "perms": r.perms.iter().map(|(k, (v, from))| json!([k, v, from])).collect::<Vec<_>>(), "seen": self.seen.get(&id.to_lowercase()),
        })
    }

    /// Права для подсказок: [право, что даёт, разрешено ли и так всем].
    fn catalog(&self, s: &Server) -> Value {
        let info = core_info(s);
        let mut v: BTreeMap<String, (String, bool)> = BTreeMap::new();
        for x in info["known"].as_array().into_iter().flatten() {
            v.insert(x[0].as_str().unwrap_or("").into(), (x[1].as_str().unwrap_or("").into(), false));
        }
        for (k, d, open) in known::LIST {
            v.insert(k.to_string(), (d.to_string(), *open));
        }
        for c in info["commands"].as_array().into_iter().flatten() {
            v.entry(format!("command.{}", c[0].as_str().unwrap_or(""))).or_insert((format!("/{} — {}", c[0].as_str().unwrap_or(""), c[1].as_str().unwrap_or("")), true));
        }
        for a in info["asked"].as_array().into_iter().flatten().filter_map(Value::as_str) {
            // о неизвестных командах ядро тоже спрашивает — это опечатки игроков, не права
            if !a.starts_with("command.") && !a.starts_with("group.") {
                v.entry(a.to_lowercase()).or_insert((String::new(), false));
            }
        }
        v.remove("");
        json!({ "op": "catalog", "list": v.into_iter().map(|(k, (d, o))| json!([k, d, o])).collect::<Vec<_>>(), "seen": self.seen.keys().collect::<Vec<_>>() })
    }

    fn show(&self, s: &Server) {
        for p in self.viewers.keys() {
            reply(s, *p, &self.state(s, *p, "state"));
        }
    }

    fn message(&mut self, s: &Server, p: Player, v: &Value) {
        match v["op"].as_str().unwrap_or("") {
            "close" => {
                self.viewers.remove(&p);
            }
            "open" => {
                self.viewers.entry(p).or_default();
                reply(s, p, &self.catalog(s));
                reply(s, p, &self.state(s, p, "open"));
            }
            "sel" => {
                let one = |k: &str| v[k].as_str().unwrap_or("").chars().take(32).collect::<String>();
                self.viewers.insert(p, (one("kind"), one("id").to_lowercase()));
                reply(s, p, &self.state(s, p, "state"));
            }
            "log" => reply(s, p, &json!({ "op": "log", "now": now(), "log": self.d.log.iter().rev().take(200).collect::<Vec<_>>() })),
            "do" => {
                let line = v["cmd"].as_str().unwrap_or("");
                // меню могло переименовать или удалить выбранное
                let res = if line.is_empty() || line.chars().count() > 400 { Err("Слишком длинно".to_string()) } else { self.run(s, p, line) };
                let (text, ok) = match res {
                    Ok(l) => (l.first().cloned().unwrap_or_default(), true),
                    Err(e) => (e, false),
                };
                self.viewers.entry(p).or_default();
                if ok {
                    self.show(s);
                }
                reply(s, p, &json!({ "op": "msg", "msg": text, "ok": ok, "id": v["id"] }));
            }
            "op" => {
                let info = core_info(s);
                let nick = v["nick"].as_str().unwrap_or("");
                let a = self.actor(s, p, &info);
                if !a.root || nick.is_empty() || nick.len() > 16 || !nick.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_') {
                    return reply(s, p, &json!({ "op": "msg", "msg": "Операторов назначает только оператор", "ok": false }));
                }
                let on = v["on"].as_bool().unwrap_or(false);
                s.log(&format!("{}: {} {nick}", a.name, if on { "op" } else { "deop" }));
                s.run_command(None, &format!("{} {nick}", if on { "op" } else { "deop" }));
                reply(s, p, &json!({ "op": "msg", "msg": if on { format!("{nick} — оператор") } else { format!("{nick} больше не оператор") }, "ok": true }));
            }
            _ => {}
        }
    }
}

/// Запрещено ли в готовой карте (точное, ветка, «*») — как в ядре.
fn denied(perms: &Value, k: &str) -> bool {
    let (top, _) = k.split_once('.').unwrap_or((k, ""));
    [k.to_string(), format!("{top}.*"), "*".into()].iter().find_map(|k| perms[k.as_str()].as_bool()) == Some(false)
}

/// Ответ меню — кусками: номер, сколько всего, байты (в одном пакете не больше 32 КБ).
fn reply(s: &Server, p: Player, v: &Value) {
    let d = v.to_string().into_bytes();
    let n = d.len().div_ceil(PART).max(1);
    if n > 120 {
        return s.log("§cответ меню ролей больше 3 МБ");
    }
    for (i, c) in d.chunks(PART).enumerate() {
        let mut b = vec![i as u8, n as u8];
        b.extend_from_slice(c);
        s.send_plugin(p, CH, &b);
    }
}

impl Module for Roles {
    fn enable(&self, s: &Server) {
        s.register_command("lp", "роли и права: группы, приставки, права (админ)");
        let mut st = self.st.lock().unwrap();
        st.load(s);
        st.seen = std::fs::read_to_string(SEEN).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default();
        st.push(s);
        s.log(&format!("групп {}, игроков с ролями {}", st.d.groups.len(), st.d.users.len()));
    }

    fn join(&self, s: &Server, p: Player) {
        let Some(n) = s.player_name(p) else { return };
        let mut st = self.st.lock().unwrap();
        st.push(s);
        if !is_bot(&n) {
            st.seen.insert(n, now());
            if st.seen.len() > SEEN_MAX {
                if let Some(old) = st.seen.iter().min_by_key(|(_, t)| **t).map(|(n, _)| n.clone()) {
                    st.seen.remove(&old);
                }
            }
            let _ = write(SEEN, &json!(st.seen).to_string());
        }
    }

    fn quit(&self, _s: &Server, p: Player) {
        self.st.lock().unwrap().viewers.remove(&p);
    }

    fn tick(&self, s: &Server) {
        let mut st = self.st.lock().unwrap();
        st.ticks += 1;
        if st.ticks % 20 != 0 {
            return;
        }
        // правка на другом режиме или руками
        let changed = mtime().is_some_and(|m| Some(m) != st.mtime);
        if changed {
            st.load(s);
            s.log("роли перечитаны: файл изменился");
        }
        if changed || st.next.is_some_and(|t| t <= now()) {
            st.push(s);
            st.show(s);
        }
    }

    fn block_break(&self, s: &Server, p: Player, _w: u32, _x: i32, _y: i32, _z: i32, _old: u32) -> bool {
        let no = s.player_name(p).is_some_and(|n| self.st.lock().unwrap().no_break.contains(&n.to_lowercase()));
        no && !s.has_perm(p, "world.break") && s.action_bar(p, "§cТебе нельзя ломать блоки")
    }

    fn block_place(&self, s: &Server, p: Player, w: u32, x: i32, y: i32, z: i32, b: u32) -> bool {
        // дверь, люк, кнопка: тот же блок в другом состоянии — это не стройка
        if b >> 4 != 0 && s.get_block(w, x, y, z) >> 4 == b >> 4 {
            return false;
        }
        let no = s.player_name(p).is_some_and(|n| self.st.lock().unwrap().no_place.contains(&n.to_lowercase()));
        no && !s.has_perm(p, "world.place") && s.action_bar(p, "§cТебе нельзя ставить блоки")
    }

    fn plugin_message(&self, s: &Server, p: Player, channel: &str, data: &[u8]) -> bool {
        if channel != CH {
            return false;
        }
        if !s.has_perm(p, PERM) {
            self.st.lock().unwrap().viewers.remove(&p);
            reply(s, p, &json!({ "op": "msg", "msg": "Нет прав (roles.admin)", "ok": false }));
        } else if let Ok(v) = serde_json::from_slice::<Value>(data) {
            self.st.lock().unwrap().message(s, p, &v);
        }
        true
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if !matches!(name, "lp" | "luckperms" | "roles") {
            return false;
        }
        if p >= 0 && !s.has_perm(p, PERM) {
            s.send_message(p, "§cНет прав (roles.admin)");
            return true;
        }
        let mut st = self.st.lock().unwrap();
        let args = args.trim();
        let tell = |t: &str| {
            if p < 0 {
                s.log(t);
            } else {
                s.send_message(p, t);
            }
        };
        match args {
            "" | "editor" | "menu" if p >= 0 => st.message(s, p, &json!({ "op": "open" })),
            "reload" => {
                st.load(s);
                st.push(s);
                st.show(s);
                tell(&st.broken.as_ref().map_or_else(|| format!("§aПеречитано: групп {}, игроков {}", st.d.groups.len(), st.d.users.len()), |e| format!("§cФайл не разобрался: {e}")));
            }
            _ => match st.run(s, p, args) {
                Ok(l) => {
                    l.iter().for_each(|l| tell(l));
                    st.show(s);
                }
                Err(e) => tell(&format!("§c{e}")),
            },
        }
        true
    }
}

module!(Roles, "roles", "1.0.1");

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn denied_like_the_core() {
        assert!(denied(&json!({ "world.break": false }), "world.break"));
        assert!(denied(&json!({ "world.*": false, "*": true }), "world.break"));
        assert!(!denied(&json!({ "world.break": true, "world.*": false }), "world.break"));
        assert!(!denied(&json!({ "world": true }), "world.break"));
    }

    #[test]
    fn known_list_is_sane() {
        let mut seen = HashSet::new();
        for (k, d, _) in known::LIST {
            assert!(seen.insert(k) && !d.is_empty() && k.to_lowercase() == *k, "{k}");
        }
    }
}
