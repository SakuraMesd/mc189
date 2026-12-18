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
        c_add_entity::ClientboundAddEntity,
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
    columns: Mutex<HashMap<(i32, i32), Arc<Column>>>,
    /// изменённые кубы с диска (`MC26_WORLD`, по умолчанию папка `world26`); нет папки — чистый плоский мир
    store: crate::world::Store,
    /// точка появления: `spawn.json` в папке мира (как у SAO) или (0.5, 4, 0.5)
    pub spawn: (f64, f64, f64, f32),
    /// имя состояния → номер (кэш справочника; неизвестные — в `unknown`)
    ids: Mutex<HashMap<String, chunk::State>>,
    unknown: Mutex<HashMap<String, u64>>,
    /// кто в мире: номер сущности → ник, uuid, где стоит (видят друг друга)
    players: Mutex<HashMap<i32, Seen>>,
    events: broadcast::Sender<Event>,
    /// посчитанный свет колонок (сбрасывается правкой блоков рядом — этап «ломать/ставить»)
    lights: Mutex<HashMap<(i32, i32), Arc<crate::light::Light>>>,
}

/// Что другие знают об игроке.
#[derive(Clone, Debug)]
pub struct Seen {
    pub name: String,
    pub uuid: Uuid,
    pub pos: Vec3,
    pub yaw: f32,
    pub pitch: f32,
}

/// События между соединениями игроков.
#[derive(Clone, Debug)]
pub enum Event {
    Join(i32, Seen),
    Move(i32, Vec3, f32, f32, bool),
    Leave(i32, Uuid),
}

