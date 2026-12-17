//! API модулей сервера MC189.
//!
//! Модуль — динамическая библиотека (`crate-type = ["cdylib"]`: `.so` на Linux, `.dll` на Windows) в папке `module/`
//! рядом с сервером. Сервер грузит её без пересборки ядра; заменить файл и `module reload` в консоли — можно на ходу.
//! Между сервером и модулем — только C-интерфейс ([`Host`], [`ModuleVTable`]), поэтому модуль не обязан собираться
//! той же версией Rust, что и сервер.
//!
//! Модуль пишется так (полный пример — `modules/hello`):
//! ```ignore
//! use mc189_module_api::*;
//! #[derive(Default)]
//! struct Hello;
//! impl Module for Hello {
//!     fn enable(&self, s: &Server) { s.register_command("hello", "поздороваться"); }
//!     fn command(&self, s: &Server, player: Player, name: &str, _args: &str) -> bool {
//!         if name != "hello" { return false; }
//!         s.send_message(player, "§aПривет!");
//!         true
//!     }
//! }
//! module!(Hello, "hello", "0.1.0");
//! ```
//! Обработчики зовутся из разных потоков одновременно: своё состояние держите в `Mutex`/атомиках.

use std::ffi::c_void;

/// Версия C-интерфейса. Сервер не грузит модуль с другой версией.
/// 2 — добавлены (только в конец таблиц): raycast, урон, звук, ячейки инвентаря, сведения об игроке, права,
/// строка над хотбаром; события use_item и plugin_message.
/// 3 — добавлены (в конец Host): send_plugin (пакет 0x3F игроку), play_sound_to (звук одному игроку),
/// client_y_base (сдвиг высокого мира у клиента).
/// 4 — лобби (docs/LOBBY.md): виртуальные сущности (голограммы, НПС, витрины) — entity_set/entity_remove,
/// меню-сундуки — menu_open/menu_close, команда от имени игрока/консоли — run_command; события entity_click,
/// menu_click, menu_closed, tick (20 раз в секунду). Сервер с ABI 4 грузит и модули ABI 3 (без новых событий).
pub const ABI: u32 = 13;
/// 8 — головы с картинкой (docs/HEADS.md): give_head; в меню-сундуке (menu_open) у ячейки поле "head": хэш текстуры.
/// 9 — HTTP (docs/DOT-STUDIO.md): запросы /studio/* на порт сервера — модулю (событие http), ответ — http_reply,
/// можно позже и из другого обработчика (до 30 с).
/// 10 — закреплённые предметы хотбара (docs/LOBBY-ITEMS.md): lock_items, locked_at.
/// 11 — какая голова в ячейке: head_at; у стойки (entity_set, тип stand) у вещей поля "head" и "fit" (docs/STANDS.md).
/// 12 — роли (docs/ROLES.md): roles_set — права и вид ников всех игроков от модуля ролей, roles_info — известные права, операторы.
/// 13 — регионы (docs/REGIONS.md): событие guard — разрешить ли действие игрока; zone_set — что действует на игрока в зоне,
/// zone_bits — её запреты (оружию), selection / selection_set — выделение редактора мира.
/// Самая старая версия модулей, которую сервер ещё грузит.
pub const ABI_MIN: u32 = 3;

/// Миры планет (docs/PLANETS-V3.md): планета ранга r (0 — Гея … 8 — Нексус) — мир PLANET_BASE + r; всего PLANET_COUNT.
/// Миры планет плоские и замкнуты по X и Z (период 2560…5120, кратен 512): координаты можно давать любые, сервер замкнёт.
/// ABI не меняется: номер мира — тот же u32 в get_block/set_block/Pos.world.
pub const PLANET_BASE: u32 = 3;
pub const PLANET_COUNT: u32 = 9;

/// Строка UTF-8 (указатель + длина), живёт только во время вызова.
#[repr(C)]
#[derive(Clone, Copy)]
pub struct Str {
    pub ptr: *const u8,
    pub len: usize,
}

impl Str {
    pub fn new(s: &str) -> Str {
        Str { ptr: s.as_ptr(), len: s.len() }
    }
    /// # Safety
    /// ptr/len должны указывать на живые байты UTF-8.
    pub unsafe fn as_str<'a>(self) -> &'a str {
        if self.ptr.is_null() {
            return "";
        }
        std::str::from_utf8(std::slice::from_raw_parts(self.ptr, self.len)).unwrap_or("")
    }
}

/// Положение игрока: мир (0 — Земля, 1 — космос, 2 — мир построек) и мировые координаты.
#[repr(C)]
#[derive(Clone, Copy, Default, Debug)]
pub struct Pos {
    pub world: u32,
    pub x: f64,
    pub y: f64,
    pub z: f64,
    pub yaw: f32,
    pub pitch: f32,
}

/// Предмет в ячейке: id (−1 — пусто), количество, урон/вариант (у оружия модуля — патроны в магазине).
#[repr(C)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Item {
    pub id: i16,
    pub count: u8,
    pub damage: i16,
}

impl Item {
    pub const EMPTY: Item = Item { id: -1, count: 0, damage: 0 };
    pub fn new(id: i16, count: u8, damage: i16) -> Item {
        Item { id, count, damage }
    }
    pub fn is_empty(&self) -> bool {
        self.id <= 0 || self.count == 0
    }
}

/// Сведения об игроке (ABI 2).
#[repr(C)]
#[derive(Clone, Copy, Default, Debug)]
pub struct PlayerInfo {
    /// 0 выживание, 1 творческий, 2 приключение, 3 наблюдатель
    pub gamemode: u8,
    pub sneaking: bool,
    /// выбранная ячейка хотбара 0..8 (ячейка окна = 36 + held)
    pub held: u8,
    pub health: f32,
    pub max_health: f32,
}

