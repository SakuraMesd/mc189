//! Скин и плащ, выбранные в лаунчере. Лежат в game/mc189/: skin.png, cape.png, skin_slim (метка «тонкие руки»).
//! Загрузчик при входе шлёт их серверу (MC189|Skin), сервер — всем игрокам. Общий формат с лаунчером-jar.
use std::path::{Path, PathBuf};

/// Скин + плащ вместе не больше этого (сообщение клиента в 1.8 — до 32 КБ).
pub const MAX_TOTAL: usize = 31000;

pub fn dir(game: &Path) -> PathBuf {
    game.join("mc189")
}

/// Ширина и высота из заголовка PNG.
pub fn png_size(b: &[u8]) -> Option<(u32, u32)> {
    if b.len() < 24 || &b[0..8] != b"\x89PNG\r\n\x1a\n" || &b[12..16] != b"IHDR" {
        return None;
    }
    Some((u32::from_be_bytes(b[16..20].try_into().ok()?), u32::from_be_bytes(b[20..24].try_into().ok()?)))
}

/// Проверить и положить файл как skin.png (cape = false) или cape.png.
pub fn set(game: &Path, src: &Path, cape: bool) -> Result<String, String> {
    let b = std::fs::read(src).map_err(|e| format!("не прочитать {}: {e}", src.display()))?;
    let (w, h) = png_size(&b).ok_or("это не PNG-картинка")?;
    if cape {
        if w < 64 || w % 64 != 0 || h != w / 2 || w > 512 {
            return Err(format!("плащ должен быть 64×32 (или 128×64 … 512×256), а он {w}×{h}"));
        }
    } else if w != 64 || (h != 64 && h != 32) {
        return Err(format!("скин должен быть 64×64 или 64×32, а он {w}×{h}"));
    }
    let other = std::fs::metadata(dir(game).join(if cape { "skin.png" } else { "cape.png" })).map(|m| m.len() as usize).unwrap_or(0);
    if b.len() + other > MAX_TOTAL {
        return Err(format!("файл слишком большой ({} КБ), скин и плащ вместе — до 30 КБ", b.len() / 1024));
    }
    std::fs::create_dir_all(dir(game)).map_err(|e| e.to_string())?;
    std::fs::write(dir(game).join(if cape { "cape.png" } else { "skin.png" }), &b).map_err(|e| e.to_string())?;
    Ok(format!("{w}×{h}"))
}

pub fn clear(game: &Path, cape: bool) {
    let _ = std::fs::remove_file(dir(game).join(if cape { "cape.png" } else { "skin.png" }));
}

/// Что сейчас выбрано: «64×64» или None.
pub fn current(game: &Path, cape: bool) -> Option<String> {
    let b = std::fs::read(dir(game).join(if cape { "cape.png" } else { "skin.png" })).ok()?;
    png_size(&b).map(|(w, h)| format!("{w}×{h}"))
}

pub fn set_slim(game: &Path, slim: bool) {
    let p = dir(game).join("skin_slim");
    if slim {
        let _ = std::fs::create_dir_all(dir(game));
        let _ = std::fs::write(p, b"1");
    } else {
        let _ = std::fs::remove_file(p);
    }
}

pub fn is_slim(game: &Path) -> bool {
    dir(game).join("skin_slim").exists()
}
