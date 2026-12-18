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
}

impl World {
    pub fn new() -> Self {
        World {
            online: AtomicI32::new(0),
            next_entity: AtomicI32::new(1),
            chat: broadcast::channel(256).0,
            columns: Mutex::new(HashMap::new()),
        }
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
                Arc::new(c)
            })
            .clone()
    }
}

fn chunk_packet(world: &World, cx: i32, cz: i32, biome: u32) -> ClientboundLevelChunkWithLight {
    let col = world.column(cx, cz);
    let heights = chunk::pack_heights(&col.heights());
    // свет: небо — 15 во всех 26 секциях света (−1…24), свет блоков — пусто. Достаточно для плоского мира днём;
    // настоящий расчёт света — этап 1.
    let n = chunk::SECTIONS + 2;
    let mut sky = azalea_core::bitset::JavaBitSet::new(n);
    let mut empty_block = azalea_core::bitset::JavaBitSet::new(n);
    for i in 0..n {
        sky.set(i);
        empty_block.set(i);
    }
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
            sky_y_mask: sky.into(),
            block_y_mask: azalea_core::bitset::JavaBitSet::new(n).into(),
            empty_sky_y_mask: azalea_core::bitset::JavaBitSet::new(n).into(),
            empty_block_y_mask: empty_block.into(),
            sky_updates: Arc::new((0..n).map(|_| vec![0xffu8; 2048].into_boxed_slice()).collect::<Vec<_>>().into_boxed_slice()),
            block_updates: Arc::new(Vec::new().into_boxed_slice()),
        },
    }
}

pub async fn play(
    conn: Connection<ServerboundGamePacket, ClientboundGamePacket>,
    world: Arc<World>,
    name: String,
    _uuid: Uuid,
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
            global_pos: GlobalPos { dimension: dim.clone(), pos: BlockPos::new(0, 4, 0) },
            yaw: 0.0,
            pitch: 0.0,
        },
    )
    .await?;
    send!(wr, ClientboundGameEvent { event: EventType::WaitForLevelChunks, param: 0.0 }).await?;
    send!(wr, ClientboundSetChunkCacheCenter { x: 0, z: 0 }).await?;
    send!(wr, ClientboundChunkBatchStart).await?;
    let mut sent = 0;
    for cz in -VIEW..=VIEW {
        for cx in -VIEW..=VIEW {
            send!(wr, chunk_packet(&world, cx, cz, plains)).await?;
            sent += 1;
        }
    }
    send!(wr, ClientboundChunkBatchFinished { batch_size: sent }).await?;
    send!(
        wr,
        ClientboundPlayerPosition {
            id: 1,
            change: PositionMoveRotation {
                pos: Vec3::new(SPAWN.0, SPAWN.1, SPAWN.2),
                delta: Vec3::ZERO,
                look_direction: Default::default(),
            },
            relative: RelativeMovements::default(),
        },
    )
    .await?;

    world.online.fetch_add(1, Ordering::Relaxed);
    let _ = world.chat.send(format!("{name} зашёл"));
    println!("{name} вошёл (entity {eid}), онлайн {}", world.online());
    let mut chat_rx = world.chat.subscribe();
    let mut keep = tokio::time::interval(Duration::from_secs(10));
    let result: Result<(), Err> = async {
        loop {
            tokio::select! {
                p = rd.read(crate::registries::ctx()) => {
                    match p? {
                        ServerboundGamePacket::Chat(c) => {
                            let _ = world.chat.send(format!("<{name}> {}", c.message));
                        }
                        ServerboundGamePacket::ChatCommand(c) => {
                            send!(wr, ClientboundSystemChat { content: format!("Команда /{} пока не знаю", c.command).into(), overlay: false }).await?;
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
    world.online.fetch_sub(1, Ordering::Relaxed);
    let _ = world.chat.send(format!("{name} вышел"));
    println!("{name} вышел: {result:?}");
    Ok(())
}
