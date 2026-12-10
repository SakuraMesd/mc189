//! Донат-кейсы (docs/LOBBY.md §6). Кейсы и награды — module/cases/cases.json (нет файла — пишется пример),
//! ключи игроков — keys.json, витрины в мире — stations.json. Ключи выдаёт администрация или сайт доната
//! командой консоли `case give <ник> <кейс> [кол-во]`. Открытие — рулетка в окне-сундуке (меню ядра, ABI 4):
//! полоса наград едет и замедляется, победитель выбран заранее по весам. Награда — команды консоли
//! ({player} — ник) и/или предметы; не влезли — лежат в «невыданном», /case claim или при входе.
use mc189_module_api::*;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap};
use std::sync::Mutex;

const DIR: &str = "module/cases";
const PERM: &str = "cases.admin";
const EXAMPLE: &str = include_str!("../cases.example.json");
/// длина полосы рулетки и где на ней победитель (центр окна — 5-я ячейка из 9)
const STRIP: usize = 48;
const WIN_AT: usize = STRIP - 6;
const SLOT_OPEN: usize = 40;

#[derive(Deserialize, Serialize, Clone, Copy)]
struct Icon {
    id: i16,
    #[serde(default = "one")]
    count: u8,
    #[serde(default)]
    damage: i16,
}

fn one() -> u8 {
    1
}

#[derive(Deserialize, Clone)]
struct Reward {
    name: String,
    icon: Icon,
    #[serde(default = "w1")]
    weight: u32,
    #[serde(default)]
    console: Vec<String>,
    #[serde(default)]
    items: Vec<Icon>,
    /// объявить всем
    #[serde(default)]
    announce: bool,
}

fn w1() -> u32 {
    1
}

#[derive(Deserialize, Clone)]
struct Case {
    id: String,
    title: String,
    icon: Icon,
    #[serde(default)]
    description: Vec<String>,
    rewards: Vec<Reward>,
}

#[derive(Deserialize)]
struct Config {
    cases: Vec<Case>,
}

#[derive(Serialize, Deserialize, Clone)]
struct Station {
    case: String,
    world: u32,
    x: f64,
    y: f64,
    z: f64,
}

#[derive(Serialize, Deserialize, Default)]
struct Keys {
    /// ник (строчными) → кейс → ключей
    keys: BTreeMap<String, BTreeMap<String, u32>>,
    /// ник (строчными) → предметы, которые не влезли
    #[serde(default)]
    unclaimed: BTreeMap<String, Vec<Icon>>,
}

struct Roll {
    case: String,
    strip: Vec<usize>,
    pos: usize,
    winner: usize,
    wait: u32,
    done: Option<u32>,
}

#[derive(Default)]
struct St {
    cases: Vec<Case>,
    keys: Keys,
    stations: Vec<Station>,
    handles: Vec<u32>,
    rolls: HashMap<Player, Roll>,
    rng: u64,
}

#[derive(Default)]
struct Cases {
    st: Mutex<St>,
}

fn color(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut it = s.chars().peekable();
    while let Some(c) = it.next() {
        if c == '&' && it.peek().is_some_and(|n| n.is_ascii_hexdigit() || "klmnorKLMNOR".contains(*n)) {
            out.push('§');
        } else {
            out.push(c);
        }
    }
    out
}

fn path(f: &str) -> String {
    format!("{DIR}/{f}")
}

fn read_json<T: for<'a> Deserialize<'a> + Default>(f: &str) -> Result<T, String> {
    match std::fs::read_to_string(path(f)) {
        Ok(t) => serde_json::from_str(&t).map_err(|e| format!("{}: {e}", path(f))),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(T::default()),
        Err(e) => Err(format!("{}: {e}", path(f))),
    }
}

fn write_json<T: Serialize>(f: &str, v: &T) -> Result<(), String> {
    std::fs::create_dir_all(DIR).map_err(|e| e.to_string())?;
    let tmp = path(&format!("{f}.tmp"));
    std::fs::write(&tmp, serde_json::to_string_pretty(v).unwrap()).map_err(|e| e.to_string())?;
    std::fs::rename(&tmp, path(f)).map_err(|e| e.to_string())
}

