//! Базовые команды администратора: время суток, погода, телепорт других игроков, лечение, убийство, режим игры другому,
//! очистка инвентаря, кик, бан. Чат (права в perms.rs) и консоль сервера.
//!
//! Действия над чужим соединением (телепорт, лечение…) кладутся в очередь `OPS` по eid; соединение забирает их после
//! каждого своего пакета (`admin_inbox`, рядом с `module_inbox`) — клиент шлёт пакеты постоянно, задержка ≤ 50 мс.
use crate::proto::Buf;
use crate::{space_sky, Conn, Shared};
use serde_json::{json, Map, Value};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Mutex, OnceLock};

pub enum Op {
    /// мир, x, y, z
    Tp(usize, f64, f64, f64),
    /// сколько здоровья вернуть; 0 — всё (и сказать игроку)
    Heal(f32),
    /// то же, но без сообщения игроку (модули)
    Quiet(Box<Op>),
    Kill,
    Gm(u8),
    Clear,
}

static OPS: OnceLock<Mutex<HashMap<i32, Vec<Op>>>> = OnceLock::new();
static RAIN: AtomicBool = AtomicBool::new(false);
/// остановленное время суток (/time freeze): −1 — идёт
static FROZEN: std::sync::atomic::AtomicI64 = std::sync::atomic::AtomicI64::new(-1);

/// Время суток для пакета 0x03: отрицательное — у клиента солнце стоит.
pub fn tod(ticks: i64) -> i64 {
    match FROZEN.load(Ordering::Relaxed) {
        f if f >= 0 => -f.max(1),
        _ => ticks % 24000,
    }
}

/// Остановить солнце на времени t.
pub fn set_frozen(t: i64) {
    FROZEN.store(t, Ordering::Relaxed);
}

fn ops() -> &'static Mutex<HashMap<i32, Vec<Op>>> {
    OPS.get_or_init(Default::default)
}

// ---------- время и погода ----------

/// Время суток по слову или числу тиков (0 — рассвет, 6000 — полдень, 13000 — ночь, 18000 — полночь).
pub fn parse_time(s: &str) -> Option<i64> {
    match s {
        "day" | "день" => Some(1000),
        "noon" | "полдень" => Some(6000),
        "sunset" | "закат" | "evening" => Some(12000),
        "night" | "ночь" => Some(13000),
        "midnight" | "полночь" => Some(18000),
        "sunrise" | "рассвет" | "morning" => Some(23000),
        n => n.parse::<i64>().ok().map(|t| t.rem_euclid(24000)),
    }
}

/// Поставить время суток (счётчик тиков только растёт — он же возраст мира) и сразу разослать.
pub fn set_time(sh: &Shared, tod: i64) -> i64 {
    let mut now = 0;
    let _ = sh.ticks.fetch_update(Ordering::Relaxed, Ordering::Relaxed, |t| {
        now = t + (tod - t.rem_euclid(24000)).rem_euclid(24000);
        Some(now)
    });
    broadcast_time(sh, now);
    now
}

pub fn add_time(sh: &Shared, d: i64) -> i64 {
    let now = sh.ticks.fetch_add(d.max(0), Ordering::Relaxed) + d.max(0);
    broadcast_time(sh, now);
    now
}

fn broadcast_time(sh: &Shared, t: i64) {
    sh.broadcast_with(None, |p| (!space_sky(p.wid)).then(|| p.zone_fx.time_packet(t)));
}

pub fn rain() -> bool {
    RAIN.load(Ordering::Relaxed)
}

/// Пакет погоды для входа/смены мира: None — ясно или космос.
pub fn weather_packet(wid: usize) -> Option<Vec<u8>> {
    (rain() && !space_sky(wid)).then(|| Buf::packet(0x2B).u8(2).f32(0.0).take())
}

