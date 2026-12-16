//! Редактор мира (как WorldEdit): выделение топориком, //set, //replace, //walls, //copy, //cut, //paste, //rotate,
//! //move, //stack, //undo, //redo, схемы //schem save|load|list|delete (папка schematics/, формат .mcs).
//! Все команды — право "edit" (схемы — "edit.schem"); проверяет Conn::command.
//!
//! Формат .mcs: b"MC189SC1" + zlib( u16 w, u16 h, u16 l, i32 ox, i32 oy, i32 oz, состояния u16 LE по y, z, x ).
//! (ox, oy, oz) — угол схемы относительно точки вставки (блок под ногами при копировании).
use crate::world::{BlockState, World, AIR};
use crate::{blocks, Conn};
use std::collections::HashMap;
use std::io::{Read, Write};

/// Топорик выделения (деревянный топор).
pub const WAND: i16 = 271;
/// Больше за раз не меняем (≈ 64 МБ на отмену).
const MAX_VOLUME: i64 = 40_000_000;
const UNDO_DEPTH: usize = 10;

/// Имена блоков 1.8.9 по id (как в игре: /give, F3).
const VANILLA: [&str; 198] = [
    "air", "stone", "grass", "dirt", "cobblestone", "planks", "sapling", "bedrock", "flowing_water", "water", "flowing_lava",
    "lava", "sand", "gravel", "gold_ore", "iron_ore", "coal_ore", "log", "leaves", "sponge", "glass", "lapis_ore",
    "lapis_block", "dispenser", "sandstone", "noteblock", "bed", "golden_rail", "detector_rail", "sticky_piston", "web",
    "tallgrass", "deadbush", "piston", "piston_head", "wool", "piston_extension", "yellow_flower", "red_flower",
    "brown_mushroom", "red_mushroom", "gold_block", "iron_block", "double_stone_slab", "stone_slab", "brick_block", "tnt",
    "bookshelf", "mossy_cobblestone", "obsidian", "torch", "fire", "mob_spawner", "oak_stairs", "chest", "redstone_wire",
    "diamond_ore", "diamond_block", "crafting_table", "wheat", "farmland", "furnace", "lit_furnace", "standing_sign",
    "wooden_door", "ladder", "rail", "stone_stairs", "wall_sign", "lever", "stone_pressure_plate", "iron_door",
    "wooden_pressure_plate", "redstone_ore", "lit_redstone_ore", "unlit_redstone_torch", "redstone_torch", "stone_button",
    "snow_layer", "ice", "snow", "cactus", "clay", "reeds", "jukebox", "fence", "pumpkin", "netherrack", "soul_sand",
    "glowstone", "portal", "lit_pumpkin", "cake", "unpowered_repeater", "powered_repeater", "stained_glass", "trapdoor",
    "monster_egg", "stonebrick", "brown_mushroom_block", "red_mushroom_block", "iron_bars", "glass_pane", "melon_block",
    "pumpkin_stem", "melon_stem", "vine", "fence_gate", "brick_stairs", "stone_brick_stairs", "mycelium", "waterlily",
    "nether_brick", "nether_brick_fence", "nether_brick_stairs", "nether_wart", "enchanting_table", "brewing_stand",
    "cauldron", "end_portal", "end_portal_frame", "end_stone", "dragon_egg", "redstone_lamp", "lit_redstone_lamp",
    "double_wooden_slab", "wooden_slab", "cocoa", "sandstone_stairs", "emerald_ore", "ender_chest", "tripwire_hook",
    "tripwire", "emerald_block", "spruce_stairs", "birch_stairs", "jungle_stairs", "command_block", "beacon",
    "cobblestone_wall", "flower_pot", "carrots", "potatoes", "wooden_button", "skull", "anvil", "trapped_chest",
    "light_weighted_pressure_plate", "heavy_weighted_pressure_plate", "unpowered_comparator", "powered_comparator",
    "daylight_detector", "redstone_block", "quartz_ore", "hopper", "quartz_block", "quartz_stairs", "activator_rail",
    "dropper", "stained_hardened_clay", "stained_glass_pane", "leaves2", "log2", "acacia_stairs", "dark_oak_stairs", "slime",
    "barrier", "iron_trapdoor", "prismarine", "sea_lantern", "hay_block", "carpet", "hardened_clay", "coal_block",
    "packed_ice", "double_plant", "standing_banner", "wall_banner", "daylight_detector_inverted", "red_sandstone",
    "red_sandstone_stairs", "double_stone_slab2", "stone_slab2", "spruce_fence_gate", "birch_fence_gate",
    "jungle_fence_gate", "dark_oak_fence_gate", "acacia_fence_gate", "spruce_fence", "birch_fence", "jungle_fence",
    "dark_oak_fence", "acacia_fence", "spruce_door", "birch_door", "jungle_door", "acacia_door", "dark_oak_door",
];
const VANILLA_STAIRS: [u16; 13] = [53, 67, 108, 109, 114, 128, 134, 135, 136, 156, 163, 164, 180];

