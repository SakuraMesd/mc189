//! Зоны (ABI 13, docs/REGIONS.md): что действует на игрока там, где он стоит. Решает модуль регионов (zone_set), ядро только исполняет:
//! бессмертие, падение, полёт, скорость, своё время и погода, эффекты. Разрешить ли действие — вопрос модулю (`modules::guard`).
use crate::proto::Buf;
use crate::{admin, space_sky, Conn};
use mc189_module_api::{guard, zone, Guard, Str};
use serde_json::Value;

/// Эффекты, которые видит клиент (скорость, прыжок, зрение…): на остальные серверу нечем ответить.
pub const EFFECTS: [u8; 8] = [1, 2, 3, 4, 8, 9, 15, 16];

#[derive(Clone, Default, Debug, PartialEq)]
pub struct Zone {
    /// zone::* — запреты и защита
    pub bits: u64,
    /// полёт: разрешить в выживании (true) или запретить везде (false)
    pub fly: Option<bool>,
    /// множители скорости ходьбы и полёта
    pub walk: Option<f64>,
    pub fly_speed: Option<f64>,
    /// время суток 0..23999 и дождь только для этого игрока
    pub time: Option<i64>,
    pub rain: Option<bool>,
    /// эффект, уровень (0 — первый)
    pub effects: Vec<(u8, u8)>,
    /// где появиться после смерти: x, y, z, поворот
    pub respawn: Option<[f64; 4]>,
}

impl Zone {
    pub fn parse(v: &Value) -> Zone {
        let k = |k: &str| v[k].as_f64().filter(|x| x.is_finite()).map(|x| x.clamp(0.0, 10.0));
        Zone {
            bits: v["bits"].as_u64().unwrap_or(0),
            fly: v["fly"].as_bool(),
            walk: k("walk"),
            fly_speed: k("fly_speed"),
            time: v["time"].as_i64().map(|t| t.rem_euclid(24000)),
            rain: v["rain"].as_bool(),
            effects: v["effects"]
                .as_array()
                .into_iter()
                .flatten()
                .filter_map(|e| Some((u8::try_from(e[0].as_u64()?).ok()?, e[1].as_u64()?.min(9) as u8)))
                .filter(|e| EFFECTS.contains(&e.0))
                .collect(),
            respawn: v["respawn"].as_array().and_then(|a| {
                let n: Vec<f64> = a.iter().filter_map(Value::as_f64).filter(|x| x.is_finite()).collect();
                <[f64; 4]>::try_from(n).ok()
            }),
        }
    }

    pub fn has(&self, bit: u64) -> bool {
        self.bits & bit != 0
    }

    /// Пакет времени: t — счётчик мира.
    pub fn time_packet(&self, t: i64) -> Vec<u8> {
        let day = self.time.map_or_else(|| admin::tod(t), |z| -z.max(1)); // отрицательное — солнце стоит
        Buf::packet(0x03).i64(t).i64(day).take()
    }

    fn rain_packet(&self) -> Vec<u8> {
        Buf::packet(0x2B).u8(if self.rain.unwrap_or_else(admin::rain) { 2 } else { 1 }).f32(0.0).take()
    }
}

fn speed_packet(eid: i32, k: Option<f64>) -> Vec<u8> {
    Buf::packet(0x20).varint(eid).i32(1).string("generic.movementSpeed").f64(0.1 * k.unwrap_or(1.0)).varint(0).take()
}

impl Conn {
    /// Полёт и скорость: обычные для режима игры с поправкой на зону.
    pub fn abilities(&self) -> Vec<u8> {
        let gm = self.gamemode;
        let mut flags = match gm {
            1 => 0x01 | 0x04 | 0x08,
            3 => 0x01 | 0x02 | 0x04,
            _ => 0,
        };
        match self.zone_fx.fly {
            Some(true) => flags |= 0x04,
            Some(false) if gm != 3 => flags &= !0x06,
            _ => {}
        }
        Buf::packet(0x39).i8(flags).f32(0.05 * self.zone_fx.fly_speed.unwrap_or(1.0) as f32).f32(0.1).take()
    }

