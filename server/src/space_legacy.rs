//! Старый генератор блочных планет космоса (до планет v3). Нужен ТОЛЬКО инструменту переноса мира
//! (`--planets-v3-migrate`, см. `planets_migrate.rs`): отличить «как у генератора» от «строили» — и тестам.
//! Космос теперь без блочных планет (`space::gen` их не строит). Удалить через один выпуск после переноса.
use crate::world::{BlockState, AIR};
use crate::space::*;

/// Кубы блочных планет космоса и «старого» мира целиком: `Some(куб)` — что генерировал сервер до v3 в этом кубе
/// (планета поверх нового космоса: глыбы, стены, солнце — как есть); None — пусто.
pub fn legacy_gen(cx: i32, cy: i32, cz: i32) -> Option<Vec<BlockState>> {
    let (x0, y0, z0) = (cx * 16, cy * 16, cz * 16);
    for b in planets() {
        let r = b.r + b.amp + 13;
        if x0 + 15 < b.x - r || x0 > b.x + r || y0 + 15 < b.y - r || y0 > b.y + r || z0 + 15 < b.z - r || z0 > b.z + r {
            continue;
        }
        match planet_cube(b, x0, y0, z0) {
            None => {}
            Some(PCube::Deep(v)) => return Some(v),
            Some(PCube::Part(v)) => return v.iter().any(|&s| s != AIR).then_some(v),
        }
    }
    None
}

/// Все ли блоки куба как у старого генератора (None — пустой куб); число отличающихся блоков.
pub fn diff_blocks(cube: &[BlockState], cx: i32, cy: i32, cz: i32) -> usize {
    let old = legacy_gen(cx, cy, cz);
    let base = crate::space::gen(cx, cy, cz, &none_platform);
    (0..4096)
        .filter(|&i| {
            let o = old.as_ref().map(|v| v[i]).filter(|&s| s != AIR).or_else(|| base.as_ref().map(|v| v[i])).unwrap_or(AIR);
            cube[i] != o
        })
        .count()
}

/// Куб целиком в недрах планеты (ниже пещер, при любом рельефе) — сплошной камень с рудами.
pub(crate) fn planet_deep(b: &Body, x0: i32, y0: i32, z0: i32) -> bool {
    let mut m_max: f64 = 0.0;
    for &dx in &[0, 16] {
        for &dy in &[0, 16] {
            for &dz in &[0, 16] {
                m_max = m_max.max(metric(b, (x0 + dx) as f64, (y0 + dy) as f64, (z0 + dz) as f64));
            }
        }
    }
    let r = b.r as f64;
    (r - b.amp as f64) - r * m_max.powf(1.0 / 6.0) >= cave_max(b) + 2.0
}

/// Наименьшая метрика по кубу (ближайшая к центру точка).
fn min_metric(b: &Body, x0: i32, y0: i32, z0: i32) -> f64 {
    let cl = |c: i32, lo: i32| (c as f64).clamp(lo as f64, (lo + 16) as f64);
    metric(b, cl(b.x, x0), cl(b.y, y0), cl(b.z, z0))
}

pub(crate) enum PCube {
    /// весь куб в недрах: камень и руды
    Deep(Vec<BlockState>),
    /// куб 16×16×16 (индекс как у gen) — может быть пустым
    Part(Vec<BlockState>),
}

