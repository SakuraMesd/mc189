//! Что выпадает из сломанного блока (выживание) — как у игры 1.8 для обычных блоков, свои блоки — сами собой.
//! И предметы на земле: сервер помнит их место и время, клиенты сами считают их падение.
use crate::inventory::Item;
use crate::world::BlockState;

/// Предметы из блока `b` (id << 4 | meta), сломанного в выживании.
pub fn drops(b: BlockState) -> Vec<Item> {
    let id = (b >> 4) as i16;
    let meta = (b & 15) as i16;
    let one = |id: i16, d: i16| vec![(id, 1, d, 0)];
    let n = |id: i16, k: u8, d: i16| vec![(id, k, d, 0)];
    match id {
        0 | 7 | 8..=11 | 34 | 36 | 51 | 52 | 90 | 119 | 120 | 137 | 166 | 210 | 211 => vec![], // воздух, бедрок, жидкости, огонь, порталы…
        1 => one(if meta == 0 { 4 } else { 1 }, meta),          // камень → булыжник, гранит и т.п. — сами
        2 | 60 | 110 => one(3, 0),                              // трава, грядка, мицелий → земля
        16 => one(263, 0),                                      // уголь
        21 => n(351, 5, 4),                                     // лазурит
        56 => one(264, 0),                                      // алмаз
        73 | 74 => n(331, 4, 0),                                // редстоун
        129 => one(388, 0),                                     // изумруд
        153 => one(406, 0),                                     // кварц
        89 => n(348, 3, 0),                                     // светокамень → пыль
        82 => n(337, 4, 0),                                     // глина → комки
        78 => one(332, 0),                                      // слой снега
        80 => n(332, 4, 0),                                     // снег
        18 | 161 | 20 | 102 | 95 | 160 | 79 | 174 | 31 | 32 | 106 => vec![], // листва, стекло, лёд, трава, лоза
        13 => one(13, 0),
        17 | 162 => one(id, meta & 3),                          // бревно: без оси
        43 => n(44, 2, meta & 7),                               // двойной полублок → два
        125 => n(126, 2, meta & 7),
        181 => n(182, 2, 0),
        44 | 126 => one(id, meta & 7),
        182 => one(182, 0),
        26 => one(355, 0),                                      // кровать
        55 => one(331, 0),                                      // провод
        59 => one(295, 0),                                      // пшеница → семена
        63 | 68 => one(323, 0),                                 // табличка
        64 => one(324, 0),                                      // деревянная дверь
        71 => one(330, 0),                                      // железная дверь
        193..=197 => one([427, 428, 429, 430, 431][(id - 193) as usize], 0), // двери из древесины 1.8
        62 => one(61, 0),                                       // печь
        75 | 76 => one(76, 0),                                  // редстоун-факел
        83 => one(338, 0),                                      // тростник
        92 => vec![],                                           // торт
        93 | 94 => one(356, 0),                                 // повторитель
        149 | 150 => one(404, 0),                               // компаратор
        115 => one(372, 0),                                     // адский нарост
        117 => one(379, 0),                                     // варочная стойка
        118 => one(380, 0),                                     // котёл
        124 => one(123, 0),                                     // лампа
        127 => one(351, 3),                                     // какао
        132 => one(287, 0),                                     // растяжка → нить
        140 => one(390, 0),                                     // цветочный горшок
        141 => one(391, 0),                                     // морковь
        142 => one(392, 0),                                     // картофель
        144 => one(397, 0),                                     // голова
        104 | 105 => vec![],                                    // стебли
        178 => one(151, 0),                                     // датчик света
        155 => one(155, if meta >= 2 { 2 } else { meta }),      // кварц: колонна без оси
        // блоки с вариантами (шерсть, доски, ковры…): вариант = meta
        3 | 5 | 6 | 12 | 19 | 24 | 35 | 38 | 97 | 98 | 139 | 159 | 168 | 171 | 179 => one(id, if id == 6 { meta & 7 } else { meta }),
        175 => one(175, meta & 7),
        1..=255 => one(id, 0), // остальные обычные — сами собой без поворота
        _ if crate::signs::item_of(id as u16).is_some() => one(crate::signs::item_of(id as u16).unwrap() as i16, 0), // настенная → предмет таблички
        _ => match crate::blocks::get(id as u16) {
            // свои блоки: двойной полублок — два, двухэтажное растение и дверь — одна (вторую половинку ломаем без выпадения)
            Some(d) if d.kind == crate::blocks::Kind::Slab && meta == 2 => n(id, 2, 0),
            Some(_) => one(id, 0),
            None => vec![],
        },
    }
}

/// Предмет на земле.
#[derive(Clone, Debug)]
pub struct Drop {
    pub wid: usize,
    pub x: f64,
    pub y: f64,
    pub z: f64,
    pub item: Item,
    /// когда появился и кто выбросил (своё выброшенное подбирается не сразу)
    pub born: std::time::Instant,
    pub thrower: Option<i32>,
    /// полёт: скорость (блоков за тик) и лежит ли уже — считает сервер (step), как клиент у себя
    pub vel: [f64; 3],
    pub rest: bool,
}

/// Полуширина рамки предмета (0,25 × 0,25 × 0,25, y — низ).
const R: f64 = 0.125;