/// Попадание луча (ABI 2): kind 0 — ничего, 1 — блок, 2 — игрок.
#[repr(C)]
#[derive(Clone, Copy, Default, Debug)]
pub struct Hit {
    pub kind: u32,
    /// игрок (kind 2)
    pub player: i32,
    /// в голову (kind 2)
    pub head: bool,
    /// точка попадания и расстояние от начала луча
    pub x: f64,
    pub y: f64,
    pub z: f64,
    pub dist: f64,
    /// блок (kind 1): координаты и состояние id << 4 | meta
    pub bx: i32,
    pub by: i32,
    pub bz: i32,
    pub block: u32,
}

impl Hit {
    pub const NONE: u32 = 0;
    pub const BLOCK: u32 = 1;
    pub const PLAYER: u32 = 2;
}

/// Как игрок использовал предмет в руке (событие use_item, ABI 2).
pub mod use_kind {
    /// ПКМ (в воздух или по блоку; при зажатой кнопке клиент 1.8.9 повторяет раз в 4 тика)
    pub const RIGHT: u32 = 1;
    /// Q — выбросить (true из обработчика — не выбрасывать)
    pub const DROP: u32 = 2;
}

/// Вопрос ядра «можно ли» (событие guard, ABI 13). Ломать и ставить — по-прежнему block_break и block_place.
#[repr(C)]
#[derive(Clone, Copy)]
pub struct Guard {
    /// guard::*
    pub act: u32,
    pub world: u32,
    /// где: блок, игрок; у MOVE и TELEPORT — куда; у EDIT — меньший угол
    pub at: [f64; 3],
    /// MOVE и TELEPORT — откуда; у EDIT — больший угол
    pub from: [f64; 3],
    /// состояние блока (id << 4 | meta), id предмета; у MOVE и TELEPORT — мир, откуда
    pub what: i32,
    /// команда целиком без «/»; у TELEPORT — чем: "tp", "spawn"
    pub text: Str,
}

impl Default for Guard {
    fn default() -> Self {
        Guard { act: 0, world: 0, at: [0.0; 3], from: [0.0; 3], what: 0, text: Str::new("") }
    }
}

/// Что игрок хочет сделать (Guard::act).
pub mod guard {
    /// дверь, калитка, люк, кнопка, рычаг и прочее, что отвечает на ПКМ
    pub const USE: u32 = 1;
    /// открыть сундук, бочку, печь
    pub const CHEST: u32 = 2;
    /// верстак, стол ремонта (наковальня)
    pub const WORK: u32 = 3;
    /// выбросить предмет
    pub const DROP: u32 = 4;
    /// подобрать предмет
    pub const PICKUP: u32 = 5;
    /// шаг в другой блок
    pub const MOVE: u32 = 6;
    /// телепорт своей командой
    pub const TELEPORT: u32 = 7;
    /// команда
    pub const COMMAND: u32 = 8;
    /// правка редактором мира: рамка изменённых блоков
    pub const EDIT: u32 = 9;
    /// нажать на НПС, голограмму, витрину
    pub const ENTITY: u32 = 10;
}

/// Запреты и защита зоны (поле "bits" в zone_set, ответ zone_bits).
pub mod zone {
    /// никакой урон не проходит
    pub const GOD: u64 = 1;
    pub const NO_FALL: u64 = 2;
    /// здоровье само не восстанавливается
    pub const NO_REGEN: u64 = 4;
    pub const NO_PVP: u64 = 8;
    pub const NO_SHOOT: u64 = 16;
    /// вещи при смерти остаются
    pub const KEEP_INV: u64 = 32;
    /// не видит чат других игроков
    pub const DEAF: u64 = 64;
    /// навыки не растут
    pub const NO_XP: u64 = 128;
}

