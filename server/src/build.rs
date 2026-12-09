//! Мир построек (только операторы, право `build`): плоский пол, небо космоса, всегда креатив.
//! Свой инвентарь: при входе выживательный инвентарь, режим, здоровье и место откладываются (Player.back,
//! в профиле — "back"), при выходе возвращаются; креативные вещи остаются в мире построек ("build_inventory").
//! Обмен делается под тем же замком, что и смена Player.wid (switch_world): автосохранение профилей видит либо
//! состояние до перехода, либо после — никогда не смесь (иначе после падения сервера вещи перемешались бы).

use crate::accounts::Back;
use crate::proto::Buf;
use crate::{Conn, Player, BUILD};

/// Пустое MC189|Rocks: убрать у клиента двойники астероидов (мир построек клиент видит как космос).
pub fn no_rocks() -> Vec<u8> {
    Buf::packet(0x3F).string("MC189|Rocks").f64(0.0).f64(0.0).f64(0.0).u16(0).take()
}

impl Conn {
    /// Под замком игроков, в момент смены мира (p.wid ещё старый, p.x… — место в старом мире): переложить
    /// инвентарь, режим и здоровье в Conn и в Player. Возвращает новый режим игры, если он меняется (пакеты — после
    /// замка: send_build_state).
    pub fn build_swap(&mut self, p: &mut Player, nw: usize) -> Option<u8> {
        let old = p.wid;
        if old == nw || (old != BUILD && nw != BUILD) {
            return None;
        }
        if nw == BUILD {
            // всегда новое «куда вернуться»: прежнее (если осталось) — устаревшее
            p.back = Some(Back { wid: old, x: p.x, y: p.y, z: p.z, yaw: p.yaw, pitch: p.pitch, gamemode: self.gamemode, health: self.health, inv: self.inv.clone() });
            self.inv = p.build_inv.take().unwrap_or_default();
            self.health = p.skills.max_health();
            self.gamemode = 1;
        } else {
            p.build_inv = Some(std::mem::take(&mut self.inv));
            match p.back.take() {
                Some(b) => {
                    self.inv = b.inv;
                    self.health = b.health.min(p.skills.max_health()).max(1.0);
                    self.gamemode = b.gamemode;
                }
                None => {
                    // вошёл без сохранённого состояния (не должно быть) — пустой инвентарь выживания
                    self.health = p.skills.max_health();
                    self.gamemode = 0;
                }
            }
        }
        p.inv = self.inv.clone();
        p.health = self.health;
        p.gamemode = self.gamemode;
        Some(self.gamemode)
    }

    /// После build_swap (уже в новом мире): режим, здоровье, инвентарь — клиенту.
    pub fn send_build_state(&mut self, gm: u8, entered: bool) {
        self.set_gamemode(gm);
        self.send_health();
        self.inv_changed();
        if entered {
            self.send(no_rocks());
            self.msg("§aМир построек: креатив, свой инвентарь. Вернуться — /build, в космос — /space");
        }
    }

    /// /build: войти или вернуться туда, откуда пришёл.
    pub fn build_command(&mut self) {
        if self.wid != BUILD {
            return self.switch_world(BUILD);
        }
        let back = {
            let ps = self.sh.players.lock().unwrap();
            ps.get(&self.eid).and_then(|p| p.back.clone())
        };
        match back {
            // точка возврата на месте старой блочной планеты (ушёл в мир построек до планет v3) — блоков там нет: в хаб
            Some(b) if b.wid == crate::SPACE && crate::planet_transit::in_old_planet([b.x, b.y, b.z]) => {
                self.msg("§eНа месте, где ты был, больше нет блочной планеты. Ты на станции-хабе. Планеты — по кораблю: /nav");
                self.go_hub()
            }
            Some(b) if b.wid != BUILD && b.wid < self.sh.worlds.len() => {
                // сразу в точку возврата (столбцы один раз, не у точки появления мира)
                self.go_world(b.wid, (b.x, b.y, b.z, b.yaw, b.pitch));
            }
            _ => self.go_hub(),
        }
    }
}
