//! Раскраска прячущихся (docs/CHAMELEON-MODE.md §2, этап 2): холст 64×64 RGBA на сервере, правки от клиента
//! (MC189|PaintC), сборка PNG без сторонних библиотек.

pub const SIDE: usize = 64;
pub const PIXELS: usize = SIDE * SIDE;

/// Белая заготовка: части тела белые, тонкий контур граней, бледные глаза; остальное (второй слой) прозрачно.
pub fn white() -> Vec<u8> {
    let mut c = vec![0u8; PIXELS * 4];
    let mut put = |x: usize, y: usize, v: u8| {
        let i = (y * SIDE + x) * 4;
        c[i..i + 4].copy_from_slice(&[v, v, v, 255]);
    };
    // (u, v, ширина, высота, глубина) кубов: голова, тело, правая рука, правая нога, левая нога, левая рука
    for &(u, v, w, h, d) in &[(0, 0, 8, 8, 8), (16, 16, 8, 12, 4), (40, 16, 4, 12, 4), (0, 16, 4, 12, 4), (16, 48, 4, 12, 4), (32, 48, 4, 12, 4)] {
        for (x0, y0, fw, fh) in faces(u, v, w, h, d) {
            for y in y0..y0 + fh {
                for x in x0..x0 + fw {
                    let edge = x == x0 || y == y0 || x == x0 + fw - 1 || y == y0 + fh - 1;
                    put(x, y, if edge { 214 } else { 246 });
                }
            }
        }
    }
    put(10, 12, 188);
    put(13, 12, 188);
    c
}

/// Грани куба на развёртке: верх, низ, правая, перед, левая, зад — (x, y, ширина, высота).
pub fn faces(u: usize, v: usize, w: usize, h: usize, d: usize) -> [(usize, usize, usize, usize); 6] {
    [(u + d, v, w, d), (u + d + w, v, w, d), (u, v + d, d, h), (u + d, v + d, w, h), (u + d + w, v + d, d, h), (u + 2 * d + w, v + d, w, h)]
}

/// Разобрать MC189|PaintC «1» (u16 n, n × (u16 пиксель, r, g, b)) и закрасить: только по телу (там, где заготовка
/// непрозрачна). Вернёт, сколько пикселей поменялось; None — пакет неверный.
pub fn apply(canvas: &mut [u8], base: &[u8], d: &[u8]) -> Option<usize> {
    let n = u16::from_be_bytes([*d.first()?, *d.get(1)?]) as usize;
    if n > 1024 || d.len() != 2 + n * 5 {
        return None;
    }
    let mut changed = 0;
    for k in 0..n {
        let o = 2 + k * 5;
        let idx = u16::from_be_bytes([d[o], d[o + 1]]) as usize;
        if idx >= PIXELS {
            return None;
        }
        let i = idx * 4;
        if base[i + 3] != 255 {
            continue; // второй слой и пустые места не красим
        }
        let px = [d[o + 2], d[o + 3], d[o + 4], 255];
        if canvas[i..i + 4] != px {
            canvas[i..i + 4].copy_from_slice(&px);
            changed += 1;
        }
    }
    Some(changed)
}

fn crc32(data: &[u8]) -> u32 {
    let mut c = 0xFFFF_FFFFu32;
    for &b in data {
        c ^= b as u32;
        for _ in 0..8 {
            c = if c & 1 != 0 { 0xEDB8_8320 ^ (c >> 1) } else { c >> 1 };
        }
    }
    !c
}

fn chunk(out: &mut Vec<u8>, kind: &[u8; 4], data: &[u8]) {
    out.extend_from_slice(&(data.len() as u32).to_be_bytes());
    let mut body = Vec::with_capacity(4 + data.len());
    body.extend_from_slice(kind);
    body.extend_from_slice(data);
    out.extend_from_slice(&body);
    out.extend_from_slice(&crc32(&body).to_be_bytes());
}

/// PNG 64×64 RGBA: zlib с «хранимыми» блоками (без сжатия, ~16 КБ — в пакет скина помещается).
pub fn png(rgba: &[u8]) -> Vec<u8> {
    let mut raw = Vec::with_capacity(PIXELS * 4 + SIDE);
    for y in 0..SIDE {
        raw.push(0); // фильтр строки: нет
        raw.extend_from_slice(&rgba[y * SIDE * 4..(y + 1) * SIDE * 4]);
    }
    let mut z = vec![0x78, 0x01];
    for (i, part) in raw.chunks(65535).enumerate() {
        let last = (i + 1) * 65535 >= raw.len();
        z.push(last as u8);
        z.extend_from_slice(&(part.len() as u16).to_le_bytes());
        z.extend_from_slice(&(!(part.len() as u16)).to_le_bytes());
        z.extend_from_slice(part);
    }
    let (mut a, mut b) = (1u32, 0u32);
    for &x in &raw {
        a = (a + x as u32) % 65521;
        b = (b + a) % 65521;
    }
    z.extend_from_slice(&((b << 16) | a).to_be_bytes());
    let mut out = vec![0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A];
    let mut ihdr = Vec::new();
    ihdr.extend_from_slice(&(SIDE as u32).to_be_bytes());
    ihdr.extend_from_slice(&(SIDE as u32).to_be_bytes());
    ihdr.extend_from_slice(&[8, 6, 0, 0, 0]);
    chunk(&mut out, b"IHDR", &ihdr);
    chunk(&mut out, b"IDAT", &z);
    chunk(&mut out, b"IEND", &[]);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn crc_known() {
        assert_eq!(crc32(b"IEND"), 0xAE42_6082);
    }

    #[test]
    fn paint_only_body() {
        let base = white();
        let mut c = base.clone();
        let mut d = vec![0, 2];
        // лицо (9, 9) — тело; (60, 2) — пусто (второй слой головы)
        d.extend_from_slice(&((9 * 64 + 9) as u16).to_be_bytes());
        d.extend_from_slice(&[255, 0, 0]);
        d.extend_from_slice(&((2 * 64 + 60) as u16).to_be_bytes());
        d.extend_from_slice(&[0, 255, 0]);
        assert_eq!(apply(&mut c, &base, &d), Some(1));
        assert_eq!(&c[(9 * 64 + 9) * 4..(9 * 64 + 9) * 4 + 4], &[255, 0, 0, 255]);
        assert_eq!(c[(2 * 64 + 60) * 4 + 3], 0);
        assert_eq!(apply(&mut c, &base, &[0, 1, 0]), None);
        assert_eq!(apply(&mut c, &base, &[0, 1, 0xFF, 0xFF, 1, 2, 3]), None);
    }

    #[test]
    fn png_is_small_enough() {
        let p = png(&white());
        assert!(p.starts_with(&[0x89, b'P', b'N', b'G']));
        assert!(p.len() < 30000, "{}", p.len());
    }

    /// MC189_PNG_OUT=<файл> — записать заготовку (проверка PIL-ом).
    #[test]
    #[ignore]
    fn dump_png() {
        std::fs::write(std::env::var("MC189_PNG_OUT").unwrap(), png(&white())).unwrap();
    }
}
