//! Виртуальные сущности модулей на 26.x (`entity_set` / `entity_remove`, module-api ABI 4) — замена `server/src/lobby.rs`.
//! Описание то же (JSON с "type"): модули НПС, голограмм, стоек, кейсов работают без правок.
//!
//! - hologram — одна текстовая сущность (TextDisplay) со строками через перевод строки, всегда лицом к игроку;
//! - npc — сущность игрока: в Tab не видна, ник скрыт командой `honoka_npc`, строки — текстом над головой; свой скин
//!   (PNG из папки модуля) уходит клиенту каналом `honoka:skin` — рисует загрузчик loader26 (задание C7);
//! - display — предмет (ItemDisplay); stand — стойка для брони: флаги, позы, имя, снаряжение; положение вещи на стойке
//!   (поле fit вещи, как server/src/lobby.rs 1.8.9) — строкой «hoka» в custom_data предмета, рисует loader26 Stands.
//! - npc с моделью Blockbench (поле model): тело игрока невидимо (зона нажатия остаётся), модель — каналом
//!   `honoka:model` в теле MC189|Model 1.8.9 (op 1 есть такая, op 3 привязка к eid; op 4 — снять привязку);
//!   клиент просит оснастку `honoka:modelc` (op 1 sha) → `model_request`. Рисует загрузчик (loader26 NpcModels);
//!   перевод .bbmodel — `lobby/rig.rs` (копия server/src/rig.rs); клик — op 5 PLAY (`click`), взгляд — `looks`;
//! - panel — канал `honoka:panel` (loader26 PANELS.md); картинки фона и слоёв холста (board) — base64 в images.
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

pub(crate) mod bbmesh;
pub(crate) mod rig;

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
    /// НПС: где стоит, поворот, смотрит ли на игрока, анимация по клику (как Kind::Npc 1.8.9)
    pub pose: Option<NpcPose>,
    played: Option<std::time::Instant>,
}

#[derive(Clone)]
pub struct NpcPose {
    pub pos: Vec3,
    pub yaw: f32,
    pub pitch: f32,
    pub look: bool,
    pub click_anim: String,
}

/// Дальше — НПС смотрит как настроен (LOOK 1.8.9).
const LOOK: f64 = 8.0;
/// Анимация по клику — не чаще раза в секунду (CLICK_ANIM_GAP 1.8.9).
const CLICK_ANIM_GAP: std::time::Duration = std::time::Duration::from_secs(1);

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
/// Предмет описания: {id, damage, count} + как у модуля stands: color (кожа), glint, head (текстура головы 397:3).
fn item(v: &Value) -> Option<azalea_inventory::ItemStack> {
    let id = v.get("id")?.as_i64()?;
    let dmg = v.get("damage").and_then(Value::as_i64).unwrap_or(0);
    let count = v.get("count").and_then(Value::as_i64).unwrap_or(1).clamp(1, 64) as i32;
    let x = crate::legacy::Extra {
        color: v.get("color").and_then(Value::as_u64).filter(|c| *c <= 0xFF_FFFF).map(|c| c as u32),
        glint: v.get("glint").and_then(Value::as_bool).unwrap_or(false),
        head: v.get("head").and_then(Value::as_str).filter(|_| id == 397 && dmg == 3),
    };
    crate::legacy::item_ext(id as i32, dmg as i32, count, &x)
}
use crate::legacy::b64;

/// Положение вещи на стойке, как wear_of 1.8.9: fit — 7 или 10 конечных чисел (сдвиг x y z, поворот x y z, размер и,
/// если отвязана от руки, ещё 3 угла руки) → строка через пробел (f64 to_string, как NBT «hoka» 1.8.9); иначе None.
fn fit_of(w: &Value) -> Option<String> {
    let a = w.get("fit")?.as_array().filter(|a| a.len() == 7 || a.len() == 10)?;
    a.iter().map(|x| x.as_f64().filter(|x| x.is_finite()).map(|x| x.to_string())).collect::<Option<Vec<_>>>().map(|a| a.join(" "))
}

