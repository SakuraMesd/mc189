//! Снимок поля астероидов по всей карте космоса (docs/PLANETS-V3.md D.2): планеты v3 убирают блочные планеты из
//! космоса, а глыбы — астероиды, метеориты и пустота вокруг тел — должны остаться побайтно прежними.
//! Эталон — `server/tests/space_rocks_v3.txt`, записан генератором ДО правок планет v3:
//! `cargo test --release -p mc189-server space_rocks_v3_write -- --ignored` (перезаписывать нельзя!).
//! Все кубы снимка лежат вне коробок тел (полуразмер r + рельеф + 96), то есть там, где блоков планет нет и не было.
//! Проверка читает список кубов из файла, а не строит выборку заново: она не зависит от кода выборки.

use crate::space;
use crate::world::{BlockState, MAX_Y, MIN_Y};
use std::collections::{BTreeMap, BTreeSet};

const FILE: &str = concat!(env!("CARGO_MANIFEST_DIR"), "/tests/space_rocks_v3.txt");
type C3 = (i32, i32, i32);

/// Хэш содержимого куба (FNV-1a, как в space_guard); пустой куб — 0.
fn cube_hash(c: &Option<Vec<BlockState>>) -> u64 {
    let Some(c) = c else { return 0 };
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for &b in c {
        for byte in b.to_le_bytes() {
            h ^= byte as u64;
            h = h.wrapping_mul(0x0100_0000_01b3);
        }
    }
    h | 1
}

fn gen_hash(c: C3) -> u64 {
    let none = |_: &mut Vec<BlockState>, _: i32, _: i32, _: i32| {};
    cube_hash(&space::gen(c.0, c.1, c.2, &none))
}

fn rnd(i: u64, s: u64) -> f64 {
    let mut h = i.wrapping_mul(0x9E37_79B9_7F4A_7C15) ^ s.wrapping_mul(0xC2B2_AE3D_27D4_EB4F);
    h ^= h >> 33;
    h = h.wrapping_mul(0xff51_afd7_ed55_8ccd);
    h ^= h >> 33;
    (h >> 11) as f64 / (1u64 << 53) as f64
}

/// Куб целиком вне коробок всех тел (с запасом на рельеф, деревья и руины).
fn outside_bodies(c: C3) -> bool {
    let p = [c.0 * 16 + 8, c.1 * 16 + 8, c.2 * 16 + 8];
    space::bodies().iter().all(|b| {
        let half = b.r + b.amp + 96;
        (p[0] - b.x).abs() > half || (p[1] - b.y).abs() > half || (p[2] - b.z).abs() > half
    })
}

/// Куб внутри мира (не у стен и не у краёв по высоте — там свои правила).
fn inside_world(c: C3) -> bool {
    let lim = space::SPACE_XZ - 200;
    (c.0 * 16).abs() < lim && (c.2 * 16).abs() < lim && c.1 * 16 > MIN_Y + 200 && c.1 * 16 < MAX_Y - 200
}

/// Опорные точки выборки: (точка, радиус поиска глыб).
fn anchors() -> Vec<([f64; 3], f64)> {
    let mut v = Vec::new();
    // по всей карте
    for i in 0..4000u64 {
        let x = (rnd(i, 11) * 2.0 - 1.0) * (space::SPACE_XZ as f64 - 600.0);
        let y = (rnd(i, 12) * 2.0 - 1.0) * (MAX_Y as f64 - 600.0);
        let z = (rnd(i, 13) * 2.0 - 1.0) * (space::SPACE_XZ as f64 - 600.0);
        v.push(([x, y, z], 220.0));
    }
    // у границы «ореола» каждого тела: глыб нет ближе 1.8 r + 50 от центра
    for (bi, b) in space::bodies().iter().enumerate() {
        for i in 0..60u64 {
            let k = bi as u64 * 1000 + i;
            let (u, t) = (rnd(k, 21) * 2.0 - 1.0, rnd(k, 22) * std::f64::consts::TAU);
            let s = (1.0 - u * u).sqrt();
            let d = b.r as f64 * 1.8 + 50.0 + rnd(k, 23) * 500.0;
            v.push(([b.x as f64 + d * s * t.cos(), b.y as f64 + d * u, b.z as f64 + d * s * t.sin()], 260.0));
        }
    }
    v
}

