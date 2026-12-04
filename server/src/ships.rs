//! Корабли (порт полёта из HokaOdyssey/vessels): хранятся по мирам в <папка мира>/ships.json, видны всем игрокам мира.
//! Пилот летит клиентской физикой (поза 20 Гц), сервер только проверяет позу (как VesselMath.check) и рассылает её другим.
//!
//! Каналы (custom payload, big-endian, строки — как Buf::string):
//!   сервер → клиент "MC189|Ship", первый байт — операция:
//!     1 SHOW   i32 id, string kind, f64 x,y,z, f32 qx,qy,qz,qw, i32 id сущности пилота (−1 — никого)
//!              (он же обновление позы для остальных, пока корабль летит)
//!     2 HIDE   i32 id
//!     3 START  i32 id, f64 x,y,z, f32 qx,qy,qz,qw — ты пилот корабля id
//!     4 END    — ты вышел из корабля (сервер ещё и телепортирует)
//!     5 CORRECT f64 x,y,z, f32 qx,qy,qz,qw — поза отклонена, встать в неё
//!   клиент → сервер "MC189|ShipC": 1 POSE f64 x,y,z, f32 qx,qy,qz,qw (20 Гц) | 2 BOARD i32 id | 3 EXIT
//! Координаты — МИРОВЫЕ (Y мира, не окна клиента). Кватернион (x,y,z,w) поворачивает вектор системы корабля
//! (нос +Z, верх +Y, левый борт +X) в мировую. Виды — loader/res/mc189_ships.txt (общий с клиентом).
use crate::proto::*;
use crate::world::{World, AIR, MAX_Y, MIN_Y};
use crate::{chat_packet, send, Conn, Shared, SPACE};
use anyhow::Result;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};

const KINDS_TXT: &str = include_str!("../../loader/res/mc189_ships.txt");
/// Дальность посадки (ПКМ по кораблю) и запас сервера на задержку сети.
const BOARD_REACH: f64 = 6.0;
const BOARD_SLACK: f64 = 1.0;
/// Высота глаз игрока над ногами.
const EYE: f64 = 1.62;
/// Тиков без позы до автовыхода (200 тиков = 10 с).
const POSE_TIMEOUT: Duration = Duration::from_secs(10);
const MAX_STRIKES: u32 = 100;
const SAVE_EVERY: Duration = Duration::from_secs(5);

#[allow(dead_code)]
pub struct Kind {
    pub name: String,
    pub scale: f64,
    /// место пилота (глаза): система корабля, блоки
    pub seat: [f64; 3],
    /// половины габаритного ящика, блоки
    pub half: [f64; 3],
    pub speed: f64,
    pub boost: f64,
    pub title: String,
}

pub fn kinds() -> &'static Vec<Kind> {
    static K: OnceLock<Vec<Kind>> = OnceLock::new();
    K.get_or_init(|| {
        let nums = |s: &str| -> [f64; 3] {
            let v: Vec<f64> = s.split(',').filter_map(|x| x.trim().parse().ok()).collect();
            [v.first().copied().unwrap_or(0.0), v.get(1).copied().unwrap_or(0.0), v.get(2).copied().unwrap_or(0.0)]
        };
        KINDS_TXT
            .lines()
            .map(str::trim)
            .filter(|l| !l.is_empty() && !l.starts_with('#'))
            .filter_map(|l| {
                let f: Vec<&str> = l.split(';').collect();
                if f.len() < 7 {
                    return None;
                }
                Some(Kind {
                    name: f[0].into(),
                    scale: f[1].parse().ok()?,
                    seat: nums(f[2]),
                    half: nums(f[3]),
                    speed: f[4].parse().ok()?,
                    boost: f[5].parse().ok()?,
                    title: f[6..].join(";"),
                })
            })
            .collect()
    })
}

fn kind_index(name: &str) -> Option<usize> {
    kinds().iter().position(|k| k.name.eq_ignore_ascii_case(name))
}

