//! Меню-сундуки модулей на 26.x (`menu_open` / `menu_close`, module-api ABI 4) — замена меню `server/src/lobby.rs`.
//! Описание то же: {"id", "rows" 1–6, "title", "items": [{"slot", "id", "damage", "count", "name", "lore": [], "glow",
//! "head": хэш текстуры}]}. Клик всегда отменяется (забрать нельзя), модуль получает `menu_click`; закрытие — `menu_closed`.

use std::{
    collections::HashMap,
    sync::{Mutex, OnceLock},
};

use azalea_chat::FormattedText;
use azalea_inventory::ItemStack;
use azalea_protocol::packets::{
    Packet,
    game::{
        ClientboundGamePacket, c_container_close::ClientboundContainerClose, c_container_set_content::ClientboundContainerSetContent,
        c_open_screen::ClientboundOpenScreen,
    },
};
use azalea_registry::builtin::MenuKind;
use serde_json::Value;

/// Номер окна меню, как MENU_WIN у 1.8.9.
pub const WIN: i32 = 120;

struct Menu {
    owner: String,
    id: String,
    items: Vec<ItemStack>,
}

static M: OnceLock<Mutex<HashMap<i32, Menu>>> = OnceLock::new();
fn menus() -> std::sync::MutexGuard<'static, HashMap<i32, Menu>> {
    M.get_or_init(Default::default).lock().unwrap()
}

pub fn text(s: &str) -> FormattedText {
    FormattedText::from(s.to_string())
}

