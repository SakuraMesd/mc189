//! Игра: вход в мир, чанки вокруг игрока, ходьба, чат, пинг. Этап 0 — плоский мир (как плоский мир SAO).

use std::{
    collections::HashMap,
    sync::{
        Arc, Mutex,
        atomic::{AtomicI32, Ordering},
    },
    time::Duration,
};

use azalea_core::{
    game_type::{GameMode, OptionalGameType},
    heightmap_kind::HeightmapKind,
    position::{BlockPos, GlobalPos, Vec3},
};
use azalea_protocol::{
    common::movements::{PositionMoveRotation, RelativeMovements},
    connect::Connection,
    packets::game::{
        ClientboundGamePacket, ServerboundGamePacket,
        c_chunk_batch_finished::ClientboundChunkBatchFinished,
        c_chunk_batch_start::ClientboundChunkBatchStart,
        c_game_event::{ClientboundGameEvent, EventType},
        c_keep_alive::ClientboundKeepAlive,
        c_level_chunk_with_light::{ClientboundLevelChunkPacketData, ClientboundLevelChunkWithLight},
        c_light_update::ClientboundLightUpdatePacketData,
        c_login::ClientboundLogin,
        c_player_position::ClientboundPlayerPosition,
        c_set_chunk_cache_center::ClientboundSetChunkCacheCenter,
        c_set_default_spawn_position::ClientboundSetDefaultSpawnPosition,
        c_system_chat::ClientboundSystemChat,
        c_set_action_bar_text::ClientboundSetActionBarText,
        c_set_subtitle_text::ClientboundSetSubtitleText,
        c_set_title_text::ClientboundSetTitleText,
        c_set_titles_animation::ClientboundSetTitlesAnimation,
        c_add_entity::ClientboundAddEntity,
        c_block_changed_ack::ClientboundBlockChangedAck,
        c_block_update::ClientboundBlockUpdate,
        c_player_info_remove::ClientboundPlayerInfoRemove,
        c_player_info_update::ClientboundPlayerInfoUpdate,
        c_remove_entities::ClientboundRemoveEntities,
        c_rotate_head::ClientboundRotateHead,
        c_teleport_entity::ClientboundTeleportEntity,
    },
    common::player_spawn_info::CommonPlayerSpawnInfo,
};
use tokio::sync::broadcast;
use uuid::Uuid;

/// Пакет игры в общий вариант и в соединение: `send!(wr, Пакет { … }).await?`.
macro_rules! send {
    ($wr:expr, $p:expr $(,)?) => {
        $wr.write(crate::registries::ctx(), azalea_protocol::packets::Packet::<ClientboundGamePacket>::into_variant($p))
    };
}

use crate::{
    chunk::{self, Column},
    login::Err,
    registries,
};

/// Блоки плоского мира (номера состояний 26.4.1 из отчёта Mojang blocks.json).
const BEDROCK: chunk::State = 88;
const DIRT: chunk::State = 10;
const GRASS: chunk::State = 9;
/// Дальность, которую шлём сразу (чанков от игрока).
const VIEW: i32 = 8;
/// Точка появления — как у SAO (server/src/world.rs SPAWN): на траве y = 3.
const SPAWN: (f64, f64, f64) = (0.5, 4.0, 0.5);

/// Общее для всех игроков: кто онлайн, рассылка чата, чанки.
pub struct World {
    online: AtomicI32,
    next_entity: AtomicI32,
    chat: broadcast::Sender<String>,
    /// уровни (миры): 0 — главный (`MC26_WORLD`, плоский мир SAO под кубами), 12…47 — карты «Хамелеона»
    /// (`<MC26_WORLD>_map<N>`, пустота под кубами), как WorldKind::Map у сервера 1.8.9
    levels: Mutex<HashMap<u32, Arc<Level>>>,
    base_dir: std::path::PathBuf,
    /// точка появления: `spawn.json` в папке мира (как у SAO) или (0.5, 4, 0.5)
    pub spawn: (f64, f64, f64, f32),
    /// точка появления от модуля режима (консольная sethub — лобби «Хамелеона»); None — spawn
    hub: Mutex<Option<(f64, f64, f64, f32)>>,
    /// имя состояния → номер (кэш справочника; неизвестные — в `unknown`)
    ids: Mutex<HashMap<String, chunk::State>>,
    unknown: Mutex<HashMap<String, u64>>,
    /// кто в мире: номер сущности → ник, uuid, где стоит (видят друг друга)
    players: Mutex<HashMap<i32, Seen>>,
    events: broadcast::Sender<Event>,
    /// очередь пакетов каждому игроку (модули, сервер — не из его соединения)
    outbox: Mutex<HashMap<i32, tokio::sync::mpsc::UnboundedSender<Out>>>,
    /// права и группы (server/src/perms.rs без изменений: perms.json, операторы, роли от модуля ролей)
    pub perms: Mutex<crate::perms::Perms>,
    /// инвентари игроков для модулей (inv.rs)
    pub invs: crate::inv::Invs,
    /// вещи на земле (ground.rs)
    pub ground: crate::ground::Grounds,
    /// ники, скрытые модулем (set_nametag — маскировка «Хамелеона»)
    tag_hidden: Mutex<std::collections::HashSet<String>>,
    /// запреты зоны, где стоит игрок (модуль регионов, zone_set): игрок → zone::* биты
    pub zones: Mutex<HashMap<i32, u64>>,
}

/// Один мир: кубы с диска, готовые колонки и свет.
pub struct Level {
    store: Mutex<crate::world::Store>,
    columns: Mutex<HashMap<(i32, i32), Arc<Column>>>,
    /// посчитанный свет колонок (сбрасывается правкой блоков рядом)
    lights: Mutex<HashMap<(i32, i32), Arc<crate::light::Light>>>,
    /// под кубами — плоский мир SAO (иначе пустота)
    flat: bool,
}

/// Первый мир карт и сколько их (server/src/world.rs: WorldKind::Map 12…47).
pub const MAP_FIRST: u32 = 12;
pub const MAPS: u32 = 36;

/// Имя измерения у клиента: смена имени при переходе — клиент сбрасывает мир.
pub fn dim_name(wid: u32) -> String {
    if wid == 0 { "minecraft:overworld".into() } else { format!("honoka:w{wid}") }
}

/// Что другие знают об игроке.
#[derive(Clone, Debug)]
pub struct Seen {
    /// в каком мире
    pub wid: u32,
    pub name: String,
    pub uuid: Uuid,
    pub pos: Vec3,
    pub yaw: f32,
    pub pitch: f32,
}

/// Что отправить игроку из-вне его соединения.
#[derive(Clone, Debug)]
pub enum Out {
    System(String),
    ActionBar(String),
    /// заголовок, подзаголовок, сколько тиков висит
    Title(String, String, i32),
    /// свой канал (MC189|X у модулей 1.8.9 → honoka:x) и данные
    Payload(String, Vec<u8>),
    /// готовые пакеты (сущности лобби)
    Packets(Vec<ClientboundGamePacket>),
    /// перенести игрока в точку (x, y, z) его мира
    Teleport(f64, f64, f64),
    /// в другой мир: номер, точка
    MoveWorld(u32, f64, f64, f64),
    /// режим игры 0–3
    GameMode(u8),
    /// выкинуть с сервера с причиной
    Kick(String),
    /// урон (модуль), лечение (0 — всё), бессмертие
    Damage(f32, String),
    Heal(f32),
    Immortal(bool),
    /// эффекты зоны (полёт, скорость, время, дождь, эффекты, возрождение)
    Zone(crate::zone::Fx),
    /// пакеты, собранные вручную (номер + тело): то, что azalea пишет неполно (порядок в Tab)
    Raw(Vec<Vec<u8>>),
    /// команда от имени игрока (run_command модуля, клик в меню режимов) — как набранная им: ядро, потом модули
    Command(String),
}

/// События между соединениями игроков.
#[derive(Clone, Debug)]
pub enum Event {
    Join(i32, Seen),
    /// блок изменился: мир, позиция и номер состояния
    Block(u32, (i32, i32, i32), u32),
    /// много блоков сразу (редактор): мир и колонки — переслать их целиком тем, у кого они видны
    Chunks(u32, Vec<(i32, i32)>),
    /// игрок сдвинулся: номер, мир, где, поворот, на земле
    Move(i32, u32, Vec3, f32, f32, bool),
    Leave(i32, Uuid),
}

pub fn angle(deg: f32) -> i8 {
    ((deg / 360.0 * 256.0).round() as i32 & 0xff) as u8 as i8
}

impl World {
    pub fn new() -> Self {
        let dir = std::path::PathBuf::from(std::env::var("MC26_WORLD").unwrap_or_else(|_| "world26".into()));
        let spawn = std::fs::read_to_string(dir.join("spawn.json"))
            .ok()
            .and_then(|t| serde_json::from_str::<serde_json::Value>(&t).ok())
            .and_then(|j| Some((j["x"].as_f64()?, j["y"].as_f64()?, j["z"].as_f64()?, j["yaw"].as_f64().unwrap_or(0.0) as f32)))
            .unwrap_or((SPAWN.0, SPAWN.1, SPAWN.2, 0.0));
        World {
            online: AtomicI32::new(0),
            next_entity: AtomicI32::new(1),
            chat: broadcast::channel(256).0,
            levels: Mutex::new(HashMap::new()),
            base_dir: dir.clone(),
            spawn,
            hub: Mutex::new(None),
            ids: Mutex::new(HashMap::new()),
            unknown: Mutex::new(HashMap::new()),
            players: Mutex::new(HashMap::new()),
            events: broadcast::channel(1024).0,
            outbox: Mutex::new(HashMap::new()),
            invs: Default::default(),
            ground: Default::default(),
            zones: Mutex::new(HashMap::new()),
            tag_hidden: Mutex::new(Default::default()),
            perms: Mutex::new(crate::perms::Perms::load()),
        }
    }

    /// Номер состояния по имени; блок, которого нет в этой версии/у клиента (наши `honoka:` до C3), — пока камень.
    fn state(&self, name: &str) -> chunk::State {
        if let Some(&id) = self.ids.lock().unwrap().get(name) {
            return id;
        }
        let id = crate::blocks::get().id(name).unwrap_or_else(|| {
            *self.unknown.lock().unwrap().entry(name.to_string()).or_default() += 1;
            crate::blocks::get().id("minecraft:stone").unwrap_or(1)
        });
        self.ids.lock().unwrap().insert(name.to_string(), id);
        id
    }
    /// Уровень по номеру (создаётся при первом обращении); None — такого мира нет.
    /// Папка мира wid (главный — MC26_WORLD, карты — `<MC26_WORLD>_map<N>`).
    pub fn level_dir(&self, wid: u32) -> Option<std::path::PathBuf> {
        Some(match wid {
            0 => self.base_dir.clone(),
            w if (MAP_FIRST..MAP_FIRST + MAPS).contains(&w) => {
                let mut d = self.base_dir.clone().into_os_string();
                d.push(format!("_map{}", w - MAP_FIRST + 1));
                d.into()
            }
            _ => return None,
        })
    }
    pub fn level(&self, wid: u32) -> Option<Arc<Level>> {
        let dir = self.level_dir(wid)?;
        Some(
            self.levels
                .lock()
                .unwrap()
                .entry(wid)
                .or_insert_with(|| {
                    Arc::new(Level {
                        store: Mutex::new(crate::world::Store::load(&dir)),
                        columns: Mutex::new(HashMap::new()),
                        lights: Mutex::new(HashMap::new()),
                        flat: wid == 0,
                    })
                })
                .clone(),
        )
    }
    pub fn online(&self) -> i32 {
        self.online.load(Ordering::Relaxed)
    }
    /// Колонка мира: пока — плоский мир SAO точь-в-точь (docs/SAO-MODE.md §2: y=0 коренная порода, 1–2 земля, 3 трава,
    /// ниже 0 — воздух), потом — перенесённые кубы мира поверх него.
    pub fn column(&self, wid: u32, cx: i32, cz: i32) -> Arc<Column> {
        let Some(lv) = self.level(wid) else { return Arc::new(Column::empty()) };
        let flat = lv.flat;
        lv.columns
            .lock()
            .unwrap()
            .entry((cx, cz))
            .or_insert_with(|| {
                let mut c = Column::empty();
                for z in 0..16 {
                    for x in 0..16 {
                        if !flat {
                            continue;
                        }
                        c.set(x, 0, z, BEDROCK);
                        c.set(x, 1, z, DIRT);
                        c.set(x, 2, z, DIRT);
                        c.set(x, 3, z, GRASS);
                    }
                }
                // изменённые кубы заменяют сгенерированные целиком (как в server/src/world.rs)
                let store = lv.store.lock().unwrap();
                for cy in crate::world::CY_MIN..=crate::world::CY_MAX {
                    let Some(cube) = store.cubes.get(&(cx, cy, cz)) else { continue };
                    let ids: Vec<chunk::State> = cube.palette.iter().map(|n| self.state(n)).collect();
                    for (i, &p) in cube.idx.iter().enumerate() {
                        let (x, z, y) = (i & 15, (i >> 4) & 15, (i >> 8) as i32);
                        c.set(x, cy * 16 + y, z, ids[p as usize]);
                    }
                }
                Arc::new(c)
            })
            .clone()
    }
}

