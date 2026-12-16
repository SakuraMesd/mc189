//! Протокол Minecraft 1.8.9 (версия протокола 47): чтение/запись полей и рамки пакетов.

use anyhow::{bail, Result};
use flate2::{read::ZlibDecoder, write::ZlibEncoder, Compression};
use std::io::{Read, Write};
use tokio::io::{AsyncRead, AsyncReadExt};

pub const PROTOCOL: i32 = 47;
pub const VERSION_NAME: &str = "1.8.9";

// ---------- чтение ----------

pub struct Reader<'a> {
    buf: &'a [u8],
    pos: usize,
}

impl<'a> Reader<'a> {
    pub fn new(buf: &'a [u8]) -> Self {
        Self { buf, pos: 0 }
    }
    pub fn remaining(&self) -> usize {
        self.buf.len() - self.pos
    }
    fn buf_peek(&self) -> Option<u8> {
        self.buf.get(self.pos).copied()
    }
    pub fn bytes(&mut self, n: usize) -> Result<&'a [u8]> {
        if self.remaining() < n {
            bail!("пакет короче, чем нужно");
        }
        let s = &self.buf[self.pos..self.pos + n];
        self.pos += n;
        Ok(s)
    }
    pub fn rest(&mut self) -> &'a [u8] {
        let s = &self.buf[self.pos..];
        self.pos = self.buf.len();
        s
    }
    pub fn u8(&mut self) -> Result<u8> {
        Ok(self.bytes(1)?[0])
    }
    pub fn i8(&mut self) -> Result<i8> {
        Ok(self.u8()? as i8)
    }
    pub fn bool(&mut self) -> Result<bool> {
        Ok(self.u8()? != 0)
    }
    pub fn i16(&mut self) -> Result<i16> {
        Ok(i16::from_be_bytes(self.bytes(2)?.try_into()?))
    }
    pub fn u16(&mut self) -> Result<u16> {
        Ok(u16::from_be_bytes(self.bytes(2)?.try_into()?))
    }
    pub fn i32(&mut self) -> Result<i32> {
        Ok(i32::from_be_bytes(self.bytes(4)?.try_into()?))
    }
    pub fn i64(&mut self) -> Result<i64> {
        Ok(i64::from_be_bytes(self.bytes(8)?.try_into()?))
    }
    pub fn f32(&mut self) -> Result<f32> {
        Ok(f32::from_be_bytes(self.bytes(4)?.try_into()?))
    }
    pub fn f64(&mut self) -> Result<f64> {
        Ok(f64::from_be_bytes(self.bytes(8)?.try_into()?))
    }
    pub fn varint(&mut self) -> Result<i32> {
        let mut v: u32 = 0;
        for i in 0..5 {
            let b = self.u8()?;
            v |= ((b & 0x7F) as u32) << (7 * i);
            if b & 0x80 == 0 {
                return Ok(v as i32);
            }
        }
        bail!("varint слишком длинный")
    }
    pub fn string(&mut self, max: usize) -> Result<String> {
        let len = self.varint()?;
        if len < 0 || len as usize > max * 4 {
            bail!("строка слишком длинная");
        }
        Ok(String::from_utf8(self.bytes(len as usize)?.to_vec())?)
    }
    pub fn position(&mut self) -> Result<(i32, i32, i32)> {
        Ok(unpack_pos(self.i64()?))
    }
    /// Пропустить значение NBT типа ty; depth — вложенность (защита от переполнения стека и «пустых» гигантских списков).
    fn skip_nbt_payload(&mut self, ty: u8, depth: u32) -> Result<()> {
        if depth > 64 {
            bail!("NBT слишком глубокий");
        }
        match ty {
            0 => {}
            1 => {
                self.bytes(1)?;
            }
            2 => {
                self.bytes(2)?;
            }
            3 | 5 => {
                self.bytes(4)?;
            }
            4 | 6 => {
                self.bytes(8)?;
            }
            7 => {
                let n = self.i32()?.max(0) as usize;
                self.bytes(n)?;
            }
            8 => {
                let n = self.u16()? as usize;
                self.bytes(n)?;
            }
            9 => {
                let inner = self.u8()?;
                let n = self.i32()?.max(0);
                // каждый элемент — хотя бы байт; список END с элементами — мусор (иначе миллиарды пустых итераций)
                if (inner == 0 && n > 0) || n as usize > self.remaining() {
                    bail!("NBT: неверный список");
                }
                for _ in 0..n {
                    self.skip_nbt_payload(inner, depth + 1)?;
                }
            }
            10 => {
                loop {
                    let t = self.u8()?;
                    if t == 0 {
                        break;
                    }
                    let n = self.u16()? as usize;
                    self.bytes(n)?;
                    self.skip_nbt_payload(t, depth + 1)?;
                }
            }
            11 => {
                let n = self.i32()?.max(0) as usize;
                self.bytes(n * 4)?;
            }
            _ => bail!("неизвестный NBT тип {ty}"),
        }
        Ok(())
    }
}

/// Что нашлось в NBT предмета.
#[derive(Default)]
struct Found {
    x: Option<i64>,
    skin: Option<String>,
}