/// "stone", "minecraft:stone", "1", "35:14", "wool:14", "tuff_bricks" → состояние.
pub fn parse_block(s: &str) -> Option<BlockState> {
    let s = s.trim().to_lowercase();
    let s = s.strip_prefix("minecraft:").unwrap_or(&s);
    let (name, meta) = match s.rsplit_once(':') {
        Some((n, m)) => (n, m.parse::<u16>().ok().filter(|m| *m < 16)?),
        None => (s, 0),
    };
    let id = match name.parse::<u16>() {
        Ok(id) => id,
        Err(_) => VANILLA.iter().position(|n| *n == name).map(|i| i as u16).or_else(|| blocks::id_by_name(name))?,
    };
    (id < 4096 && (id < 198 || blocks::get(id).is_some())).then_some(id << 4 | meta)
}

pub fn block_name(b: BlockState) -> String {
    let id = b >> 4;
    let n = VANILLA.get(id as usize).map(|s| s.to_string()).or_else(|| blocks::name(id)).unwrap_or_else(|| id.to_string());
    if b & 15 != 0 { format!("{n}:{}", b & 15) } else { n }
}

/// Поворот состояния на 90° по часовой (вид сверху): ступеньки, столбы, брёвна, кварцевая колонна, повёрнутые кубы.
pub fn rotate_state(b: BlockState) -> BlockState {
    let (id, m) = (b >> 4, b & 15);
    let kind = blocks::get(id).map(|d| d.kind);
    let m2 = if VANILLA_STAIRS.contains(&id) || kind == Some(blocks::Kind::Stairs) {
        // восток 0 → юг 2 → запад 1 → север 3 → восток 0
        let f = [2u16, 3, 1, 0][(m & 3) as usize];
        f | (m & 4)
    } else if kind == Some(blocks::Kind::Pillar) {
        match m { 1 => 2, 2 => 1, x => x }
    } else if kind == Some(blocks::Kind::Facing) {
        (m + 1) & 3
    } else if kind == Some(blocks::Kind::Gate) {
        (m & 12) | ((m + 1) & 3) // юг → запад → север → восток
    } else if kind == Some(blocks::Kind::Trapdoor) {
        (m & 12) | [3u16, 2, 0, 1][(m & 3) as usize] // север → восток → юг → запад
    } else if kind == Some(blocks::Kind::Door) {
        if m & 8 != 0 { m } else { (m & 4) | ((m + 1) & 3) } // нижняя: юг → запад → север → восток; верхняя (петли) не меняется
    } else if matches!(kind, Some(blocks::Kind::Dir | blocks::Kind::DirH | blocks::Kind::Fan)) {
        blocks::rotate_dir(m)
    } else if kind == Some(blocks::Kind::Torch) {
        // как у кнопки на стене: север 4 → восток 1 → юг 3 → запад 2 → север; стоящий (5) не меняется
        match m { 4 => 1, 1 => 3, 3 => 2, 2 => 4, x => x }
    } else if kind == Some(blocks::Kind::Button) {
        // стены: север 4 → восток 1 → юг 3 → запад 2 → север; пол/потолок и бит «нажата» (8) не меняются
        (m & 8) | match m & 7 { 4 => 1, 1 => 3, 3 => 2, 2 => 4, x => x }
    } else if id == 17 || id == 162 {
        match m & 12 { 4 => (m & 3) | 8, 8 => (m & 3) | 4, _ => m }
    } else if id == 155 {
        match m { 3 => 4, 4 => 3, x => x }
    } else {
        m
    };
    id << 4 | m2
}

#[derive(Clone)]
pub struct Clip {
    pub w: i32,
    pub h: i32,
    pub l: i32,
    /// угол относительно точки вставки
    pub off: (i32, i32, i32),
    pub data: Vec<BlockState>,
}

impl Clip {
    fn at(&self, x: i32, y: i32, z: i32) -> BlockState {
        self.data[((y * self.l + z) * self.w + x) as usize]
    }

