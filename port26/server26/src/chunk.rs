//! Чанк 26.x для пакета LevelChunkWithLight: секции 16³ с палитрами, карты высот, свет.
//!
//! Мир обычной высоты (высоких чанков нет, docs/PORT-26.md): измерение overworld, y = −64…319 — 24 секции,
//! света — 26 секций (по одной ниже и выше мира).

pub const MIN_Y: i32 = -64;
pub const HEIGHT: i32 = 384;
pub const SECTIONS: usize = (HEIGHT / 16) as usize;

/// Номер состояния блока 26.4.1 (из отчёта Mojang blocks.json).
pub type State = u32;
pub const AIR: State = 0;

/// Колонка 16×384×16: состояния блоков, x + z·16 + (y−MIN_Y)·256.
#[derive(Clone)]
pub struct Column {
    pub blocks: Vec<State>,
}

impl Column {
    pub fn empty() -> Self {
        Column { blocks: vec![AIR; 16 * 16 * HEIGHT as usize] }
    }
    fn idx(x: usize, y: i32, z: usize) -> usize {
        x + z * 16 + (y - MIN_Y) as usize * 256
    }
    pub fn set(&mut self, x: usize, y: i32, z: usize, s: State) {
        if (MIN_Y..MIN_Y + HEIGHT).contains(&y) {
            let i = Self::idx(x, y, z);
            self.blocks[i] = s;
        }
    }
    pub fn get(&self, x: usize, y: i32, z: usize) -> State {
        if (MIN_Y..MIN_Y + HEIGHT).contains(&y) { self.blocks[Self::idx(x, y, z)] } else { AIR }
    }

    /// Секции подряд — поле `buffer` пакета LevelChunkPacketData. `biome` — номер биома в присланном реестре.
    pub fn sections(&self, biome: u32) -> Vec<u8> {
        let mut out = Vec::with_capacity(SECTIONS * 64);
        for s in 0..SECTIONS {
            let sec = &self.blocks[s * 4096..(s + 1) * 4096];
            let solid = sec.iter().filter(|&&b| b != AIR).count() as i16;
            out.extend_from_slice(&solid.to_be_bytes());
            // с 26.x — ещё счётчик жидкостей в секции: вода, лава, блоки с водой (waterlogged, водоросли…) — по правилу
            // самой игры (azalea FluidState из состояния); наши блоки honoka: — без жидкости
            let fluids = sec.iter().filter(|&&b| has_fluid(b)).count() as u16;
            out.extend_from_slice(&fluids.to_be_bytes());
            paletted(&mut out, sec, 4, 8);
            // биом один на секцию: одно значение, без массива
            out.push(0);
            varint(&mut out, biome as i32);
        }
        out
    }

    /// Высота верхнего непустого блока + 1 над MIN_Y (0 — пусто) для каждой из 256 колонок.
    pub fn heights(&self) -> Vec<u32> {
        let mut h = vec![0u32; 256];
        for z in 0..16 {
            for x in 0..16 {
                for y in (MIN_Y..MIN_Y + HEIGHT).rev() {
                    if self.get(x, y, z) != AIR {
                        h[x + z * 16] = (y - MIN_Y + 1) as u32;
                        break;
                    }
                }
            }
        }
        h
    }
}

/// Бит на блок в прямой (глобальной) палитре клиента 26.4.1: 32 768 < 37 945 состояний ≤ 65 536.
pub const GLOBAL_BITS: u32 = 16;

/// Палитровый контейнер блоков: одно значение — 0 бит; иначе своя палитра (`min`…`max` бит), больше — прямые номера.
/// С 1.21.5 длина массива long не пишется — клиент считает её сам.
fn paletted(out: &mut Vec<u8>, values: &[State], min: u32, max: u32) {
    let mut palette: Vec<State> = Vec::new();
    for &v in values {
        if !palette.contains(&v) {
            palette.push(v);
        }
    }
    if palette.len() == 1 {
        out.push(0);
        varint(out, palette[0] as i32);
        return;
    }
    let need = (usize::BITS - (palette.len() - 1).leading_zeros()).max(min);
    // прямые номера: клиент 26.4.1 сам берёт ceil(log2(размер реестра)) = 16 бит (37 840 ванильных + наши) — что бы
    // ни прислали; 15 бит давали мусорные блоки в секции с >256 видами
    let (bits, direct) = if need <= max { (need, false) } else { (GLOBAL_BITS, true) };
    out.push(bits as u8);
    if !direct {
        varint(out, palette.len() as i32);
        for &p in &palette {
            varint(out, p as i32);
        }
    }
    let per = 64 / bits as usize;
    let mut i = 0;
    while i < values.len() {
        let mut word = 0u64;
        for k in 0..per {
            if i + k >= values.len() {
                break;
            }
            let v = values[i + k];
            let code = if direct { v as u64 } else { palette.iter().position(|&p| p == v).unwrap() as u64 };
            word |= code << (k * bits as usize);
        }
        out.extend_from_slice(&word.to_be_bytes());
        i += per;
    }
}

