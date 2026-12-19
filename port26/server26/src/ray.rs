//! Луч (raycast, module-api ABI 2) по миру 26.x: блоки — по их настоящим формам столкновения (azalea, сняты с игры),
//! игроки — коробкой 0,6×1,8 (голова — верхние 0,3). Ответ — как у сервера 1.8.9 (Hit, блок номером 1.8.9).

use azalea_physics_collision::BlockWithShape;
use mc189_module_api::Hit;

use crate::World;

pub fn cast(w: &World, wid: u32, o: [f64; 3], d: [f64; 3], max: f64, except: i32) -> Hit {
    let len = (d[0] * d[0] + d[1] * d[1] + d[2] * d[2]).sqrt();
    if !(len > 1e-9) || !max.is_finite() || max <= 0.0 {
        return Hit::default();
    }
    let d = [d[0] / len, d[1] / len, d[2] / len];
    let max = max.min(256.0);
    // игроки: ближайшая коробка на луче
    let mut best: Option<(f64, Hit)> = None;
    for id in w.player_ids() {
        if id == except {
            continue;
        }
        let Some(s) = w.seen(id).filter(|s| s.wid == wid) else { continue };
        // своя рамка (модуль, set_hitbox): прячущийся «Хамелеона» по росту и позе — только она, как у сервера 1.8.9
        if let Some(own) = crate::modules::hitbox(id) {
            if let Some(t) = ray_boxes(o, d, [s.pos.x, s.pos.y, s.pos.z], &own).filter(|t| *t <= max) {
                if best.as_ref().is_none_or(|b| t < b.0) {
                    best = Some((t, Hit { kind: Hit::PLAYER, player: id, x: o[0] + d[0] * t, y: o[1] + d[1] * t, z: o[2] + d[2] * t, dist: t, ..Default::default() }));
                }
            }
            continue;
        }
        let lo = [s.pos.x - 0.3, s.pos.y, s.pos.z - 0.3];
        let hi = [s.pos.x + 0.3, s.pos.y + 1.8, s.pos.z + 0.3];
        if let Some(t) = ray_box(o, d, lo, hi).filter(|t| *t <= max) {
            if best.as_ref().is_none_or(|b| t < b.0) {
                let y = o[1] + d[1] * t;
                best = Some((t, Hit { kind: Hit::PLAYER, player: id, head: y >= s.pos.y + 1.5, x: o[0] + d[0] * t, y, z: o[2] + d[2] * t, dist: t, ..Default::default() }));
            }
        }
    }
    // блоки: шаги по 0,02 вдоль луча, в каждой новой клетке — точное пересечение с коробками формы
    let mut last = (i32::MIN, i32::MIN, i32::MIN);
    let mut t = 0.0;
    while t <= max {
        if best.as_ref().is_some_and(|b| t > b.0) {
            break;
        }
        let p = [o[0] + d[0] * t, o[1] + d[1] * t, o[2] + d[2] * t];
        let c = (p[0].floor() as i32, p[1].floor() as i32, p[2].floor() as i32);
        if c != last {
            last = c;
            let name = w.name_at(wid, c);
            if let Some(id) = crate::blocks::get().id(&name).filter(|&i| i != 0) {
                let mut hit_t: Option<f64> = None;
                for a in boxes(id) {
                    let lo = [c.0 as f64 + a[0], c.1 as f64 + a[1], c.2 as f64 + a[2]];
                    let hi = [c.0 as f64 + a[3], c.1 as f64 + a[4], c.2 as f64 + a[5]];
                    if let Some(tt) = ray_box(o, d, lo, hi) {
                        hit_t = Some(hit_t.map_or(tt, |h: f64| h.min(tt)));
                    }
                }
                if let Some(tt) = hit_t.filter(|tt| *tt <= max) {
                    if best.as_ref().is_none_or(|b| tt < b.0) {
                        return Hit {
                            kind: Hit::BLOCK,
                            x: o[0] + d[0] * tt,
                            y: o[1] + d[1] * tt,
                            z: o[2] + d[2] * tt,
                            dist: tt,
                            bx: c.0,
                            by: c.1,
                            bz: c.2,
                            block: crate::legacy::get().old_id(&name),
                            ..Default::default()
                        };
                    }
                }
            }
        }
        t += 0.02;
    }
    best.map(|b| b.1).unwrap_or_default()
}

/// Луч по своей рамке игрока (коробки от ног at: x0 y0 z0 x1 y1 z1): ближайшее попадание.
pub fn ray_boxes(o: [f64; 3], d: [f64; 3], at: [f64; 3], boxes: &[[f64; 6]]) -> Option<f64> {
    boxes
        .iter()
        .filter_map(|b| ray_box(o, d, [at[0] + b[0], at[1] + b[1], at[2] + b[2]], [at[0] + b[3], at[1] + b[4], at[2] + b[5]]))
        .fold(None, |m: Option<f64>, t| Some(m.map_or(t, |m| m.min(t))))
}

