//! Миры планет (docs/PLANETS-V3.md, раздел C): у каждой из 9 планет свой плоский периодический мир
//! (wid 3..11, папки world_planet0..8). Рельеф, слои, руды, пещеры и растения — те же функции, что у блочных планет
//! космоса (space.rs, через PlanetCtx), но по плоскости XZ, с шумом, замкнутым с периодом W.
//! Высоты: бедрок y = 0 (неломаемый), средняя поверхность Y0, рельеф ±A. Хранение и замыкание координат — в world.rs.

use crate::space::{self, PType, PlanetCtx};
use crate::world::{BlockState, AIR, BEDROCK, DIRT, GRASS};
use std::collections::HashMap;
use std::sync::{Arc, Mutex, OnceLock};

/// Номер первого мира планет (Гея); планета ранга r — мир PLANET_BASE + r.
pub const PLANET_BASE: usize = 3;
pub const PLANET_COUNT: usize = 9;
/// Средняя высота поверхности.
pub const Y0: i32 = 384;
/// Ниже этой высоты игрок «выпал из мира».
pub const FALL_Y: i32 = -32;

pub fn planet_wid(rank: usize) -> usize {
    PLANET_BASE + rank
}

pub fn planet_of(wid: usize) -> Option<usize> {
    (PLANET_BASE..PLANET_BASE + PLANET_COUNT).contains(&wid).then(|| wid - PLANET_BASE)
}

/// Мир планеты: параметры и генератор.
pub struct PW {
    pub rank: usize,
    pub name: &'static str,
    pub t: PType,
    pub r: i32,
    pub amp: i32,
    pub seed: u64,
    /// период по X и Z (кратен 512)
    pub w: i32,
    ctx: PlanetCtx,
}

static WORLDS: OnceLock<Vec<PW>> = OnceLock::new();

pub fn all() -> &'static [PW] {
    WORLDS.get_or_init(|| {
        space::planets()
            .enumerate()
            .map(|(rank, b)| {
                let t = b.ptype.unwrap();
                let w = (((2 * b.r + 256) / 512) * 512).clamp(2560, 5120);
                let amp = b.amp;
                let cave_max = (b.r as f64 * 0.25).min(300.0);
                PW { rank, name: b.name, t, r: b.r, amp, seed: b.seed, w, ctx: PlanetCtx { t, amp, seed: b.seed, cave_max, w } }
            })
            .collect()
    })
}

pub fn get(rank: usize) -> &'static PW {
    &all()[rank]
}

/// Период мира планеты по номеру мира.
pub fn wrap_of(wid: usize) -> Option<i32> {
    planet_of(wid).map(|r| get(r).w)
}

/// «планета Гея» — для сообщений.
pub fn title(rank: usize) -> &'static str {
    static T: OnceLock<Vec<&'static str>> = OnceLock::new();
    T.get_or_init(|| all().iter().map(|p| &*Box::leak(format!("планета {}", p.name).into_boxed_str())).collect())[rank]
}

/// Планета по названию (в любом регистре, русское или латиницей).
pub fn by_name(s: &str) -> Option<usize> {
    let s = s.to_lowercase();
    all().iter().position(|p| p.name.to_lowercase() == s || space::translit_of(p.name) == s)
}

fn stone(t: PType) -> BlockState {
    space::stone_of(t)
}

type Cube = Vec<BlockState>;

impl PW {
    /// Высота входа и выхода (раздел C.3).
    pub fn y_in(&self) -> i32 {
        Y0 + self.amp + 400
    }
    pub fn y_out(&self) -> i32 {
        Y0 + self.amp + 600
    }

    /// Целое число ячеек на период для ячейки размером cell блоков.
    fn fbm2(&self, x: f64, z: f64, cell: f64, yoff: f64, seed: u64) -> f64 {
        self.ctx.fbm(x, yoff * cell, z, cell, seed)
    }

    /// Сдвиг поверхности (в блоках, до квантования террас ИИ) в столбце (x, z) — центр блока.
    fn relief(&self, x: f64, z: f64) -> f64 {
        let a = self.amp as f64;
        let r = self.r as f64;
        let s = self.seed;
        let w = self.w as f64;
        let g = |f: f64| ((f - 0.5) * 3.4).clamp(-1.0, 1.0);
        let big = g(self.fbm2(x, z, r / 6.0, 17.3, s + 1)); // масштаб ≈ r/6
        let fine_raw = self.fbm2(x, z, r / 30.0, 3.1, s + 2); // ≈ r/30
        let fine = g(fine_raw);
        let v = match self.t {
            PType::Living => 0.78 * big + 0.22 * fine,
            PType::Acid => 0.7 * big + 0.3 * fine,
            PType::Desert => {
                // дюны: гребни шагом ≈ 30 блоков, вытянуты по X
                let px = space::period(self.w, 30.0 / 0.35);
                let pz = space::period(self.w, 30.0);
                let d = space::fbm_p(x * px as f64 / w + 5.0, 3.3, z * pz as f64 / w + 9.0, s + 3, px, pz);
                let ridge = 1.0 - (2.0 * d - 1.0).abs() * 2.2;
                0.35 * big + 0.65 * ridge.clamp(-1.0, 1.0)
            }
            PType::Ice => {
                let ridge = 1.0 - (2.0 * fine_raw - 1.0).abs() * 3.0;
                0.6 * big + 0.4 * ridge.clamp(-1.0, 1.0)
            }
            PType::Volcanic => 0.65 * big + 0.2 * fine + self.craters(x, z),
            PType::Ai => 0.85 * big + 0.15 * fine,
        };
        (v * a).clamp(-a, a)
    }

