//! Поворот и отражение блоков: куда смотрят ступеньки, двери, факелы… после поворота постройки. Все блоки 1.8.9 и свои.
//! Клиентский редактор (docs/EDITOR.md) получает отсюда готовую таблицу — правила в одном месте.
use crate::blocks::{self, Kind};
use crate::world::BlockState;

/// Что сделать: повернуть на 90° по часовой (вид сверху) или отразить по оси.
#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Turn {
    Right,
    FlipX,
    FlipY,
    FlipZ,
}

/// Стороны: 0 вниз, 1 вверх, 2 север (−z), 3 юг, 4 запад (−x), 5 восток — как EnumFacing.
fn side(t: Turn, f: u16) -> u16 {
    match (t, f) {
        (Turn::Right, 2) => 5,
        (Turn::Right, 5) => 3,
        (Turn::Right, 3) => 4,
        (Turn::Right, 4) => 2,
        (Turn::FlipX, 4) => 5,
        (Turn::FlipX, 5) => 4,
        (Turn::FlipZ, 2) => 3,
        (Turn::FlipZ, 3) => 2,
        (Turn::FlipY, 0) => 1,
        (Turn::FlipY, 1) => 0,
        _ => f,
    }
}

/// Сторона записана номером в списке list (остальные номера не трогать); нет такой стороны — оставить.
fn by(t: Turn, m: u16, list: &[u16]) -> u16 {
    let Some(&f) = list.get(m as usize) else { return m };
    list.iter().position(|x| *x == side(t, f)).map_or(m, |i| i as u16)
}

/// юг, запад, север, восток — «горизонтальный индекс» игры
const HORIZ: [u16; 4] = [3, 4, 2, 5];
const STAIRS: [u16; 4] = [5, 4, 3, 2];
const TRAP: [u16; 4] = [2, 3, 4, 5];
const DOOR: [u16; 4] = [5, 3, 4, 2];
/// факел: 0 нет, 1 восток, 2 запад, 3 юг, 4 север, 5 стоит
const TORCH: [u16; 6] = [99, 5, 4, 3, 2, 1];
const BUTTON: [u16; 6] = [0, 5, 4, 3, 2, 1];
const DIR: [u16; 6] = [0, 1, 2, 3, 4, 5];

/// Поворот на 16 положений: 0 — юг, по часовой.
fn rot16(t: Turn, m: u16) -> u16 {
    match t {
        Turn::Right => (m + 4) & 15,
        Turn::FlipX => (16 - m) & 15,
        Turn::FlipZ => (24 - m) & 15,
        Turn::FlipY => m,
    }
}

/// Девять клеток 3×3 (шляпка большого гриба): 1 — северо-запад, 2 — север … 9 — юго-восток.
fn nine(t: Turn, m: u16) -> u16 {
    if !(1..=9).contains(&m) {
        return m;
    }
    let (x, z) = ((m - 1) % 3, (m - 1) / 3);
    let (x, z) = match t {
        Turn::Right => (2 - z, x),
        Turn::FlipX => (2 - x, z),
        Turn::FlipZ => (x, 2 - z),
        Turn::FlipY => (x, z),
    };
    z * 3 + x + 1
}

/// Рельсы: 0 север–юг, 1 восток–запад, 2…5 подъём на восток, запад, север, юг, 6…9 углы ЮВ, ЮЗ, СЗ, СВ.
fn rail(t: Turn, m: u16, curved: bool) -> u16 {
    let (bit, r) = if curved { (0, m) } else { (m & 8, m & 7) };
    let n = match r {
        0 | 1 => if t == Turn::Right { r ^ 1 } else { r },
        2..=5 => by(t, r - 2, &[5, 4, 2, 3]) + 2,
        6..=9 if curved => match t {
            Turn::Right => 6 + (r - 6 + 1) % 4,
            Turn::FlipX => [7, 6, 9, 8][r as usize - 6],
            Turn::FlipZ => [9, 8, 7, 6][r as usize - 6],
            Turn::FlipY => r,
        },
        _ => r,
    };
    bit | n
}