fn parse_config(t: &str) -> Result<Vec<Case>, String> {
    let c: Config = serde_json::from_str(t).map_err(|e| format!("cases.json: {e}"))?;
    for (i, k) in c.cases.iter().enumerate() {
        if k.id.is_empty() || !k.id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-') {
            return Err(format!("кейс №{}: id — латиница, цифры, _ и -", i + 1));
        }
        if c.cases[..i].iter().any(|o| o.id == k.id) {
            return Err(format!("повтор id кейса {}", k.id));
        }
        if k.rewards.is_empty() || k.rewards.len() > 28 || k.rewards.iter().all(|r| r.weight == 0) {
            return Err(format!("кейс {}: нужна от 1 до 28 наград с весом > 0", k.id));
        }
    }
    Ok(c.cases)
}

fn load_cases() -> Result<Vec<Case>, String> {
    match std::fs::read_to_string(path("cases.json")) {
        Ok(t) => parse_config(&t),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            let _ = std::fs::create_dir_all(DIR);
            let _ = std::fs::write(path("cases.json"), EXAMPLE);
            parse_config(EXAMPLE)
        }
        Err(e) => Err(e.to_string()),
    }
}

impl St {
    fn rand(&mut self) -> u64 {
        // xorshift64*: случайность наград; семя — время запуска
        let mut x = self.rng;
        x ^= x >> 12;
        x ^= x << 25;
        x ^= x >> 27;
        self.rng = x;
        x.wrapping_mul(0x2545_F491_4F6C_DD1D)
    }
    fn pick(&mut self, c: usize) -> usize {
        let total: u64 = self.cases[c].rewards.iter().map(|r| r.weight as u64).sum();
        let mut x = self.rand() % total.max(1);
        for (i, r) in self.cases[c].rewards.iter().enumerate() {
            if x < r.weight as u64 {
                return i;
            }
            x -= r.weight as u64;
        }
        0
    }
    fn case(&self, id: &str) -> Option<usize> {
        self.cases.iter().position(|c| c.id == id)
    }
    fn keys_of(&self, nick: &str, case: &str) -> u32 {
        self.keys.keys.get(&nick.to_lowercase()).and_then(|m| m.get(case)).copied().unwrap_or(0)
    }
    fn add_keys(&mut self, nick: &str, case: &str, n: i64) -> u32 {
        let m = self.keys.keys.entry(nick.to_lowercase()).or_default();
        let v = (*m.get(case).unwrap_or(&0) as i64 + n).clamp(0, 1_000_000) as u32;
        if v == 0 {
            m.remove(case);
        } else {
            m.insert(case.to_string(), v);
        }
        v
    }
}

fn item_json(slot: usize, i: Icon, name: &str, lore: &[String], glow: bool) -> serde_json::Value {
    serde_json::json!({ "slot": slot, "id": i.id, "count": i.count.max(1), "damage": i.damage, "name": name, "lore": lore, "glow": glow })
}

fn pane(slot: usize, damage: i16, name: &str) -> serde_json::Value {
    serde_json::json!({ "slot": slot, "id": 160, "damage": damage, "name": name })
}

impl Cases {
    fn show_stations(&self, s: &Server, st: &mut St) {
        for h in std::mem::take(&mut st.handles) {
            s.entity_remove(h);
        }
        for i in 0..st.stations.len() {
            let stn = st.stations[i].clone();
            let Some(c) = st.case(&stn.case) else {
                s.log(&format!("§cвитрина: нет кейса {}", stn.case));
                st.handles.push(0);
                continue;
            };
            let c = &st.cases[c];
            let spec = serde_json::json!({
                "type": "display", "world": stn.world, "x": stn.x, "y": stn.y, "z": stn.z, "spin": 4.0,
                "item": { "id": c.icon.id, "damage": c.icon.damage },
                "lines": [color(&c.title), "§7ПКМ — открыть"],
            });
            let h = s.entity_create(&spec.to_string()).unwrap_or(0);
            st.handles.push(h);
        }
    }