/// Функции сервера для модуля. `ctx` — контекст этого модуля, передавать первым аргументом.
#[repr(C)]
pub struct Host {
    pub abi: u32,
    pub ctx: *mut c_void,
    pub log: extern "C" fn(*mut c_void, Str),
    pub broadcast: extern "C" fn(*mut c_void, Str),
    pub send_message: extern "C" fn(*mut c_void, i32, Str) -> bool,
    /// имя игрока в буфер, возвращает длину (0 — нет такого)
    pub player_name: extern "C" fn(*mut c_void, i32, *mut u8, usize) -> usize,
    pub player_pos: extern "C" fn(*mut c_void, i32, *mut Pos) -> bool,
    /// id игроков онлайн в буфер, возвращает сколько всего
    pub players: extern "C" fn(*mut c_void, *mut i32, usize) -> usize,
    /// id игрока по нику (без учёта регистра), -1 — нет
    pub find_player: extern "C" fn(*mut c_void, Str) -> i32,
    /// блок: id << 4 | meta (как в 1.8.9)
    pub get_block: extern "C" fn(*mut c_void, u32, i32, i32, i32) -> u32,
    pub set_block: extern "C" fn(*mut c_void, u32, i32, i32, i32, u32) -> bool,
    pub register_command: extern "C" fn(*mut c_void, Str, Str),
    // ---------- ABI 2 ----------
    /// сведения об игроке, false — нет такого
    pub player_info: extern "C" fn(*mut c_void, i32, *mut PlayerInfo) -> bool,
    /// есть ли право (perms.json; операторы — все права)
    pub has_perm: extern "C" fn(*mut c_void, i32, Str) -> bool,
    /// строка над хотбаром (action bar)
    pub action_bar: extern "C" fn(*mut c_void, i32, Str) -> bool,
    /// ячейка окна игрока 0..44 (36..44 — хотбар), false — нет игрока/ячейки
    pub get_slot: extern "C" fn(*mut c_void, i32, i32, *mut Item) -> bool,
    /// записать ячейку, если сейчас там предмет с id expect (−1 — пусто, i32::MIN — не проверять); false — не записано
    pub set_slot: extern "C" fn(*mut c_void, i32, i32, i32, Item) -> bool,
    /// урон игроку (только в выживании; применяется на следующем пакете игрока, ≤ 50 мс), why — «застрелен …»
    pub damage_player: extern "C" fn(*mut c_void, i32, f32, Str) -> bool,
    /// звук всем в мире в радиусе (блоков): имя звука 1.8.9 / ресурс-пака, громкость, высота 0.5..2
    pub play_sound: extern "C" fn(*mut c_void, u32, f64, f64, f64, Str, f32, f32, f64),
    /// луч из (x,y,z) по направлению (dx,dy,dz) на max блоков: блоки (кроме проходимых — трава, вода, факелы…) и игроки
    /// (кроме except; наблюдатели и мёртвые не в счёт). Возвращает kind.
    pub raycast: extern "C" fn(*mut c_void, u32, f64, f64, f64, f64, f64, f64, f64, i32, *mut Hit) -> u32,
    // ---------- ABI 3 ----------
    /// пакет 0x3F (plugin message) одному игроку: канал (до 20 символов), данные (до 32767 байт); false — нет игрока
    pub send_plugin: extern "C" fn(*mut c_void, i32, Str, *const u8, usize) -> bool,
    /// звук только этому игроку, точка в мировых координатах (мир не проверяется), громкость, высота 0.5..2
    pub play_sound_to: extern "C" fn(*mut c_void, i32, f64, f64, f64, Str, f32, f32) -> bool,
    /// мировой Y, который у клиента игрока стоит на y = 0 (высокий мир: клиентский y = мировой − это); false — нет игрока
    pub client_y_base: extern "C" fn(*mut c_void, i32, *mut i32) -> bool,
    // ---------- ABI 4 ----------
    /// создать (handle 0) или заменить сущность описанием JSON (docs/LOBBY.md §2); вернёт handle, 0 — ошибка (в журнал)
    pub entity_set: extern "C" fn(*mut c_void, u32, Str) -> u32,
    /// убрать сущность этого модуля
    pub entity_remove: extern "C" fn(*mut c_void, u32) -> bool,
    /// открыть игроку меню-сундук (JSON, docs/LOBBY.md §3); то же id уже открыто — только обновить ячейки
    pub menu_open: extern "C" fn(*mut c_void, i32, Str) -> bool,
    /// закрыть меню этого модуля у игрока
    pub menu_close: extern "C" fn(*mut c_void, i32) -> bool,
    /// выполнить команду (без «/») от имени игрока или консоли (player −1): ядро и модули, как будто введена
    pub run_command: extern "C" fn(*mut c_void, i32, Str) -> bool,
    // ---------- ABI 5 ----------
    /// временный скин игрока для всех (MC189|Skin: u8 модель, u16 + PNG скина, u16 + PNG плаща); пусто — вернуть свой
    pub set_skin: extern "C" fn(*mut c_void, i32, *const u8, usize) -> bool,
    /// ник над головой игрока виден другим (false — скрыт у всех)
    pub set_nametag: extern "C" fn(*mut c_void, i32, bool) -> bool,
    // ---------- ABI 6 ----------
    /// попадания пуль разбирает этот модуль (bullet_hit), урона от них нет; false — как обычно
    pub claim_hits: extern "C" fn(*mut c_void, bool),
    /// оружие докладывает попадание: стрелок, куда; true — разбирает другой модуль, урон не наносить
    pub report_hit: extern "C" fn(*mut c_void, i32, *const Hit) -> bool,
    /// рамка игрока для лучей и пуль: n коробок по 6 чисел (x0, y0, z0, x1, y1, z1 от ног); 0 — обычная
    pub set_hitbox: extern "C" fn(*mut c_void, i32, *const f64, usize) -> bool,
    // ---------- ABI 7 ----------
    /// молча сделать с игроком: 0 — вылечить (a — сколько, 0 — всё), 1 — очистить инвентарь, 2 — режим игры a,
    /// 3 — в точку a b c его мира, 4 — бессмертие (a ≠ 0: здоровье не ниже 1)
    pub player_op: extern "C" fn(*mut c_void, i32, u32, f64, f64, f64) -> bool,
    // ---------- ABI 8 ----------
    /// голова с картинкой (хэш текстуры textures.minecraft.net, название, сколько) — в инвентарь; false — нет места или хэш плохой
    pub give_head: extern "C" fn(*mut c_void, i32, Str, Str, u8) -> bool,
    // ---------- ABI 9 ----------
    /// ответ на HTTP-запрос: номер, код, тип содержимого, тело; false — запроса уже нет (истёк или отвечен)
    pub http_reply: extern "C" fn(*mut c_void, u64, u16, Str, *const u8, usize) -> bool,
    // ---------- ABI 10 ----------
    /// закреплённые предметы хотбара: игрок, JSON-список; пустой — снять
    pub lock_items: extern "C" fn(*mut c_void, i32, Str) -> bool,
    /// номер закреплённого предмета в ячейке окна; −1 — не закреплённый
    pub locked_at: extern "C" fn(*mut c_void, i32, i32) -> i32,
    // ---------- ABI 11 ----------
    /// голова с картинкой в ячейке инвентаря: «хэш\nназвание» в буфер, ответ — длина; 0 — там не она
    pub head_at: extern "C" fn(*mut c_void, i32, i32, *mut u8, usize) -> usize,
    // ---------- ABI 12 ----------
    /// права и вид ников от модуля ролей, JSON (docs/ROLES.md §5); пустая строка — снять; false — не JSON
    pub roles_set: extern "C" fn(*mut c_void, Str) -> bool,
    /// известные права, операторы, прежние группы, команды модулей — JSON в буфер; ответ — полная длина (буфер мал — позвать снова)
    pub roles_info: extern "C" fn(*mut c_void, *mut u8, usize) -> usize,
    // ---------- ABI 13 ----------
    /// что действует на игрока там, где он стоит, JSON (docs/REGIONS.md §6); пустая строка — ничего
    pub zone_set: extern "C" fn(*mut c_void, i32, Str) -> bool,
    /// запреты зоны, где стоит игрок (zone::*)
    pub zone_bits: extern "C" fn(*mut c_void, i32) -> u64,
    /// выделение редактора мира: x1 y1 z1 x2 y2 z2; false — выделено не всё
    pub selection: extern "C" fn(*mut c_void, i32, *mut i32) -> bool,
    /// поставить выделение: точка 1, точка 2 — по 3 числа; null — оставить прежнюю
    pub selection_set: extern "C" fn(*mut c_void, i32, *const i32, *const i32) -> bool,
    /// надпись на весь экран: крупно, мельче под ней, сколько тиков держать
    pub title: extern "C" fn(*mut c_void, i32, Str, Str, i32) -> bool,
}

