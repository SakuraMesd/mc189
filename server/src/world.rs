//! Мир кубами 16³: высота MIN_Y..=MAX_Y. Хранятся только изменённые кубы, остальное — генератор.
//! Клиент 1.8.9 видит окно в 256 блоков (16 кубов), его сдвигает сервер (см. main.rs).

use flate2::{read::ZlibDecoder, write::ZlibEncoder, Compression};
use std::collections::{HashMap, HashSet};
use std::io::{Read, Write};
use std::path::PathBuf;

use crate::proto::Buf;

/// Блок в формате 1.8: id << 4 | meta.
pub type BlockState = u16;

pub const fn block(id: u16, meta: u16) -> BlockState {
    (id << 4) | (meta & 0xF)
}

pub const AIR: BlockState = 0;
pub const BEDROCK: BlockState = block(7, 0);
pub const DIRT: BlockState = block(3, 0);
pub const GRASS: BlockState = block(2, 0);
pub const STONE: BlockState = block(1, 0);

pub const MIN_Y: i32 = -100000;
pub const MAX_Y: i32 = 99999;

pub const SPAWN: (f64, f64, f64) = (0.5, 4.0, 0.5);
/// Космос: точка появления над платформой.
pub const SPACE_SPAWN: (f64, f64, f64) = (0.5, 65.0, 0.5);
/// Платформа в космосе под точкой появления (если куб её задевает).
fn space_platform(c: &mut Vec<BlockState>, x0: i32, y0: i32, z0: i32) {
    if !(y0..y0 + 16).contains(&SPACE_PLATFORM_Y) {
        return;
    }
    for z in z0..z0 + 16 {
        for x in x0..x0 + 16 {
            if (-3..=3).contains(&x) && (-3..=3).contains(&z) {
                if c.is_empty() {
                    c.resize(4096, AIR);
                }
                c[idx(x, SPACE_PLATFORM_Y, z)] = SPACE_PLATFORM;
            }
        }
    }
}

/// Платформа в космосе: 7×7 на y = 64.
const SPACE_PLATFORM_Y: i32 = 64;
const SPACE_PLATFORM: BlockState = block(155, 0); // кварц

/// Мир построек (только операторы): бесконечный плоский пол, вокруг — небо космоса.
/// Пол: бедрок y=60, камень 61..63, сверху (y=64) кварц с сеткой по границам чанков (светло-серая глина).
pub const BUILD_SPAWN: (f64, f64, f64) = (0.5, 65.0, 0.5);
const BUILD_FLOOR: std::ops::RangeInclusive<i32> = 60..=64;

fn build_cube(cy: i32) -> Option<Cube> {
    let y0 = cy * 16;
    if y0 > *BUILD_FLOOR.end() || y0 + 15 < *BUILD_FLOOR.start() {
        return None;
    }
    let mut c = vec![AIR; 4096];
    for ly in 0..16 {
        let y = y0 + ly;
        for z in 0..16 {
            for x in 0..16 {
                let b = match y {
                    60 => BEDROCK,
                    61..=63 => STONE,
                    64 if x == 0 || z == 0 => block(159, 8),
                    64 => block(155, 0),
                    _ => continue,
                };
                c[(ly as usize) << 8 | (z as usize) << 4 | x as usize] = b;
            }
        }
    }
    Some(c)
}

/// Зона замеров: холмы, деревья, стекло, вода — одинаковая у всех, править нельзя.
pub const BENCH_CX: std::ops::Range<i32> = 600..648; // блоки 9600..10368
pub const BENCH_CZ: std::ops::Range<i32> = -24..24; // блоки -384..384
/// Точка замера: над холмами, взгляд на восток вдоль зоны, чуть вниз.
pub const BENCH_POS: (f64, f64, f64, f32, f32) = (9620.5, 100.0, 0.5, -90.0, 18.0);

/// Зона замеров есть только в мире Земли режима space (в sao мир 0 плоский, зоны нет — docs/SAO-MODE.md §2).
pub fn in_bench(x: i32, z: i32) -> bool {
    !crate::mode::sao() && BENCH_CX.contains(&(x >> 4)) && BENCH_CZ.contains(&(z >> 4))
}

fn hash(x: i32, z: i32, seed: u32) -> u32 {
    let mut h = (x as u32).wrapping_mul(0x27d4_eb2d) ^ (z as u32).wrapping_mul(0x1656_67b1) ^ seed.wrapping_mul(0x9e37_79b9);
    h ^= h >> 15;
    h = h.wrapping_mul(0x85eb_ca6b);
    h ^= h >> 13;
    h = h.wrapping_mul(0xc2b2_ae35);
    h ^ (h >> 16)
}

fn value_noise(x: f64, z: f64, cell: f64, seed: u32) -> f64 {
    let (gx, gz) = ((x / cell).floor(), (z / cell).floor());
    let (fx, fz) = (x / cell - gx, z / cell - gz);
    let (sx, sz) = (fx * fx * (3.0 - 2.0 * fx), fz * fz * (3.0 - 2.0 * fz));
    let v = |dx: i32, dz: i32| hash(gx as i32 + dx, gz as i32 + dz, seed) as f64 / u32::MAX as f64;
    let a = v(0, 0) + (v(1, 0) - v(0, 0)) * sx;
    let b = v(0, 1) + (v(1, 1) - v(0, 1)) * sx;
    a + (b - a) * sz
}