impl World {
    /// Очередь игрока — отправить позже из своей задачи (bridge::go после проверки цели).
    pub fn sender(&self, p: i32) -> Option<tokio::sync::mpsc::UnboundedSender<Out>> {
        self.outbox.lock().unwrap().get(&p).cloned()
    }
    pub fn send_to(&self, p: i32, o: Out) -> bool {
        self.outbox.lock().unwrap().get(&p).is_some_and(|tx| tx.send(o).is_ok())
    }
    /// Предметы (номера 1.8.9) на землю в мире wid — всем игрокам мира.
    pub fn drop_items(&self, wid: u32, pos: Vec3, items: Vec<(i16, u8, i16)>) {
        for it in items {
            let e = self.new_entity_id();
            if let Some(pk) = self.ground.spawn(e, wid, pos, it) {
                self.to_world(wid, pk);
            }
        }
    }
    pub fn new_entity_id(&self) -> i32 {
        self.next_entity.fetch_add(1, Ordering::Relaxed)
    }
    pub fn to_all(&self, packets: Vec<ClientboundGamePacket>) {
        for tx in self.outbox.lock().unwrap().values() {
            let _ = tx.send(Out::Packets(packets.clone()));
        }
    }
    /// Пакеты — игрокам одного мира.
    pub fn to_world(&self, wid: u32, packets: Vec<ClientboundGamePacket>) {
        let here: Vec<i32> = self.players.lock().unwrap().iter().filter(|(_, s)| s.wid == wid).map(|(k, _)| *k).collect();
        for p in here {
            self.send_to(p, Out::Packets(packets.clone()));
        }
    }
    pub fn payload_world(&self, wid: u32, ch: &str, data: &[u8]) {
        let here: Vec<i32> = self.players.lock().unwrap().iter().filter(|(_, s)| s.wid == wid).map(|(k, _)| *k).collect();
        for p in here {
            self.send_to(p, Out::Payload(ch.to_string(), data.to_vec()));
        }
    }
    pub fn payload_all(&self, ch: &str, data: &[u8]) {
        for tx in self.outbox.lock().unwrap().values() {
            let _ = tx.send(Out::Payload(ch.to_string(), data.to_vec()));
        }
    }
    pub fn broadcast(&self, m: &str) {
        let _ = self.chat.send(m.to_string());
    }
    pub fn seen(&self, p: i32) -> Option<Seen> {
        self.players.lock().unwrap().get(&p).cloned()
    }
    pub fn player_ids(&self) -> Vec<i32> {
        let mut v: Vec<i32> = self.players.lock().unwrap().keys().copied().collect();
        v.sort();
        v
    }
    pub fn find(&self, name: &str) -> Option<i32> {
        self.players.lock().unwrap().iter().find(|(_, s)| s.name.eq_ignore_ascii_case(name)).map(|(&k, _)| k)
    }
    /// Точка появления сейчас: sethub модуля режима или spawn.json.
    pub fn spawn_point(&self) -> (f64, f64, f64, f32) {
        self.hub.lock().unwrap().unwrap_or(self.spawn)
    }
    /// sethub (консоль): новая точка появления до перезапуска (модуль режима ставит её сам при включении).
    pub fn set_hub(&self, x: f64, y: f64, z: f64) {
        *self.hub.lock().unwrap() = Some((x, y, z, self.spawn.3));
    }
    pub fn has_perm(&self, p: i32, perm: &str) -> bool {
        // консоль модулей (−1) — все права, как CONSOLE у 1.8.9
        if p < 0 {
            return true;
        }
        let Some(name) = self.seen(p).map(|s| s.name) else { return false };
        self.perms.lock().unwrap().has(&name, perm)
    }
    /// Вид игрока от модуля ролей: строка в Tab, место в списке, приставка/окончание над головой (команда на игрока).
    pub fn style_packets(&self, name: &str, uuid: Uuid) -> Vec<ClientboundGamePacket> {
        use azalea_protocol::packets::Packet;
        use azalea_protocol::packets::game::{
            c_player_info_update::{ActionEnumSet, PlayerInfoEntry},
            c_set_player_team::{ClientboundSetPlayerTeam, CollisionRule, Method, NameTagVisibility, Parameters},
        };
        let st = self.perms.lock().unwrap().style(name);
        let h = name.to_lowercase().bytes().fold(0x811C_9DC5u32, |h, b| (h ^ b as u32).wrapping_mul(0x0100_0193));
        let team = format!("r{h:08x}");
        let params = Parameters {
            display_name: team.clone().into(),
            player_prefix: st.pre.clone().into(),
            player_suffix: st.suf.clone().into(),
            nametag_visibility: if self.tag_hidden.lock().unwrap().contains(name) { NameTagVisibility::Never } else { NameTagVisibility::Always },
            collision_rule: CollisionRule::Always,
            color: None,
            options: 1,
        };
        vec![
            // команда могла остаться от прошлого входа — сперва убрать, потом создать
            ClientboundSetPlayerTeam { name: team.clone(), method: Method::Remove }.into_variant(),
            ClientboundSetPlayerTeam { name: team, method: Method::Add((params, vec![name.to_string()])) }.into_variant(),
            ClientboundPlayerInfoUpdate {
                actions: ActionEnumSet {
                    add_player: false,
                    initialize_chat: false,
                    update_game_mode: false,
                    update_listed: false,
                    update_latency: false,
                    update_display_name: true,
                    // azalea (d8efbb8) при ЗАПИСИ этого пакета не пишет list_order/hat — порядок отдельным сырым пакетом (order_raw)
                    update_list_order: false,
                    update_hat: false,
                },
                entries: vec![PlayerInfoEntry {
                    profile: azalea_auth::game_profile::GameProfile::new(uuid, name.to_string()),
                    display_name: (!st.tab.is_empty()).then(|| Box::new(st.tab.clone().into())),
                    list_order: -(st.order as i32),
                    ..Default::default()
                }],
            }
            .into_variant(),
        ]
    }
    /// Порядок в Tab (роль: чем «старше», тем выше): PlayerInfoUpdate только с действием update_list_order, собранный
    /// вручную — azalea это поле не пишет. Тело: EnumSet действий (1 байт, бит 6), VarInt число, uuid, VarInt порядок.
    pub fn order_raw(&self, name: &str, uuid: Uuid) -> Vec<u8> {
        let order = self.perms.lock().unwrap().style(name).order as i32;
        list_order_packet(uuid, order)
    }
    pub fn to_all_raw(&self, raw: Vec<Vec<u8>>) {
        for tx in self.outbox.lock().unwrap().values() {
            let _ = tx.send(Out::Raw(raw.clone()));
        }
    }
    pub fn set_tag_hidden(&self, name: &str, hidden: bool) {
        let changed = {
            let mut h = self.tag_hidden.lock().unwrap();
            if hidden { h.insert(name.to_string()) } else { h.remove(name) }
        };
        if changed {
            if let Some(u) = self.players.lock().unwrap().values().find(|s| s.name == name).map(|s| s.uuid) {
                self.to_all(self.style_packets(name, u));
            }
        }
    }
    /// Всем — вид всех игроков (роли поменялись).
    pub fn restyle(&self) {
        let ps: Vec<(String, Uuid)> = self.players.lock().unwrap().values().map(|s| (s.name.clone(), s.uuid)).collect();
        let packets: Vec<ClientboundGamePacket> = ps.iter().flat_map(|(n, u)| self.style_packets(n, *u)).collect();
        self.to_all(packets);
        self.to_all_raw(ps.iter().map(|(n, u)| self.order_raw(n, *u)).collect());
    }
    /// Строка чата по шаблону роли ({msg}); пусто — «<ник> сообщение».
    pub fn chat_line(&self, name: &str, msg: &str) -> String {
        let st = self.perms.lock().unwrap().style(name);
        if st.chat.is_empty() { format!("<{name}> {msg}") } else { st.chat.replace("{msg}", msg).replace("{name}", name) }
    }
    /// Вход/выход по шаблону роли: None — молча («-»).
    pub fn join_line(&self, name: &str, join: bool) -> Option<String> {
        let st = self.perms.lock().unwrap().style(name);
        let t = if join { st.join } else { st.quit };
        match t.as_str() {
            "-" => None,
            "" => Some(format!("§e{name} {}", if join { "зашёл" } else { "вышел" })),
            t => Some(t.replace("{name}", name)),
        }
    }
    pub fn roles_set(&self, who: &str, json: &str) -> bool {
        let v = if json.is_empty() {
            None
        } else {
            match serde_json::from_str::<serde_json::Value>(json) {
                Ok(v) => Some(v),
                Err(e) => {
                    println!("[{who}] roles_set: {e}");
                    return false;
                }
            }
        };
        self.perms.lock().unwrap().set_roles(v.as_ref());
        self.restyle();
        true
    }
    pub fn roles_info(&self) -> String {
        self.perms.lock().unwrap().info().to_string()
    }

    /// Имя блока в точке (кубы мира, вне них — плоский мир SAO).
    pub fn name_at(&self, wid: u32, p: (i32, i32, i32)) -> String {
        let Some(lv) = self.level(wid) else { return "minecraft:air".into() };
        let s = lv.store.lock().unwrap();
        match s.cubes.get(&(p.0 >> 4, p.1 >> 4, p.2 >> 4)) {
            Some(c) => c.palette[c.idx[((p.1 & 15) << 8 | (p.2 & 15) << 4 | (p.0 & 15)) as usize] as usize].clone(),
            None if lv.flat => crate::neighbors::sao_flat(p).to_string(),
            None => "minecraft:air".into(),
        }
    }

    /// Поставить блок: куб (созданный из генератора, если его не было) → диск → кэши колонок и света → всем игрокам.
    pub fn set_block(&self, wid: u32, p: (i32, i32, i32), name: &str) -> Option<u32> {
        let lv = self.level(wid)?;
        if !(chunk::MIN_Y..chunk::MIN_Y + chunk::HEIGHT).contains(&p.1) {
            return None;
        }
        let id = crate::blocks::get().id(name)?;
        let k = (p.0 >> 4, p.1 >> 4, p.2 >> 4);
        {
            let mut s = lv.store.lock().unwrap();
            let flat = lv.flat;
            let c = s.cubes.entry(k).or_insert_with(|| {
                let mut palette: Vec<String> = Vec::new();
                let mut idx = Vec::with_capacity(4096);
                for i in 0..4096 {
                    let q = (k.0 * 16 + (i & 15), k.1 * 16 + (i >> 8), k.2 * 16 + ((i >> 4) & 15));
                    let n = if flat { crate::neighbors::sao_flat(q) } else { "minecraft:air" };
                    let pi = palette.iter().position(|x| x == n).unwrap_or_else(|| {
                        palette.push(n.into());
                        palette.len() - 1
                    });
                    idx.push(pi as u16);
                }
                crate::world::Cube { palette, idx }
            });
            let pi = c.palette.iter().position(|x| x == name).unwrap_or_else(|| {
                c.palette.push(name.into());
                c.palette.len() - 1
            });
            c.idx[((p.1 & 15) << 8 | (p.2 & 15) << 4 | (p.0 & 15)) as usize] = pi as u16;
            let bytes = c.encode();
            let _ = std::fs::create_dir_all(&s.dir);
            let path = s.dir.join(format!("c.{}.{}.{}.bin", k.0, k.1, k.2));
            let tmp = path.with_extension("tmp");
            if std::fs::write(&tmp, bytes).is_ok() {
                let _ = std::fs::rename(&tmp, &path);
            }
        }
        lv.columns.lock().unwrap().remove(&(k.0, k.2));
        let mut l = lv.lights.lock().unwrap();
        for dz in -1..=1 {
            for dx in -1..=1 {
                l.remove(&(k.0 + dx, k.2 + dz));
            }
        }
        drop(l);
        let _ = self.events.send(Event::Block(wid, p, id));
        Some(id)
    }