pub fn set_rain(sh: &Shared, on: bool) {
    RAIN.store(on, Ordering::Relaxed);
    let pk = Buf::packet(0x2B).u8(if on { 2 } else { 1 }).f32(0.0).take();
    sh.broadcast_with(None, |p| (!space_sky(p.wid) && p.zone_fx.rain.is_none()).then(|| pk.clone()));
}

// ---------- баны ----------

fn bans_path() -> PathBuf {
    PathBuf::from(std::env::var("MC189_BANS").unwrap_or_else(|_| "bans.json".into()))
}

fn bans() -> &'static Mutex<Map<String, Value>> {
    static B: OnceLock<Mutex<Map<String, Value>>> = OnceLock::new();
    B.get_or_init(|| {
        let m = std::fs::read(bans_path()).ok().and_then(|b| serde_json::from_slice::<Map<String, Value>>(&b).ok()).unwrap_or_default();
        Mutex::new(m)
    })
}

/// Причина бана (Some) — вход запрещён.
pub fn banned(name: &str) -> Option<String> {
    bans().lock().unwrap().get(&name.to_lowercase()).map(|v| v["reason"].as_str().unwrap_or("").to_string())
}

pub fn ban(name: &str, reason: &str, by: &str) {
    let mut b = bans().lock().unwrap();
    b.insert(name.to_lowercase(), json!({"name": name, "reason": reason, "by": by}));
    let _ = std::fs::write(bans_path(), serde_json::to_vec_pretty(&*b).unwrap());
}

pub fn unban(name: &str) -> bool {
    let mut b = bans().lock().unwrap();
    let had = b.remove(&name.to_lowercase()).is_some();
    if had {
        let _ = std::fs::write(bans_path(), serde_json::to_vec_pretty(&*b).unwrap());
    }
    had
}

pub fn ban_list() -> Vec<String> {
    bans().lock().unwrap().values().map(|v| format!("{} ({})", v["name"].as_str().unwrap_or("?"), v["reason"].as_str().unwrap_or(""))).collect()
}

pub fn ban_text(reason: &str) -> String {
    if reason.is_empty() { "§cТы забанен на этом сервере".into() } else { format!("§cТы забанен: {reason}") }
}

// ---------- действия над игроками ----------

/// (eid, точное имя, мир, позиция) игрока по нику без учёта регистра.
pub fn find(sh: &Shared, name: &str) -> Option<(i32, String, usize, (f64, f64, f64))> {
    sh.players.lock().unwrap().iter().find(|(_, p)| p.name.eq_ignore_ascii_case(name)).map(|(e, p)| (*e, p.name.clone(), p.wid, (p.x, p.y, p.z)))
}

pub fn push(eid: i32, op: Op) {
    ops().lock().unwrap().entry(eid).or_default().push(op);
}

/// Выкинуть игрока; false — не в сети.
pub fn kick(sh: &Shared, name: &str, text: &str) -> bool {
    let ps = sh.players.lock().unwrap();
    match ps.values().find(|p| p.name.eq_ignore_ascii_case(name)) {
        Some(p) => {
            crate::kick(&p.tx, text);
            true
        }
        None => false,
    }
}

