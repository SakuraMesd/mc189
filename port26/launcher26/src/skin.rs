//! Скин и плащ, выбранные в лаунчере (как launcher/src/skin.rs 1.8.9). Лежат в game/mc189/: skin.png, cape.png, skin_slim
//! (метка «тонкие руки»). Загрузчик (loader26 Skins.java) при входе шлёт их серверу, сервер — всем игрокам.
#[cfg(feature = "window")]
use eframe::egui;
use image::{ImageEncoder, ImageFormat, RgbaImage};
use std::fs;
use std::path::{Path, PathBuf};

/// Скин + плащ вместе не больше этого после пересжатия (loader26 Skins.MAX_SEND).
pub const MAX_TOTAL: usize = 31000;
/// Файл на входе — не больше.
const MAX_FILE: u64 = 2 * 1024 * 1024;

pub fn dir(game: &Path) -> PathBuf {
    game.join("mc189")
}

fn file(game: &Path, cape: bool) -> PathBuf {
    dir(game).join(if cape { "cape.png" } else { "skin.png" })
}

/// Ширина и высота из заголовка PNG.
pub fn png_size(b: &[u8]) -> Option<(u32, u32)> {
    if b.len() < 24 || &b[0..8] != b"\x89PNG\r\n\x1a\n" || &b[12..16] != b"IHDR" {
        return None;
    }
    Some((
        u32::from_be_bytes(b[16..20].try_into().ok()?),
        u32::from_be_bytes(b[20..24].try_into().ok()?),
    ))
}

fn encode(im: &RgbaImage) -> Result<Vec<u8>, String> {
    let mut out = Vec::new();
    image::codecs::png::PngEncoder::new_with_quality(
        &mut out,
        image::codecs::png::CompressionType::Best,
        image::codecs::png::FilterType::Adaptive,
    )
    .write_image(im, im.width(), im.height(), image::ExtendedColorType::Rgba8)
    .map_err(|e| e.to_string())?;
    Ok(out)
}

fn decode(b: &[u8]) -> Result<RgbaImage, String> {
    Ok(image::load_from_memory_with_format(b, ImageFormat::Png)
        .map_err(|_| "не удалось прочитать PNG")?
        .to_rgba8())
}

/// Старый скин 64×32 → 64×64, как это делает игра (SkinTextureDownloader.processLegacySkin): левые рука и нога —
/// зеркала правых, второй слой тела пуст; непрозрачные части — без прозрачности.
pub fn legacy_to_64(old: &RgbaImage) -> RgbaImage {
    let mut im = RgbaImage::new(64, 64);
    for (x, y, p) in old.enumerate_pixels() {
        if y < 32 {
            im.put_pixel(x, y, *p);
        }
    }
    // (x, y, dx, dy, w, h): прямоугольник (x, y, w, h) — в (x+dx, y+dy), зеркально по горизонтали
    for (x, y, dx, dy, w, h) in [
        (4, 16, 16, 32, 4, 4),
        (8, 16, 16, 32, 4, 4),
        (0, 20, 24, 32, 4, 12),
        (4, 20, 16, 32, 4, 12),
        (8, 20, 8, 32, 4, 12),
        (12, 20, 16, 32, 4, 12),
        (44, 16, -8, 32, 4, 4),
        (48, 16, -8, 32, 4, 4),
        (40, 20, 0, 32, 4, 12),
        (44, 20, -8, 32, 4, 12),
        (48, 20, -16, 32, 4, 12),
        (52, 20, -8, 32, 4, 12),
    ] {
        for j in 0..h {
            for i in 0..w {
                let p = *im.get_pixel((x + i) as u32, (y + j) as u32);
                im.put_pixel((x + dx + w - 1 - i) as u32, (y + dy + j) as u32, p);
            }
        }
    }
    let opaque = |im: &mut RgbaImage, x0, y0, x1, y1| {
        for y in y0..y1 {
            for x in x0..x1 {
                im.get_pixel_mut(x, y).0[3] = 255;
            }
        }
    };
    opaque(&mut im, 0, 0, 32, 16);
    // шлем старого скина: весь непрозрачный — значит, его не рисовали (Notch transparency hack)
    if (0..32).all(|y| (32..64).all(|x| im.get_pixel(x, y).0[3] >= 128)) {
        for y in 0..32 {
            for x in 32..64 {
                im.get_pixel_mut(x, y).0[3] = 0;
            }
        }
    }
    opaque(&mut im, 0, 16, 64, 32);
    opaque(&mut im, 16, 48, 48, 64);
    im
}

