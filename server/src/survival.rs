//! Выживание (этап 1б по docs/ROADMAP.txt): инвентарь на сервере, предметы на земле (выпадение, подбор, выброс Q),
//! здоровье (урон от падения, восстановление без голода), смерть и возрождение на станции-хабе.
//! Голода нет: полоска еды всегда полная (ТЗ). Максимум здоровья — 20 + бонус выносливости (skills.rs, до 28).
use crate::drops::{self, Drop};
use crate::inventory::{self, Inv, Item, HOTBAR};
use crate::proto::Buf;
use crate::{send, Conn, Player, Shared};
use std::time::{Duration, Instant};

pub const MAX_HEALTH: f32 = 20.0;
/// Восстановление: +1 (полсердца) раз в 4 с.
/// есть ли урон от падений (/falldamage on|off)
pub static FALL: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(true);
const REGEN_EVERY: Duration = Duration::from_secs(4);

/// Слот предмета; у своих предметов (5000..5999) — NBT с именем, описанием и mc189 (items.rs).
pub fn write_slot(b: &mut Buf, it: Option<Item>) {
    match it {
        Some(it) if it.0 > 0 && it.1 > 0 => {
            b.i16(it.0).u8(it.1).i16(it.2);
            crate::items::write_tag(b, it);
        }
        _ => {
            b.i16(-1);
        }
    }
}

/// 0x30: всё окно игрока (45 ячеек).
pub fn window_items(inv: &Inv) -> Vec<u8> {
    let mut b = Buf::packet(0x30);
    b.u8(0).i16(inventory::SLOTS as i16);
    for s in inv.s.iter() {
        write_slot(&mut b, *s);
    }
    b.take()
}

/// 0x2F: одна ячейка (окно -1, ячейка -1 — предмет на курсоре).
pub fn set_slot(window: i8, slot: i16, it: Option<Item>) -> Vec<u8> {
    let mut b = Buf::packet(0x2F);
    b.i8(window).i16(slot);
    write_slot(&mut b, it);
    b.take()
}

/// 0x04: что видно на игроке — в руке (0) и броня (1 ботинки … 4 шлем).
pub fn equipment(eid: i32, p: &Player) -> Vec<Vec<u8>> {
    let held = p.inv.s[HOTBAR + p.held.min(8)];
    let armor = [p.inv.s[8], p.inv.s[7], p.inv.s[6], p.inv.s[5]];
    std::iter::once(held)
        .chain(armor)
        .enumerate()
        .map(|(i, it)| {
            let mut b = Buf::packet(0x04);
            b.varint(eid).i16(i as i16);
            write_slot(&mut b, it);
            b.take()
        })
        .collect()
}

pub fn offhand_equipment(eid: i32, it: Option<Item>) -> Vec<u8> {
    let mut b = Buf::packet(0x3F);
    b.string("MC189|OffP").i32(eid);
    match it {
        Some((id, count, damage, x)) => { b.i16(id).u8(count).i16(damage).i64(x as i64); }
        None => { b.i16(-1); }
    }
    b.take()
}

fn fixed(v: f64) -> i32 {
    (v * 32.0).floor() as i32
}

/// Предмет на земле для одного зрителя (у каждого свой кадр: окно по высоте и образ): появление + метаданные с предметом.
pub fn drop_spawn(eid: i32, d: &Drop, f: crate::Frame, vel: (f64, f64, f64)) -> Vec<Vec<u8>> {
    let v = |a: f64| (a.clamp(-3.9, 3.9) * 8000.0) as i16;
    let spawn = Buf::packet(0x0E)
        .varint(eid)
        .i8(2)
        .i32(fixed(f.x(d.x)))
        .i32(fixed(f.y(d.y)))
        .i32(fixed(f.z(d.z)))
        .i8(0)
        .i8(0)
        .i32(1)
        .i16(v(vel.0))
        .i16(v(vel.1))
        .i16(v(vel.2))
        .take();
    let mut m = Buf::packet(0x1C);
    m.varint(eid).u8((5 << 5) | 10);
    write_slot(&mut m, Some(d.item));
    m.u8(0x7F);
    vec![spawn, m.take()]
}