    /// Новая зона: послать клиенту только то, что изменилось.
    pub fn zone_apply(&mut self, z: std::sync::Arc<Zone>) {
        let old = std::mem::replace(&mut self.zone_fx, z);
        let z = self.zone_fx.clone();
        if old.fly != z.fly || old.fly_speed != z.fly_speed {
            self.send(self.abilities());
            if old.fly == Some(true) && self.gamemode != 1 {
                self.soft_land = true; // отняли полёт в воздухе — не наказывать падением с той высоты, куда он привёл
            }
        }
        if old.walk != z.walk {
            self.send(speed_packet(self.eid, z.walk));
        }
        if old.time != z.time && !space_sky(self.wid) {
            self.send(z.time_packet(self.sh.ticks.load(std::sync::atomic::Ordering::Relaxed)));
        }
        if old.rain != z.rain && !space_sky(self.wid) {
            self.send(z.rain_packet());
        }
        if old.effects != z.effects {
            for (e, _) in old.effects.iter().filter(|e| !z.effects.iter().any(|n| n.0 == e.0)) {
                self.send(Buf::packet(0x1E).varint(self.eid).i8(*e as i8).take());
            }
            self.zone_effects();
            if old.effects.iter().any(|e| e.0 == 3) && !z.effects.iter().any(|e| e.0 == 3) {
                self.sh.skill_effects(self.eid); // спешка от навыка добычи — обратно
            }
        }
    }

    fn zone_effects(&self) {
        for (e, n) in &self.zone_fx.effects {
            self.send(Buf::packet(0x1D).varint(self.eid).i8(*e as i8).i8(*n as i8).varint(32767).bool(true).take());
        }
    }

    /// Клиент начал с чистого листа (возрождение): всё действующее — заново.
    pub fn zone_resend(&self) {
        let z = &self.zone_fx;
        if z.walk.is_some() {
            self.send(speed_packet(self.eid, z.walk));
        }
        if z.rain.is_some() && !space_sky(self.wid) {
            self.send(z.rain_packet());
        }
        self.zone_effects();
    }

    /// Можно ли: false — модуль запретил (он же и сказал игроку почему).
    pub fn may(&self, act: u32, at: (f64, f64, f64), what: i32, text: &str) -> bool {
        !crate::modules::guard(self.eid, &Guard { act, world: self.wid as u32, at: [at.0, at.1, at.2], what, text: Str::new(text), ..Guard::default() })
    }

    /// Перемещение в мир w, точку to: шаг (MOVE) или телепорт своей командой (TELEPORT).
    pub fn may_go(&self, act: u32, w: usize, to: (f64, f64, f64), why: &str) -> bool {
        let (x, y, z) = self.cur_pos();
        !crate::modules::guard(self.eid, &Guard { act, world: w as u32, at: [to.0, to.1, to.2], from: [x, y, z], what: self.wid as i32, text: Str::new(why) })
    }

    /// Шаг игрока: модуль не пустил — вернуть на место.
    pub fn step(&mut self, x: f64, y: f64, z: f64) -> bool {
        let o = self.cur_pos();
        let cell = |p: (f64, f64, f64)| (p.0.floor(), p.1.floor(), p.2.floor());
        if cell(o) == cell((x, y, z)) || ![x, y, z].iter().all(|v| v.is_finite()) || self.may_go(guard::MOVE, self.wid, (x, y, z), "") {
            return true;
        }
        let (yaw, pitch) = self.look();
        self.teleport_world(o.0, o.1, o.2, yaw, pitch);
        false
    }

    pub fn god(&self) -> bool {
        self.zone_fx.has(zone::GOD)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_what_the_module_sends() {
        let z = Zone::parse(&serde_json::json!({ "bits": zone::GOD | zone::NO_PVP, "fly": true, "walk": 99, "time": -1000, "effects": [[1, 1], [14, 0], [8, 200]], "respawn": [1, 2, 3, 90] }));
        assert!(z.has(zone::GOD) && z.has(zone::NO_PVP) && !z.has(zone::NO_FALL));
        assert_eq!((z.fly, z.walk, z.time, z.rain), (Some(true), Some(10.0), Some(23000), None));
        assert_eq!(z.effects, vec![(1, 1), (8, 9)]);
        assert_eq!(z.respawn, Some([1.0, 2.0, 3.0, 90.0]));
        assert_eq!(Zone::parse(&Value::Null), Zone::default());
    }
}