pub struct Ship {
    pub id: i32,
    kind: usize,
    wid: usize,
    pos: [f64; 3],
    /// (x, y, z, w), единичный
    q: [f64; 4],
    /// eid пилота
    pilot: Option<i32>,
    strikes: u32,
    last_pose: Instant,
}

pub struct Ships {
    list: Vec<Ship>,
    next: i32,
    dirs: Vec<PathBuf>,
    /// куда телепортировать вышедшего пилота при ближайшем пакете от него: eid → (x, y, z)
    pub pending_tp: HashMap<i32, (f64, f64, f64)>,
    last_save: Instant,
}

impl Ships {
    pub fn load(dirs: Vec<PathBuf>) -> Self {
        let mut s = Ships { list: Vec::new(), next: 1, dirs, pending_tp: HashMap::new(), last_save: Instant::now() };
        for wid in 0..s.dirs.len() {
            let path = s.dirs[wid].join("ships.json");
            let Some(v) = std::fs::read(&path).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()) else { continue };
            s.next = s.next.max(v["next"].as_i64().unwrap_or(1) as i32);
            for e in v["ships"].as_array().cloned().unwrap_or_default() {
                let (Some(id), Some(k)) = (e["id"].as_i64(), e["kind"].as_str().and_then(kind_index)) else { continue };
                let f = |a: &Value, i: usize| a[i].as_f64().unwrap_or(0.0);
                let q = [f(&e["q"], 0), f(&e["q"], 1), f(&e["q"], 2), f(&e["q"], 3)];
                let q = normalize(q).unwrap_or([0.0, 0.0, 0.0, 1.0]);
                s.next = s.next.max(id as i32 + 1);
                s.list.push(Ship {
                    id: id as i32,
                    kind: k,
                    wid,
                    pos: [e["x"].as_f64().unwrap_or(0.0), e["y"].as_f64().unwrap_or(0.0), e["z"].as_f64().unwrap_or(0.0)],
                    q,
                    pilot: None,
                    strikes: 0,
                    last_pose: Instant::now(),
                });
            }
        }
        if !s.list.is_empty() {
            println!("кораблей загружено: {}", s.list.len());
        }
        s
    }

    /// Записать мир wid (атомарно: временный файл + rename).
    fn save_world(&self, wid: usize) {
        let Some(dir) = self.dirs.get(wid) else { return };
        let ships: Vec<Value> = self
            .list
            .iter()
            .filter(|s| s.wid == wid)
            .map(|s| json!({"id": s.id, "kind": kinds()[s.kind].name, "x": s.pos[0], "y": s.pos[1], "z": s.pos[2], "q": s.q}))
            .collect();
        let v = json!({"next": self.next, "ships": ships});
        let _ = std::fs::create_dir_all(dir);
        let path = dir.join("ships.json");
        let tmp = dir.join("ships.json.tmp");
        if std::fs::write(&tmp, serde_json::to_vec_pretty(&v).unwrap()).is_ok() {
            let _ = std::fs::rename(&tmp, &path);
        }
    }

    pub fn save_all(&self) {
        for wid in 0..self.dirs.len() {
            self.save_world(wid);
        }
    }
}

// ---- кватернионы (x, y, z, w) ----

fn normalize(q: [f64; 4]) -> Option<[f64; 4]> {
    let n = (q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]).sqrt();
    if n.is_finite() && n > 1e-9 {
        Some([q[0] / n, q[1] / n, q[2] / n, q[3] / n])
    } else {
        None
    }
}

fn rot(q: [f64; 4], v: [f64; 3]) -> [f64; 3] {
    let u = [q[0], q[1], q[2]];
    let w = q[3];
    let cross = |a: [f64; 3], b: [f64; 3]| [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]];
    let t = cross(u, v);
    let t = [2.0 * t[0], 2.0 * t[1], 2.0 * t[2]];
    let c = cross(u, t);
    [v[0] + w * t[0] + c[0], v[1] + w * t[1] + c[1], v[2] + w * t[2] + c[2]]
}

