//! Регионы (docs/REGIONS.md): защита мест и правила в них. Аналог WorldGuard: команды /rg с тем же языком, те же флаги, приоритеты,
//! родители, владельцы и жители — и меню с границами в мире (клиентский модуль modules189/regions).
//! Ядро спрашивает, можно ли (guard, block_break, block_place), и исполняет то, что действует на игрока в зоне (zone_set, ABI 13).
mod cmd;
mod data;
mod flags;

use cmd::{Act, Actor, Env};
use data::{crossed, key, name_of, Data, Set, Who, GLOBAL};
use flags::Here;
use mc189_module_api::*;
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::sync::Mutex;
use std::time::{Duration, Instant, SystemTime};

const DIR: &str = "module/regions";
const FILE: &str = "module/regions/regions.json";
/// чей режим игры сменил регион: ник → какой был (игрок может выйти, не выходя из региона)
const MODES: &str = "module/regions/modes.json";
/// копия последнего целого файла: с испорченным после перезапуска всё осталось бы без защиты
const GOOD: &str = "module/regions/regions.good.json";
const CH: &str = "MC189|Regions";
const PART: usize = 30000;

/// Игрок глазами модуля.
#[derive(Default)]
struct Pl {
    who: Who,
    nick: String,
    admin: bool,
    claim: bool,
    bypass: bool,
    notify: bool,
    /// обход защиты выключен командой — проверить запреты на себе
    strict: bool,
    /// уже знаем, где он (первый раз после загрузки модуля — без приветствий)
    known: bool,
    cell: (u32, i32, i32, i32),
    rev: u64,
    set: Vec<String>,
    zone: String,
    /// режим игры до региона и тот, что дал регион
    mode: Option<(u8, u8)>,
    healed: u64,
    /// дверь, которую только что разрешили нажать: блок сменит состояние — это не стройка
    used: Option<([i32; 3], Instant)>,
    moved_at: Option<Instant>,
    points: Vec<[i32; 3]>,
    /// открыто меню и что в нём выбрано
    menu: Option<String>,
    show: bool,
}

impl Pl {
    fn free(&self) -> bool {
        self.bypass && !self.strict
    }
}

#[derive(Default)]
struct St {
    d: Data,
    broken: Option<String>,
    mtime: Option<SystemTime>,
    rev: u64,
    ticks: u64,
    ps: HashMap<Player, Pl>,
    modes: BTreeMap<String, u8>,
}

#[derive(Default)]
struct Regions {
    st: Mutex<St>,
}

fn mtime() -> Option<SystemTime> {
    std::fs::metadata(FILE).and_then(|m| m.modified()).ok()
}

fn write(path: &str, text: &str) -> Result<(), String> {
    std::fs::create_dir_all(DIR).map_err(|e| e.to_string())?;
    let tmp = format!("{path}.tmp");
    std::fs::write(&tmp, text).and_then(|_| std::fs::rename(&tmp, path)).map_err(|e| e.to_string())
}

/// «&a» → цвет, %player% и %region% — имена.
fn paint(t: &str, nick: &str, region: &str) -> String {
    let t = t.replace("%player%", nick).replace("%region%", region);
    let c: Vec<char> = t.chars().collect();
    c.iter().enumerate().map(|(i, x)| if *x == '&' && c.get(i + 1).is_some_and(|n| "0123456789abcdefklmnorABCDEFKLMNOR".contains(*n)) { '§' } else { *x }).collect()
}

/// Ответ меню — кусками: номер, сколько всего, байты (в одном пакете не больше 32 КБ).
fn reply(s: &Server, p: Player, v: &Value) {
    let d = v.to_string().into_bytes();
    let n = d.len().div_ceil(PART).max(1);
    if n > 200 {
        return s.log("§cответ меню регионов больше 6 МБ");
    }
    for (i, c) in d.chunks(PART).enumerate() {
        let mut b = vec![i as u8, n as u8];
        b.extend_from_slice(c);
        s.send_plugin(p, CH, &b);
    }
}

fn floor(p: [f64; 3]) -> [i32; 3] {
    p.map(|v| v.floor() as i32)
}

/// Есть ли блок b (id << 4 | meta) в списке «35, 35:14».
fn listed(v: Option<&Value>, b: u32) -> bool {
    v.and_then(Value::as_array).is_some_and(|a| {
        a.iter().filter_map(Value::as_str).any(|w| {
            let (id, meta) = w.split_once(':').map_or((w, None), |(a, b)| (a, Some(b)));
            id.parse() == Ok(b >> 4) && meta.map_or(true, |m| m.parse() == Ok(b & 15))
        })
    })
}