    /// Много блоков разом (редактор): каждый куб пишется на диск один раз, игрокам — колонки целиком (если правок
    /// много) или по блоку. Вернёт прежние имена тех, что действительно поменялись. Незнакомое имя — пропуск.
    pub fn set_many(&self, wid: u32, cells: Vec<(i32, i32, i32, String)>) -> Vec<(i32, i32, i32, String)> {
        let Some(lv) = self.level(wid) else { return Vec::new() };
        let mut old = Vec::with_capacity(cells.len());
        let mut changed: Vec<((i32, i32, i32), u32)> = Vec::new();
        let mut cubes: std::collections::HashSet<(i32, i32, i32)> = Default::default();
        {
            let mut s = lv.store.lock().unwrap();
            let flat = lv.flat;
            for (x, y, z, name) in cells {
                if !(chunk::MIN_Y..chunk::MIN_Y + chunk::HEIGHT).contains(&y) {
                    continue;
                }
                let Some(id) = crate::blocks::get().id(&name) else { continue };
                let k = (x >> 4, y >> 4, z >> 4);
                let c = s.cubes.entry(k).or_insert_with(|| {
                    let mut palette: Vec<String> = Vec::new();
                    let mut idx = Vec::with_capacity(4096);
                    for i in 0..4096 {
                        let q = (k.0 * 16 + (i & 15), k.1 * 16 + (i >> 8), k.2 * 16 + ((i >> 4) & 15));
                        let n = if flat { crate::neighbors::sao_flat(q) } else { "minecraft:air" };
                        let pi = palette.iter().position(|x| x == n).unwrap_or_else(|| {
                            palette.push(n.into());
                            palette.len() - 1
                        });
                        idx.push(pi as u16);
                    }
                    crate::world::Cube { palette, idx }
                });
                let at = ((y & 15) << 8 | (z & 15) << 4 | (x & 15)) as usize;
                let was = c.palette[c.idx[at] as usize].clone();
                if was == name {
                    continue;
                }
                let pi = c.palette.iter().position(|x| *x == name).unwrap_or_else(|| {
                    c.palette.push(name.clone());
                    c.palette.len() - 1
                });
                c.idx[at] = pi as u16;
                cubes.insert(k);
                changed.push(((x, y, z), id));
                old.push((x, y, z, was));
            }
            let _ = std::fs::create_dir_all(&s.dir);
            for k in &cubes {
                if let Some(c) = s.cubes.get(k) {
                    let path = s.dir.join(format!("c.{}.{}.{}.bin", k.0, k.1, k.2));
                    let tmp = path.with_extension("tmp");
                    if std::fs::write(&tmp, c.encode()).is_ok() {
                        let _ = std::fs::rename(&tmp, &path);
                    }
                }
            }
        }
        let cols: std::collections::HashSet<(i32, i32)> = cubes.iter().map(|k| (k.0, k.2)).collect();
        {
            let mut c = lv.columns.lock().unwrap();
            let mut l = lv.lights.lock().unwrap();
            for &(cx, cz) in &cols {
                c.remove(&(cx, cz));
                for dz in -1..=1 {
                    for dx in -1..=1 {
                        l.remove(&(cx + dx, cz + dz));
                    }
                }
            }
        }
        if changed.len() <= 256 {
            for (p, id) in changed {
                let _ = self.events.send(Event::Block(wid, p, id));
            }
        } else {
            let _ = self.events.send(Event::Chunks(wid, cols.into_iter().collect()));
        }
        old
    }

    /// Заранее посчитать колонки и свет вокруг точки появления (в фоне при запуске) — первый вход без ожидания.
    pub fn warm(&self) {
        let (sx, sz) = (self.spawn.0.floor() as i32 >> 4, self.spawn.2.floor() as i32 >> 4);
        let t = std::time::Instant::now();
        for dz in -VIEW..=VIEW {
            for dx in -VIEW..=VIEW {
                let _ = chunk_packet(self, 0, sx + dx, sz + dz, 0);
            }
        }
        println!("прогрев: {} чанков вокруг точки появления за {} мс", (2 * VIEW + 1).pow(2), t.elapsed().as_millis());
    }
}

fn chunk_packet(world: &World, wid: u32, cx: i32, cz: i32, biome: u32) -> ClientboundLevelChunkWithLight {
    let col = world.column(wid, cx, cz);
    let lv = world.level(wid);
    let lights = lv.as_ref().map(|l| &l.lights);
    let heights = chunk::pack_heights(&col.heights());
    // свет — по-настоящему, по колонкам 3×3 вокруг (light.rs, данные света у самой игры)
    let cached = lights.and_then(|l| l.lock().unwrap().get(&(cx, cz)).cloned());
    let light = cached.unwrap_or_else(|| {
        let near: Vec<Arc<Column>> = (-1..=1).flat_map(|dz| (-1..=1).map(move |dx| (dx, dz))).map(|(dx, dz)| world.column(wid, cx + dx, cz + dz)).collect();
        let cols: [&Column; 9] = std::array::from_fn(|i| near[i].as_ref());
        let l = Arc::new(crate::light::compute(&cols, crate::light::props()));
        if let Some(lights) = lights {
            lights.lock().unwrap().insert((cx, cz), l.clone());
        }
        l
    });
    let n = chunk::SECTIONS + 2;
    let pack = |v: &[u8]| {
        let (mut mask, mut empty, mut arrays) = (azalea_core::bitset::JavaBitSet::new(n), azalea_core::bitset::JavaBitSet::new(n), Vec::new());
        for i in 0..n {
            let sec = &v[i * 4096..(i + 1) * 4096];
            if sec.iter().all(|&x| x == 0) {
                empty.set(i);
            } else {
                mask.set(i);
                arrays.push(crate::light::nibbles(sec));
            }
        }
        (mask, empty, arrays)
    };
    let (sky_mask, sky_empty, sky_arr) = pack(&light.sky);
    let (blk_mask, blk_empty, blk_arr) = pack(&light.block);
    ClientboundLevelChunkWithLight {
        x: cx,
        z: cz,
        chunk_data: ClientboundLevelChunkPacketData {
            heightmaps: vec![
                (HeightmapKind::WorldSurface, heights.clone().into_boxed_slice()),
                (HeightmapKind::MotionBlocking, heights.into_boxed_slice()),
            ],
            buffer: Arc::new(col.sections(biome).into_boxed_slice()),
            block_entities: {
                if let Some(d) = world.level_dir(wid) {
                    crate::skulls::load(wid, d);
                }
                crate::skulls::in_chunk(wid, cx, cz)
            },
        },
        light_data: ClientboundLightUpdatePacketData {
            sky_y_mask: sky_mask.into(),
            block_y_mask: blk_mask.into(),
            empty_sky_y_mask: sky_empty.into(),
            empty_block_y_mask: blk_empty.into(),
            sky_updates: Arc::new(sky_arr.into_boxed_slice()),
            block_updates: Arc::new(blk_arr.into_boxed_slice()),
        },
    }
}

/// Канал модуля 1.8.9 `MC189|Transfer` ↔ канал 26.x `honoka:transfer` (имена каналов в 26 — только `пространство:путь`).
pub fn modern_channel(ch: &str) -> String {
    match ch.split_once('|') {
        Some((ns, path)) => format!("{}:{}", ns.to_ascii_lowercase().replace("mc189", "honoka"), path.to_ascii_lowercase()),
        None if ch.contains(':') => ch.to_string(),
        None => format!("honoka:{}", ch.to_ascii_lowercase()),
    }
}
/// Все каналы MC189|<Имя> сервера, модулей и загрузчика 1.8.9 (собраны из кода): обратный перевод возвращает ТОЧНОЕ имя
/// (ModesC, UiC, CanvasC… — с заглавными внутри; иначе модули не узнают свои ответы — нашёл Codex, C9).
const LEGACY_CHANNELS: &[&str] = &["Ack", "Arena", "Asset", "AssetC", "Auth", "Bodies", "Canvas", "CanvasC", "Caps", "Col", "Dual", "Ed", "EditSel", "Go", "Gun", "GunFx", "HandC", "HandEd", "Hands", "HeadL", "HeadQ", "Hello", "Hi", "HoBuild", "HoHello", "HoReset", "Holo", "HoloEd", "Items", "ItemsHave", "ItemsP", "Model", "ModelC", "Modes", "ModesC", "ModesOpen", "Mods", "ModsC", "NpcBox", "NpcEd", "OffHand", "OffP", "Paint", "PaintC", "Planet", "PlanetC", "Pose", "PoseC", "Regions", "Rocks", "Roles", "Round", "Scale", "Sec", "Shift", "Ship", "ShipC", "Skin", "StandEd", "Switch", "SwitchNo", "Toast", "Tp", "TpSoon", "Transfer", "Ui", "UiC", "Unl", "Win", "World", "Zone"];

pub fn legacy_channel(id: &str) -> String {
    match id.strip_prefix("honoka:") {
        Some(p) => match LEGACY_CHANNELS.iter().find(|n| n.eq_ignore_ascii_case(p)) {
            Some(n) => format!("MC189|{n}"),
            None => {
                let mut c = p.chars();
                format!("MC189|{}", c.next().map(|f| f.to_ascii_uppercase().to_string() + c.as_str()).unwrap_or_default())
            }
        },
        None => id.to_string(),
    }
}

#[cfg(test)]
mod channel_tests {
    #[test]
    fn channels_both_ways() {
        for n in ["ModesC", "UiC", "CanvasC", "PoseC", "PaintC", "NpcBox", "Transfer"] {
            let m = super::modern_channel(&format!("MC189|{n}"));
            assert_eq!(m, format!("honoka:{}", n.to_ascii_lowercase()));
            assert_eq!(super::legacy_channel(&m), format!("MC189|{n}"));
        }
    }
}

fn block_update(p: (i32, i32, i32), id: u32) -> ClientboundBlockUpdate {
    ClientboundBlockUpdate { pos: BlockPos::new(p.0, p.1, p.2), block_state: azalea_block::BlockState::try_from(id).unwrap_or_default() }
}

/// Здоровье игроку.
fn health_packet(h: f32) -> azalea_protocol::packets::game::c_set_health::ClientboundSetHealth {
    azalea_protocol::packets::game::c_set_health::ClientboundSetHealth { health: h, food: 20, saturation: 5.0 }
}

/// Строка списка игроков: добавить, режим, показывать в Tab.
fn info_add<'a>(ps: impl Iterator<Item = &'a Seen>) -> ClientboundPlayerInfoUpdate {
    use azalea_protocol::packets::game::c_player_info_update::{ActionEnumSet, PlayerInfoEntry};
    ClientboundPlayerInfoUpdate {
        actions: ActionEnumSet {
            add_player: true,
            initialize_chat: false,
            update_game_mode: true,
            update_listed: true,
            update_latency: false,
            update_display_name: false,
            update_list_order: false,
            update_hat: false,
        },
        entries: ps
            .map(|s| PlayerInfoEntry {
                profile: azalea_auth::game_profile::GameProfile::new(s.uuid, s.name.clone()),
                game_mode: GameMode::Creative,
                listed: true,
                ..Default::default()
            })
            .collect(),
    }
}

/// Фигура другого игрока.
fn add_player(eid: i32, s: &Seen) -> ClientboundAddEntity {
    ClientboundAddEntity {
        id: azalea_core::entity_id::MinecraftEntityId(eid),
        uuid: s.uuid,
        entity_type: azalea_registry::builtin::EntityKind::Player,
        position: s.pos,
        movement: Vec3::ZERO.into(),
        x_rot: angle(s.pitch),
        y_rot: angle(s.yaw),
        y_head_rot: angle(s.yaw),
        data: 0,
    }
}

/// Какие чанки у клиента: центр и присланные. Переход в другой чанк — новые пачкой (ChunkBatch), дальние — забыть.
#[derive(Default)]
struct View {
    center: Option<(i32, i32)>,
    sent: std::collections::HashSet<(i32, i32)>,
}

impl View {
    async fn move_to(
        &mut self,
        wr: &mut azalea_protocol::connect::WriteConnection<ClientboundGamePacket>,
        world: &World,
        wid: u32,
        c: (i32, i32),
        biome: u32,
    ) -> Result<(), Err> {
        if self.center == Some(c) {
            return Ok(());
        }
        self.center = Some(c);
        send!(wr, ClientboundSetChunkCacheCenter { x: c.0, z: c.1 }).await?;
        let near = |p: &(i32, i32)| (p.0 - c.0).abs() <= VIEW && (p.1 - c.1).abs() <= VIEW;
        let far: Vec<_> = self.sent.iter().filter(|p| !near(p)).copied().collect();
        for p in far {
            self.sent.remove(&p);
            send!(wr, azalea_protocol::packets::game::c_forget_level_chunk::ClientboundForgetLevelChunk { pos: azalea_core::position::ChunkPos::new(p.0, p.1) }).await?;
        }
        self.fill(wr, world, wid, VIEW, biome).await
    }

