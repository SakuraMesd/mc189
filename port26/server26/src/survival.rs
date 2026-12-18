//! Выживание игрока на 26.x — как server/src/survival.rs 1.8.9: здоровье 20, урон от падения (высшая точка в воздухе −
//! место касания − 3; вода, лава, лестница, лоза, паутина гасят), восстановление +1 раз в 4 с (голода нет — полоска полная),
//! смерть с сообщением и возрождение в хабе (или в точке региона). Запреты зоны: бессмертие, без падения, без восстановления.
//! Урон — только в выживании и приключении. Выпадение вещей при смерти — вместе с выпадающими предметами (следующий шаг).

use std::time::{Duration, Instant};

pub const MAX_HEALTH: f32 = 20.0;
const REGEN_EVERY: Duration = Duration::from_secs(4);

/// /falldamage on|off (по умолчанию есть).
pub static FALL: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(true);

pub struct Life {
    pub health: f32,
    pub dead: bool,
    air_top: Option<f64>,
    regen_at: Instant,
    /// модуль сделал бессмертным (player_op 4): не ниже 1
    pub immortal: bool,
}

/// Что сделать соединению после события.
#[derive(Debug, PartialEq)]
pub enum Effect {
    None,
    /// здоровье поменялось — прислать
    Health,
    /// ранен — здоровье и вздрогнуть всем
    Hurt,
    /// погиб с этой причиной
    Died(String),
}

impl Life {
    pub fn new(health: f32) -> Self {
        Life { health: health.clamp(0.0, MAX_HEALTH).max(1.0), dead: false, air_top: None, regen_at: Instant::now(), immortal: false }
    }

    /// Урон: `can` — режим и зона позволяют получать урон.
    pub fn damage(&mut self, amount: f32, why: &str, can: bool) -> Effect {
        if !can || self.dead || !(amount > 0.0) {
            return Effect::None;
        }
        let floor = if self.immortal { 1f32.min(self.health) } else { 0.0 };
        self.health = (self.health - amount.min(1000.0)).max(floor);
        self.regen_at = Instant::now();
        if self.health <= 0.0 {
            self.dead = true;
            self.air_top = None;
            Effect::Died(why.to_string())
        } else {
            Effect::Hurt
        }
    }

    pub fn heal(&mut self, amount: f32) -> Effect {
        if self.dead {
            return Effect::None;
        }
        self.health = if amount > 0.0 { (self.health + amount).min(MAX_HEALTH) } else { MAX_HEALTH };
        Effect::Health
    }

    /// Раз в секунду: восстановление (зона «без восстановления» — нет).
    pub fn regen(&mut self, no_regen: bool) -> Effect {
        if self.dead || self.health >= MAX_HEALTH {
            return Effect::None;
        }
        if no_regen {
            self.regen_at = Instant::now();
            return Effect::None;
        }
        if self.regen_at.elapsed() < REGEN_EVERY {
            return Effect::None;
        }
        self.regen_at = Instant::now();
        self.health = (self.health + 1.0).min(MAX_HEALTH);
        Effect::Health
    }

    /// Шаг игрока: `feet` — блок у ног; `soft` — падение не считается (режим, зона, полёт).
    pub fn fall(&mut self, y: f64, on_ground: bool, feet: &str, soft: bool, can: bool) -> Effect {
        // /falldamage off — урона от падений нет ни у кого (как survival::FALL 1.8.9)
        let soft = soft || !FALL.load(std::sync::atomic::Ordering::Relaxed);
        if !can || self.dead || soft {
            self.air_top = None;
            return Effect::None;
        }
        let b = feet.split('[').next().unwrap_or(feet);
        if matches!(b, "minecraft:water" | "minecraft:lava" | "minecraft:ladder" | "minecraft:vine" | "minecraft:cobweb" | "minecraft:bubble_column")
            || feet.contains("waterlogged=true")
        {
            self.air_top = None;
            return Effect::None;
        }
        if on_ground {
            if let Some(top) = self.air_top.take() {
                let d = (top - y - 3.0).ceil();
                if d > 0.0 {
                    return self.damage(d as f32, "разбился", true);
                }
            }
            Effect::None
        } else {
            self.air_top = Some(self.air_top.map_or(y, |t| t.max(y)));
            Effect::None
        }
    }

    /// «Возродиться»: полное здоровье.
    pub fn respawn(&mut self) -> bool {
        if !self.dead {
            return false;
        }
        self.dead = false;
        self.health = MAX_HEALTH;
        self.air_top = None;
        self.regen_at = Instant::now();
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fall_like_189() {
        let mut l = Life::new(20.0);
        for y in [10.0, 14.0, 12.0, 8.0] {
            assert_eq!(l.fall(y, false, "minecraft:air", false, true), Effect::None);
        }
        // с 14 до 4: 14 − 4 − 3 = 7
        assert_eq!(l.fall(4.0, true, "minecraft:air", false, true), Effect::Hurt);
        assert_eq!(l.health, 13.0);
        // в воду — без урона
        l.fall(30.0, false, "minecraft:air", false, true);
        l.fall(4.0, false, "minecraft:water[level=0]", false, true);
        assert_eq!(l.fall(4.0, true, "minecraft:air", false, true), Effect::None);
        assert_eq!(l.health, 13.0);
    }

    #[test]
    fn death_and_immortal() {
        let mut l = Life::new(5.0);
        l.immortal = true;
        assert_eq!(l.damage(50.0, "x", true), Effect::Hurt);
        assert_eq!(l.health, 1.0);
        l.immortal = false;
        assert_eq!(l.damage(50.0, "убит", true), Effect::Died("убит".into()));
        assert!(l.respawn() && l.health == MAX_HEALTH);
        assert_eq!(l.damage(5.0, "x", false), Effect::None);
    }
}