/// Подходит ли команда под список: «/tp» закрывает и «/tp Вася», но не «/tpa».
fn command_in(v: &Value, line: &str) -> bool {
    let line = format!("/{}", line.trim().trim_start_matches('/').to_lowercase());
    v.as_array().is_some_and(|a| a.iter().filter_map(Value::as_str).any(|w| line == w || line.strip_prefix(w).is_some_and(|r| r.starts_with(' '))))
}

impl St {
    fn load(&mut self, s: &Server) {
        match std::fs::read_to_string(FILE) {
            Ok(t) => match serde_json::from_str::<Data>(&t) {
                Ok(mut d) => {
                    for l in d.repair() {
                        s.log(&format!("§eпропущено непонятное: {l}"));
                    }
                    self.d = d;
                    self.broken = None;
                    let _ = write(GOOD, &t);
                }
                Err(e) => {
                    if self.d.regions.is_empty() {
                        if let Some(mut d) = std::fs::read_to_string(GOOD).ok().and_then(|t| serde_json::from_str::<Data>(&t).ok()) {
                            d.repair();
                            self.d = d;
                        }
                    }
                    s.log(&format!("§c{FILE}: {e} — регионы остались прежние, правки не сохраняются, пока файл не исправят"));
                    self.broken = Some(e.to_string());
                }
            },
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => self.broken = None,
            Err(e) => self.broken = Some(e.to_string()),
        }
        self.mtime = mtime();
        self.rev += 1;
    }

    fn save(&mut self) -> Result<(), String> {
        if let Some(e) = &self.broken {
            return Err(format!("файл регионов испорчен ({e}) — исправь {FILE} и набери /rg reload"));
        }
        let t = serde_json::to_string_pretty(&self.d).map_err(|e| e.to_string())?;
        write(FILE, &t)?;
        let _ = write(GOOD, &t);
        self.mtime = mtime();
        Ok(())
    }

    /// Ник, группы и права игрока: раз в пару секунд — роль могли сменить.
    fn refresh(&mut self, s: &Server, p: Player) {
        let Some(nick) = s.player_name(p) else { return };
        let used: BTreeSet<&String> = self.d.regions.values().flat_map(|r| r.owners.groups.iter().chain(&r.members.groups)).chain(self.d.settings.claim_groups.keys()).collect();
        // у оператора есть «все группы» разом — так он был бы своим везде; он и без того правит всё
        let all = s.has_perm(p, "group.__all__");
        let groups = used.into_iter().filter(|g| !all && s.has_perm(p, &format!("group.{g}"))).cloned().collect();
        let x = self.ps.entry(p).or_default();
        x.who = Who { name: nick.to_lowercase(), groups };
        x.nick = nick;
        x.admin = s.has_perm(p, "regions.admin");
        x.claim = s.has_perm(p, "regions.claim");
        x.bypass = s.has_perm(p, "regions.bypass");
        x.notify = s.has_perm(p, "regions.notify");
    }

    fn pl(&mut self, s: &Server, p: Player) -> &mut Pl {
        if self.ps.get(&p).map_or(true, |x| x.nick.is_empty()) {
            self.refresh(s, p);
        }
        self.ps.entry(p).or_default()
    }

    /// Сказать «нельзя» — над хотбаром: так не засорить чат, если держат кнопку. Всегда true.
    fn deny(&self, s: &Server, p: Player, set: &Set, what: &str) -> bool {
        let w = &self.ps[&p].who;
        let t = set.value("deny-message", w).and_then(Value::as_str).unwrap_or(&self.d.settings.deny);
        if t != "-" {
            s.action_bar(p, &paint(&t.replace("%what%", what), &self.ps[&p].nick, ""));
        }
        true
    }

    /// Ломать (b — что там было) или ставить (что ставят): true — нельзя.
    fn block(&mut self, s: &Server, p: Player, w: u32, at: [i32; 3], b: u32, place: bool) -> bool {
        if self.d.regions.is_empty() {
            return false;
        }
        let x = self.pl(s, p);
        if x.free() {
            return false;
        }
        let door = x.used.is_some_and(|(u, t)| t.elapsed() < Duration::from_secs(2) && u[0] == at[0] && u[2] == at[2] && (u[1] - at[1]).abs() <= 1);
        if place && door && s.get_block(w, at[0], at[1], at[2]) >> 4 == b >> 4 {
            return false; // открыли дверь — её разрешил или запретил вопрос USE
        }
        let who = &self.ps[&p].who;
        let set = self.d.at(w, at[0], at[1], at[2]);
        if set.v.is_empty() {
            return false;
        }
        let (kind, what) = if place { ("block-place", "ставить блоки") } else { ("block-break", "ломать блоки") };
        if listed(set.value(&format!("deny-{kind}"), who), b) {
            return self.deny(s, p, &set, "этот блок");
        }
        !listed(set.value(&format!("allow-{kind}"), who), b) && !set.may(&[kind], who) && self.deny(s, p, &set, what)
    }