/// Предмет с fit: строка «hoka» в custom_data (к тому, что там уже есть — mc189 своих предметов 5000–5999).
fn with_fit(it: azalea_inventory::ItemStack, w: &Value) -> azalea_inventory::ItemStack {
    use azalea_registry::item::components::CustomData;
    use simdnbt::owned::{NbtCompound, NbtTag};
    let Some(fit) = fit_of(w) else { return it };
    let mut vals: Vec<(simdnbt::Mutf8String, NbtTag)> = it
        .as_present()
        .and_then(|d| d.component_patch.get::<CustomData>())
        .map(|c| c.0.iter().filter(|(k, _)| k.to_str() != "hoka").map(|(k, v)| (k.to_owned(), v.clone())).collect())
        .unwrap_or_default();
    vals.push(("hoka".into(), NbtTag::String(fit.as_str().into())));
    it.with_component(CustomData(NbtCompound::from_values(vals)))
}

/// fit из custom_data предмета (то, что получит клиент); None — нет.
#[cfg(test)]
fn fit_in(it: &azalea_inventory::ItemStack) -> Option<String> {
    use azalea_registry::item::components::CustomData;
    Some(it.as_present()?.component_patch.get::<CustomData>()?.0.string("hoka")?.to_str().into_owned())
}

/// Канал моделей НПС (MC189|Model 1.8.9) и запросов клиента (MC189|ModelC).
pub const MODEL: &str = "honoka:model";
pub const MODEL_C: &str = "honoka:modelc";

/// Перевод .bbmodel → оснастка (JSON-строка) — `server/src/rig.rs`. Подключает main.rs (`set_rig`): без него модели
/// не отправляются, тело НПС всё равно невидимо.
static RIG: OnceLock<fn(&[u8]) -> Result<String, String>> = OnceLock::new();
/// свой перевод по умолчанию (main.rs set_rig не зовёт)
fn rig_json(src: &[u8]) -> Result<String, String> {
    rig::convert(src).map(|v| v.to_string())
}
pub fn set_rig(f: fn(&[u8]) -> Result<String, String>) {
    let _ = RIG.set(f);
}

/// Оснастки моделей: sha256(JSON) → zlib(JSON). Клиент просит по хэшу, хранит у себя (проверяет SHA-256).
fn models() -> std::sync::MutexGuard<'static, HashMap<String, std::sync::Arc<Vec<u8>>>> {
    static M: OnceLock<Mutex<HashMap<String, std::sync::Arc<Vec<u8>>>>> = OnceLock::new();
    M.get_or_init(Default::default).lock().unwrap()
}

/// module/<владелец>/models/<id>.bbmodel → хэш оснастки (как model_of 1.8.9).
fn model_of(owner: &str, id: &str) -> Result<String, String> {
    if id.is_empty() || id.len() > 64 || !id.chars().all(|c| c.is_alphanumeric() || c == '_' || c == '-' || c == ' ') {
        return Err(format!("модель «{id}»: имя — буквы, цифры, _ - и пробел"));
    }
    let conv = RIG.get().copied().unwrap_or(rig_json);
    let p = crate::modules::dir().join(owner).join("models").join(format!("{id}.bbmodel"));
    let src = std::fs::read(&p).map_err(|e| format!("модель {}: {e}", p.display()))?;
    let json = conv(&src).map_err(|e| format!("модель {}: {e}", p.display()))?;
    let sha: String = sha256(json.as_bytes()).iter().map(|b| format!("{b:02x}")).collect();
    let mut m = models();
    if !m.contains_key(&sha) {
        use std::io::Write;
        let mut z = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::best());
        z.write_all(json.as_bytes()).map_err(|e| e.to_string())?;
        let z = z.finish().map_err(|e| e.to_string())?;
        if z.len() > 1_000_000 {
            return Err(format!("модель {}: оснастка {} КБ — больше 1 МБ", p.display(), z.len() / 1024));
        }
        println!("[{owner}] модель {id}: {} КБ (zlib), хэш {}", z.len() / 1024, &sha[..12]);
        m.insert(sha.clone(), std::sync::Arc::new(z));
    }
    Ok(sha)
}