    /// Только центр (вход): чанки шлёт fill.
    async fn start(&mut self, wr: &mut azalea_protocol::connect::WriteConnection<ClientboundGamePacket>, c: (i32, i32)) -> Result<(), Err> {
        self.center = Some(c);
        send!(wr, ClientboundSetChunkCacheCenter { x: c.0, z: c.1 }).await?;
        Ok(())
    }

    /// Дослать недостающие чанки в радиусе r вокруг центра одной пачкой, ближние — первыми. При входе сначала r=2
    /// (25 чанков), потом позиция игрока, потом остальное: клиент убирает экран загрузки, не дожидаясь всех 289.
    async fn fill(
        &mut self,
        wr: &mut azalea_protocol::connect::WriteConnection<ClientboundGamePacket>,
        world: &World,
        wid: u32,
        r: i32,
        biome: u32,
    ) -> Result<(), Err> {
        let Some(c) = self.center else { return Ok(()) };
        let r = r.min(VIEW);
        // ближние — первыми
        let mut want: Vec<(i32, i32)> = (-r..=r)
            .flat_map(|dz| (-r..=r).map(move |dx| (c.0 + dx, c.1 + dz)))
            .filter(|p| !self.sent.contains(p))
            .collect();
        want.sort_by_key(|p| (p.0 - c.0).pow(2) + (p.1 - c.1).pow(2));
        if want.is_empty() {
            return Ok(());
        }
        send!(wr, ClientboundChunkBatchStart).await?;
        for &p in &want {
            send!(wr, chunk_packet(world, wid, p.0, p.1, biome)).await?;
            self.sent.insert(p);
        }
        send!(wr, ClientboundChunkBatchFinished { batch_size: want.len() as u32 }).await?;
        Ok(())
    }
}