fn bench_height(x: i32, z: i32) -> i32 {
    let (x, z) = (x as f64, z as f64);
    let h = value_noise(x, z, 64.0, 1) * 0.6 + value_noise(x, z, 24.0, 2) * 0.3 + value_noise(x, z, 8.0, 3) * 0.1;
    (24.0 + h * 66.0) as i32
}

const WATER_LEVEL: i32 = 44;

/// Столбец 16×256×16 — только для генератора зоны замеров.
pub struct Chunk {
    blocks: Vec<BlockState>,
}

impl Chunk {
    fn get(&self, x: usize, y: usize, z: usize) -> BlockState {
        self.blocks[(y << 8) | (z << 4) | x]
    }
    fn set(&mut self, x: usize, y: usize, z: usize, b: BlockState) {
        self.blocks[(y << 8) | (z << 4) | x] = b;
    }

    fn bench(cx: i32, cz: i32) -> Self {
        let mut c = Chunk { blocks: vec![AIR; 65536] };
        for lx in 0..16 {
            for lz in 0..16 {
                let (x, z) = (cx * 16 + lx as i32, cz * 16 + lz as i32);
                let h = bench_height(x, z);
                c.set(lx, 0, lz, BEDROCK);
                for y in 1..=h {
                    let b = if y == h {
                        if h <= WATER_LEVEL + 1 { block(12, 0) } else { GRASS } // песок у воды
                    } else if y > h - 4 {
                        DIRT
                    } else if hash(x, z, y as u32) % 41 == 0 {
                        block(16, 0) // уголь
                    } else {
                        block(1, 0)
                    };
                    c.set(lx, y as usize, lz, b);
                }
                for y in (h + 1)..=WATER_LEVEL {
                    c.set(lx, y as usize, lz, block(9, 0));
                }
                if h > WATER_LEVEL + 1 {
                    let r = hash(x, z, 77) % 1000;
                    if r < 25 {
                        c.set(lx, (h + 1) as usize, lz, block(31, 1)); // трава
                    } else if r < 30 {
                        c.set(lx, (h + 1) as usize, lz, block(38, 0)); // цветок
                    } else if r < 32 {
                        for y in 1..=6 {
                            c.set(lx, (h + y) as usize, lz, block(20, 0)); // стеклянные столбы
                        }
                    }
                }
            }
        }
        // деревья: корни могут быть в соседних чанках, листва заходит сюда
        for tx in (cx * 16 - 2)..(cx * 16 + 18) {
            for tz in (cz * 16 - 2)..(cz * 16 + 18) {
                if hash(tx, tz, 5) % 61 != 0 {
                    continue;
                }
                let h = bench_height(tx, tz);
                if h <= WATER_LEVEL + 1 || h > 200 {
                    continue;
                }
                let top = h + 5;
                let mut put = |x: i32, y: i32, z: i32, b: BlockState, only_air: bool| {
                    let (lx, lz) = (x - cx * 16, z - cz * 16);
                    if (0..16).contains(&lx) && (0..16).contains(&lz) && (0..256).contains(&y) {
                        if !only_air || c.get(lx as usize, y as usize, lz as usize) == AIR {
                            c.set(lx as usize, y as usize, lz as usize, b);
                        }
                    }
                };
                for y in (top - 2)..=(top + 1) {
                    let r: i32 = if y >= top { 1 } else { 2 };
                    for dx in -r..=r {
                        for dz in -r..=r {
                            if r == 2 && dx.abs() == 2 && dz.abs() == 2 {
                                continue;
                            }
                            put(tx + dx, y, tz + dz, block(18, 0), true);
                        }
                    }
                }
                for y in (h + 1)..=top {
                    put(tx, y, tz, block(17, 0), false);
                }
            }
        }
        c
    }

}

type Cube = Vec<BlockState>; // 4096, индекс (y << 8) | (z << 4) | x

fn idx(x: i32, y: i32, z: i32) -> usize {
    (((y & 15) << 8) | ((z & 15) << 4) | (x & 15)) as usize
}

/// Генератор куба Земли. None — куб пустой (воздух). col — кэш столбца зоны замеров.
fn earth_cube(cx: i32, cy: i32, cz: i32, col: &mut Option<Chunk>) -> Option<Cube> {
    let y0 = cy * 16;
    if y0 > MAX_Y || y0 + 15 < MIN_Y {
        return None;
    }
    let bench = BENCH_CX.contains(&cx) && BENCH_CZ.contains(&cz);
    if y0 >= if bench { 256 } else { 16 } {
        return None;
    }
    let mut c = vec![AIR; 4096];
    if bench && y0 >= 0 {
        let col = col.get_or_insert_with(|| Chunk::bench(cx, cz));
        for ly in 0..16 {
            for z in 0..16 {
                for x in 0..16 {
                    let b = col.get(x, (y0 + ly) as usize, z);
                    c[(ly as usize) << 8 | z << 4 | x] = if b == BEDROCK { STONE } else { b };
                }
            }
        }
    } else {
        for ly in 0..16 {
            let y = y0 + ly;
            let b = match y {
                y if y == MIN_Y => BEDROCK,
                y if y < 0 => STONE,
                0..=2 => DIRT,
                3 => GRASS,
                _ => AIR,
            };
            if b != AIR {
                c[(ly as usize) << 8..((ly as usize) + 1) << 8].fill(b);
            }
        }
    }
    Some(c)
}

