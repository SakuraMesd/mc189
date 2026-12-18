//! Реестры, которые сервер присылает на этапе настройки (configuration).
//!
//! Список (34 реестра) снят с самой игры: `RegistryDataLoader.SYNCHRONIZED_REGISTRIES` в jar 26.4.1; записи — из данных
//! ванильного сервера (azalea). Содержимое записей клиент берёт из своего встроенного пакета `minecraft:core`
//! (мы его объявляем в SelectKnownPacks), поэтому шлём только имена — их порядок задаёт номера (измерение, биом, рисунок…).
//! Свои измерения и биомы потом дописываются сюда же, уже с данными.

use std::sync::LazyLock;

pub struct Registry {
    pub id: String,
    pub entries: Vec<String>,
}

pub static SYNCED: LazyLock<Vec<Registry>> = LazyLock::new(|| {
    let json: serde_json::Value = serde_json::from_str(include_str!("../data/sync_registries.json")).expect("sync_registries.json");
    json.as_array()
        .expect("массив реестров")
        .iter()
        .map(|r| Registry {
            id: r["registry"].as_str().unwrap().to_string(),
            entries: r["entries"].as_array().unwrap().iter().map(|e| e.as_str().unwrap().to_string()).collect(),
        })
        .collect()
});

/// Ctx для azalea: пакеты с номерами записей реестров (измерение, теги, урон…) пишутся и читаются по нему.
/// Ванильные реестры azalea — те же, что мы присылаем (тот же источник и порядок).
pub fn ctx() -> azalea_buf::Ctx<'static> {
    let r: &'static azalea_registry::holder::Registries = &azalea_registry::holder::default::VANILLA_REGISTRIES;
    r.into()
}

/// Номер записи в реестре (как его узнает клиент) — по порядку, в котором мы её прислали.
pub fn id_of(registry: &str, entry: &str) -> Option<u32> {
    SYNCED.iter().find(|r| r.id == registry)?.entries.iter().position(|e| e == entry).map(|i| i as u32)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn overworld_and_plains() {
        assert_eq!(SYNCED.len(), 34);
        assert_eq!(id_of("minecraft:dimension_type", "minecraft:overworld"), Some(0));
        assert_eq!(id_of("minecraft:worldgen/biome", "minecraft:plains"), Some(42));
    }
}
