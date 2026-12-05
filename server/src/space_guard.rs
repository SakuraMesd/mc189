//! Защита базы юзера в мире космоса (docs/PLANETS-V2.md §0): генератор внутри радиуса 3000 от (0, 65, 0)
//! должен давать ровно то же, что до планет v2. Эталон — снимок `server/tests/space_base.txt`, записанный
//! СТАРЫМ генератором (до правок): `cargo test --release space_guard_write -- --ignored` (перезаписывать нельзя!).

use crate::space;
use crate::world::BlockState;
use std::collections::BTreeMap;

const FILE: &str = concat!(env!("CARGO_MANIFEST_DIR"), "/tests/space_base.txt");

/// Хэш содержимого куба (FNV-1a); пустой куб — 0.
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

fn gen_hash(cx: i32, cy: i32, cz: i32) -> u64 {
    let none = |_: &mut Vec<BlockState>, _: i32, _: i32, _: i32| {};
    cube_hash(&space::gen(cx, cy, cz, &none))
}

fn rnd(i: u64, s: u64) -> f64 {
    let mut h = i.wrapping_mul(0x9E37_79B9_7F4A_7C15) ^ s.wrapping_mul(0xC2B2_AE3D_27D4_EB4F);
    h ^= h >> 33;
    h = h.wrapping_mul(0xff51_afd7_ed55_8ccd);
    h ^= h >> 33;
    (h >> 11) as f64 / (1u64 << 53) as f64
}

/// Выборка кубов: коробка базы ± 64 (x −208…207, y 0…319, z −256…191) + 3000 случайных кубов в шаре 3000.
fn sample() -> Vec<(i32, i32, i32)> {
    let mut v = Vec::new();
    for cx in (-208 >> 4)..=(207 >> 4) {
        for cy in 0..=(319 >> 4) {
            for cz in (-256 >> 4)..=(191 >> 4) {
                v.push((cx, cy, cz));
            }
        }
    }
    let mut i = 0u64;
    let mut n = 0;
    while n < 3000 {
        i += 1;
        let (x, y, z) = ((rnd(i, 1) * 2.0 - 1.0) * 3000.0, (rnd(i, 2) * 2.0 - 1.0) * 3000.0, (rnd(i, 3) * 2.0 - 1.0) * 3000.0);
        if x * x + y * y + z * z > 2990.0 * 2990.0 {
            continue;
        }
        n += 1;
        v.push(((x as i32) >> 4, (y as i32 + 65) >> 4, (z as i32) >> 4));
    }
    v
}

/// Кубы, которых касаются глыбы с центром в шаре 3000 (по старому генератору; координаты пишутся в снимок).
fn rock_cubes() -> Vec<(i32, i32, i32)> {
    let mut v = Vec::new();
    for (x, y, z, r, _, _) in space::rocks_near(0.0, 65.0, 0.0, 2960.0, usize::MAX) {
        let rr = (r * 1.35) as i32 + 1;
        let (x, y, z) = (x as i32, y as i32, z as i32);
        for cx in (x - rr) >> 4..=(x + rr) >> 4 {
            for cy in (y - rr) >> 4..=(y + rr) >> 4 {
                for cz in (z - rr) >> 4..=(z + rr) >> 4 {
                    v.push((cx, cy, cz));
                }
            }
        }
    }
    v
}

fn pick(c: (i32, i32, i32)) -> bool {
    rnd((c.0 as u64) ^ ((c.1 as u64) << 21) ^ ((c.2 as u64) << 42), 9) < 1.0 / 40.0
}

/// Общий хэш набора кубов (в порядке BTreeSet).
fn aggregate(set: &std::collections::BTreeSet<(i32, i32, i32)>, h: impl Fn(&(i32, i32, i32)) -> u64) -> (usize, u64) {
    let mut a: u64 = 0;
    for c in set {
        a = (a ^ h(c)).wrapping_mul(0x0100_0000_01b3).rotate_left(7);
    }
    (set.len(), a)
}