    /// Можно ли перейти из точки в точку: true — нельзя.
    fn cross(&mut self, s: &Server, p: Player, g: &Guard) -> bool {
        let x = self.pl(s, p);
        if x.free() {
            return false;
        }
        let who = &self.ps[&p].who;
        let (a, b) = (floor(g.from), floor(g.at));
        let from = self.d.at(g.what as u32, a[0], a[1], a[2]);
        let to = self.d.at(g.world, b[0], b[1], b[2]);
        let (inn, out) = crossed(&from.keys(), &to.keys());
        let tp = g.act == guard::TELEPORT;
        let no = |set: &Set, k: &str| set.state(k, who) == Some(false);
        let mut why = None;
        if !inn.is_empty() && no(&to, "entry") && !no(&from, "entry") {
            why = Some((&to, "entry-deny-message", "§cСюда нельзя"));
        } else if !out.is_empty() && to.state("exit-override", who) != Some(true) {
            let closed = no(&from, "exit") && !no(&to, "exit");
            let by_tp = from.state("exit-via-teleport", who);
            if (closed && !(tp && by_tp == Some(true))) || (tp && by_tp == Some(false)) {
                why = Some((&from, "exit-deny-message", "§cОтсюда не выйти"));
            }
        }
        let Some((set, f, def)) = why else { return false };
        let t = set.value(f, who).and_then(Value::as_str).unwrap_or(def);
        if t != "-" {
            s.action_bar(p, &paint(t, &self.ps[&p].nick, ""));
        }
        true
    }

    fn ask(&mut self, s: &Server, p: Player, g: &Guard) -> bool {
        if self.d.regions.is_empty() {
            return false;
        }
        if matches!(g.act, guard::MOVE | guard::TELEPORT) {
            return self.cross(s, p, g);
        }
        let at = floor(g.at);
        let free = self.pl(s, p).free();
        if g.act == guard::USE {
            self.ps.get_mut(&p).unwrap().used = Some((at, Instant::now()));
        }
        if free {
            return false;
        }
        let who = &self.ps[&p].who;
        let set = if g.act == guard::EDIT { self.d.over(g.world, at, floor(g.from)) } else { self.d.at(g.world, at[0], at[1], at[2]) };
        if set.v.is_empty() {
            return false;
        }
        let off = |f: &str| set.state(f, who) == Some(false);
        let bad = match g.act {
            guard::USE => (!set.may(&["interact", "use"], who)).then_some("нажимать"),
            guard::CHEST => (!set.may(&["interact", "chest-access"], who)).then_some("открывать"),
            guard::WORK => (off("use-anvil") || off("interact")).then_some("работать"),
            guard::DROP => off("item-drop").then_some("выбрасывать вещи"),
            guard::PICKUP => off("item-pickup").then_some("подбирать вещи"),
            guard::ENTITY => off("use-npc").then_some("нажимать"),
            guard::EDIT => (!set.edit(at, floor(g.from), who)).then_some("менять мир: задет чужой регион"),
            guard::COMMAND => {
                let t = unsafe { g.text.as_str() };
                let no = set.value("blocked-cmds", who).is_some_and(|v| command_in(v, t)) || set.value("allowed-cmds", who).is_some_and(|v| !command_in(v, t));
                no.then_some("эту команду")
            }
            _ => None,
        };
        if g.act == guard::USE && bad.is_some() {
            self.ps.get_mut(&p).unwrap().used = None;
        }
        let set = if g.act == guard::EDIT { self.d.over(g.world, at, floor(g.from)) } else { self.d.at(g.world, at[0], at[1], at[2]) };
        bad.is_some_and(|w| self.deny(s, p, &set, w))
    }

    // ---------- что действует на игрока ----------