/// Голова с картинкой: профиль со ссылкой на текстуру Mojang по хэшу (как docs/HEADS.md).
fn head(hash: &str) -> Option<azalea_registry::item::components::Profile> {
    use azalea_auth::game_profile::{GameProfileProperties, ProfilePropertyValue};
    use azalea_registry::item::components::{PartialOrFullProfile, PartialProfile, Profile};
    if hash.len() < 32 || !hash.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    let json = format!(r#"{{"textures":{{"SKIN":{{"url":"http://textures.minecraft.net/texture/{hash}"}}}}}}"#);
    let mut map = indexmap::IndexMap::new();
    map.insert("textures".to_string(), ProfilePropertyValue { value: base64(json.as_bytes()), signature: None });
    Some(Profile {
        unpack: Box::new(PartialOrFullProfile::Partial(PartialProfile { name: None, id: None, properties: GameProfileProperties { map } })),
        skin_patch: Default::default(),
    })
}

pub fn base64(b: &[u8]) -> String {
    const T: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut s = String::new();
    for c in b.chunks(3) {
        let n = (c[0] as u32) << 16 | (*c.get(1).unwrap_or(&0) as u32) << 8 | *c.get(2).unwrap_or(&0) as u32;
        for i in 0..4 {
            if i <= c.len() {
                s.push(T[(n >> (18 - 6 * i) & 63) as usize] as char);
            } else {
                s.push('=');
            }
        }
    }
    s
}

pub fn slot_item(v: &Value) -> Option<(usize, ItemStack)> {
    use azalea_registry::item::components::{CustomName, EnchantmentGlintOverride, Lore};
    let slot = v.get("slot")?.as_u64()? as usize;
    let hash = v.get("head").and_then(Value::as_str).map(str::to_ascii_lowercase);
    let mut it = match &hash {
        Some(_) => crate::legacy::item(397, 3, 1)?,
        None => {
            let id = v.get("id")?.as_i64()? as i32;
            let dmg = v.get("damage").and_then(Value::as_i64).unwrap_or(0) as i32;
            let count = v.get("count").and_then(Value::as_i64).unwrap_or(1).clamp(1, 64) as i32;
            crate::legacy::item(id, dmg, count)?
        }
    };
    if let Some(n) = v.get("name").and_then(Value::as_str) {
        // как в 1.8.9: имя без курсива
        it = it.with_component(CustomName { name: text(&format!("§r{n}")) });
    }
    if let Some(a) = v.get("lore").and_then(Value::as_array) {
        let lines: Vec<FormattedText> = a.iter().take(32).map(|l| text(&format!("§r§5{}", l.as_str().unwrap_or("")))).collect();
        if !lines.is_empty() {
            it = it.with_component(Lore { lines });
        }
    }
    if v.get("glow").and_then(Value::as_bool).unwrap_or(false) {
        it = it.with_component(EnchantmentGlintOverride { show_glint: true });
    }
    if let Some(p) = hash.as_deref().and_then(head) {
        it = it.with_component(p);
    }
    Some((slot, it))
}

fn content(items: &[ItemStack]) -> ClientboundGamePacket {
    ClientboundContainerSetContent { container_id: WIN, state_id: 0, items: items.to_vec(), carried_item: ItemStack::Empty }.into_variant()
}

/// Открыть (или обновить ячейки) меню модуля у игрока: пакеты для его соединения; Err — ошибка в описании.
pub fn open(owner: &str, player: i32, spec: &str) -> Result<(Vec<ClientboundGamePacket>, Option<(String, String)>), String> {
    let v: Value = serde_json::from_str(spec).map_err(|e| format!("меню: JSON: {e}"))?;
    let id: String = v.get("id").and_then(Value::as_str).unwrap_or("").chars().take(64).collect();
    let rows = v.get("rows").and_then(Value::as_u64).unwrap_or(3).clamp(1, 6) as usize;
    let title: String = v.get("title").and_then(Value::as_str).unwrap_or("").chars().take(64).collect();
    let mut items = vec![ItemStack::Empty; rows * 9];
    for it in v.get("items").and_then(Value::as_array).into_iter().flatten() {
        if let Some((slot, st)) = slot_item(it).filter(|(s, _)| *s < rows * 9) {
            items[slot] = st;
        }
    }
    let mut m = menus();
    let same = m.get(&player).is_some_and(|o| o.owner == owner && o.id == id && o.items.len() == items.len());
    let replaced = if same { None } else { m.remove(&player).filter(|o| o.owner != owner).map(|o| (o.owner, o.id)) };
    let mut out = Vec::new();
    if !same {
        let kind = [MenuKind::Generic9x1, MenuKind::Generic9x2, MenuKind::Generic9x3, MenuKind::Generic9x4, MenuKind::Generic9x5, MenuKind::Generic9x6][rows - 1];
        out.push(ClientboundOpenScreen { container_id: WIN, menu_type: kind, title: text(&title) }.into_variant());
    }
    out.push(content(&items));
    m.insert(player, Menu { owner: owner.into(), id, items });
    Ok((out, replaced))
}

/// Закрыть меню модуля у игрока (если оно его).
pub fn close(owner: &str, player: i32) -> Option<ClientboundGamePacket> {
    let mut m = menus();
    match m.get(&player) {
        Some(x) if x.owner == owner => {
            m.remove(&player);
            Some(ClientboundContainerClose { container_id: WIN }.into_variant())
        }
        _ => None,
    }
}

/// Клик в окне меню: (владелец, id меню, пакет «вернуть ячейки как были»).
pub fn clicked(player: i32) -> Option<(String, String, ClientboundGamePacket)> {
    menus().get(&player).map(|m| (m.owner.clone(), m.id.clone(), content(&m.items)))
}

/// Игрок закрыл окно (или вышел): (владелец, id).
pub fn closed_by(player: i32) -> Option<(String, String)> {
    menus().remove(&player).map(|m| (m.owner, m.id))
}

#[cfg(test)]
mod tests {
    #[test]
    fn base64_like_std() {
        assert_eq!(super::base64(b"Man"), "TWFu");
        assert_eq!(super::base64(b"Ma"), "TWE=");
        assert_eq!(super::base64(b"M"), "TQ==");
    }
}