fn lever(t: Turn, m: u16) -> u16 {
    let r = m & 7;
    (m & 8)
        | match (t, r) {
            (_, 1..=4) => by(t, r, &TORCH),
            (Turn::Right, 5) => 6,
            (Turn::Right, 6) => 5,
            (Turn::Right, 0) => 7,
            (Turn::Right, 7) => 0,
            (Turn::FlipY, 5) => 7,
            (Turn::FlipY, 7) => 5,
            (Turn::FlipY, 6) => 0,
            (Turn::FlipY, 0) => 6,
            _ => r,
        }
}

fn vine(t: Turn, m: u16) -> u16 {
    (0..4).filter(|i| m & (1 << i) != 0).map(|i| 1 << HORIZ.iter().position(|f| *f == side(t, HORIZ[i])).unwrap()).sum()
}

fn vanilla(t: Turn, id: u16, m: u16) -> u16 {
    let y = t == Turn::FlipY;
    let low = |list: &[u16], mask: u16| (m & !mask) | by(t, m & mask, list);
    match id {
        53 | 67 | 108 | 109 | 114 | 128 | 134 | 135 | 136 | 156 | 163 | 164 | 180 => low(&STAIRS, 3) ^ if y { 4 } else { 0 },
        44 | 126 | 182 if y => m ^ 8,
        17 | 162 | 170 if t == Turn::Right => match m & 12 {
            4 => (m & 3) | 8,
            8 => (m & 3) | 4,
            _ => m,
        },
        155 if t == Turn::Right => match m {
            3 => 4,
            4 => 3,
            x => x,
        },
        50 | 75 | 76 => by(t, m, &TORCH),
        77 | 143 => low(&BUTTON, 7),
        69 => lever(t, m),
        54 | 61 | 62 | 65 | 68 | 130 | 146 | 177 => by(t, m, &DIR),
        23 | 29 | 33 | 34 | 154 | 158 => low(&DIR, 7),
        86 | 91 | 93 | 94 | 149 | 150 | 120 | 127 | 131 | 145 => low(&HORIZ, 3),
        26 | 107 | 183..=187 => low(&HORIZ, 3),
        96 | 167 => low(&TRAP, 3) ^ if y { 8 } else { 0 },
        64 | 71 | 193..=197 => door(t, m, &DOOR),
        27 | 28 | 157 => rail(t, m, false),
        66 => rail(t, m, true),
        106 => vine(t, m),
        63 | 176 => rot16(t, m),
        99 | 100 => nine(t, m),
        144 => by(t, m, &DIR),
        175 if y => m, // двойное растение вверх ногами не растёт
        _ => m,
    }
}

/// Дверь: сторона — у нижней половинки, петли — у верхней (в зеркале они с другой стороны).
fn door(t: Turn, m: u16, list: &[u16; 4]) -> u16 {
    if m & 8 == 0 {
        (m & !3) | by(t, m & 3, list)
    } else if matches!(t, Turn::FlipX | Turn::FlipZ) {
        m ^ 1
    } else {
        m
    }
}