/// Куб планеты. None — куб мимо планеты.
pub(crate) fn planet_cube(b: &Body, x0: i32, y0: i32, z0: i32) -> Option<PCube> {
    let t = b.ptype?;
    let r = b.r as f64;
    let a = b.amp as f64;
    // мимо: даже с наибольшим рельефом и деревьями/шипами (до 12 над поверхностью) не достаёт
    if min_metric(b, x0, y0 - 1, z0) > ((r + a + 12.0) / r).powi(6) {
        return None;
    }
    if planet_deep(b, x0, y0, z0) {
        let mut c = vec![stone_of(t); 4096];
        veins(b, t, x0, y0, z0, &mut c);
        return Some(PCube::Deep(c));
    }
    // глубины по кубу (для пещер): самая мелкая и самая глубокая точка
    let mm = min_metric(b, x0, y0 - 1, z0);
    let d_hi = (r + a) - r * mm.powf(1.0 / 6.0);
    let mut m_max: f64 = 0.0;
    for &dx in &[0, 16] {
        for &dy in &[-1, 16] {
            for &dz in &[0, 16] {
                m_max = m_max.max(metric(b, (x0 + dx) as f64, (y0 + dy) as f64, (z0 + dz) as f64));
            }
        }
    }
    let d_lo = (r - a) - r * m_max.powf(1.0 / 6.0);
    let o = [x0 as f64, (y0 - 1) as f64, z0 as f64];
    let hg: Grid<3> = Grid::new(o, |x, y, z| relief(b, unit_dir(b, x, y, z)));
    let caves = d_hi >= 6.0 && d_lo <= cave_max(b);
    let cg = caves.then(|| {
        (
            Grid::<5>::new(o, |x, y, z| cave_noise(x, y, z, b.seed + 60)),
            Grid::<5>::new(o, |x, y, z| cave_noise(x, y, z, b.seed + 61)),
        )
    });
    // 17 слоёв: y0−1 (для растений на нижнем слое) … y0+15
    let mut arr = vec![AIR; 17 * 256];
    let mut dry = vec![false; 17 * 256];
    let mut any = false;
    for ly in 0..17 {
        let y = y0 - 1 + ly as i32;
        for lz in 0..16 {
            let z = z0 + lz as i32;
            for lx in 0..16 {
                let x = x0 + lx as i32;
                let (fx, fy, fz) = (x as f64 + 0.5, y as f64 + 0.5, z as f64 + 0.5);
                let m = metric(b, fx, fy, fz);
                let s6 = m.powf(1.0 / 6.0);
                // быстро: выше любого рельефа и любой жидкости
                if r * s6 > r + a + 0.5 {
                    continue;
                }
                let h = shape_h(t, hg.at(fx, fy, fz));
                let d = (r + h) - r * s6;
                let (bs, top) = classify(b, t, x, y, z, d, h, || {
                    let (g1, g2) = cg.as_ref().unwrap();
                    (g1.at(fx, fy, fz), g2.at(fx, fy, fz))
                });
                let i = ly << 8 | lz << 4 | lx;
                arr[i] = bs;
                dry[i] = top;
                any |= bs != AIR;
            }
        }
    }
    let mut c = arr.split_off(256); // слои y0..y0+15 (в arr остался слой y0−1)
    if any {
        veins(b, t, x0, y0, z0, &mut c);
        decorate(b, t, x0, y0, z0, &mut c, &dry, &hg);
    }
    // руины (только если рядом якорь ячейки сетки — иначе один хэш на ячейку)
    crate::space_ruins::stamp(crate::space_ruins::Src::Space(b), x0, y0, z0, &mut c);
    Some(PCube::Part(c))
}

/// Верх рельефа на верхней грани (+Y) в столбце (x, z): (y твёрдого верха, сдвиг h); None — столбец мимо планеты.
/// Точный рельеф (без решётки), бисекция — генератор может отличаться на блок.
pub(crate) fn surface_y(b: &Body, x: i32, z: i32) -> Option<(i32, f64)> {
    let d = |y: i32| surface_at(b, x as f64 + 0.5, y as f64 + 0.5, z as f64 + 0.5);
    let (mut lo, mut hi) = (b.y, b.y + b.r + b.amp + 2);
    if d(lo).0 < 0.0 {
        return None;
    }
    while hi - lo > 1 {
        let mid = (lo + hi) / 2;
        if d(mid).0 >= 0.0 {
            lo = mid;
        } else {
            hi = mid;
        }
    }
    Some((lo, d(lo).1))
}