/// Генератор плоского мира режима sao (docs/SAO-MODE.md §2): классический суперплоский — y = 0 бедрок, 1..2 земля,
/// 3 трава, выше и ниже y = 0 — воздух. None — куб пустой.
fn flat_cube(cy: i32) -> Option<Cube> {
    if cy != 0 {
        return None;
    }
    let mut c = vec![AIR; 4096];
    for (ly, b) in [(0usize, BEDROCK), (1, DIRT), (2, DIRT), (3, GRASS)] {
        c[ly << 8..(ly + 1) << 8].fill(b);
    }
    Some(c)
}

/// Тело пакета «выгрузить чанк» (Chunk Data без секций).
pub fn unload_packet(cx: i32, cz: i32) -> Vec<u8> {
    let mut p = Buf::packet(0x21);
    p.i32(cx).i32(cz).bool(true).u16(0).varint(256).bytes(&[0u8; 256]);
    p.0
}

/// Полный непрозрачный блок (через него не видно соседей).
pub fn opaque(id: u16) -> bool {
    matches!(
        id,
        1 | 2 | 3 | 4 | 5 | 7 | 12 | 80 | 13 | 14 | 15 | 16 | 17 | 19 | 21 | 22 | 24 | 25 | 35 | 41 | 42 | 43 | 45 | 47 | 48 | 49 | 56 | 57
            | 58 | 61 | 62 | 73 | 74 | 82 | 84 | 86 | 87 | 88 | 91 | 97 | 98 | 99 | 100 | 103 | 110 | 112 | 121 | 125 | 129 | 133
            | 137 | 152 | 153 | 155 | 159 | 162 | 168 | 169 | 170 | 172 | 173 | 174 | 179 | 181
            | 200..=216
    ) || crate::blocks::opaque(id)
}

pub struct World {
    cubes: HashMap<(i32, i32, i32), Cube>, // только изменённые
    dirty: HashSet<(i32, i32, i32)>,
    /// кубы, изменённые ТОЛЬКО буром корабля (docs/TOWERS-DRILL-5G.md §10.3 п.5): бур берёт неизменённые кубы и эти;
    /// любая другая правка (`set`) убирает куб отсюда. Файл <папка мира>/drill_cubes.bin (i32 cx, cy, cz LE подряд)
    drill: HashSet<(i32, i32, i32)>,
    drill_dirty: bool,
    /// что сейчас в drill_cubes.bin на диске
    drill_disk: HashSet<(i32, i32, i32)>,
    /// вид мира: от него зависят генератор и правила (docs/PLANETS-V3.md A.1)
    pub kind: WorldKind,
    /// период по X и Z у замкнутого мира планеты (кратен 512); ключи кубов и блоков берутся по модулю
    pub wrap: Option<i32>,
    dir: PathBuf,
    /// генератор с кэшем готовых кубов: берётся и вне замка мира (main.rs, stream.rs)
    src: GenSrc,
}

/// Эпоха генераторов: меняется, когда меняется то, что генератор вписывает в кубы (места башен ИИ при старте —
/// `space_towers::set_active`). Кэш готовых кубов другой эпохи сбрасывается.
static GEN_EPOCH: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

pub fn bump_gen_epoch() {
    GEN_EPOCH.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
}

/// Предел памяти кэша готовых кубов на ВЕСЬ сервер (все миры вместе), байт. Куб — 4096 × u16 = 8 КиБ: ~32 тыс. кубов,
/// пять видов дальности 16 на планете. Раньше у каждого из 12 миров был свой кэш до 24576 кубов (~190 МиБ на планету,
/// ~1.8 ГиБ на девять планет при пределе контейнера 2.3 ГиБ) и он не освобождался никогда.
pub const GEN_CACHE_BYTES: usize = 256 << 20;
/// Учётный размер записи: куб и накладные расходы карты; пустой куб (None) — только накладные.
const CUBE_BYTES: usize = 4096 * 2 + 96;
const ENTRY_BYTES: usize = 96;

/// Ключ кэша: мир (вид мира однозначен: Земля, космос, постройки, планета по рангу) и канонический куб.
type GenKey = (WorldKind, (i32, i32, i32));

/// Кэш готовых кубов генератора: два поколения (свежее и старое), всего не больше `budget` байт. Запрос из старого
/// поколения переносит запись в свежее; свежее заняло половину предела — старое выбрасывается, свежее становится старым.
/// None — куб пустой (воздух). Ключ — канонический (по модулю периода у замкнутого мира).
pub struct GenCache {
    budget: usize,
    epoch: u64,
    young: HashMap<GenKey, Option<std::sync::Arc<Cube>>>,
    young_bytes: usize,
    old: HashMap<GenKey, Option<std::sync::Arc<Cube>>>,
    old_bytes: usize,
    hits: u64,
    misses: u64,
}

fn entry_bytes(v: &Option<std::sync::Arc<Cube>>) -> usize {
    if v.is_some() { CUBE_BYTES } else { ENTRY_BYTES }
}

impl GenCache {
    pub fn new(budget: usize) -> Self {
        let epoch = GEN_EPOCH.load(std::sync::atomic::Ordering::SeqCst);
        Self { budget, epoch, young: HashMap::new(), young_bytes: 0, old: HashMap::new(), old_bytes: 0, hits: 0, misses: 0 }
    }