fn destroy(eids: &[i32]) -> Vec<u8> {
    let mut b = Buf::packet(0x13);
    b.varint(eids.len() as i32);
    for e in eids {
        b.varint(*e);
    }
    b.take()
}

impl Shared {
    /// Положить предмет на землю (мировые координаты), разослать игрокам этого мира.
    pub fn spawn_drop(&self, wid: usize, pos: (f64, f64, f64), vel: (f64, f64, f64), item: Item, thrower: Option<i32>) {
        if item.1 == 0 || item.0 <= 0 {
            return;
        }
        let eid = self.next_eid.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        // в замкнутом мире предмет хранится канонически, каждому зрителю — ближайший образ
        let d = Drop { wid, x: crate::wrap::canon(wid, pos.0), y: pos.1, z: crate::wrap::canon(wid, pos.2), item, born: Instant::now(), thrower, vel: [vel.0, vel.1, vel.2], rest: false };
        for p in self.players.lock().unwrap().values().filter(|p| p.wid == wid) {
            for b in drop_spawn(eid, &d, p.view(d.x, d.z), vel) {
                send(&p.tx, b);
            }
        }
        self.drops.lock().unwrap().insert(eid, d);
    }

    /// 20 раз в секунду: полёт и падение предметов (сервер знает, где предмет на самом деле — там его и подбирают).
    /// Лежащие раз в секунду проверяются снова (из-под них могли выкопать), раз в 3 с место напоминается клиентам.
    pub fn move_drops(&self, n: u64) {
        let (check, remind) = (n % 20 == 0, n % 60 == 0);
        let mut go: Vec<(i32, usize, [f64; 3], [f64; 3])> =
            self.drops.lock().unwrap().iter().filter(|(_, d)| !d.rest || check).map(|(e, d)| (*e, d.wid, [d.x, d.y, d.z], d.vel)).collect();
        if go.is_empty() {
            return;
        }
        let mut done: Vec<(i32, [f64; 3], [f64; 3], bool)> = Vec::new();
        for (wid, wm) in self.worlds.iter().enumerate() {
            if !go.iter().any(|g| g.1 == wid) {
                continue;
            }
            let w = wm.lock().unwrap();
            for g in go.iter_mut().filter(|g| g.1 == wid) {
                let ground = drops::step(&mut g.2, &mut g.3, &|a| drops::solids(&w, a));
                done.push((g.0, g.2, g.3, ground && g.3[0].abs() < 0.003 && g.3[2].abs() < 0.003));
            }
        }
        let mut tell: Vec<(i32, usize, [f64; 3])> = Vec::new();
        {
            let mut ds = self.drops.lock().unwrap();
            for (e, p, v, rest) in done {
                let Some(d) = ds.get_mut(&e) else { continue };
                if rest && (!d.rest || remind) {
                    tell.push((e, d.wid, p));
                }
                (d.x, d.y, d.z) = (crate::wrap::canon(d.wid, p[0]), p[1], crate::wrap::canon(d.wid, p[2]));
                d.vel = v;
                d.rest = rest;
            }
            if check {
                ds.retain(|_, d| d.y > (crate::world::MIN_Y - 64) as f64 && !(crate::mode::sao() && d.y < -64.0));
            }
        }
        let ps = self.players.lock().unwrap();
        for (e, wid, p) in tell {
            for v in ps.values().filter(|v| v.wid == wid) {
                let f = v.view(p[0], p[2]);
                let (x, z) = (f.x(p[0]), f.z(p[2]));
                if (x - v.x).abs() < 300.0 && (z - v.z).abs() < 300.0 {
                    send(&v.tx, Buf::packet(0x18).varint(e).i32(fixed(x)).i32(fixed(f.y(p[1]))).i32(fixed(z)).i8(0).i8(0).bool(true).take());
                }
            }
        }
    }

    /// Раз в секунду: убрать пролежавшие 5 минут.
    pub fn expire_drops(&self) {
        let gone: Vec<(i32, usize)> = {
            let mut ds = self.drops.lock().unwrap();
            let g: Vec<(i32, usize)> = ds.iter().filter(|(_, d)| d.born.elapsed() > drops::LIFETIME).map(|(e, d)| (*e, d.wid)).collect();
            for (e, _) in &g {
                ds.remove(e);
            }
            g
        };
        for (e, wid) in gone {
            self.broadcast_world(wid, destroy(&[e]), None);
        }
    }
}