    /// Раз в тик: где игрок, куда вошёл, что на него действует.
    fn follow(&mut self, s: &Server, p: Player) {
        let Some(pos) = s.player_pos(p) else { return };
        if self.ticks % 40 == p.unsigned_abs() as u64 % 40 {
            self.refresh(s, p);
        }
        let (rev, ticks) = (self.rev, self.ticks);
        let c = floor([pos.x, pos.y, pos.z]);
        let cell = (pos.world, c[0], c[1], c[2]);
        let x = self.pl(s, p);
        let idle = x.known && x.cell == cell && x.rev == rev;
        if idle && ticks % 10 != 0 {
            return;
        }
        let old = std::mem::take(&mut x.set);
        let first = !std::mem::replace(&mut x.known, true);
        (x.cell, x.rev) = (cell, rev);
        let set = self.d.at(pos.world, c[0], c[1], c[2]);
        let now = set.keys();
        let x = &self.ps[&p];
        let zone = self.zone(&set, x);
        let heal = self.heal(s, p, &set, x);
        let want = if x.free() { None } else { set.value("game-mode", &x.who).and_then(Value::as_str).and_then(|m| ["survival", "creative", "adventure", "spectator"].iter().position(|k| *k == m)).map(|m| m as u8) };
        let (inn, out) = crossed(&old, &now);
        let x = self.ps.get_mut(&p).unwrap();
        x.set = now;
        if heal {
            x.healed = ticks;
        }
        if x.zone != zone && s.zone_set(p, &zone) {
            x.zone = zone;
        }
        if want.is_some() || x.mode.is_some() {
            self.mode(s, p, want);
        }
        // первый раз после загрузки модуля — молча: игрок тут уже был
        if !first || ticks > 60 {
            self.events(s, p, &inn, &out);
        }
        if self.ps[&p].menu.is_some() && !(inn.is_empty() && out.is_empty()) {
            reply(s, p, &json!({ "op": "here", "here": self.ps[&p].set.iter().map(|k| name_of(k)).collect::<Vec<_>>() }));
        }
    }

    fn zone(&self, set: &Set, x: &Pl) -> String {
        if set.v.is_empty() {
            return String::new();
        }
        let (w, free) = (&x.who, x.free());
        let st = |f: &str| set.state(f, w);
        let mut bits = 0u64;
        for (f, v, bit, hard) in [
            ("invincible", true, zone::GOD, false),
            ("fall-damage", false, zone::NO_FALL, false),
            ("natural-health-regen", false, zone::NO_REGEN, true),
            ("pvp", false, zone::NO_PVP, false),
            ("shoot", false, zone::NO_SHOOT, true),
            ("keep-inventory", true, zone::KEEP_INV, false),
            ("receive-chat", false, zone::DEAF, true),
            ("exp-drops", false, zone::NO_XP, false),
        ] {
            // hard — неприятные запреты: с обходом защиты не действуют
            if st(f) == Some(v) && !(hard && free) {
                bits |= bit;
            }
        }
        let mut o = serde_json::Map::new();
        if bits != 0 {
            o.insert("bits".into(), json!(bits));
        }
        if let Some(f) = st("fly").filter(|f| *f || !free) {
            o.insert("fly".into(), json!(f));
        }
        for (f, k) in [("walk-speed", "walk"), ("fly-speed", "fly_speed")] {
            if let Some(v) = set.value(f, w) {
                o.insert(k.into(), v.clone());
            }
        }
        if let Some(t) = set.value("time-lock", w).and_then(Value::as_str).and_then(flags::time) {
            o.insert("time".into(), json!(t));
        }
        if let Some(r) = set.value("weather-lock", w).and_then(Value::as_str) {
            o.insert("rain".into(), json!(r == "rain"));
        }
        if let Some(a) = set.value("give-effects", w).and_then(Value::as_array) {
            o.insert("effects".into(), a.iter().filter_map(|e| flags::effect(e.as_str()?)).map(|(a, b)| json!([a, b])).collect());
        }
        // возрождение — только в том же мире: ядро ставит точку там, где игрок погиб
        if let Some(a) = set.value("spawn", w).and_then(Value::as_array).filter(|a| a[0].as_f64() == Some(x.cell.0 as f64)) {
            o.insert("respawn".into(), json!(a[1..]));
        }
        if o.is_empty() { String::new() } else { Value::Object(o).to_string() }
    }

    /// heal-amount и прочие; true — сработало, отсчёт заново.
    fn heal(&self, s: &Server, p: Player, set: &Set, x: &Pl) -> bool {
        let num = |f: &str| set.value(f, &x.who).and_then(Value::as_f64);
        let Some(n) = num("heal-amount").filter(|n| *n != 0.0) else { return false };
        let wait = num("heal-delay").unwrap_or(1.0);
        if self.ticks.saturating_sub(x.healed) < ((wait * 20.0) as u64).max(10) {
            return false;
        }
        let Some(i) = s.player_info(p).filter(|i| i.health > 0.0) else { return false };
        if n > 0.0 {
            let left = num("heal-max-health").map_or(i.max_health, |m| i.max_health.min(m as f32)) - i.health;
            let n = if wait == 0.0 { left } else { left.min(n as f32) };
            left > 0.01 && s.heal(p, n)
        } else {
            let left = i.health - num("heal-min-health").unwrap_or(0.0) as f32;
            let n = if wait == 0.0 { left } else { left.min(-n as f32) };
            left > 0.01 && !x.free() && s.damage_player(p, n, "погиб в опасном месте")
        }
    }