pub fn turn(t: Turn, b: BlockState) -> BlockState {
    let (id, m) = (b >> 4, b & 15);
    let y = t == Turn::FlipY;
    let n = match blocks::get(id).map(|d| d.kind) {
        None => vanilla(t, id, m),
        Some(Kind::Stairs) => (m & !3 | by(t, m & 3, &STAIRS)) ^ if y { 4 } else { 0 },
        Some(Kind::Pillar) if t == Turn::Right => match m {
            1 => 2,
            2 => 1,
            x => x,
        },
        Some(Kind::Facing) => by(t, m, &HORIZ),
        Some(Kind::Gate) => (m & !3) | by(t, m & 3, &HORIZ),
        Some(Kind::Trapdoor) => ((m & !3) | by(t, m & 3, &TRAP)) ^ if y { 8 } else { 0 },
        Some(Kind::Door) => door(t, m, &DOOR), // свои двери — тот же класс игры, что и деревянная
        Some(Kind::Button) => (m & 8) | by(t, m & 7, &BUTTON),
        Some(Kind::Torch) => by(t, m, &TORCH),
        Some(Kind::Dir | Kind::DirH) => by(t, m, &DIR),
        Some(Kind::Fan) if !y => by(t, m, &DIR),
        Some(Kind::Slab) if y && m < 2 => m ^ 1,
        Some(Kind::Lantern) if y => m ^ 1,
        Some(Kind::Rot16) => rot16(t, m),
        _ => m,
    };
    id << 4 | n
}

/// Таблица для клиента: у кого что-то меняется — состояние, после поворота, отражений по x, y, z (u16 BE), сжатая zlib.
pub fn table() -> &'static [u8] {
    static T: std::sync::OnceLock<Vec<u8>> = std::sync::OnceLock::new();
    T.get_or_init(|| {
        use std::io::Write;
        let mut z = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::best());
        for b in 16..=u16::MAX {
            let id = b >> 4;
            if id >= 198 && blocks::get(id).is_none() {
                continue;
            }
            let v = [Turn::Right, Turn::FlipX, Turn::FlipY, Turn::FlipZ].map(|t| turn(t, b));
            if v.iter().any(|n| *n != b) {
                for n in [b, v[0], v[1], v[2], v[3]] {
                    let _ = z.write_all(&n.to_be_bytes());
                }
            }
        }
        z.finish().unwrap()
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn all() -> impl Iterator<Item = u16> {
        (16..=u16::MAX).filter(|b| b >> 4 < 198 || blocks::get(b >> 4).is_some())
    }

    #[test]
    fn four_turns_and_two_flips_are_nothing() {
        for b in all() {
            let r = |x| turn(Turn::Right, x);
            assert_eq!(r(r(r(r(b)))), b, "поворот {}:{}", b >> 4, b & 15);
            for t in [Turn::FlipX, Turn::FlipY, Turn::FlipZ] {
                assert_eq!(turn(t, turn(t, b)), b, "{t:?} {}:{}", b >> 4, b & 15);
            }
            // отразить по x и по z — то же, что повернуть на 180°
            assert_eq!(turn(Turn::FlipX, turn(Turn::FlipZ, b)), r(r(b)), "180° {}:{}", b >> 4, b & 15);
            assert_eq!(r(b) >> 4, b >> 4);
        }
    }

    #[test]
    fn known_blocks() {
        let s = |id: u16, m: u16| id << 4 | m;
        assert_eq!(turn(Turn::Right, s(53, 0)), s(53, 2)); // ступенька: восток → юг
        assert_eq!(turn(Turn::FlipY, s(53, 0)), s(53, 4));
        assert_eq!(turn(Turn::Right, s(50, 4)), s(50, 1)); // факел: север → восток
        assert_eq!(turn(Turn::Right, s(64, 3)), s(64, 0)); // дверь: север → восток
        assert_eq!(turn(Turn::FlipX, s(64, 8)), s(64, 9));
        assert_eq!(turn(Turn::Right, s(54, 2)), s(54, 5));
        assert_eq!(turn(Turn::Right, s(17, 5)), s(17, 9));
        assert_eq!(turn(Turn::FlipX, s(106, 2)), s(106, 8)); // лоза: запад → восток
        assert_eq!(turn(Turn::Right, s(66, 2)), s(66, 5)); // подъём: восток → юг
        assert_eq!(turn(Turn::Right, s(66, 6)), s(66, 7));
        assert_eq!(turn(Turn::Right, s(1, 3)), s(1, 3));
        assert!(table().len() > 1000);
    }
}