/// Общие для чата и консоли команды над другим игроком. Ответ — текст для того, кто вызвал.
pub fn on_player(sh: &Shared, cmd: &str, args: &[&str], by: &str) -> Option<String> {
    let need = |n: usize, usage: &str| -> Result<(), String> { if args.len() < n { Err(format!("§c{usage}")) } else { Ok(()) } };
    let r: Result<String, String> = (|| match cmd {
        "heal" | "kill" | "clear" => {
            need(1, &format!("/{cmd} <ник>"))?;
            let (eid, n, ..) = find(sh, args[0]).ok_or("§cНет такого игрока в сети")?;
            push(eid, match cmd { "heal" => Op::Heal(args.get(1).and_then(|a| a.parse::<f32>().ok()).filter(|v| v.is_finite() && *v > 0.0).unwrap_or(0.0)), "kill" => Op::Kill, _ => Op::Clear });
            Ok(format!("§a{n}: {}", match cmd { "heal" => "вылечен", "kill" => "убит", _ => "инвентарь очищен" }))
        }
        "gm" | "gamemode" => {
            need(2, "/gm <0-3> <ник>")?;
            let g = args[0].parse::<u8>().ok().filter(|g| *g <= 3).ok_or("§c/gm <0|1|2|3> [ник]")?;
            let (eid, n, ..) = find(sh, args[1]).ok_or("§cНет такого игрока в сети")?;
            push(eid, Op::Gm(g));
            Ok(format!("§a{n}: режим игры {g}"))
        }
        "tphere" => Err("§c/tphere — только из игры".into()),
        "tp" => {
            // /tp <кого> <к кому> | /tp <кого> <x> <y> <z>
            need(2, "/tp <кого> <к кому> | /tp <кого> <x> <y> <z>")?;
            let (eid, n, ..) = find(sh, args[0]).ok_or("§cНет такого игрока в сети")?;
            if args.len() >= 4 {
                let c: Vec<f64> = args[1..4].iter().filter_map(|s| s.parse::<f64>().ok().filter(|v| v.is_finite())).collect();
                if c.len() != 3 {
                    return Err("§c/tp <кого> <x> <y> <z>".into());
                }
                if !(crate::MIN_Y as f64..=crate::MAX_Y as f64).contains(&c[1]) {
                    return Err(format!("§cВысота от {} до {}", crate::MIN_Y, crate::MAX_Y));
                }
                let wid = find(sh, args[0]).map(|f| f.2).unwrap_or(0);
                push(eid, Op::Tp(wid, c[0], c[1], c[2]));
                return Ok(format!("§a{n} → {:.0} {:.0} {:.0}", c[0], c[1], c[2]));
            }
            let (_, m, wid, (x, y, z)) = find(sh, args[1]).ok_or("§cНет такого игрока в сети")?;
            push(eid, Op::Tp(wid, x, y, z));
            Ok(format!("§a{n} → {m}"))
        }
        "kick" => {
            need(1, "/kick <ник> [причина]")?;
            let reason = args[1..].join(" ");
            let text = if reason.is_empty() { "§cТебя выкинули с сервера".to_string() } else { format!("§cТебя выкинули: {reason}") };
            if !kick(sh, args[0], &text) {
                return Err("§cНет такого игрока в сети".into());
            }
            sh.broadcast_chat(&format!("§7{} выкинут ({by})", args[0]));
            Ok(format!("§a{} выкинут", args[0]))
        }
        "ban" => {
            need(1, "/ban <ник> [причина]")?;
            let reason = args[1..].join(" ");
            ban(args[0], &reason, by);
            kick(sh, args[0], &ban_text(&reason));
            println!("бан: {} ({by}): {reason}", args[0]);
            Ok(format!("§a{} забанен", args[0]))
        }
        "unban" | "pardon" => {
            need(1, "/unban <ник>")?;
            Ok(if unban(args[0]) { format!("§a{} разбанен", args[0]) } else { format!("§e{} не в бане", args[0]) })
        }
        "banlist" => {
            let l = ban_list();
            Ok(if l.is_empty() { "§7Банов нет".into() } else { format!("§7Баны ({}): {}", l.len(), l.join(", ")) })
        }
        "time" => {
            let sub = args.first().copied().unwrap_or("");
            match sub {
                "set" => {
                    let t = args.get(1).and_then(|s| parse_time(s)).ok_or("§c/time set <day|noon|night|midnight|sunrise|sunset|тики>")?;
                    set_time(sh, t);
                    Ok(format!("§aВремя: {t}"))
                }
                "add" => {
                    let d = args.get(1).and_then(|s| s.parse::<i64>().ok()).filter(|d| *d > 0).ok_or("§c/time add <тики>")?;
                    let now = add_time(sh, d);
                    Ok(format!("§aВремя: {}", now % 24000))
                }
                // остановить солнце (вечный день) / снова пустить
                "freeze" => {
                    let t = match args.get(1) {
                        Some(s) => parse_time(s).ok_or("§c/time freeze <day|noon|…|тики>, /time run")?,
                        None => sh.ticks.load(Ordering::Relaxed) % 24000,
                    };
                    FROZEN.store(t, Ordering::Relaxed);
                    broadcast_time(sh, sh.ticks.load(Ordering::Relaxed));
                    Ok(format!("§aВремя остановлено: {t}"))
                }
                "run" => {
                    FROZEN.store(-1, Ordering::Relaxed);
                    broadcast_time(sh, sh.ticks.load(Ordering::Relaxed));
                    Ok("§aВремя идёт".into())
                }
                "" | "query" => Ok(format!("§7Время суток: {} (день мира {})", sh.ticks.load(Ordering::Relaxed) % 24000, sh.ticks.load(Ordering::Relaxed) / 24000)),
                s => {
                    let t = parse_time(s).ok_or("§c/time [set|add] …, /day, /night")?;
                    set_time(sh, t);
                    Ok(format!("§aВремя: {t}"))
                }
            }
        }
        "day" | "night" | "noon" | "midnight" => {
            let t = parse_time(cmd).unwrap();
            set_time(sh, t);
            Ok(format!("§aВремя: {}", match cmd { "day" => "день", "night" => "ночь", "noon" => "полдень", _ => "полночь" }))
        }
        // урон от падений (мини-игры); без аргумента — сказать, как сейчас
        "falldamage" => {
            match args.first().copied() {
                Some("on") => crate::survival::FALL.store(true, Ordering::Relaxed),
                Some("off") => crate::survival::FALL.store(false, Ordering::Relaxed),
                None => {}
                _ => return Err("§c/falldamage on|off".into()),
            }
            Ok(format!("§aУрон от падений: {}", if crate::survival::FALL.load(Ordering::Relaxed) { "есть" } else { "нет" }))
        }
        "weather" => {
            let on = match args.first().copied() {
                Some("rain" | "дождь" | "storm" | "thunder") => true,
                Some("clear" | "ясно" | "sun") => false,
                _ => return Err("§c/weather clear|rain".into()),
            };
            set_rain(sh, on);
            Ok(format!("§aПогода: {}", if on { "дождь" } else { "ясно" }))
        }
        "say" | "bc" | "broadcast" => {
            need(1, "/say <текст>")?;
            sh.broadcast_chat(&format!("§d[{by}] {}", args.join(" ")));
            Ok(String::new())
        }
        _ => Err(String::new()),
    })();
    match r {
        Ok(s) => Some(s),
        Err(e) if e.is_empty() => None,
        Err(e) => Some(e),
    }
}

