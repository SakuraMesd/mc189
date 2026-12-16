//! Куда и каким боком встанет блок (docs/PLACING.md). Клиент показывает свой блок сразу, не дожидаясь сервера, — поэтому сервер обязан
//! решить то же самое, что код игры. Справочники сняты с самой игры (loader/src-mc/Mc189Placing.java): states.txt — на что можно
//! опереться, placing.txt — вариант блока по грани, половине и повороту; placing_test.txt — случайные места с ответом игры (тест).
use crate::blocks::{self, Kind};
use crate::world::{BlockState, AIR};
use std::collections::HashMap;
use std::sync::OnceLock;

pub type Pos = (i32, i32, i32);

/// Свойства блока из states.txt — номер колонки.
#[derive(Clone, Copy)]
enum P {
    Known,
    /// клик по нему ставит прямо в него (трава, вода, тонкий снег)
    Into,
    /// в эту клетку можно поставить, кликнув рядом
    Free,
    /// держит на боку кнопку, люк, лозу
    Button,
    Trapdoor,
    Vine,
    /// держит сверху
    Rail,
    Plate,
    Torch,
    Gate,
    Snow,
    Flower,
    DeadBush,
    Redstone,
    Cake,
    Mushroom,
}

fn states() -> &'static HashMap<u16, Vec<u16>> {
    static T: OnceLock<HashMap<u16, Vec<u16>>> = OnceLock::new();
    T.get_or_init(|| {
        include_str!("states.txt")
            .lines()
            .filter(|l| !l.starts_with('#'))
            .filter_map(|l| {
                let mut w = l.split(' ');
                Some((w.next()?.parse().ok()?, w.filter_map(|m| u16::from_str_radix(m, 16).ok()).collect()))
            })
            .collect()
    })
}

fn has(b: BlockState, p: P) -> bool {
    if b == AIR {
        // по воздуху игрок не кликает: значит, блок у него ещё виден, а на сервере уже исчез, — ставим рядом, как видит он
        return matches!(p, P::Known | P::Free);
    }
    states().get(&(b >> 4)).and_then(|m| m.get(p as usize)).is_some_and(|m| m >> (b & 15) & 1 == 1)
}

/// Знает ли клиент такой блок: одиночный незнакомый (0x23) его уронит, в кубе незнакомый — просто воздух.
pub fn client_knows(b: BlockState) -> bool {
    has(b, P::Known)
}

type Box6 = [f64; 6];

struct Book {
    /// варианты: грань × половина × 32 поворота; 255 — так не ставится
    tables: Vec<Vec<u8>>,
    items: HashMap<(i16, i16), (u16, usize)>,
    boxes: HashMap<u16, Box6>,
    /// блоки, которые забирают клик себе, и чем они от него становятся
    clicks: HashMap<BlockState, BlockState>,
}

fn book() -> &'static Book {
    static T: OnceLock<Book> = OnceLock::new();
    T.get_or_init(|| {
        let mut b = Book { tables: Vec::new(), items: HashMap::new(), boxes: HashMap::new(), clicks: HashMap::new() };
        for l in include_str!("placing.txt").lines() {
            let w: Vec<&str> = l.split(' ').collect();
            match w[0] {
                "T" => b.tables.push(
                    w[2..]
                        .iter()
                        .flat_map(|r| {
                            let (n, v) = r.split_once('*').unwrap();
                            std::iter::repeat_n(v.parse().unwrap_or(255), n.parse().unwrap())
                        })
                        .collect(),
                ),
                "I" => {
                    let (i, d) = w[1].split_once(':').unwrap();
                    b.items.insert((i.parse().unwrap(), d.parse().unwrap()), (w[2].parse().unwrap(), w[3].parse().unwrap()));
                }
                "A" => {
                    let id: u16 = w[1].parse().unwrap();
                    for x in &w[2..] {
                        let (m, now) = x.split_once('=').unwrap();
                        let (i, k) = now.split_once(':').unwrap();
                        b.clicks.insert(id << 4 | m.parse::<u16>().unwrap(), i.parse::<u16>().unwrap() << 4 | k.parse::<u16>().unwrap());
                    }
                }
                "B" => {
                    let v: Vec<f64> = w[2..].iter().map(|x| x.parse().unwrap()).collect();
                    b.boxes.insert(w[1].parse().unwrap(), v.try_into().unwrap());
                }
                _ => {}
            }
        }
        b
    })
}