    /// Кратеры вулканической планеты: чаши с валом; ячейки на плоскости XZ с замкнутым индексом.
    fn craters(&self, x: f64, z: f64) -> f64 {
        let n = ((7.0 * self.w as f64 / self.r as f64).round() as i64).max(1);
        let cs = self.w as f64 / n as f64;
        let (qx, qz) = (x / cs, z / cs);
        let (c0, c1) = (qx.floor() as i64, qz.floor() as i64);
        let mut v = 0.0;
        for dx in -1..=1 {
            for dz in -1..=1 {
                let (cx, cz) = (c0 + dx, c1 + dz);
                let (hx, hz) = (cx.rem_euclid(n), cz.rem_euclid(n));
                let h = |k: u64| space::unit_of(space::h3_of(hx, hz, 0, self.seed + 40 + k));
                if h(0) > 0.3 {
                    continue;
                }
                let p = (cx as f64 + h(1), cz as f64 + h(3));
                let cr = 0.22 + h(4) * 0.25;
                let d = ((qx - p.0).powi(2) + (qz - p.1).powi(2)).sqrt() / cr;
                if d < 1.6 {
                    let bowl = if d < 1.0 { -1.1 * (1.0 - d * d) } else { 0.0 };
                    let rim = 0.45 * (-((d - 1.0) / 0.2).powi(2)).exp();
                    v += bowl + rim;
                }
            }
        }
        v
    }

    /// Сдвиг поверхности h в столбце (x, z) (любые целые координаты — мир замкнут).
    pub fn shift(&self, x: i32, z: i32) -> f64 {
        let (x, z) = (x.rem_euclid(self.w), z.rem_euclid(self.w));
        space::shape_h(self.t, self.relief(x as f64 + 0.5, z as f64 + 0.5))
    }

    /// (y верхнего твёрдого блока, сдвиг h) в столбце (x, z).
    pub fn column_h(&self, x: i32, z: i32) -> (i32, f64) {
        let h = self.shift(x, z);
        ((Y0 as f64 + h - 0.5).floor() as i32, h)
    }

    /// Куб целиком в недрах (ниже пещер при любом рельефе): сплошной камень с рудами.
    fn deep(&self, y0: i32) -> bool {
        (y0 + 16) as f64 <= Y0 as f64 - self.amp as f64 - self.ctx.cave_max - 2.0
    }

    /// Полоса поверхности в мировых номерах кубов (lo, hi): от двух кубов ниже самого низкого рельефа до верха
    /// рельефа с растениями. Высокому клиенту над ней глубже lo не шлём (stream.rs, main.rs `want_layers`).
    pub fn surface_band(&self) -> (i32, i32) {
        (((Y0 - self.amp) >> 4) - 2, ((Y0 + self.amp + 12) >> 4) + 1)
    }

    /// Куб целиком из непрозрачных блоков (без генерации).
    pub fn full(&self, cy: i32) -> bool {
        cy >= 0 && self.deep(cy * 16)
    }