/// Метка закреплённого предмета — старшие 32 бита x (locks.rs, docs/LOBBY-ITEMS.md).
pub const LOCK_TAG: u64 = 0x4C4F_4B31;

/// Голова с картинкой: base64 значения текстуры → x (сервер: heads::learn; у бота не задано — x = 0).
pub static HEAD_X: std::sync::OnceLock<fn(&str) -> u64> = std::sync::OnceLock::new();

impl<'a> Reader<'a> {
    /// Слот предмета: (id, количество, урон, x). Из NBT берутся mc189.x (свои предметы 5000..5999,
    /// docs/ITEMS-V1.md §4) и картинка головы 397:3 (SkullOwner.Properties.textures[].Value → x через HEAD_X,
    /// docs/HEADS.md) — остальное пропускаем.
    pub fn slot(&mut self) -> Result<Option<(i16, u8, i16, u64)>> {
        let id = self.i16()?;
        if id < 0 {
            return Ok(None);
        }
        let count = self.u8()?;
        let damage = self.i16()?;
        let tag = self.u8()?;
        let mut f = Found::default();
        if tag != 0 {
            let n = self.u16()? as usize;
            self.bytes(n)?;
            if tag == 10 {
                self.nbt_find(0, &mut Vec::new(), &mut f)?;
            } else {
                self.skip_nbt_payload(tag, 0)?;
            }
        }
        let x = if (5000..=5999).contains(&id) {
            f.x.unwrap_or(0) as u64
        } else if let Some(x) = f.x.map(|x| x as u64).filter(|x| x >> 32 == LOCK_TAG) {
            x // закреплённый предмет лобби вернулся от клиента (творческий)
        } else if id == 397 && damage == 3 {
            f.skin.as_deref().and_then(|v| HEAD_X.get().map(|h| h(v))).unwrap_or(0)
        } else {
            0
        };
        Ok(Some((id, count, damage, x)))
    }

    /// Составной тег: путь — имена тегов от корня (элементы списка — под именем списка).
    fn nbt_find(&mut self, level: u32, path: &mut Vec<Vec<u8>>, f: &mut Found) -> Result<()> {
        if level > 32 {
            bail!("NBT слишком глубокий");
        }
        loop {
            let t = self.u8()?;
            if t == 0 {
                return Ok(());
            }
            let n = self.u16()? as usize;
            let name = self.bytes(n)?.to_vec();
            let at = |want: &[&[u8]]| path.len() == want.len() && path.iter().zip(want).all(|(a, b)| a == b);
            if t == 4 && name == b"x" && at(&[b"mc189"]) {
                f.x = Some(self.i64()?);
            } else if t == 8 && name == b"Value" && at(&[b"SkullOwner", b"Properties", b"textures"]) {
                let n = self.u16()? as usize;
                f.skin = Some(String::from_utf8_lossy(self.bytes(n)?).into_owned());
            } else if t == 10 {
                path.push(name);
                self.nbt_find(level + 1, path, f)?;
                path.pop();
            } else if t == 9 && self.remaining() >= 5 && self.buf_peek() == Some(10) {
                self.u8()?;
                let n = self.i32()?;
                if n < 0 || n as usize > self.remaining() {
                    bail!("NBT: плохой список");
                }
                path.push(name);
                for _ in 0..n {
                    self.nbt_find(level + 1, path, f)?;
                }
                path.pop();
            } else {
                self.skip_nbt_payload(t, level + 1)?;
            }
        }
    }
}

// ---------- запись ----------

#[derive(Default)]
pub struct Buf(pub Vec<u8>);

impl Buf {
    pub fn packet(id: i32) -> Self {
        let mut b = Buf(Vec::with_capacity(64));
        b.varint(id);
        b
    }
    pub fn u8(&mut self, v: u8) -> &mut Self {
        self.0.push(v);
        self
    }
    pub fn i8(&mut self, v: i8) -> &mut Self {
        self.0.push(v as u8);
        self
    }
    pub fn bool(&mut self, v: bool) -> &mut Self {
        self.0.push(v as u8);
        self
    }
    pub fn i16(&mut self, v: i16) -> &mut Self {
        self.0.extend_from_slice(&v.to_be_bytes());
        self
    }
    pub fn u16(&mut self, v: u16) -> &mut Self {
        self.0.extend_from_slice(&v.to_be_bytes());
        self
    }
    pub fn i32(&mut self, v: i32) -> &mut Self {
        self.0.extend_from_slice(&v.to_be_bytes());
        self
    }
    pub fn i64(&mut self, v: i64) -> &mut Self {
        self.0.extend_from_slice(&v.to_be_bytes());
        self
    }
    pub fn f32(&mut self, v: f32) -> &mut Self {
        self.0.extend_from_slice(&v.to_be_bytes());
        self
    }
    pub fn f64(&mut self, v: f64) -> &mut Self {
        self.0.extend_from_slice(&v.to_be_bytes());
        self
    }
    pub fn varint(&mut self, v: i32) -> &mut Self {
        let mut v = v as u32;
        loop {
            if v & !0x7F == 0 {
                self.0.push(v as u8);
                return self;
            }
            self.0.push((v as u8 & 0x7F) | 0x80);
            v >>= 7;
        }
    }
    pub fn string(&mut self, s: &str) -> &mut Self {
        self.varint(s.len() as i32);
        self.0.extend_from_slice(s.as_bytes());
        self
    }
    pub fn bytes(&mut self, b: &[u8]) -> &mut Self {
        self.0.extend_from_slice(b);
        self
    }
    pub fn uuid(&mut self, u: &[u8; 16]) -> &mut Self {
        self.0.extend_from_slice(u);
        self
    }
    pub fn position(&mut self, x: i32, y: i32, z: i32) -> &mut Self {
        self.i64(pack_pos(x, y, z))
    }
    pub fn take(&mut self) -> Vec<u8> {
        std::mem::take(&mut self.0)
    }
}

