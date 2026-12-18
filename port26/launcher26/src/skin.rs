use eframe::egui;
use image::{ImageEncoder, ImageFormat};
use std::fs;
use std::path::{Path, PathBuf};

fn normalize(input: &[u8]) -> Result<Vec<u8>, String> {
    if input.len() > 2 * 1024 * 1024
        || input.len() < 24
        || &input[0..8] != b"\x89PNG\r\n\x1a\n"
        || &input[12..16] != b"IHDR"
        || input[16..24] != [0, 0, 0, 64, 0, 0, 0, 64]
    {
        return Err("Выберите PNG 64×64 до 2 МиБ".into());
    }
    let im = image::load_from_memory_with_format(input, ImageFormat::Png)
        .map_err(|_| "Не удалось прочитать PNG")?
        .to_rgba8();
    if im.dimensions() != (64, 64) {
        return Err("Размер скина должен быть 64×64".into());
    }
    let mut out = Vec::new();
    image::codecs::png::PngEncoder::new(&mut out)
        .write_image(&im, 64, 64, image::ExtendedColorType::Rgba8)
        .map_err(|e| e.to_string())?;
    if out.len() > 31995 {
        return Err("Скин слишком большой".into());
    }
    Ok(out)
}

pub struct Choice {
    dir: PathBuf,
    selected: bool,
    slim: bool,
}
impl Choice {
    pub fn new(game: &Path) -> Self {
        let dir = game.join("mc189");
        Self {
            selected: dir.join("skin.png").is_file(),
            slim: dir.join("skin_slim").is_file(),
            dir,
        }
    }
    fn save(&mut self, path: &Path) -> Result<(), String> {
        if fs::metadata(path).map_err(|e| e.to_string())?.len() > 2 * 1024 * 1024 {
            return Err("Файл больше 2 МиБ".into());
        }
        let data = normalize(&fs::read(path).map_err(|e| e.to_string())?)?;
        fs::create_dir_all(&self.dir).map_err(|e| e.to_string())?;
        let temp = self.dir.join("skin.png.tmp");
        fs::write(&temp, data)
            .and_then(|_| fs::rename(temp, self.dir.join("skin.png")))
            .map_err(|e| e.to_string())?;
        self.selected = true;
        Ok(())
    }
    pub fn ui(&mut self, ui: &mut egui::Ui, status: &mut String) {
        ui.horizontal_wrapped(|ui| {
            if ui
                .button(if self.selected {
                    "Сменить скин"
                } else {
                    "Выбрать скин"
                })
                .clicked()
            {
                if let Some(path) = rfd::FileDialog::new()
                    .add_filter("PNG 64×64", &["png"])
                    .pick_file()
                {
                    *status = match self.save(&path) {
                        Ok(()) => "Скин сохранён для следующего входа".into(),
                        Err(e) => e,
                    };
                }
            }
            ui.add_enabled_ui(self.selected, |ui| {
                if ui.checkbox(&mut self.slim, "Тонкие руки").changed() {
                    let marker = self.dir.join("skin_slim");
                    let result = if self.slim {
                        fs::write(marker, b"1")
                    } else {
                        fs::remove_file(marker)
                    };
                    if let Err(e) = result {
                        self.slim = !self.slim;
                        *status = e.to_string();
                    }
                }
                if ui.button("Сбросить").clicked() {
                    match fs::remove_file(self.dir.join("skin.png")) {
                        Ok(()) => {
                            self.selected = false;
                            *status = "Выбран стандартный скин".into();
                        }
                        Err(e) => *status = e.to_string(),
                    }
                }
            });
        });
        ui.small(if self.selected {
            "PNG 64×64 · отправится выбранному серверу при входе"
        } else {
            "Стандартный скин · выберите PNG 64×64"
        });
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn skin_png() {
        for n in [32, 64, 128] {
            let mut png = Vec::new();
            image::codecs::png::PngEncoder::new(&mut png)
                .write_image(
                    &vec![254; n * n * 4],
                    n as u32,
                    n as u32,
                    image::ExtendedColorType::Rgba8,
                )
                .unwrap();
            assert_eq!(normalize(&png).is_ok(), n == 64);
            assert!(normalize(&png[..24]).is_err());
        }
    }
}