/// Право на команду (None — не команда этого файла).
pub fn perm(cmd: &str) -> Option<&'static str> {
    Some(match cmd {
        "day" | "night" | "noon" | "midnight" | "time" => "time",
        "weather" => "weather",
        "falldamage" => "falldamage",
        "heal" => "heal",
        "kill" => "kill",
        "clear" => "clear",
        "kick" => "kick",
        "ban" | "unban" | "pardon" | "banlist" => "ban",
        "say" | "bc" | "broadcast" => "say",
        "tphere" => "tp",
        _ => return None,
    })
}

impl Conn {
    /// Команды этого файла из чата; false — не наша.
    pub fn admin_command(&mut self, cmd: &str, args: &[&str]) -> bool {
        // без ника — на себя
        let me = self.name.clone();
        let with_me: Vec<&str>;
        let args = match cmd {
            "heal" | "kill" | "clear" if args.is_empty() => {
                with_me = vec![me.as_str()];
                &with_me[..]
            }
            "tphere" => {
                let Some(who) = args.first() else {
                    self.msg("§c/tphere <ник>");
                    return true;
                };
                let (x, y, z) = self.cur_pos();
                match find(&self.sh, who) {
                    Some((eid, n, ..)) => {
                        push(eid, Op::Tp(self.wid, x, y, z));
                        self.msg(&format!("§a{n} → к тебе"));
                    }
                    None => self.msg("§cНет такого игрока в сети"),
                }
                return true;
            }
            _ => args,
        };
        match on_player(&self.sh, cmd, args, &me) {
            Some(t) => {
                if !t.is_empty() {
                    self.msg(&t);
                }
                // своё — применить сразу, не ждать следующего пакета
                self.admin_inbox();
                true
            }
            None => false,
        }
    }

