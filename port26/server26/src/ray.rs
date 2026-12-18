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
                if let Ok(state) = azalea_block::BlockState::try_from(id) {
                    if !state.is_collision_shape_empty() {
                        let shape = state.collision_shape(azalea_core::position::BlockPos::new(c.0, c.1, c.2));
                        let mut hit_t: Option<f64> = None;
                        for a in shape.to_aabbs() {
                            let lo = [c.0 as f64 + a.min.x, c.1 as f64 + a.min.y, c.2 as f64 + a.min.z];
                            let hi = [c.0 as f64 + a.max.x, c.1 as f64 + a.max.y, c.2 as f64 + a.max.z];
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
            }
        }
        t += 0.02;
    }
    best.map(|b| b.1).unwrap_or_default()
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
}