/// Таблица модуля: её возвращает экспорт `mc189_module`. Обработчики событий: true у chat/block_* — отменить действие,
/// true у command — команда обработана.
#[repr(C)]
pub struct ModuleVTable {
    pub abi: u32,
    pub id: Str,
    pub version: Str,
    pub state: *mut c_void,
    pub enable: extern "C" fn(*mut c_void, *const Host),
    pub disable: extern "C" fn(*mut c_void),
    pub drop: extern "C" fn(*mut c_void),
    pub command: extern "C" fn(*mut c_void, i32, Str, Str) -> bool,
    pub join: extern "C" fn(*mut c_void, i32),
    pub quit: extern "C" fn(*mut c_void, i32),
    pub chat: extern "C" fn(*mut c_void, i32, Str) -> bool,
    pub block_break: extern "C" fn(*mut c_void, i32, u32, i32, i32, i32, u32) -> bool,
    pub block_place: extern "C" fn(*mut c_void, i32, u32, i32, i32, i32, u32) -> bool,
    // ---------- ABI 2 ----------
    /// предмет в руке использован (use_kind): игрок, вид, ячейка окна, предмет; true — модуль забрал действие
    pub use_item: extern "C" fn(*mut c_void, i32, u32, i32, Item) -> bool,
    /// пакет 0x17 со своим каналом (не из ядра): игрок, канал, данные; true — обработан
    pub plugin_message: extern "C" fn(*mut c_void, i32, Str, *const u8, usize) -> bool,
    // ---------- ABI 4 (у модулей ABI 3 этих полей нет — сервер их не читает) ----------
    /// клик по сущности модуля: игрок, handle, действие (click::*); true — обработан
    pub entity_click: extern "C" fn(*mut c_void, i32, u32, u32) -> bool,
    /// клик в меню модуля: игрок, id меню, ячейка (0.. — меню, ≥ размера — инвентарь игрока, −999 — мимо), кнопка, режим
    pub menu_click: extern "C" fn(*mut c_void, i32, Str, i32, u32, u32),
    /// меню закрыто (игроком, меню другого модуля или выходом; не когда модуль сам открыл другое своё): игрок, id меню
    pub menu_closed: extern "C" fn(*mut c_void, i32, Str),
    /// раз в тик (50 мс), из потока сервера
    pub tick: extern "C" fn(*mut c_void),
    // ---------- ABI 6 ----------
    /// попадание пули (в тике, после claim_hits): стрелок, куда
    pub bullet_hit: extern "C" fn(*mut c_void, i32, *const Hit),
    // ---------- ABI 9 ----------
    /// HTTP-запрос /studio/…: номер, метод, путь с запросом, заголовок Authorization, тело; true — модуль ответит (http_reply)
    pub http: extern "C" fn(*mut c_void, u64, Str, Str, Str, *const u8, usize) -> bool,
    // ---------- ABI 13 ----------
    /// можно ли игроку это сделать; true — запретить (сказать игроку почему — дело модуля)
    pub guard: extern "C" fn(*mut c_void, i32, *const Guard) -> bool,
}

/// Действие клика по сущности (entity_click, ABI 4).
pub mod click {
    /// ПКМ
    pub const RIGHT: u32 = 0;
    /// ЛКМ (удар)
    pub const LEFT: u32 = 1;
}

/// Имя экспорта модуля.
pub const ENTRY: &[u8] = b"mc189_module\0";

// ---------- удобная обёртка для авторов модулей ----------

/// Игрок (id сущности, пока он онлайн).
pub type Player = i32;

/// Сервер глазами модуля.
pub struct Server {
    host: *const Host,
}

unsafe impl Send for Server {}
unsafe impl Sync for Server {}

impl Server {
    /// # Safety
    /// host живёт, пока модуль загружен.
    pub unsafe fn from_raw(host: *const Host) -> Server {
        Server { host }
    }
    fn h(&self) -> &Host {
        unsafe { &*self.host }
    }
    pub fn log(&self, msg: &str) {
        (self.h().log)(self.h().ctx, Str::new(msg))
    }
    /// Сообщение в чат всем (§ — цвета).
    pub fn broadcast(&self, msg: &str) {
        (self.h().broadcast)(self.h().ctx, Str::new(msg))
    }
    pub fn send_message(&self, p: Player, msg: &str) -> bool {
        (self.h().send_message)(self.h().ctx, p, Str::new(msg))
    }
    pub fn player_name(&self, p: Player) -> Option<String> {
        let mut b = [0u8; 64];
        let n = (self.h().player_name)(self.h().ctx, p, b.as_mut_ptr(), b.len());
        (n > 0).then(|| String::from_utf8_lossy(&b[..n.min(b.len())]).into_owned())
    }
    pub fn player_pos(&self, p: Player) -> Option<Pos> {
        let mut pos = Pos::default();
        (self.h().player_pos)(self.h().ctx, p, &mut pos).then_some(pos)
    }
    pub fn players(&self) -> Vec<Player> {
        let mut v = vec![0i32; 256];
        let n = (self.h().players)(self.h().ctx, v.as_mut_ptr(), v.len());
        if n > v.len() {
            v = vec![0; n];
            let m = (self.h().players)(self.h().ctx, v.as_mut_ptr(), v.len());
            v.truncate(m.min(n));
        } else {
            v.truncate(n);
        }
        v
    }
    pub fn find_player(&self, name: &str) -> Option<Player> {
        let id = (self.h().find_player)(self.h().ctx, Str::new(name));
        (id >= 0).then_some(id)
    }
    /// Блок (id << 4 | meta) в мире world (0 — Земля, 1 — космос, 2 — мир построек, PLANET_BASE… — миры планет).
    pub fn get_block(&self, world: u32, x: i32, y: i32, z: i32) -> u32 {
        (self.h().get_block)(self.h().ctx, world, x, y, z)
    }
    /// Поставить блок (id << 4 | meta) — все игроки увидят сразу.
    pub fn set_block(&self, world: u32, x: i32, y: i32, z: i32, block: u32) -> bool {
        (self.h().set_block)(self.h().ctx, world, x, y, z, block)
    }
    /// Команда /name (в /help). Звать в enable.
    pub fn register_command(&self, name: &str, help: &str) {
        (self.h().register_command)(self.h().ctx, Str::new(name), Str::new(help))
    }