fn angle(deg: f32) -> i8 {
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
            columns: Mutex::new(HashMap::new()),
            store: crate::world::Store::load(&dir),
            spawn,
            ids: Mutex::new(HashMap::new()),
            unknown: Mutex::new(HashMap::new()),
            players: Mutex::new(HashMap::new()),
            events: broadcast::channel(1024).0,
            lights: Mutex::new(HashMap::new()),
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
    pub fn online(&self) -> i32 {
        self.online.load(Ordering::Relaxed)
    }
    /// Колонка мира: пока — плоский мир SAO точь-в-точь (docs/SAO-MODE.md §2: y=0 коренная порода, 1–2 земля, 3 трава,
    /// ниже 0 — воздух), потом — перенесённые кубы мира поверх него.
    pub fn column(&self, cx: i32, cz: i32) -> Arc<Column> {
        self.columns
            .lock()
            .unwrap()
            .entry((cx, cz))
            .or_insert_with(|| {
                let mut c = Column::empty();
                for z in 0..16 {
                    for x in 0..16 {
                        c.set(x, 0, z, BEDROCK);
                        c.set(x, 1, z, DIRT);
                        c.set(x, 2, z, DIRT);
                        c.set(x, 3, z, GRASS);
                    }
                }
                // изменённые кубы заменяют сгенерированные целиком (как в server/src/world.rs)
                for cy in crate::world::CY_MIN..=crate::world::CY_MAX {
                    let Some(cube) = self.store.cubes.get(&(cx, cy, cz)) else { continue };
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
    /// Заранее посчитать колонки и свет вокруг точки появления (в фоне при запуске) — первый вход без ожидания.
    pub fn warm(&self) {
        let (sx, sz) = (self.spawn.0.floor() as i32 >> 4, self.spawn.2.floor() as i32 >> 4);
        let t = std::time::Instant::now();
        for dz in -VIEW..=VIEW {
            for dx in -VIEW..=VIEW {
                let _ = chunk_packet(self, sx + dx, sz + dz, 0);
            }
        }
        println!("прогрев: {} чанков вокруг точки появления за {} мс", (2 * VIEW + 1).pow(2), t.elapsed().as_millis());
    }
}

fn chunk_packet(world: &World, cx: i32, cz: i32, biome: u32) -> ClientboundLevelChunkWithLight {
    let col = world.column(cx, cz);
    let heights = chunk::pack_heights(&col.heights());
    // свет — по-настоящему, по колонкам 3×3 вокруг (light.rs, данные света у самой игры)
    let cached = world.lights.lock().unwrap().get(&(cx, cz)).cloned();
    let light = cached.unwrap_or_else(|| {
        let near: Vec<Arc<Column>> = (-1..=1).flat_map(|dz| (-1..=1).map(move |dx| (dx, dz))).map(|(dx, dz)| world.column(cx + dx, cz + dz)).collect();
        let cols: [&Column; 9] = std::array::from_fn(|i| near[i].as_ref());
        let l = Arc::new(crate::light::compute(&cols, crate::light::props()));
        world.lights.lock().unwrap().insert((cx, cz), l.clone());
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
            block_entities: Vec::new(),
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
        // ближние — первыми
        let mut want: Vec<(i32, i32)> = (-VIEW..=VIEW)
            .flat_map(|dz| (-VIEW..=VIEW).map(move |dx| (c.0 + dx, c.1 + dz)))
            .filter(|p| !self.sent.contains(p))
            .collect();
        want.sort_by_key(|p| (p.0 - c.0).pow(2) + (p.1 - c.1).pow(2));
        if want.is_empty() {
            return Ok(());
        }
        send!(wr, ClientboundChunkBatchStart).await?;
        for &p in &want {
            send!(wr, chunk_packet(world, p.0, p.1, biome)).await?;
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
    let dim: azalea_core::identifier::Identifier = "minecraft:overworld".parse().unwrap();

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
                game_type: GameMode::Creative,
                previous_game_type: OptionalGameType(None),
                is_flat: true,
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
                pos: BlockPos::new(world.spawn.0.floor() as i32, world.spawn.1.floor() as i32, world.spawn.2.floor() as i32),
            },
            yaw: world.spawn.3,
            pitch: 0.0,
        },
    )
    .await?;
    send!(wr, ClientboundGameEvent { event: EventType::WaitForLevelChunks, param: 0.0 }).await?;
    // чанки вокруг игрока: при переходе в другой чанк — досылка новых и забывание дальних (`View`)
    let mut view = View::default();
    let at = (world.spawn.0.floor() as i32 >> 4, world.spawn.2.floor() as i32 >> 4);
    view.move_to(&mut wr, &world, at, plains).await?;
    send!(
        wr,
        ClientboundPlayerPosition {
            id: 1,
            change: PositionMoveRotation {
                pos: Vec3::new(world.spawn.0, world.spawn.1, world.spawn.2),
                delta: Vec3::ZERO,
                look_direction: azalea_entity::LookDirection::new(world.spawn.3, 0.0),
            },
            relative: RelativeMovements::default(),
        },
    )
    .await?;

    world.online.fetch_add(1, Ordering::Relaxed);
    let me = Seen { name: name.clone(), uuid, pos: Vec3::new(world.spawn.0, world.spawn.1, world.spawn.2), yaw: world.spawn.3, pitch: 0.0 };
    // подписка до объявления о себе — ни одно событие о других не потеряется
    let mut ev_rx = world.events.subscribe();
    let mut chat_rx = world.chat.subscribe();
    let others: Vec<(i32, Seen)> = {
        let mut ps = world.players.lock().unwrap();
        ps.insert(eid, me.clone());
        ps.iter().map(|(&k, v)| (k, v.clone())).collect()
    };
    // список игроков (Tab): все, включая себя; фигуры — все, кроме себя
    send!(wr, info_add(others.iter().map(|(_, s)| s))).await?;
    for (oid, o) in others.iter().filter(|(k, _)| *k != eid) {
        send!(wr, add_player(*oid, o)).await?;
    }
    let _ = world.events.send(Event::Join(eid, me.clone()));
    let _ = world.chat.send(format!("{name} зашёл"));
    println!("{name} вошёл (entity {eid}), онлайн {}", world.online());
    let mut keep = tokio::time::interval(Duration::from_secs(10));
    let (mut pos, mut yaw, mut pitch) = (me.pos, me.yaw, me.pitch);
    let result: Result<(), Err> = async {
        loop {
            tokio::select! {
                p = rd.read(crate::registries::ctx()) => {
                    let mut moved = None;
                    match p? {
                        ServerboundGamePacket::Chat(c) => {
                            let _ = world.chat.send(format!("<{name}> {}", c.message));
                        }
                        ServerboundGamePacket::MovePlayerPos(m) => moved = Some((m.pos, yaw, pitch, m.flags.on_ground)),
                        ServerboundGamePacket::MovePlayerPosRot(m) => moved = Some((m.pos, m.look_direction.y_rot(), m.look_direction.x_rot(), m.flags.on_ground)),
                        ServerboundGamePacket::MovePlayerRot(m) => moved = Some((pos, m.look_direction.y_rot(), m.look_direction.x_rot(), m.flags.on_ground)),
                        ServerboundGamePacket::ChatCommand(c) => {
                            send!(wr, ClientboundSystemChat { content: format!("Команда /{} пока не знаю", c.command).into(), overlay: false }).await?;
                        }
                        _ => {}
                    }
                    if let Some((p2, y2, x2, ground)) = moved {
                        (pos, yaw, pitch) = (p2, y2, x2);
                        view.move_to(&mut wr, &world, (pos.x.floor() as i32 >> 4, pos.z.floor() as i32 >> 4), plains).await?;
                        if let Some(s) = world.players.lock().unwrap().get_mut(&eid) {
                            (s.pos, s.yaw, s.pitch) = (pos, yaw, pitch);
                        }
                        let _ = world.events.send(Event::Move(eid, pos, yaw, pitch, ground));
                    }
                }
                e = ev_rx.recv() => {
                    match e {
                        Ok(Event::Join(oid, o)) if oid != eid => {
                            send!(wr, info_add(std::iter::once(&o))).await?;
                            send!(wr, add_player(oid, &o)).await?;
                        }
                        Ok(Event::Move(oid, p, y, x, ground)) if oid != eid => {
                            send!(wr, ClientboundTeleportEntity {
                                id: azalea_core::entity_id::MinecraftEntityId(oid),
                                change: PositionMoveRotation { pos: p, delta: Vec3::ZERO, look_direction: azalea_entity::LookDirection::new(y, x) },
                                relative: RelativeMovements::default(),
                                on_ground: ground,
                            }).await?;
                            send!(wr, ClientboundRotateHead { entity_id: azalea_core::entity_id::MinecraftEntityId(oid), y_head_rot: angle(y) }).await?;
                        }
                        Ok(Event::Leave(oid, ou)) if oid != eid => {
                            send!(wr, ClientboundRemoveEntities { entity_ids: vec![azalea_core::entity_id::MinecraftEntityId(oid)] }).await?;
                            send!(wr, ClientboundPlayerInfoRemove { profile_ids: vec![ou] }).await?;
                        }
                        _ => {}
                    }
                }
                m = chat_rx.recv() => {
                    if let Ok(m) = m {
                        send!(wr, ClientboundSystemChat { content: m.into(), overlay: false }).await?;
                    }
                }
                _ = keep.tick() => {
                    send!(wr, ClientboundKeepAlive { id: 1 }).await?;
                }
            }
        }
    }
    .await;
    world.players.lock().unwrap().remove(&eid);
    let _ = world.events.send(Event::Leave(eid, uuid));
    world.online.fetch_sub(1, Ordering::Relaxed);
    let _ = world.chat.send(format!("{name} вышел"));
    println!("{name} вышел: {result:?}");
    Ok(())
}