/// Глыбы у опорных точек: (все найденные глыбы, кубы, которых они касаются).
fn rock_sample() -> (Vec<(f32, f32, f32, f32, u64, bool)>, Vec<C3>) {
    let (mut rocks, mut cubes) = (Vec::new(), Vec::new());
    for (p, radius) in anchors() {
        for r in space::rocks_near(p[0], p[1], p[2], radius, 3) {
            let rr = (r.3 * 1.35) as i32 + 1;
            let (x, y, z) = (r.0 as i32, r.1 as i32, r.2 as i32);
            for cx in (x - rr) >> 4..=(x + rr) >> 4 {
                for cy in (y - rr) >> 4..=(y + rr) >> 4 {
                    for cz in (z - rr) >> 4..=(z + rr) >> 4 {
                        cubes.push((cx, cy, cz));
                    }
                }
            }
            rocks.push(r);
        }
    }
    (rocks, cubes)
}

/// Кубы в оболочках 1.0…2.0 r вокруг тел (вне коробки тела) и случайные по всей карте — почти все пустые:
/// пустота тоже часть снимка (в «ореоле» моделей планет камней нет и появиться не должно).
fn void_sample() -> Vec<C3> {
    let mut v = Vec::new();
    for (bi, b) in space::bodies().iter().enumerate() {
        for i in 0..90u64 {
            let k = bi as u64 * 1000 + i;
            let (u, t) = (rnd(k, 31) * 2.0 - 1.0, rnd(k, 32) * std::f64::consts::TAU);
            let s = (1.0 - u * u).sqrt();
            let n = [s * t.cos(), u, s * t.sin()];
            // расстояние по наибольшей оси (коробка): 1.0…2.0 r сверх рельефа
            let m = n[0].abs().max(n[1].abs()).max(n[2].abs());
            let d = ((b.r + b.amp + 110) as f64 + rnd(k, 33) * b.r as f64) / m;
            v.push(((b.x as f64 + d * n[0]) as i32 >> 4, (b.y as f64 + d * n[1]) as i32 >> 4, (b.z as f64 + d * n[2]) as i32 >> 4));
        }
    }
    for i in 0..400u64 {
        let x = (rnd(i, 41) * 2.0 - 1.0) * (space::SPACE_XZ as f64 - 600.0);
        let y = (rnd(i, 42) * 2.0 - 1.0) * (MAX_Y as f64 - 600.0);
        let z = (rnd(i, 43) * 2.0 - 1.0) * (space::SPACE_XZ as f64 - 600.0);
        v.push((x as i32 >> 4, y as i32 >> 4, z as i32 >> 4));
    }
    v
}

/// Общий хэш списка глыб (место, радиус, зерно, вид) — сам список двойников у клиента тоже не должен меняться.
fn rocks_hash(rocks: &[(f32, f32, f32, f32, u64, bool)]) -> u64 {
    let mut a: u64 = 0xcbf2_9ce4_8422_2325;
    for r in rocks {
        for w in [r.0.to_bits() as u64, r.1.to_bits() as u64, r.2.to_bits() as u64, r.3.to_bits() as u64, r.4, r.5 as u64] {
            a = (a ^ w).wrapping_mul(0x0100_0000_01b3).rotate_left(7);
        }
    }
    a
}

