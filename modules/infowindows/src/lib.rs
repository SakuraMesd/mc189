//! Информационные окна на существующем клиентском интерфейсе MC189|Ui.
use mc189_module_api::*;
use serde::Deserialize;
use serde_json::json;
use std::fs;

const CONFIG: &str = "module/infowindows/windows.json";
const EXAMPLE: &str = include_str!("../windows.example.json");
const MAX_FILE: u64 = 128 * 1024;
const MAX_PACKET: usize = 30000;

#[derive(Deserialize)]
struct Config {
    windows: Vec<Info>,
}

#[derive(Deserialize)]
struct Info {
    id: String,
    title: String,
    #[serde(default)]
    subtitle: String,
    text: String,
    #[serde(default = "default_color")]
    color: String,
}

fn default_color() -> String { "#4C6EF5".into() }

fn parse_config(data: &str) -> Result<Config, String> {
    let c: Config = serde_json::from_str(data).map_err(|e| format!("ошибка JSON: {e}"))?;
    if c.windows.len() > 100 { return Err("не больше 100 окон".into()); }
    for (i, w) in c.windows.iter().enumerate() {
        if w.id.is_empty() || w.id.len() > 32 || !w.id.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_' || b == b'-') {
            return Err(format!("неверный id окна №{}: используйте a-z, 0-9, _ или -", i + 1));
        }
        if c.windows[..i].iter().any(|other| other.id == w.id) { return Err(format!("повтор id: {}", w.id)); }
        if w.title.is_empty() || w.title.len() > 160 || w.subtitle.len() > 240 || w.text.len() > 12000 {
            return Err(format!("неверная длина текста окна {}", w.id));
        }
        if w.color.len() != 7 || !w.color.starts_with('#') || !w.color[1..].bytes().all(|b| b.is_ascii_hexdigit()) {
            return Err(format!("цвет окна {} должен быть #RRGGBB", w.id));
        }
    }
    Ok(c)
}

fn load() -> Result<Config, String> {
    match fs::metadata(CONFIG) {
        Ok(meta) if meta.len() > MAX_FILE => Err("файл настроек слишком большой".into()),
        Ok(_) => fs::read_to_string(CONFIG).map_err(|e| format!("не удалось прочитать настройки: {e}")).and_then(|s| parse_config(&s)),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => parse_config(EXAMPLE),
        Err(e) => Err(format!("не удалось открыть настройки: {e}")),
    }
}

fn packet(w: &Info) -> Result<Vec<u8>, String> {
    let value = json!({
        "id": format!("info_{}", w.id), "type": "list", "title": w.title,
        "subtitle": w.subtitle,
        "items": [{"key": "info", "title": w.title, "color": w.color}],
        "selected": "info", "detail": {"title": w.title, "subtitle": w.subtitle, "text": w.text},
        "buttons": [{"id": "close", "label": "Закрыть", "style": "normal", "enabled": true}],
        "hint": "Esc — закрыть"
    });
    let data = serde_json::to_vec(&value).map_err(|e| e.to_string())?;
    if data.len() > MAX_PACKET { return Err("окно слишком большое".into()); }
    let mut result = vec![1];
    let mut len = data.len();
    loop {
        let b = (len & 0x7f) as u8;
        len >>= 7;
        result.push(if len != 0 { b | 0x80 } else { b });
        if len == 0 { break; }
    }
    result.extend_from_slice(&data);
    Ok(result)
}

#[derive(Default)]
struct InfoWindows;

impl Module for InfoWindows {
    fn enable(&self, s: &Server) {
        s.register_command("info", "информационные окна: /info [название]");
        if let Err(e) = load() { s.log(&format!("ошибка настроек: {e}")); }
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if name != "info" { return false; }
        let config = match load() {
            Ok(c) => c,
            Err(e) => { s.log(&format!("ошибка настроек: {e}")); s.send_message(p, "§cИнформационные окна временно недоступны."); return true; }
        };
        let id = args.trim();
        if id.is_empty() {
            if config.windows.is_empty() { s.send_message(p, "§7Информационных окон пока нет."); }
            else {
                s.send_message(p, "§bИнформационные окна: §7/info <название>");
                for w in &config.windows { s.send_message(p, &format!("§f{} §7— {}", w.id, w.title)); }
            }
        } else if let Some(w) = config.windows.iter().find(|w| w.id == id) {
            match packet(w) {
                Ok(data) => { if !s.send_plugin(p, "MC189|Ui", &data) { s.log("не удалось отправить окно игроку"); } }
                Err(e) => { s.log(&format!("окно {}: {e}", w.id)); s.send_message(p, "§cНе удалось открыть окно."); }
            }
        } else { s.send_message(p, "§cОкно не найдено. Список: /info"); }
        true
    }
}

module!(InfoWindows, "infowindows", "0.1.0");

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn config_validation() {
        assert!(parse_config(EXAMPLE).is_ok());
        assert!(parse_config(r##"{"windows":[{"id":"bad!","title":"x","text":"x"}]}"##).is_err());
        assert!(parse_config(r##"{"windows":[{"id":"a","title":"x","text":"x","color":"#12345g"}]}"##).is_err());
        assert!(parse_config(r##"{"windows":[{"id":"a","title":"x","text":"x"},{"id":"a","title":"x","text":"x"}]}"##).is_err());
    }
    #[test]
    fn packet_is_ui_show_with_utf8_json() {
        let config = parse_config(EXAMPLE).unwrap();
        let bytes = packet(&config.windows[0]).unwrap();
        assert_eq!(bytes[0], 1);
        let (mut n, mut shift, mut pos) = (0usize, 0, 1);
        loop { let b = bytes[pos]; pos += 1; n |= ((b & 127) as usize) << shift; shift += 7; if b & 128 == 0 { break; } }
        assert_eq!(bytes.len() - pos, n);
        let json: serde_json::Value = serde_json::from_slice(&bytes[pos..]).unwrap();
        assert_eq!(json["id"], "info_welcome");
        assert_eq!(json["detail"]["text"], config.windows[0].text);
    }
}