/// Упаковка карты высот: по `bits` бит на значение, значения не переходят границу long.
pub fn pack_heights(h: &[u32]) -> Vec<u64> {
    let bits = (u32::BITS - (HEIGHT as u32).leading_zeros()) as usize; // 384 → 9 бит
    let per = 64 / bits;
    h.chunks(per)
        .map(|c| c.iter().enumerate().fold(0u64, |w, (k, &v)| w | (v as u64) << (k * bits)))
        .collect()
}

pub fn varint(out: &mut Vec<u8>, v: i32) {
    let mut v = v as u32;
    loop {
        if v & !0x7f == 0 {
            out.push(v as u8);
            return;
        }
        out.push((v & 0x7f | 0x80) as u8);
        v >>= 7;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_section_is_single_air() {
        let c = Column::empty();
        let s = c.sections(42);
        // на секцию: 2 байта блоков, 2 байта жидкостей, 0 бит + воздух, 0 бит + биом 42
        assert_eq!(&s[..8], &[0, 0, 0, 0, 0, 0, 0, 42]);
        assert_eq!(s.len(), SECTIONS * 8);
    }

    #[test]
    fn mixed_section_uses_4_bit_palette() {
        let mut c = Column::empty();
        c.set(0, -64, 0, 88);
        let s = c.sections(1);
        assert_eq!(&s[..5], &[0, 1, 0, 0, 4]); // 1 блок, 0 жидкостей, 4 бита
        assert_eq!(&s[5..8], &[2, 88, 0]); // палитра в порядке появления: коренная порода, воздух
        let words = 4096 / 16;
        assert_eq!(s.len(), 8 + words * 8 + 2 + (SECTIONS - 1) * 8);
    }

    #[test]
    fn many_kinds_use_direct_16_bits() {
        let mut c = Column::empty();
        for i in 0..300u32 {
            c.set((i % 16) as usize, -64 + (i / 256) as i32, ((i / 16) % 16) as usize, 1000 + i);
        }
        let s = c.sections(1);
        assert_eq!(s[4], 16); // прямые номера, без палитры
        let words = 4096 / 4; // 16 бит — 4 значения на long
        assert_eq!(s.len(), 5 + words * 8 + 2 + (SECTIONS - 1) * 8);
        // первое значение (x 0, z 0, y −64) — младшие 16 бит первого long
        let w0 = u64::from_be_bytes(s[5..13].try_into().unwrap());
        assert_eq!(w0 & 0xFFFF, 1000);
        assert_eq!(w0 >> 16 & 0xFFFF, 1001);
    }

    #[test]
    fn heights_pack_into_37_longs() {
        assert_eq!(pack_heights(&[4; 256]).len(), 37);
    }
}

/// Есть ли в состоянии жидкость (таблица на все ванильные состояния считается один раз).
pub fn has_fluid(s: State) -> bool {
    static T: std::sync::OnceLock<Vec<bool>> = std::sync::OnceLock::new();
    let t = T.get_or_init(|| {
        (0..37_840u32)
            .map(|i| {
                azalea_block::BlockState::try_from(i)
                    .is_ok_and(|b| azalea_block::fluid_state::FluidState::from(b).kind != azalea_block::fluid_state::FluidKind::Empty)
            })
            .collect()
    });
    t.get(s as usize).copied().unwrap_or(false)
}

#[cfg(test)]
mod fluid_tests {
    #[test]
    fn water_counts() {
        let b = crate::blocks::get();
        assert!(super::has_fluid(b.id("minecraft:water[level=0]").unwrap()));
        assert!(super::has_fluid(b.id("minecraft:oak_stairs[facing=east,half=bottom,shape=straight,waterlogged=true]").unwrap()));
        assert!(!super::has_fluid(b.id("minecraft:oak_stairs[facing=east,half=bottom,shape=straight,waterlogged=false]").unwrap()));
        assert!(!super::has_fluid(b.id("minecraft:stone").unwrap()));
        // кораллы и пр. в мирах 1.8.9 — сухие растения: неполное имя → без воды; с водой — только явно
        assert!(!super::has_fluid(b.id("minecraft:bubble_coral").unwrap()));
        assert!(!super::has_fluid(b.id("minecraft:horn_coral_wall_fan[facing=north]").unwrap()));
        assert!(!super::has_fluid(b.id("minecraft:sea_pickle").unwrap()));
        assert!(!super::has_fluid(b.id("minecraft:conduit").unwrap()));
        assert!(super::has_fluid(b.id("minecraft:bubble_coral[waterlogged=true]").unwrap()));
        // прямая палитра клиента: столько бит, сколько нужно на все состояния
        let n = b.count() as u32;
        assert_eq!(u32::BITS - (n - 1).leading_zeros(), super::GLOBAL_BITS);
    }
}