fn conj(q: [f64; 4]) -> [f64; 4] {
    [-q[0], -q[1], -q[2], q[3]]
}

/// Угол между двумя поворотами, градусы.
fn angle_between(a: [f64; 4], b: [f64; 4]) -> f64 {
    let d = (a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]).abs().min(1.0);
    2.0 * d.acos().to_degrees()
}

/// Расстояние от точки до ориентированной коробки корабля (0 — внутри).
fn dist_to_box(s: &Ship, p: [f64; 3]) -> f64 {
    let h = kinds()[s.kind].half;
    let l = rot(conj(s.q), [p[0] - s.pos[0], p[1] - s.pos[1], p[2] - s.pos[2]]);
    let d = [(l[0].abs() - h[0]).max(0.0), (l[1].abs() - h[1]).max(0.0), (l[2].abs() - h[2]).max(0.0)];
    (d[0] * d[0] + d[1] * d[1] + d[2] * d[2]).sqrt()
}

// ---- пакеты ----

fn show_msg(s: &Ship) -> Vec<u8> {
    let mut b = Buf::packet(0x3F);
    b.string("MC189|Ship").u8(1).i32(s.id).string(&kinds()[s.kind].name);
    b.f64(s.pos[0]).f64(s.pos[1]).f64(s.pos[2]);
    b.f32(s.q[0] as f32).f32(s.q[1] as f32).f32(s.q[2] as f32).f32(s.q[3] as f32);
    b.i32(s.pilot.unwrap_or(-1));
    b.take()
}

fn hide_msg(id: i32) -> Vec<u8> {
    Buf::packet(0x3F).string("MC189|Ship").u8(2).i32(id).take()
}

fn pose_msg(op: u8, id: Option<i32>, s: &Ship) -> Vec<u8> {
    let mut b = Buf::packet(0x3F);
    b.string("MC189|Ship").u8(op);
    if let Some(id) = id {
        b.i32(id);
    }
    b.f64(s.pos[0]).f64(s.pos[1]).f64(s.pos[2]);
    b.f32(s.q[0] as f32).f32(s.q[1] as f32).f32(s.q[2] as f32).f32(s.q[3] as f32);
    b.take()
}

/// Мировая точка глаз пилота.
fn seat_world(s: &Ship) -> [f64; 3] {
    let seat = kinds()[s.kind].seat;
    let r = rot(s.q, seat);
    [s.pos[0] + r[0], s.pos[1] + r[1], s.pos[2] + r[2]]
}

/// Свободное место для вышедшего пилота рядом с кораблём: под ногами не воздух, 2 блока воздуха над.
/// Перебор — от ближних к дальним: борта, корма, нос, диагонали. Нет места — рядом с бортом в воздухе.
fn exit_spot(w: &World, s: &Ship) -> (f64, f64, f64) {
    let h = kinds()[s.kind].half;
    let right = rot(s.q, [1.0, 0.0, 0.0]);
    let fwd = rot(s.q, [0.0, 0.0, 1.0]);
    let hz = |v: [f64; 3]| {
        let n = (v[0] * v[0] + v[2] * v[2]).sqrt();
        if n < 0.3 { None } else { Some([v[0] / n, v[2] / n]) }
    };
    let mut dirs: Vec<([f64; 2], f64)> = Vec::new(); // направление, расстояние до коробки в этом направлении
    if let Some(d) = hz(right) {
        dirs.push((d, h[0]));
        dirs.push(([-d[0], -d[1]], h[0]));
    }
    if let Some(d) = hz(fwd) {
        dirs.push((d, h[2]));
        dirs.push(([-d[0], -d[1]], h[2]));
    }
    let hmax = h[0].max(h[2]);
    for i in 0..8 {
        let a = i as f64 * std::f64::consts::FRAC_PI_4;
        dirs.push(([a.cos(), a.sin()], hmax));
    }
    let mut cands: Vec<(f64, i32, i32)> = Vec::new();
    for extra in [1.5, 2.5, 3.5, 5.0] {
        for (d, base) in &dirs {
            let (x, z) = (s.pos[0] + d[0] * (base + extra), s.pos[2] + d[1] * (base + extra));
            cands.push((extra, x.floor() as i32, z.floor() as i32));
        }
    }
    let top = (s.pos[1] + h[1].max(h[0]) + 3.0).floor() as i32;
    let bot = (s.pos[1] - h[1].max(h[0]) - 12.0).floor() as i32;
    for (_, bx, bz) in cands {
        for y in (bot..=top).rev() {
            if w.get(bx, y - 1, bz) != AIR && w.get(bx, y, bz) == AIR && w.get(bx, y + 1, bz) == AIR {
                return (bx as f64 + 0.5, y as f64, bz as f64 + 0.5);
            }
        }
    }
    let side = h[0] + 1.5;
    (s.pos[0] + right[0] * side, s.pos[1] - h[1], s.pos[2] + right[2] * side)
}

