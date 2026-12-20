//! Номера блоков 1.8.9 (`id << 4 | meta`) ↔ имена 26.x — для модулей, собранных под старый сервер (module-api ABI 13):
//! модуль говорит номерами 1.8.9, сервер переводит по таблице `blocks26.json` (port26/tools/blocks26, делает make_table.py).
//! Обратный перевод: у имени 26.x берётся самый первый номер 1.8.9 из таблицы (meta 0, если он есть).

use std::{collections::HashMap, path::PathBuf, sync::OnceLock};

pub struct Legacy {
    to_new: HashMap<u32, String>,
    to_old: HashMap<String, u32>,
}

static T: OnceLock<Legacy> = OnceLock::new();

/// Файл таблицы: $MC26_TABLE, иначе `tools/blocks26/blocks26.json` выше текущей папки или папки программы.
fn table_path() -> PathBuf {
    if let Ok(p) = std::env::var("MC26_TABLE") {
        return p.into();
    }
    let starts = [std::env::current_dir().ok(), std::env::current_exe().ok().and_then(|p| p.parent().map(Into::into))];
    for mut here in starts.into_iter().flatten() {
        loop {
            for c in [here.join("tools/blocks26/blocks26.json"), here.join("port26/tools/blocks26/blocks26.json")] {
                if c.is_file() {
                    return c;
                }
            }
            if !here.pop() {
                break;
            }
        }
    }
    "blocks26.json".into()
}

pub fn get() -> &'static Legacy {
    T.get_or_init(|| {
        let p = table_path();
        let text = std::fs::read_to_string(&p).unwrap_or_else(|_| {
            eprintln!("{}: нет таблицы блоков — модули увидят только воздух (python port26/tools/blocks26/make_table.py)", p.display());
            "{}".into()
        });
        Legacy::parse(&text)
    })
}

impl Legacy {
    pub fn parse(text: &str) -> Self {
        let m: HashMap<String, String> = serde_json::from_str(text).unwrap_or_default();
        let mut to_new = HashMap::new();
        let mut pairs: Vec<(u32, String)> = Vec::new();
        for (k, v) in m {
            let Some((i, meta)) = k.split_once(':') else { continue };
            let (Ok(i), Ok(meta)) = (i.parse::<u32>(), meta.parse::<u32>()) else { continue };
            let old = i << 4 | meta;
            to_new.insert(old, v.clone());
            pairs.push((old, v));
        }
        pairs.sort();
        let mut to_old = HashMap::new();
        for (old, v) in pairs {
            to_old.entry(v).or_insert(old);
        }
        Legacy { to_new, to_old }
    }
    /// Номер 1.8.9 → имя 26.x (0 — воздух; неизвестный — воздух).
    pub fn new_name(&self, old: u32) -> String {
        if old == 0 {
            return "minecraft:air".into();
        }
        self.to_new.get(&old).cloned().unwrap_or_else(|| "minecraft:air".into())
    }
    /// Имя 26.x → номер 1.8.9; нет точного — по имени блока без свойств; совсем нет — 1 (камень), воздух — 0.
    pub fn old_id(&self, name: &str) -> u32 {
        if name.starts_with("minecraft:air") || name.starts_with("minecraft:cave_air") {
            return 0;
        }
        if let Some(&o) = self.to_old.get(name) {
            return o;
        }
        let base = name.split('[').next().unwrap_or(name);
        self.to_old.iter().filter(|(k, _)| k.split('[').next() == Some(base)).map(|(_, &v)| v).min().unwrap_or(1 << 4)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn both_ways() {
        let l = Legacy::parse(r#"{"1:0":"minecraft:stone","1:1":"minecraft:granite","53:0":"minecraft:oak_stairs[facing=east,half=bottom,shape=straight,waterlogged=false]"}"#);
        assert_eq!(l.new_name(1 << 4 | 1), "minecraft:granite");
        assert_eq!(l.old_id("minecraft:stone"), 16);
        assert_eq!(l.old_id("minecraft:oak_stairs[facing=west,half=top,shape=straight,waterlogged=false]"), 53 << 4);
        assert_eq!(l.old_id("minecraft:air"), 0);
        assert_eq!(l.new_name(4000 << 4), "minecraft:air");
    }
}

/// Предметы 1.8.9 (id, урон) → предмет 26.x по таблице items26.json (port26/tools/items26, Codex C4).
static ITEMS: OnceLock<HashMap<String, String>> = OnceLock::new();
static ITEMS_BACK: OnceLock<HashMap<String, (i16, i16)>> = OnceLock::new();

/// Предмет 26.x (имя) → номер и урон 1.8.9 (самый первый в таблице).
pub fn old_item(name: &str) -> Option<(i16, i16)> {
    ITEMS_BACK
        .get_or_init(|| {
            let mut pairs: Vec<((i16, i16), String)> = items()
                .iter()
                .filter_map(|(k, v)| {
                    let (a, b) = k.split_once(':')?;
                    Some(((a.parse().ok()?, b.parse().ok()?), v.clone()))
                })
                .collect();
            pairs.sort();
            let mut m = HashMap::new();
            for (k, v) in pairs {
                m.entry(v).or_insert(k);
            }
            m
        })
        .get(name)
        .copied()
}

fn items() -> &'static HashMap<String, String> {
    ITEMS.get_or_init(|| {
        // MC26_ITEMS_TABLE, иначе items26.json рядом с таблицей блоков (выкладка на RU), иначе tools/items26/items26.json
        let t = table_path();
        let p = std::env::var("MC26_ITEMS_TABLE").map(std::path::PathBuf::from).ok()
            .or_else(|| Some(t.with_file_name("items26.json")).filter(|p| p.is_file()))
            .or_else(|| t.parent().and_then(|d| d.parent()).map(|d| d.join("items26/items26.json")))
            .unwrap_or_default();
        let text = std::fs::read_to_string(&p).unwrap_or_else(|_| {
            eprintln!("{}: нет таблицы предметов (python port26/tools/items26/make_items.py)", p.display());
            "{}".into()
        });
        let v: HashMap<String, serde_json::Value> = serde_json::from_str(&text).unwrap_or_default();
        v.into_iter().filter_map(|(k, x)| Some((k, x["id"].as_str()?.to_string()))).collect()
    })
}

/// Номер предмета в реестре 26.x по имени (data26/registries.json, реестр minecraft:item).
fn item_ids() -> &'static HashMap<String, u32> {
    static IDS: OnceLock<HashMap<String, u32>> = OnceLock::new();
    IDS.get_or_init(|| {
        let p = crate::blocks::data_dir().join("registries.json");
        let v: serde_json::Value = std::fs::read_to_string(&p).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default();
        v["minecraft:item"]["entries"]
            .as_object()
            .map(|o| o.iter().filter_map(|(k, e)| Some((k.clone(), e["protocol_id"].as_u64()? as u32))).collect())
            .unwrap_or_default()
    })
}