fn put_str(b: &mut Vec<u8>, s: &str) {
    crate::chunk::varint(b, s.len() as i32);
    b.extend_from_slice(s.as_bytes());
}

/// honoka:modelc от игрока (op 1 GET sha) → тело honoka:model op 2 DATA sha, zlib(JSON). Тот же хэш одному игроку —
/// не чаще раза в 30 с (как model_get 1.8.9). Подключает game.rs (ветка CustomPayload с MODEL_C).
pub fn model_request(player: i32, data: &[u8]) -> Option<Vec<u8>> {
    let (&op, rest) = data.split_first()?;
    if op != 1 {
        return None;
    }
    let mut c = std::io::Cursor::new(rest);
    let n = azalea_buf::AzBufVar::azalea_read_var(crate::registries::ctx(), &mut c).ok().filter(|n: &u32| *n <= 64)? as usize;
    let at = c.position() as usize;
    let sha = std::str::from_utf8(rest.get(at..at + n)?).ok()?;
    let z = models().get(sha)?.clone();
    static SENT: OnceLock<Mutex<HashMap<(i32, String), std::time::Instant>>> = OnceLock::new();
    let now = std::time::Instant::now();
    {
        let mut sent = SENT.get_or_init(Default::default).lock().unwrap();
        if sent.get(&(player, sha.to_string())).is_some_and(|t| now.duration_since(*t).as_secs() < 30) {
            return None;
        }
        sent.retain(|_, t| now.duration_since(*t).as_secs() < 30);
        sent.insert((player, sha.to_string()), now);
    }
    println!("[модели] игрок {player}: модель {} отправлена", &sha[..sha.len().min(12)]);
    let mut b = vec![2u8];
    put_str(&mut b, sha);
    b.extend_from_slice(&z);
    Some(b)
}

/// SHA-256 (FIPS 180-4) — хэш оснастки, клиент 1.8.9 его сверяет.
fn sha256(data: &[u8]) -> [u8; 32] {
    const K: [u32; 64] = [
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3,
        0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
        0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
        0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
    ];
    let mut h: [u32; 8] = [0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19];
    let mut m = data.to_vec();
    m.push(0x80);
    while m.len() % 64 != 56 {
        m.push(0);
    }
    m.extend_from_slice(&((data.len() as u64) * 8).to_be_bytes());
    for block in m.chunks(64) {
        let mut w = [0u32; 64];
        for i in 0..16 {
            w[i] = u32::from_be_bytes(block[i * 4..i * 4 + 4].try_into().unwrap());
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16].wrapping_add(s0).wrapping_add(w[i - 7]).wrapping_add(s1);
        }
        let [mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut hh] = h;
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ (!e & g);
            let t1 = hh.wrapping_add(s1).wrapping_add(ch).wrapping_add(K[i]).wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let t2 = s0.wrapping_add(maj);
            hh = g;
            g = f;
            f = e;
            e = d.wrapping_add(t1);
            d = c;
            c = b;
            b = a;
            a = t1.wrapping_add(t2);
        }
        for (x, y) in h.iter_mut().zip([a, b, c, d, e, f, g, hh]) {
            *x = x.wrapping_add(y);
        }
    }
    let mut out = [0u8; 32];
    for (i, x) in h.iter().enumerate() {
        out[i * 4..i * 4 + 4].copy_from_slice(&x.to_be_bytes());
    }
    out
}

fn md(index: u8, value: EntityDataValue) -> EntityDataItem {
    EntityDataItem { index, value }
}
fn text(t: &str) -> FormattedText {
    FormattedText::from(t.to_string())
}