/// Случайное число 0..1 без отдельной зависимости (разлёт выпавших предметов).
fn rnd() -> f64 {
    let mut b = [0u8; 2];
    let _ = getrandom::getrandom(&mut b);
    u16::from_le_bytes(b) as f64 / 65535.0
}

impl Conn {
    /// Состояние дополнительной руки не входит в окно протокола 47.
    pub fn offhand_sync(&self) {
        if !self.offhand_client { return; }
        let mut b = Buf::packet(0x3F);
        b.string("MC189|OffHand");
        match self.inv.offhand {
            Some((id, count, damage, x)) => { b.i16(id).u8(count).i16(damage).i64(x as i64); }
            None => { b.i16(-1); }
        }
        self.send(b.take());
    }

    pub fn survival(&self) -> bool {
        self.gamemode == 0 || self.gamemode == 2
    }

    /// Инвентарь изменился на сервере: отправить окно целиком, курсор и копию — в Player (сохранение, снаряжение для других).
    pub fn inv_changed(&mut self) {
        self.craft_refresh();
        self.send(window_items(&self.inv));
        self.send(set_slot(-1, -1, self.inv.cursor));
        self.mirror_inv(true);
        self.offhand_sync();
        if self.table.is_some() {
            self.table_sync();
        }
        if self.furnace.is_some() {
            self.furnace_sync();
        }
        if self.repair.is_some() {
            self.repair_sync();
        }
        if self.chest.is_some() {
            self.chest_sync();
        }
    }

    /// Копия инвентаря в общий список игроков; equip — разослать другим, что в руке и надето.
    pub fn mirror_inv(&mut self, equip: bool) {
        let me = self.eid;
        let (pk, slots) = {
            let mut ps = self.sh.players.lock().unwrap();
            let Some(p) = ps.get_mut(&me) else { return };
            // записи ячеек от модулей — сначала в свой инвентарь, иначе копия их затрёт
            let slots = crate::modules::apply_slots(&mut p.pending, &mut self.inv);
            p.inv = self.inv.clone();
            p.held = self.held;
            p.health = self.health;
            (if equip || !slots.is_empty() { Some(equipment(me, p)) } else { None }, slots)
        };
        for b in slots {
            self.send(b);
        }
        if let Some(pk) = pk {
            for b in pk {
                self.sh.broadcast_world(self.wid, b, Some(me));
            }
            self.sh.broadcast_world(self.wid, offhand_equipment(me, self.inv.offhand), Some(me));
        }
    }

    /// Очередь модулей (modules::Pending): записи ячеек и урон. Зовётся после каждого пакета клиента.
    pub fn module_inbox(&mut self) {
        let mut cmds: Vec<String> = Vec::new();
        let (mut locks, mut zone, mut select) = (None, None, Vec::new());
        let dmg: Vec<(f32, String)> = {
            let mut ps = self.sh.players.lock().unwrap();
            let Some(p) = ps.get_mut(&self.eid) else { return };
            if p.pending.is_empty() {
                drop(ps);
                return self.locks_fix(false);
            }
            let all = std::mem::take(&mut p.pending);
            let (mut d, mut rest) = (Vec::new(), Vec::new());
            for op in all {
                match op {
                    crate::modules::Pending::Damage(a, w) => d.push((a, w)),
                    crate::modules::Pending::Command(c) => cmds.push(c),
                    crate::modules::Pending::Locks(l) => locks = Some(l),
                    crate::modules::Pending::Zone(z) => zone = Some(z),
                    crate::modules::Pending::Select(a, b) => select.push((a, b)),
                    s => rest.push(s),
                }
            }
            p.pending = rest;
            d
        };
        self.mirror_inv(false); // записи ячеек
        let fresh = locks.is_some();
        if let Some(l) = locks {
            self.locks = l;
        }
        self.locks_fix(fresh);
        if let Some(z) = zone {
            self.zone_apply(z);
        }
        if !select.is_empty() {
            let p = |v: [i32; 3]| (v[0], v[1], v[2]);
            for (a, b) in select {
                self.edit.pos1 = a.map(p).or(self.edit.pos1);
                self.edit.pos2 = b.map(p).or(self.edit.pos2);
            }
            self.edit_selection_sync();
        }
        for (a, why) in dmg {
            self.damage(a, &why);
        }
        // команды модулей от имени игрока (run_command, ABI 4) — с его правами
        for c in cmds {
            self.command(&c);
        }
    }