    /// Окно кейса: награды с шансами и кнопка «Открыть».
    fn preview(&self, s: &Server, st: &St, p: Player, c: usize) {
        let nick = s.player_name(p).unwrap_or_default();
        let case = &st.cases[c];
        let total: u32 = case.rewards.iter().map(|r| r.weight).sum();
        let mut items = Vec::new();
        let slots = [10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34];
        for (r, slot) in case.rewards.iter().zip(slots) {
            let chance = r.weight as f64 * 100.0 / total.max(1) as f64;
            items.push(item_json(slot, r.icon, &color(&r.name), &[format!("§7Шанс: §f{chance:.1}%")], false));
        }
        for slot in (0..9).chain(36..45) {
            if slot != SLOT_OPEN {
                items.push(pane(slot, 15, " "));
            }
        }
        let keys = st.keys_of(&nick, &case.id);
        let mut lore: Vec<String> = case.description.iter().map(|l| color(l)).collect();
        lore.push(format!("§7Ключей: §f{keys}"));
        if keys > 0 {
            items.push(item_json(SLOT_OPEN, Icon { id: 131, count: 1, damage: 0 }, "§a§lОТКРЫТЬ", &lore, true));
        } else {
            lore.push("§cНет ключей — их выдаёт администрация (донат)".into());
            items.push(item_json(SLOT_OPEN, Icon { id: 166, count: 1, damage: 0 }, "§cНет ключа", &lore, false));
        }
        let title: String = color(&case.title).chars().take(32).collect();
        s.menu_open(p, &serde_json::json!({ "id": format!("case:{}", case.id), "title": title, "rows": 5, "items": items }).to_string());
    }

    /// Окно рулетки: верх и низ — стекло со стрелкой по центру, середина — 9 наград полосы.
    fn roll_view(&self, s: &Server, st: &St, p: Player, r: &Roll) {
        let c = st.case(&r.case).unwrap_or(0);
        let case = &st.cases[c];
        let mut items = Vec::new();
        let done = r.done.is_some();
        for slot in (0..9).chain(18..27) {
            let (d, n) = if slot == 4 || slot == 22 { (if done { 5 } else { 4 }, if slot == 4 { "§e▼" } else { "§e▲" }) } else { (if done { 5 } else { 7 }, " ") };
            items.push(pane(slot, d, n));
        }
        for i in 0..9 {
            let k = r.strip[(r.pos + i).min(r.strip.len() - 1)];
            let rw = &case.rewards[k];
            items.push(item_json(9 + i, rw.icon, &color(&rw.name), &[], done && i == 4));
        }
        let title: String = color(&case.title).chars().take(32).collect();
        s.menu_open(p, &serde_json::json!({ "id": format!("roll:{}", case.id), "title": title, "rows": 3, "items": items }).to_string());
    }

    /// Начать открытие: ключ — сразу, победитель — сразу (по весам), показ — рулеткой.
    fn start(&self, s: &Server, st: &mut St, p: Player, c: usize) {
        let nick = s.player_name(p).unwrap_or_default();
        let id = st.cases[c].id.clone();
        if st.rolls.contains_key(&p) {
            return;
        }
        if st.keys_of(&nick, &id) == 0 {
            s.send_message(p, "§cНет ключа от этого кейса");
            return;
        }
        st.add_keys(&nick, &id, -1);
        if let Err(e) = write_json("keys.json", &st.keys) {
            st.add_keys(&nick, &id, 1);
            s.send_message(p, &format!("§cОшибка сохранения ключей: {e}"));
            return;
        }
        let winner = st.pick(c);
        let mut strip: Vec<usize> = (0..STRIP).map(|_| st.pick(c)).collect();
        strip[WIN_AT] = winner;
        let r = Roll { case: id, strip, pos: 0, winner, wait: 0, done: None };
        self.roll_view(s, st, p, &r);
        st.rolls.insert(p, r);
    }