pub async fn play(
    conn: Connection<ServerboundGamePacket, ClientboundGamePacket>,
    world: Arc<World>,
    name: String,
    uuid: Uuid,
) -> Result<(), Err> {
    let (mut rd, mut wr) = conn.into_split();
    let eid = world.next_entity.fetch_add(1, Ordering::Relaxed);
    // DimensionKind::Overworld уходит номером 0 — тем же, что у overworld в присланном реестре
    assert_eq!(registries::id_of("minecraft:dimension_type", "minecraft:overworld"), Some(0));
    let plains = registries::id_of("minecraft:worldgen/biome", "minecraft:plains").expect("plains");
    // профиль 1.8.9 (players/<ник>.json): где был, в каком мире, режим, инвентарь
    let mut profile = crate::profile::Profile::load(&name).unwrap_or_else(|| crate::profile::Profile::new(&name));
    let (start_wid, sx, sy, sz, syaw, spitch) = profile
        .place()
        .filter(|p| world.level(p.0).is_some() && p.2 >= -64.0 && p.2 < 320.0)
        .unwrap_or((0, world.spawn_point().0, world.spawn_point().1, world.spawn_point().2, world.spawn_point().3, 0.0));
    let mut gm = profile.gamemode();
    let mut life = crate::survival::Life::new(profile.raw["health"].as_f64().unwrap_or(20.0) as f32);
    let game_mode = |g: u8| match g {
        0 => GameMode::Survival,
        2 => GameMode::Adventure,
        3 => GameMode::Spectator,
        _ => GameMode::Creative,
    };
    let dim: azalea_core::identifier::Identifier = dim_name(start_wid).parse().unwrap();

    send!(
        wr,
        ClientboundLogin {
            entity_id: azalea_core::entity_id::MinecraftEntityId(eid),
            hardcore: false,
            levels: vec![dim.clone()],
            max_players: 100,
            chunk_radius: VIEW as u32,
            simulation_distance: VIEW as u32,
            reduced_debug_info: false,
            show_death_screen: true,
            do_limited_crafting: false,
            common: CommonPlayerSpawnInfo {
                dimension_type: azalea_registry::data::DimensionKind::Overworld,
                dimension: dim.clone(),
                game_type: game_mode(gm),
                previous_game_type: OptionalGameType(None),
                is_flat: start_wid == 0,
                last_death_location: None,
                portal_cooldown: 0,
                sea_level: 3,
            },
            online_mode: false,
            enforces_secure_chat: false,
        },
    )
    .await?;
    send!(
        wr,
        ClientboundSetDefaultSpawnPosition {
            global_pos: GlobalPos {
                dimension: dim.clone(),
                pos: BlockPos::new(world.spawn_point().0.floor() as i32, world.spawn_point().1.floor() as i32, world.spawn_point().2.floor() as i32),
            },
            yaw: world.spawn_point().3,
            pitch: 0.0,
        },
    )
    .await?;
    send!(wr, ClientboundGameEvent { event: EventType::WaitForLevelChunks, param: 0.0 }).await?;
    // чанки вокруг игрока: при переходе в другой чанк — досылка новых и забывание дальних (`View`)
    let mut view = View::default();
    // в каком мире игрок (0 — главный; карты «Хамелеона» — 12…47)
    let mut wid: u32 = start_wid;
    let at = (sx.floor() as i32 >> 4, sz.floor() as i32 >> 4);
    // вход: центр и 25 ближних чанков → позиция → остальные (docs/FAST-START.md, 26.4.1)
    view.start(&mut wr, at).await?;
    view.fill(&mut wr, &world, wid, 2, plains).await?;
    send!(
        wr,
        ClientboundPlayerPosition {
            id: 1,
            change: PositionMoveRotation {
                pos: Vec3::new(sx, sy, sz),
                delta: Vec3::ZERO,
                look_direction: azalea_entity::LookDirection::new(syaw, spitch),
            },
            relative: RelativeMovements::default(),
        },
    )
    .await?;
    view.fill(&mut wr, &world, wid, VIEW, plains).await?;

    world.online.fetch_add(1, Ordering::Relaxed);
    let me = Seen { wid: start_wid, name: name.clone(), uuid, pos: Vec3::new(sx, sy, sz), yaw: syaw, pitch: spitch };
    // подписка до объявления о себе — ни одно событие о других не потеряется
    let mut ev_rx = world.events.subscribe();
    let mut chat_rx = world.chat.subscribe();
    let others: Vec<(i32, Seen)> = {
        let mut ps = world.players.lock().unwrap();
        ps.insert(eid, me.clone());
        ps.iter().map(|(&k, v)| (k, v.clone())).collect()
    };
    // список игроков (Tab): все, включая себя; фигуры — кроме себя и только своего мира
    send!(wr, info_add(others.iter().map(|(_, s)| s))).await?;
    let mut visible: std::collections::HashSet<i32> = Default::default();
    for (oid, o) in others.iter().filter(|(k, o)| *k != eid && o.wid == wid) {
        send!(wr, add_player(*oid, o)).await?;
        visible.insert(*oid);
    }
    wr.write(crate::registries::ctx(), crate::commands::tree()).await?;
    wr.write(crate::registries::ctx(), crate::zone::time_packet()).await?;
    if crate::zone::raining() {
        for pk in crate::zone::rain_packets(true) {
            wr.write(crate::registries::ctx(), pk).await?;
        }
    }
    crate::skins::join(eid, &name);
    for b in crate::skins::known(eid) {
        send!(wr, azalea_protocol::packets::common::c_custom_payload::ClientboundCustomPayload { identifier: crate::skins::CHANNEL.parse().unwrap(), data: b.into() }).await?;
    }
    let _ = world.events.send(Event::Join(eid, me.clone()));
    if let Some(l) = world.join_line(&name, true) {
        let _ = world.chat.send(l);
    }
    println!("{name} вошёл (entity {eid}), онлайн {}", world.online());
    let mut keep = tokio::time::interval(Duration::from_secs(10));
    let mut second = tokio::time::interval(Duration::from_secs(1));
    let (mut pos, mut yaw, mut pitch) = (me.pos, me.yaw, me.pitch);
    send!(wr, health_packet(life.health)).await?;
    // итог выживания → пакеты: здоровье, вздрогнуть всем, смерть
    macro_rules! apply {
        ($e:expr) => {
            match $e {
                crate::survival::Effect::None => {}
                crate::survival::Effect::Health => send!(wr, health_packet(life.health)).await?,
                crate::survival::Effect::Hurt => {
                    send!(wr, health_packet(life.health)).await?;
                    world.to_world(wid, vec![azalea_protocol::packets::Packet::<ClientboundGamePacket>::into_variant(
                        azalea_protocol::packets::game::c_hurt_animation::ClientboundHurtAnimation { id: azalea_core::entity_id::MinecraftEntityId(eid), yaw: 0.0 },
                    )]);
                }
                crate::survival::Effect::Died(why) => {
                    let keep = world.zones.lock().unwrap().get(&eid).copied().unwrap_or(0) & mc189_module_api::zone::KEEP_INV != 0;
                    let (loot, pk) = if keep { (Vec::new(), Vec::new()) } else { world.invs.death_loot(eid) };
                    for x in pk {
                        wr.write(crate::registries::ctx(), x).await?;
                    }
                    world.drop_items(wid, Vec3::new(pos.x, pos.y + 0.5, pos.z), loot);
                    send!(wr, health_packet(0.0)).await?;
                    send!(wr, azalea_protocol::packets::game::c_player_combat_kill::ClientboundPlayerCombatKill {
                        player_id: azalea_core::entity_id::MinecraftEntityId(eid),
                        message: format!("§7{why}").into(),
                    }).await?;
                    world.to_world(wid, vec![azalea_protocol::packets::Packet::<ClientboundGamePacket>::into_variant(
                        azalea_protocol::packets::game::c_entity_event::ClientboundEntityEvent { entity_id: azalea_core::entity_id::MinecraftEntityId(eid), event_id: 3 },
                    )]);
                    world.broadcast(&format!("§7{name} {why}"));
                }
            }
        };
    }
    let (out_tx, mut out_rx) = tokio::sync::mpsc::unbounded_channel::<Out>();
    // лобби: команда, прячущая ники НПС, и все виртуальные сущности (до регистрации в очереди — без дублей)
    {
        use azalea_protocol::packets::game::c_set_player_team::{ClientboundSetPlayerTeam, CollisionRule, Method, NameTagVisibility, Parameters};
        send!(wr, ClientboundSetPlayerTeam {
            name: "honoka_npc".into(),
            method: Method::Add((
                Parameters {
                    display_name: "".to_string().into(),
                    player_prefix: "".to_string().into(),
                    player_suffix: "".to_string().into(),
                    nametag_visibility: NameTagVisibility::Never,
                    collision_rule: CollisionRule::Never,
                    color: None,
                    options: 0,
                },
                crate::lobby::npc_names(),
            )),
        }).await?;
        for p in crate::lobby::spawn_all(wid).into_iter().chain(world.ground.spawn_all(wid)) {
            wr.write(crate::registries::ctx(), p).await?;
        }
        for (ch, data) in crate::lobby::payloads_all(wid) {
            if let Ok(id) = ch.parse() {
                send!(wr, azalea_protocol::packets::common::c_custom_payload::ClientboundCustomPayload { identifier: id, data: data.into() }).await?;
            }
        }
    }
    world.outbox.lock().unwrap().insert(eid, out_tx);
    world.invs.join(eid);
    {
        // инвентарь из профиля (номера 1.8.9 → предметы 26 по items26.json)
        let mut pk = Vec::new();
        for (slot, id, c, d) in profile.inventory() {
            if let Some(x) = world.invs.set_old(eid, slot, i32::MIN, Some((id, c, d))) {
                pk.push(x);
            }
        }
        // редкость x своих предметов — пятое поле профиля (Codex C18, items.rs)
        if crate::items::restore_x(&world.invs, eid, &profile) {
            pk.extend(world.invs.content(eid));
        }
        for p in pk {
            wr.write(crate::registries::ctx(), p).await?;
        }
    }
    {
        let ps: Vec<(String, Uuid)> = world.players.lock().unwrap().values().map(|s| (s.name.clone(), s.uuid)).collect();
        // новому клиенту команд ещё нет — без первого пакета (Method::Remove), иначе «unknown team …: REMOVE»
        for (n, u) in ps.iter().filter(|(n, _)| *n != name) {
            for p in world.style_packets(n, *u).into_iter().skip(1) {
                wr.write(crate::registries::ctx(), p).await?;
            }
            wr.raw.write(crate::registries::ctx(), &world.order_raw(n, *u)).await?;
        }
        // свой вид всем без Remove: команда игрока убирается у всех при его выходе (см. конец play)
        let sp: Vec<ClientboundGamePacket> = world.style_packets(&name, uuid).into_iter().skip(1).collect();
        for (_, tx) in world.outbox.lock().unwrap().iter().filter(|(id, _)| **id != eid) {
            let _ = tx.send(Out::Packets(sp.clone()));
        }
        for p in sp {
            wr.write(crate::registries::ctx(), p).await?;
        }
        world.to_all_raw(vec![world.order_raw(&name, uuid)]);
    }
    crate::modules::join(eid);
    // приветствие как у SAO 1.8.9; мини-режим («Хамелеон», забрал попадания) здоровается сам
    if !crate::modules::hits_claimed() {
        send!(wr, ClientboundSystemChat { content: "§bДобро пожаловать! §7Команды: /help".into(), overlay: false }).await?;
    }
    // хотбар (творческий режим присылает предметы сам) и выбранная ячейка
    let mut hotbar: [Option<String>; 9] = Default::default();
    let mut held = 0usize;
    let mut sneaking = false;
    // когда был удар по сущности (взмах сразу за ним — тот же удар)
    let mut attacked = std::time::Instant::now() - std::time::Duration::from_secs(1);
    let mut seconds = 0u64;
    let mut fx = crate::zone::Fx::default();
    // взгляд НПС лобби: что уже послано этому игроку (lobby::looks)
    let mut looked: HashMap<i32, (i8, i8)> = HashMap::new();
    let result: Result<(), Err> = async {
        loop {
            tokio::select! {
                p = rd.raw.read() => {
                    let raw = p?;
                    let Some(p) = decode_serverbound(&name, &raw) else { continue };
                    let mut moved = None;
                    match p {
                        ServerboundGamePacket::Chat(c) => {
                            if !crate::modules::chat(eid, &c.message) {
                                let _ = world.chat.send(world.chat_line(&name, &c.message));
                            }
                        }
                        ServerboundGamePacket::CustomPayload(c) if c.identifier.to_string() == crate::editor::CH => crate::editor::packet(&world, eid, wid, &c.data),
                        // модули клиента 26 (climods.rs): «умею» → список, запрос куска файла → кусок
                        ServerboundGamePacket::CustomPayload(c) if c.identifier.to_string() == crate::climods::CH_C => crate::climods::packet(&world, eid, &c.data),
                        // свои предметы (items.rs): хэш кэша загрузчика → пакет honoka:items, если другой
                        ServerboundGamePacket::CustomPayload(c) if c.identifier.to_string() == crate::items::CH_HAVE => crate::items::have(&world, eid, &c.data),
                        ServerboundGamePacket::CustomPayload(c) if c.identifier.to_string() == "honoka:editsel" => crate::selection::from_client(&world, eid, &c.data),
                        // модель НПС по хэшу (loader26 NpcModels: op 1 GET) → op 2 DATA
                        ServerboundGamePacket::CustomPayload(c) if c.identifier.to_string() == crate::lobby::MODEL_C => {
                            if let Some(b) = crate::lobby::model_request(eid, &c.data) {
                                send!(wr, azalea_protocol::packets::common::c_custom_payload::ClientboundCustomPayload { identifier: crate::lobby::MODEL.parse().unwrap(), data: b.into() }).await?;
                            }
                        }
                        // ресурсы голограмм (assets.rs): 1 GET sha смещение → кусок
                        ServerboundGamePacket::CustomPayload(c) if c.identifier.to_string() == crate::assets::CH_C => {
                            if let Some(b) = crate::assets::request(&c.data) {
                                send!(wr, azalea_protocol::packets::common::c_custom_payload::ClientboundCustomPayload { identifier: crate::assets::CH.parse().unwrap(), data: b.into() }).await?;
                            }
                        }
                        ServerboundGamePacket::CustomPayload(c) if c.identifier.to_string() == crate::skins::CHANNEL => {
                            if let Some(b) = crate::skins::own(eid, &c.data) {
                                world.payload_all(crate::skins::CHANNEL, &b);
                            }
                        }
                        // привет загрузчика с меткой выпуска: [1] + метка UTF-8 (build26.txt) — сверка с client_build26.txt
                        // (docs/CLIENT-UPDATES.md «Версия у сервера»); модулям (hobuild) — прежний [1]
                        ServerboundGamePacket::CustomPayload(c) if c.identifier.to_string() == "honoka:hohello" && c.data.len() > 1 => {
                            let label = String::from_utf8_lossy(&c.data[1..]).trim().to_string();
                            println!("{name}: загрузчик {label}");
                            if let Some(why) = crate::login::build_refusal(&label) {
                                println!("{name}: старый клиент {label} — отказ");
                                send!(wr, azalea_protocol::packets::game::c_disconnect::ClientboundDisconnect { reason: why.into() }).await?;
                                return Err("старый клиент".into());
                            }
                            crate::modules::plugin_message(eid, "MC189|HoHello", &c.data[..1]);
                        }
                        ServerboundGamePacket::CustomPayload(c) => {
                            let ch = legacy_channel(&c.identifier.to_string());
                            // клик в меню режимов: «cham:…» и прочее своё — модулям, остальное — меню ядра (modes.rs), как 1.8.9
                            if !crate::modules::plugin_message(eid, &ch, &c.data) && ch == "MC189|ModesC" {
                                crate::commands::modes_click(&world, eid, String::from_utf8_lossy(&c.data).trim());
                            }
                        }
                        ServerboundGamePacket::MovePlayerPos(m) => moved = Some((m.pos, yaw, pitch, m.flags.on_ground)),
                        ServerboundGamePacket::MovePlayerPosRot(m) => moved = Some((m.pos, m.look_direction.y_rot(), m.look_direction.x_rot(), m.flags.on_ground)),
                        ServerboundGamePacket::MovePlayerRot(m) => moved = Some((pos, m.look_direction.y_rot(), m.look_direction.x_rot(), m.flags.on_ground)),
                        ServerboundGamePacket::ChatCommand(c) => {
                            let (cmd, args) = c.command.split_once(' ').unwrap_or((c.command.as_str(), ""));
                            if crate::modules::guard_full(eid, mc189_module_api::guard::COMMAND, wid, [pos.x, pos.y, pos.z], [0.0; 3], 0, &c.command) {
                                // модуль (регионы: «blocked-cmds») запретил — он сам пишет игроку почему
                            } else if cmd == "item" || cmd == "items" {
                                crate::items::command(&world, eid, held, args); // свои предметы: list, info, give, reload
                            } else if !crate::commands::run(&world, eid, cmd, args) && !crate::modules::command(eid, cmd, args) {
                                send!(wr, ClientboundSystemChat { content: format!("§cНеизвестная команда /{cmd}").into(), overlay: false }).await?;
                            }
                        }
                        ServerboundGamePacket::ClientCommand(c) if c.action == azalea_protocol::packets::game::s_client_command::Action::PerformRespawn => {
                            if life.respawn() {
                                // «Возродиться»: в хаб полным переходом (пакет возрождения нужен клиенту и в том же мире)
                                send!(wr, health_packet(life.health)).await?;
                                // точка возрождения зоны (в том же мире) или хаб
                                let (w0, s) = match fx.respawn {
                                    Some(r) => (wid, (r[0], r[1], r[2])),
                                    None => (0, { let s = world.spawn_point(); (s.0, s.1, s.2) }),
                                };
                                wid = u32::MAX;
                                world.send_to(eid, Out::MoveWorld(w0, s.0, s.1, s.2));
                            }
                        }
                        ServerboundGamePacket::SetCarriedItem(c) => held = (c.slot as usize).min(8),
                        // окно своего инвентаря (выживание): итог ячеек от клиента; закреплённые — откат
                        ServerboundGamePacket::ContainerClick(c) if c.container_id == 0 && gm != 1 => {
                            let mut ok = true;
                            for (slot, h) in &c.changed_slots {
                                let k = h.0.as_ref().map(|a| (a.kind.to_string(), a.count));
                                ok &= world.invs.set_from_click(eid, *slot as usize, k);
                            }
                            if !ok {
                                if let Some(pk) = world.invs.content(eid) {
                                    wr.write(crate::registries::ctx(), pk).await?;
                                }
                            }
                        }
                        ServerboundGamePacket::ContainerClick(c) if c.container_id == crate::menus::WIN => {
                            if let Some((owner, id, back)) = crate::menus::clicked(eid) {
                                // клик отменён: ячейки как были, в руке пусто; модулю — что нажали (режим 1.8.9: 0 обычный, 1 с Shift…)
                                wr.write(crate::registries::ctx(), back).await?;
                                let mode = c.click_type as u32;
                                crate::modules::menu_click(&owner, eid, &id, c.slot_num as i32, c.button_num as u32, mode);
                            }
                        }
                        ServerboundGamePacket::ContainerClose(c) if c.container_id == crate::menus::WIN => {
                            if let Some((owner, id)) = crate::menus::closed_by(eid) {
                                crate::modules::menu_closed(&owner, eid, &id);
                            }
                        }
                        // ПКМ по сущности — 0, удар — 1 (module-api click::RIGHT / LEFT)
                        ServerboundGamePacket::Interact(i) if i.hand == azalea_protocol::packets::game::s_interact::InteractionHand::MainHand => {
                            if let Some((owner, h)) = crate::lobby::owner_of(i.entity_id.0) {
                                if let Some((w, b)) = crate::lobby::click(i.entity_id.0) {
                                    world.payload_world(w, crate::lobby::MODEL, &b);
                                }
                                crate::modules::entity_click(&owner, eid, h, 0);
                            }
                        }
                        // удар в воздух (Punch: клиент не попал в коробку игры): прячущийся в позе виден клиенту шире своей 0,6×1,8 (лёжа, звезда) —
                        // луч с глаз по своим рамкам (ray::cast), достаёт как рука (3 блока, в творческом 5); сразу после удара — не считать
                        ServerboundGamePacket::Punch(_) if gm != 3 && crate::modules::hits_claimed() && attacked.elapsed() > std::time::Duration::from_millis(150) => {
                            let eye = [pos.x, pos.y + if sneaking { 1.27 } else { 1.62 }, pos.z];
                            let h = crate::ray::cast(&world, wid, eye, look_dir(yaw, pitch), if gm == 1 { 5.0 } else { 3.0 }, eid);
                            if h.kind == mc189_module_api::Hit::PLAYER && crate::modules::hitbox(h.player).is_some() {
                                println!("[удар] {name} → игрок {}: взмах по рамке, точка {:.2} {:.2} {:.2}, {:.2} бл.", h.player, h.x, h.y, h.z, h.dist);
                                crate::modules::melee_hit(eid, h.player, [h.x, h.y, h.z], h.dist);
                            }
                        }
                        ServerboundGamePacket::Attack(a) => {
                            if let Some((owner, h)) = crate::lobby::owner_of(a.entity_id.0) {
                                if let Some((w, b)) = crate::lobby::click(a.entity_id.0) {
                                    world.payload_world(w, crate::lobby::MODEL, &b);
                                }
                                crate::modules::entity_click(&owner, eid, h, 1);
                            } else if let Some(t) = world.seen(a.entity_id.0).filter(|t| t.wid == wid) {
                                // удар по игроку: до оружия — «попадание» для модулей (claim_hits); дальше 6 блоков — не считаем
                                let d = ((t.pos.x - pos.x).powi(2) + (t.pos.y - pos.y).powi(2) + (t.pos.z - pos.z).powi(2)).sqrt();
                                let eye = [pos.x, pos.y + if sneaking { 1.27 } else { 1.62 }, pos.z];
                                if gm == 3 {
                                } else if let Some(own) = crate::modules::hitbox(a.entity_id.0) {
                                    // своя рамка (прячущийся «Хамелеона» по росту и позе): точка — куда смотрит, иначе ближайшая
                                    let at = [t.pos.x, t.pos.y, t.pos.z];
                                    let look = look_dir(yaw, pitch);
                                    let hit = crate::ray::ray_boxes(eye, look, at, &own).map(|k| ([eye[0] + look[0] * k, eye[1] + look[1] * k, eye[2] + look[2] * k], k));
                                    if let Some((p, k)) = hit.or_else(|| crate::ray::nearest_on_boxes(eye, at, &own)).filter(|(_, k)| *k <= 6.0) {
                                        println!("[удар] {name} → игрок {}: по рамке ({} коробок), точка {:.2} {:.2} {:.2}, {:.2} бл.", a.entity_id.0, own.len(), p[0], p[1], p[2], k);
                                        crate::modules::melee_hit(eid, a.entity_id.0, p, k);
                                    }
                                } else if d <= 6.0 {
                                    crate::modules::melee_hit(eid, a.entity_id.0, [t.pos.x, t.pos.y + 0.9, t.pos.z], d);
                                }
                                attacked = std::time::Instant::now();
                            }
                        }
                        // только в творческом (иначе выдать себе что угодно) — как on_creative_slot 1.8.9
                        ServerboundGamePacket::SetCreativeModeSlot(c) if gm == 1 => {
                            let st = match &c.item_stack {
                                azalea_protocol::packets::game::s_set_creative_mode_slot::UntrustedItemStack::Present(d) => azalea_inventory::ItemStack::Present(d.clone()),
                                _ => azalea_inventory::ItemStack::Empty,
                            };
                            world.invs.set_from_client(eid, c.slot_num as usize, st);
                            if (36..45).contains(&c.slot_num) {
                                hotbar[c.slot_num as usize - 36] = match &c.item_stack {
                                    azalea_protocol::packets::game::s_set_creative_mode_slot::UntrustedItemStack::Present(d) => Some(d.kind.to_string()),
                                    _ => None,
                                };
                            }
                        }
                        ServerboundGamePacket::PlayerAction(a) => {
                            // творческий режим: удар — сразу ломает (как в ванили), коренную породу на y=0 — нет (как SAO)
                            use azalea_protocol::packets::game::s_player_action::Action as A;
                            // F — обмен со второй рукой (клиент 26 сам не меняет, ждёт ячейки от сервера); закреплённое
                            // (компас, «Кейсы» lobbyitems) и наблюдатель — отказ: переслать окно, чтобы хотбар был как на сервере
                            if a.action == A::SwapItemWithOffhand {
                                match if gm == 3 { None } else { world.invs.swap_offhand(eid, held) } {
                                    Some(pk) => {
                                        for p in pk {
                                            wr.write(crate::registries::ctx(), p).await?;
                                        }
                                        let s = crate::inv::HOTBAR + held;
                                        hotbar[held] = world.invs.stack(eid, s).as_present().map(|d| d.kind.to_string());
                                    }
                                    None => {
                                        if let Some(pk) = world.invs.content(eid) {
                                            wr.write(crate::registries::ctx(), pk).await?;
                                        }
                                    }
                                }
                            }
                            if matches!(a.action, A::DropItem | A::DropAllItems) && (gm == 3 || {
                                let held_id = world.invs.get(eid, crate::inv::HOTBAR + held).flatten().map_or(0, |i| i.0 as i32);
                                crate::modules::guard(eid, mc189_module_api::guard::DROP, wid, [pos.x, pos.y, pos.z], held_id)
                            }) {
                                // нельзя (наблюдатель, регион «item-drop») — вернуть вещь клиенту
                                if let Some(pk) = world.invs.content(eid) {
                                    wr.write(crate::registries::ctx(), pk).await?;
                                }
                            } else if matches!(a.action, A::DropItem | A::DropAllItems) {
                                let slot = crate::inv::HOTBAR + held;
                                let n = if a.action == A::DropAllItems { 64 } else { 1 };
                                if let Some((it, pk)) = world.invs.take(eid, slot, n) {
                                    wr.write(crate::registries::ctx(), pk).await?;
                                    let (yr, xr) = (yaw.to_radians() as f64, pitch.to_radians() as f64);
                                    let front = Vec3::new(pos.x - yr.sin() * 0.3, pos.y + 1.3 - xr.sin() * 0.3, pos.z + yr.cos() * 0.3);
                                    world.drop_items(wid, front, vec![it]);
                                } else if let Some(pk) = world.invs.content(eid) {
                                    // закреплённое не выбрасывается — вернуть
                                    wr.write(crate::registries::ctx(), pk).await?;
                                }
                            }
                            // творческий — ломается ударом; выживание — когда клиент доломал; приключение и наблюдатель — нельзя
                            let breaks = match gm { 1 => a.action == A::StartDestroyBlock, 0 => a.action == A::StopDestroyBlock, _ => false };
                            if breaks && a.pos.y > 0 {
                                let old = world.name_at(wid, (a.pos.x, a.pos.y, a.pos.z));
                                if crate::modules::block_break(eid, a.pos.x, a.pos.y, a.pos.z, &old) {
                                    // модуль (регионы и т.п.) запретил — вернуть блок клиенту
                                    let id = crate::blocks::get().id(&old).unwrap_or(0);
                                    send!(wr, block_update((a.pos.x, a.pos.y, a.pos.z), id)).await?;
                                } else {
                                    world.set_block(wid, (a.pos.x, a.pos.y, a.pos.z), "minecraft:air");
                                    crate::skulls::forget(wid, (a.pos.x, a.pos.y, a.pos.z));
                                    if crate::chests::title(&old).is_some() {
                                        if let Some(d) = world.level_dir(wid) {
                                            crate::chests::load(wid, d);
                                        }
                                        let (items, who) = crate::chests::broken((wid, a.pos.x, a.pos.y, a.pos.z));
                                        for p in who {
                                            world.send_to(p, Out::Packets(vec![azalea_protocol::packets::Packet::<ClientboundGamePacket>::into_variant(azalea_protocol::packets::game::c_container_close::ClientboundContainerClose { container_id: crate::chests::WIN })]));
                                        }
                                        world.drop_items(wid, Vec3::new(a.pos.x as f64 + 0.5, a.pos.y as f64 + 0.5, a.pos.z as f64 + 0.5), items);
                                    }
                                    if gm == 0 {
                                        let items = crate::ground::drops(crate::legacy::get().old_id(&old));
                                        world.drop_items(wid, Vec3::new(a.pos.x as f64 + 0.5, a.pos.y as f64 + 0.25, a.pos.z as f64 + 0.5), items);
                                    }
                                }
                            }
                            send!(wr, ClientboundBlockChangedAck { seq: a.seq }).await?;
                        }
                        ServerboundGamePacket::UseItem(u) => {
                            // ПКМ в воздух — модулю (компас лобби и т.п.); вторая рука — её ячейка (45)
                            let slot = hand_slot(&u.hand, held);
                            if let Some(Some(it)) = world.invs.get(eid, slot) {
                                crate::modules::use_item(eid, slot, it);
                            }
                            send!(wr, ClientboundBlockChangedAck { seq: u.seq }).await?;
                        }
                        ServerboundGamePacket::PlayerInput(i) => sneaking = i.shift,
                        // двери, люки, калитки, рычаги, кнопки (usable.rs); регион «use» — нельзя
                        ServerboundGamePacket::UseItemOn(u) if !sneaking && gm != 3 && {
                            let h = &u.block_hit.block_pos;
                            crate::usable::is_usable(&world.name_at(wid, (h.x, h.y, h.z)))
                        } => {
                            let h = u.block_hit.block_pos;
                            let p = (h.x, h.y, h.z);
                            let n = world.name_at(wid, p);
                            let b = crate::legacy::get().old_id(&n) as i32;
                            let denied = crate::modules::guard(eid, mc189_module_api::guard::USE, wid, [h.x as f64 + 0.5, h.y as f64 + 0.5, h.z as f64 + 0.5], b);
                            let ch = if denied { None } else { crate::usable::use_block(p, &n, &|q| world.name_at(wid, q)) };
                            match ch {
                                Some(c) => {
                                    for (q, nn) in &c.set {
                                        world.set_block(wid, *q, nn);
                                    }
                                    if let Some((ms, q, nn)) = c.back_after {
                                        let w = world.clone();
                                        tokio::spawn(async move {
                                            tokio::time::sleep(Duration::from_millis(ms)).await;
                                            // вернуть, только если там всё ещё нажатая кнопка
                                            if w.name_at(wid, q).contains("powered=true") {
                                                w.set_block(wid, q, &nn);
                                            }
                                        });
                                    }
                                }
                                None => {
                                    // нельзя — клиенту вернуть, что на самом деле (он мог уже открыть у себя)
                                    for q in [p, (p.0, p.1 + 1, p.2), (p.0, p.1 - 1, p.2)] {
                                        let id = crate::blocks::get().id(&world.name_at(wid, q)).unwrap_or(0);
                                        send!(wr, block_update(q, id)).await?;
                                    }
                                }
                            }
                            send!(wr, ClientboundBlockChangedAck { seq: u.seq }).await?;
                        }
                        ServerboundGamePacket::UseItemOn(u) if !sneaking && gm != 3 && {
                            let h = &u.block_hit.block_pos;
                            crate::chests::title(&world.name_at(wid, (h.x, h.y, h.z))).is_some()
                        } && {
                            // регионы: «chest-access» — нельзя: окно не открываем (клиенту — подтверждение, блок не трогаем)
                            let h = u.block_hit.block_pos;
                            let b = crate::legacy::get().old_id(&world.name_at(wid, (h.x, h.y, h.z))) as i32;
                            if crate::modules::guard(eid, mc189_module_api::guard::CHEST, wid, [h.x as f64 + 0.5, h.y as f64 + 0.5, h.z as f64 + 0.5], b) {
                                send!(wr, ClientboundBlockChangedAck { seq: u.seq }).await?;
                                false
                            } else {
                                true
                            }
                        } => {
                            let h = u.block_hit.block_pos;
                            let t = crate::chests::title(&world.name_at(wid, (h.x, h.y, h.z))).unwrap_or("Сундук");
                            if let Some(d) = world.level_dir(wid) {
                                crate::chests::load(wid, d);
                            }
                            for pk in crate::chests::open(eid, (wid, h.x, h.y, h.z), t, &world.invs.all_stacks(eid)) {
                                wr.write(crate::registries::ctx(), pk).await?;
                            }
                            send!(wr, ClientboundBlockChangedAck { seq: u.seq }).await?;
                        }
                        ServerboundGamePacket::ContainerClick(c) if c.container_id == crate::chests::WIN => {
                            for (slot, h) in &c.changed_slots {
                                let k = h.0.as_ref().map(|a| (a.kind.to_string(), a.count));
                                let slot = *slot as usize;
                                if slot < crate::chests::SIZE {
                                    for (p, pk) in crate::chests::set_slot(eid, slot, k) {
                                        world.send_to(p, Out::Packets(vec![pk]));
                                    }
                                } else if slot < crate::chests::SIZE + 36 {
                                    // 27..53 → рюкзак 9..35, 54..62 → хотбар 36..44
                                    world.invs.set_from_click(eid, slot - crate::chests::SIZE + 9, k);
                                }
                            }
                        }
                        ServerboundGamePacket::ContainerClose(c) if c.container_id == crate::chests::WIN => {
                            crate::chests::close(eid);
                            crate::chests::save();
                            // окно закрыто — ячейки игрока заново (рюкзак мог поменяться в окне сундука)
                            if let Some(pk) = world.invs.content(eid) {
                                wr.write(crate::registries::ctx(), pk).await?;
                            }
                        }
                        ServerboundGamePacket::UseItemOn(u) => {
                            // клиент 26 шлёт и за вторую руку, если основная ничего не сделала: ставим из её ячейки
                            let slot = hand_slot(&u.hand, held);
                            let taken = match world.invs.get(eid, slot) {
                                Some(Some(it)) => crate::modules::use_item(eid, slot, it) || world.invs.is_locked(eid, slot),
                                _ => false,
                            };
                            if taken {
                                // модуль забрал действие (или предмет закреплён) — ничего не ставим
                            } else if let Some(item) = world.invs.stack(eid, slot).as_present().map(|d| d.kind.to_string()) {
                                let h = &u.block_hit;
                                let clicked = world.name_at(wid, (h.block_pos.x, h.block_pos.y, h.block_pos.z));
                                let hit = (h.location.x - h.block_pos.x as f64, h.location.y - h.block_pos.y as f64, h.location.z - h.block_pos.z as f64);
                                let get = |b: BlockPos| world.name_at(wid, (b.x, b.y, b.z));
                                match crate::place::place(&item, h.block_pos, &clicked, h.direction, hit, yaw, pitch, &get) {
                                    Some(list) => {
                                        // первая клетка — сам блок (её спрашиваем у модулей и за неё берём предмет), дальше — вторая
                                        // половина и соседи, у которых поменялись связи
                                        let allowed = list.first().is_some_and(|(b, n)| b.y > 0 && !crate::modules::block_place(eid, b.x, b.y, b.z, n));
                                        for (i, (b, n)) in list.into_iter().enumerate() {
                                            if allowed {
                                                world.set_block(wid, (b.x, b.y, b.z), &n);
                                                if gm == 0 && i == 0 {
                                                    if let Some((_, pk)) = world.invs.take(eid, slot, 1) {
                                                        wr.write(crate::registries::ctx(), pk).await?;
                                                    }
                                                }
                                            } else {
                                                let id = crate::blocks::get().id(&world.name_at(wid, (b.x, b.y, b.z))).unwrap_or(0);
                                                send!(wr, block_update((b.x, b.y, b.z), id)).await?;
                                            }
                                        }
                                    }
                                    None => {
                                        // не ставится — вернуть клиенту, что там на самом деле
                                        let b = crate::place::offset(h.block_pos, h.direction);
                                        let id = crate::blocks::get().id(&world.name_at(wid, (b.x, b.y, b.z))).unwrap_or(0);
                                        send!(wr, block_update((b.x, b.y, b.z), id)).await?;
                                    }
                                }
                            }
                            send!(wr, ClientboundBlockChangedAck { seq: u.seq }).await?;
                        }
                        _ => {}
                    }
                    // шаг в другой блок — регионы (вход запрещён: «entry») могут не пустить → обратно
                    let moved = moved.filter(|(p2, ..)| {
                        let cell = |v: &Vec3| (v.x.floor(), v.y.floor(), v.z.floor());
                        let denied = cell(p2) != cell(&pos)
                            && [p2.x, p2.y, p2.z].iter().all(|v| v.is_finite())
                            && crate::modules::guard_full(eid, mc189_module_api::guard::MOVE, wid, [p2.x, p2.y, p2.z], [pos.x, pos.y, pos.z], wid as i32, "");
                        if denied {
                            world.send_to(eid, Out::Teleport(pos.x, pos.y, pos.z));
                        }
                        !denied
                    });
                    if let Some((p2, y2, x2, ground)) = moved {
                        (pos, yaw, pitch) = (p2, y2, x2);
                        for pk in crate::lobby::looks(wid, pos, &mut looked) {
                            wr.write(crate::registries::ctx(), pk).await?;
                        }
                        // ниже y −20 — пустота (под плоским миром SAO и под картами): в хаб, как go_hub у 1.8.9 (sao)
                        if pos.y < -20.0 && wid != u32::MAX {
                            let s = world.spawn_point();
                            wid = u32::MAX;
                            world.send_to(eid, Out::MoveWorld(0, s.0, s.1, s.2));
                        }
                        let bits = world.zones.lock().unwrap().get(&eid).copied().unwrap_or(0);
                        let can = (gm == 0 || gm == 2) && bits & mc189_module_api::zone::GOD == 0;
                        let feet = world.name_at(wid, (pos.x.floor() as i32, pos.y.floor() as i32, pos.z.floor() as i32));
                        let e = life.fall(pos.y, ground, &feet, bits & mc189_module_api::zone::NO_FALL != 0, can);
                        apply!(e);
                        // подбор вещей рядом (выживание и приключение; не мёртвым)
                        if (gm == 0 || gm == 2) && !life.dead {
                            for (ie, it) in world.ground.near(wid, pos) {
                                if crate::modules::guard(eid, mc189_module_api::guard::PICKUP, wid, [pos.x, pos.y, pos.z], it.0 as i32) {
                                    continue; // регион «item-pickup»
                                }
                                let (left, pk) = world.invs.add(eid, it);
                                if left == it.1 {
                                    continue; // не влезло ничего
                                }
                                if world.ground.take(ie).is_some() {
                                    for x in pk {
                                        wr.write(crate::registries::ctx(), x).await?;
                                    }
                                    world.to_world(wid, crate::ground::take_packets(ie, eid, it.1 - left));
                                    if left > 0 {
                                        world.drop_items(wid, pos, vec![(it.0, left, it.2)]);
                                    }
                                }
                            }
                        }
                        view.move_to(&mut wr, &world, wid, (pos.x.floor() as i32 >> 4, pos.z.floor() as i32 >> 4), plains).await?;
                        if let Some(s) = world.players.lock().unwrap().get_mut(&eid) {
                            (s.pos, s.yaw, s.pitch) = (pos, yaw, pitch);
                        }
                        let _ = world.events.send(Event::Move(eid, wid, pos, yaw, pitch, ground));
                    }
                }
                e = ev_rx.recv() => {
                    match e {
                        Ok(Event::Join(oid, o)) if oid != eid => {
                            send!(wr, info_add(std::iter::once(&o))).await?;
                            if o.wid == wid {
                                send!(wr, add_player(oid, &o)).await?;
                                visible.insert(oid);
                            }
                        }
                        // ушёл в другой мир — убрать фигуру; пришёл в наш — показать
                        Ok(Event::Move(oid, ow, ..)) if oid != eid && ow != wid => {
                            if visible.remove(&oid) {
                                send!(wr, ClientboundRemoveEntities { entity_ids: vec![azalea_core::entity_id::MinecraftEntityId(oid)] }).await?;
                            }
                        }
                        Ok(Event::Move(oid, _, p, y, x, ground)) if oid != eid => {
                            if !visible.contains(&oid) {
                                if let Some(o) = world.seen(oid) {
                                    send!(wr, add_player(oid, &o)).await?;
                                    visible.insert(oid);
                                }
                            }
                            send!(wr, ClientboundTeleportEntity {
                                id: azalea_core::entity_id::MinecraftEntityId(oid),
                                change: PositionMoveRotation { pos: p, delta: Vec3::ZERO, look_direction: azalea_entity::LookDirection::new(y, x) },
                                relative: RelativeMovements::default(),
                                on_ground: ground,
                            }).await?;
                            send!(wr, ClientboundRotateHead { entity_id: azalea_core::entity_id::MinecraftEntityId(oid), y_head_rot: angle(y) }).await?;
                        }
                        Ok(Event::Block(bw, p, id)) if bw == wid => {
                            send!(wr, block_update(p, id)).await?;
                        }
                        Ok(Event::Chunks(bw, cols)) if bw == wid => {
                            for (cx, cz) in cols.into_iter().filter(|c| view.sent.contains(c)) {
                                send!(wr, chunk_packet(&world, wid, cx, cz, plains)).await?;
                            }
                        }
                        Ok(Event::Leave(oid, ou)) if oid != eid => {
                            visible.remove(&oid);
                            send!(wr, ClientboundRemoveEntities { entity_ids: vec![azalea_core::entity_id::MinecraftEntityId(oid)] }).await?;
                            send!(wr, ClientboundPlayerInfoRemove { profile_ids: vec![ou] }).await?;
                        }
                        _ => {}
                    }
                }
                o = out_rx.recv() => {
                    match o {
                        Some(Out::System(m)) => send!(wr, ClientboundSystemChat { content: m.into(), overlay: false }).await?,
                        Some(Out::ActionBar(m)) => send!(wr, ClientboundSetActionBarText { text: m.into() }).await?,
                        Some(Out::Title(t, sub, stay)) => {
                            send!(wr, ClientboundSetTitlesAnimation { fade_in: 10, stay: stay.max(1) as u32, fade_out: 20 }).await?;
                            send!(wr, ClientboundSetSubtitleText { text: sub.into() }).await?;
                            send!(wr, ClientboundSetTitleText { text: t.into() }).await?;
                        }
                        Some(Out::Packets(ps)) => {
                            for p in ps {
                                wr.write(crate::registries::ctx(), p).await?;
                            }
                        }
                        Some(Out::Teleport(x, y, z)) => {
                            pos = Vec3::new(x, y, z);
                            send!(wr, ClientboundPlayerPosition {
                                id: 2,
                                change: PositionMoveRotation { pos, delta: Vec3::ZERO, look_direction: azalea_entity::LookDirection::new(yaw, pitch) },
                                relative: RelativeMovements::default(),
                            }).await?;
                            view.move_to(&mut wr, &world, wid, (x.floor() as i32 >> 4, z.floor() as i32 >> 4), plains).await?;
                            let _ = world.events.send(Event::Move(eid, wid, pos, yaw, pitch, true));
                        }
                        Some(Out::MoveWorld(nw, x, y, z)) if nw == wid => {
                            pos = Vec3::new(x, y, z);
                            send!(wr, ClientboundPlayerPosition {
                                id: 2,
                                change: PositionMoveRotation { pos, delta: Vec3::ZERO, look_direction: azalea_entity::LookDirection::new(yaw, pitch) },
                                relative: RelativeMovements::default(),
                            }).await?;
                            view.move_to(&mut wr, &world, wid, (x.floor() as i32 >> 4, z.floor() as i32 >> 4), plains).await?;
                            let _ = world.events.send(Event::Move(eid, wid, pos, yaw, pitch, true));
                        }
                        Some(Out::MoveWorld(nw, x, y, z)) if world.level(nw).is_some() => {
                            // другой мир: возрождение в измерении с другим именем — клиент сбрасывает мир; чанки, фигуры, сущности — заново
                            use azalea_protocol::packets::game::c_respawn::ClientboundRespawn;
                            let old: Vec<_> = visible.drain().map(azalea_core::entity_id::MinecraftEntityId).collect();
                            if !old.is_empty() {
                                send!(wr, ClientboundRemoveEntities { entity_ids: old }).await?;
                            }
                            for (ch, data) in crate::lobby::panel_hides(wid) {
                                send!(wr, azalea_protocol::packets::common::c_custom_payload::ClientboundCustomPayload { identifier: ch.parse().unwrap(), data: data.into() }).await?;
                            }
                            wid = nw;
                            // плавная смена мира (MC189|TpSoon 1.8.9): загрузчик снимает кадр и растворяет его в новом мире
                            // вместо экрана «Загрузка местности»
                            send!(wr, azalea_protocol::packets::common::c_custom_payload::ClientboundCustomPayload { identifier: "honoka:tpsoon".parse().unwrap(), data: Vec::new().into() }).await?;
                            send!(wr, ClientboundRespawn {
                                common: CommonPlayerSpawnInfo {
                                    dimension_type: azalea_registry::data::DimensionKind::Overworld,
                                    dimension: dim_name(wid).parse().unwrap(),
                                    game_type: game_mode(gm),
                                    previous_game_type: OptionalGameType(None),
                                    is_flat: wid == 0,
                                    last_death_location: None,
                                    portal_cooldown: 0,
                                    sea_level: 3,
                                },
                                data_to_keep: 0,
                            }).await?;
                            // после возрождения клиент создаёт игрока заново — здоровье прислать ещё раз
                            send!(wr, health_packet(life.health)).await?;
                            send!(wr, ClientboundGameEvent { event: EventType::WaitForLevelChunks, param: 0.0 }).await?;
                            pos = Vec3::new(x, y, z);
                            view = View::default();
                            view.move_to(&mut wr, &world, wid, (x.floor() as i32 >> 4, z.floor() as i32 >> 4), plains).await?;
                            send!(wr, ClientboundPlayerPosition {
                                id: 3,
                                change: PositionMoveRotation { pos, delta: Vec3::ZERO, look_direction: azalea_entity::LookDirection::new(yaw, pitch) },
                                relative: RelativeMovements::default(),
                            }).await?;
                            if let Some(s) = world.players.lock().unwrap().get_mut(&eid) {
                                (s.wid, s.pos) = (wid, pos);
                            }
                            let here: Vec<(i32, Seen)> = world.players.lock().unwrap().iter().filter(|(k, o)| **k != eid && o.wid == wid).map(|(k, v)| (*k, v.clone())).collect();
                            for (oid, o) in here {
                                send!(wr, add_player(oid, &o)).await?;
                                visible.insert(oid);
                            }
                            looked.clear();
                            for p in crate::lobby::spawn_all(wid).into_iter().chain(world.ground.spawn_all(wid)) {
                                wr.write(crate::registries::ctx(), p).await?;
                            }
                            // новый мир — часы заново (зона своё время пришлёт сама при входе в неё)
                            wr.write(crate::registries::ctx(), crate::zone::time_packet()).await?;
                            for (ch, data) in crate::lobby::payloads_all(wid) {
                                if let Ok(id) = ch.parse() {
                                    send!(wr, azalea_protocol::packets::common::c_custom_payload::ClientboundCustomPayload { identifier: id, data: data.into() }).await?;
                                }
                            }
                            let _ = world.events.send(Event::Move(eid, wid, pos, yaw, pitch, true));
                        }
                        Some(Out::MoveWorld(nw, ..)) => println!("{name}: нет мира {nw}"),
                        Some(Out::Damage(a, why)) => {
                            let bits = world.zones.lock().unwrap().get(&eid).copied().unwrap_or(0);
                            let e = life.damage(a, &why, (gm == 0 || gm == 2) && bits & mc189_module_api::zone::GOD == 0);
                            apply!(e);
                        }
                        Some(Out::Heal(a)) => {
                            let e = life.heal(a);
                            apply!(e);
                        }
                        Some(Out::Immortal(on)) => life.immortal = on,
                        Some(Out::Command(line)) => {
                            // как ChatCommand: регионы (guard COMMAND) → ядро → модули
                            let (cmd, args) = line.split_once(' ').unwrap_or((line.as_str(), ""));
                            if crate::modules::guard_full(eid, mc189_module_api::guard::COMMAND, wid, [pos.x, pos.y, pos.z], [0.0; 3], 0, &line) {
                            } else if !crate::commands::run(&world, eid, cmd, args) && !crate::modules::command(eid, cmd, args) {
                                send!(wr, ClientboundSystemChat { content: format!("§cНеизвестная команда /{cmd}").into(), overlay: false }).await?;
                            }
                        }
                        Some(Out::Raw(list)) => {
                            for b in list {
                                wr.raw.write(crate::registries::ctx(), &b).await?;
                            }
                        }
                        Some(Out::Zone(nf)) => {
                            for pk in crate::zone::changed(eid, gm, &fx, &nf) {
                                wr.write(crate::registries::ctx(), pk).await?;
                            }
                            fx = nf;
                        }
                        Some(Out::Kick(why)) => {
                            send!(wr, azalea_protocol::packets::game::c_disconnect::ClientboundDisconnect { reason: why.into() }).await?;
                            return Err("выкинут".into());
                        }
                        Some(Out::GameMode(g)) => {
                            gm = g;
                            send!(wr, ClientboundGameEvent { event: EventType::ChangeGameMode, param: g as f32 }).await?;
                            wr.write(crate::registries::ctx(), crate::zone::abilities(gm, &fx)).await?;
                        }
                        Some(Out::Payload(ch, data)) => {
                            if let Ok(id) = modern_channel(&ch).parse() {
                                send!(wr, azalea_protocol::packets::common::c_custom_payload::ClientboundCustomPayload { identifier: id, data: data.into() }).await?;
                            }
                        }
                        None => {}
                    }
                }
                m = chat_rx.recv() => {
                    if let Ok(m) = m {
                        send!(wr, ClientboundSystemChat { content: m.into(), overlay: false }).await?;
                    }
                }
                _ = second.tick() => {
                    seconds += 1;
                    if seconds % 30 == 0 {
                        save_profile(&world, eid, &name, &mut profile, wid, pos, yaw, pitch, gm, &life);
                    }
                    let bits = world.zones.lock().unwrap().get(&eid).copied().unwrap_or(0);
                    let e = life.regen(bits & mc189_module_api::zone::NO_REGEN != 0);
                    apply!(e);
                }
                _ = keep.tick() => {
                    send!(wr, ClientboundKeepAlive { id: 1 }).await?;
                }
            }
        }
    }
    .await;
    world.outbox.lock().unwrap().remove(&eid);
    // команду роли (приставка над головой) — убрать у всех, иначе при следующем входе пришлось бы слать Remove вслепую
    world.to_all(world.style_packets(&name, uuid).into_iter().take(1).collect());
    crate::commands::modes_forget(eid);
    save_profile(&world, eid, &name, &mut profile, wid, pos, yaw, pitch, gm, &life);
    world.invs.quit(eid);
    crate::items::quit(eid);
    if let Some((owner, id)) = crate::menus::closed_by(eid) {
        crate::modules::menu_closed(&owner, eid, &id);
    }
    crate::modules::quit(eid);
    world.players.lock().unwrap().remove(&eid);
    crate::chests::close(eid);
    if let Some(b) = crate::skins::leave(eid) {
        world.payload_all(crate::skins::CHANNEL, &b);
    }
    let _ = world.events.send(Event::Leave(eid, uuid));
    world.online.fetch_sub(1, Ordering::Relaxed);
    if let Some(l) = world.join_line(&name, false) {
        let _ = world.chat.send(l);
    }
    println!("{name} вышел: {result:?}");
    Ok(())
}