    pub fn rotate90(&self) -> Clip {
        let (w, h, l) = (self.l, self.h, self.w);
        let mut data = vec![AIR; self.data.len()];
        for y in 0..self.h {
            for z in 0..self.l {
                for x in 0..self.w {
                    // (x, z) → (l−1−z, x)
                    let (nx, nz) = (self.l - 1 - z, x);
                    data[((y * l + nz) * w + nx) as usize] = rotate_state(self.at(x, y, z));
                }
            }
        }
        let (ox, oy, oz) = self.off;
        Clip { w, h, l, off: (-(oz + self.l - 1), oy, ox), data }
    }

    pub fn save(&self, path: &std::path::Path) -> std::io::Result<()> {
        let mut raw = Vec::with_capacity(18 + self.data.len() * 2);
        for v in [self.w as u16, self.h as u16, self.l as u16] {
            raw.extend_from_slice(&v.to_be_bytes());
        }
        for v in [self.off.0, self.off.1, self.off.2] {
            raw.extend_from_slice(&v.to_be_bytes());
        }
        for b in &self.data {
            raw.extend_from_slice(&b.to_le_bytes());
        }
        let mut e = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::default());
        e.write_all(&raw)?;
        let mut out = b"MC189SC1".to_vec();
        out.extend(e.finish()?);
        std::fs::create_dir_all(path.parent().unwrap())?;
        let tmp = path.with_extension("tmp");
        std::fs::write(&tmp, out)?;
        std::fs::rename(tmp, path)
    }

    pub fn load(path: &std::path::Path) -> Result<Clip, String> {
        let b = std::fs::read(path).map_err(|e| e.to_string())?;
        if !b.starts_with(b"MC189SC1") {
            return Err("не схема MC189".into());
        }
        let mut raw = Vec::new();
        flate2::read::ZlibDecoder::new(&b[8..]).read_to_end(&mut raw).map_err(|e| e.to_string())?;
        if raw.len() < 18 {
            return Err("обрезанный файл".into());
        }
        let u = |i: usize| u16::from_be_bytes([raw[i], raw[i + 1]]) as i32;
        let s = |i: usize| i32::from_be_bytes(raw[i..i + 4].try_into().unwrap());
        let (w, h, l) = (u(0), u(2), u(4));
        let n = (w * h * l) as usize;
        if raw.len() != 18 + n * 2 {
            return Err("размер не сходится".into());
        }
        let data = raw[18..].chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
        Ok(Clip { w, h, l, off: (s(6), s(10), s(14)), data })
    }
}

/// Чтение многих блоков без генерации куба на каждый: свой кэш кубов.
pub struct Reader<'a> {
    w: &'a World,
    cache: HashMap<(i32, i32, i32), Option<Vec<BlockState>>>,
}

impl<'a> Reader<'a> {
    pub fn new(w: &'a World) -> Self {
        Reader { w, cache: HashMap::new() }
    }
    pub fn get(&mut self, x: i32, y: i32, z: i32) -> BlockState {
        let k = (x >> 4, y >> 4, z >> 4);
        let w = self.w;
        let c = self.cache.entry(k).or_insert_with(|| w.cube(k.0, k.1, k.2, &mut None));
        c.as_ref().map_or(AIR, |c| c[(((y & 15) << 8) | ((z & 15) << 4) | (x & 15)) as usize])
    }
}

pub type Change = (i32, i32, i32, BlockState);

fn sphere_changes(center: (i32, i32, i32), radius: i32, block: BlockState, hollow: bool) -> Vec<Change> {
    if !(1..=32).contains(&radius) { return Vec::new(); }
    let mut out = Vec::new();
    for dx in -radius..=radius {
        for dy in -radius..=radius {
            for dz in -radius..=radius {
                let d = dx * dx + dy * dy + dz * dz;
                if d > radius * radius || (hollow && d <= (radius - 1) * (radius - 1)) { continue; }
                if let (Some(x), Some(y), Some(z)) = (center.0.checked_add(dx), center.1.checked_add(dy), center.2.checked_add(dz)) {
                    out.push((x, y, z, block));
                }
            }
        }
    }
    out
}

/// Состояние редактора у игрока.
#[derive(Default)]
pub struct Session {
    pub pos1: Option<(i32, i32, i32)>,
    pub pos2: Option<(i32, i32, i32)>,
    pub clip: Option<Clip>,
    pub panel_open: bool,
    pub confirm_action: Option<String>,
    pub brush: Option<(BlockState, i32)>,
    brush_last: Option<std::time::Instant>,
    undo: Vec<(usize, Vec<Change>)>,
    redo: Vec<(usize, Vec<Change>)>,
}