    /// Закреплённые предметы лобби — на месте? (после каждого пакета клиента). `show` — вход или новое
    /// описание: выдать в любом режиме и показать заново.
    fn locks_fix(&mut self, show: bool) {
        if self.dead || self.gamemode == 3 {
            return;
        }
        let keep = self.survival() || show; // при входе выдаём и в творческом — там их потом можно убрать
        let (changed, out) = crate::locks::fix(&mut self.inv, &self.locks, keep);
        if changed || show {
            self.inv_changed();
        }
        if !out.is_empty() {
            self.throw_items(out);
        }
    }

    /// Глаза игрока и направление взгляда — откуда летит выброшенное.
    fn throw_from(&self) -> ((f64, f64, f64), (f64, f64, f64)) {
        let (x, y, z) = self.cur_pos();
        let (yaw, pitch) = self.sh.players.lock().unwrap().get(&self.eid).map_or((0.0, 0.0), |p| (p.yaw, p.pitch));
        let (yr, pr) = ((yaw as f64).to_radians(), (pitch as f64).to_radians());
        let v = (-yr.sin() * pr.cos() * 0.3, -pr.sin() * 0.3 + 0.1, yr.cos() * pr.cos() * 0.3);
        ((x, y + 1.32, z), v)
    }

    pub fn throw_items(&mut self, items: Vec<Item>) {
        // модуль может не дать выбросить (автомат охотника «Хамелеона») — вернуть в рюкзак
        let mut kept = false;
        let (free, at) = (self.gamemode == 1, self.cur_pos());
        let items: Vec<Item> = items
            .into_iter()
            .filter(|it| !crate::locks::is(*it)) // закреплённый на землю не падает: в творческом просто исчезает
            .filter_map(|it| {
                if !crate::modules::use_item(self.eid, mc189_module_api::use_kind::DROP, crate::inventory::HOTBAR + self.held, it) {
                    if self.may(mc189_module_api::guard::DROP, at, it.0 as i32, "") {
                        return Some(it);
                    }
                    if free {
                        return None; // творческий: предмет бесконечный, возвращать незачем
                    }
                }
                kept = true;
                let left = self.inv.add(it);
                (left > 0).then_some((it.0, left, it.2, it.3))
            })
            .collect();
        if kept {
            self.inv_changed();
        }
        if items.is_empty() {
            return;
        }
        let (p, v) = self.throw_from();
        for it in items {
            self.sh.spawn_drop(self.wid, p, v, it, Some(self.eid));
        }
    }

    /// 0x0E: клик в окне игрока.
    pub fn on_click(&mut self, window: u8, slot: i16, button: u8, action: i16, mode: u8) {
        if window == crate::lobby::MENU_WIN {
            return self.menu_click(slot, button, action, mode);
        }
        // закреплённый предмет лобби (locks.rs): не взять, не переложить, не выбросить — вернуть клиенту всё как было
        let total = match window {
            0 => inventory::SLOTS,
            crate::chest::WIN => crate::chest::TOTAL,
            crate::furnace::WIN => 39,
            crate::repair::WIN => 41,
            _ => 46, // верстак
        };
        if crate::locks::click_hits(&self.inv, window, total, slot, button, mode) {
            self.send(Buf::packet(0x32).u8(window).i16(action).bool(false).take());
            return self.inv_changed();
        }
        if self.table.as_ref().is_some_and(|t| t.win == window) {
            return self.table_click(slot, button, action, mode);
        }
        if self.furnace.is_some() && window == crate::furnace::WIN {
            return self.furnace_click(slot, button, action, mode);
        }
        if self.chest.is_some() && window == crate::chest::WIN {
            return self.chest_click(slot, button, action, mode);
        }
        if self.repair.is_some() && window == crate::repair::WIN {
            return self.repair_click(slot, button, action, mode);
        }
        if window != 0 {
            self.send(Buf::packet(0x32).u8(window).i16(action).bool(false).take());
            return;
        }
        if slot == 0 {
            // результат крафта 2×2: забрать (0) или скрафтить всё (1); остальное с ним не делаем
            if mode <= 1 {
                self.craft_take2(mode == 1);
            }
            self.send(Buf::packet(0x32).u8(0).i16(action).bool(true).take());
            return self.inv_changed();
        }
        let res = self.inv.click(slot, button, mode);
        self.send(Buf::packet(0x32).u8(0).i16(action).bool(true).take());
        if let Ok(c) = res {
            self.throw_items(c.dropped);
        }
        self.inv_changed();
    }

