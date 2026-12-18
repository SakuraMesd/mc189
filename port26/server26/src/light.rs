//! Свет 26.x на сервере (клиент берёт его из пакета чанка). Данные — у самой игры: `data26/light.txt`
//! (`tools/export/LightExport.java`): для каждого состояния свечение, гашение (0–15) и «небо проходит вниз».
//!
//! Правила как у ванили: небо 15 идёт вниз сквозь блоки, пропускающие его; дальше и свет блоков растекается во все стороны,
//! теряя max(1, гашение соседа). Считается по области 3×3 чанка вокруг нужного (свет доходит максимум на 15 блоков) —
//! без швов на границах. Секции света — 26: одна ниже мира, 24 в мире, одна выше.

use std::sync::OnceLock;

use crate::chunk::{Column, HEIGHT, MIN_Y, SECTIONS, State};

pub struct Props {
    emit: Vec<u8>,
    damp: Vec<u8>,
    sky_down: Vec<bool>,
}

static PROPS: OnceLock<Props> = OnceLock::new();

pub fn props() -> &'static Props {
    PROPS.get_or_init(|| {
        let p = crate::blocks::data_dir().join("light.txt");
        let text = std::fs::read_to_string(&p).unwrap_or_default();
        if text.is_empty() {
            eprintln!("{}: нет — свет как от камня/воздуха; сделай данные: python port26/tools/gen_data26.py", p.display());
        }
        Props::parse(&text)
    })
}

impl Props {
    pub fn parse(text: &str) -> Self {
        let mut p = Props { emit: Vec::new(), damp: Vec::new(), sky_down: Vec::new() };
        for l in text.lines() {
            let v: Vec<u32> = l.split_whitespace().filter_map(|x| x.parse().ok()).collect();
            if let [id, e, d, s] = v[..] {
                let i = id as usize;
                if p.emit.len() <= i {
                    p.emit.resize(i + 1, 0);
                    p.damp.resize(i + 1, 15);
                    p.sky_down.resize(i + 1, false);
                }
                (p.emit[i], p.damp[i], p.sky_down[i]) = (e as u8, d as u8, s == 1);
            }
        }
        p
    }
    fn emit(&self, s: State) -> u8 {
        self.emit.get(s as usize).copied().unwrap_or(0)
    }
    /// неизвестное состояние (наши блоки до C3) — как камень
    fn damp(&self, s: State) -> u8 {
        if s == 0 { 0 } else { self.damp.get(s as usize).copied().unwrap_or(15) }
    }
    fn sky_down(&self, s: State) -> bool {
        s == 0 || self.sky_down.get(s as usize).copied().unwrap_or(false)
    }
}

/// Свет одной колонки: по 26 секций × 4096, значения 0–15 (небо, блоки).
pub struct Light {
    pub sky: Vec<u8>,
    pub block: Vec<u8>,
}

/// Высота области с запасом в секцию снизу и сверху (как у секций света).
const Y0: i32 = MIN_Y - 16;
const H: usize = (HEIGHT + 32) as usize;
const W: usize = 48;

/// Свет центральной колонки `cols[4]` по колонкам 3×3 (`cols[dz*3+dx]`, dx/dz 0..3 = −1..1).
pub fn compute(cols: &[&Column; 9], p: &Props) -> Light {
    let idx = |x: usize, y: usize, z: usize| (y * W + z) * W + x;
    let mut st = vec![0 as State; W * W * H];
    for dz in 0..3 {
        for dx in 0..3 {
            let c = cols[dz * 3 + dx];
            for y in 0..HEIGHT as usize {
                for z in 0..16 {
                    for x in 0..16 {
                        st[idx(dx * 16 + x, y + 16, dz * 16 + z)] = c.blocks[x + z * 16 + y * 256];
                    }
                }
            }
        }
    }
    let mut sky = vec![0u8; W * W * H];
    let mut blk = vec![0u8; W * W * H];
    // небо: сверху вниз по столбцу
    for z in 0..W {
        for x in 0..W {
            let mut l = 15u8;
            for y in (0..H).rev() {
                let s = st[idx(x, y, z)];
                if !p.sky_down(s) {
                    l = l.saturating_sub(p.damp(s).max(1));
                }
                sky[idx(x, y, z)] = l;
            }
            let _ = l;
        }
    }
    for (i, &s) in st.iter().enumerate() {
        blk[i] = p.emit(s);
    }
    spread(&mut sky, &st, p);
    spread(&mut blk, &st, p);
    // вырезать центральную колонку
    let mut out = Light { sky: vec![0; (SECTIONS + 2) * 4096], block: vec![0; (SECTIONS + 2) * 4096] };
    for y in 0..H {
        for z in 0..16 {
            for x in 0..16 {
                let o = y * 256 + z * 16 + x;
                out.sky[o] = sky[idx(16 + x, y, 16 + z)];
                out.block[o] = blk[idx(16 + x, y, 16 + z)];
            }
        }
    }
    out
}