    // ---------- ABI 2 ----------

    /// Режим, присел ли, ячейка в руке, здоровье.
    pub fn player_info(&self, p: Player) -> Option<PlayerInfo> {
        let mut i = PlayerInfo::default();
        (self.h().player_info)(self.h().ctx, p, &mut i).then_some(i)
    }
    /// Право из perms.json (у операторов — все).
    pub fn has_perm(&self, p: Player, perm: &str) -> bool {
        (self.h().has_perm)(self.h().ctx, p, Str::new(perm))
    }
    /// Строка над хотбаром.
    pub fn action_bar(&self, p: Player, msg: &str) -> bool {
        (self.h().action_bar)(self.h().ctx, p, Str::new(msg))
    }
    /// Ячейка окна игрока (0..44; хотбар 36..44). None — нет игрока; Some(Item::EMPTY) — пусто.
    pub fn get_slot(&self, p: Player, slot: i32) -> Option<Item> {
        let mut it = Item::EMPTY;
        (self.h().get_slot)(self.h().ctx, p, slot, &mut it).then_some(it)
    }
    /// Записать ячейку, если в ней сейчас предмет с id `expect` (None — не проверять, Some(-1) — пусто).
    pub fn set_slot(&self, p: Player, slot: i32, expect: Option<i16>, item: Item) -> bool {
        (self.h().set_slot)(self.h().ctx, p, slot, expect.map_or(i32::MIN, |e| e as i32), item)
    }
    /// Урон (единицы здоровья, 20 — полное) — только в выживании.
    pub fn damage_player(&self, p: Player, amount: f32, why: &str) -> bool {
        (self.h().damage_player)(self.h().ctx, p, amount, Str::new(why))
    }
    /// Звук всем в мире в радиусе `range` блоков.
    #[allow(clippy::too_many_arguments)]
    pub fn play_sound(&self, world: u32, x: f64, y: f64, z: f64, name: &str, volume: f32, pitch: f32, range: f64) {
        (self.h().play_sound)(self.h().ctx, world, x, y, z, Str::new(name), volume, pitch, range)
    }
    /// Луч: от (x,y,z) по направлению dir (длина любая, нормализуется) до max блоков, игрок except не в счёт.
    pub fn raycast(&self, world: u32, from: [f64; 3], dir: [f64; 3], max: f64, except: Option<Player>) -> Hit {
        let mut h = Hit::default();
        (self.h().raycast)(self.h().ctx, world, from[0], from[1], from[2], dir[0], dir[1], dir[2], max, except.unwrap_or(-1), &mut h);
        h
    }

    // ---------- ABI 3 ----------

    /// Пакет 0x3F (plugin message) одному игроку. Числа в data — как в протоколе MC (big-endian).
    pub fn send_plugin(&self, p: Player, channel: &str, data: &[u8]) -> bool {
        (self.h().send_plugin)(self.h().ctx, p, Str::new(channel), data.as_ptr(), data.len())
    }
    /// Звук только игроку p в точке (мировые координаты): громкость > 1 — слышно дальше (16 блоков × громкость).
    #[allow(clippy::too_many_arguments)]
    pub fn play_sound_to(&self, p: Player, x: f64, y: f64, z: f64, name: &str, volume: f32, pitch: f32) -> bool {
        (self.h().play_sound_to)(self.h().ctx, p, x, y, z, Str::new(name), volume, pitch)
    }
    /// Мировой Y нуля клиента (координаты в своих пакетах игроку: y_клиента = y_мира − это). None — нет игрока.
    pub fn client_y_base(&self, p: Player) -> Option<i32> {
        let mut y = 0i32;
        (self.h().client_y_base)(self.h().ctx, p, &mut y).then_some(y)
    }

    // ---------- ABI 4 ----------