fn all_line() -> (usize, u64) {
    let s = std::fs::read_to_string(FILE).expect("нет снимка server/tests/space_base.txt");
    let l = s.lines().find(|l| l.starts_with("ALL ")).expect("нет строки ALL");
    let p: Vec<&str> = l.split_whitespace().collect();
    (p[1].parse().unwrap(), u64::from_str_radix(p[2], 16).unwrap())
}

fn parse() -> BTreeMap<(i32, i32, i32), u64> {
    let s = std::fs::read_to_string(FILE).expect("нет снимка server/tests/space_base.txt");
    s.lines()
        .filter(|l| !l.starts_with('#') && !l.starts_with("ALL") && !l.trim().is_empty())
        .map(|l| {
            let p: Vec<&str> = l.split_whitespace().collect();
            ((p[0].parse().unwrap(), p[1].parse().unwrap(), p[2].parse().unwrap()), u64::from_str_radix(p[3], 16).unwrap())
        })
        .collect()
}

/// Запись снимка старым генератором (один раз, до правок space.rs).
#[test]
#[ignore]
fn space_guard_write() {
    assert!(std::env::var("MC189_REWRITE_BASE").is_ok() || !std::path::Path::new(FILE).exists(), "снимок уже есть — перезаписывать нельзя");
    let mut all: BTreeMap<(i32, i32, i32), u64> = BTreeMap::new();
    let samp = sample();
    let rocks = rock_cubes();
    for &c in samp.iter().chain(rocks.iter()) {
        all.entry(c).or_insert_with(|| gen_hash(c.0, c.1, c.2));
    }
    let rock_set: std::collections::BTreeSet<_> = rocks.iter().copied().collect();
    let (n, agg) = aggregate(&rock_set, |c| all[c]);
    let mut out = String::from("# снимок генератора космоса до планет v2 (кубы у базы): cx cy cz хэш; пустые кубы выборки не пишутся;\n# из кубов глыб — каждый 40-й (и пустые с хэшем 0); ALL — число и общий хэш всех кубов глыб в шаре 3000. НЕ ПЕРЕЗАПИСЫВАТЬ.\n");
    out += &format!("ALL {n} {agg:x}\n");
    let mut written = 0;
    for (c, h) in &all {
        let rock = rock_set.contains(c);
        if (*h != 0 && !rock) || (rock && pick(*c)) {
            out += &format!("{} {} {} {:x}\n", c.0, c.1, c.2, h);
            written += 1;
        }
    }
    std::fs::write(FILE, out).unwrap();
    println!("кубов в выборке {}, кубов глыб {}, записано {}", all.len(), rock_set.len(), written);
}

#[test]
fn space_base_unchanged() {
    let snap = parse();
    assert!(snap.len() > 100, "снимок слишком мал: {}", snap.len());
    let mut all: BTreeMap<(i32, i32, i32), u64> = BTreeMap::new();
    for c in sample() {
        all.insert(c, 0);
    }
    for (c, h) in &snap {
        all.insert(*c, *h);
    }
    // непустые кубы коробки и случайной выборки, которые оказались кубами глыб, но не попали в каждый 40-й,
    // проверяет space_base_rocks_unchanged; здесь их пропускаем
    let rocks: std::collections::BTreeSet<_> = rock_cubes().into_iter().collect();
    all.retain(|c, _| !rocks.contains(c) || snap.contains_key(c));
    let mut bad = Vec::new();
    for (c, want) in &all {
        let got = gen_hash(c.0, c.1, c.2);
        if got != *want {
            bad.push((*c, *want, got));
        }
    }
    assert!(bad.is_empty(), "у базы изменились кубы ({} из {}): {:?}", bad.len(), all.len(), &bad[..bad.len().min(10)]);
    println!("база цела: {} кубов совпали", all.len());
}

/// Все кубы всех глыб в шаре 3000 — общим хэшем.
#[test]
fn space_base_rocks_unchanged() {
    let set: std::collections::BTreeSet<_> = rock_cubes().into_iter().collect();
    let got = aggregate(&set, |c| gen_hash(c.0, c.1, c.2));
    assert_eq!(got, all_line(), "глыбы у базы изменились");
}