    fn check_epoch(&mut self) {
        let e = GEN_EPOCH.load(std::sync::atomic::Ordering::SeqCst);
        if e != self.epoch {
            self.epoch = e;
            self.young.clear();
            self.old.clear();
            self.young_bytes = 0;
            self.old_bytes = 0;
        }
    }

    fn get(&mut self, k: GenKey) -> Option<Option<std::sync::Arc<Cube>>> {
        self.check_epoch();
        if let Some(v) = self.young.get(&k) {
            self.hits += 1;
            return Some(v.clone());
        }
        if let Some(v) = self.old.remove(&k) {
            self.old_bytes -= entry_bytes(&v);
            self.hits += 1;
            self.put(k, v.clone());
            return Some(v);
        }
        self.misses += 1;
        None
    }

    fn put(&mut self, k: GenKey, v: Option<std::sync::Arc<Cube>>) {
        self.check_epoch();
        if self.young_bytes >= self.budget / 2 {
            self.old = std::mem::take(&mut self.young);
            self.old_bytes = std::mem::replace(&mut self.young_bytes, 0);
        }
        let n = entry_bytes(&v);
        if let Some(prev) = self.young.insert(k, v) {
            self.young_bytes -= entry_bytes(&prev);
        }
        self.young_bytes += n;
    }

    #[cfg(test)]
    pub fn test_put(&mut self, k: GenKey, v: Option<std::sync::Arc<Cube>>) {
        self.put(k, v)
    }

    /// Байт в кэше (учётных).
    #[allow(dead_code)]
    pub fn bytes(&self) -> usize {
        self.young_bytes + self.old_bytes
    }
}

/// Один кэш на все миры (предел — на сервер, а не на мир).
fn gen_cache() -> &'static std::sync::Mutex<GenCache> {
    static C: std::sync::OnceLock<std::sync::Mutex<GenCache>> = std::sync::OnceLock::new();
    C.get_or_init(|| std::sync::Mutex::new(GenCache::new(GEN_CACHE_BYTES)))
}

/// Генератор мира и кэш его кубов. Клон дешёвый (кэш общий на сервер): поток досылки столбцов генерирует без замка мира.
/// Генераторы — чистые функции координат (и мест башен/руин, неизменных после старта), поэтому кэш верен всегда;
/// изменённые кубы мира (`World::cubes`) важнее кэша и проверяются раньше.
#[derive(Clone)]
pub struct GenSrc {
    kind: WorldKind,
    wrap: Option<i32>,
}

impl GenSrc {
    fn new(kind: WorldKind, wrap: Option<i32>) -> Self {
        Self { kind, wrap }
    }

    fn ck(&self, cx: i32, cy: i32, cz: i32) -> (i32, i32, i32) {
        match self.wrap {
            Some(w) => (cx.rem_euclid(w >> 4), cy, cz.rem_euclid(w >> 4)),
            None => (cx, cy, cz),
        }
    }

    /// Куб генератора (из кэша или сгенерированный и положенный в кэш); None — воздух. Без замка мира.
    pub fn cube(&self, cx: i32, cy: i32, cz: i32) -> Option<std::sync::Arc<Cube>> {
        self.cube_col(cx, cy, cz, &mut None)
    }

    /// То же с кэшем столбца генератора Земли (зона замеров).
    fn cube_col(&self, cx: i32, cy: i32, cz: i32, col: &mut Option<Chunk>) -> Option<std::sync::Arc<Cube>> {
        let k = self.ck(cx, cy, cz);
        if let Some(v) = gen_cache().lock().unwrap().get((self.kind, k)) {
            return v;
        }
        let t = std::time::Instant::now();
        let v = self.gen_raw(k.0, k.1, k.2, col).map(std::sync::Arc::new);
        // дешёвые (воздух над рельефом, космос) места в кэше не занимают
        if v.is_some() || t.elapsed() > std::time::Duration::from_micros(50) {
            gen_cache().lock().unwrap().put((self.kind, k), v.clone());
        }
        v
    }

    /// Генерация без кэша (каноническими координатами).
    fn gen_raw(&self, cx: i32, cy: i32, cz: i32, col: &mut Option<Chunk>) -> Option<Cube> {
        match self.kind {
            WorldKind::Build => build_cube(cy),
            WorldKind::Space => crate::space::gen(cx, cy, cz, &space_platform),
            WorldKind::Earth => earth_cube(cx, cy, cz, col),
            WorldKind::Planet(r) => crate::planet_world::get(r as usize).gen(cx, cy, cz),
            WorldKind::Flat => flat_cube(cy),
            WorldKind::Map | WorldKind::Off => None,
        }
    }

    /// (попаданий, промахов) кэша — для замеров.
    pub fn stats(&self) -> (u64, u64) {
        let c = gen_cache().lock().unwrap();
        (c.hits, c.misses)
    }
}

/// Вид мира. Космос — пустота вместо земли; мир построек — плоский пол (build_cube).
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub enum WorldKind {
    Earth,
    Space,
    Build,
    /// мир планеты по рангу (planet_world.rs): плоский, замкнутый по X и Z
    Planet(u8),
    /// обычный плоский мир режима sao (flat_cube; docs/SAO-MODE.md §2)
    Flat,
    /// карта мини-режима (режим sao, wid от MAP0): пустота, а всё, что есть, — в папке world_mapN (tools/cham_map.py)
    Map,
    /// выключенный мир (режим sao, wid ≠ 0): воздух, без папки на диске, править нельзя
    Off,
}