    /// Режим игры региона: дать, а на выходе вернуть прежний.
    fn mode(&mut self, s: &Server, p: Player, want: Option<u8>) {
        let Some(now) = s.player_info(p).map(|i| i.gamemode) else { return };
        let x = self.ps.get_mut(&p).unwrap();
        let name = x.who.name.clone();
        match (want, x.mode) {
            (Some(w), Some((_, given))) if w == given => return, // внутри сменили командой — не спорить
            (Some(w), m) => {
                let was = m.map(|m| m.0).or_else(|| self.modes.get(&name).copied()).unwrap_or(now);
                x.mode = Some((was, w));
                if now != w {
                    s.set_gamemode(p, w);
                }
                self.modes.insert(name, was);
            }
            (None, Some((was, given))) => {
                x.mode = None;
                if now == given {
                    s.set_gamemode(p, was);
                }
                self.modes.remove(&name);
            }
            _ => return,
        }
        let _ = write(MODES, &json!(self.modes).to_string());
    }

    /// Приветствия, уведомления, команды, переносы.
    fn events(&mut self, s: &Server, p: Player, inn: &[String], out: &[String]) {
        if inn.is_empty() && out.is_empty() {
            return;
        }
        let x = &self.ps[&p];
        let nick = x.nick.clone();
        let mut go = None;
        let mut tell: Vec<String> = Vec::new();
        for (k, enter) in out.iter().map(|k| (k, false)).chain(inn.iter().map(|k| (k, true))) {
            let Some(r) = self.d.regions.get(k) else { continue }; // регион удалили, пока игрок в нём стоял
            let title = if r.title.is_empty() { name_of(k) } else { &r.title };
            // у дочернего региона свои слова: родительские уже прозвучали на входе в родителя
            let own = |f: &str| r.flags.contains_key(f).then(|| self.d.flag(k, f, &x.who)).flatten();
            let text = |f: &str| own(f).and_then(Value::as_str).filter(|t| !t.is_empty()).map(|t| paint(t, &nick, title));
            let f = |a: &'static str, b: &'static str| if enter { a } else { b };
            if let Some(t) = text(f("greeting", "farewell")) {
                s.send_message(p, &t);
            }
            if let Some(t) = text(f("greeting-title", "farewell-title")) {
                let (a, b) = t.split_once("\\n").unwrap_or((&t, ""));
                s.title(p, a, b, 50);
            }
            if let Some(t) = text(f("greeting-bar", "farewell-bar")) {
                s.action_bar(p, &t);
            }
            if enter {
                if let (Some(n), Some(pos)) = (own("entry-sound").and_then(Value::as_str), s.player_pos(p)) {
                    s.play_sound_to(p, pos.x, pos.y, pos.z, n, 1.0, 1.0);
                }
            }
            if own(f("notify-enter", "notify-leave")).and_then(Value::as_bool) == Some(true) {
                tell.push(format!("§8[регионы] §7{nick} {} «{title}»", f("вошёл в", "вышел из")));
            }
            if let Some(c) = own(f("command-on-entry", "command-on-exit")).and_then(Value::as_str) {
                s.run_command(Some(p), &c.replace("%player%", &nick));
            }
            if let Some(c) = own(f("console-command-on-entry", "console-command-on-exit")).and_then(Value::as_str) {
                s.run_command(None, &c.replace("%player%", &nick));
            }
            if let Some(v) = own(f("teleport-on-entry", "teleport-on-exit")) {
                go = serde_json::from_value::<[f64; 5]>(v.clone()).ok();
            }
        }
        for t in &tell {
            s.log(t);
            for (q, _) in self.ps.iter().filter(|(q, x)| x.notify && **q != p) {
                s.send_message(*q, t);
            }
        }
        let x = self.ps.get_mut(&p).unwrap();
        // два региона могут перекидывать игрока друг другу — не чаще раза в секунду
        if let Some(t) = go.filter(|t| t[0] == x.cell.0 as f64 && !x.free() && x.moved_at.map_or(true, |m| m.elapsed() > Duration::from_secs(1))) {
            x.moved_at = Some(Instant::now());
            s.move_to(p, t[1], t[2], t[3]);
        }
    }

    // ---------- команды и меню ----------

    fn env(&mut self, s: &Server, p: Player) -> Env {
        if p < 0 {
            return Env::default();
        }
        let pos = s.player_pos(p);
        let held = s.player_info(p).and_then(|i| s.get_slot(p, 36 + i.held as i32)).filter(|i| !i.is_empty()).map(|i| i.id as i32);
        Env {
            world: pos.as_ref().map_or(0, |p| p.world),
            sel: s.selection(p),
            points: self.pl(s, p).points.clone(),
            here: Here { pos: pos.map(|p| [p.world as f64, (p.x * 100.0).round() / 100.0, (p.y * 100.0).round() / 100.0, (p.z * 100.0).round() / 100.0, p.yaw.round() as f64]), held },
        }
    }