fn dir_vec(name: &str, yaw: f32, pitch: f32) -> Option<(i32, i32, i32)> {
    Some(match name {
        "up" | "u" | "вверх" => (0, 1, 0),
        "down" | "d" | "вниз" => (0, -1, 0),
        "north" | "n" | "север" => (0, 0, -1),
        "south" | "s" | "юг" => (0, 0, 1),
        "east" | "e" | "восток" => (1, 0, 0),
        "west" | "w" | "запад" => (-1, 0, 0),
        "me" | "" => {
            if pitch > 60.0 {
                (0, -1, 0)
            } else if pitch < -60.0 {
                (0, 1, 0)
            } else {
                [(0, 0, 1), (-1, 0, 0), (0, 0, -1), (1, 0, 0)][blocks::horizontal(yaw) as usize]
            }
        }
        _ => return None,
    })
}

fn schem_path(name: &str) -> Option<std::path::PathBuf> {
    let ok = !name.is_empty() && name.len() <= 64 && name.chars().all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-');
    ok.then(|| std::path::PathBuf::from(std::env::var("MC189_SCHEMATICS").unwrap_or_else(|_| "schematics".into())).join(format!("{name}.mcs")))
}

impl Conn {
    /// Мировые координаты точек, чтобы клиент мог нарисовать рамку в высоком мире.
    fn selection_packet(&self) -> Vec<u8> {
        let mut b = crate::proto::Buf::packet(0x3f);
        b.string("MC189|EditSel");
        for p in [self.edit.pos1, self.edit.pos2] {
            b.u8(u8::from(p.is_some()));
            if let Some((x, y, z)) = p { b.i32(x).i32(y).i32(z); }
        }
        b.take()
    }

    pub fn edit_selection_sync(&self) {
        let arr = |p: Option<(i32, i32, i32)>| p.map(|p| [p.0, p.1, p.2]);
        if let Some(p) = self.sh.players.lock().unwrap().get_mut(&self.eid) {
            p.sel = [arr(self.edit.pos1), arr(self.edit.pos2)]; // копия для модулей (ABI 13)
        }
        self.send(self.selection_packet());
    }

    /// Топорик ставит точки: редактору мира и тем, кому можно делать свои регионы.
    pub fn can_select(&self) -> bool {
        self.can("edit") || self.can("regions.claim")
    }

    pub fn edit_world_changed(&mut self) {
        self.edit.pos1 = None;
        self.edit.pos2 = None;
        self.edit.panel_open = false;
        self.edit.confirm_action = None;
        self.edit.brush = None;
        self.edit.brush_last = None;
        self.edit_selection_sync();
    }
    fn sel(&self) -> Option<((i32, i32, i32), (i32, i32, i32))> {
        let (a, b) = (self.edit.pos1?, self.edit.pos2?);
        Some(((a.0.min(b.0), a.1.min(b.1), a.2.min(b.2)), (a.0.max(b.0), a.1.max(b.1), a.2.max(b.2))))
    }

    fn feet(&self) -> (i32, i32, i32) {
        let (x, y, z) = self.cur_pos();
        (x.floor() as i32, y.floor() as i32, z.floor() as i32)
    }

    pub fn look(&self) -> (f32, f32) {
        self.sh.players.lock().unwrap().get(&self.eid).map_or((0.0, 0.0), |p| (p.yaw, p.pitch))
    }

    /// Применить изменения, запомнить для //undo.
    fn commit(&mut self, changes: Vec<Change>, what: &str) {
        if let Some((x, y, z, _)) = changes.first() {
            let mut a = [*x as f64, *y as f64, *z as f64];
            let mut b = a;
            for (x, y, z, _) in &changes {
                for (i, v) in [*x, *y, *z].into_iter().enumerate() {
                    a[i] = a[i].min(v as f64);
                    b[i] = b[i].max(v as f64);
                }
            }
            use mc189_module_api::{guard, Guard};
            if crate::modules::guard(self.eid, &Guard { act: guard::EDIT, world: self.wid as u32, at: a, from: b, ..Guard::default() }) {
                return;
            }
        }
        let n = changes.len();
        let old = crate::apply_bulk(&self.sh, self.wid, changes);
        let real = old.len();
        if real > 0 {
            self.edit.undo.push((self.wid, old));
            if self.edit.undo.len() > UNDO_DEPTH {
                self.edit.undo.remove(0);
            }
            self.edit.redo.clear();
        }
        let _ = n;
        self.msg(&format!("§d{what}: изменено блоков {real}"));
    }