fn parse() -> (BTreeMap<C3, u64>, (usize, u64)) {
    let s = std::fs::read_to_string(FILE).expect("нет снимка server/tests/space_rocks_v3.txt");
    let mut rocks = None;
    let mut m = BTreeMap::new();
    for l in s.lines() {
        let p: Vec<&str> = l.split_whitespace().collect();
        if l.starts_with('#') || p.is_empty() {
            continue;
        }
        if p[0] == "ROCKS" {
            rocks = Some((p[1].parse().unwrap(), u64::from_str_radix(p[2], 16).unwrap()));
        } else {
            m.insert((p[0].parse().unwrap(), p[1].parse().unwrap(), p[2].parse().unwrap()), u64::from_str_radix(p[3], 16).unwrap());
        }
    }
    (m, rocks.expect("нет строки ROCKS"))
}

/// Запись снимка (один раз, до правок генератора космоса для планет v3).
#[test]
#[ignore]
fn space_rocks_v3_write() {
    assert!(!std::path::Path::new(FILE).exists(), "снимок уже есть — перезаписывать нельзя");
    let (rocks, rock_cubes) = rock_sample();
    let rock_set: BTreeSet<C3> = rock_cubes.into_iter().filter(|&c| outside_bodies(c) && inside_world(c)).collect();
    // из кубов глыб — около 2000 (ровным прореживанием по хэшу координат), пустоты — все
    let keep = (2000.0 / rock_set.len().max(1) as f64).min(1.0);
    let mut all: BTreeSet<C3> = rock_set
        .iter()
        .copied()
        .filter(|c| rnd((c.0 as u64) ^ ((c.1 as u64) << 21) ^ ((c.2 as u64) << 42), 51) < keep)
        .collect();
    let picked = all.len();
    all.extend(void_sample().into_iter().filter(|&c| outside_bodies(c) && inside_world(c)));
    let mut out = String::from(
        "# снимок поля астероидов космоса до планет v3 (docs/PLANETS-V3.md D.2): cx cy cz хэш (0 — пустой куб);\n\
         # кубы глыб по всей карте и у границ «ореолов» тел + пустота в оболочках 1.0…2.0 r и случайные кубы; все вне коробок тел.\n\
         # ROCKS — число и общий хэш списка глыб у опорных точек (rocks_near). НЕ ПЕРЕЗАПИСЫВАТЬ.\n",
    );
    out += &format!("ROCKS {} {:x}\n", rocks.len(), rocks_hash(&rocks));
    let mut filled = 0;
    for c in &all {
        let h = gen_hash(*c);
        filled += (h != 0) as usize;
        out += &format!("{} {} {} {:x}\n", c.0, c.1, c.2, h);
    }
    std::fs::write(FILE, out).unwrap();
    println!("глыб {}, кубов глыб {} (взято {}), всего кубов {}, непустых {}", rocks.len(), rock_set.len(), picked, all.len(), filled);
}

/// Кубы снимка совпадают с генератором побайтно (по хэшу), пустые остались пустыми.
#[test]
fn space_rocks_v3_unchanged() {
    let (snap, _) = parse();
    let filled = snap.values().filter(|h| **h != 0).count();
    assert!(snap.len() >= 2500 && filled >= 800, "снимок слишком мал: {} кубов, непустых {}", snap.len(), filled);
    let mut bad = Vec::new();
    for (c, want) in &snap {
        assert!(outside_bodies(*c), "куб снимка {c:?} попал в коробку тела: список тел изменился");
        let got = gen_hash(*c);
        if got != *want {
            bad.push((*c, *want, got));
        }
    }
    assert!(bad.is_empty(), "поле астероидов изменилось ({} из {}): {:?}", bad.len(), snap.len(), &bad[..bad.len().min(10)]);
    println!("поле астероидов цело: {} кубов совпали, непустых {}", snap.len(), filled);
}

/// Список глыб у опорных точек (то, из чего клиент строит двойники) — тот же.
#[test]
fn space_rocks_v3_list_unchanged() {
    let (rocks, _) = rock_sample();
    assert_eq!((rocks.len(), rocks_hash(&rocks)), parse().1, "список глыб изменился");
}