/// PlayerInfoUpdate (номер 72 в 26.4.1, data26/packets.json) только с порядком: старшие роли выше (порядок по убыванию
/// у клиента — поэтому со знаком минус, как было в style_packets).
/// Пакет от клиента. Непонятный пакет не рвёт соединение (как раньше `p?`), а пишется в консоль и пропускается.
/// set_creative_mode_slot azalea (d8efbb8) читает в старом виде: в 26.x каждый компонент предмета идёт со своей длиной
/// (DataComponentPatch.DELIMITED_STREAM_CODEC), а azalea ждёт длину перед всем набором — любой предмет из творческого
/// инвентаря кикал игрока (первый живой вход 19 дек). Его разбираем сами: `creative_slot`.
pub fn decode_serverbound(name: &str, raw: &[u8]) -> Option<ServerboundGamePacket> {
    let ctx = crate::registries::ctx();
    match azalea_protocol::read::deserialize_packet::<ServerboundGamePacket>(ctx, &mut std::io::Cursor::new(raw)) {
        Ok(p) => Some(p),
        Err(e) => {
            if let azalea_protocol::read::ReadPacketError::Parse { packet_name, .. } = &*e
                && packet_name == "set_creative_mode_slot"
                && let Some(p) = creative_slot(raw)
            {
                return Some(ServerboundGamePacket::SetCreativeModeSlot(p));
            }
            println!("{name}: пропущен непонятный пакет: {e}");
            None
        }
    }
}

