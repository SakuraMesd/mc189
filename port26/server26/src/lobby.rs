//! Виртуальные сущности модулей на 26.x (`entity_set` / `entity_remove`, module-api ABI 4) — замена `server/src/lobby.rs`.
//! Описание то же (JSON с "type"): модули НПС, голограмм, стоек, кейсов работают без правок.
//!
//! - hologram — одна текстовая сущность (TextDisplay) со строками через перевод строки, всегда лицом к игроку;
//! - npc — сущность игрока: в Tab не видна, ник скрыт командой `honoka_npc`, строки — текстом над головой; свой скин
//!   (PNG из папки модуля) уходит клиенту каналом `honoka:skin` — рисует загрузчик loader26 (задание C7);
//! - display — предмет (ItemDisplay); stand — стойка для брони: флаги, позы, имя, снаряжение.
//! - panel (голограммы-панели загрузчика 1.8.9) — ещё нет: нужен loader26.
//! Видят все игроки мира (лобби небольшое); клик по сущности уходит модулю-владельцу.

use std::{
    collections::HashMap,
    sync::{Mutex, OnceLock},
};

use azalea_chat::FormattedText;
use azalea_core::{entity_id::MinecraftEntityId, position::Vec3};
use azalea_entity::{EntityDataItem, EntityDataValue, EntityMetadataItems, Rotations};
use azalea_protocol::packets::game::{
    ClientboundGamePacket,
    c_add_entity::ClientboundAddEntity,
    c_player_info_update::{ActionEnumSet, ClientboundPlayerInfoUpdate, PlayerInfoEntry},
    c_remove_entities::ClientboundRemoveEntities,
    c_set_entity_data::ClientboundSetEntityData,
    c_set_equipment::{ClientboundSetEquipment, EquipmentSlots},
};
use azalea_protocol::packets::Packet;
use azalea_registry::builtin::EntityKind;
use serde_json::Value;
use uuid::Uuid;

/// Шаг строк голограммы, как в 1.8.9.
const LINE: f64 = 0.27;

pub struct Ent {
    /// в каком мире видна (поле "world" описания, как у 1.8.9)
    pub wid: u32,
    /// имя игрока-НПС (для команды, прячущей ник) и свои каналы (скин) — новым зрителям
    pub npc: Option<String>,
    pub payloads: Vec<(String, Vec<u8>)>,
    pub owner: String,
    pub spec: String,
    /// номера сущностей у клиентов (тело и строки)
    pub eids: Vec<i32>,
    /// пакеты появления (в порядке) — шлём каждому новому зрителю
    pub spawn: Vec<ClientboundGamePacket>,
}

#[derive(Default)]
struct State {
    next: u32,
    ents: HashMap<u32, Ent>,
}

static S: OnceLock<Mutex<State>> = OnceLock::new();
fn st() -> std::sync::MutexGuard<'static, State> {
    S.get_or_init(|| Mutex::new(State::default())).lock().unwrap()
}