impl Shared {
    /// Пилот eid выходит из корабля (если летел): END ему, остальным — SHOW без пилота, сохранить.
    /// teleport — поставить его рядом с кораблём (при ближайшем пакете от него, Conn::ship_tick).
    pub fn ship_release(&self, eid: i32, why: &str, teleport: bool) {
        let relay = {
            let mut st = self.ships.lock().unwrap();
            let Some(i) = st.list.iter().position(|s| s.pilot == Some(eid)) else { return };
            st.list[i].pilot = None;
            st.list[i].strikes = 0;
            if teleport {
                let spot = exit_spot(&self.worlds[st.list[i].wid].lock().unwrap(), &st.list[i]);
                st.pending_tp.insert(eid, spot);
            }
            let wid = st.list[i].wid;
            let msg = show_msg(&st.list[i]);
            st.save_world(wid);
            (wid, msg)
        };
        let ps = self.players.lock().unwrap();
        if let Some(p) = ps.get(&eid) {
            send(&p.tx, Buf::packet(0x3F).string("MC189|Ship").u8(4).take());
            if !why.is_empty() {
                send(&p.tx, chat_packet(&chat_json(why), 0));
            }
        }
        drop(ps);
        self.broadcast_world(relay.0, relay.1, Some(eid));
    }
}

/// Фоновая проверка: нет позы 200 тиков — автовыход; пока кто-то летит — сохранение раз в 5 с.
pub fn spawn_ticker(sh: Arc<Shared>) {
    tokio::spawn(async move {
        let mut t = tokio::time::interval(Duration::from_secs(1));
        loop {
            t.tick().await;
            let stale = {
                let mut st = sh.ships.lock().unwrap();
                let stale: Vec<i32> = st.list.iter().filter(|s| s.pilot.is_some() && s.last_pose.elapsed() > POSE_TIMEOUT).filter_map(|s| s.pilot).collect();
                let flying = st.list.iter().any(|s| s.pilot.is_some());
                if flying && st.last_save.elapsed() >= SAVE_EVERY {
                    st.last_save = Instant::now();
                    st.save_all();
                }
                stale
            };
            for eid in stale {
                sh.ship_release(eid, "§eНет связи с кораблём — автовыход", true);
            }
        }
    });
}

enum Pose {
    Ok { wid: usize, show: Vec<u8>, feet: (f64, f64, f64) },
    Bad(Vec<u8>),
    Ignore,
    Kick,
}

impl Conn {
    /// Корабли мира → мне (вход, смена мира); old — мир, чьи корабли надо спрятать.
    pub fn ship_sync(&self, old: Option<usize>) {
        let st = self.sh.ships.lock().unwrap();
        for s in &st.list {
            if Some(s.wid) == old && s.wid != self.wid {
                self.send(hide_msg(s.id));
            }
        }
        for s in &st.list {
            if s.wid == self.wid {
                self.send(show_msg(s));
            }
        }
    }