/// Проверить и пересжать скин: 64×64 или старый 64×32 (переводится в 64×64).
pub fn normalize_skin(b: &[u8]) -> Result<Vec<u8>, String> {
    let (w, h) = png_size(b).ok_or("это не PNG-картинка")?;
    if w != 64 || (h != 64 && h != 32) {
        return Err(format!("скин должен быть 64×64 или 64×32, а он {w}×{h}"));
    }
    let im = decode(b)?;
    encode(&if h == 32 { legacy_to_64(&im) } else { im })
}

/// Плащ: 64×32 (или 128×64 … 512×256, как 1.8.9).
pub fn normalize_cape(b: &[u8]) -> Result<Vec<u8>, String> {
    let (w, h) = png_size(b).ok_or("это не PNG-картинка")?;
    if w < 64 || w % 64 != 0 || h != w / 2 || w > 512 {
        return Err(format!("плащ должен быть 64×32 (или 128×64 … 512×256), а он {w}×{h}"));
    }
    encode(&decode(b)?)
}

/// Проверить файл и положить как skin.png (cape = false) или cape.png. Ok — подпись размера («64×64»).
pub fn set(game: &Path, src: &Path, cape: bool) -> Result<String, String> {
    if fs::metadata(src).map_err(|e| format!("не прочитать {}: {e}", src.display()))?.len() > MAX_FILE {
        return Err("файл больше 2 МБ".into());
    }
    let b = fs::read(src).map_err(|e| format!("не прочитать {}: {e}", src.display()))?;
    set_bytes(game, &b, cape)
}

pub fn set_bytes(game: &Path, b: &[u8], cape: bool) -> Result<String, String> {
    let data = if cape { normalize_cape(b)? } else { normalize_skin(b)? };
    let other = fs::metadata(file(game, !cape)).map(|m| m.len() as usize).unwrap_or(0);
    if data.len() + other > MAX_TOTAL {
        return Err(format!(
            "файл слишком большой ({} КБ), скин и плащ вместе — до 30 КБ",
            data.len().div_ceil(1024)
        ));
    }
    fs::create_dir_all(dir(game)).map_err(|e| e.to_string())?;
    let f = file(game, cape);
    let tmp = f.with_extension("png.part");
    fs::write(&tmp, &data)
        .and_then(|_| fs::rename(&tmp, &f))
        .map_err(|e| e.to_string())?;
    let (w, h) = png_size(&data).unwrap_or((64, 64));
    Ok(format!("{w}×{h}"))
}

pub fn clear(game: &Path, cape: bool) {
    let _ = fs::remove_file(file(game, cape));
}

/// Что сейчас выбрано: «64×64» или None (стандартный).
pub fn current(game: &Path, cape: bool) -> Option<String> {
    let b = fs::read(file(game, cape)).ok()?;
    png_size(&b).map(|(w, h)| format!("{w}×{h}"))
}

/// Подпись для окна: «64×64» или «Стандартный».
pub fn label(game: &Path, cape: bool) -> String {
    current(game, cape).unwrap_or_else(|| "Стандартный".into())
}

/// Байты выбранного файла (для 3D-модели).
pub fn png(game: &Path, cape: bool) -> Option<Vec<u8>> {
    fs::read(file(game, cape)).ok()
}

pub fn set_slim(game: &Path, slim: bool) -> Result<(), String> {
    let p = dir(game).join("skin_slim");
    if slim {
        fs::create_dir_all(dir(game)).map_err(|e| e.to_string())?;
        fs::write(p, b"1").map_err(|e| e.to_string())
    } else {
        match fs::remove_file(p) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(e.to_string()),
            _ => Ok(()),
        }
    }
}

pub fn is_slim(game: &Path) -> bool {
    dir(game).join("skin_slim").is_file()
}

pub const DONE: &str = "Готово — увидишь в игре после входа на сервер";