    /// Выдать награду (команды консоли и предметы).
    fn grant(&self, s: &Server, st: &mut St, p: Player, case: &str, k: usize) {
        let Some(c) = st.case(case) else { return };
        let r = st.cases[c].rewards[k].clone();
        let title = st.cases[c].title.clone();
        let nick = s.player_name(p).unwrap_or_default();
        for cmd in &r.console {
            s.run_command(None, &cmd.replace("{player}", &nick));
        }
        let mut left = Vec::new();
        for it in &r.items {
            if !give(s, p, *it) {
                left.push(*it);
            }
        }
        if !left.is_empty() {
            st.keys.unclaimed.entry(nick.to_lowercase()).or_default().extend(left);
            let _ = write_json("keys.json", &st.keys);
            s.send_message(p, "§eНе всё влезло в инвентарь — освободи место и /case claim");
        }
        s.send_message(p, &format!("§6Кейс {}§6: §f{}", color(&title), color(&r.name)));
        if r.announce {
            s.broadcast(&format!("§6✦ §f{nick} §6выбил из {}§6: §f{}", color(&title), color(&r.name)));
        }
        if let Some(pos) = s.player_pos(p) {
            s.play_sound_to(p, pos.x, pos.y, pos.z, "random.levelup", 1.0, 1.0);
        }
    }
}

/// Предмет в первую пустую ячейку (хотбар, потом рюкзак). false — некуда.
fn give(s: &Server, p: Player, it: Icon) -> bool {
    for slot in (36..45).chain(9..36) {
        if s.get_slot(p, slot).is_some_and(|i| i.is_empty()) {
            return s.set_slot(p, slot, Some(-1), Item::new(it.id, it.count.max(1), it.damage));
        }
    }
    false
}

/// Пауза между шагами рулетки (тики): быстро в начале, медленно к концу.
fn delay(pos: usize, last: usize) -> u32 {
    let t = pos as f64 / last.max(1) as f64;
    (1.0 + t.powi(3) * 9.0) as u32
}

const HELP: &[&str] = &[
    "§e/case §7— твои ключи | §e/case open <кейс> §7| §e/case claim §7— невыданные предметы",
    "§7Админ: §e/case give|take <ник> <кейс> [кол-во] §7| §e/case keys <ник>",
    "§7Админ: §e/case station add <кейс> §7(витрина здесь) | §e/case station remove §7(ближняя) | §e/case station list §7| §e/case reload",
];

