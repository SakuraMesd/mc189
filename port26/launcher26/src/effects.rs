//! Профили эффектов (docs/PORT26-RENDER.md, R5): лаунчер пишет выбор в game/honoka-perf.json до запуска игры,
//! loader26 RenderEffects читает его на старте. Состав профилей — как RenderEffects.Profile (Codex). Чужие ключи файла
//! (флаги PerfFlags) не трогаются; запись атомарная.
use serde_json::{Map, Value};
use std::path::Path;

/// Все переключатели RenderEffects.Option.
pub const OPTIONS: [&str; 16] = [
    "halfAmbient", "capAmbient", "hideWeather", "hideSun", "hideMoon", "hideStars", "hideLeaves", "hideSpores", "hideDrips",
    "hideSmoke", "hidePortal", "hideFireflies", "freezeWater", "freezeLava", "freezeFire", "freezePortal",
];

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Profile {
    Original,
    Balanced,
    Low,
    /// набор, отличный от готовых (правили honoka-perf.json руками)
    Custom,
}

impl Profile {
    pub fn options(self) -> &'static [&'static str] {
        match self {
            Profile::Original | Profile::Custom => &[],
            Profile::Balanced => &["halfAmbient", "capAmbient"],
            Profile::Low => &["capAmbient", "halfAmbient", "hideSpores", "hideLeaves", "hideFireflies", "hideDrips", "hideWeather", "hideStars"],
        }
    }
}

fn read(file: &Path) -> Map<String, Value> {
    std::fs::read(file).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()).and_then(|v| v.as_object().cloned()).unwrap_or_default()
}

/// Какой профиль сейчас в файле.
pub fn current(game: &Path) -> Profile {
    let m = read(&game.join("honoka-perf.json"));
    if m.get("renderEffects") != Some(&Value::Bool(true)) {
        return Profile::Original;
    }
    let on: Vec<&str> = OPTIONS.iter().copied().filter(|k| m.get(*k) == Some(&Value::Bool(true))).collect();
    for p in [Profile::Original, Profile::Balanced, Profile::Low] {
        let mut want: Vec<&str> = p.options().to_vec();
        want.sort();
        let mut got = on.clone();
        got.sort();
        if want == got {
            return p;
        }
    }
    Profile::Custom
}

/// Записать профиль (Custom — ничего не менять).
pub fn set(game: &Path, p: Profile) -> Result<(), String> {
    if p == Profile::Custom {
        return Ok(());
    }
    let f = game.join("honoka-perf.json");
    let mut m = read(&f);
    m.insert("renderEffects".into(), Value::Bool(p != Profile::Original));
    for k in OPTIONS {
        m.insert(k.into(), Value::Bool(p.options().contains(&k)));
    }
    std::fs::create_dir_all(game).map_err(|e| e.to_string())?;
    let tmp = f.with_extension("json.part");
    std::fs::write(&tmp, serde_json::to_vec_pretty(&Value::Object(m)).unwrap()).and_then(|_| std::fs::rename(&tmp, &f)).map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn profiles_roundtrip_and_keep_other_flags() {
        let g = std::env::temp_dir().join(format!("cadance26-fx-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&g);
        assert_eq!(current(&g), Profile::Original);
        std::fs::create_dir_all(&g).unwrap();
        std::fs::write(g.join("honoka-perf.json"), r#"{"edgeFog":false,"sectionCompact":true}"#).unwrap();
        for p in [Profile::Low, Profile::Balanced, Profile::Original] {
            set(&g, p).unwrap();
            assert_eq!(current(&g), p);
        }
        let m = read(&g.join("honoka-perf.json"));
        assert_eq!((m["edgeFog"].clone(), m["sectionCompact"].clone()), (Value::Bool(false), Value::Bool(true)));
        set(&g, Profile::Balanced).unwrap();
        let mut m = read(&g.join("honoka-perf.json"));
        m.insert("hideSun".into(), Value::Bool(true));
        std::fs::write(g.join("honoka-perf.json"), serde_json::to_vec(&Value::Object(m)).unwrap()).unwrap();
        assert_eq!(current(&g), Profile::Custom);
        let _ = std::fs::remove_dir_all(&g);
    }
}