/// Папки миров по номерам (wid): Земля, космос, мир построек, девять миров планет (world_planet0…8).
/// Один список для миров и всех хранилищ при них.
pub fn world_dirs(dir: &str) -> Vec<PathBuf> {
    let mut v: Vec<PathBuf> = vec![dir.into(), format!("{dir}_space").into(), format!("{dir}_build").into()];
    v.extend((0..crate::planet_world::PLANET_COUNT).map(|r| PathBuf::from(format!("{dir}_planet{r}"))));
    if crate::mode::sao() {
        v.extend((1..=MAPS).map(|n| PathBuf::from(format!("{dir}_map{n}"))));
    }
    v
}

/// Миры карт в режиме sao: номера MAP0…MAP0+MAPS−1, папки world_map1…. Номера 1…11 заняты космосом, стройкой и планетами.
pub const MAP0: usize = 12;
pub const MAPS: usize = 36;

/// Вид мира по номеру (порядок — как в world_dirs).
pub const WORLD_KINDS: [WorldKind; 12] = [
    WorldKind::Earth,
    WorldKind::Space,
    WorldKind::Build,
    WorldKind::Planet(0),
    WorldKind::Planet(1),
    WorldKind::Planet(2),
    WorldKind::Planet(3),
    WorldKind::Planet(4),
    WorldKind::Planet(5),
    WorldKind::Planet(6),
    WorldKind::Planet(7),
    WorldKind::Planet(8),
];

/// Вид мира wid с учётом режима сервера: в sao мир 0 — плоский, остальные выключены; в space — WORLD_KINDS.
pub fn world_kind(wid: usize) -> WorldKind {
    world_kind_in(crate::mode::get(), wid)
}

pub fn world_kind_in(mode: crate::mode::Mode, wid: usize) -> WorldKind {
    match mode {
        crate::mode::Mode::Space => WORLD_KINDS.get(wid).copied().unwrap_or(WorldKind::Off),
        crate::mode::Mode::Sao if wid == 0 => WorldKind::Flat,
        crate::mode::Mode::Sao if (MAP0..MAP0 + MAPS).contains(&wid) => WorldKind::Map,
        crate::mode::Mode::Sao => WorldKind::Off,
    }
}

impl World {
    /// Куб менялся игроками (не как у генератора).
    pub fn is_modified(&self, cx: i32, cy: i32, cz: i32) -> bool {
        self.cubes.contains_key(&self.ck(cx, cy, cz))
    }

    /// Ключи всех изменённых кубов (сверка мест башен при старте — один проход, без запроса на каждый куб).
    pub fn modified_keys(&self) -> Vec<(i32, i32, i32)> {
        self.cubes.keys().copied().collect()
    }

    /// Ключ куба: у замкнутого мира планеты номера по X и Z берутся по модулю W/16.
    fn ck(&self, cx: i32, cy: i32, cz: i32) -> (i32, i32, i32) {
        match self.wrap {
            Some(w) => (cx.rem_euclid(w >> 4), cy, cz.rem_euclid(w >> 4)),
            None => (cx, cy, cz),
        }
    }

    /// Блок нельзя ломать и ставить: стена космоса, слой бедрока на планете (docs/PLANETS-V3.md A.3).
    pub fn protected(&self, x: i32, y: i32, z: i32) -> bool {
        match self.kind {
            WorldKind::Space => crate::space::is_wall(x, y, z),
            WorldKind::Planet(_) | WorldKind::Flat => y <= 0,
            WorldKind::Off => true,
            _ => false,
        }
    }

    pub fn new(dir: PathBuf, kind: WorldKind) -> Self {
        if kind == WorldKind::Off {
            return Self::off(dir);
        }
        if kind != WorldKind::Map {
            std::fs::create_dir_all(&dir).ok(); // папка карты — когда в ней что-то построят
        }
        let wrap = match kind {
            WorldKind::Planet(r) => Some(crate::planet_world::get(r as usize).w),
            _ => None,
        };
        let src = GenSrc::new(kind, wrap);
        let mut w = Self { cubes: HashMap::new(), dirty: HashSet::new(), drill: HashSet::new(), drill_dirty: false, drill_disk: HashSet::new(), dir, kind, wrap, src };
        w.load_all();
        w.drill = load_drill(&w.dir.join(DRILL_FILE));
        w.drill_disk = w.drill.clone();
        w
    }

    /// Выключенный мир (режим sao): без папки, без чтения с диска; генерирует воздух, сохранять нечего.
    pub fn off(dir: PathBuf) -> Self {
        let kind = WorldKind::Off;
        Self { cubes: HashMap::new(), dirty: HashSet::new(), drill: HashSet::new(), drill_dirty: false, drill_disk: HashSet::new(), dir, kind, wrap: None, src: GenSrc::new(kind, None) }
    }

    /// Куб генератора этого мира (через кэш готовых кубов).
    fn gen(&self, cx: i32, cy: i32, cz: i32, col: &mut Option<Chunk>) -> Option<Cube> {
        self.src.cube_col(cx, cy, cz, col).map(|c| c.as_ref().clone())
    }

    /// Генератор с кэшем — для генерации вне замка мира.
    pub fn gen_src(&self) -> GenSrc {
        self.src.clone()
    }