    /// Клик в меню модуля (lobby.rs): всегда отмена — клиенту обратно ячейки меню, его инвентарь и пустой курсор;
    /// модулю — событие menu_click.
    fn menu_click(&mut self, slot: i16, button: u8, action: i16, mode: u8) {
        self.send(Buf::packet(0x32).u8(crate::lobby::MENU_WIN).i16(action).bool(false).take());
        let Some((owner, id, size, items)) = crate::lobby::menu_clicked(self.eid) else {
            self.send(Buf::packet(0x2E).u8(crate::lobby::MENU_WIN).take());
            return;
        };
        self.send(items);
        // инвентарь игрока в нижней части окна: ячейки size.. = рюкзак 9..35 и хотбар 36..44
        let mut b = Buf::packet(0x30);
        b.u8(0).i16(inventory::SLOTS as i16);
        for s in self.inv.s.iter() {
            write_slot(&mut b, *s);
        }
        self.send(b.take());
        self.send(set_slot(-1, -1, None));
        crate::modules::menu_click(&owner, self.eid, &id, slot as i32, button as u32, mode as u32);
        let _ = size;
    }

    /// 0x0D: окно закрыто — курсор и сетка крафта обратно в рюкзак.
    pub fn on_close(&mut self, window: u8) {
        if window == crate::lobby::MENU_WIN {
            return crate::lobby::menu_closed_by(self.eid);
        }
        if self.table.as_ref().is_some_and(|t| t.win == window) {
            return self.close_table(false);
        }
        if self.furnace.is_some() && window == crate::furnace::WIN {
            return self.close_furnace(false);
        }
        if self.chest.is_some() && window == crate::chest::WIN {
            return self.close_chest(false);
        }
        if self.repair.is_some() && window == crate::repair::WIN {
            return self.close_repair(false);
        }
        if window == 0 {
            let d = self.inv.close();
            self.throw_items(d);
            self.inv_changed();
        }
    }

    /// 0x10 (творческий режим): клиент сам кладёт предмет в ячейку; -1 — выбросил из творческого меню.
    pub fn on_creative_slot(&mut self, slot: i16, item: Option<Item>) {
        if self.gamemode != 1 {
            self.inv_changed(); // в выживании так нельзя — вернуть как было
            return;
        }
        // x (редкость, свойства) — только у своих инструментов и голов с картинкой; у материалов и прочего — 0, иначе не сложатся в стопку
        let item = item.map(|i| {
            let tool = crate::items::get().def(i.0).is_some_and(|d| d.tool.is_some());
            let head = i.0 == crate::heads::ITEM && i.2 == crate::heads::PLAYER; // x — картинка головы (heads.rs)
            if tool || head || crate::locks::is(i) { i } else { (i.0, i.1, i.2, 0) }
        });
        if slot == -1 {
            if let Some(it) = item {
                self.throw_items(vec![it]);
            }
        } else if (0..inventory::SLOTS as i16).contains(&slot) {
            self.inv.s[slot as usize] = item.filter(|i| i.0 > 0 && i.1 > 0);
            self.mirror_inv(true);
        }
    }

    /// 0x07 статус 3/4: выбросить из руки стопку или одну.
    pub fn drop_held(&mut self, all: bool) {
        let slot = HOTBAR + self.held;
        if self.survival() && self.inv.s[slot].is_some_and(crate::locks::is) {
            return self.inv_changed();
        }
        if let Some(it) = self.inv.take(slot, if all { 64 } else { 1 }) {
            self.throw_items(vec![it]);
        }
        self.inv_changed();
    }