    /// После каждого пакета: если пилота вывели (таймаут, удаление корабля, провалы проверок) — телепорт к кораблю.
    pub fn ship_tick(&mut self) {
        if self.ship.is_none() {
            return;
        }
        let (still, tp) = {
            let mut st = self.sh.ships.lock().unwrap();
            (st.list.iter().any(|s| s.pilot == Some(self.eid)), st.pending_tp.remove(&self.eid))
        };
        if !still {
            self.ship = None;
        }
        if let Some((x, y, z)) = tp {
            let yaw = self.sh.players.lock().unwrap().get(&self.eid).map(|p| p.yaw).unwrap_or(0.0);
            self.teleport_world(x, y, z, yaw, 0.0);
        }
    }

    /// Выйти без телепорта (смена мира, телепорт командой, отключение).
    pub fn ship_drop(&mut self) {
        if self.ship.take().is_some() {
            self.sh.ship_release(self.eid, "", false);
            self.sh.ships.lock().unwrap().pending_tp.remove(&self.eid);
        }
    }

    /// MC189|ShipC от клиента.
    pub fn on_ship_packet(&mut self, d: &[u8]) -> Result<()> {
        let mut r = Reader::new(d);
        match r.u8()? {
            1 => {
                let p = [r.f64()?, r.f64()?, r.f64()?];
                let q = [r.f32()? as f64, r.f32()? as f64, r.f32()? as f64, r.f32()? as f64];
                self.ship_pose(p, q);
            }
            2 => {
                let id = r.i32()?;
                self.ship_board(id);
            }
            3 => {
                if self.ship.is_some() {
                    self.sh.ship_release(self.eid, "", true);
                    self.ship_tick();
                }
            }
            _ => {}
        }
        Ok(())
    }

    fn ship_board(&mut self, id: i32) {
        if self.ship.is_some() {
            return;
        }
        let (px, py, pz) = self.cur_pos();
        let eye = [px, py + EYE, pz];
        let gm = self.gamemode;
        let res: Result<Vec<u8>, &str> = {
            let mut st = self.sh.ships.lock().unwrap();
            let wid = self.wid;
            match st.list.iter_mut().find(|s| s.id == id) {
                None => Err("§cКорабля нет"),
                Some(s) if s.wid != wid => Err("§cКорабль в другом мире"),
                Some(s) if s.pilot.is_some() => Err("§cКорабль занят"),
                Some(_) if gm == 3 => Err("§cНаблюдателю нельзя"),
                Some(s) if dist_to_box(s, eye) > BOARD_REACH + BOARD_SLACK => Err("§cСлишком далеко"),
                Some(s) => {
                    s.pilot = Some(self.eid);
                    s.strikes = 0;
                    s.last_pose = Instant::now();
                    Ok(pose_msg(3, Some(s.id), s))
                }
            }
        };
        match res {
            Err(m) => self.msg(m),
            Ok(start) => {
                self.ship = Some(id);
                self.send(start);
                let (show, wid) = {
                    let st = self.sh.ships.lock().unwrap();
                    let s = st.list.iter().find(|s| s.id == id).unwrap();
                    (show_msg(s), s.wid)
                };
                self.sh.broadcast_world(wid, show, Some(self.eid));
            }
        }
    }