    /// Изменённый куб (копия) — None, если куб не менялся и его даёт генератор.
    pub fn modified_cube(&self, cx: i32, cy: i32, cz: i32) -> Option<Cube> {
        self.cubes.get(&self.ck(cx, cy, cz)).cloned()
    }

    /// Читает изменённые кубы c.X.Y.Z.bin; старые столбцы c.X.Z.bin (до кубов) режет на кубы 0..15.
    fn load_all(&mut self) {
        let Ok(rd) = std::fs::read_dir(&self.dir) else { return };
        let mut old = Vec::new();
        for e in rd.flatten() {
            let name = e.file_name().to_string_lossy().to_string();
            let Some(mid) = name.strip_prefix("c.").and_then(|n| n.strip_suffix(".bin")) else { continue };
            let nums: Vec<i32> = mid.split('.').filter_map(|v| v.parse().ok()).collect();
            let Ok(z) = std::fs::read(e.path()) else { continue };
            let mut raw = Vec::new();
            if ZlibDecoder::new(&z[..]).read_to_end(&mut raw).is_err() {
                continue;
            }
            let data: Vec<u16> = raw.chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
            match (nums.len(), data.len()) {
                (3, 4096) => {
                    self.cubes.insert((nums[0], nums[1], nums[2]), data);
                }
                (2, 65536) => {
                    for cy in 0..16 {
                        let k = (nums[0], cy, nums[1]);
                        self.cubes.insert(k, data[cy as usize * 4096..(cy as usize + 1) * 4096].to_vec());
                        self.dirty.insert(k);
                    }
                    old.push(e.path());
                }
                _ => {}
            }
        }
        if !old.is_empty() {
            self.save();
            for p in old {
                let _ = std::fs::remove_file(p);
            }
            println!("мир: старые столбцы переведены в кубы");
        }
        if self.kind != WorldKind::Map || !self.cubes.is_empty() {
            println!("мир {}: изменённых кубов {}", self.dir.display(), self.cubes.len());
        }
    }

    /// Куб целиком из непрозрачных полных блоков (без генерации, если можно).
    pub fn is_full(&self, cx: i32, cy: i32, cz: i32) -> bool {
        let y0 = cy * 16;
        if y0 > MAX_Y || y0 + 15 < MIN_Y {
            return false; // вне мира — воздух
        }
        match self.cubes.get(&self.ck(cx, cy, cz)) {
            Some(c) => c.iter().all(|&b| opaque(b >> 4)),
            None => match self.kind {
                WorldKind::Planet(r) => crate::planet_world::get(r as usize).full(cy),
                WorldKind::Build => false,
                WorldKind::Space => crate::space::full(cx, cy, cz), // недра планет
                WorldKind::Earth => y0 + 15 < 0,                    // камень земли
                WorldKind::Flat | WorldKind::Map | WorldKind::Off => false,
            },
        }
    }

    /// Сплошной куб, у которого все 6 соседей сплошные: его не видно ни с какой стороны.
    pub fn enclosed(&self, cx: i32, cy: i32, cz: i32) -> bool {
        self.is_full(cx, cy, cz)
            && self.is_full(cx, cy + 1, cz)
            && self.is_full(cx, cy - 1, cz)
            && self.is_full(cx + 1, cy, cz)
            && self.is_full(cx - 1, cy, cz)
            && self.is_full(cx, cy, cz + 1)
            && self.is_full(cx, cy, cz - 1)
    }

    /// Куб (изменённый или из генератора); None — пустой. col — кэш столбца генератора.
    pub fn cube(&self, cx: i32, cy: i32, cz: i32, col: &mut Option<Chunk>) -> Option<Cube> {
        self.cube_or_gen(cx, cy, cz, col)
    }

    fn cube_or_gen(&self, cx: i32, cy: i32, cz: i32, col: &mut Option<Chunk>) -> Option<Cube> {
        let (cx, cy, cz) = self.ck(cx, cy, cz);
        match self.cubes.get(&(cx, cy, cz)) {
            Some(c) => Some(c.clone()),
            None => self.gen(cx, cy, cz, col),
        }
    }

    /// Тело Chunk Data (0x21) для столбца: секции 0..15 = кубы base_cy..base_cy+15.
    pub fn column_packet(&self, cx: i32, cz: i32, base_cy: i32) -> Vec<u8> {
        let mut col = None;
        let mut secs: Vec<(usize, Cube)> = Vec::new();
        for s in 0..16 {
            if let Some(c) = self.cube_or_gen(cx, base_cy + s as i32, cz, &mut col) {
                if c.iter().any(|&b| b != AIR) {
                    secs.push((s, c));
                }
            }
        }
        if secs.is_empty() {
            // Chunk Data без секций клиент 1.8 понимает как «выгрузить чанк» → дыры и медленное падение.
            // Пустой столбец шлём с одной пустой секцией — чанк остаётся загруженным.
            secs.push((0, vec![AIR; 4096]));
        }
        let mask: u16 = secs.iter().fold(0, |m, (s, _)| m | 1 << s);
        let n = secs.len();
        let mut data = Vec::with_capacity(n * 12288 + 256);
        for (_, c) in &secs {
            for &b in c {
                data.extend_from_slice(&b.to_le_bytes());
            }
        }
        data.extend(std::iter::repeat(0x00).take(n * 2048)); // свет блоков
        data.extend(std::iter::repeat(0xFF).take(n * 2048)); // свет неба (пока полный)
        data.extend(std::iter::repeat(1u8).take(256)); // биом
        let mut p = Buf::packet(0x21);
        p.i32(cx).i32(cz).bool(true).u16(mask).varint(data.len() as i32).bytes(&data);
        p.0
    }