    /// Добыча из блока (x, y, z) — на землю.
    pub fn spawn_block_drops(&self, x: i32, y: i32, z: i32, items: Vec<Item>) {
        for it in items {
            let v = ((rnd() - 0.5) * 0.2, 0.2, (rnd() - 0.5) * 0.2);
            self.sh.spawn_drop(self.wid, (x as f64 + 0.5, y as f64 + 0.25, z as f64 + 0.5), v, it, None);
        }
    }

    /// Поставил блок в выживании — одна штука из руки.
    pub fn consume_held(&mut self) {
        self.inv.take(HOTBAR + self.held, 1);
        self.inv_changed();
    }

    /// Подобрать предметы рядом (после движения).
    pub fn pickup(&mut self) {
        if self.dead || self.gamemode == 3 {
            return;
        }
        let (x, y, z) = self.cur_pos();
        let me = self.eid;
        let near: Vec<(i32, Item)> = self
            .sh
            .drops
            .lock()
            .unwrap()
            .iter()
            .filter(|(_, d)| d.pickable(me, self.wid, x, y, z))
            .map(|(e, d)| (*e, d.item))
            .collect();
        if near.is_empty() || !self.may(mc189_module_api::guard::PICKUP, (x, y, z), near[0].1 .0 as i32, "") {
            return;
        }
        let mut got = false;
        for (e, it) in near {
            // место в инвентаре есть? (пробуем на копии: сначала забрать с земли — вдруг успел другой игрок)
            let mut inv = self.inv.clone();
            let left = inv.add(it);
            if left == it.1 {
                continue; // некуда
            }
            {
                let mut ds = self.sh.drops.lock().unwrap();
                match ds.get_mut(&e) {
                    Some(d) if d.item == it && left > 0 => d.item.1 = left,
                    Some(d) if d.item == it => {
                        ds.remove(&e);
                    }
                    _ => continue, // успел другой
                }
            }
            self.inv = inv;
            got = true;
            if left > 0 {
                // забрал часть: остаток лежит дальше
                let mut m = Buf::packet(0x1C);
                m.varint(e).u8((5 << 5) | 10);
                write_slot(&mut m, Some((it.0, left, it.2, it.3)));
                m.u8(0x7F);
                self.sh.broadcast_world(self.wid, m.take(), None);
            } else {
                self.sh.broadcast_world(self.wid, Buf::packet(0x0D).varint(e).varint(me).take(), None);
                self.sh.broadcast_world(self.wid, destroy(&[e]), None);
            }
        }
        if got {
            self.inv_changed();
        }
    }

    /// Предметы на земле этого мира — новому зрителю (вход, переход между мирами).
    pub fn send_drops(&self) {
        let ds: Vec<(i32, Drop)> = self.sh.drops.lock().unwrap().iter().filter(|(_, d)| d.wid == self.wid).map(|(e, d)| (*e, d.clone())).collect();
        let (mx, _, mz) = self.cur_pos();
        for (e, d) in ds {
            for b in drop_spawn(e, &d, crate::Frame::view(self.wid, self.wy, mx, mz, d.x, d.z), (0.0, 0.0, 0.0)) {
                self.send(b);
            }
        }
    }

    /// Окно по высоте сдвинулось — предметы на земле переставить (их Y у клиента считается от окна).
    pub fn reposition_drops(&self) {
        let (mx, _, mz) = self.cur_pos();
        self.drops_to((mx, mz), |_, _| true);
    }

    /// Замкнутый мир: я ушёл из old в new — переставить предметы, чей ближайший образ сменился.
    pub fn rewrap_drops(&self, old: (f64, f64), new: (f64, f64)) {
        let wid = self.wid;
        self.drops_to(new, |x, z| crate::wrap::image_moved(wid, old, new, (x, z)));
    }

    /// Предметы этого мира (отобранные which по x, z) — в образ у me и окно по высоте (0x18).
    fn drops_to(&self, me: (f64, f64), which: impl Fn(f64, f64) -> bool) {
        let ds: Vec<(i32, f64, f64, f64)> = self.sh.drops.lock().unwrap().iter().filter(|(_, d)| d.wid == self.wid && which(d.x, d.z)).map(|(e, d)| (*e, d.x, d.y, d.z)).collect();
        let (mx, mz) = me;
        for (e, x, y, z) in ds {
            let f = crate::Frame::view(self.wid, self.wy, mx, mz, x, z);
            self.send(Buf::packet(0x18).varint(e).i32(fixed(f.x(x))).i32(fixed(f.y(y))).i32(fixed(f.z(z))).i8(0).i8(0).bool(false).take());
        }
    }