/// Обычные блоки игры, с которыми по клику то же, что со своими того же вида.
pub fn kind(id: u16) -> Option<Kind> {
    match id {
        64 | 193..=197 => Some(Kind::Door), // железная (71) от руки не открывается
        107 | 183..=187 => Some(Kind::Gate),
        96 => Some(Kind::Trapdoor),
        77 | 143 => Some(Kind::Button),
        _ => blocks::get(id).map(|d| d.kind),
    }
}

/// Клик забирает сам блок (рядом ничего не ставится): Some(чем он стал). Забор и котёл клиент тоже «забирает», но только чтобы
/// спросить сервер — к ним ставят.
pub fn clicked(b: BlockState) -> Option<BlockState> {
    let id = b >> 4;
    if matches!(id, 85 | 113 | 118 | 188..=192) || kind(id) == Some(Kind::Fence) {
        return None;
    }
    match id {
        69 => Some(b ^ 8),
        151 => Some(178 << 4 | b & 15),
        178 => Some(151 << 4 | b & 15),
        _ => book().clicks.get(&b).copied(),
    }
}

/// Вторая половина двери, кровати и двухэтажного растения: куда от этой.
pub fn other_half(b: BlockState) -> Option<(i32, i32, i32)> {
    let id = b >> 4;
    if id == 26 {
        let (x, z) = blocks::step(b & 3);
        return Some(if b & 8 != 0 { (-x, 0, -z) } else { (x, 0, z) });
    }
    (matches!(id, 71 | 175) || matches!(kind(id), Some(Kind::Door | Kind::Tall))).then_some((0, if b & 8 != 0 { -1 } else { 1 }, 0))
}

const DOORS: [(i16, u16); 7] = [(324, 64), (330, 71), (427, 193), (428, 194), (429, 195), (430, 196), (431, 197)];
const BED: i16 = 355;
/// Полублок игры → двойной.
const SLABS: [(i16, u16); 3] = [(44, 43), (126, 125), (182, 181)];

/// Ставит ли этот предмет блок (головы и таблички — отдельно: heads.rs, signs.rs).
pub fn places(item: i16, dmg: i16) -> bool {
    (1..256).contains(&item) || blocks::get(item as u16).is_some() || item == BED || DOORS.iter().any(|d| d.0 == item) || book().items.contains_key(&(item, dmg))
}

pub struct Click<'a> {
    pub item: i16,
    pub dmg: i16,
    pub at: Pos,
    /// 0 низ, 1 верх, 2 север, 3 юг, 4 запад, 5 восток
    pub face: u8,
    pub hy: f32,
    pub yaw: f32,
    /// ноги игроков, которые могут мешать; первый — кто ставит
    pub feet: &'a [(f64, f64, f64)],
    pub get: &'a dyn Fn(i32, i32, i32) -> BlockState,
}

fn off(p: Pos, face: u8) -> Pos {
    match face {
        0 => (p.0, p.1 - 1, p.2),
        1 => (p.0, p.1 + 1, p.2),
        2 => (p.0, p.1, p.2 - 1),
        3 => (p.0, p.1, p.2 + 1),
        4 => (p.0 - 1, p.1, p.2),
        _ => (p.0 + 1, p.1, p.2),
    }
}

/// Порядок, в котором игра перебирает стороны: север, восток, юг, запад.
const AROUND: [u8; 4] = [2, 5, 3, 4];

