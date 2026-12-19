//! Эффекты зоны от модуля регионов (zone_set, как server/src/zone.rs 1.8.9): полёт, скорость ходьбы и полёта, своё время
//! суток и дождь только для этого игрока, эффекты, точка возрождения. Запреты (bits) — отдельно в World::zones.

use azalea_core::entity_id::MinecraftEntityId;
use azalea_entity::{MobEffectData, effects::MobEffectFlags};
use azalea_protocol::packets::{
    Packet,
    game::{
        ClientboundGamePacket,
        c_game_event::{ClientboundGameEvent, EventType},
        c_player_abilities::{ClientboundPlayerAbilities, PlayerAbilitiesFlags},
        c_remove_mob_effect::ClientboundRemoveMobEffect,
        c_set_time::{ClientboundSetTime, ClockState},
        c_update_attributes::{AttributeSnapshot, ClientboundUpdateAttributes},
        c_update_mob_effect::ClientboundUpdateMobEffect,
    },
};
use azalea_registry::builtin::{Attribute, MobEffect};
use serde_json::Value;

/// Время мира (как admin::tod 1.8.9): ≥0 — солнце стоит на этом времени (лобби — полдень), −1 — сутки идут.
static FROZEN: std::sync::atomic::AtomicI64 = std::sync::atomic::AtomicI64::new(-1);
/// Сдвиг идущих суток: время = (сдвиг + тики с запуска) mod 24000.
static OFFSET: std::sync::atomic::AtomicI64 = std::sync::atomic::AtomicI64::new(1000);
fn started() -> std::time::Instant {
    static S: std::sync::OnceLock<std::time::Instant> = std::sync::OnceLock::new();
    *S.get_or_init(std::time::Instant::now)
}
fn ticks() -> i64 {
    (started().elapsed().as_millis() / 50) as i64
}

/// При запуске: главный сервер сети (MC26_SERVER_ID задан и он хаб) — лобби, вечный полдень, как у 1.8.9.
pub fn init_time() {
    started();
    if crate::bridge::server_id().is_some() && crate::bridge::is_hub() {
        FROZEN.store(6000, std::sync::atomic::Ordering::Relaxed);
    }
}

/// Часы мира сейчас: (время суток, скорость: 0 — стоит, 1 — идёт).
pub fn world_clock() -> (u64, f32) {
    match FROZEN.load(std::sync::atomic::Ordering::Relaxed) {
        f if f >= 0 => (f as u64, 0.0),
        _ => ((OFFSET.load(std::sync::atomic::Ordering::Relaxed) + ticks()).rem_euclid(24000) as u64, 1.0),
    }
}

/// time freeze (консоль «Хамелеона», как 1.8.9): остановить солнце на t (без t — на текущем времени).
pub fn freeze(t: Option<i64>) {
    let t = t.map(|t| t.rem_euclid(24000)).unwrap_or(world_clock().0 as i64);
    FROZEN.store(t, std::sync::atomic::Ordering::Relaxed);
}

/// time run: пустить сутки с текущего времени.
pub fn unfreeze() {
    let now = world_clock().0 as i64;
    OFFSET.store(now - ticks(), std::sync::atomic::Ordering::Relaxed);
    FROZEN.store(-1, std::sync::atomic::Ordering::Relaxed);
}

/// /time set: стоящее солнце — переставить; идущие сутки — сдвинуть, чтобы сейчас было t.
pub fn set_time(t: i64) {
    let t = t.rem_euclid(24000);
    if FROZEN.load(std::sync::atomic::Ordering::Relaxed) >= 0 {
        FROZEN.store(t, std::sync::atomic::Ordering::Relaxed);
    } else {
        OFFSET.store(t - ticks(), std::sync::atomic::Ordering::Relaxed);
    }
}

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

/// Погода мира (/weather): дождь у всех, кроме зон со своей погодой.
static RAIN: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
pub fn set_rain(on: bool) {
    RAIN.store(on, std::sync::atomic::Ordering::Relaxed);
}
pub fn raining() -> bool {
    RAIN.load(std::sync::atomic::Ordering::Relaxed)
}
pub fn rain_packets(on: bool) -> Vec<ClientboundGamePacket> {
    vec![
        ClientboundGameEvent { event: if on { EventType::StartRaining } else { EventType::StopRaining }, param: 0.0 }.into_variant(),
        ClientboundGameEvent { event: EventType::RainLevelChange, param: if on { 1.0 } else { 0.0 } }.into_variant(),
    ]
}