/// Ближайшая к точке o точка своей рамки игрока (коробки от ног at) и расстояние до неё.
pub fn nearest_on_boxes(o: [f64; 3], at: [f64; 3], boxes: &[[f64; 6]]) -> Option<([f64; 3], f64)> {
    boxes
        .iter()
        .map(|b| {
            let mut p = [0.0; 3];
            for i in 0..3 {
                p[i] = o[i].clamp(at[i] + b[i], at[i] + b[i + 3]);
            }
            let d = ((p[0] - o[0]).powi(2) + (p[1] - o[1]).powi(2) + (p[2] - o[2]).powi(2)).sqrt();
            (p, d)
        })
        .min_by(|a, b| a.1.total_cmp(&b.1))
}

/// Пересечение луча с коробкой: расстояние до входа (0, если начало внутри).
pub fn ray_box(o: [f64; 3], d: [f64; 3], lo: [f64; 3], hi: [f64; 3]) -> Option<f64> {
    let (mut t0, mut t1) = (0.0f64, f64::INFINITY);
    for i in 0..3 {
        if d[i].abs() < 1e-12 {
            if o[i] < lo[i] || o[i] > hi[i] {
                return None;
            }
        } else {
            let (a, b) = ((lo[i] - o[i]) / d[i], (hi[i] - o[i]) / d[i]);
            let (a, b) = if a < b { (a, b) } else { (b, a) };
            t0 = t0.max(a);
            t1 = t1.min(b);
            if t0 > t1 {
                return None;
            }
        }
    }
    Some(t0)
}

#[cfg(test)]
mod tests {
    #[test]
    fn box_hit() {
        assert_eq!(super::ray_box([-1.0, 0.5, 0.5], [1.0, 0.0, 0.0], [0.0; 3], [1.0; 3]), Some(1.0));
        assert_eq!(super::ray_box([-1.0, 1.5, 0.5], [1.0, 0.0, 0.0], [0.0; 3], [1.0; 3]), None);
    }

    #[test]
    fn own_hitbox() {
        // лежащий маленький: две коробки на полу (как hitbox модуля chameleon для позы 3)
        let boxes = [[-0.3, 0.0, -0.1, 0.3, 0.12, 0.1], [-0.1, 0.0, 0.1, 0.1, 0.12, 0.5]];
        let at = [10.0, 64.0, 10.0];
        // сверху вниз над второй коробкой — попадает в верх на высоте 0,12
        let t = super::ray_boxes([10.0, 66.0, 10.3], [0.0, -1.0, 0.0], at, &boxes).unwrap();
        assert!((t - 1.88).abs() < 1e-9);
        // мимо (над пустым местом рядом с телом, куда достала бы обычная 0,6×1,8) — нет
        assert_eq!(super::ray_boxes([10.25, 66.0, 10.4], [0.0, -1.0, 0.0], at, &boxes), None);
        // ближайшая точка с глаз охотника в 1,5 блока сбоку
        let (p, d) = super::nearest_on_boxes([11.5, 65.62, 10.0], at, &boxes).unwrap();
        assert_eq!(p, [10.3, 64.12, 10.0]);
        assert!((d - (1.2f64.powi(2) + 1.5f64.powi(2)).sqrt()).abs() < 1e-9);
    }
}

/// Коробки формы столкновения состояния в долях блока (x0 y0 z0 x1 y1 z1): ванильные — по azalea; наши `honoka:` —
/// модели по own_shapes26.json (выгружает loader26 при сборке тем же расчётом, что у клиента, C16), остальные — полный куб.
pub fn boxes(id: u32) -> Vec<[f64; 6]> {
    if id >= 37_840 {
        static OWN: std::sync::OnceLock<std::collections::HashMap<u32, Vec<[f64; 6]>>> = std::sync::OnceLock::new();
        let m = OWN.get_or_init(|| serde_json::from_str(include_str!("../../tools/blocks26/own_shapes26.json")).map(|m: std::collections::HashMap<String, Vec<[f64; 6]>>| m.into_iter().filter_map(|(k, v)| Some((k.parse().ok()?, v))).collect()).unwrap_or_default());
        return m.get(&id).cloned().unwrap_or_else(|| vec![[0.0, 0.0, 0.0, 1.0, 1.0, 1.0]]);
    }
    let Ok(state) = azalea_block::BlockState::try_from(id) else { return Vec::new() };
    if state.is_collision_shape_empty() {
        return Vec::new();
    }
    state.collision_shape(azalea_core::position::BlockPos::new(0, 0, 0)).to_aabbs().iter().map(|a| [a.min.x, a.min.y, a.min.z, a.max.x, a.max.y, a.max.z]).collect()
}

#[cfg(test)]
mod shape_tests {
    #[test]
    fn own_and_vanilla() {
        // модель (37857) — меньше куба; свой куб — целый; камень — целый; воздух — пусто
        let m = super::boxes(37857);
        assert!(!m.is_empty() && m.iter().all(|b| b[3] - b[0] <= 1.0) && m != vec![[0.0, 0.0, 0.0, 1.0, 1.0, 1.0]]);
        assert_eq!(super::boxes(37840), vec![[0.0, 0.0, 0.0, 1.0, 1.0, 1.0]]);
        let stone = crate::blocks::get().id("minecraft:stone").unwrap();
        assert_eq!(super::boxes(stone).len(), 1);
        assert!(super::boxes(0).is_empty());
    }
}