impl Click<'_> {
    fn b(&self, p: Pos) -> BlockState {
        (self.get)(p.0, p.1, p.2)
    }

    /// Никто не стоит в рамке блока (чуть с запасом: на краю клиент и сервер могут разойтись в последнем знаке).
    fn clear(&self, p: Pos, b: Option<&Box6>) -> bool {
        let Some(b) = b else { return true };
        let (x, y, z) = (p.0 as f64, p.1 as f64, p.2 as f64);
        let (w, e) = (0.3 - 0.01, 0.01);
        !self.feet.iter().any(|&(fx, fy, fz)| fx + w > x + b[0] && fx - w < x + b[3] && fy + 1.8 - e > y + b[1] && fy + e < y + b[4] && fz + w > z + b[2] && fz - w < z + b[5])
    }

    /// Вариант из справочника для предмета, которому рядом ничего не нужно.
    fn table(&self, face: u8, t: usize) -> u8 {
        let sector = ((self.yaw as f64).rem_euclid(360.0) / 11.25) as usize % 32;
        book().tables[t][(face as usize * 2 + (self.hy > 0.5) as usize) * 32 + sector]
    }

    /// Что поставится: клетки и блоки. None — игра так не ставит.
    pub fn plan(&self) -> Option<Vec<(Pos, BlockState)>> {
        if let Some(&(_, id)) = DOORS.iter().find(|d| d.0 == self.item) {
            return self.door(id);
        }
        if self.item == BED {
            return self.bed();
        }
        let own = blocks::get(self.item as u16);
        if own.is_some_and(|d| d.kind == Kind::Door) {
            return self.door(self.item as u16);
        }
        if let Some(&(_, double)) = SLABS.iter().find(|s| s.0 == self.item) {
            if let Some(r) = self.slab(double) {
                return r;
            }
        }
        if own.is_some_and(|d| d.kind == Kind::Slab) {
            if let Some(r) = self.own_slab() {
                return Some(r);
            }
        }
        // face — куда опереться; поворот блока игра всегда берёт по грани, по которой кликнули
        let (mut at, mut face) = (self.at, self.face);
        let clicked = self.b(at);
        if self.item == 78 {
            // снег: слой на слой
            if (face != 1 || clicked >> 4 != 78) && !has(clicked, P::Into) {
                at = off(at, face);
            }
            let s = self.b(at);
            if s >> 4 == 78 && s & 7 < 7 {
                let h = (s & 7) as f64 / 8.0 + 0.125;
                if self.clear(at, Some(&[0.0, 0.0, 0.0, 1.0, h, 1.0])) {
                    return Some(vec![(at, s + 1)]);
                }
            }
        }
        // предметы, которые сами не блоки (редстоун, повторитель, торт…), заменяют меньше блоков
        let reed = self.item >= 256 && own.is_none() && self.item != 331;
        let moved = at != self.at; // снег уже отошёл к соседней клетке
        let clicked = self.b(at);
        if clicked == 78 << 4 {
            face = 1;
        } else if !(moved && clicked == AIR) && if reed { !matches!(clicked >> 4, 31 | 32 | 106) } else { !has(clicked, P::Into) } {
            at = off(at, face);
        }
        self.single(at, face)
    }

    fn single(&self, at: Pos, face: u8) -> Option<Vec<(Pos, BlockState)>> {
        if self.item == 175 {
            let up = off(at, 1);
            let ok = has(self.b(at), P::Free) && has(self.b(off(at, 0)), P::Flower) && self.b(up) == AIR;
            return ok.then(|| vec![(at, 175 << 4 | self.dmg as u16 & 7), (up, 175 << 4 | 10)]); // верх игра пишет вариантом 10
        }
        let own = blocks::get(self.item as u16).filter(|_| self.item >= 198);
        let (id, meta) = match own {
            Some(d) => (self.item as u16, blocks::place_meta(d.kind, self.face, self.hy, self.yaw)),
            None => {
                match book().items.get(&(self.item, self.dmg)) {
                    Some(&(id, t)) => (id, self.table(self.face, t) as u16),
                    // варианта нет во вкладках творчества (двойные полублоки и прочее из команд) — как есть, если клиент его знает
                    None if (1..198).contains(&self.item) && client_knows((self.item as u16) << 4 | self.dmg as u16 & 15) => (self.item as u16, self.dmg as u16 & 15),
                    None => return None,
                }
            }
        };
        if !has(self.b(at), P::Free) || !self.clear(at, book().boxes.get(&id)) {
            return None;
        }
        let shape = own.and_then(|_| blocks::shape(id)).unwrap_or("");
        let below = self.b(off(at, 0));
        // блок, к которому прислоняем: напротив грани
        let back = |f: u8| self.b(off(at, f ^ 1));
        let side = face >= 2;
        let meta = match (id, shape) {
            // факел: на стену, по которой кликнули, иначе на любую рядом, иначе на пол
            (50 | 75 | 76, _) | (_, "torch") => {
                let wall = |f: u8| [5u16, 5, 4, 3, 2, 1][f as usize];
                if side && has(back(face), P::Button) {
                    wall(face)
                } else if face == 1 && has(below, P::Torch) {
                    5
                } else if let Some(f) = AROUND.into_iter().find(|f| has(back(*f), P::Button)) {
                    wall(f)
                } else if has(below, P::Torch) {
                    5
                } else {
                    return None;
                }
            }
            (69 | 77 | 143, _) | (_, "button") => {
                if !(if face == 1 { has(below, P::Rail) } else { has(back(face), P::Button) }) {
                    return None;
                }
                meta
            }
            (65, _) => {
                if side && has(back(face), P::Button) {
                    face as u16
                } else {
                    AROUND.into_iter().find(|f| has(back(*f), P::Button))? as u16
                }
            }
            (96 | 167, _) | (_, "trapdoor") if !side || !has(back(face), P::Trapdoor) => return None,
            (131, _) if !side || !has(back(face), P::Button) => return None,
            (106, _) => match face {
                1 if has(self.b(off(at, 1)), P::Vine) => 0,
                2..=5 if has(back(face), P::Vine) => meta,
                _ => return None,
            },
            (27 | 28 | 66 | 157 | 86 | 91 | 93 | 149 | 140, _) if !has(below, P::Rail) => return None,
            (55, _) if !has(below, P::Redstone) => return None,
            (92, _) if !has(below, P::Cake) => return None,
            (70 | 72 | 147 | 148, _) | (_, "plate") if !has(below, P::Plate) => return None,
            (107 | 183..=187, _) | (_, "gate") if !has(below, P::Gate) => return None,
            (171, _) | (_, "carpet") if below == AIR => return None,
            (78, _) if !has(below, P::Snow) => return None,
            (6 | 31 | 37 | 38, _) if !has(below, P::Flower) => return None,
            (32, _) if !has(below, P::DeadBush) => return None,
            (39 | 40, _) if !has(below, P::Mushroom) => return None,
            (81, _) if !matches!(below >> 4, 12 | 81) || AROUND.iter().any(|f| has(self.b(off(at, *f)), P::Gate)) => return None,
            (83, _) => {
                let wet = || AROUND.iter().any(|f| matches!(self.b(off(off(at, 0), *f)) >> 4, 8 | 9));
                if below >> 4 != 83 && !(matches!(below >> 4, 2 | 3 | 12) && wet()) {
                    return None;
                }
                0
            }
            // выдвигается и стреляет туда, откуда смотрит игрок: вблизи — ещё и вверх-вниз
            (23 | 29 | 33 | 158, _) => {
                let (x, y, z) = self.feet[0];
                if (x - at.0 as f64).abs() < 2.0 && (z - at.2 as f64).abs() < 2.0 {
                    let eye = y + 1.62 - at.1 as f64;
                    if eye > 2.0 {
                        1
                    } else if eye < 0.0 {
                        0
                    } else {
                        meta
                    }
                } else {
                    meta
                }
            }
            (_, "tall") => {
                let up = off(at, 1);
                if !has(self.b(up), P::Free) {
                    return None;
                }
                return Some(vec![(at, id << 4), (up, id << 4 | 8)]);
            }
            _ => meta,
        };
        (meta < 16).then(|| vec![(at, id << 4 | meta)])
    }

    /// Полублок игры на такую же половинку — двойной. None — обычная установка.
    fn slab(&self, double: u16) -> Option<Option<Vec<(Pos, BlockState)>>> {
        let full = || Some(&[0.0, 0.0, 0.0, 1.0, 1.0, 1.0]);
        let mine = |s: BlockState| (s >> 4) as i16 == self.item && (s & 7) as i16 == self.dmg;
        let join = |p: Pos| Some(self.clear(p, full()).then(|| vec![(p, double << 4 | self.dmg as u16)]));
        let c = self.b(self.at);
        if mine(c) && (self.face == 1 && c & 8 == 0 || self.face == 0 && c & 8 != 0) {
            return join(self.at);
        }
        let t = off(self.at, self.face);
        if mine(self.b(t)) {
            return join(t);
        }
        None
    }

    /// Свой полублок: двойной — вариант 2. Клиент его не предсказывает (дождётся сервера), правила — как у полублока игры.
    fn own_slab(&self) -> Option<Vec<(Pos, BlockState)>> {
        let half = |s: BlockState| (s >> 4) as i16 == self.item && s & 15 < 2;
        let c = self.b(self.at);
        let t = off(self.at, self.face);
        let p = if half(c) && (self.face == 1 && c & 1 == 0 || self.face == 0 && c & 1 == 1) {
            self.at
        } else if half(self.b(t)) {
            t
        } else {
            return None;
        };
        self.clear(p, Some(&[0.0, 0.0, 0.0, 1.0, 1.0, 1.0])).then(|| vec![(p, (self.item as u16) << 4 | 2)])
    }

    fn door(&self, id: u16) -> Option<Vec<(Pos, BlockState)>> {
        if self.face != 1 {
            return None;
        }
        let at = if has(self.b(self.at), P::Into) { self.at } else { off(self.at, 1) };
        let up = off(at, 1);
        if !has(self.b(off(at, 0)), P::Rail) || !has(self.b(at), P::Free) || !has(self.b(up), P::Free) {
            return None;
        }
        // петли — как у игры: справа, если справа больше стены или слева уже дверь
        let look = blocks::horizontal(self.yaw);
        let (l, r) = (blocks::step(look + 3), blocks::step(look + 1));
        let two = |d: (i32, i32)| [self.b((at.0 + d.0, at.1, at.2 + d.1)), self.b((up.0 + d.0, up.1, up.2 + d.1))];
        let solid = |d| two(d).iter().filter(|b| has(**b, P::Button)).count() as u8;
        let door = |d| two(d).iter().any(|b| b >> 4 == id);
        let hinge = blocks::hinge_right(solid(l), solid(r), door(l), door(r));
        Some(vec![(at, id << 4 | blocks::door_lower(look)), (up, id << 4 | blocks::door_upper(hinge))])
    }

    /// Кровать: изножье у игрока, изголовье — куда он смотрит.
    fn bed(&self) -> Option<Vec<(Pos, BlockState)>> {
        if self.face != 1 {
            return None;
        }
        let foot = if has(self.b(self.at), P::Into) { self.at } else { off(self.at, 1) };
        let look = blocks::horizontal(self.yaw);
        let d = blocks::step(look);
        let head = (foot.0 + d.0, foot.1, foot.2 + d.1);
        let ok = |p: Pos| (self.b(p) == AIR || has(self.b(p), P::Into)) && has(self.b(off(p, 0)), P::Rail);
        (ok(foot) && ok(head)).then(|| vec![(foot, 26 << 4 | look), (head, 26 << 4 | 8 | look)])
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clicks_and_halves() {
        assert_eq!(clicked(93 << 4 | 3), Some(93 << 4 | 7)); // повторитель — задержка
        assert_eq!(clicked(69 << 4 | 5), Some(69 << 4 | 13));
        assert_eq!(clicked(151 << 4), Some(178 << 4));
        assert_eq!(clicked(71 << 4), Some(71 << 4)); // железная дверь клик берёт, но не открывается
        assert!(clicked(116 << 4).is_some() && clicked(1 << 4).is_none());
        assert!(clicked(85 << 4).is_none() && clicked(118 << 4).is_none()); // к забору и котлу ставят
        assert_eq!(other_half(64 << 4 | 1), Some((0, 1, 0)));
        assert_eq!(other_half(175 << 4 | 10), Some((0, -1, 0)));
        assert_eq!(other_half(26 << 4), Some((0, 0, 1))); // изножье на юг — изголовье южнее
        assert_eq!(other_half(26 << 4 | 8 | 3), Some((-1, 0, 0)));
        assert_eq!(other_half(1 << 4), None);
    }

    /// Тысячи случайных мест: сервер ставит ровно то, что поставил код игры.
    #[test]
    fn same_as_game() {
        let (mut n, mut bad) = (0, Vec::new());
        for l in include_str!("placing_test.txt").lines().filter(|l| !l.starts_with('#')) {
            let part: Vec<&str> = l.split('|').collect();
            let h: Vec<&str> = part[0].split(' ').collect();
            let (item, dmg) = h[0].split_once(':').unwrap();
            let f: Vec<f64> = part[1].split(' ').map(|x| x.parse().unwrap()).collect();
            let cell = |s: &str| -> (Pos, u16) {
                let (p, b) = s.split_once('=').unwrap();
                let p: Vec<i32> = p.split(',').map(|x| x.parse().unwrap()).collect();
                let (i, m) = b.split_once(':').unwrap();
                ((p[0], p[1], p[2]), i.parse::<u16>().unwrap() << 4 | m.parse::<u16>().unwrap())
            };
            let w: HashMap<Pos, u16> = part[2].split(' ').map(cell).collect();
            let mut want: Vec<(Pos, u16)> = if part[3] == "-" { Vec::new() } else { part[3].split(' ').map(cell).collect() };
            let get = |x: i32, y: i32, z: i32| w.get(&(x, y, z)).copied().unwrap_or(0);
            let c = Click { item: item.parse().unwrap(), dmg: dmg.parse().unwrap(), at: (0, 0, 0), face: h[1].parse().unwrap(), hy: h[2].parse().unwrap(), yaw: h[3].parse().unwrap(), feet: &[(f[0], f[1], f[2])], get: &get };
            // двойной из своих половинок собирает только сервер
            if blocks::get(c.item as u16).is_some_and(|d| d.kind == Kind::Slab) && c.own_slab().is_some() {
                continue;
            }
            // и верх своего двухэтажного растения — тоже
            if blocks::get(c.item as u16).is_some_and(|d| d.kind == Kind::Tall) {
                continue;
            }
            let mut got = c.plan().unwrap_or_default();
            got.retain(|(p, b)| get(p.0, p.1, p.2) != *b);
            got.sort();
            want.sort();
            n += 1;
            if got != want {
                bad.push(format!("{l}\n   сервер: {:?}", got.iter().map(|(p, b)| (*p, b >> 4, b & 15)).collect::<Vec<_>>()));
            }
        }
        let mut by: std::collections::BTreeMap<&str, usize> = Default::default();
        for b in &bad {
            *by.entry(b.split(' ').next().unwrap()).or_default() += 1;
        }
        assert!(bad.is_empty(), "не совпало {} из {n}: {by:?}\n{}", bad.len(), bad.iter().take(12).cloned().collect::<Vec<_>>().join("\n"));
    }
}