/// set_creative_mode_slot формата 26.x: id, слот (short), число (varint); если >0 — предмет, число компонентов с данными
/// и без, каждый с данными: тип + длина + значение. Длины снимаем и отдаём azalea обычный набор компонентов;
/// не прочёлся набор — предмет без компонентов (лучше, чем кик).
pub fn creative_slot(raw: &[u8]) -> Option<azalea_protocol::packets::game::s_set_creative_mode_slot::ServerboundSetCreativeModeSlot> {
    use azalea_buf::{AzBuf, AzBufVar};
    use azalea_protocol::packets::game::s_set_creative_mode_slot::{ServerboundSetCreativeModeSlot, UntrustedItemStack};
    let ctx = crate::registries::ctx();
    let mut c = std::io::Cursor::new(raw);
    let _id = u32::azalea_read_var(ctx, &mut c).ok()?;
    let slot_num = u16::azalea_read(ctx, &mut c).ok()?;
    let count = i32::azalea_read_var(ctx, &mut c).ok()?;
    if count <= 0 {
        return Some(ServerboundSetCreativeModeSlot { slot_num, item_stack: UntrustedItemStack::Empty });
    }
    let kind = azalea_registry::builtin::ItemKind::azalea_read(ctx, &mut c).ok()?;
    let with = u32::azalea_read_var(ctx, &mut c).ok()?;
    let without = u32::azalea_read_var(ctx, &mut c).ok()?;
    let mut plain = Vec::new();
    with.azalea_write_var(ctx, &mut plain).ok()?;
    without.azalea_write_var(ctx, &mut plain).ok()?;
    for _ in 0..with {
        let k = u32::azalea_read_var(ctx, &mut c).ok()?;
        let len = u32::azalea_read_var(ctx, &mut c).ok()? as usize;
        let p = c.position() as usize;
        let v = raw.get(p..p + len)?;
        c.set_position((p + len) as u64);
        k.azalea_write_var(ctx, &mut plain).ok()?;
        plain.extend_from_slice(v);
    }
    for _ in 0..without {
        let k = u32::azalea_read_var(ctx, &mut c).ok()?;
        k.azalea_write_var(ctx, &mut plain).ok()?;
    }
    let component_patch = azalea_registry::item::components::patch::DataComponentPatch::azalea_read(ctx, &mut std::io::Cursor::new(&plain[..]))
        .unwrap_or_default();
    Some(ServerboundSetCreativeModeSlot {
        slot_num,
        item_stack: UntrustedItemStack::Present(azalea_registry::item::ItemStackData { count, kind, component_patch }),
    })
}