pub fn varint_len(v: i32) -> usize {
    let mut b = Buf::default();
    b.varint(v);
    b.0.len()
}

pub fn pack_pos(x: i32, y: i32, z: i32) -> i64 {
    ((x as i64 & 0x3FFFFFF) << 38) | ((y as i64 & 0xFFF) << 26) | (z as i64 & 0x3FFFFFF)
}

pub fn unpack_pos(v: i64) -> (i32, i32, i32) {
    let x = (v >> 38) as i32;
    let y = ((v << 26) >> 52) as i32;
    let z = ((v << 38) >> 38) as i32;
    (x, y, z)
}

/// Обёртка «тело пакета (id + поля)» → готовые байты для сокета.
/// threshold = None — сжатие не включено.
pub fn frame(body: &[u8], threshold: Option<usize>) -> Vec<u8> {
    frame_level(body, threshold, 1)
}

/// То же с уровнем zlib (1 — быстро, 6 — на 45 % меньше рельефа при ~3× CPU; docs/FAST-START.md Б2).
pub fn frame_level(body: &[u8], threshold: Option<usize>, level: u32) -> Vec<u8> {
    let mut out = Buf::default();
    match threshold {
        None => {
            out.varint(body.len() as i32);
            out.bytes(body);
        }
        Some(t) if body.len() < t => {
            out.varint(body.len() as i32 + 1);
            out.varint(0);
            out.bytes(body);
        }
        Some(_) => {
            let mut enc = ZlibEncoder::new(Vec::new(), Compression::new(level.min(9)));
            enc.write_all(body).unwrap();
            let z = enc.finish().unwrap();
            out.varint((varint_len(body.len() as i32) + z.len()) as i32);
            out.varint(body.len() as i32);
            out.bytes(&z);
        }
    }
    out.0
}

async fn read_varint<R: AsyncRead + Unpin>(r: &mut R) -> Result<i32> {
    let mut v: u32 = 0;
    for i in 0..5 {
        let b = r.read_u8().await?;
        v |= ((b & 0x7F) as u32) << (7 * i);
        if b & 0x80 == 0 {
            return Ok(v as i32);
        }
    }
    bail!("varint слишком длинный")
}

/// Читает один пакет и возвращает его тело (id + поля), уже распакованное.
pub async fn read_packet<R: AsyncRead + Unpin>(r: &mut R, compressed: bool) -> Result<Vec<u8>> {
    let len = read_varint(r).await?;
    if !(1..=2 * 1024 * 1024).contains(&len) {
        bail!("плохая длина пакета {len}");
    }
    let mut data = vec![0u8; len as usize];
    r.read_exact(&mut data).await?;
    if !compressed {
        return Ok(data);
    }
    let mut rd = Reader::new(&data);
    let dlen = rd.varint()?;
    let rest = rd.rest();
    if dlen == 0 {
        return Ok(rest.to_vec());
    }
    if dlen > 8 * 1024 * 1024 {
        bail!("распакованный пакет слишком большой");
    }
    let mut out = Vec::with_capacity(dlen as usize);
    ZlibDecoder::new(rest).read_to_end(&mut out)?;
    Ok(out)
}

/// UUID офлайн-игрока, как у ванильного сервера: md5("OfflinePlayer:" + ник), версия 3.
pub fn offline_uuid(name: &str) -> [u8; 16] {
    let mut d = md5::compute(format!("OfflinePlayer:{name}")).0;
    d[6] = (d[6] & 0x0f) | 0x30;
    d[8] = (d[8] & 0x3f) | 0x80;
    d
}

pub fn uuid_str(u: &[u8; 16]) -> String {
    let h: String = u.iter().map(|b| format!("{b:02x}")).collect();
    format!("{}-{}-{}-{}-{}", &h[0..8], &h[8..12], &h[12..16], &h[16..20], &h[20..32])
}

pub fn chat_json(text: &str) -> String {
    serde_json::json!({ "text": text }).to_string()
}

pub fn angle(deg: f32) -> i8 {
    ((deg.rem_euclid(360.0)) * 256.0 / 360.0) as i32 as i8
}

pub fn fixed(v: f64) -> i32 {
    (v * 32.0).floor() as i32
}