    pub fn get(&self, x: i32, y: i32, z: i32) -> BlockState {
        if !(MIN_Y..=MAX_Y).contains(&y) {
            return AIR;
        }
        let k = self.ck(x >> 4, y >> 4, z >> 4);
        match self.cubes.get(&k) {
            Some(c) => c[idx(x, y, z)],
            None => self.src.cube(k.0, k.1, k.2).map_or(AIR, |c| c[idx(x, y, z)]),
        }
    }

    /// Первая высота ног y ≥ y0 (не выше y0 + up), где в столбце (x, z) два блока воздуха подряд — с учётом
    /// построенного и выкопанного игроками. Нет такой — y0. Каждый куб берётся (или генерируется) один раз.
    pub fn free_above(&self, x: i32, y0: i32, z: i32, up: i32) -> i32 {
        let mut cube: Option<(i32, Option<Cube>)> = None;
        let mut at = |y: i32| -> BlockState {
            if !(MIN_Y..=MAX_Y).contains(&y) {
                return AIR;
            }
            let cy = y >> 4;
            if cube.as_ref().map_or(true, |c| c.0 != cy) {
                cube = Some((cy, self.cube_or_gen(x >> 4, cy, z >> 4, &mut None)));
            }
            cube.as_ref().and_then(|c| c.1.as_ref()).map_or(AIR, |c| c[idx(x, y, z)])
        };
        let mut below = at(y0);
        for y in y0..=y0.saturating_add(up.max(0)) {
            let above = at(y.saturating_add(1));
            if below == AIR && above == AIR {
                return y;
            }
            below = above;
        }
        y0
    }

    /// Куб годится буру: не изменён никем или изменён только буром.
    pub fn drill_ok(&self, cx: i32, cy: i32, cz: i32) -> bool {
        let k = self.ck(cx, cy, cz);
        !self.cubes.contains_key(&k) || self.drill.contains(&k)
    }

    /// Правка буром (только в годном кубе — `drill_ok`): куб остаётся «изменённым только буром».
    pub fn set_drill(&mut self, x: i32, y: i32, z: i32, b: BlockState) -> bool {
        if !(MIN_Y..=MAX_Y).contains(&y) || !self.drill_ok(x >> 4, y >> 4, z >> 4) {
            return false;
        }
        if !self.set(x, y, z, b) {
            return false;
        }
        let k = self.ck(x >> 4, y >> 4, z >> 4);
        self.drill_dirty |= self.drill.insert(k);
        true
    }

    pub fn set(&mut self, x: i32, y: i32, z: i32, b: BlockState) -> bool {
        if !(MIN_Y..=MAX_Y).contains(&y) || self.kind == WorldKind::Off {
            return false;
        }
        let k = self.ck(x >> 4, y >> 4, z >> 4);
        // любая правка не буром: куб больше не «только буром»
        if self.drill.remove(&k) {
            self.drill_dirty = true;
        }
        if !self.cubes.contains_key(&k) {
            let c = self.gen(k.0, k.1, k.2, &mut None).unwrap_or_else(|| vec![AIR; 4096]);
            self.cubes.insert(k, c);
        }
        self.cubes.get_mut(&k).unwrap()[idx(x, y, z)] = b;
        self.dirty.insert(k);
        true
    }

    /// Пишет изменённые кубы на диск. Возвращает их число.
    pub fn save(&mut self) -> usize {
        self.drill_save_pre();
        let dirty: Vec<_> = self.dirty.drain().collect();
        if !dirty.is_empty() && self.kind == WorldKind::Map {
            std::fs::create_dir_all(&self.dir).ok();
        }
        for &(cx, cy, cz) in &dirty {
            let Some(c) = self.cubes.get(&(cx, cy, cz)) else { continue };
            let mut raw = Vec::with_capacity(8192);
            for b in c {
                raw.extend_from_slice(&b.to_le_bytes());
            }
            let mut e = ZlibEncoder::new(Vec::new(), Compression::default());
            e.write_all(&raw).unwrap();
            let path = self.dir.join(format!("c.{cx}.{cy}.{cz}.bin"));
            let tmp = path.with_extension("tmp");
            if std::fs::write(&tmp, e.finish().unwrap()).is_ok() {
                let _ = std::fs::rename(&tmp, &path);
            }
        }
        self.drill_save_post();
        dirty.len()
    }

    /// До кубов: из списка на диске убрать кубы, которые с тех пор правили рукой (только пересечение с текущим).
    /// Оборвётся после этого — куб с ручными блоками не окажется «только буром»; новых кубов здесь ещё нет.
    pub(crate) fn drill_save_pre(&mut self) {
        if !self.drill_dirty || self.drill_disk.iter().all(|k| self.drill.contains(k)) {
            return;
        }
        let pre: HashSet<(i32, i32, i32)> = self.drill_disk.intersection(&self.drill).copied().collect();
        if write_drill(&self.dir, &pre) {
            self.drill_disk = pre;
        }
    }