    /// Создать сущность (голограмма, НПС, витрина) по описанию JSON (docs/LOBBY.md §2). None — ошибка описания.
    pub fn entity_create(&self, spec: &str) -> Option<u32> {
        let h = (self.h().entity_set)(self.h().ctx, 0, Str::new(spec));
        (h != 0).then_some(h)
    }
    /// Заменить описание сущности (игроки увидят сразу). false — нет такой или ошибка описания.
    pub fn entity_update(&self, handle: u32, spec: &str) -> bool {
        handle != 0 && (self.h().entity_set)(self.h().ctx, handle, Str::new(spec)) == handle
    }
    pub fn entity_remove(&self, handle: u32) -> bool {
        (self.h().entity_remove)(self.h().ctx, handle)
    }
    /// Открыть игроку меню-сундук (JSON, docs/LOBBY.md §3). Меню с тем же id уже открыто — обновятся только ячейки.
    pub fn menu_open(&self, p: Player, spec: &str) -> bool {
        (self.h().menu_open)(self.h().ctx, p, Str::new(spec))
    }
    pub fn menu_close(&self, p: Player) -> bool {
        (self.h().menu_close)(self.h().ctx, p)
    }
    /// Команда (без «/») от имени игрока p, или консоли при None.
    pub fn run_command(&self, p: Option<Player>, line: &str) -> bool {
        (self.h().run_command)(self.h().ctx, p.unwrap_or(-1), Str::new(line))
    }
    /// ABI 5: временный скин игрока для всех — PNG 64×64 (тонкие руки — slim), без плаща. false — сервер старше или
    /// нет игрока.
    pub fn set_skin(&self, p: Player, png: &[u8], slim: bool) -> bool {
        if self.h().abi < 5 || png.len() > 30000 {
            return false;
        }
        let mut d = Vec::with_capacity(png.len() + 5);
        d.push(slim as u8);
        d.extend_from_slice(&(png.len() as u16).to_be_bytes());
        d.extend_from_slice(png);
        d.extend_from_slice(&0u16.to_be_bytes());
        (self.h().set_skin)(self.h().ctx, p, d.as_ptr(), d.len())
    }
    /// ABI 5: вернуть игроку его собственный скин.
    pub fn reset_skin(&self, p: Player) -> bool {
        self.h().abi >= 5 && (self.h().set_skin)(self.h().ctx, p, std::ptr::null(), 0)
    }
    fn op(&self, p: Player, op: u32, a: f64, b: f64, c: f64) -> bool {
        self.h().abi >= 7 && (self.h().player_op)(self.h().ctx, p, op, a, b, c)
    }
    /// ABI 7: вылечить без сообщения в чат; 0 — полностью.
    pub fn heal(&self, p: Player, amount: f32) -> bool {
        self.op(p, 0, amount as f64, 0.0, 0.0)
    }
    /// ABI 7: очистить инвентарь без сообщения.
    pub fn clear_inventory(&self, p: Player) -> bool {
        self.op(p, 1, 0.0, 0.0, 0.0)
    }
    /// ABI 7: режим игры без сообщения.
    pub fn set_gamemode(&self, p: Player, g: u8) -> bool {
        self.op(p, 2, g as f64, 0.0, 0.0)
    }
    /// ABI 7: в точку того же мира без сообщения. Действия над игроком выполняются по порядку вызовов.
    pub fn move_to(&self, p: Player, x: f64, y: f64, z: f64) -> bool {
        self.op(p, 3, x, y, z)
    }
    /// В точку мира world (0 — обычный, от 12 — карты world_mapN режима sao). false — такого мира нет или ядро старое (до 17 дек 2026).
    pub fn move_to_world(&self, p: Player, world: u32, x: f64, y: f64, z: f64) -> bool {
        world < 1 << 16 && self.op(p, 3 | (world + 1) << 8, x, y, z)
    }
    /// ABI 7: бессмертие — никакой урон не опустит здоровье ниже 1.
    pub fn set_immortal(&self, p: Player, on: bool) -> bool {
        self.op(p, 4, on as u8 as f64, 0.0, 0.0)
    }
    /// ABI 6: попадания пуль разбирает этот модуль (см. Module::bullet_hit); урона от пуль тогда нет.
    pub fn claim_hits(&self, on: bool) {
        if self.h().abi >= 6 {
            (self.h().claim_hits)(self.h().ctx, on)
        }
    }
    /// ABI 6 (оружие): пуля попала; true — попадание разбирает другой модуль, урон не наносить.
    pub fn report_hit(&self, shooter: Player, hit: &Hit) -> bool {
        self.h().abi >= 6 && (self.h().report_hit)(self.h().ctx, shooter, hit)
    }
    /// ABI 6: рамка игрока для лучей и пуль — коробки [x0, y0, z0, x1, y1, z1] от его ног; пусто — обычная.
    pub fn set_hitbox(&self, p: Player, boxes: &[[f64; 6]]) -> bool {
        self.h().abi >= 6 && (self.h().set_hitbox)(self.h().ctx, p, boxes.as_ptr() as *const f64, boxes.len())
    }
    /// ABI 8: голова с картинкой (хэш текстуры — 64 hex-цифры из базы голов, docs/HEADS.md) — игроку в инвентарь.
    /// false — сервер старше, хэш плохой или места нет.
    pub fn give_head(&self, p: Player, hash: &str, name: &str, count: u8) -> bool {
        self.h().abi >= 8 && (self.h().give_head)(self.h().ctx, p, Str::new(hash), Str::new(name), count.clamp(1, 64))
    }
    /// ABI 10: закрепить предметы в хотбаре игрока: `[{"slot":0..8,"id","damage","name","lore":[…],"glow","head"}]`,
    /// `[]` — снять. Ядро само кладёт их на место и не даёт выбросить, переложить, поставить или потерять при смерти;
    /// в творческом игрок волен двигать и убирать, вернулся в выживание или приключение — снова на местах.
    pub fn lock_items(&self, p: Player, spec: &str) -> bool {
        self.h().abi >= 10 && (self.h().lock_items)(self.h().ctx, p, Str::new(spec))
    }
    /// ABI 10: какой из закреплённых предметов в этой ячейке окна (номер в списке lock_items).
    pub fn locked_at(&self, p: Player, slot: i32) -> Option<usize> {
        if self.h().abi < 10 {
            return None;
        }
        usize::try_from((self.h().locked_at)(self.h().ctx, p, slot)).ok()
    }
    /// ABI 11: голова с картинкой в ячейке инвентаря — (хэш текстуры, название).
    pub fn head_at(&self, p: Player, slot: i32) -> Option<(String, String)> {
        if self.h().abi < 11 {
            return None;
        }
        let mut b = [0u8; 512];
        let n = (self.h().head_at)(self.h().ctx, p, slot, b.as_mut_ptr(), b.len());
        let (h, name) = std::str::from_utf8(b.get(..n)?).ok()?.split_once('\n')?;
        Some((h.to_string(), name.to_string()))
    }
    /// ABI 12: права и вид ников всех игроков (модуль ролей); пусто — снять.
    pub fn roles_set(&self, json: &str) -> bool {
        self.h().abi >= 12 && (self.h().roles_set)(self.h().ctx, Str::new(json))
    }
    /// ABI 12: {known, asked, ops, groups, players, commands, server}.
    pub fn roles_info(&self) -> String {
        if self.h().abi < 12 {
            return String::new();
        }
        let mut b = vec![0u8; 64 << 10];
        loop {
            let n = (self.h().roles_info)(self.h().ctx, b.as_mut_ptr(), b.len());
            if n <= b.len() {
                b.truncate(n);
                return String::from_utf8(b).unwrap_or_default();
            }
            b = vec![0u8; n + 1024];
        }
    }
    /// ABI 13: что действует на игрока в зоне (docs/REGIONS.md §6); "" — ничего.
    pub fn zone_set(&self, p: Player, json: &str) -> bool {
        self.h().abi >= 13 && (self.h().zone_set)(self.h().ctx, p, Str::new(json))
    }
    /// ABI 13: запреты зоны, где стоит игрок (zone::*).
    pub fn zone_bits(&self, p: Player) -> u64 {
        if self.h().abi < 13 { 0 } else { (self.h().zone_bits)(self.h().ctx, p) }
    }
    /// ABI 13: надпись на весь экран (§ — цвета), stay — тиков.
    pub fn title(&self, p: Player, title: &str, sub: &str, stay: i32) -> bool {
        self.h().abi >= 13 && (self.h().title)(self.h().ctx, p, Str::new(title), Str::new(sub), stay)
    }
    /// ABI 13: две точки, выделенные топориком.
    pub fn selection(&self, p: Player) -> Option<([i32; 3], [i32; 3])> {
        let mut v = [0i32; 6];
        (self.h().abi >= 13 && (self.h().selection)(self.h().ctx, p, v.as_mut_ptr())).then(|| ([v[0], v[1], v[2]], [v[3], v[4], v[5]]))
    }
    /// ABI 13: поставить точки выделения; None — оставить прежнюю.
    pub fn selection_set(&self, p: Player, a: Option<[i32; 3]>, b: Option<[i32; 3]>) -> bool {
        let ptr = |v: &Option<[i32; 3]>| v.as_ref().map_or(std::ptr::null(), |v| v.as_ptr());
        self.h().abi >= 13 && (self.h().selection_set)(self.h().ctx, p, ptr(&a), ptr(&b))
    }
    /// ABI 9: ответ на HTTP-запрос (Module::http). false — сервер старше или запрос уже истёк.
    pub fn http_reply(&self, id: u64, status: u16, content_type: &str, body: &[u8]) -> bool {
        self.h().abi >= 9 && (self.h().http_reply)(self.h().ctx, id, status, Str::new(content_type), body.as_ptr(), body.len())
    }
    /// ABI 5: показать или скрыть ник над головой игрока у всех.
    pub fn set_nametag(&self, p: Player, visible: bool) -> bool {
        self.h().abi >= 5 && (self.h().set_nametag)(self.h().ctx, p, visible)
    }
}