    fn actor(&mut self, s: &Server, p: Player) -> Actor {
        if p < 0 {
            return Actor { who: Who { name: "console".into(), ..Default::default() }, admin: true, claim: true };
        }
        self.refresh(s, p);
        let x = self.pl(s, p);
        Actor { who: x.who.clone(), admin: x.admin, claim: x.claim }
    }

    /// Выполнить строку /rg; правка — сохранить и показать всем, у кого открыто меню или границы.
    fn run(&mut self, s: &Server, p: Player, line: &str) -> Result<Vec<String>, String> {
        let (a, e) = (self.actor(s, p), self.env(s, p));
        let mut d = self.d.clone();
        let out = cmd::run(&mut d, &a, &e, line)?;
        if out.changed {
            let was = std::mem::replace(&mut self.d, d);
            if let Err(e) = self.save() {
                self.d = was; // не сохранилось — не делать вид, что сделано
                return Err(format!("Не сохранено: {e}"));
            }
            self.rev += 1;
            s.log(&format!("{}: {line}", a.who.name));
            // удалённое — в журнал целиком: вернуть можно, вставив в файл
            for (k, r) in was.regions.iter().filter(|(k, _)| !self.d.regions.contains_key(*k)) {
                s.log(&format!("было «{k}»: {}", json!(r)));
            }
        }
        let mut lines = out.lines;
        if let Some(x) = out.act {
            if p < 0 && x != Act::Reload {
                return Err("Только из игры".into());
            }
            lines.extend(self.act(s, p, &a, x)?);
        }
        Ok(lines)
    }

    fn act(&mut self, s: &Server, p: Player, a: &Actor, x: Act) -> Result<Vec<String>, String> {
        let one = |t: &str| Ok(vec![t.to_string()]);
        match x {
            Act::Select(a, b) => {
                s.selection_set(p, Some(a), Some(b));
            }
            Act::Pos(i, c) => {
                s.selection_set(p, (i == 0).then_some(c), (i == 1).then_some(c));
            }
            Act::Point(c) => {
                let v = &mut self.pl(s, p).points;
                match c {
                    Some(c) => v.push(c),
                    None => v.clear(),
                }
                self.map(s, p);
            }
            Act::Teleport(t, msg) => {
                if s.player_pos(p).map(|p| p.world as f64) != Some(t[0]) {
                    return Err("Это место в другом мире".into());
                }
                s.move_to(p, t[1], t[2], t[3]);
                return Ok(msg.map(|m| paint(&m, &self.ps[&p].nick, "")).into_iter().collect());
            }
            Act::Wand => {
                if !s.has_perm(p, "edit") && !a.claim {
                    return Err("Нет прав (regions.claim или edit)".into());
                }
                let free = (36..45).find(|i| s.get_slot(p, *i).is_some_and(|i| i.is_empty())).ok_or("Освободи место в хотбаре")?;
                s.set_slot(p, free, Some(-1), Item::new(271, 1, 0));
            }
            Act::Show(on) => {
                let x = self.pl(s, p);
                x.show = on.unwrap_or(!x.show);
                let on = x.show;
                self.map(s, p);
                return one(if on { "§7Границы регионов видны" } else { "§7Границы скрыты" });
            }
            Act::Bypass(on) => {
                let x = self.pl(s, p);
                if !x.bypass {
                    return Err("У тебя нет права regions.bypass — запреты и так действуют".into());
                }
                x.strict = !on.unwrap_or(x.strict);
                let strict = x.strict;
                self.rev += 1;
                return one(if strict { "§eОбход защиты выключен: запреты действуют и на тебя" } else { "§aОбход защиты включён" });
            }
            Act::Menu => {
                if !a.admin && !a.claim && !self.d.regions.keys().any(|k| self.d.member(k, &a.who)) {
                    return Err("Регионов у тебя нет".into());
                }
                self.message(s, p, &json!({ "op": "open" }));
            }
            Act::Reload => {
                self.load(s);
                return match &self.broken {
                    None => one(&format!("§aПеречитано: регионов {}", self.d.regions.len())),
                    Some(e) => Err(format!("Файл не разобрался: {e}")),
                };
            }
        }
        Ok(vec![])
    }