    /// Куб 16³ мира планеты; None — воздух. Координаты любые, берутся по модулю периода.
    pub fn gen(&self, cx: i32, cy: i32, cz: i32) -> Option<Cube> {
        let n = self.w / 16;
        let (cx, cz) = (cx.rem_euclid(n), cz.rem_euclid(n));
        if cy < 0 {
            return None;
        }
        let (x0, y0, z0) = (cx * 16, cy * 16, cz * 16);
        let a = self.amp as f64;
        if (y0 as f64) > Y0 as f64 + a + 12.0 {
            // над рельефом пусто — кроме шпилей башен ИИ (space_towers.rs; граница поднята до их верха)
            if !crate::space_towers::touches(self.rank, x0, y0, z0) {
                return None;
            }
            let mut c = vec![AIR; 4096];
            crate::space_towers::stamp(self.rank, x0, y0, z0, &mut c);
            return c.iter().any(|&b| b != AIR).then_some(c);
        }
        let t = self.t;
        let pc = &self.ctx;
        let d0_of = |_x: i32, y: i32, _z: i32| Y0 as f64 - (y as f64 + 0.5);
        let bedrock = |c: &mut Cube| {
            if cy == 0 {
                c[..256].fill(BEDROCK);
            }
        };
        if self.deep(y0) {
            let mut c = vec![stone(t); 4096];
            space::veins_c(pc, x0, y0, z0, &mut c, &d0_of);
            crate::space_towers::stamp(self.rank, x0, y0, z0, &mut c);
            bedrock(&mut c);
            return Some(c);
        }
        // сдвиги поверхности по столбцам куба
        let mut hs = [0.0f64; 256];
        for lz in 0..16 {
            for lx in 0..16 {
                hs[lz * 16 + lx] = space::shape_h(t, self.relief((x0 + lx as i32) as f64 + 0.5, (z0 + lz as i32) as f64 + 0.5));
            }
        }
        // глубины по кубу (для пещер)
        let d_hi = Y0 as f64 + a - (y0 - 1) as f64;
        let d_lo = Y0 as f64 - a - (y0 + 16) as f64;
        let caves = d_hi >= 6.0 && d_lo <= pc.cave_max;
        let o = [x0 as f64, (y0 - 1) as f64, z0 as f64];
        let cg = caves.then(|| {
            (
                space::Grid::<5>::new(o, |x, y, z| pc.cave(x, y, z, self.seed + 60)),
                space::Grid::<5>::new(o, |x, y, z| pc.cave(x, y, z, self.seed + 61)),
            )
        });
        // 17 слоёв: y0−1 (для растений на нижнем слое) … y0+15
        let mut arr = vec![AIR; 17 * 256];
        let mut dry = vec![false; 17 * 256];
        let mut any = false;
        for ly in 0..17 {
            let y = y0 - 1 + ly as i32;
            let fy = y as f64 + 0.5;
            if fy > Y0 as f64 + a + 0.5 {
                continue; // выше любого рельефа и любой жидкости
            }
            for lz in 0..16 {
                let z = z0 + lz as i32;
                for lx in 0..16 {
                    let x = x0 + lx as i32;
                    let h = hs[lz * 16 + lx];
                    let d = (Y0 as f64 + h) - fy;
                    let (bs, top) = space::classify_c(pc, x, y, z, d, h, (x, z), || {
                        let (g1, g2) = cg.as_ref().unwrap();
                        (g1.at(x as f64 + 0.5, fy, z as f64 + 0.5), g2.at(x as f64 + 0.5, fy, z as f64 + 0.5))
                    });
                    let i = ly << 8 | lz << 4 | lx;
                    arr[i] = bs;
                    dry[i] = top;
                    any |= bs != AIR;
                }
            }
        }
        let mut c = arr.split_off(256);
        if any {
            space::veins_c(pc, x0, y0, z0, &mut c, &d0_of);
            let hfun = |x: f64, _y: f64, z: f64| hs[((z.floor() as i32 - z0) as usize) * 16 + (x.floor() as i32 - x0) as usize];
            space::decorate_c(pc, x0, y0, z0, &mut c, &dry, &hfun, &|_, _, _| true);
        }
        // руины (space_ruins.rs; сетка ячеек замкнута, постройки шов не пересекают) — и в воздушных кубах над рельефом
        crate::space_ruins::stamp(crate::space_ruins::Src::World(self), x0, y0, z0, &mut c);
        // башни ИИ (space_towers.rs): места, выбранные сервером при старте (towers.json)
        crate::space_towers::stamp(self.rank, x0, y0, z0, &mut c);
        bedrock(&mut c);
        c.iter().any(|&b| b != AIR).then_some(c)
    }