    /// После кубов: полный список. Оборвётся между кубами и им — новый куб бура окажется изменённым, но не в списке,
    /// и бур его не возьмёт (безопасная сторона).
    fn drill_save_post(&mut self) {
        if self.drill_dirty {
            self.drill_dirty = false;
            if write_drill(&self.dir, &self.drill) {
                self.drill_disk = self.drill.clone();
            }
        }
    }
}

fn write_drill(dir: &std::path::Path, set: &HashSet<(i32, i32, i32)>) -> bool {
    let mut raw = Vec::with_capacity(set.len() * 12);
    for &(cx, cy, cz) in set {
        for v in [cx, cy, cz] {
            raw.extend_from_slice(&v.to_le_bytes());
        }
    }
    let path = dir.join(DRILL_FILE);
    let tmp = path.with_extension("tmp");
    std::fs::write(&tmp, raw).is_ok() && std::fs::rename(&tmp, &path).is_ok()
}

const DRILL_FILE: &str = "drill_cubes.bin";

fn load_drill(path: &std::path::Path) -> HashSet<(i32, i32, i32)> {
    let Ok(b) = std::fs::read(path) else { return HashSet::new() };
    b.chunks_exact(12)
        .map(|c| {
            let v = |i: usize| i32::from_le_bytes([c[i], c[i + 1], c[i + 2], c[i + 3]]);
            (v(0), v(4), v(8))
        })
        .collect()
}

#[cfg(test)]
mod sao_tests {
    use super::*;
    use crate::mode::Mode;

    #[test]
    fn flat_layers() {
        let c = flat_cube(0).unwrap();
        let at = |y: usize| c[y << 8 | 5 << 4 | 7];
        assert_eq!(at(0), BEDROCK);
        assert_eq!(at(1), DIRT);
        assert_eq!(at(2), DIRT);
        assert_eq!(at(3), GRASS);
        assert!((4..16).all(|y| at(y) == AIR));
        assert!(c[..256].iter().all(|&b| b == BEDROCK));
        assert!(flat_cube(-1).is_none());
        assert!(flat_cube(1).is_none());
        assert!(flat_cube(-6250).is_none());
    }

    #[test]
    fn kinds_by_mode() {
        assert_eq!(world_kind_in(Mode::Sao, 0), WorldKind::Flat);
        assert_eq!(world_kind_in(Mode::Space, 0), WorldKind::Earth);
        assert_eq!(world_kind_in(Mode::Sao, 1), WorldKind::Off);
        assert_eq!(world_kind_in(Mode::Sao, 11), WorldKind::Off);
        assert_eq!(world_kind_in(Mode::Sao, MAP0), WorldKind::Map);
        assert!(crate::planet_world::planet_of(MAP0).is_none());
        for i in 0..WORLD_KINDS.len() {
            assert_eq!(world_kind_in(Mode::Space, i), WORLD_KINDS[i]);
        }
        // режим по умолчанию (тесты) — космос
        assert_eq!(world_kind(0), WorldKind::Earth);
    }

    #[test]
    fn earth_unchanged() {
        // слои Земли (space) прежние: камень ниже 0, земля 0..2, трава 3, бедрок на MIN_Y
        let c = earth_cube(0, 0, 0, &mut None).unwrap();
        assert_eq!(c[0], DIRT);
        assert_eq!(c[3 << 8], GRASS);
        assert_eq!(c[4 << 8], AIR);
        assert_eq!(earth_cube(0, -1, 0, &mut None).unwrap()[0], STONE);
        assert!(earth_cube(0, 1, 0, &mut None).is_none());
    }

    #[test]
    fn off_world_no_dir() {
        let dir = std::env::temp_dir().join(format!("mc189-off-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut w = World::new(dir.clone(), WorldKind::Off);
        assert!(!dir.exists());
        assert!(!w.set(0, 10, 0, STONE));
        assert_eq!(w.get(0, 10, 0), AIR);
        assert!(w.protected(0, 10, 0));
        assert_eq!(w.save(), 0);
        assert!(!dir.exists());
    }

    #[test]
    fn map_world() {
        let dir = std::env::temp_dir().join(format!("mc189-map-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut w = World::new(dir.clone(), WorldKind::Map);
        assert_eq!(w.save(), 0);
        assert!(!dir.exists()); // пустая карта папки не заводит
        assert_eq!(w.get(0, 0, 0), AIR);
        assert!(w.set(5, 70, -3, STONE));
        assert_eq!(w.save(), 1);
        let w = World::new(dir.clone(), WorldKind::Map);
        assert_eq!((w.get(5, 70, -3), w.get(5, 71, -3)), (STONE, AIR));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn flat_world_rules() {
        let dir = std::env::temp_dir().join(format!("mc189-flat-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let w = World::new(dir.clone(), WorldKind::Flat);
        assert_eq!(w.get(500, 0, 500), BEDROCK);
        assert_eq!(w.get(9700, 3, 0), GRASS); // зона замеров не генерируется
        assert_eq!(w.get(9700, 10, 0), AIR);
        assert_eq!(w.get(0, -1, 0), AIR);
        assert!(w.protected(0, 0, 0));
        assert!(w.protected(0, -5, 0));
        assert!(!w.protected(0, 1, 0));
        assert!(!w.is_full(0, -1, 0));
        let _ = std::fs::remove_dir_all(&dir);
    }
}