pub fn list_order_packet(uuid: Uuid, order: i32) -> Vec<u8> {
    fn varint(b: &mut Vec<u8>, v: i32) {
        let mut v = v as u32;
        loop {
            if v & !0x7f == 0 {
                b.push(v as u8);
                return;
            }
            b.push((v as u8 & 0x7f) | 0x80);
            v >>= 7;
        }
    }
    let mut b = Vec::with_capacity(24);
    varint(&mut b, 72);
    b.push(1 << 6); // update_list_order
    varint(&mut b, 1);
    b.extend_from_slice(uuid.as_bytes());
    varint(&mut b, -order);
    b
}

#[cfg(test)]
mod order_tests {
    #[test]
    fn reads_back_in_azalea() {
        use azalea_buf::AzBuf;
        let u = uuid::Uuid::from_u128(0x1234);
        let b = super::list_order_packet(u, 5);
        assert_eq!(b[0], 72);
        let mut c = std::io::Cursor::new(&b[1..]);
        let p = azalea_protocol::packets::game::c_player_info_update::ClientboundPlayerInfoUpdate::azalea_read(crate::registries::ctx(), &mut c).unwrap();
        assert!(p.actions.update_list_order && !p.actions.add_player);
        assert_eq!((p.entries[0].profile.uuid, p.entries[0].list_order), (u, -5));
    }
}

/// Ячейка окна руки из UseItem/UseItemOn: основная — выбранная ячейка хотбара, вторая — 45.
fn hand_slot(h: &azalea_protocol::packets::game::s_interact::InteractionHand, held: usize) -> usize {
    match h {
        azalea_protocol::packets::game::s_interact::InteractionHand::OffHand => crate::inv::OFFHAND,
        _ => crate::inv::HOTBAR + held,
    }
}

/// Профиль: место, мир, режим, здоровье, инвентарь (номерами 1.8.9); прочие поля — как были. При выходе и раз в 30 с
/// (как save_profiles 1.8.9: сервер упал — игрок теряет не больше 30 секунд).
#[allow(clippy::too_many_arguments)]
fn save_profile(world: &World, eid: i32, name: &str, profile: &mut crate::profile::Profile, wid: u32, pos: Vec3, yaw: f32, pitch: f32, gm: u8, life: &crate::survival::Life) {
    if wid == u32::MAX {
        return; // посреди перехода между мирами — мир ещё не известен
    }
    profile.set_place(wid, pos.x, pos.y, pos.z, yaw, pitch);
    profile.set_gamemode(gm);
    profile.raw.as_object_mut().unwrap().insert("health".into(), serde_json::json!(if life.dead { crate::survival::MAX_HEALTH } else { life.health }));
    let items: Vec<(usize, i16, u8, i16)> = (0..crate::inv::SLOTS)
        .filter(|s| !world.invs.is_locked(eid, *s))
        .filter_map(|s| world.invs.get(eid, s).flatten().map(|(id, c, d)| (s, id, c, d)))
        .collect();
    profile.set_inventory(&items);
    crate::items::save_x(&world.invs, eid, profile);
    profile.save(name);
}

#[cfg(test)]
mod creative_tests {
    use azalea_buf::{AzBuf, AzBufVar};
    use azalea_protocol::packets::game::{ServerboundGamePacket, s_set_creative_mode_slot::UntrustedItemStack};
    use azalea_registry::builtin::{DataComponentKind, ItemKind};

    fn packet(components: &[(DataComponentKind, Vec<u8>)]) -> Vec<u8> {
        let ctx = crate::registries::ctx();
        let mut b = Vec::new();
        57u32.azalea_write_var(ctx, &mut b).unwrap();
        36u16.azalea_write(ctx, &mut b).unwrap();
        1i32.azalea_write_var(ctx, &mut b).unwrap();
        ItemKind::Stone.azalea_write(ctx, &mut b).unwrap();
        (components.len() as u32).azalea_write_var(ctx, &mut b).unwrap();
        0u32.azalea_write_var(ctx, &mut b).unwrap();
        for (k, v) in components {
            k.azalea_write(ctx, &mut b).unwrap();
            (v.len() as u32).azalea_write_var(ctx, &mut b).unwrap();
            b.extend_from_slice(v);
        }
        b
    }

    #[test]
    fn vanilla_26_format() {
        for comps in [vec![], vec![(DataComponentKind::MaxStackSize, vec![16u8])]] {
            let raw = packet(&comps);
            let p = super::decode_serverbound("t", &raw).expect("пакет разобран");
            let ServerboundGamePacket::SetCreativeModeSlot(p) = p else { panic!("не тот пакет") };
            assert_eq!(p.slot_num, 36);
            let UntrustedItemStack::Present(d) = p.item_stack else { panic!("пусто") };
            assert_eq!(d.kind, ItemKind::Stone);
            assert_eq!(d.count, 1);
            assert_eq!(d.component_patch.has_kind(DataComponentKind::MaxStackSize), !comps.is_empty());
        }
    }
}

/// Направление взгляда по повороту и наклону (как у игры: yaw 0 — к +z, pitch > 0 — вниз).
pub fn look_dir(yaw: f32, pitch: f32) -> [f64; 3] {
    let (y, p) = ((yaw as f64).to_radians(), (pitch as f64).to_radians());
    [-y.sin() * p.cos(), -p.sin(), y.cos() * p.cos()]
}