impl Module for Cases {
    fn enable(&self, s: &Server) {
        s.register_command("case", "донат-кейсы: ключи, открытие");
        let mut st = self.st.lock().unwrap();
        st.rng = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_nanos() as u64).unwrap_or(1) | 1;
        match load_cases() {
            Ok(c) => st.cases = c,
            Err(e) => s.log(&format!("§c{e}")),
        }
        match read_json::<Keys>("keys.json") {
            Ok(k) => st.keys = k,
            Err(e) => s.log(&format!("§c{e} — ключи не загружены, запись выключена до исправления")),
        }
        match read_json::<Vec<Station>>("stations.json") {
            Ok(v) => st.stations = v,
            Err(e) => s.log(&format!("§c{e}")),
        }
        self.show_stations(s, &mut st);
        s.log(&format!("кейсов: {}, витрин: {}", st.cases.len(), st.stations.len()));
    }

    fn join(&self, s: &Server, p: Player) {
        let st = self.st.lock().unwrap();
        let nick = s.player_name(p).unwrap_or_default().to_lowercase();
        if st.keys.unclaimed.get(&nick).is_some_and(|v| !v.is_empty()) {
            s.send_message(p, "§eУ тебя есть невыданные награды кейсов: §f/case claim");
        }
        let n: u32 = st.keys.keys.get(&nick).map_or(0, |m| m.values().sum());
        if n > 0 {
            s.send_message(p, &format!("§6Ключей от кейсов: §f{n} §7(/case)"));
        }
    }

    fn entity_click(&self, s: &Server, p: Player, handle: u32, _a: u32) -> bool {
        let st = self.st.lock().unwrap();
        let Some(i) = st.handles.iter().position(|h| *h == handle && *h != 0) else { return false };
        if let Some(c) = st.case(&st.stations[i].case) {
            self.preview(s, &st, p, c);
        }
        true
    }

    fn menu_click(&self, s: &Server, p: Player, menu: &str, slot: i32, _b: u32, _m: u32) {
        let mut st = self.st.lock().unwrap();
        if let Some(id) = menu.strip_prefix("case:") {
            if slot == SLOT_OPEN as i32 {
                if let Some(c) = st.case(id) {
                    self.start(s, &mut st, p, c);
                }
            }
        } else if let Some(id) = menu.strip_prefix("roll:") {
            // после рулетки клик по окну — снова к кейсу
            if st.rolls.get(&p).is_some_and(|r| r.done.is_some()) {
                st.rolls.remove(&p);
                if let Some(c) = st.case(id) {
                    self.preview(s, &st, p, c);
                }
            }
        }
    }

    fn menu_closed(&self, s: &Server, p: Player, menu: &str) {
        if !menu.starts_with("roll:") {
            return;
        }
        let mut st = self.st.lock().unwrap();
        // закрыл, не дождавшись: награда всё равно его
        if let Some(r) = st.rolls.remove(&p) {
            if r.done.is_none() {
                self.grant(s, &mut st, p, &r.case.clone(), r.winner);
            }
        }
    }

    fn tick(&self, s: &Server) {
        let mut st = self.st.lock().unwrap();
        let players: Vec<Player> = st.rolls.keys().copied().collect();
        for p in players {
            let mut r = st.rolls.remove(&p).unwrap();
            let last = WIN_AT - 4;
            if let Some(d) = r.done.as_mut() {
                *d += 1;
                if *d >= 60 {
                    // 3 с показали выигрыш — снова окно кейса
                    if let Some(c) = st.case(&r.case) {
                        self.preview(s, &st, p, c);
                    }
                    continue;
                }
                st.rolls.insert(p, r);
                continue;
            }
            if r.wait > 0 {
                r.wait -= 1;
                st.rolls.insert(p, r);
                continue;
            }
            r.pos += 1;
            if let Some(pos) = s.player_pos(p) {
                s.play_sound_to(p, pos.x, pos.y, pos.z, "random.click", 0.6, 1.0 + (r.pos % 3) as f32 * 0.1);
            }
            if r.pos >= last {
                r.pos = last;
                r.done = Some(0);
                self.roll_view(s, &st, p, &r);
                let (case, w) = (r.case.clone(), r.winner);
                st.rolls.insert(p, r);
                self.grant(s, &mut st, p, &case, w);
                continue;
            }
            r.wait = delay(r.pos, last);
            self.roll_view(s, &st, p, &r);
            st.rolls.insert(p, r);
        }
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if name != "case" && name != "cases" {
            return false;
        }
        let a: Vec<&str> = args.split_whitespace().collect();
        let admin = s.has_perm(p, PERM);
        let mut st = self.st.lock().unwrap();
        let me = s.player_name(p).unwrap_or_default();
        let msg = |t: &str| {
            s.send_message(p, t);
        };
        match a.as_slice() {
            [] => {
                let mine = st.keys.keys.get(&me.to_lowercase()).cloned().unwrap_or_default();
                msg("§6Кейсы:");
                for c in &st.cases {
                    msg(&format!("§e{} §7({}) — ключей: §f{}", color(&c.title), c.id, mine.get(&c.id).copied().unwrap_or(0)));
                }
                msg("§7/case open <кейс>");
            }
            ["open", id] => match st.case(id) {
                Some(c) if p >= 0 => self.preview(s, &st, p, c),
                _ => msg("§cНет такого кейса (/case)"),
            },
            ["claim"] => {
                let list = st.keys.unclaimed.remove(&me.to_lowercase()).unwrap_or_default();
                let mut left = Vec::new();
                for it in list {
                    if !give(s, p, it) {
                        left.push(it);
                    }
                }
                let n = left.len();
                if n > 0 {
                    st.keys.unclaimed.insert(me.to_lowercase(), left);
                }
                let _ = write_json("keys.json", &st.keys);
                msg(&if n == 0 { "§aВсё выдано".to_string() } else { format!("§eОсталось {n} — освободи место") });
            }
            [op @ ("give" | "take"), nick, id, rest @ ..] if admin => {
                let n: i64 = rest.first().and_then(|v| v.parse().ok()).unwrap_or(1).clamp(1, 100_000);
                if st.case(id).is_none() {
                    msg("§cНет такого кейса");
                    return true;
                }
                let v = st.add_keys(nick, id, if *op == "give" { n } else { -n });
                match write_json("keys.json", &st.keys) {
                    Ok(()) => {
                        msg(&format!("§a{nick}: ключей {id} — {v}"));
                        if *op == "give" {
                            if let Some(t) = s.find_player(nick) {
                                s.send_message(t, &format!("§6Получено ключей: §f{n} §6({id}) — §f/case open {id}"));
                            }
                        }
                    }
                    Err(e) => msg(&format!("§cНе сохранено: {e}")),
                }
            }
            ["keys", nick] if admin => {
                let m = st.keys.keys.get(&nick.to_lowercase()).cloned().unwrap_or_default();
                msg(&format!("§6{nick}: §f{}", m.iter().map(|(k, v)| format!("{k}×{v}")).collect::<Vec<_>>().join(", ")));
            }
            ["station", "add", id] if admin => {
                if st.case(id).is_none() {
                    msg("§cНет такого кейса");
                } else if let Some(pos) = s.player_pos(p) {
                    st.stations.push(Station { case: id.to_string(), world: pos.world, x: pos.x, y: pos.y, z: pos.z });
                    let _ = write_json("stations.json", &st.stations);
                    self.show_stations(s, &mut st);
                    msg("§aВитрина поставлена");
                }
            }
            ["station", "remove"] if admin => {
                let Some(pos) = s.player_pos(p) else { return true };
                let near = st
                    .stations
                    .iter()
                    .enumerate()
                    .filter(|(_, t)| t.world == pos.world)
                    .map(|(i, t)| (i, (t.x - pos.x).powi(2) + (t.y - pos.y).powi(2) + (t.z - pos.z).powi(2)))
                    .min_by(|a, b| a.1.total_cmp(&b.1));
                match near {
                    Some((i, d)) if d < 25.0 => {
                        st.stations.remove(i);
                        let _ = write_json("stations.json", &st.stations);
                        self.show_stations(s, &mut st);
                        msg("§aВитрина убрана");
                    }
                    _ => msg("§cРядом (5 блоков) витрины нет"),
                }
            }
            ["station", "list"] if admin => {
                for t in &st.stations {
                    msg(&format!("§e{} §7мир {} {:.0} {:.0} {:.0}", t.case, t.world, t.x, t.y, t.z));
                }
            }
            ["reload"] if admin => match load_cases() {
                Ok(c) => {
                    st.cases = c;
                    self.show_stations(s, &mut st);
                    msg(&format!("§aКейсов: {}", st.cases.len()));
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

module!(Cases, "cases", "0.1.0");

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn example_config_parses() {
        let c = parse_config(EXAMPLE).unwrap();
        assert!(!c.is_empty());
    }
    #[test]
    fn weights_respected() {
        let mut st = St { cases: parse_config(EXAMPLE).unwrap(), rng: 0x9E37_79B9_7F4A_7C15, ..Default::default() };
        let c = 0;
        let n = 20000;
        let mut hits = vec![0u32; st.cases[c].rewards.len()];
        for _ in 0..n {
            let k = st.pick(c);
            hits[k] += 1;
        }
        let total: u32 = st.cases[c].rewards.iter().map(|r| r.weight).sum();
        for (k, r) in st.cases[c].rewards.iter().enumerate() {
            let want = r.weight as f64 / total as f64;
            let got = hits[k] as f64 / n as f64;
            assert!((want - got).abs() < 0.02, "награда {k}: {got} против {want}");
        }
    }
    #[test]
    fn keys_add_and_take() {
        let mut st = St::default();
        assert_eq!(st.add_keys("Bob", "gold", 3), 3);
        assert_eq!(st.keys_of("bob", "gold"), 3);
        assert_eq!(st.add_keys("BOB", "gold", -5), 0);
        assert_eq!(st.keys_of("bob", "gold"), 0);
    }
    #[test]
    fn roll_slows_down() {
        let last = WIN_AT - 4;
        assert_eq!(delay(0, last), 1);
        assert!(delay(last - 1, last) >= 8);
    }
}