    /// POSE: проверки как VesselMath.check; принятая поза — в корабль, игрока на место пилота, остальным SHOW.
    fn ship_pose(&mut self, p: [f64; 3], q: [f64; 4]) {
        let Some(id) = self.ship else { return };
        let eid = self.eid;
        let verdict = {
            let mut st = self.sh.ships.lock().unwrap();
            match st.list.iter_mut().find(|s| s.id == id && s.pilot == Some(eid)) {
                None => Pose::Ignore,
                Some(s) => {
                    let el = s.last_pose.elapsed();
                    if el < Duration::from_millis(25) {
                        Pose::Ignore // чаще 40 Гц — отбрасываем (иначе поток поз обходит лимит скорости)
                    } else {
                        let dt = (el.as_secs_f64() * 20.0).clamp(1.0, 40.0);
                        let boost = kinds()[s.kind].boost;
                        let nq = normalize(q);
                        let qlen = (q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]).sqrt();
                        let dist = ((p[0] - s.pos[0]).powi(2) + (p[1] - s.pos[1]).powi(2) + (p[2] - s.pos[2]).powi(2)).sqrt();
                        let ok = p.iter().all(|v| v.is_finite() && v.abs() < 3.0e7)
                            && q.iter().all(|v| v.is_finite())
                            && (0.5..=1.5).contains(&qlen)
                            && (MIN_Y as f64..=MAX_Y as f64 + 1.0).contains(&p[1])
                            && dist <= boost / 20.0 * 1.3 * dt + 1.5
                            && nq.is_some_and(|n| angle_between(n, s.q) <= 90.0 / 20.0 * 1.5 * dt + 10.0);
                        if ok {
                            s.pos = p;
                            s.q = nq.unwrap();
                            s.last_pose = Instant::now();
                            let sw = seat_world(s);
                            Pose::Ok { wid: s.wid, show: show_msg(s), feet: (sw[0], sw[1] - EYE, sw[2]) }
                        } else {
                            s.strikes += 1;
                            if s.strikes > MAX_STRIKES {
                                Pose::Kick
                            } else {
                                Pose::Bad(pose_msg(5, None, s))
                            }
                        }
                    }
                }
            }
        };
        match verdict {
            Pose::Ignore => {}
            Pose::Bad(m) => self.send(m),
            Pose::Kick => {
                self.sh.ship_release(eid, "§cСлишком много неверных поз — автовыход", true);
                self.ship_tick();
            }
            Pose::Ok { wid, show, feet } => {
                self.sh.broadcast_world(wid, show, Some(eid));
                // игрок сидит на месте пилота: другие видят его там, окно по высоте сдвигается как при ходьбе
                self.moved(Some(feet), None);
            }
        }
    }

    pub fn ship_command(&mut self, args: &[&str]) {
        let names: Vec<&str> = kinds().iter().map(|k| k.name.as_str()).collect();
        match args.first().copied().unwrap_or("") {
            "spawn" => {
                let Some(k) = args.get(1).and_then(|n| kind_index(n)) else {
                    return self.msg(&format!("§c/ship spawn <вид>: {}", names.join(", ")));
                };
                if self.ship.is_some() {
                    return self.msg("§cСначала выйди из корабля (F)");
                }
                let (x, y, z, yaw) = {
                    let ps = self.sh.players.lock().unwrap();
                    let p = &ps[&self.eid];
                    (p.x, p.y, p.z, p.yaw as f64)
                };
                let h = kinds()[k].half;
                // нос — туда, куда смотрит игрок: вперёд (−sin yaw, cos yaw); поворот вокруг Y на θ = −yaw уводит +Z туда же
                let th = (-yaw).to_radians() / 2.0;
                let d = 2.0 + h[2];
                let (fx, fz) = (-yaw.to_radians().sin(), yaw.to_radians().cos());
                let (id, show) = {
                    let mut st = self.sh.ships.lock().unwrap();
                    let id = st.next;
                    st.next += 1;
                    let s = Ship {
                        id,
                        kind: k,
                        wid: self.wid,
                        pos: [x + fx * d, y + h[1] + 0.5, z + fz * d],
                        q: [0.0, th.sin(), 0.0, th.cos()],
                        pilot: None,
                        strikes: 0,
                        last_pose: Instant::now(),
                    };
                    let show = show_msg(&s);
                    st.list.push(s);
                    st.save_world(self.wid);
                    (id, show)
                };
                self.sh.broadcast_world(self.wid, show, None);
                self.msg(&format!("§aКорабль {} создан, id {id}. ПКМ по нему — сесть, F — выйти", kinds()[k].title));
            }
            "remove" | "rm" => {
                let me = self.cur_pos();
                let target = match args.get(1).map(|s| s.parse::<i32>()) {
                    Some(Ok(id)) => Some(id),
                    Some(Err(_)) => return self.msg("§c/ship remove [id]"),
                    None => {
                        let st = self.sh.ships.lock().unwrap();
                        st.list
                            .iter()
                            .filter(|s| s.wid == self.wid)
                            .min_by(|a, b| {
                                let d = |s: &Ship| (s.pos[0] - me.0).powi(2) + (s.pos[1] - me.1).powi(2) + (s.pos[2] - me.2).powi(2);
                                d(a).total_cmp(&d(b))
                            })
                            .map(|s| s.id)
                    }
                };
                let Some(id) = target else { return self.msg("§cКораблей здесь нет") };
                let pilot = self.sh.ships.lock().unwrap().list.iter().find(|s| s.id == id).map(|s| s.pilot);
                let Some(pilot) = pilot else { return self.msg("§cТакого корабля нет") };
                if let Some(pe) = pilot {
                    // пилоту — выход (телепорт не нужен, корабля не станет: ставим его рядом, пока корабль ещё есть)
                    self.sh.ship_release(pe, "§eКорабль убран", true);
                }
                let wid = {
                    let mut st = self.sh.ships.lock().unwrap();
                    let i = st.list.iter().position(|s| s.id == id).unwrap();
                    let s = st.list.remove(i);
                    st.save_world(s.wid);
                    s.wid
                };
                self.sh.broadcast_world(wid, hide_msg(id), None);
                self.ship_tick();
                self.msg(&format!("§aКорабль {id} убран"));
            }
            "list" => {
                let rows: Vec<String> = {
                    let st = self.sh.ships.lock().unwrap();
                    st.list
                        .iter()
                        .map(|s| {
                            format!(
                                "§7{} {} {} ({:.0} {:.0} {:.0}){}",
                                s.id,
                                kinds()[s.kind].name,
                                if s.wid == SPACE { "космос" } else { "земля" },
                                s.pos[0],
                                s.pos[1],
                                s.pos[2],
                                if s.pilot.is_some() { " §eпилот" } else { "" }
                            )
                        })
                        .collect()
                };
                self.msg(&format!("§7Кораблей: {}", rows.len()));
                for r in rows {
                    self.msg(&r);
                }
            }
            "tp" => {
                let Some(id) = args.get(1).and_then(|s| s.parse::<i32>().ok()) else { return self.msg("§c/ship tp <id>") };
                if self.ship.is_some() {
                    return self.msg("§cСначала выйди из корабля (F)");
                }
                let spot = {
                    let st = self.sh.ships.lock().unwrap();
                    st.list.iter().find(|s| s.id == id).map(|s| (s.wid, exit_spot(&self.sh.worlds[s.wid].lock().unwrap(), s)))
                };
                let Some((wid, (x, y, z))) = spot else { return self.msg("§cТакого корабля нет") };
                if wid != self.wid {
                    self.switch_world(wid);
                }
                self.teleport_world(x, y, z, 0.0, 0.0);
            }
            _ => self.msg(&format!("§c/ship spawn <вид> | remove [id] | list | tp <id>; виды: {}", names.join(", "))),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn kinds_table() {
        let k = kind_index("corabll").expect("corabll в таблице");
        assert!(kinds()[k].boost >= 50.0);
        assert!(kinds()[k].half[2] > 5.0);
    }

    #[test]
    fn quat_math() {
        let th = std::f64::consts::FRAC_PI_2 / 2.0; // 90° вокруг Y: +Z → +X
        let q = [0.0, th.sin(), 0.0, th.cos()];
        let v = rot(q, [0.0, 0.0, 1.0]);
        assert!((v[0] - 1.0).abs() < 1e-9 && v[2].abs() < 1e-9);
        let back = rot(conj(q), v);
        assert!((back[2] - 1.0).abs() < 1e-9);
        assert!((angle_between(q, [0.0, 0.0, 0.0, 1.0]) - 90.0).abs() < 1e-6);
    }
}