/// Пакеты появления по описанию. `eid` — выдаёт номера сущностей.
/// Скин из файла имеет приоритет. Запоминаем PNG игрока для следующего запуска без него.
fn npc_texture(owner: &str, v: &Value) -> Result<Option<(Vec<u8>, bool)>, String> {
    let dir = crate::modules::dir().join(owner);
    if let Some(file) = v["skin_file"].as_str() {
        let path = std::path::Path::new(file);
        if path.components().any(|c| !matches!(c, std::path::Component::Normal(_))) {
            return Err("skin_file: нужен путь внутри папки модуля".into());
        }
        return Ok(std::fs::read(dir.join(path)).ok().map(|png| (png, v["slim"].as_bool().unwrap_or(false))));
    }
    let Some(nick) = v["skin_player"].as_str() else { return Ok(None) };
    if nick.is_empty() || nick.len()>16 || !nick.bytes().all(|b| b.is_ascii_alphanumeric() || b==b'_') {
        return Err("skin_player: неверный ник".into());
    }
    let dir = dir.join("skins");
    let file = dir.join(format!("{}.png",nick.to_ascii_lowercase()));
    let mark = file.with_extension("slim");
    if let Some((png,slim)) = crate::skins::npc_skin(nick) {
        if let Err(e) = std::fs::create_dir_all(dir).and_then(|_| std::fs::write(&file, &png)).and_then(|_| {
            if slim { std::fs::write(&mark,b"1") } else if mark.exists() { std::fs::remove_file(&mark) } else { Ok(()) }
        }) { eprintln!("Не сохранить скин НПС {nick}: {e}"); }
        return Ok(Some((png,slim)));
    }
    Ok(std::fs::read(&file).ok().map(|png| (png,mark.exists())))
}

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
            let model = v.get("model").and_then(Value::as_str).filter(|m| !m.is_empty());
            let texture = npc_texture(owner, v)?;
            if model.is_some() && texture.is_none() {
                // модель рисует загрузчик (honoka:model) — тело игрока невидимо (флаги сущности, индекс 0, 0x20);
                // зона нажатия остаётся, предмет в руке виден
                out.push(ClientboundSetEntityData { id: MinecraftEntityId(id), packed_items: EntityMetadataItems(vec![md(0, EntityDataValue::Byte(0x20))]) }.into_variant());
            }
            // модель Blockbench (как MC189|Model 1.8.9): op 1 есть такая (нет в кэше — клиент попросит), op 3 привязка;
            // модели нет — op 4: клиент забывает прежнюю привязку этого eid
            match model.map(|m| (m, model_of(owner, m))) {
                Some((_, Ok(sha))) => {
                    let mut b = vec![1u8];
                    put_str(&mut b, &sha);
                    extra.push((MODEL.to_string(), b));
                    let mut b = vec![3u8];
                    b.extend_from_slice(&id.to_be_bytes());
                    put_str(&mut b, &sha);
                    b.extend_from_slice(&(f(v, "model_scale").unwrap_or(1.0).clamp(0.05, 16.0) as f32).to_be_bytes());
                    put_str(&mut b, &v.get("model_anim").and_then(Value::as_str).unwrap_or("").chars().take(64).collect::<String>());
                    extra.push((MODEL.to_string(), b));
                }
                Some((m, Err(e))) => println!("[{owner}] НПС {handle}, модель {m}: {e}"),
                None => {
                    let mut b = vec![4u8];
                    b.extend_from_slice(&id.to_be_bytes());
                    extra.push((MODEL.to_string(), b));
                }
            }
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
            if let Some((png, slim)) = texture.filter(|(png,_)| png.len() <= 60000 && png.starts_with(b"\x89PNG")) {
                let mut b = Vec::new();
                b.extend_from_slice(&(name.len() as u16).to_be_bytes());
                b.extend_from_slice(name.as_bytes());
                b.push(slim as u8);
                b.extend_from_slice(&png);
                extra.push(("honoka:skin".to_string(), b));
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
                if let Some(w) = v.pointer(&format!("/wear/{k}")) {
                    if let Some(it) = item(w) {
                        // левая рука 1.8.9 — невидимая стойка-помощник, её вещь без fit (wear_of → OFF)
                        slots.push((s, if k == "off" { it } else { with_fit(it, w) }));
                    }
                }
            }
            if !slots.is_empty() {
                out.push(ClientboundSetEquipment { entity_id: MinecraftEntityId(id), slots: EquipmentSlots { slots } }.into_variant());
            }
        }
        "panel" => {
            // панель рисует loader26 (Codex C7, loader26/PANELS.md): канал honoka:panel, JSON show/hide; картинки — base64
            let mut style = v.get("panel").cloned().filter(Value::is_object).ok_or("у панели нет объекта panel")?;
            // шрифты, картинки строк (<img:>), видео, слои холста — по sha, клиент качает их сам (assets.rs, как panel_json 1.8.9)
            let refs = crate::assets::refs(owner, &style);
            style["assets"] = Value::Object(refs);
            let mut images = serde_json::Map::new();
            // картинки: фон и рисунки слоёв холста (board.pages[*][*].src у слоёв paint/image) — из module/<владелец>/images
            let mut names: Vec<String> = style.pointer("/bg/image").and_then(Value::as_str).map(str::to_string).into_iter().collect();
            for l in style.pointer("/board/pages").and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_array).flatten() {
                if matches!(l["type"].as_str(), Some("paint" | "image")) {
                    if let Some(src) = l["src"].as_str() {
                        names.push(src.to_string());
                    }
                }
            }
            let mut total = 0usize;
            for name in names.iter().filter(|n| !n.is_empty() && !n.contains("..") && n.chars().all(|c| c.is_ascii_alphanumeric() || "_.-".contains(c))) {
                if images.contains_key(name.as_str()) {
                    continue;
                }
                let p = crate::modules::dir().join(owner).join("images").join(name);
                match std::fs::read(&p) {
                    // всё вместе ≤ 480 КиБ в base64: пакет канала не больше 1 МБ, лишнее — в журнал
                    Ok(png) if total + png.len() * 4 / 3 < 480 * 1024 => {
                        total += png.len() * 4 / 3;
                        images.insert(name.clone(), Value::String(b64(&png)));
                    }
                    Ok(_) => println!("[{owner}] панель {handle}: картинки больше 480 КиБ, {name} пропущена"),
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
            // Повтор /npc skin с тем же ником тоже должен взять свежий PNG.
            Some(e) if e.owner == owner && e.spec == spec && v.get("skin_player").is_none() => return h,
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
    let pose = npc.as_ref().map(|_| NpcPose {
        pos: Vec3::new(f(&v, "x").unwrap_or(0.0), f(&v, "y").unwrap_or(0.0), f(&v, "z").unwrap_or(0.0)),
        yaw: f(&v, "yaw").unwrap_or(0.0) as f32,
        pitch: f(&v, "pitch").unwrap_or(0.0).clamp(-90.0, 90.0) as f32,
        look: v.get("look").and_then(Value::as_bool).unwrap_or(true),
        click_anim: v.get("model").and_then(Value::as_str).filter(|m| !m.is_empty()).and(v.get("model_click_anim")).and_then(Value::as_str).unwrap_or("").chars().take(64).collect(),
    });
    st().ents.insert(h, Ent { wid, npc, payloads: extra, owner: owner.into(), spec: spec.into(), eids, spawn, pose, played: None });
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

/// Клик по НПС с model_click_anim: тело honoka:model op 5 PLAY (eid, анимация) всем в мире — не чаще раза в секунду
/// (lobby.rs:976 1.8.9). Подключает game.rs (Interact/Attack).
pub fn click(eid: i32) -> Option<(u32, Vec<u8>)> {
    let mut s = st();
    let e = s.ents.values_mut().find(|e| e.eids.first() == Some(&eid))?;
    let anim = e.pose.as_ref().map(|p| p.click_anim.clone()).filter(|a| !a.is_empty())?;
    let now = std::time::Instant::now();
    if e.played.is_some_and(|t| now.duration_since(t) < CLICK_ANIM_GAP) {
        return None;
    }
    e.played = Some(now);
    let mut b = vec![5u8];
    b.extend_from_slice(&eid.to_be_bytes());
    put_str(&mut b, &anim);
    Some((e.wid, b))
}

/// Взгляд НПС (look, по умолчанию да) на этого игрока, пока он ближе LOOK, иначе — как настроен (lobby.rs:926 1.8.9).
/// seen — что уже послано этому игроку (eid → поворот, наклон); пакеты — только при изменении.
pub fn looks(wid: u32, eye: Vec3, seen: &mut HashMap<i32, (i8, i8)>) -> Vec<ClientboundGamePacket> {
    use azalea_protocol::common::movements::{PositionMoveRotation, RelativeMovements};
    let mut out = Vec::new();
    for e in st().ents.values().filter(|e| e.wid == wid) {
        let (Some(p), Some(&id)) = (&e.pose, e.eids.first()) else { continue };
        if !p.look {
            continue;
        }
        let (dx, dy, dz) = (p.pos.x - eye.x, p.pos.y - eye.y, p.pos.z - eye.z);
        let (yaw, pitch) = if dx * dx + dz * dz < LOOK * LOOK && dy.abs() < LOOK {
            let (lx, ly, lz) = (-dx, -dy, -dz);
            ((lz.atan2(lx).to_degrees() - 90.0) as f32, -(ly.atan2((lx * lx + lz * lz).sqrt()).to_degrees()) as f32)
        } else {
            (p.yaw, p.pitch)
        };
        let q = (crate::game::angle(yaw), crate::game::angle(pitch));
        if seen.get(&id) == Some(&q) {
            continue;
        }
        seen.insert(id, q);
        // поворот и наклон — телепортом на то же место (MoveEntityRot у azalea пишется не в том порядке полей)
        out.push(
            azalea_protocol::packets::game::c_teleport_entity::ClientboundTeleportEntity {
                id: MinecraftEntityId(id),
                change: PositionMoveRotation { pos: p.pos, delta: Vec3::ZERO, look_direction: azalea_entity::LookDirection::new(yaw, pitch) },
                relative: RelativeMovements::default(),
                on_ground: true,
            }
            .into_variant(),
        );
        out.push(azalea_protocol::packets::game::c_rotate_head::ClientboundRotateHead { entity_id: MinecraftEntityId(id), y_head_rot: q.0 }.into_variant());
    }
    out
}

/// Чья сущность с этим номером (для клика): (владелец, handle).
pub fn owner_of(eid: i32) -> Option<(String, u32)> {
    st().ents.iter().find(|(_, e)| e.eids.contains(&eid)).map(|(&h, e)| (e.owner.clone(), h))
}

#[cfg(test)]
mod tests {
    #[test]
    fn sha256_known() {
        let hex = |b: [u8; 32]| b.iter().map(|x| format!("{x:02x}")).collect::<String>();
        assert_eq!(hex(super::sha256(b"")), "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        assert_eq!(hex(super::sha256(b"abc")), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        let long = vec![b'a'; 1000];
        assert_eq!(hex(super::sha256(&long)), "41edece42d63e8d9bf515a9ba6932e1c20cbc9f5a5d134645adb5db1b9737ea3");
    }

    /// Панель-холст: уходят и фон, и рисунки слоёв board; чужие пути — нет. НПС с моделью — тело невидимо, op 4 без модели.
    #[test]
    fn panel_images_and_npc_model() {
        let d = std::env::temp_dir().join(format!("lobby-test-{}", std::process::id()));
        std::fs::create_dir_all(d.join("holo/images")).unwrap();
        std::fs::write(d.join("holo/images/paint_1.png"), b"P1").unwrap();
        std::fs::write(d.join("holo/images/bg.png"), b"BG").unwrap();
        // SAFETY: другие тесты MC26_MODULES не читают
        unsafe { std::env::set_var("MC26_MODULES", &d) };
        let spec = serde_json::json!({"type": "panel", "x": 1, "y": 2, "z": 3, "panel": {"bg": {"image": "bg.png"},
            "board": {"pages": [[{"type": "text"}], [{"type": "paint", "src": "paint_1.png"}, {"type": "paint", "src": "../x.png"}]]}}});
        let mut n = 0;
        let (_, _, extra) = super::build(1, "holo", &spec, &mut || { n += 1; n }).unwrap();
        let j: serde_json::Value = serde_json::from_slice(&extra[0].1).unwrap();
        let imgs = j["images"].as_object().unwrap();
        assert_eq!(imgs.len(), 2);
        assert_eq!(imgs["paint_1.png"], "UDE=");
        let npc = serde_json::json!({"type": "npc", "x": 0, "y": 0, "z": 0, "model": "lika"});
        let (eids, out, extra) = super::build(2, "npc", &npc, &mut || { n += 1; n }).unwrap();
        let inv = out.iter().any(|p| matches!(p, azalea_protocol::packets::game::ClientboundGamePacket::SetEntityData(e)
            if e.id.0 == eids[0] && e.packed_items.0.iter().any(|i| i.index == 0 && matches!(i.value, super::EntityDataValue::Byte(0x20)))));
        assert!(inv, "тело НПС с моделью невидимо");
        let plain = serde_json::json!({"type": "npc", "x": 0, "y": 0, "z": 0});
        let (eids, _, extra2) = super::build(3, "npc", &plain, &mut || { n += 1; n }).unwrap();
        let mut want = vec![4u8];
        want.extend_from_slice(&eids[0].to_be_bytes());
        assert!(extra2.iter().any(|(c, b)| c == super::MODEL && *b == want));
        assert!(!extra.iter().any(|(c, _)| c == super::MODEL)); // перевода моделей нет — модель не шлётся
        let _ = std::fs::remove_dir_all(&d);
    }

    /// Стойка: fit вещи в custom_data «hoka» строкой как NBT 1.8.9 (тест server/src/lobby.rs), у левой руки — нет;
    /// плохой fit (не 7/10 чисел) не шлётся; свой предмет 5000+ сохраняет mc189 рядом с hoka.
    #[test]
    fn stand_fit_in_equipment() {
        let hash = "a".repeat(64);
        let spec = serde_json::json!({"type": "stand", "x": 0, "y": 0, "z": 0, "wear": {
            "hand": {"id": 397, "damage": 3, "head": hash, "fit": [0.5, 0, -1, 0, 90, 0, 2]},
            "off": {"id": 1, "fit": [1, 0, 0, 0, 0, 0, 1]},
            "helmet": {"id": 1, "fit": [0, 0.25, 0, 10, 20, 30, 1.6, -90, 0, 15]},
            "chest": {"id": 299, "fit": [1, 2]}}});
        let mut n = 0;
        let (_, out, _) = super::build(1, "stands", &spec, &mut || { n += 1; n }).unwrap();
        let eq = out.iter().find_map(|p| match p {
            azalea_protocol::packets::game::ClientboundGamePacket::SetEquipment(e) => Some(e.slots.slots.clone()),
            _ => None,
        });
        let Some(eq) = eq else { return }; // таблицы предметов нет (чистая копия) — проверять нечего
        use azalea_inventory::components::EquipmentSlot as S;
        let fit = |s: S| eq.iter().find(|(k, _)| *k == s).and_then(|(_, it)| super::fit_in(it));
        assert_eq!(fit(S::Mainhand).as_deref(), Some("0.5 0 -1 0 90 0 2"));
        assert_eq!(fit(S::Head).as_deref(), Some("0 0.25 0 10 20 30 1.6 -90 0 15"));
        assert_eq!(fit(S::Offhand), None);
        assert_eq!(fit(S::Chest), None);
        // свой предмет: mc189 остаётся
        if let Some(it) = crate::legacy::item(5100, 0, 1) {
            let it = super::with_fit(it, &serde_json::json!({"fit": [0, 0, 0, 0, 0, 0, 3]}));
            let cd = it.as_present().unwrap().component_patch.get::<azalea_registry::item::components::CustomData>().unwrap();
            assert!(cd.0.compound("mc189").is_some());
            assert_eq!(super::fit_in(&it).as_deref(), Some("0 0 0 0 0 0 3"));
            println!("fit своего предмета 5100 проверен");
        }
        println!("fit стойки проверен: рука, голова; левая рука и плохой fit — без hoka");
    }

    #[test]
    fn model_request_answers_once() {
        let sha = "ab".repeat(32);
        super::models().insert(sha.clone(), std::sync::Arc::new(vec![9, 9]));
        let mut q = vec![1u8];
        super::put_str(&mut q, &sha);
        let a = super::model_request(77, &q).unwrap();
        assert_eq!(a[0], 2);
        assert_eq!(a[1] as usize, 64);
        assert_eq!(&a[66..], &[9, 9]);
        assert!(super::model_request(77, &q).is_none()); // повтор сразу — молча
        assert!(super::model_request(77, &[1, 3, b'a', b'b', b'c']).is_none()); // нет такой
    }

    /// Модели НПС лобби SAO (port26-ext/sao-test/module/npc/models) переводятся; MC26_RIG_OUT=<папка> — оснастки
    /// <имя>.rig.json для проверки загрузчика (loader26 ModelCheck.npcs).
    #[test]
    fn lobby_models_convert() {
        let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../port26-ext/sao-test/module/npc/models");
        let Ok(list) = std::fs::read_dir(&dir) else { return };
        let out = std::env::var("MC26_RIG_OUT").ok();
        let mut n = 0;
        for f in list.flatten() {
            let p = f.path();
            if p.extension().is_none_or(|e| e != "bbmodel") {
                continue;
            }
            let r = super::rig::convert(&std::fs::read(&p).unwrap()).unwrap_or_else(|e| panic!("{}: {e}", p.display()));
            assert!(!r["tris"].as_array().unwrap().is_empty(), "{}: нет треугольников", p.display());
            if let Some(o) = &out {
                std::fs::write(format!("{o}/{}.rig.json", p.file_stem().unwrap().to_string_lossy()), r.to_string()).unwrap();
            }
            n += 1;
        }
        assert!(n >= 10, "моделей {n}");
    }

    /// Клик по НПС с model_click_anim: op 5 PLAY eid анимация, повтор раньше секунды — нет; без анимации — нет.
    #[test]
    fn click_plays_once_per_second() {
        let pose = |a: &str| super::NpcPose { pos: super::Vec3::ZERO, yaw: 0.0, pitch: 0.0, look: true, click_anim: a.into() };
        let ent = |eid: i32, a: &str| super::Ent { wid: 3, npc: Some("npc".into()), payloads: vec![], owner: "t".into(), spec: String::new(), eids: vec![eid], spawn: vec![], pose: Some(pose(a)), played: None };
        super::st().ents.insert(9001, ent(-77001, "open"));
        super::st().ents.insert(9002, ent(-77002, ""));
        let (w, b) = super::click(-77001).unwrap();
        assert_eq!(w, 3);
        assert_eq!(&b[..5], &[5, 0xFF, 0xFE, 0xD3, 0x37]);
        assert_eq!(&b[5..], b"\x04open");
        assert!(super::click(-77001).is_none());
        assert!(super::click(-77002).is_none());
        // взгляд: игрок рядом к востоку (+x) — поворот −90°, второй раз без изменений — пакетов нет
        let mut seen = std::collections::HashMap::new();
        assert_eq!(super::looks(3, super::Vec3::new(3.0, 0.0, 0.0), &mut seen).len(), 4);
        assert_eq!(seen[&-77001].0, crate::game::angle(-90.0));
        assert!(super::looks(3, super::Vec3::new(3.0, 0.0, 0.0), &mut seen).is_empty());
        super::st().ents.retain(|h, _| *h < 9001);
    }
}