/// Пакет времени мира (часы overworld 26.4).
pub fn time_packet() -> ClientboundGamePacket {
    let (t, rate) = world_clock();
    let mut clocks = indexmap::IndexMap::new();
    clocks.insert(azalea_registry::data::WorldClock::Overworld, ClockState { total_ticks: t, partial_tick: 0.0, rate });
    ClientboundSetTime { game_time: t, clock_updates: clocks }.into_variant()
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Fx {
    pub fly: Option<bool>,
    pub walk: Option<f64>,
    pub fly_speed: Option<f64>,
    pub time: Option<i64>,
    pub rain: Option<bool>,
    /// эффект 1.8.9 (1 — скорость …), уровень (0 — первый)
    pub effects: Vec<(u8, u8)>,
    pub respawn: Option<[f64; 4]>,
}

impl Fx {
    pub fn parse(v: &Value) -> Fx {
        let k = |k: &str| v[k].as_f64().filter(|x| x.is_finite()).map(|x| x.clamp(0.0, 10.0));
        Fx {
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
                .filter(|e| (1..=23).contains(&e.0))
                .collect(),
            respawn: v["respawn"].as_array().and_then(|a| <[f64; 4]>::try_from(a.iter().filter_map(Value::as_f64).filter(|x| x.is_finite()).collect::<Vec<_>>()).ok()),
        }
    }
}

/// Номер эффекта 1.8.9 → эффект 26.x (порядок реестра тот же, с нуля).
fn effect(id: u8) -> Option<MobEffect> {
    MobEffect::try_from(id as u32 - 1).ok()
}

/// Способности по режиму и зоне (полёт: творческий/наблюдатель — всегда; зона может разрешить в выживании или запретить).
pub fn abilities(gm: u8, fx: &Fx) -> ClientboundGamePacket {
    let can_fly = match fx.fly {
        Some(f) => f || gm == 3,
        None => gm == 1 || gm == 3,
    };
    ClientboundPlayerAbilities {
        flags: PlayerAbilitiesFlags { invulnerable: gm == 1 || gm == 3, flying: gm == 3, can_fly, instant_break: gm == 1 },
        flying_speed: 0.05 * fx.fly_speed.unwrap_or(1.0) as f32,
        walking_speed: 0.1 * fx.walk.unwrap_or(1.0) as f32,
    }
    .into_variant()
}

/// Что послать игроку при смене зоны old → new.
pub fn changed(eid: i32, gm: u8, old: &Fx, new: &Fx) -> Vec<ClientboundGamePacket> {
    let mut out = Vec::new();
    if (old.fly, old.walk, old.fly_speed) != (new.fly, new.walk, new.fly_speed) {
        out.push(abilities(gm, new));
    }
    if old.walk != new.walk {
        out.push(
            ClientboundUpdateAttributes {
                entity_id: MinecraftEntityId(eid),
                values: vec![AttributeSnapshot { attribute: Attribute::MovementSpeed, base: 0.1 * new.walk.unwrap_or(1.0), modifiers: vec![] }],
            }
            .into_variant(),
        );
    }
    if old.time != new.time {
        // своё время — часы стоят (rate 0); зона кончилась — часы снова идут
        let (t, rate) = match new.time {
            Some(t) => (t as u64, 0.0),
            None => world_clock(), // зона кончилась — время мира
        };
        let mut clocks = indexmap::IndexMap::new();
        clocks.insert(azalea_registry::data::WorldClock::Overworld, ClockState { total_ticks: t, partial_tick: 0.0, rate });
        out.push(ClientboundSetTime { game_time: t, clock_updates: clocks }.into_variant());
    }
    if old.rain != new.rain {
        // зона кончилась — погода мира
        let rain = new.rain.unwrap_or_else(raining);
        out.push(ClientboundGameEvent { event: if rain { EventType::StartRaining } else { EventType::StopRaining }, param: 0.0 }.into_variant());
        out.push(ClientboundGameEvent { event: EventType::RainLevelChange, param: if rain { 1.0 } else { 0.0 } }.into_variant());
    }
    for (id, _) in old.effects.iter().filter(|e| !new.effects.iter().any(|n| n.0 == e.0)) {
        if let Some(e) = effect(*id) {
            out.push(ClientboundRemoveMobEffect { entity_id: MinecraftEntityId(eid), effect: e }.into_variant());
        }
    }
    for (id, lvl) in new.effects.iter().filter(|e| !old.effects.contains(e)) {
        if let Some(e) = effect(*id) {
            // пока игрок в зоне — бесконечно (−1), без частиц
            let data = MobEffectData { amplifier: *lvl as i32, duration: -1, flags: MobEffectFlags { ambient: true, show_particles: false, show_icon: true, blend: false } };
            out.push(ClientboundUpdateMobEffect { entity_id: MinecraftEntityId(eid), mob_effect: e, data }.into_variant());
        }
    }
    out
}

#[cfg(test)]
mod tests {
    #[test]
    fn parse_and_change() {
        let fx = super::Fx::parse(&serde_json::json!({"bits": 3, "fly": true, "walk": 2.0, "time": 18000, "rain": true, "effects": [[1, 0], [16, 0]]}));
        assert_eq!(fx.time, Some(18000));
        assert_eq!(fx.effects, vec![(1, 0), (16, 0)]);
        let p = super::changed(1, 0, &Default::default(), &fx);
        // способности, скорость, время, дождь ×2, эффекты ×2
        assert_eq!(p.len(), 7);
        assert!(super::changed(1, 0, &fx, &fx).is_empty());
        assert_eq!(super::effect(1), Some(azalea_registry::builtin::MobEffect::Speed));
        assert_eq!(super::effect(16), Some(azalea_registry::builtin::MobEffect::NightVision));
    }
}