#[cfg(feature = "window")]
/// Временный выбор скина и плаща в нынешнем окне (полное окно — W2-launcher-ui).
pub struct Choice {
    game: PathBuf,
    slim: bool,
}
#[cfg(feature = "window")]
impl Choice {
    pub fn new(game: &Path) -> Self {
        Self { game: game.to_path_buf(), slim: is_slim(game) }
    }
    fn pick(&self, cape: bool, status: &mut String) {
        let title = if cape { "Плащ (PNG 64×32)" } else { "Скин (PNG 64×64 или 64×32)" };
        if let Some(path) = rfd::FileDialog::new().add_filter("PNG", &["png"]).set_title(title).pick_file() {
            *status = match set(&self.game, &path, cape) {
                Ok(_) => DONE.into(),
                Err(e) => e,
            };
        }
    }
    pub fn ui(&mut self, ui: &mut egui::Ui, status: &mut String) {
        for cape in [false, true] {
            ui.horizontal_wrapped(|ui| {
                ui.label(format!("{}: {}", if cape { "Плащ" } else { "Скин" }, label(&self.game, cape)));
                if ui.button("Выбрать").clicked() {
                    self.pick(cape, status);
                }
                if current(&self.game, cape).is_some() && ui.button("Сбросить").clicked() {
                    clear(&self.game, cape);
                    *status = DONE.into();
                }
                if !cape && ui.checkbox(&mut self.slim, "Тонкие руки").changed() {
                    if let Err(e) = set_slim(&self.game, self.slim) {
                        self.slim = !self.slim;
                        *status = e;
                    }
                }
            });
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn png(w: u32, h: u32, mut f: impl FnMut(u32, u32) -> [u8; 4]) -> Vec<u8> {
        encode(&RgbaImage::from_fn(w, h, |x, y| image::Rgba(f(x, y)))).unwrap()
    }

    #[test]
    fn skin_sizes() {
        for (w, h, ok) in [(64, 64, true), (64, 32, true), (32, 32, false), (128, 128, false), (64, 48, false)] {
            assert_eq!(normalize_skin(&png(w, h, |_, _| [254, 1, 2, 255])).is_ok(), ok, "{w}×{h}");
        }
        assert!(normalize_skin(b"not a png at all, nope").is_err());
        for (w, ok) in [(64, true), (128, true), (512, true), (32, false), (96, false), (1024, false)] {
            assert_eq!(normalize_cape(&png(w, w / 2, |_, _| [9, 9, 9, 255])).is_ok(), ok, "плащ {w}");
        }
        assert!(normalize_cape(&png(64, 64, |_, _| [9, 9, 9, 255])).is_err(), "плащ неверного размера");
    }

    /// 64×32 → 64×64: левая нога — зеркало правой, левая рука — зеркало правой, шлем без рисунка — прозрачный.
    #[test]
    fn legacy_converted() {
        let old = RgbaImage::from_fn(64, 32, |x, y| image::Rgba([x as u8 * 4, y as u8 * 8, 7, 255]));
        let n = legacy_to_64(&old);
        assert_eq!(n.dimensions(), (64, 64));
        // перёд правой ноги (4..8, 20..32) → перёд левой (20..24, 52..64), зеркально
        for j in 0..12 {
            for i in 0..4 {
                assert_eq!(n.get_pixel(20 + 3 - i, 52 + j), old.get_pixel(4 + i, 20 + j));
                assert_eq!(n.get_pixel(36 + 3 - i, 52 + j), old.get_pixel(44 + i, 20 + j), "рука");
            }
        }
        assert_eq!(n.get_pixel(40, 8).0[3], 0, "непрозрачный шлем убран");
        assert_eq!(n.get_pixel(0, 40).0[3], 0, "второй слой ноги пуст");
        assert_eq!(n.get_pixel(5, 5).0[3], 255);
        let b = normalize_skin(&encode(&old).unwrap()).unwrap();
        assert_eq!(png_size(&b), Some((64, 64)));
    }

    #[test]
    fn files_and_limit() {
        let g = std::env::temp_dir().join(format!("cadance26-skin-{}", std::process::id()));
        let _ = fs::remove_dir_all(&g);
        assert_eq!(label(&g, false), "Стандартный");
        assert_eq!(set_bytes(&g, &png(64, 32, |x, y| [x as u8, y as u8, 0, 255]), false).unwrap(), "64×64");
        assert_eq!(png_size(&fs::read(dir(&g).join("skin.png")).unwrap()), Some((64, 64)));
        assert_eq!(set_bytes(&g, &png(128, 64, |_, _| [1, 2, 3, 255]), true).unwrap(), "128×64");
        assert!(set_bytes(&g, &png(64, 64, |_, _| [1, 2, 3, 255]), true).is_err());
        set_slim(&g, true).unwrap();
        assert!(is_slim(&g));
        set_slim(&g, false).unwrap();
        set_slim(&g, false).unwrap();
        assert!(!is_slim(&g));
        // шум не сжимается: плащ 512×256 вместе со скином больше 31 000 — отказ, прежний плащ цел
        let mut s = 12345u32;
        let noise = png(512, 256, |_, _| {
            s = s.wrapping_mul(1103515245).wrapping_add(12345);
            let b = s.to_le_bytes();
            [b[1], b[2], b[3], 255]
        });
        let e = set_bytes(&g, &noise, true).unwrap_err();
        assert!(e.contains("до 30 КБ"), "{e}");
        assert_eq!(current(&g, true).as_deref(), Some("128×64"));
        clear(&g, true);
        clear(&g, false);
        assert!(current(&g, true).is_none() && current(&g, false).is_none());
        let _ = fs::remove_dir_all(&g);
    }
}