    // ---------- здоровье ----------

    pub fn send_health(&self) {
        self.send(Buf::packet(0x06).f32(self.health).varint(20).f32(5.0).take());
    }

    /// Урон (только в выживании); дошло до нуля — смерть.
    pub fn damage(&mut self, amount: f32, why: &str) {
        if !self.survival() || self.dead || amount <= 0.0 || self.god() {
            return;
        }
        let floor = if self.immortal() { 1f32.min(self.health) } else { 0.0 };
        self.health = (self.health - amount).max(floor);
        self.regen_at = Instant::now();
        self.send_health();
        self.sh.broadcast_world(self.wid, Buf::packet(0x1A).i32(self.eid).i8(2).take(), None);
        if self.health <= 0.0 {
            self.die(why);
        } else {
            self.mirror_inv(false);
            // выносливость: пережитый урон — 4 опыта за единицу (предел 200 в минуту — skills.rs)
            if !crate::modules::hits_claimed() && !self.immortal() { // не в мини-режиме
                self.sh.add_xp(self.eid, "endurance", (amount * 4.0).round() as u64);
            }
        }
    }

    /// Бессмертный (модуль, ABI 7): здоровье не опускается ниже 1.
    fn immortal(&self) -> bool {
        self.sh.players.lock().unwrap().get(&self.eid).is_some_and(|p| p.immortal)
    }

    fn die(&mut self, why: &str) {
        self.close_table(true);
        self.dead = true;
        self.air_top = None;
        self.ship_drop();
        // добыча выпадает на месте смерти, снаряжение и надетая броня остаются
        self.respawn_at = self.zone_fx.respawn;
        let loot = if self.zone_fx.has(mc189_module_api::zone::KEEP_INV) { Vec::new() } else { self.inv.death_loot() };
        let (x, y, z) = self.cur_pos();
        for it in loot {
            let v = ((rnd() - 0.5) * 0.4, 0.25, (rnd() - 0.5) * 0.4);
            self.sh.spawn_drop(self.wid, (x, y + 0.5, z), v, it, None);
        }
        self.inv_changed();
        self.sh.broadcast_world(self.wid, Buf::packet(0x1A).i32(self.eid).i8(3).take(), Some(self.eid));
        let name = self.name.clone();
        self.sh.broadcast_chat(&format!("§7{name} {why}"));
    }

    /// 0x16 «Возродиться»: на станцию-хаб, полное здоровье.
    pub fn respawn(&mut self) {
        if !self.dead {
            return;
        }
        self.dead = false;
        self.health = self.max_health();
        // новый игрок у клиента (тот же мир — чанки остаются)
        self.send(Buf::packet(0x07).i32(0).u8(1).u8(self.gamemode).string("flat").take());
        self.send(self.abilities());
        let me = self.eid;
        self.sh.broadcast_world(self.wid, destroy(&[me]), Some(me));
        let before = self.wid;
        match self.respawn_at.take() {
            Some([x, y, z, yaw]) => self.teleport_world(x, y, z, yaw as f32, 0.0), // своё место возрождения региона
            None => self.go_hub(),
        }
        if self.wid == before {
            // в том же мире — другим заново показать игрока на новом месте
            let pk: Vec<(crate::UnboundedSender<crate::Out>, Vec<Vec<u8>>)> = {
                let ps = self.sh.players.lock().unwrap();
                match ps.get(&me) {
                    Some(mep) => ps
                        .iter()
                        .filter(|(id, p)| **id != me && p.wid == self.wid)
                        .map(|(_, p)| (p.tx.clone(), std::iter::once(crate::spawn_player(me, mep, p.view(mep.x, mep.z))).chain(equipment(me, mep)).collect()))
                        .collect(),
                    None => vec![],
                }
            };
            for (tx, bs) in pk {
                for b in bs {
                    send(&tx, b);
                }
            }
        }
        let parts = self.sh.players.lock().unwrap().get(&me).map_or(0x7F, |p| p.parts);
        self.send(crate::parts_meta(me, parts));
        // новый игрок у клиента — бонусы навыков заново (максимум здоровья до 0x06, спешка)
        self.sh.skill_effects(me);
        self.zone_resend();
        self.send_health();
        self.inv_changed();
    }