    /// Регионы мира игрока для рисования границ.
    fn map(&mut self, s: &Server, p: Player) {
        let Some(w) = s.player_pos(p).map(|p| p.world) else { return };
        let x = self.pl(s, p);
        let (on, points, who) = (x.show, x.points.clone(), x.who.clone());
        let list: Vec<Value> = if on {
            self.d.regions.iter().filter(|(k, r)| r.world == w && name_of(k) != GLOBAL).take(2000).map(|(k, r)| json!([name_of(k), r.title, r.min, r.max, r.points, self.d.member(k, &who) as u8])).collect()
        } else {
            vec![]
        };
        reply(s, p, &json!({ "op": "map", "on": on, "list": list, "points": points }));
    }

    fn state(&mut self, s: &Server, p: Player, op: &str) -> Value {
        let (a, e) = (self.actor(s, p), self.env(s, p));
        let x = &self.ps[&p];
        let w = e.world;
        let seen: Vec<(&String, &data::Region)> = self.d.regions.iter().filter(|(k, r)| r.world == w && (a.admin || self.d.member(k, &a.who))).collect();
        let list: Vec<Value> = seen
            .iter()
            .map(|(k, r)| json!({ "id": name_of(k), "t": r.title, "p": r.priority, "f": r.flags.len(), "o": r.owners.list(), "up": r.parent, "own": a.admin || self.d.owner(k, &a.who) }))
            .collect();
        let (have, lim) = data::limit(&self.d, &a.who);
        let sel = x.menu.as_ref().map(|id| key(w, id)).filter(|k| seen.iter().any(|q| q.0 == k)).map(|k| {
            let r = &self.d.regions[&k];
            json!({ "id": name_of(&k), "r": r, "eff": self.d.effective(&k), "area": r.area(), "own": a.admin || self.d.owner(&k, &a.who),
                "kids": self.d.regions.iter().filter(|(_, q)| q.world == w && q.parent.as_deref() == Some(name_of(&k))).map(|(q, _)| name_of(q)).collect::<Vec<_>>() })
        });
        json!({
            "op": op, "world": w, "list": list, "sel": sel, "broken": self.broken,
            "here": x.set.iter().map(|k| name_of(k)).collect::<Vec<_>>(),
            "me": { "name": x.nick, "admin": a.admin, "claim": a.claim, "bypass": x.bypass, "strict": x.strict, "show": x.show, "have": have, "max": lim.count, "area": lim.area },
            "pick": { "sel": e.sel.map(|(a, b)| json!([a, b])), "points": e.points.len() },
            "online": s.players().into_iter().filter_map(|p| s.player_name(p)).collect::<Vec<_>>(),
            "set": if a.admin { json!(self.d.settings) } else { json!({ "owner_flags": self.d.settings.owner_flags }) },
        })
    }

    /// Группы ролей — подсказки в меню.
    fn groups() -> Vec<String> {
        let t = std::fs::read_to_string("module/roles/roles.json").unwrap_or_default();
        serde_json::from_str::<Value>(&t).ok().and_then(|v| v["groups"].as_object().map(|o| o.keys().cloned().collect())).unwrap_or_default()
    }

    fn show(&mut self, s: &Server) {
        let (menus, maps): (Vec<Player>, Vec<Player>) = (self.ps.iter().filter(|x| x.1.menu.is_some()).map(|x| *x.0).collect(), self.ps.iter().filter(|x| x.1.show).map(|x| *x.0).collect());
        for p in menus {
            let v = self.state(s, p, "state");
            reply(s, p, &v);
        }
        for p in maps {
            self.map(s, p);
        }
    }

    fn message(&mut self, s: &Server, p: Player, v: &Value) {
        match v["op"].as_str().unwrap_or("") {
            "close" => self.pl(s, p).menu = None,
            "open" => {
                let id = v["id"].as_str().map(|s| s.chars().take(40).collect::<String>().to_lowercase());
                let x = self.pl(s, p);
                // открыть сразу тот регион, где стоит
                let here = x.set.first().map(|k| name_of(k).to_string());
                x.menu = Some(id.or(x.menu.take()).or(here).unwrap_or_default());
                reply(s, p, &json!({ "op": "defs", "flags": flags::catalog(), "presets": cmd::presets(), "groups": St::groups(), "effects": flags::EFFECTS.iter().map(|e| e.0).collect::<Vec<_>>() }));
                let v = self.state(s, p, "open");
                reply(s, p, &v);
            }
            "sel" => {
                self.pl(s, p).menu = Some(v["id"].as_str().unwrap_or("").chars().take(40).collect::<String>().to_lowercase());
                let v = self.state(s, p, "state");
                reply(s, p, &v);
            }
            // клиентский модуль обновился на ходу и забыл, что показывал
            "map" => self.map(s, p),
            "do" => {
                let line = v["cmd"].as_str().unwrap_or("");
                let res = if line.trim().is_empty() || line.chars().count() > 400 { Err("Слишком длинно".to_string()) } else { self.run(s, p, line) };
                let (text, ok) = match res {
                    Ok(l) => (l.first().cloned().unwrap_or_default(), true),
                    Err(e) => (e, false),
                };
                if let (true, Some(id)) = (ok, v["id"].as_str()) {
                    self.pl(s, p).menu = Some(id.to_lowercase()); // создал или переименовал — показать его
                }
                if ok {
                    self.show(s);
                }
                reply(s, p, &json!({ "op": "msg", "msg": text, "ok": ok }));
            }
            _ => {}
        }
    }
}