    /// Кисть работает только по реальному блоку рядом с игроком; false — обычное выделение.
    pub fn edit_brush_click(&mut self, x: i32, y: i32, z: i32) -> bool {
        let Some((block, radius)) = self.edit.brush else { return false };
        let (px, py, pz) = self.cur_pos();
        let distance = (px - (x as f64 + 0.5)).powi(2) + (py + 1.62 - (y as f64 + 0.5)).powi(2) + (pz - (z as f64 + 0.5)).powi(2);
        if !distance.is_finite() || distance > 64.0 { self.msg("§cКисть: блок слишком далеко"); return true; }
        if self.sh.worlds[self.wid].lock().unwrap().get(x, y, z) == AIR { self.msg("§cКисть: наведитесь на блок"); return true; }
        let now = std::time::Instant::now();
        if self.edit.brush_last.is_some_and(|t| now.duration_since(t) < std::time::Duration::from_millis(250)) { return true; }
        self.edit.brush_last = Some(now);
        self.commit(sphere_changes((x, y, z), radius, block, false), "Кисть");
        true
    }

    /// Нажатие топориком: левая кнопка — точка 1, правая — точка 2.
    pub fn wand_click(&mut self, left: bool, x: i32, y: i32, z: i32) {
        let p = (x, y, z);
        if left { self.edit.pos1 = Some(p) } else { self.edit.pos2 = Some(p) }
        self.edit_selection_sync();
        let size = self.sel().map(|(a, b)| format!(" ({} блоков)", (b.0 - a.0 + 1) as i64 * (b.1 - a.1 + 1) as i64 * (b.2 - a.2 + 1) as i64)).unwrap_or_default();
        self.msg(&format!("§dТочка {}: {x} {y} {z}{size}", if left { 1 } else { 2 }));
    }