    /// Очередь действий администратора над этим игроком. Зовётся после каждого пакета клиента.
    pub fn admin_inbox(&mut self) {
        let list = match ops().lock().unwrap().remove(&self.eid) {
            Some(l) => l,
            None => return,
        };
        for op in list {
            let (op, quiet) = match op {
                Op::Quiet(o) => (*o, true),
                o => (o, false),
            };
            match op {
                Op::Quiet(_) => {}
                Op::Tp(wid, x, y, z) => {
                    self.ship_drop();
                    if wid != self.wid {
                        self.go_world(wid, (x, y, z, 0.0, 0.0));
                    } else {
                        let (x, z) = self.near_me(x, z);
                        let (px, py, pz) = self.cur_pos();
                        if (px - x).abs() + (py - y).abs() + (pz - z).abs() < 0.5 {
                            continue; // уже там (вход сразу в лобби) — не дёргать
                        }
                        let (yaw, pitch) = self.look();
                        self.teleport_world(x, y, z, yaw, pitch);
                    }
                }
                Op::Heal(n) => {
                    if self.dead {
                        continue;
                    }
                    self.health = if n > 0.0 { (self.health + n).min(self.max_health()) } else { self.max_health() };
                    self.send_health();
                    self.mirror_inv(false);
                    if n <= 0.0 && !quiet {
                        self.msg("§aТебя вылечили");
                    }
                }
                Op::Kill => {
                    if self.dead {
                        continue;
                    }
                    if !self.survival() {
                        self.set_gamemode(0);
                    }
                    let z = std::mem::take(&mut self.zone_fx); // в зоне без урона — тоже
                    self.damage(self.health + 1000.0, "убит администратором");
                    self.respawn_at = z.respawn;
                    self.zone_fx = z;
                }
                Op::Gm(g) => {
                    self.set_gamemode(g);
                    if !quiet {
                        self.msg(&format!("§aРежим игры: {g}"));
                    }
                }
                Op::Clear => {
                    self.inv = crate::inventory::Inv::default();
                    self.inv_changed();
                    if !quiet {
                        self.msg("§eТвой инвентарь очищен");
                    }
                }
            }
        }
    }
}

/// Выход игрока: его очередь больше не нужна.
pub fn forget(eid: i32) {
    ops().lock().unwrap().remove(&eid);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn time_words() {
        assert_eq!(parse_time("day"), Some(1000));
        assert_eq!(parse_time("ночь"), Some(13000));
        assert_eq!(parse_time("30000"), Some(6000));
        assert_eq!(parse_time("-1000"), Some(23000));
        assert_eq!(parse_time("x"), None);
    }

    #[test]
    fn time_moves_forward() {
        // та же формула, что set_time: новое время ≥ старого, время суток — нужное
        for (t, tod) in [(6000i64, 1000i64), (25000, 13000), (13000, 13000), (47999, 0)] {
            let now = t + (tod - t.rem_euclid(24000)).rem_euclid(24000);
            assert!(now >= t && now - t < 24000);
            assert_eq!(now.rem_euclid(24000), tod);
        }
    }
}