    /// Самый верхний непустой блок столбца в пределах y_lo..=y_hi по генератору.
    pub fn column_top(&self, x: i32, z: i32, y_lo: i32, y_hi: i32, cache: &mut HashMap<(i32, i32, i32), Option<Cube>>) -> Option<(i32, BlockState)> {
        let mut y = y_hi;
        while y >= y_lo {
            let key = (x >> 4, y >> 4, z >> 4);
            let c = cache.entry(key).or_insert_with(|| self.gen(key.0, key.1, key.2));
            match c {
                Some(c) => {
                    let bs = c[(((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | (x & 15) as usize];
                    if bs != AIR {
                        return Some((y, bs));
                    }
                    y -= 1;
                }
                None => y = (y & !15) - 1,
            }
        }
        None
    }

    /// Место появления: ближайший к (W/2, W/2) сухой столбец без растений; (x, y ног, z).
    pub fn landing(&self) -> (f64, f64, f64) {
        let mid = self.w / 2;
        let a = self.amp as f64;
        let mut cache = HashMap::new();
        let top0 = space::top_block_c(&self.ctx, 0, 0, 0, 0.0, (0, 0));
        let ok_top = |bs: BlockState| bs == top0 || bs == GRASS || bs == DIRT || bs == space::SAND || bs == space::SNOW || bs == space::pal().ai_plating;
        for ring in 0..60 {
            for k in 0..(ring * 8).max(1) {
                let ang = k as f64 / (ring * 8).max(1) as f64 * std::f64::consts::TAU;
                let (x, z) = (mid + (ring as f64 * 12.0 * ang.cos()) as i32, mid + (ring as f64 * 12.0 * ang.sin()) as i32);
                let (sy, h) = self.column_h(x, z);
                if space::fluid_level(self.t, a).is_some_and(|(lvl, _)| h < lvl + 2.0) {
                    continue;
                }
                if let Some((y, bs)) = self.column_top(x, z, sy - 8, sy + 16, &mut cache) {
                    if ok_top(bs) {
                        return (x as f64 + 0.5, (y + 1) as f64, z as f64 + 0.5);
                    }
                }
            }
        }
        (mid as f64 + 0.5, (Y0 + self.amp + 2) as f64, mid as f64 + 0.5)
    }

    /// Куда поставить игрока без опоры (вышел из сети в воздухе, выпал из мира): над поверхностью столбца.
    pub fn surface_stand(&self, x: f64, z: f64) -> f64 {
        let (sy, _) = self.column_h(x.floor() as i32, z.floor() as i32);
        // жидкость: стоим над водой, не в ней
        let lvl = space::fluid_level(self.t, self.amp as f64).map_or(sy, |(l, _)| (Y0 as f64 + l).floor() as i32);
        (sy.max(lvl) + 2) as f64
    }
}

/// Сколько блоков над поверхностью генератора искать свободное место (дома и башни игроков).
pub const STAND_UP: i32 = 512;

/// Высота ног без опоры (вход в воздухе, падение под мир) в мире планеты rank: над поверхностью генератора,
/// но выше построенного игроками — первые два блока воздуха в настоящем столбце мира.
pub fn stand_in(w: &crate::world::World, rank: usize, x: f64, z: f64) -> f64 {
    let y0 = get(rank).surface_stand(x, z);
    w.free_above(x.floor() as i32, y0 as i32, z.floor() as i32, STAND_UP) as f64
}

// ---------- карта планеты (для превью и клиента) ----------

/// Карта n×n: цвет верхнего блока (RGB) + тень по высоте и склону, высота u8.
pub struct PMap {
    pub n: usize,
    pub rgb: Vec<u32>,
    pub height: Vec<u8>,
}

/// Карта по функции высоты, без генерации кубов; кэшируется.
pub fn map(rank: usize, n: usize) -> Arc<PMap> {
    static CACHE: OnceLock<Mutex<HashMap<(usize, usize), Arc<PMap>>>> = OnceLock::new();
    let cache = CACHE.get_or_init(|| Mutex::new(HashMap::new()));
    if let Some(m) = cache.lock().unwrap().get(&(rank, n)) {
        return m.clone();
    }
    let m = Arc::new(build_map(get(rank), n));
    cache.lock().unwrap().insert((rank, n), m.clone());
    m
}

fn build_map(p: &PW, n: usize) -> PMap {
    let a = p.amp as f64;
    let mut col = vec![0u32; n * n];
    let mut hs = vec![0.0f64; n * n];
    let mut height = vec![0u8; n * n];
    for j in 0..n {
        for i in 0..n {
            let x = ((i as f64 + 0.5) / n as f64 * p.w as f64) as i32;
            let z = ((j as f64 + 0.5) / n as f64 * p.w as f64) as i32;
            let (y, h) = p.column_h(x, z);
            hs[j * n + i] = y as f64;
            height[j * n + i] = (((h + a) / (2.0 * a).max(1.0)) * 255.0).clamp(0.0, 255.0) as u8;
            col[j * n + i] = match space::fluid_level(p.t, a) {
                Some((lvl, fl)) if h < lvl => space::shade(space::block_rgb(fl), 0.75 + 0.25 * (h - lvl + a) / a),
                _ => space::block_rgb(space::top_block_c(&p.ctx, x, y, z, h, (x, z))),
            };
        }
    }
    let px = p.w as f64 / n as f64;
    let src = col.clone();
    for j in 0..n {
        for i in 0..n {
            // сосед «северо-запад» с замыканием (карта — тор)
            let (i1, j1) = ((i + n - 1) % n, (j + n - 1) % n);
            let (h0, h1) = (hs[j * n + i], hs[j1 * n + i1]);
            let slope = ((h0 - h1) / px).clamp(-1.5, 1.5);
            let k = (0.78 + 0.22 * (h0 - Y0 as f64 + a) / (2.0 * a).max(1.0)) * (1.0 + 0.35 * slope);
            col[j * n + i] = space::shade(src[j * n + i], k);
        }
    }
    PMap { n, rgb: col, height }
}

// ---------- сводка и превью ----------

/// Средняя скорость генерации куба на поверхности (мс) у места посадки: 9×9 столбцов × 6 по высоте.
pub fn surface_speed(p: &PW) -> (f64, usize) {
    let (lx, ly, lz) = p.landing();
    let (cx, cy, cz) = ((lx as i32) >> 4, (ly as i32) >> 4, (lz as i32) >> 4);
    let t = std::time::Instant::now();
    let mut n = 0;
    for dx in -4..=4 {
        for dz in -4..=4 {
            for dy in -3..3 {
                std::hint::black_box(p.gen(cx + dx, cy + dy, cz + dz));
                n += 1;
            }
        }
    }
    (t.elapsed().as_secs_f64() * 1000.0 / n as f64, n)
}

/// Сводка миров планет (--space-info).
pub fn info() {
    println!("миры планет (wid {}..{}):", PLANET_BASE, PLANET_BASE + PLANET_COUNT - 1);
    let mut all = 0.0;
    for p in all_worlds() {
        let (ms, n) = surface_speed(p);
        all += ms;
        let t = std::time::Instant::now();
        let mut k = 0;
        for i in 0..2000 {
            std::hint::black_box(p.gen(i % 160, (Y0 + p.amp + 20) / 16 + 2, i / 13));
            k += 1;
        }
        let air_us = t.elapsed().as_secs_f64() * 1e6 / k as f64;
        println!(
            "  wid {:>2} {:8} {:13} W={} ({} чанков по стороне) A={} Y0={} Y_IN={} Y_OUT={}  куб поверхности {ms:.3} мс ({n} кубов), воздух {air_us:.1} мкс",
            planet_wid(p.rank), p.name, p.t.title(), p.w, p.w / 16, p.amp, Y0, p.y_in(), p.y_out()
        );
    }
    println!("поверхность миров планет: в среднем {:.3} мс на куб (норма ≤ 2 мс)", all / PLANET_COUNT as f64);
}

fn all_worlds() -> &'static [PW] {
    all()
}

const BG: u32 = 0x0A0A14;

/// Вертикальный разрез 512×512 блоков у места посадки по генератору (слои, пещеры, жилы руд, растения), блок = пиксель.
fn preview_slice(p: &PW) -> Vec<u32> {
    let (lx, _, lz) = p.landing();
    let x0 = lx as i32 - 256;
    let ytop = Y0 + p.amp + 10;
    let z = lz as i32;
    let mut col = vec![BG; 512 * 512];
    let mut cy = (ytop - 511).max(0) >> 4;
    while cy <= ytop >> 4 {
        for cx in (x0 >> 4)..=((x0 + 511) >> 4) {
            if let Some(c) = p.gen(cx, cy, z >> 4) {
                for ly in 0..16 {
                    for lxx in 0..16 {
                        let (x, y) = (cx * 16 + lxx, cy * 16 + ly);
                        if x < x0 || x >= x0 + 512 || y > ytop || y <= ytop - 512 {
                            continue;
                        }
                        let bs = c[((ly as usize) << 8) | (((z & 15) as usize) << 4) | lxx as usize];
                        if bs != AIR {
                            col[((ytop - y) as usize) * 512 + (x - x0) as usize] = space::block_rgb(bs);
                        }
                    }
                }
            }
        }
        cy += 1;
    }
    col
}

/// Вид сверху 128×128 блоков у места посадки по генератору (растения, деревья), 4 пикселя на блок.
fn preview_surface(p: &PW) -> Vec<u32> {
    let (lx, ly, lz) = p.landing();
    let (x0, z0) = (lx as i32 - 64, lz as i32 - 64);
    let mut cache = HashMap::new();
    let mut col = vec![BG; 512 * 512];
    let mut hs = vec![0i32; 128 * 128];
    let mut cs = vec![BG; 128 * 128];
    for j in 0..128 {
        for i in 0..128 {
            if let Some((y, bs)) = p.column_top(x0 + i as i32, z0 + j as i32, ly as i32 - 2 * p.amp - 24, ly as i32 + 2 * p.amp + 24, &mut cache) {
                hs[j * 128 + i] = y;
                cs[j * 128 + i] = space::block_rgb(bs);
            }
        }
    }
    for j in 0..128 {
        for i in 0..128 {
            let h0 = hs[j * 128 + i];
            let h1 = if i > 0 && j > 0 { hs[(j - 1) * 128 + i - 1] } else { h0 };
            let k = 1.0 + 0.12 * ((h0 - h1) as f64).clamp(-3.0, 3.0) + 0.006 * (h0 as f64 - ly);
            let c = space::shade(cs[j * 128 + i], k);
            for dy in 0..4 {
                for dx in 0..4 {
                    col[(j * 4 + dy) * 512 + i * 4 + dx] = c;
                }
            }
        }
    }
    col
}

/// --planet-preview <папка>: на каждый мир планеты pw<NN>_<имя>_top.png (вся карта 512×512), _slice.png (разрез)
/// и лист pw<NN>_<имя>.png (1024×1024: карта | у места посадки / разрез 512×512 на всю ширину нижней половины).
pub fn preview(dir: &std::path::Path) -> std::io::Result<()> {
    std::fs::create_dir_all(dir)?;
    let res: Vec<std::io::Result<String>> = std::thread::scope(|s| {
        let hs: Vec<_> = all()
            .iter()
            .map(|p| {
                s.spawn(move || {
                    let t0 = std::time::Instant::now();
                    let top = map(p.rank, 512).rgb.clone();
                    let (surf, slice) = (preview_surface(p), preview_slice(p));
                    let name = format!("pw{:02}_{}", p.rank, space::translit_of(p.name));
                    space::write_png(&dir.join(format!("{name}_top.png")), 512, 512, &top)?;
                    space::write_png(&dir.join(format!("{name}_slice.png")), 512, 512, &slice)?;
                    let mut sheet = vec![0u32; 1024 * 1024];
                    for (q, img) in [&top, &surf, &slice].into_iter().enumerate() {
                        let (ox, oy) = ((q % 2) * 512, (q / 2) * 512);
                        for y in 0..512 {
                            sheet[(oy + y) * 1024 + ox..(oy + y) * 1024 + ox + 512].copy_from_slice(&img[y * 512..y * 512 + 512]);
                        }
                    }
                    space::write_png(&dir.join(format!("{name}.png")), 1024, 1024, &sheet)?;
                    Ok(format!("{name}: {} W={} — {:?}", p.t.title(), p.w, t0.elapsed()))
                })
            })
            .collect();
        hs.into_iter().map(|h| h.join().unwrap()).collect()
    });
    for r in res {
        println!("{}", r?);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::space::ores_table;

    #[test]
    fn sizes_and_numbers() {
        assert_eq!(all().len(), PLANET_COUNT);
        for p in all() {
            assert!(p.w % 512 == 0 && (2560..=5120).contains(&p.w), "{}: W={}", p.name, p.w);
            assert_eq!(planet_of(planet_wid(p.rank)), Some(p.rank));
            assert_eq!(wrap_of(planet_wid(p.rank)), Some(p.w));
        }
        assert_eq!(planet_of(2), None);
        assert_eq!(planet_of(12), None);
        assert_eq!(all()[0].w, 5120); // Гея r=2500
        assert_eq!(by_name("гея"), Some(0));
        assert_eq!(by_name("Нексус"), Some(8));
        assert_eq!(by_name("geya"), Some(0));
    }

    /// Шов: разность высот через границу не больше наибольшего перепада внутри мира (по X, по Z, и для пещерного шума).
    #[test]
    fn seam_smooth() {
        for p in all() {
            let w = p.w;
            let step = |x0: i32, z0: i32, dx: i32, dz: i32| (p.shift(x0 + dx, z0 + dz) - p.shift(x0, z0)).abs();
            let (mut mx, mut mz) = (0.0f64, 0.0f64);
            for k in 0..w / 4 {
                let (x, z) = (k * 4, (k * 7) % w);
                mx = mx.max(step(x, z, 1, 0));
                mz = mz.max(step(z, x, 0, 1));
            }
            for k in (0..w).step_by(5) {
                assert!(step(w - 1, k, 1, 0) <= mx + 1e-9, "{}: шов по X: {} > {mx}", p.name, step(w - 1, k, 1, 0));
                assert!(step(k, w - 1, 0, 1) <= mz + 1e-9, "{}: шов по Z: {} > {mz}", p.name, step(k, w - 1, 0, 1));
                // и точное совпадение образов
                assert_eq!(p.shift(-1, k), p.shift(w - 1, k));
                assert_eq!(p.shift(w, k), p.shift(0, k));
                assert_eq!(p.shift(k, w + 3), p.shift(k, 3));
            }
            // пещерный шум и пятна слоёв
            let c = |x: f64, y: f64, z: f64| p.ctx.cave(x, y, z, p.seed + 60);
            let mut mc = 0.0f64;
            for k in 0..2000 {
                let (x, y, z) = (k as f64 * 1.9 % w as f64, 50.0 + (k % 37) as f64 * 3.0, (k as f64 * 3.1) % w as f64);
                mc = mc.max((c(x + 1.0, y, z) - c(x, y, z)).abs());
            }
            for k in 0..500 {
                let (y, z) = (50.0 + k as f64, (k as f64 * 5.3) % w as f64);
                assert!((c(w as f64, y, z) - c(0.0, y, z)).abs() < 1e-9);
                assert!((c(w as f64 - 1.0, y, z) - c(w as f64, y, z)).abs() <= mc + 1e-9, "{}: шов пещер", p.name);
            }
            let sp = |x: f64| p.ctx.fbm(x, 100.0, 10.0, 18.0, 5);
            assert!((sp(w as f64) - sp(0.0)).abs() < 1e-9);
        }
    }

    /// Куб за швом — тот же куб; жилы у шва целы с обеих сторон.
    #[test]
    fn seam_cubes_and_veins() {
        for p in all() {
            let n = p.w / 16;
            for cy in [0, 5, 15, (Y0 + p.amp) / 16, (Y0 + p.amp) / 16 + 1] {
                for cz in [-1, 0, 7, n - 1] {
                    assert_eq!(p.gen(-1, cy, cz), p.gen(n - 1, cy, cz), "{}", p.name);
                    assert_eq!(p.gen(n, cy, cz), p.gen(0, cy, cz));
                }
                for cx in [-1, 0, 11, n - 1] {
                    assert_eq!(p.gen(cx, cy, -1), p.gen(cx, cy, n - 1));
                }
            }
            // жилы: одинаковый результат для куба в −16 и в W−16 (и в 0 и в W)
            let d0 = |_x: i32, y: i32, _z: i32| Y0 as f64 - (y as f64 + 0.5);
            let mut ores = 0;
            for y0 in (16..300).step_by(16) {
                for z0 in [0, 64, p.w - 16] {
                    let mk = |x0: i32| {
                        let mut c = vec![stone(p.t); 4096];
                        space::veins_c(&p.ctx, x0, y0, z0, &mut c, &d0);
                        c
                    };
                    let (a, b) = (mk(-16), mk(p.w - 16));
                    assert_eq!(a, b, "{}: жилы у шва", p.name);
                    assert_eq!(mk(0), mk(p.w));
                    ores += a.iter().filter(|&&s| s != stone(p.t)).count();
                }
            }
            assert!(ores > 0, "{}: у шва нет руды", p.name);
        }
    }

    /// Слои, пещеры и руды по типам (перенос layers_caves_ores).
    #[test]
    fn layers_caves_ores() {
        let all_ores: Vec<BlockState> = [PType::Living, PType::Desert, PType::Ice, PType::Volcanic, PType::Acid, PType::Ai]
            .iter()
            .flat_map(|&t| ores_table(t).iter().map(|o| o.1))
            .collect();
        let pal = space::pal();
        for p in all() {
            let (lx, ly, lz) = p.landing();
            let mut cache = HashMap::new();
            let mut tops = HashMap::<BlockState, usize>::new();
            for k in 0..64 {
                let (x, z) = (lx as i32 + (k % 8) * 5 - 20, lz as i32 + (k / 8) * 5 - 20);
                if let Some((_, bs)) = p.column_top(x, z, ly as i32 - 120, ly as i32 + 120, &mut cache) {
                    *tops.entry(bs).or_default() += 1;
                }
            }
            let water = crate::world::block(9, 0);
            let lava = crate::world::block(11, 0);
            let want: Vec<BlockState> = match p.t {
                PType::Living => vec![GRASS, space::SAND, water, crate::world::block(31, 1), crate::world::block(31, 2), crate::world::block(18, 4), crate::world::block(17, 0), crate::world::block(37, 0)],
                PType::Desert => vec![space::SAND, crate::world::block(13, 0), crate::world::block(81, 0), crate::world::block(32, 0)],
                PType::Ice => vec![space::SNOW, pal.blue_ice],
                PType::Volcanic => vec![pal.basalt, pal.blackstone, pal.magma, lava],
                PType::Acid => vec![pal.crimson_nylium, crate::world::block(159, 13), crate::world::block(159, 5), crate::world::block(165, 0), pal.toxic_mushroom, pal.crimson_fungus],
                PType::Ai => vec![pal.ai_plating, pal.ai_conduit],
            };
            let good: usize = tops.iter().filter(|(k, _)| want.contains(k) || (**k >> 4 == 38)).map(|e| e.1).sum();
            assert!(good >= 56, "{}: верх не тот: {tops:?}", p.name);
            let (mut cave, mut own, mut foreign) = (0usize, std::collections::HashSet::new(), 0usize);
            let (cx, cy, cz) = ((lx as i32) >> 4, (ly as i32) >> 4, (lz as i32) >> 4);
            for dx in 0..6 {
                for dz in 0..6 {
                    for dy in 1..20 {
                        if cy - dy < 0 {
                            continue;
                        }
                        let Some(c) = p.gen(cx + dx, cy - dy, cz + dz) else { continue };
                        for (i, &s) in c.iter().enumerate() {
                            let (x, y, z) = ((cx + dx) * 16 + (i & 15) as i32, (cy - dy) * 16 + (i >> 8) as i32, (cz + dz) * 16 + ((i >> 4) & 15) as i32);
                            if s == AIR || s == lava {
                                if (Y0 as f64 + p.shift(x, z)) - (y as f64 + 0.5) > 8.0 {
                                    cave += 1;
                                }
                            } else if ores_table(p.t).iter().any(|o| o.1 == s) {
                                own.insert(s);
                            } else if all_ores.contains(&s) && s != pal.obsidian_shale {
                                foreign += 1;
                            }
                        }
                    }
                }
            }
            let common = ores_table(p.t).iter().filter(|o| o.0 >= 6.0).count();
            assert!(cave > 50, "{}: пещер нет ({cave})", p.name);
            assert!(own.len() >= common, "{}: руд своего типа {} из {common}", p.name, own.len());
            assert_eq!(foreign, 0, "{}: чужие руды", p.name);
        }
    }

    /// Недра: full() ⇒ куб из непрозрачных блоков; бедрок на y = 0; над рельефом пусто.
    #[test]
    fn stand_in_sees_buildings() {
        // ревью: вход в воздухе над своим домом — не в стены дома, а над ним
        use crate::world::{World, WorldKind, STONE};
        let dir = std::env::temp_dir().join(format!("mc189-stand-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let r = 3;
        let mut w = World::new(dir.clone(), WorldKind::Planet(r as u8));
        let (lx, _, lz) = get(r).landing();
        let (x, z) = (lx.floor() as i32, lz.floor() as i32);
        let s0 = stand_in(&w, r, lx, lz) as i32;
        assert!(s0 >= get(r).surface_stand(lx, lz) as i32);
        assert_eq!((w.get(x, s0, z), w.get(x, s0 + 1, z)), (AIR, AIR));
        // дом 10 блоков от поверхности вверх: ноги — над крышей
        for y in s0 - 1..s0 + 9 {
            assert!(w.set(x, y, z, STONE));
        }
        assert_eq!(stand_in(&w, r, lx, lz) as i32, s0 + 9);
        // щель в один блок под потолком — мала, выше крыши
        assert!(w.set(x, s0 + 10, z, STONE));
        assert_eq!(stand_in(&w, r, lx, lz) as i32, s0 + 11);
        // в любом образе столбца — то же
        let wf = get(r).w as f64;
        assert_eq!(stand_in(&w, r, lx + wf, lz - 3.0 * wf) as i32, s0 + 11);
        // башня выше предела — остаётся поверхность генератора (без паники и вечного поиска)
        for y in s0 - 1..s0 + STAND_UP + 4 {
            w.set(x, y, z, STONE);
        }
        assert_eq!(stand_in(&w, r, lx, lz) as i32, get(r).surface_stand(lx, lz) as i32);
        let _ = stand_in(&w, r, f64::NAN, 1e300);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn deep_bedrock_air() {
        for p in all() {
            let c = p.gen(3, 0, 4).unwrap();
            assert!(p.full(0));
            assert!(!p.full(-1));
            assert!(c.iter().all(|&s| crate::world::opaque(s >> 4)), "{}: в недрах не сплошное", p.name);
            assert!(c[..256].iter().all(|&s| s == BEDROCK), "{}: бедрок", p.name);
            assert!(c[256..].iter().all(|&s| s != BEDROCK));
            assert!(!p.full(((Y0 + p.amp) / 16) + 1));
            assert!(p.gen(1, (Y0 + p.amp) / 16 + 2, 1).is_none(), "{}: над рельефом не пусто", p.name);
            assert!(p.gen(1, -1, 1).is_none());
            let (sy, _) = p.column_h(100, 100);
            let c = p.gen(100 >> 4, (sy - 1) >> 4, 100 >> 4).unwrap();
            assert!(c.iter().any(|&s| s != AIR));
        }
    }

    /// Скорость (release): куб поверхности ≤ 2 мс, воздух над рельефом < 5 мкс.
    #[test]
    fn speed_ok() {
        if cfg!(debug_assertions) {
            return;
        }
        let mut all_ms = 0.0;
        for p in all() {
            all_ms += surface_speed(p).0;
            let t = std::time::Instant::now();
            for i in 0..5000 {
                std::hint::black_box(p.gen(i % 100, (Y0 + p.amp) / 16 + 3, i / 100));
            }
            let us = t.elapsed().as_secs_f64() * 1e6 / 5000.0;
            assert!(us < 5.0, "{}: воздух {us:.2} мкс", p.name);
        }
        let avg = all_ms / PLANET_COUNT as f64;
        println!("поверхность миров планет: {avg:.3} мс на куб");
        assert!(avg <= 2.0, "медленно: {avg:.3} мс");
    }

    #[test]
    fn map_ok() {
        let m = map(0, 64);
        assert_eq!((m.rgb.len(), m.height.len()), (4096, 4096));
        assert!(Arc::ptr_eq(&m, &map(0, 64)));
    }
}