    /// Команды «//…» (name без первого «/»: "set", "copy"…). false — не наша.
    pub fn edit_command(&mut self, name: &str, args: &[&str]) -> bool {
        let need_sel = matches!(name, "set" | "replace" | "walls" | "copy" | "cut" | "move" | "stack" | "count" | "size" | "expand");
        if need_sel && self.sel().is_none() {
            self.msg("§cСначала выдели область: //wand, затем ЛКМ и ПКМ по углам (или //pos1, //pos2)");
            return true;
        }
        match name {
            "sphere" | "hsphere" => {
                let Some(block) = args.first().and_then(|s| parse_block(s)) else { self.msg("§c//sphere <блок> <радиус 1..32>; //hsphere — полый шар"); return true };
                let Some(radius) = args.get(1).and_then(|s| s.parse::<i32>().ok()).filter(|n| (1..=32).contains(n)) else { self.msg("§cРадиус шара: 1..32"); return true };
                self.commit(sphere_changes(self.feet(), radius, block, name == "hsphere"), if name == "sphere" { "Шар" } else { "Полый шар" });
            }
            "brush" => {
                if args.first().copied() == Some("off") {
                    self.edit.brush = None;
                    self.edit.brush_last = None;
                    self.msg("§dКисть выключена, ПКМ снова выбирает вторую точку");
                } else {
                    let Some(block) = args.first().and_then(|s| parse_block(s)) else { self.msg("§c//brush <блок> [радиус 1..5] | //brush off"); return true };
                    let radius = match args.get(1) { None => Some(2), Some(s) => s.parse::<i32>().ok().filter(|n| (1..=5).contains(n)) };
                    let Some(radius) = radius else { self.msg("§cРадиус кисти: 1..5"); return true };
                    self.edit.brush = Some((block, radius));
                    self.edit.brush_last = None;
                    self.msg(&format!("§dКисть: {}, радиус {radius}. ПКМ топориком по блоку; выключить: //brush off", block_name(block)));
                }
            }
            "wand" => {
                let slot = (self.held + 36) as i16;
                let mut item = crate::proto::Buf::default();
                item.i16(WAND).u8(1).i16(0).u8(0);
                self.send(crate::proto::Buf::packet(0x2F).i8(0).i16(slot).bytes(&item.0).take());
                self.inv.s[crate::inventory::HOTBAR + self.held] = Some((WAND, 1, 0, 0));
                self.inv_changed();
                self.msg("§dТопорик: ЛКМ по блоку — точка 1, ПКМ — точка 2");
            }
            "pos1" | "pos2" => {
                let f = self.feet();
                self.wand_click(name == "pos1", f.0, f.1, f.2);
            }
            "sel" | "desel" => {
                self.edit.pos1 = None;
                self.edit.pos2 = None;
                self.msg("§dВыделение снято");
            }
            "size" => {
                let (a, b) = self.sel().unwrap();
                self.msg(&format!("§d{a:?} … {b:?}: {}×{}×{}", b.0 - a.0 + 1, b.1 - a.1 + 1, b.2 - a.2 + 1));
            }
            "expand" => {
                let n: i32 = args.first().and_then(|s| s.parse().ok()).unwrap_or(1);
                let (yaw, pitch) = self.look();
                let Some(d) = dir_vec(args.get(1).copied().unwrap_or("me"), yaw, pitch) else { self.msg("§cНаправление: up/down/north/south/east/west/me"); return true };
                let (a, b) = self.sel().unwrap();
                let (mut a, mut b) = (a, b);
                for (i, dv) in [d.0, d.1, d.2].into_iter().enumerate() {
                    let (lo, hi) = match i { 0 => (&mut a.0, &mut b.0), 1 => (&mut a.1, &mut b.1), _ => (&mut a.2, &mut b.2) };
                    if dv > 0 { *hi += n * dv } else if dv < 0 { *lo += n * dv }
                }
                self.edit.pos1 = Some(a);
                self.edit.pos2 = Some(b);
                self.edit_command("size", &[]);
            }
            "set" | "walls" | "replace" | "count" => {
                let (a, b) = self.sel().unwrap();
                let vol = (b.0 - a.0 + 1) as i64 * (b.1 - a.1 + 1) as i64 * (b.2 - a.2 + 1) as i64;
                if vol > MAX_VOLUME {
                    self.msg(&format!("§cСлишком много: {vol} блоков (можно до {MAX_VOLUME})"));
                    return true;
                }
                let (from, to) = match name {
                    "replace" => (args.first().and_then(|s| parse_block(s)), args.get(1).and_then(|s| parse_block(s))),
                    "count" => (args.first().and_then(|s| parse_block(s)), Some(AIR)),
                    _ => (None, args.first().and_then(|s| parse_block(s))),
                };
                let Some(to) = to else {
                    self.msg(match name { "replace" => "§c//replace <что> <на что>", "count" => "§c//count <блок>", _ => "§c//set <блок> (имя, id или id:meta)" });
                    return true;
                };
                if name == "replace" && from.is_none() {
                    self.msg("§c//replace <что> <на что>: не знаю блок «что»");
                    return true;
                }
                let mut ch = Vec::new();
                let mut count = 0u64;
                {
                    let w = self.sh.worlds[self.wid].lock().unwrap();
                    let mut rd = Reader::new(&w);
                    for y in a.1..=b.1 {
                        for z in a.2..=b.2 {
                            for x in a.0..=b.0 {
                                let wall = x == a.0 || x == b.0 || z == a.2 || z == b.2;
                                match name {
                                    "walls" if !wall => continue,
                                    "replace" | "count" => {
                                        let cur = rd.get(x, y, z);
                                        let want = from.unwrap();
                                        // без meta — любой подтип
                                        let hit = if want & 15 == 0 { cur >> 4 == want >> 4 } else { cur == want };
                                        if !hit {
                                            continue;
                                        }
                                        count += 1;
                                    }
                                    _ => {}
                                }
                                ch.push((x, y, z, to));
                            }
                        }
                    }
                }
                if name == "count" {
                    self.msg(&format!("§d{}: {count}", block_name(from.unwrap())));
                } else {
                    self.commit(ch, name);
                }
            }
            "copy" | "cut" => {
                let (a, b) = self.sel().unwrap();
                let (w, h, l) = (b.0 - a.0 + 1, b.1 - a.1 + 1, b.2 - a.2 + 1);
                if w as i64 * h as i64 * l as i64 > MAX_VOLUME || w > 65535 || h > 65535 || l > 65535 {
                    self.msg("§cСлишком большая область");
                    return true;
                }
                let mut data = Vec::with_capacity((w * h * l) as usize);
                {
                    let wd = self.sh.worlds[self.wid].lock().unwrap();
                    let mut rd = Reader::new(&wd);
                    for y in a.1..=b.1 {
                        for z in a.2..=b.2 {
                            for x in a.0..=b.0 {
                                data.push(rd.get(x, y, z));
                            }
                        }
                    }
                }
                let f = self.feet();
                let solid = data.iter().filter(|&&b| b != AIR).count();
                self.edit.clip = Some(Clip { w, h, l, off: (a.0 - f.0, a.1 - f.1, a.2 - f.2), data });
                self.msg(&format!("§dСкопировано {w}×{h}×{l} ({solid} блоков). //paste — вставить относительно тебя"));
                if name == "cut" {
                    let mut ch = Vec::new();
                    for y in a.1..=b.1 {
                        for z in a.2..=b.2 {
                            for x in a.0..=b.0 {
                                ch.push((x, y, z, AIR));
                            }
                        }
                    }
                    self.commit(ch, "cut");
                }
            }
            "paste" => {
                let Some(c) = self.edit.clip.clone() else { self.msg("§cБуфер пуст: //copy или //schem load <имя>"); return true };
                let skip_air = args.contains(&"-a");
                let f = self.feet();
                let o = (f.0 + c.off.0, f.1 + c.off.1, f.2 + c.off.2);
                let mut ch = Vec::with_capacity(c.data.len());
                for y in 0..c.h {
                    for z in 0..c.l {
                        for x in 0..c.w {
                            let b = c.at(x, y, z);
                            if skip_air && b == AIR {
                                continue;
                            }
                            ch.push((o.0 + x, o.1 + y, o.2 + z, b));
                        }
                    }
                }
                if args.contains(&"-s") {
                    self.edit.pos1 = Some(o);
                    self.edit.pos2 = Some((o.0 + c.w - 1, o.1 + c.h - 1, o.2 + c.l - 1));
                }
                self.commit(ch, "paste");
            }
            "rotate" => {
                let Some(c) = self.edit.clip.take() else { self.msg("§cБуфер пуст"); return true };
                let deg: i32 = args.first().and_then(|s| s.parse().ok()).unwrap_or(90);
                if deg.rem_euclid(90) != 0 {
                    self.edit.clip = Some(c);
                    self.msg("§c//rotate 90|180|270 (−90 — против часовой)");
                    return true;
                }
                let mut c = c;
                for _ in 0..(deg.rem_euclid(360) / 90) {
                    c = c.rotate90();
                }
                self.msg(&format!("§dБуфер повёрнут на {}° по часовой: {}×{}×{}", deg.rem_euclid(360), c.w, c.h, c.l));
                self.edit.clip = Some(c);
            }
            "move" | "stack" => {
                let n: i32 = args.first().and_then(|s| s.parse().ok()).unwrap_or(1).max(1);
                let (yaw, pitch) = self.look();
                let Some(d) = dir_vec(args.get(1).copied().unwrap_or("me"), yaw, pitch) else { self.msg("§cНаправление: up/down/north/south/east/west/me"); return true };
                let (a, b) = self.sel().unwrap();
                let size = (b.0 - a.0 + 1, b.1 - a.1 + 1, b.2 - a.2 + 1);
                let vol = size.0 as i64 * size.1 as i64 * size.2 as i64;
                if vol * if name == "stack" { n as i64 + 1 } else { 2 } > MAX_VOLUME {
                    self.msg("§cСлишком много блоков");
                    return true;
                }
                let mut src = Vec::with_capacity(vol as usize);
                {
                    let w = self.sh.worlds[self.wid].lock().unwrap();
                    let mut rd = Reader::new(&w);
                    for y in a.1..=b.1 {
                        for z in a.2..=b.2 {
                            for x in a.0..=b.0 {
                                src.push((x, y, z, rd.get(x, y, z)));
                            }
                        }
                    }
                }
                let mut ch: Vec<Change> = Vec::new();
                if name == "move" {
                    let s = (d.0 * n, d.1 * n, d.2 * n);
                    // сначала очистить старое, потом поставить на новом месте (порядок важен при перекрытии)
                    ch.extend(src.iter().map(|&(x, y, z, _)| (x, y, z, AIR)));
                    ch.extend(src.iter().map(|&(x, y, z, b)| (x + s.0, y + s.1, z + s.2, b)));
                    self.edit.pos1 = Some((a.0 + s.0, a.1 + s.1, a.2 + s.2));
                    self.edit.pos2 = Some((b.0 + s.0, b.1 + s.1, b.2 + s.2));
                } else {
                    for k in 1..=n {
                        let s = (d.0 * size.0 * k, d.1 * size.1 * k, d.2 * size.2 * k);
                        ch.extend(src.iter().map(|&(x, y, z, b)| (x + s.0, y + s.1, z + s.2, b)));
                    }
                }
                self.commit(ch, name);
            }
            "undo" | "redo" => {
                let (from, to) = if name == "undo" { (&mut self.edit.undo, &mut self.edit.redo) } else { (&mut self.edit.redo, &mut self.edit.undo) };
                let Some((wid, ch)) = from.pop() else { self.msg("§cНечего"); return true };
                if wid != self.wid {
                    from.push((wid, ch));
                    self.msg("§cЭто было в другом мире");
                    return true;
                }
                // изменения записаны по порядку — откатываем с конца
                let ch: Vec<Change> = ch.into_iter().rev().collect();
                let old = crate::apply_bulk(&self.sh, wid, ch);
                let n = old.len();
                to.push((wid, old));
                self.msg(&format!("§d{name}: блоков {n}"));
            }
            "schem" | "schematic" => {
                let sub = args.first().copied().unwrap_or("");
                let path = args.get(1).and_then(|n| schem_path(n));
                match (sub, path) {
                    ("list", _) => {
                        let dir = schem_path("x").unwrap().parent().unwrap().to_path_buf();
                        let mut names: Vec<String> = std::fs::read_dir(&dir)
                            .map(|d| d.filter_map(|e| e.ok()).filter_map(|e| e.file_name().to_str()?.strip_suffix(".mcs").map(String::from)).collect())
                            .unwrap_or_default();
                        names.sort();
                        self.msg(&format!("§dСхемы ({}): {}", names.len(), names.join(", ")));
                    }
                    ("save", Some(p)) => match &self.edit.clip {
                        Some(c) => match c.save(&p) {
                            Ok(()) => self.msg(&format!("§dСохранено: {} ({}×{}×{})", args[1], c.w, c.h, c.l)),
                            Err(e) => self.msg(&format!("§cНе сохранить: {e}")),
                        },
                        None => self.msg("§cБуфер пуст: сначала //copy"),
                    },
                    ("load", Some(p)) => match Clip::load(&p) {
                        Ok(c) => {
                            self.msg(&format!("§dЗагружено в буфер: {} ({}×{}×{}). //paste — вставить (-a без воздуха), //rotate — повернуть", args[1], c.w, c.h, c.l));
                            self.edit.clip = Some(c);
                        }
                        Err(e) => self.msg(&format!("§cНе загрузить: {e}")),
                    },
                    ("delete", Some(p)) => match std::fs::remove_file(&p) {
                        Ok(()) => self.msg(&format!("§dУдалено: {}", args[1])),
                        Err(e) => self.msg(&format!("§cНе удалить: {e}")),
                    },
                    _ => self.msg("§c//schem list | save <имя> | load <имя> | delete <имя> (имя: латиница, цифры, _ -)"),
                }
            }
            "help" | "" => {
                for l in [
                    "§d//wand §7— топорик (ЛКМ точка 1, ПКМ точка 2); §d//pos1 //pos2 §7— по ногам; §d//sel §7— снять; §d//size",
                    "§d//expand <n> [направление] §7— расширить выделение",
                    "§d//brush <блок> [1..5] §7— кисть топориком, ПКМ; §d//brush off §7— выключить",
                    "§d//sphere <блок> <радиус> §7| §d//hsphere <блок> <радиус> §7— шар или оболочка вокруг ног",
                    "§d//set <блок> §7| §d//walls <блок> §7| §d//replace <что> <на что> §7| §d//count <блок>",
                    "§d//copy §7| §d//cut §7| §d//paste [-a без воздуха] [-s выделить] §7| §d//rotate 90|180|270",
                    "§d//move <n> [напр.] §7| §d//stack <n> [напр.] §7| §d//undo §7| §d//redo",
                    "§d//schem list | save <имя> | load <имя> | delete <имя>",
                    "§7Блок: имя (stone, wool:14, tuff_bricks), id или id:meta. Направление: up/down/north/south/east/west/me",
                ] {
                    self.msg(l);
                }
            }
            _ => return false,
        }
        self.edit_selection_sync();
        true
    }
}

#[cfg(test)]
mod brush_tests {
    use super::*;
    #[test]
    fn sphere_is_bounded_and_handles_extreme_coordinates() {
        let sphere = sphere_changes((0, 0, 0), 2, 16, false);
        assert_eq!(sphere.len(), 33);
        assert!(sphere.iter().all(|&(x,y,z,b)| x*x + y*y + z*z <= 4 && b == 16));
        assert!(sphere_changes((0, 0, 0), 33, 16, false).is_empty());
        assert!(sphere_changes((i32::MAX, 0, 0), 1, 16, false).len() < 7);
        let shell = sphere_changes((0, 0, 0), 2, 16, true);
        assert_eq!(shell.len(), 26);
        assert!(!shell.iter().any(|&(x,y,z,_)| (x,y,z) == (0,0,0)));
    }
}