    /// Дозы излучения башни ИИ (тикер towers.rs копит их в атомике): применить все накопленные — урон не зависит
    /// от частоты пакетов. В среднем кольце излучение не опускает ниже 2 ед.; опыта выносливости нет.
    pub fn zone_tick(&mut self) {
        use std::sync::atomic::Ordering;
        self.zone.in_ship.store(self.ship.is_some(), Ordering::Relaxed);
        let now = self.zone.rad.load(Ordering::Relaxed);
        let n = now.wrapping_sub(self.rad_seen);
        self.rad_seen = now;
        if n == 0 || n > 1000 || self.dead || !self.survival() {
            return;
        }
        let k = crate::towers::zone_k(self.wid, self.zone.zone.load(Ordering::Relaxed));
        let floor = if k > 0.0 && crate::towers::ring(k) < 3 { 2.0 } else { 0.0 };
        self.damage_env(n as f32, "погиб от излучения ИИ", floor);
    }

    /// Урон средой (излучение): без опыта выносливости; floor — ниже не опускать (0 — может убить).
    pub fn damage_env(&mut self, amount: f32, why: &str, floor: f32) {
        if !self.survival() || self.dead || amount <= 0.0 || self.god() {
            return;
        }
        let floor = if self.immortal() { floor.max(1.0) } else { floor };
        let target = (self.health - amount).max(floor.min(self.health)).max(0.0);
        if target >= self.health {
            return;
        }
        self.health = target;
        self.regen_at = Instant::now();
        self.send_health();
        self.sh.broadcast_world(self.wid, Buf::packet(0x1A).i32(self.eid).i8(2).take(), None);
        if self.health <= 0.0 {
            self.die(why);
        } else {
            self.mirror_inv(false);
        }
    }

    /// Каждый пакет: восстановление здоровья (голода нет — просто со временем).
    pub fn regen(&mut self) {
        if self.dead {
            return;
        }
        // заражённая зона (среднее и внутреннее кольцо): не восстанавливается
        if crate::towers::zone_k(self.wid, self.zone.zone.load(std::sync::atomic::Ordering::Relaxed)) >= 0.3 {
            self.regen_at = Instant::now();
            return;
        }
        if self.zone_fx.has(mc189_module_api::zone::NO_REGEN) {
            self.regen_at = Instant::now();
            return;
        }
        let max = self.max_health();
        if self.health > max {
            // выносливость понизили (сброс навыков) — здоровье до нового максимума
            self.health = max;
            self.send_health();
            self.mirror_inv(false);
            return;
        }
        if self.health >= max || self.regen_at.elapsed() < REGEN_EVERY {
            return;
        }
        self.regen_at = Instant::now();
        self.health = (self.health + 1.0).min(max);
        self.send_health();
        self.mirror_inv(false);
    }

    /// Падение: высшая точка в воздухе → при касании земли урон (высота − 3).
    pub fn fall(&mut self, y: f64, on_ground: bool) {
        if !self.survival() || self.dead || self.ship.is_some() || !FALL.load(std::sync::atomic::Ordering::Relaxed) {
            self.air_top = None;
            return;
        }
        // вода, лестница, лоза, паутина гасят падение
        let (x, _, z) = self.cur_pos();
        let b = self.sh.worlds[self.wid].lock().unwrap().get(x.floor() as i32, y.floor() as i32, z.floor() as i32) >> 4;
        if matches!(b, 8 | 9 | 10 | 11 | 30 | 65 | 106) {
            self.air_top = None;
            return;
        }
        if on_ground {
            let soft = std::mem::take(&mut self.soft_land) || self.zone_fx.has(mc189_module_api::zone::NO_FALL) || self.zone_fx.fly == Some(true);
            if let Some(top) = self.air_top.take().filter(|_| !soft) {
                let d = (top - y - 3.0).ceil();
                if d > 0.0 {
                    self.damage(d as f32, "разбился");
                }
            }
        } else {
            self.air_top = Some(self.air_top.map_or(y, |t| t.max(y)));
        }
    }
}