fn f(v: &Value, k: &str) -> Option<f64> {
    v.get(k).and_then(Value::as_f64).filter(|x| x.is_finite())
}
fn lines_of(v: &Value) -> Vec<String> {
    v.get("lines").and_then(Value::as_array).map_or_else(Vec::new, |a| a.iter().take(16).map(|l| l.as_str().unwrap_or("").chars().take(256).collect()).collect())
}
fn item(v: &Value) -> Option<azalea_inventory::ItemStack> {
    let id = v.get("id")?.as_i64()?;
    let dmg = v.get("damage").and_then(Value::as_i64).unwrap_or(0);
    let count = v.get("count").and_then(Value::as_i64).unwrap_or(1).clamp(1, 64) as i32;
    crate::legacy::item(id as i32, dmg as i32, count)
}
fn b64(b: &[u8]) -> String {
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

fn md(index: u8, value: EntityDataValue) -> EntityDataItem {
    EntityDataItem { index, value }
}
fn text(t: &str) -> FormattedText {
    FormattedText::from(t.to_string())
}

/// Пакеты появления по описанию. `eid` — выдаёт номера сущностей.
fn build(handle: u32, owner: &str, v: &Value, eid: &mut dyn FnMut() -> i32) -> Result<(Vec<i32>, Vec<ClientboundGamePacket>, Vec<(String, Vec<u8>)>), String> {
    let (Some(x), Some(y), Some(z)) = (f(v, "x"), f(v, "y"), f(v, "z")) else { return Err("нужны x, y, z".into()) };
    let yaw = f(v, "yaw").unwrap_or(0.0) as f32;
    let pitch = f(v, "pitch").unwrap_or(0.0).clamp(-90.0, 90.0) as f32;
    let lines = lines_of(v);
    let mut eids = Vec::new();
    let mut out: Vec<ClientboundGamePacket> = Vec::new();
    let mut extra = Vec::new();
    let add = |out: &mut Vec<ClientboundGamePacket>, id: i32, kind: EntityKind, p: Vec3, uuid: Uuid, yaw: f32, pitch: f32| {
        out.push(
            ClientboundAddEntity {
                id: MinecraftEntityId(id),
                uuid,
                entity_type: kind,
                position: p,
                movement: Vec3::ZERO.into(),
                x_rot: crate::game::angle(pitch),
                y_rot: crate::game::angle(yaw),
                y_head_rot: crate::game::angle(yaw),
                data: 0,
            }
            .into_variant(),
        );
    };
    // строки текстом: верхняя — первая, низ последней строки — на y − (n−1)·шаг (как стойки-подписи 1.8.9)
    let text_lines = |out: &mut Vec<ClientboundGamePacket>, eids: &mut Vec<i32>, eid: &mut dyn FnMut() -> i32, top: f64| {
        if lines.is_empty() {
            return;
        }
        let id = eid();
        eids.push(id);
        let bottom = top - (lines.len() as f64 - 1.0) * LINE;
        add(out, id, EntityKind::TextDisplay, Vec3::new(x, bottom, z), Uuid::new_v4(), 0.0, 0.0);
        out.push(
            ClientboundSetEntityData {
                id: MinecraftEntityId(id),
                packed_items: EntityMetadataItems(vec![
                    md(15, EntityDataValue::Byte(3)),             // лицом к игроку
                    md(23, EntityDataValue::FormattedText(Box::new(text(&lines.join("\n"))))),
                    md(24, EntityDataValue::Int(400)),
                    md(27, EntityDataValue::Byte(1 | 4)),         // тень, фон как у ника
                ]),
            }
            .into_variant(),
        );
    };
    match v.get("type").and_then(Value::as_str).unwrap_or("") {
        "hologram" => {
            if lines.is_empty() {
                return Err("у голограммы нет строк".into());
            }
            text_lines(&mut out, &mut eids, eid, y);
        }
        "npc" => {
            let id = eid();
            eids.push(id);
            let name = format!("npc{handle}");
            let uuid = Uuid::from_u128(0x6d633138_0000_2000_8000_000000000000 | handle as u128);
            out.push(
                ClientboundPlayerInfoUpdate {
                    actions: ActionEnumSet {
                        add_player: true,
                        initialize_chat: false,
                        update_game_mode: false,
                        update_listed: true,
                        update_latency: false,
                        update_display_name: false,
                        update_list_order: false,
                        update_hat: false,
                    },
                    entries: vec![PlayerInfoEntry { profile: azalea_auth::game_profile::GameProfile::new(uuid, name.clone()), listed: false, ..Default::default() }],
                }
                .into_variant(),
            );
            add(&mut out, id, EntityKind::Player, Vec3::new(x, y, z), uuid, yaw, pitch);
            if let Some(h) = v.get("hand").and_then(item) {
                out.push(ClientboundSetEquipment { entity_id: MinecraftEntityId(id), slots: EquipmentSlots { slots: vec![(azalea_inventory::components::EquipmentSlot::Mainhand, h)] } }.into_variant());
            }
            // ник над головой прячет команда honoka_npc (её шлёт соединение при входе); строки — выше головы
            out.push(
                azalea_protocol::packets::game::c_set_player_team::ClientboundSetPlayerTeam {
                    name: "honoka_npc".into(),
                    method: azalea_protocol::packets::game::c_set_player_team::Method::Join(vec![name.clone()]),
                }
                .into_variant(),
            );
            text_lines(&mut out, &mut eids, eid, y + 2.05 + (lines.len() as f64 - 1.0) * LINE);
            if let Some(file) = v.get("skin_file").and_then(Value::as_str) {
                let p = crate::modules::dir().join(owner).join(file);
                if let Ok(png) = std::fs::read(&p) {
                    // тело как у MC189|Skin 1.8.9: имя, тонкие руки, PNG
                    let mut b = Vec::new();
                    b.extend_from_slice(&(name.len() as u16).to_be_bytes());
                    b.extend_from_slice(name.as_bytes());
                    b.push(v.get("slim").and_then(Value::as_bool).unwrap_or(false) as u8);
                    b.extend_from_slice(&png);
                    extra.push(("honoka:skin".to_string(), b));
                }
            }
        }
        "display" => {
            let it = v.get("item").and_then(item).ok_or("у витрины нет item {id, damage}")?;
            let id = eid();
            eids.push(id);
            add(&mut out, id, EntityKind::ItemDisplay, Vec3::new(x, y + 0.5, z), Uuid::new_v4(), yaw, 0.0);
            out.push(ClientboundSetEntityData { id: MinecraftEntityId(id), packed_items: EntityMetadataItems(vec![md(15, EntityDataValue::Byte(1)), md(23, EntityDataValue::ItemStack(it))]) }.into_variant());
            text_lines(&mut out, &mut eids, eid, y + 1.4 + (lines.len() as f64 - 1.0) * LINE);
        }
        "stand" => {
            let id = eid();
            eids.push(id);
            add(&mut out, id, EntityKind::ArmorStand, Vec3::new(x, y, z), Uuid::new_v4(), yaw, 0.0);
            let b = |k: &str, d: bool| v.get(k).and_then(Value::as_bool).unwrap_or(d);
            let flags = (b("small", false) as u8) | (b("arms", true) as u8) << 2 | ((!b("base", true)) as u8) << 3 | (b("marker", false) as u8) << 4;
            let mut items = vec![md(15, EntityDataValue::Byte(flags))];
            for (i, k) in ["head", "body", "larm", "rarm", "lleg", "rleg"].iter().enumerate() {
                let a = |n: usize| v.pointer(&format!("/pose/{k}/{n}")).and_then(Value::as_f64).unwrap_or(0.0) as f32;
                items.push(md(16 + i as u8, EntityDataValue::Rotations(Rotations { x: a(0), y: a(1), z: a(2) })));
            }
            if b("invisible", false) {
                items.push(md(0, EntityDataValue::Byte(0x20)));
            }
            let name = v.get("name").and_then(Value::as_str).unwrap_or("");
            if !name.is_empty() {
                items.push(md(2, EntityDataValue::OptionalFormattedText(Some(Box::new(text(name))))));
                items.push(md(3, EntityDataValue::Boolean(b("show_name", false))));
            }
            out.push(ClientboundSetEntityData { id: MinecraftEntityId(id), packed_items: EntityMetadataItems(items) }.into_variant());
            use azalea_inventory::components::EquipmentSlot as S;
            let mut slots = Vec::new();
            for (k, s) in [("hand", S::Mainhand), ("off", S::Offhand), ("boots", S::Feet), ("legs", S::Legs), ("chest", S::Chest), ("helmet", S::Head)] {
                if let Some(it) = v.pointer(&format!("/wear/{k}")).and_then(item) {
                    slots.push((s, it));
                }
            }
            if !slots.is_empty() {
                out.push(ClientboundSetEquipment { entity_id: MinecraftEntityId(id), slots: EquipmentSlots { slots } }.into_variant());
            }
        }
        "panel" => {
            // панель рисует loader26 (Codex C7, loader26/PANELS.md): канал honoka:panel, JSON show/hide; картинки — base64
            let style = v.get("panel").cloned().filter(Value::is_object).ok_or("у панели нет объекта panel")?;
            let mut images = serde_json::Map::new();
            if let Some(name) = style.pointer("/bg/image").and_then(Value::as_str).filter(|n| !n.is_empty() && !n.contains("..")) {
                let p = crate::modules::dir().join(owner).join("images").join(name);
                match std::fs::read(&p) {
                    Ok(png) => {
                        images.insert(name.to_string(), Value::String(b64(&png)));
                    }
                    Err(e) => println!("[{owner}] панель: {}: {e}", p.display()),
                }
            }
            let show = serde_json::json!({"op": "show", "id": handle, "x": x, "y": y, "z": z, "style": style, "images": images});
            extra.push(("honoka:panel".to_string(), show.to_string().into_bytes()));
        }
        t => return Err(format!("неизвестный type «{t}»")),
    }
    Ok((eids, out, extra))
}

/// Создать (handle 0) или заменить сущность модуля. 0 — ошибка (в журнал).
pub fn set(world: &crate::World, owner: &str, handle: u32, spec: &str) -> u32 {
    let v: Value = match serde_json::from_str(spec) {
        Ok(v) => v,
        Err(e) => {
            println!("[{owner}] сущность: JSON: {e}");
            return 0;
        }
    };
    let h = if handle == 0 {
        let mut s = st();
        s.next += 1;
        s.next
    } else {
        handle
    };
    let old = {
        let s = st();
        match s.ents.get(&h) {
            Some(e) if e.owner == owner && e.spec == spec => return h,
            Some(e) if e.owner == owner => Some(e.eids.clone()),
            Some(_) => {
                println!("[{owner}] сущность {h}: чужая");
                return 0;
            }
            None if handle != 0 => {
                println!("[{owner}] сущность {handle}: нет такой у модуля");
                return 0;
            }
            None => None,
        }
    };
    let mut alloc = || world.new_entity_id();
    let (eids, spawn, extra) = match build(h, owner, &v, &mut alloc) {
        Ok(r) => r,
        Err(e) => {
            println!("[{owner}] сущность: {e}");
            return 0;
        }
    };
    let wid = v.get("world").and_then(Value::as_u64).unwrap_or(0) as u32;
    if let Some(old) = old {
        world.to_world(wid, vec![ClientboundRemoveEntities { entity_ids: old.into_iter().map(MinecraftEntityId).collect() }.into_variant()]);
    }
    for (ch, data) in &extra {
        world.payload_world(wid, ch, data);
    }
    let extra = extra;
    world.to_world(wid, spawn.clone());
    let npc = (v.get("type").and_then(Value::as_str) == Some("npc")).then(|| format!("npc{h}"));
    st().ents.insert(h, Ent { wid, npc, payloads: extra, owner: owner.into(), spec: spec.into(), eids, spawn });
    h
}

pub fn remove(world: &crate::World, owner: &str, handle: u32) -> bool {
    let gone = {
        let mut s = st();
        match s.ents.get(&handle) {
            Some(e) if e.owner == owner => s.ents.remove(&handle),
            _ => None,
        }
    };
    match gone {
        Some(e) => {
            if !e.eids.is_empty() {
                world.to_world(e.wid, vec![ClientboundRemoveEntities { entity_ids: e.eids.into_iter().map(MinecraftEntityId).collect() }.into_variant()]);
            }
            if e.payloads.iter().any(|(c, _)| c == "honoka:panel") {
                world.payload_world(e.wid, "honoka:panel", serde_json::json!({"op": "hide", "id": handle}).to_string().as_bytes());
            }
            true
        }
        None => false,
    }
}

/// Всё, что игрок должен увидеть в мире wid (при входе и переходе).
pub fn spawn_all(wid: u32) -> Vec<ClientboundGamePacket> {
    st().ents.values().filter(|e| e.wid == wid).flat_map(|e| e.spawn.clone()).collect()
}

pub fn npc_names() -> Vec<String> {
    st().ents.values().filter_map(|e| e.npc.clone()).collect()
}
/// Свои каналы сущностей мира (скины НПС, панели) — при входе и переходе в мир.
pub fn payloads_all(wid: u32) -> Vec<(String, Vec<u8>)> {
    st().ents.values().filter(|e| e.wid == wid).flat_map(|e| e.payloads.clone()).collect()
}
/// Снять панели мира (при уходе игрока из него).
pub fn panel_hides(wid: u32) -> Vec<(String, Vec<u8>)> {
    st().ents
        .iter()
        .filter(|(_, e)| e.wid == wid && e.payloads.iter().any(|(c, _)| c == "honoka:panel"))
        .map(|(h, _)| ("honoka:panel".to_string(), serde_json::json!({"op": "hide", "id": h}).to_string().into_bytes()))
        .collect()
}

/// Чья сущность с этим номером (для клика): (владелец, handle).
pub fn owner_of(eid: i32) -> Option<(String, u32)> {
    st().ents.iter().find(|(_, e)| e.eids.contains(&eid)).map(|(&h, e)| (e.owner.clone(), h))
}