/// Самый верхний непустой блок столбца по генератору (в пределах y_lo..=y_hi): (y, блок).
#[cfg(test)]
pub fn column_top(x: i32, z: i32, y_lo: i32, y_hi: i32, cache: &mut std::collections::HashMap<(i32, i32, i32), Option<Vec<BlockState>>>) -> Option<(i32, BlockState)> {
    let mut y = y_hi;
    while y >= y_lo {
        let key = (x >> 4, y >> 4, z >> 4);
        let c = cache.entry(key).or_insert_with(|| legacy_gen(key.0, key.1, key.2));
        if let Some(c) = c {
            let bs = c[(((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | (x & 15) as usize];
            if bs != AIR {
                return Some((y, bs));
            }
            y -= 1;
        } else {
            y = (y & !15) - 1; // пустой куб — сразу ниже
        }
    }
    None
}

/// Место посадки на верхней грани планеты: ближайший к центру грани сухой столбец без растений; (x, y ног, z).
#[cfg(test)]
pub fn landing(b: &Body) -> (f64, f64, f64) {
    let t = b.ptype.unwrap_or(PType::Living);
    let mut cache = std::collections::HashMap::new();
    let ok_top = |bs: BlockState| bs == top_block(b, t, 0, 0, 0, 0.0) || bs == GRASS || bs == DIRT || bs == SAND || bs == SNOW || bs == pal().ai_plating;
    for ring in 0..60 {
        for k in 0..(ring * 8).max(1) {
            let ang = k as f64 / (ring * 8).max(1) as f64 * std::f64::consts::TAU;
            let (x, z) = (b.x + (ring as f64 * 12.0 * ang.cos()) as i32, b.z + (ring as f64 * 12.0 * ang.sin()) as i32);
            let Some((sy, h)) = surface_y(b, x, z) else { continue };
            if fluid_level(t, b.amp as f64).is_some_and(|(lvl, _)| h < lvl + 2.0) {
                continue;
            }
            if let Some((y, bs)) = column_top(x, z, sy - 8, sy + 16, &mut cache) {
                if ok_top(bs) {
                    return (x as f64 + 0.5, (y + 1) as f64, z as f64 + 0.5);
                }
            }
        }
    }
    (b.x as f64 + 0.5, (b.y + b.r + b.amp + 2) as f64, b.z as f64 + 0.5)
}

/// Средняя скорость генерации куба на поверхности планеты (мс): кубы у места посадки 9×9 столбцов × 6 по высоте.
#[cfg(test)]
pub fn surface_speed(b: &Body) -> (f64, usize) {
    let (lx, ly, lz) = landing(b);
    let (cx, cy, cz) = ((lx as i32) >> 4, (ly as i32) >> 4, (lz as i32) >> 4);
    let t = std::time::Instant::now();
    let mut n = 0;
    for dx in -4..=4 {
        for dz in -4..=4 {
            for dy in -3..3 {
                std::hint::black_box(legacy_gen(cx + dx, cy + dy, cz + dz));
                n += 1;
            }
        }
    }
    (t.elapsed().as_secs_f64() * 1000.0 / n as f64, n)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Кубы у места посадки: верхние блоки, пещеры, руды своего типа и чужих нет.
    #[test]
    fn layers_caves_ores() {
        let all_ores: Vec<BlockState> = [PType::Living, PType::Desert, PType::Ice, PType::Volcanic, PType::Acid, PType::Ai]
            .iter()
            .flat_map(|&t| ores_table(t).iter().map(|o| o.1))
            .collect();
        for b in planets() {
            let t = b.ptype.unwrap();
            let (lx, ly, lz) = landing(b);
            let mut cache = std::collections::HashMap::new();
            // верх: 64 столбца рядом с местом посадки
            let mut tops = std::collections::HashMap::<BlockState, usize>::new();
            for k in 0..64 {
                let (x, z) = (lx as i32 + (k % 8) * 5 - 20, lz as i32 + (k / 8) * 5 - 20);
                if let Some((_, bs)) = column_top(x, z, ly as i32 - 120, ly as i32 + 120, &mut cache) {
                    *tops.entry(bs).or_default() += 1;
                }
            }
            let want: &[BlockState] = match t {
                PType::Living => &[GRASS, SAND, WATER, TALL_GRASS, FERN, LEAVES, LOG, DANDELION],
                PType::Desert => &[SAND, GRAVEL, CACTUS, DEAD_BUSH],
                PType::Ice => &[SNOW, pal().blue_ice],
                PType::Volcanic => &[pal().basalt, pal().blackstone, pal().magma, LAVA],
                PType::Acid => &[pal().crimson_nylium, GREEN_TERRACOTTA, LIME_TERRACOTTA, SLIME, pal().toxic_mushroom, pal().crimson_fungus],
                PType::Ai => &[pal().ai_plating, pal().ai_conduit],
            };
            let good: usize = tops.iter().filter(|(k, _)| want.contains(k) || (**k >> 4 == 38)).map(|e| e.1).sum();
            assert!(good >= 56, "{}: верх не тот: {tops:?}", b.name);
            // разрез у поверхности: 6×6 столбцов кубов × 20 по глубине
            let (mut cave, mut own, mut foreign) = (0usize, std::collections::HashSet::new(), 0usize);
            let (cx, cy, cz) = ((lx as i32) >> 4, (ly as i32) >> 4, (lz as i32) >> 4);
            for dx in 0..6 {
                for dz in 0..6 {
                    for dy in 1..20 {
                        let Some(c) = legacy_gen(cx + dx, cy - dy, cz + dz) else { continue };
                        for (i, &s) in c.iter().enumerate() {
                            let (x, y, z) = ((cx + dx) * 16 + (i & 15) as i32, (cy - dy) * 16 + (i >> 8) as i32, (cz + dz) * 16 + ((i >> 4) & 15) as i32);
                            if s == AIR || s == LAVA {
                                if surface_at(b, x as f64 + 0.5, y as f64 + 0.5, z as f64 + 0.5).0 > 8.0 {
                                    cave += 1;
                                }
                            } else if ores_table(t).iter().any(|o| o.1 == s) {
                                own.insert(s);
                            } else if all_ores.contains(&s) && s != pal().obsidian_shale {
                                foreign += 1;
                            }
                        }
                    }
                }
            }
            let common = ores_table(t).iter().filter(|o| o.0 >= 6.0).count();
            assert!(cave > 50, "{}: пещер нет ({cave})", b.name);
            assert!(own.len() >= common, "{}: руд своего типа {} из {common}", b.name, own.len());
            assert_eq!(foreign, 0, "{}: чужие руды", b.name);
        }
    }

    /// Недра: planet_deep ⇒ куб из непрозрачных блоков.
    #[test]
    fn deep_is_full() {
        for b in planets() {
            let (cx, cy, cz) = (b.x >> 4, (b.y + b.r - b.r / 2) >> 4, b.z >> 4);
            assert!(planet_deep(b, cx * 16, cy * 16, cz * 16), "{}", b.name);
            let c = legacy_gen(cx, cy, cz).unwrap();
            assert!(c.iter().all(|&s| crate::world::opaque(s >> 4)), "{}: в недрах не сплошное", b.name);
            // у поверхности — не «закрытый»
            let (_, ly, _) = landing(b);
            assert!(!planet_deep(b, (b.x >> 4) * 16, (((ly as i32) >> 4) * 16), (b.z >> 4) * 16));
        }
    }

    /// Космос без блочных планет: в кубах внутри старых объёмов планет (коробка r + A + 13) `gen` даёт None,
    /// `full` — ложь, а старый генератор там блоки даёт (тест проверяет, что выборка не пустая).
    #[test]
    fn space_has_no_voxel_planets() {
        let (mut legacy_solid, mut checked) = (0, 0);
        for b in planets() {
            let r = b.r + b.amp + 13;
            let mut k = 0u64;
            while k < 400 {
                let h = |s: u64| crate::space::unit_of(crate::space::h3_of(k as i64, s as i64, b.r as i64, 4242));
                let p = |c: i32, s: u64| c + ((h(s) * 2.0 - 1.0) * r as f64) as i32;
                let (cx, cy, cz) = (p(b.x, 1) >> 4, p(b.y, 2) >> 4, p(b.z, 3) >> 4);
                // верхняя грань — самое «блочное» место: добавим кубы вдоль оси Y над центром
                let cy = if k % 4 == 0 { (b.y + b.r + (k as i32 % 3) * 4) >> 4 } else { cy };
                checked += 1;
                assert!(gen(cx, cy, cz, &none_platform).is_none(), "{}: куб {cx} {cy} {cz} не пуст", b.name);
                assert!(!full(cx, cy, cz));
                legacy_solid += legacy_gen(cx, cy, cz).is_some() as usize;
                k += 1;
            }
        }
        assert!(checked >= 3600);
        assert!(legacy_solid > 300, "выборка не задевает планеты: {legacy_solid}");
    }

    /// Скорость: куб на поверхности ≤ 2 мс в среднем (сборка release).
    #[test]
    fn surface_speed_ok() {
        if cfg!(debug_assertions) {
            return;
        }
        let mut all = 0.0;
        for b in planets() {
            all += surface_speed(b).0;
        }
        let avg = all / 9.0;
        println!("поверхность: {avg:.3} мс на куб");
        assert!(avg <= 2.0, "медленно: {avg:.3} мс");
    }
}