/// Один тик полёта предмета — как EntityItem клиента 1.8: тяжесть, столкновения по осям, трение. boxes — что мешает
/// в рамке (мировые коробки).
pub fn step(p: &mut [f64; 3], v: &mut [f64; 3], boxes: &dyn Fn([f64; 6]) -> Vec<[f64; 6]>) -> bool {
    v[1] -= 0.04;
    let want = *v;
    let mut b = [p[0] - R, p[1], p[2] - R, p[0] + R, p[1] + 2.0 * R, p[2] + R];
    let mut all = b;
    for a in 0..3 {
        if want[a] < 0.0 {
            all[a] += want[a];
        } else {
            all[a + 3] += want[a];
        }
    }
    let solid = boxes(all);
    let mut hit = [false; 3];
    for a in [1, 0, 2] {
        let (o, q) = ((a + 1) % 3, (a + 2) % 3);
        let mut d = want[a];
        for s in &solid {
            if b[o] >= s[o + 3] || b[o + 3] <= s[o] || b[q] >= s[q + 3] || b[q + 3] <= s[q] {
                continue;
            }
            if d > 0.0 && b[a + 3] <= s[a] + 1e-7 {
                d = d.min((s[a] - b[a + 3]).max(0.0));
            } else if d < 0.0 && b[a] >= s[a + 3] - 1e-7 {
                d = d.max((s[a + 3] - b[a]).min(0.0));
            }
        }
        hit[a] = d != want[a];
        b[a] += d;
        b[a + 3] += d;
    }
    *p = [b[0] + R, b[1], b[2] + R];
    let ground = hit[1] && want[1] < 0.0;
    for a in 0..3 {
        if hit[a] {
            v[a] = 0.0;
        }
    }
    let f = if ground { 0.6 * 0.98 } else { 0.98 };
    v[0] *= f;
    v[1] *= 0.98;
    v[2] *= f;
    ground
}

/// Коробки блоков мира в рамке a.
pub fn solids(w: &crate::world::World, a: [f64; 6]) -> Vec<[f64; 6]> {
    let mut out = Vec::new();
    let f = |v: f64| v.floor() as i32;
    for y in f(a[1]) - 1..=f(a[4]) {
        for x in f(a[0])..=f(a[3]) {
            for z in f(a[2])..=f(a[5]) {
                crate::modules::block_boxes(w.get(x, y, z), |dx, dy, dz| w.get(x + dx, y + dy, z + dz), |c| {
                    out.push([x as f64 + c[0], y as f64 + c[1], z as f64 + c[2], x as f64 + c[3], y as f64 + c[4], z as f64 + c[5]])
                });
            }
        }
    }
    out
}

/// Сколько лежит предмет (как у игры — 5 минут).
pub const LIFETIME: std::time::Duration = std::time::Duration::from_secs(300);

impl Drop {
    /// Можно ли подобрать игроку `eid` в точке (x, y ног, z).
    pub fn pickable(&self, eid: i32, wid: usize, x: f64, y: f64, z: f64) -> bool {
        let age = self.born.elapsed().as_millis();
        let wait = if self.thrower == Some(eid) { 1500 } else { 400 };
                // замкнутый мир планеты: предмет хранится канонически, игрок — где угодно (кратчайшая разность)
        let (dx, dz) = (crate::wrap::delta(wid, self.x, x), crate::wrap::delta(wid, self.z, z));
        // рамка игрока, раздутая на 1 / 0,5 / 1, касается рамки предмета — как в игре
        wid == self.wid && age >= wait && dx.abs() <= 1.425 && dz.abs() <= 1.425 && self.y >= y - 0.75 && self.y <= y + 2.3
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Выброшенное летит, падает на пол и останавливается у стены — там его и подбирают.
    #[test]
    fn thrown_item_lands() {
        let world = |a: [f64; 6]| [[-50.0, -1.0, -50.0, 50.0, 0.0, 50.0], [3.0, 0.0, -50.0, 4.0, 9.0, 50.0]].into_iter().filter(|s: &[f64; 6]| (0..3).all(|i| a[i] < s[i + 3] && a[i + 3] > s[i])).collect::<Vec<_>>();
        let (mut p, mut v) = ([0.0, 1.32, 0.0], [0.0, 0.1, 0.3]);
        for _ in 0..80 {
            step(&mut p, &mut v, &world);
        }
        assert!(p[1].abs() < 1e-9 && p[2] > 2.0 && p[2] < 4.5 && v[2].abs() < 0.001, "{p:?} {v:?}");
        let (mut p, mut v) = ([2.0, 1.32, 0.0], [0.3, 0.1, 0.0]);
        for _ in 0..80 {
            step(&mut p, &mut v, &world);
        }
        assert!((p[0] - 2.875).abs() < 1e-9 && p[1].abs() < 1e-9, "{p:?}");
    }

    #[test]
    fn vanilla_drops() {
        assert_eq!(drops(1 << 4), vec![(4, 1, 0, 0)]);
        assert_eq!(drops((1 << 4) | 1), vec![(1, 1, 1, 0)]);
        assert_eq!(drops(2 << 4), vec![(3, 1, 0, 0)]);
        assert_eq!(drops((17 << 4) | 9), vec![(17, 1, 1, 0)]);
        assert_eq!(drops((35 << 4) | 14), vec![(35, 1, 14, 0)]);
        assert_eq!(drops((53 << 4) | 3), vec![(53, 1, 0, 0)]);
        assert!(drops(18 << 4).is_empty());
        assert_eq!(drops((43 << 4) | 3), vec![(44, 2, 3, 0)]);
    }
}