/// Модуль. Все методы необязательны.
#[allow(unused_variables)]
pub trait Module: Send + Sync + 'static {
    fn enable(&self, s: &Server) {}
    fn disable(&self, s: &Server) {}
    fn command(&self, s: &Server, player: Player, name: &str, args: &str) -> bool {
        false
    }
    fn join(&self, s: &Server, player: Player) {}
    fn quit(&self, s: &Server, player: Player) {}
    /// true — не показывать сообщение в чате
    fn chat(&self, s: &Server, player: Player, msg: &str) -> bool {
        false
    }
    /// true — запретить ломать
    fn block_break(&self, s: &Server, player: Player, world: u32, x: i32, y: i32, z: i32, old: u32) -> bool {
        false
    }
    /// true — запретить ставить
    fn block_place(&self, s: &Server, player: Player, world: u32, x: i32, y: i32, z: i32, block: u32) -> bool {
        false
    }
    /// Предмет в руке использован (use_kind::RIGHT / DROP); slot — ячейка окна (36..44). true — забрать действие
    /// (блок не ставится, предмет не выбрасывается).
    fn use_item(&self, s: &Server, player: Player, kind: u32, slot: i32, item: Item) -> bool {
        false
    }
    /// Пакет 0x17 со своим каналом (например "MC189|Gun"); true — обработан.
    fn plugin_message(&self, s: &Server, player: Player, channel: &str, data: &[u8]) -> bool {
        false
    }
    /// ABI 4: клик по своей сущности (action — click::RIGHT / LEFT); true — обработан.
    fn entity_click(&self, s: &Server, player: Player, handle: u32, action: u32) -> bool {
        false
    }
    /// ABI 4: клик в своём меню. slot: 0.. — ячейка меню, ≥ размера меню — инвентарь игрока, −999 — мимо окна.
    /// Предметы из меню забрать нельзя: ядро всегда отменяет клик и возвращает ячейки.
    fn menu_click(&self, s: &Server, player: Player, menu: &str, slot: i32, button: u32, mode: u32) {}
    /// ABI 4: своё меню закрыто игроком, меню другого модуля или выходом игрока. Когда модуль сам открывает
    /// другое своё меню (или зовёт menu_close), события нет.
    fn menu_closed(&self, s: &Server, player: Player, menu: &str) {}
    /// ABI 4: раз в 50 мс. Свои потоки в модуле не заводить — модуль могут выгрузить, а поток останется.
    fn tick(&self, s: &Server) {}
    /// ABI 6: пуля попала (hit.kind — блок или игрок); приходит в тике тому, кто звал claim_hits.
    fn bullet_hit(&self, s: &Server, shooter: Player, hit: &Hit) {}
    /// ABI 13: можно ли игроку это сделать (guard::*); true — запретить. Зовётся часто (каждый шаг в новый блок) — отвечать быстро.
    fn guard(&self, s: &Server, player: Player, g: &Guard) -> bool {
        false
    }
    /// ABI 9: HTTP-запрос (id — для http_reply). true — ответит этот модуль (сразу или позже).
    fn http(&self, s: &Server, id: u64, method: &str, path: &str, auth: &str, body: &[u8]) -> bool {
        false
    }
}

#[doc(hidden)]
pub struct Holder<M: Module> {
    pub m: M,
    pub server: std::sync::OnceLock<Server>,
}

#[doc(hidden)]
pub mod glue {
    use super::*;
    use std::panic::{catch_unwind, AssertUnwindSafe};