/// Растекание по уровням (от 15 вниз): сосед получает свет − max(1, его гашение), если это больше, чем у него есть.
fn spread(l: &mut [u8], st: &[State], p: &Props) {
    let mut buckets: Vec<Vec<u32>> = vec![Vec::new(); 16];
    for (i, &v) in l.iter().enumerate() {
        if v > 1 {
            buckets[v as usize].push(i as u32);
        }
    }
    for level in (2..=15u8).rev() {
        let cur = std::mem::take(&mut buckets[level as usize]);
        for i in cur {
            let i = i as usize;
            if l[i] != level {
                continue;
            }
            let (x, z, y) = (i % W, (i / W) % W, i / (W * W));
            let mut try_n = |j: usize| {
                let n = level.saturating_sub(p.damp(st[j]).max(1));
                if n > l[j] {
                    l[j] = n;
                    if n > 1 {
                        buckets[n as usize].push(j as u32);
                    }
                }
            };
            if x > 0 {
                try_n(i - 1);
            }
            if x + 1 < W {
                try_n(i + 1);
            }
            if z > 0 {
                try_n(i - W);
            }
            if z + 1 < W {
                try_n(i + W);
            }
            if y > 0 {
                try_n(i - W * W);
            }
            if y + 1 < H {
                try_n(i + W * W);
            }
        }
    }
}

/// Секция света → 2048 байт полубайтами (младший — чётный индекс), как ждёт клиент.
pub fn nibbles(v: &[u8]) -> Box<[u8]> {
    v.chunks_exact(2).map(|c| (c[0] & 15) | (c[1] & 15) << 4).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 0 воздух; 1 камень (гасит 15); 2 факел (светит 14, не гасит)
    fn props() -> Props {
        Props::parse("0 0 0 1\n1 0 15 0\n2 14 0 1\n")
    }
    fn at(l: &Light, x: usize, y: i32, z: usize, sky: bool) -> u8 {
        let o = ((y - MIN_Y + 16) as usize) * 256 + z * 16 + x;
        if sky { l.sky[o] } else { l.block[o] }
    }

    #[test]
    fn open_sky_and_roof() {
        let mut c = Column::empty();
        for x in 0..16 {
            for z in 0..16 {
                c.set(x, 10, z, 1); // крыша на всю колонку
            }
        }
        let e = Column::empty();
        let cols = [&e, &e, &e, &e, &c, &e, &e, &e, &e];
        let l = compute(&cols, &props());
        assert_eq!(at(&l, 8, 20, 8, true), 15);
        assert_eq!(at(&l, 8, 10, 8, true), 0); // сам камень
        // под крышей — свет приходит сбоку из соседних открытых колонок: от x=8 до открытого края (x=16) 8 шагов → 15−8
        assert_eq!(at(&l, 8, 9, 8, true), 15 - 8);
    }

    #[test]
    fn torch_light_falls_off() {
        let mut c = Column::empty();
        c.set(8, 5, 8, 2);
        let e = Column::empty();
        let cols = [&e, &e, &e, &e, &c, &e, &e, &e, &e];
        let l = compute(&cols, &props());
        assert_eq!(at(&l, 8, 5, 8, false), 14);
        assert_eq!(at(&l, 9, 5, 8, false), 13);
        assert_eq!(at(&l, 12, 5, 8, false), 10);
        assert_eq!(at(&l, 8, 5, 8, true), 15);
        assert_eq!(nibbles(&[1, 2, 3, 4]).as_ref(), &[0x21, 0x43]);
    }
}