impl Module for Regions {
    fn enable(&self, s: &Server) {
        s.register_command("rg", "регионы: защита мест и правила в них");
        let mut st = self.st.lock().unwrap();
        st.modes = std::fs::read_to_string(MODES).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default();
        st.load(s);
        s.log(&format!("регионов {}, флагов {}", st.d.regions.len(), flags::LIST.len()));
    }

    fn disable(&self, s: &Server) {
        let mut st = self.st.lock().unwrap();
        for p in st.ps.iter().filter(|x| x.1.mode.is_some()).map(|x| *x.0).collect::<Vec<_>>() {
            st.mode(s, p, None);
        }
    }

    fn join(&self, s: &Server, p: Player) {
        self.st.lock().unwrap().refresh(s, p);
    }

    fn quit(&self, _s: &Server, p: Player) {
        self.st.lock().unwrap().ps.remove(&p);
    }

    fn tick(&self, s: &Server) {
        let mut st = self.st.lock().unwrap();
        st.ticks += 1;
        if st.ticks % 20 == 0 && mtime().is_some_and(|m| Some(m) != st.mtime) {
            st.load(s);
            s.log("регионы перечитаны: файл изменился");
            st.show(s);
        }
        // без регионов делать нечего, но снять прежнее надо
        if st.d.regions.is_empty() && st.ps.values().all(|x| x.zone.is_empty() && x.set.is_empty() && x.mode.is_none()) {
            return;
        }
        for p in s.players() {
            st.follow(s, p);
        }
    }

    fn block_break(&self, s: &Server, p: Player, w: u32, x: i32, y: i32, z: i32, old: u32) -> bool {
        self.st.lock().unwrap().block(s, p, w, [x, y, z], old, false)
    }

    fn block_place(&self, s: &Server, p: Player, w: u32, x: i32, y: i32, z: i32, b: u32) -> bool {
        self.st.lock().unwrap().block(s, p, w, [x, y, z], b, true)
    }

    fn guard(&self, s: &Server, p: Player, g: &Guard) -> bool {
        self.st.lock().unwrap().ask(s, p, g)
    }

    fn chat(&self, s: &Server, p: Player, _msg: &str) -> bool {
        let mut st = self.st.lock().unwrap();
        if st.d.regions.is_empty() || st.pl(s, p).free() {
            return false;
        }
        let Some(c) = s.player_pos(p) else { return false };
        let at = floor([c.x, c.y, c.z]);
        let set = st.d.at(c.world, at[0], at[1], at[2]);
        set.state("send-chat", &st.ps[&p].who) == Some(false) && st.deny(s, p, &set, "писать в чат")
    }

    fn plugin_message(&self, s: &Server, p: Player, channel: &str, data: &[u8]) -> bool {
        if channel != CH {
            return false;
        }
        if let Ok(v) = serde_json::from_slice::<Value>(data) {
            self.st.lock().unwrap().message(s, p, &v);
        }
        true
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if !matches!(name, "rg" | "region" | "regions" | "worldguard" | "wg") {
            return false;
        }
        let mut st = self.st.lock().unwrap();
        let tell = |t: &str| {
            if p < 0 {
                s.log(t);
            } else {
                s.send_message(p, t);
            }
        };
        match st.run(s, p, args.trim()) {
            Ok(l) => {
                l.iter().for_each(|l| tell(l));
                st.show(s);
            }
            Err(e) => tell(&format!("§c{e}")),
        }
        true
    }
}

module!(Regions, "regions", "1.0.0");

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn words() {
        assert_eq!(paint("&aПривет, %player% & co", "Bob", ""), "§aПривет, Bob & co");
        assert!(listed(Some(&json!(["1", "35:14"])), 1 << 4 | 5) && listed(Some(&json!(["35:14"])), 35 << 4 | 14) && !listed(Some(&json!(["35:14"])), 35 << 4) && !listed(None, 16));
        let v = json!(["/tp", "/gm 1"]);
        assert!(command_in(&v, "tp Bob") && command_in(&v, "TP") && !command_in(&v, "tpa Bob") && command_in(&v, "gm 1") && !command_in(&v, "gm 0"));
        assert_eq!(floor([-0.5, 1.9, 3.0]), [-1, 1, 3]);
    }
}