    fn with<M: Module, R>(st: *mut c_void, def: R, f: impl FnOnce(&M, &Server) -> R) -> R {
        let h = unsafe { &*(st as *const Holder<M>) };
        let Some(s) = h.server.get() else { return def };
        // паника модуля не должна ронять сервер (через C-границу она и не пройдёт)
        catch_unwind(AssertUnwindSafe(|| f(&h.m, s))).unwrap_or_else(|_| {
            eprintln!("[module] паника в обработчике");
            def
        })
    }
    pub extern "C" fn enable<M: Module>(st: *mut c_void, host: *const Host) {
        let h = unsafe { &*(st as *const Holder<M>) };
        let _ = h.server.set(unsafe { Server::from_raw(host) });
        with::<M, ()>(st, (), |m, s| m.enable(s))
    }
    pub extern "C" fn disable<M: Module>(st: *mut c_void) {
        with::<M, ()>(st, (), |m, s| m.disable(s))
    }
    pub extern "C" fn drop<M: Module>(st: *mut c_void) {
        unsafe { std::mem::drop(Box::from_raw(st as *mut Holder<M>)) }
    }
    pub extern "C" fn command<M: Module>(st: *mut c_void, p: i32, n: Str, a: Str) -> bool {
        with::<M, bool>(st, false, |m, s| unsafe { m.command(s, p, n.as_str(), a.as_str()) })
    }
    pub extern "C" fn join<M: Module>(st: *mut c_void, p: i32) {
        with::<M, ()>(st, (), |m, s| m.join(s, p))
    }
    pub extern "C" fn quit<M: Module>(st: *mut c_void, p: i32) {
        with::<M, ()>(st, (), |m, s| m.quit(s, p))
    }
    pub extern "C" fn chat<M: Module>(st: *mut c_void, p: i32, t: Str) -> bool {
        with::<M, bool>(st, false, |m, s| unsafe { m.chat(s, p, t.as_str()) })
    }
    pub extern "C" fn block_break<M: Module>(st: *mut c_void, p: i32, w: u32, x: i32, y: i32, z: i32, b: u32) -> bool {
        with::<M, bool>(st, false, |m, s| m.block_break(s, p, w, x, y, z, b))
    }
    pub extern "C" fn block_place<M: Module>(st: *mut c_void, p: i32, w: u32, x: i32, y: i32, z: i32, b: u32) -> bool {
        with::<M, bool>(st, false, |m, s| m.block_place(s, p, w, x, y, z, b))
    }
    pub extern "C" fn use_item<M: Module>(st: *mut c_void, p: i32, k: u32, slot: i32, it: Item) -> bool {
        with::<M, bool>(st, false, |m, s| m.use_item(s, p, k, slot, it))
    }
    pub extern "C" fn plugin_message<M: Module>(st: *mut c_void, p: i32, ch: Str, d: *const u8, n: usize) -> bool {
        with::<M, bool>(st, false, |m, s| unsafe {
            let data = if d.is_null() { &[][..] } else { std::slice::from_raw_parts(d, n) };
            m.plugin_message(s, p, ch.as_str(), data)
        })
    }
    pub extern "C" fn entity_click<M: Module>(st: *mut c_void, p: i32, h: u32, a: u32) -> bool {
        with::<M, bool>(st, false, |m, s| m.entity_click(s, p, h, a))
    }
    pub extern "C" fn menu_click<M: Module>(st: *mut c_void, p: i32, id: Str, slot: i32, b: u32, mode: u32) {
        with::<M, ()>(st, (), |m, s| unsafe { m.menu_click(s, p, id.as_str(), slot, b, mode) })
    }
    pub extern "C" fn menu_closed<M: Module>(st: *mut c_void, p: i32, id: Str) {
        with::<M, ()>(st, (), |m, s| unsafe { m.menu_closed(s, p, id.as_str()) })
    }
    pub extern "C" fn tick<M: Module>(st: *mut c_void) {
        with::<M, ()>(st, (), |m, s| m.tick(s))
    }
    pub extern "C" fn bullet_hit<M: Module>(st: *mut c_void, p: i32, h: *const Hit) {
        with::<M, ()>(st, (), |m, s| m.bullet_hit(s, p, unsafe { &*h }))
    }
    pub extern "C" fn http<M: Module>(st: *mut c_void, id: u64, me: Str, pa: Str, au: Str, b: *const u8, n: usize) -> bool {
        with::<M, bool>(st, false, |m, s| unsafe {
            let body = if b.is_null() { &[][..] } else { std::slice::from_raw_parts(b, n) };
            m.http(s, id, me.as_str(), pa.as_str(), au.as_str(), body)
        })
    }
    pub extern "C" fn guard<M: Module>(st: *mut c_void, p: i32, g: *const Guard) -> bool {
        with::<M, bool>(st, false, |m, s| m.guard(s, p, unsafe { &*g }))
    }
    pub fn vtable<M: Module>(m: M, id: &'static str, version: &'static str) -> ModuleVTable {
        let st = Box::into_raw(Box::new(Holder { m, server: std::sync::OnceLock::new() })) as *mut c_void;
        ModuleVTable {
            abi: ABI,
            id: Str::new(id),
            version: Str::new(version),
            state: st,
            enable: enable::<M>,
            disable: disable::<M>,
            drop: drop::<M>,
            command: command::<M>,
            join: join::<M>,
            quit: quit::<M>,
            chat: chat::<M>,
            block_break: block_break::<M>,
            block_place: block_place::<M>,
            use_item: use_item::<M>,
            plugin_message: plugin_message::<M>,
            bullet_hit: bullet_hit::<M>,
            entity_click: entity_click::<M>,
            menu_click: menu_click::<M>,
            menu_closed: menu_closed::<M>,
            tick: tick::<M>,
            http: http::<M>,
            guard: guard::<M>,
        }
    }
}

/// Объявить модуль: `module!(Тип, "id", "версия")`; тип — `Default`.
#[macro_export]
macro_rules! module {
    ($t:ty, $id:expr, $ver:expr) => {
        #[no_mangle]
        pub extern "C" fn mc189_module() -> $crate::ModuleVTable {
            $crate::glue::vtable::<$t>(<$t as Default>::default(), $id, $ver)
        }
    };
}