pub fn item(id: i32, damage: i32, count: i32) -> Option<azalea_inventory::ItemStack> {
    if (5000..=5999).contains(&id) {
        // свои предметы — бумага с компонентами (items.rs, пакет W3-items-hands)
        return crate::items::stack((id as i16, count.clamp(0, 127) as u8, damage as i16, 0));
    }
    let name = items().get(&format!("{id}:{damage}")).or_else(|| items().get(&format!("{id}:0")))?;
    let pid = *item_ids().get(name)?;
    let kind = azalea_registry::builtin::ItemKind::try_from(pid).ok()?;
    Some(azalea_inventory::ItemStack::Present(azalea_inventory::ItemStackData { count, kind, component_patch: Default::default() }))
}

/// Данные предмета 1.8.9, которых нет в (id, урон): цвет кожаной брони, блеск, голова с текстурой — как у модуля stands.
#[derive(Default)]
pub struct Extra<'a> {
    /// 0xRRGGBB (кожаная броня 298…301 — dyed_color)
    pub color: Option<u32>,
    /// блеск зачарования (enchantment_glint_override)
    pub glint: bool,
    /// хэш текстуры Mojang (textures.minecraft.net/texture/<хэш>) — голова 397:3 (profile)
    pub head: Option<&'a str>,
}

/// Предмет 26.x с компонентами (цвет, блеск, текстура головы) — для стоек, НПС, витрин.
pub fn item_ext(id: i32, damage: i32, count: i32, x: &Extra) -> Option<azalea_inventory::ItemStack> {
    use azalea_auth::game_profile::{GameProfileProperties, ProfilePropertyValue};
    use azalea_registry::item::components::{DyedColor, EnchantmentGlintOverride, PartialOrFullProfile, PartialProfile, Profile};
    let mut it = item(id, damage, count)?;
    if let Some(c) = x.color.filter(|c| *c <= 0xFF_FFFF) {
        it = it.with_component(DyedColor { rgb: c as i32 });
    }
    if x.glint {
        it = it.with_component(EnchantmentGlintOverride { show_glint: true });
    }
    if let Some(h) = x.head.filter(|h| (1..=80).contains(&h.len()) && h.bytes().all(|b| b.is_ascii_hexdigit())) {
        // неподписанное свойство textures, как у голов 1.8.9 (SkullOwner без подписи)
        let tex = format!(r#"{{"textures":{{"SKIN":{{"url":"http://textures.minecraft.net/texture/{h}"}}}}}}"#);
        let mut props = GameProfileProperties::default();
        props.map.insert("textures".into(), ProfilePropertyValue { value: b64(tex.as_bytes()), signature: None });
        let p = PartialProfile { name: None, id: None, properties: props };
        it = it.with_component(Profile { unpack: Box::new(PartialOrFullProfile::Partial(p)), skin_patch: Default::default() });
    }
    Some(it)
}

pub fn b64(b: &[u8]) -> String {
    const T: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut s = String::new();
    for c in b.chunks(3) {
        let n = (c[0] as u32) << 16 | (*c.get(1).unwrap_or(&0) as u32) << 8 | *c.get(2).unwrap_or(&0) as u32;
        for i in 0..4 {
            s.push(if i <= c.len() { T[(n >> (18 - 6 * i) & 63) as usize] as char } else { '=' });
        }
    }
    s
}

#[cfg(test)]
mod item_tests {
    use azalea_buf::AzBuf;

    /// Компоненты пишутся в пакет (байты читаются обратно кодом azalea).
    #[test]
    fn components_roundtrip() {
        let x = super::Extra { color: Some(0x2366AA), glint: true, head: Some("59da54ff") };
        // таблицы предметов может не быть (чистая копия) — тогда проверять нечего
        let Some(it) = super::item_ext(397, 3, 1, &x) else { return };
        let ctx = crate::registries::ctx();
        let mut buf = Vec::new();
        it.azalea_write(ctx, &mut buf).unwrap();
        let back = azalea_registry::item::ItemStack::azalea_read(ctx, &mut std::io::Cursor::new(&buf[..])).unwrap();
        assert_eq!(back, it);
        let p = it.component_patch();
        assert!(p.has::<azalea_registry::item::components::Profile>());
        assert!(p.has::<azalea_registry::item::components::DyedColor>());
        assert!(p.has::<azalea_registry::item::components::EnchantmentGlintOverride>());
    }
}
