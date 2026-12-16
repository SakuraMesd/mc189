//! Лобби (docs/LOBBY.md): виртуальные сущности модулей — голограммы, НПС, витрины — и меню-сундуки.
//!
//! Сущности живут только в ядре и у клиентов: в мире их нет, они не сохраняются (модуль создаёт их заново при
//! включении). Ядро само решает, кому что показать: тот же мир и ближе VIEW блоков; следит за сдвигом окна высокого
//! мира (клиентский Y = мировой − wy) — раз в тик (50 мс) сверяет у каждого игрока, что он видит, с тем, что должен.
//! Клик по сущности (0x02) уходит модулю-владельцу (`modules::entity_click`).
//!
//! Меню — окно-сундук (`MENU_WIN`): ячейки описывает модуль, клик всегда отменяется ядром (забрать ничего нельзя),
//! модуль получает `menu_click`. Повторный menu_open с тем же id у открытого окна — только новые ячейки (анимации).
use crate::inventory::Item;
use crate::proto::Buf;
use crate::{send, Frame, Out, Shared};
use serde_json::Value;
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::sync::mpsc::UnboundedSender;

/// Номер окна меню (свой у ядра: чужие окна — 0 инвентарь, chest/furnace/repair/верстак — свои номера).
pub const MENU_WIN: u8 = 120;
/// Дальность показа сущностей (блоков, по горизонтали и вертикали).
const VIEW: f64 = 64.0;
/// Шаг строк голограммы.
const LINE: f64 = 0.27;
/// НПС смотрит на игрока ближе этого.
const LOOK: f64 = 8.0;
/// НПС уходит из списка игроков (Tab) через столько после появления — скин к этому времени уже взят.
const TAB_HIDE: Duration = Duration::from_millis(2500);
/// Два клика по одной сущности чаще — один (1.8.9 шлёт на ПКМ и INTERACT_AT, и INTERACT).
const CLICK_GAP: Duration = Duration::from_millis(250);
const MAX_LINES: usize = 16;

#[derive(Clone)]
enum Kind {
    /// строки текста (верхняя — первая) на невидимых маркерах-стойках
    Holo,
    /// игрок: имя скрыто командой, над головой — строки
    Npc { uuid: [u8; 16], name: String, skin: Option<Vec<u8>>, look: bool, hand: Option<Item>, model: Option<ModelRef> },
    /// невидимая стойка с предметом на голове (кликабельна), вращается
    Show { item: Item, spin: f32 },
    /// стойка для брони (docs/STANDS.md): поза, броня с цветом, предметы в обеих руках
    Stand(Box<StandLook>),
    /// голограмма-панель (docs/HOLO.md): рисует загрузчик — текст с HEX/градиентами, шрифты, фон, картинки, видео,
    /// анимации; json — описание стиля для клиента с картой ресурсов имя → SHA-256
    Panel { json: String },
}

/// Предмет на стойке: цвет — у кожаной брони, блеск — как у зачарованного.
#[derive(Clone, PartialEq, Debug)]
struct Wear {
    item: Item,
    color: Option<i32>,
    glint: bool,
    /// голова с картинкой: хэш текстуры (docs/HEADS.md)
    head: Option<String>,
    /// как предмет держат: сдвиг, поворот, размер, углы руки (docs/STANDS.md) — клиент читает из NBT «hoka»
    fit: Option<String>,
}

#[derive(Clone, PartialEq, Debug, Default)]
struct StandLook {
    /// углы в градусах: голова, тело, левая рука, правая рука, левая нога, правая нога (порядок метаданных 11…16)
    pose: [[f32; 3]; 6],
    invisible: bool,
    small: bool,
    arms: bool,
    base: bool,
    marker: bool,
    name: String,
    show_name: bool,
    /// правая рука, ботинки, поножи, нагрудник, голова (ячейки 0x04) и левая рука
    wear: [Option<Wear>; 6],
}

const POSE_KEYS: [&str; 6] = ["head", "body", "larm", "rarm", "lleg", "rleg"];
const WEAR_KEYS: [&str; 6] = ["hand", "boots", "legs", "chest", "helmet", "off"];
/// Ячейка левой руки: у стойки 1.8.9 её нет — предмет держит вторая, невидимая стойка рядом.
const OFF: usize = 5;

fn wear_of(v: &Value) -> Option<Wear> {
    let item = item_of(v)?;
    Some(Wear {
        item,
        color: v.get("color").and_then(Value::as_i64).map(|c| (c & 0xFF_FFFF) as i32),
        glint: v.get("glint").and_then(Value::as_bool).unwrap_or(false),
        head: v.get("head").and_then(Value::as_str).filter(|h| crate::heads::valid_hash(h) && item.0 == crate::heads::ITEM && item.2 == crate::heads::PLAYER).map(str::to_string),
        fit: v.get("fit").and_then(Value::as_array).filter(|a| a.len() == 7 || a.len() == 10).and_then(|a| a.iter().map(|x| x.as_f64().filter(|x| x.is_finite()).map(|x| x.to_string())).collect::<Option<Vec<_>>>()).map(|a| a.join(" ")),
    })
}

fn stand_look(v: &Value) -> StandLook {
    let b = |k: &str, d: bool| v.get(k).and_then(Value::as_bool).unwrap_or(d);
    let mut pose = [[0f32; 3]; 6];
    for (i, k) in POSE_KEYS.iter().enumerate() {
        for (a, p) in pose[i].iter_mut().enumerate() {
            *p = v.pointer(&format!("/pose/{k}/{a}")).and_then(Value::as_f64).filter(|x| x.is_finite()).unwrap_or(0.0).clamp(-360.0, 360.0) as f32;
        }
    }
    let mut wear: [Option<Wear>; 6] = Default::default();
    for (i, k) in WEAR_KEYS.iter().enumerate() {
        wear[i] = v.pointer(&format!("/wear/{k}")).and_then(wear_of);
    }
    StandLook {
        pose,
        invisible: b("invisible", false),
        small: b("small", false),
        arms: b("arms", true),
        base: b("base", true),
        marker: b("marker", false),
        name: v.get("name").and_then(Value::as_str).unwrap_or("").chars().take(128).collect(),
        show_name: b("show_name", false),
        wear,
    }
}

/// Модель Blockbench у НПС: хэш оснастки (rig.rs), масштаб, анимация.
#[derive(Clone)]
struct ModelRef {
    sha: String,
    scale: f32,
    anim: String,
    /// откуда: module/<owner>/models/<id>.bbmodel и отметка файла (время, длина) — перезалитый файл подхватывается в tick
    owner: String,
    id: String,
    stamp: Option<(std::time::SystemTime, u64)>,
    /// анимация по клику (один раз у всех, кто видит; потом снова обычная)
    click_anim: String,
}

/// Анимация по клику: не чаще раза в секунду на НПС (повторные клики во время проигрывания не перезапускают).
const CLICK_ANIM_GAP: Duration = Duration::from_secs(1);

/// Отметка файла модели: время изменения и длина (None — файла нет).
fn model_stamp(owner: &str, id: &str) -> Option<(std::time::SystemTime, u64)> {
    let m = std::fs::metadata(crate::modules::dir().join(owner).join("models").join(format!("{id}.bbmodel"))).ok()?;
    Some((m.modified().ok()?, m.len()))
}

/// Оснастки моделей: sha256(JSON) → zlib(JSON). Клиент просит по хэшу (MC189|ModelC), хранит у себя.
static MODELS: Mutex<Option<HashMap<String, Arc<Vec<u8>>>>> = Mutex::new(None);

/// module/<владелец>/models/<id>.bbmodel → оснастка; кэш по времени изменения файла.
fn model_of(owner: &str, id: &str) -> Result<String, String> {
    if id.is_empty() || id.len() > 64 || !id.chars().all(|c| c.is_alphanumeric() || c == '_' || c == '-' || c == ' ') {
        return Err(format!("модель «{id}»: имя — буквы, цифры, _ - и пробел"));
    }
    let p = crate::modules::dir().join(owner).join("models").join(format!("{id}.bbmodel"));
    let src = std::fs::read(&p).map_err(|e| format!("модель {}: {e}", p.display()))?;
    let rig = crate::rig::convert(&src).map_err(|e| format!("модель {}: {e}", p.display()))?;
    let json = rig.to_string();
    use sha2::Digest;
    let sha: String = sha2::Sha256::digest(json.as_bytes()).iter().map(|b| format!("{b:02x}")).collect();
    let mut g = MODELS.lock().unwrap();
    let map = g.get_or_insert_with(HashMap::new);
    if !map.contains_key(&sha) {
        use std::io::Write;
        let mut z = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::best());
        z.write_all(json.as_bytes()).map_err(|e| e.to_string())?;
        let z = z.finish().map_err(|e| e.to_string())?;
        if z.len() > 1_000_000 {
            return Err(format!("модель {}: оснастка {} КБ — больше 1 МБ (уменьшите текстуры/полигоны)", p.display(), z.len() / 1024));
        }
        println!("[{owner}] модель {id}: {} КБ (zlib), хэш {}", z.len() / 1024, &sha[..12]);
        map.insert(sha.clone(), Arc::new(z));
    }
    Ok(sha)
}

/// MC189|ModelC 1 GET sha от игрока: пакет с оснасткой (каждую — игроку один раз).
pub fn model_get(player: i32, sha: &str) -> Option<Vec<u8>> {
    let z = MODELS.lock().unwrap().as_ref()?.get(sha)?.clone();
    // каждый запрос отвечаем (у клиента модель могла не загрузиться — он попросит снова), но тот же хэш — не чаще раза
    // в 30 с: частые повторы молча отбрасываются (запросы от чужого клиента не забьют канал и журнал)
    let now = Instant::now();
    let ok = with(|s| {
        let v = s.views.entry(player).or_default();
        let fresh = v.sent.get(sha).map_or(true, |t| now.duration_since(*t) >= Duration::from_secs(30));
        if fresh {
            v.sent.insert(sha.to_string(), now);
        }
        fresh
    });
    if ok {
        println!("[модели] игрок {player}: модель {} отправлена", &sha[..sha.len().min(12)]);
    }
    ok.then(|| Buf::packet(0x3F).string("MC189|Model").u8(2).string(sha).bytes(&z).take())
}

/// Раз в секунду: файлы моделей НПС, изменившиеся на диске (перезалили), переводятся заново, и НПС
/// пересоздаются у всех с новым хэшем (клиенты докачают). Ошибка перевода — в журнал, остаётся прежняя модель.
fn reload_models() {
    let refs: Vec<(u32, String, String, Option<(std::time::SystemTime, u64)>)> = with(|s| {
        s.ents
            .iter()
            .filter_map(|(h, e)| match &e.kind {
                Kind::Npc { model: Some(m), .. } => Some((*h, m.owner.clone(), m.id.clone(), m.stamp)),
                _ => None,
            })
            .collect()
    });
    let mut done: HashMap<(String, String), Option<(String, Option<(std::time::SystemTime, u64)>)>> = HashMap::new();
    for (h, owner, id, stamp) in refs {
        let now = model_stamp(&owner, &id);
        if now.is_none() || now == stamp {
            continue;
        }
        let res = done
            .entry((owner.clone(), id.clone()))
            .or_insert_with(|| match model_of(&owner, &id) {
                Ok(sha) => {
                    println!("[{owner}] модель {id}: файл изменился — НПС обновлены");
                    Some((sha, now))
                }
                Err(err) => {
                    println!("[{owner}] {err} — осталась прежняя модель");
                    None
                }
            })
            .clone();
        let replaced = with(|s| {
            let mut old = None;
            let ver = s.ver + 1;
            if let Some(e) = s.ents.get_mut(&h) {
                if let Kind::Npc { model: Some(m), .. } = &mut e.kind {
                    if m.id == id && m.owner == owner {
                        m.stamp = now; // и при ошибке — чтобы не переводить каждую секунду
                        if let Some((sha, _)) = &res {
                            if *sha != m.sha {
                                old = Some(std::mem::replace(&mut m.sha, sha.clone()));
                                s.ver = ver;
                                e.ver = ver;
                            }
                        }
                    }
                }
            }
            // прежняя версия больше никому не нужна — убрать из памяти
            let still: std::collections::HashSet<String> = s
                .ents
                .values()
                .filter_map(|e| match &e.kind {
                    Kind::Npc { model: Some(m), .. } => Some(m.sha.clone()),
                    _ => None,
                })
                .collect();
            old.filter(|o| !still.contains(o))
        });
        if let Some(o) = replaced {
            if let Some(map) = MODELS.lock().unwrap().as_mut() {
                map.remove(&o);
            }
        }
    }
}

#[derive(Clone)]
struct Ent {
    owner: String,
    world: usize,
    x: f64,
    y: f64,
    z: f64,
    yaw: f32,
    pitch: f32,
    lines: Vec<String>,
    kind: Kind,
    /// eid: у НПС и витрины [0] — сама сущность, дальше строки; у голограммы — строки
    eids: Vec<i32>,
    ver: u64,
    /// описание, из которого сделана (то же ещё раз — ничего не меняем у игроков)
    spec: String,
    /// когда последний раз проигрывали анимацию по клику
    played: Option<Instant>,
}

impl Ent {
    fn body(&self) -> usize {
        match self.kind {
            Kind::Holo => 0,
            Kind::Stand(_) => 2, // сама и держащая предмет левой руки
            _ => 1,
        }
    }
    /// Мировой Y стойки строки i (имя над маркером ≈ на 0,5 выше её позиции).
    fn line_y(&self, i: usize) -> f64 {
        let top = match self.kind {
            Kind::Holo => self.y,
            Kind::Npc { .. } => self.y + 2.05 + LINE * self.lines.len() as f64,
            Kind::Show { .. } => self.y + 2.1 + LINE * self.lines.len() as f64,
            Kind::Panel { .. } | Kind::Stand(_) => self.y,
        };
        top - LINE * i as f64 - 0.5
    }
}

/// Что видит игрок: версия сущности, её eid (сущность могли уже убрать), когда спрятать НПС из Tab, куда смотрит.
struct Seen {
    /// панель: id для MC189|Holo HIDE
    panel: Option<i32>,
    ver: u64,
    eids: Vec<i32>,
    team: Option<String>,
    tab: Option<(Instant, [u8; 16])>,
    look: Option<(i8, i8)>,
}

#[derive(Default)]
struct Viewer {
    wid: usize,
    wy: i32,
    seen: HashMap<u32, Seen>,
    /// оснастки моделей, отправленные этому игроку, и когда (повторный запрос — не чаще раза в 3 с)
    sent: HashMap<String, Instant>,
}

struct Menu {
    owner: String,
    id: String,
    size: usize,
    items: Vec<Option<MenuItem>>,
}

#[derive(Clone)]
struct MenuItem {
    item: Item,
    name: Option<String>,
    lore: Vec<String>,
    glow: bool,
}

#[derive(Default)]
struct State {
    ents: HashMap<u32, Ent>,
    next: u32,
    ver: u64,
    views: HashMap<i32, Viewer>,
    menus: HashMap<i32, Menu>,
    clicks: HashMap<(i32, u32), Instant>,
}

static ST: Mutex<Option<State>> = Mutex::new(None);

fn with<R>(f: impl FnOnce(&mut State) -> R) -> R {
    let mut g = ST.lock().unwrap();
    f(g.get_or_insert_with(State::default))
}

// ---------- описание сущности (JSON модуля) ----------

fn f(v: &Value, k: &str) -> Option<f64> {
    v.get(k).and_then(Value::as_f64).filter(|x| x.is_finite())
}

fn item_of(v: &Value) -> Option<Item> {
    let id = v.get("id")?.as_i64()?;
    if !(1..=32000).contains(&id) {
        return None;
    }
    let count = v.get("count").and_then(Value::as_i64).unwrap_or(1).clamp(1, 64) as u8;
    let damage = v.get("damage").and_then(Value::as_i64).unwrap_or(0).clamp(0, 32767) as i16;
    Some((id as i16, count, damage, 0))
}

fn lines_of(v: &Value) -> Vec<String> {
    v.get("lines").and_then(Value::as_array).map_or_else(Vec::new, |a| {
        a.iter().take(MAX_LINES).map(|l| l.as_str().unwrap_or("").chars().take(256).collect()).collect()
    })
}

/// Скин НПС: файл PNG в папке модуля (`skin_file`, путь внутри module/<id>/) или скин игрока (`skin_player`):
/// онлайн — берётся его скин из лаунчера и сохраняется в module/<id>/skins/<ник>.png (+ .slim — тонкие руки),
/// офлайн — из этого сохранения. Готовое сообщение MC189|Skin с именем НПС.
fn skin_of(sh: &Shared, owner: &str, v: &Value, name: &str) -> Result<Option<Vec<u8>>, String> {
    let dir = crate::modules::dir().join(owner);
    let (png, slim) = if let Some(file) = v.get("skin_file").and_then(Value::as_str) {
        let rel = std::path::Path::new(file);
        if rel.is_absolute() || rel.components().any(|c| !matches!(c, std::path::Component::Normal(_))) {
            return Err(format!("skin_file «{file}»: только путь внутри папки модуля"));
        }
        let p: PathBuf = dir.join(rel);
        let d = std::fs::read(&p).map_err(|e| format!("skin_file {}: {e}", p.display()))?;
        (d, v.get("slim").and_then(Value::as_bool).unwrap_or(false))
    } else if let Some(nick) = v.get("skin_player").and_then(Value::as_str) {
        if nick.is_empty() || nick.len() > 16 || !nick.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_') {
            return Err(format!("skin_player «{nick}»: не ник"));
        }
        let saved = dir.join("skins").join(format!("{}.png", nick.to_ascii_lowercase()));
        let online = sh.players.lock().unwrap().values().find(|p| p.name.eq_ignore_ascii_case(nick)).and_then(|p| p.skin.clone());
        match online.as_deref().and_then(skin_png) {
            Some((png, slim)) => {
                // запомнить: НПС с этим скином появится и когда игрока нет
                let _ = std::fs::create_dir_all(dir.join("skins"));
                let _ = std::fs::write(&saved, &png);
                let slim_mark = saved.with_extension("slim");
                let _ = if slim { std::fs::write(&slim_mark, b"1") } else { std::fs::remove_file(&slim_mark) };
                (png, slim)
            }
            None => match std::fs::read(&saved) {
                Ok(d) => (d, saved.with_extension("slim").exists()),
                Err(_) => return Ok(None), // ни онлайн, ни сохранён — обычный скин
            },
        }
    } else {
        return Ok(None);
    };
    if png.len() > 60000 || !png.starts_with(b"\x89PNG") {
        return Err("скин: не PNG или больше 60 КБ".into());
    }
    let mut b = Buf::packet(0x3F);
    b.string("MC189|Skin").string(name).u8(u8::from(slim)).i16(png.len() as u16 as i16).bytes(&png).i16(0); // длины — u16
    Ok(Some(b.take()))
}

/// Из сообщения MC189|Skin игрока (0x3F, канал, ник, модель u8, скин u16+PNG, плащ u16+PNG): PNG скина и «тонкие руки».
fn skin_png(body: &[u8]) -> Option<(Vec<u8>, bool)> {
    let mut r = crate::proto::Reader::new(body);
    r.varint().ok()?;
    r.string(20).ok()?;
    r.string(64).ok()?;
    let slim = r.u8().ok()? == 1;
    let n = r.i16().ok()? as u16 as usize;
    let png = r.bytes(n).ok()?;
    (n > 0).then(|| (png.to_vec(), slim))
}

/// Ресурсы, на которые ссылается панель: font, bg.image, video.src, теги <img:имя> и <font:имя> в строках.
fn panel_json(owner: &str, v: &Value) -> Result<String, String> {
    let mut p = v.get("panel").cloned().filter(Value::is_object).ok_or("у панели нет объекта panel")?;
    let mut refs: Vec<(&str, String)> = Vec::new();
    if let Some(f) = p.get("font").and_then(Value::as_str).filter(|f| !f.is_empty() && *f != "default") {
        refs.push(("fonts", f.to_string()));
    }
    if let Some(i) = p.pointer("/bg/image").and_then(Value::as_str).filter(|i| !i.is_empty()) {
        refs.push(("images", i.to_string()));
    }
    if let Some(i) = p.pointer("/video/src").and_then(Value::as_str).filter(|i| !i.is_empty()) {
        refs.push(("videos", i.to_string()));
    }
    let mut texts: Vec<String> = Vec::new();
    for l in p.get("lines").and_then(Value::as_array).into_iter().flatten() {
        texts.push(l.as_str().unwrap_or("").to_string());
    }
    for pg in p.get("pages").and_then(Value::as_array).into_iter().flatten() {
        for l in pg.as_array().into_iter().flatten() {
            texts.push(l.as_str().unwrap_or("").to_string());
        }
    }
    for t in &texts {
        for (tag, kind) in [("<img:", "images"), ("<font:", "fonts")] {
            let mut rest = t.as_str();
            while let Some(i) = rest.find(tag) {
                rest = &rest[i + tag.len()..];
                let end = rest.find('>').unwrap_or(rest.len());
                let name = rest[..end].split(':').next().unwrap_or("").trim().to_string();
                if !name.is_empty() {
                    refs.push((kind, name));
                }
            }
        }
    }
    let mut map = serde_json::Map::new();
    for (kind, name) in refs {
        match crate::assets::resolve(owner, kind, &name) {
            Ok(sha) => {
                map.insert(format!("{kind}/{name}"), Value::String(sha));
            }
            Err(e) => println!("[{owner}] панель: {e}"),
        }
    }
    p["assets"] = Value::Object(map);
    let s = p.to_string();
    if s.len() > 30000 {
        return Err(format!("описание панели {} байт — больше 30000", s.len()));
    }
    Ok(s)
}

fn parse(sh: &Shared, owner: &str, handle: u32, spec: &str) -> Result<Ent, String> {
    let v: Value = serde_json::from_str(spec).map_err(|e| format!("JSON: {e}"))?;
    let world = v.get("world").and_then(Value::as_u64).unwrap_or(0) as usize;
    if world >= sh.worlds.len() {
        return Err(format!("нет мира {world}"));
    }
    let (Some(x), Some(y), Some(z)) = (f(&v, "x"), f(&v, "y"), f(&v, "z")) else { return Err("нужны x, y, z".into()) };
    let yaw = f(&v, "yaw").unwrap_or(0.0) as f32;
    let pitch = f(&v, "pitch").unwrap_or(0.0).clamp(-90.0, 90.0) as f32;
    let lines = lines_of(&v);
    let kind = match v.get("type").and_then(Value::as_str).unwrap_or("") {
        "hologram" => {
            if lines.is_empty() {
                return Err("у голограммы нет строк".into());
            }
            Kind::Holo
        }
        "npc" => {
            // имя в списке игроков: уникально и не совпадёт с ником (в нике не бывает §)
            let name = format!("§8npc{handle}");
            let mut uuid = [0u8; 16];
            uuid[..4].copy_from_slice(b"mc18");
            uuid[8..12].copy_from_slice(&handle.to_be_bytes());
            uuid[6] = 0x20; // версия 2: не настоящий аккаунт
            uuid[8] = (uuid[8] & 0x3F) | 0x80;
            let skin = skin_of(sh, owner, &v, &name)?;
            let look = v.get("look").and_then(Value::as_bool).unwrap_or(true);
            let hand = v.get("hand").and_then(item_of);
            let model = match v.get("model").and_then(Value::as_str).filter(|m| !m.is_empty()) {
                Some(id) => Some(ModelRef {
                    stamp: model_stamp(owner, id),
                    sha: model_of(owner, id)?,
                    scale: f(&v, "model_scale").unwrap_or(1.0).clamp(0.05, 16.0) as f32,
                    anim: v.get("model_anim").and_then(Value::as_str).unwrap_or("").chars().take(64).collect(),
                    owner: owner.to_string(),
                    id: id.to_string(),
                    click_anim: v.get("model_click_anim").and_then(Value::as_str).unwrap_or("").chars().take(64).collect(),
                }),
                None => None,
            };
            Kind::Npc { uuid, name, skin, look, hand, model }
        }
        "display" => {
            let item = v.get("item").and_then(item_of).ok_or("у витрины нет item {id, damage}")?;
            let spin = f(&v, "spin").unwrap_or(3.0).clamp(-45.0, 45.0) as f32;
            Kind::Show { item, spin }
        }
        "panel" => Kind::Panel { json: panel_json(owner, &v)? },
        "stand" => Kind::Stand(Box::new(stand_look(&v))),
        t => return Err(format!("неизвестный type «{t}» (hologram, npc, display, panel, stand)")),
    };
    // у стойки имя своё, строк над ней нет
    let lines = if matches!(kind, Kind::Stand(_)) { Vec::new() } else { lines };
    Ok(Ent { owner: owner.to_string(), world, x, y, z, yaw, pitch, lines, kind, eids: Vec::new(), ver: 0, spec: spec.to_string(), played: None })
}

/// Создать (handle 0) или заменить сущность модуля owner. Ошибка — в журнал, вернёт 0.
pub fn set(sh: &Shared, owner: &str, handle: u32, spec: &str) -> u32 {
    let h = if handle == 0 { with(|s| { s.next += 1; s.next }) } else { handle };
    if handle != 0 {
        match with(|s| s.ents.get(&handle).map(|e| (e.owner == owner, e.spec == spec))) {
            Some((true, true)) => return h, // то же описание — у игроков ничего не меняется
            Some((true, false)) => {}
            _ => {
                println!("[{owner}] сущность {handle}: нет такой у модуля");
                return 0;
            }
        }
    }
    let mut e = match parse(sh, owner, h, spec) {
        Ok(e) => e,
        Err(err) => {
            println!("[{owner}] сущность: {err}");
            return 0;
        }
    };
    let need = e.body() + e.lines.len();
    with(|s| {
        // eid те же, если их хватает (у зрителей сменится только содержимое)
        let old = s.ents.get(&h).map(|o| o.eids.clone()).unwrap_or_default();
        e.eids = if old.len() == need { old } else { (0..need).map(|_| sh.next_eid.fetch_add(1, std::sync::atomic::Ordering::Relaxed)).collect() };
        s.ver += 1;
        e.ver = s.ver;
        s.ents.insert(h, e);
    });
    h
}

pub fn remove(owner: &str, handle: u32) -> bool {
    with(|s| match s.ents.get(&handle) {
        Some(e) if e.owner == owner => {
            s.ents.remove(&handle);
            true
        }
        _ => false,
    })
}

/// Модуль выгружен: убрать его сущности и меню (окна у игроков закроются).
pub fn drop_owner(sh: &Shared, owner: &str) {
    let closed: Vec<i32> = with(|s| {
        s.ents.retain(|_, e| e.owner != owner);
        let ps: Vec<i32> = s.menus.iter().filter(|(_, m)| m.owner == owner).map(|(p, _)| *p).collect();
        for p in &ps {
            s.menus.remove(p);
        }
        ps
    });
    let players = sh.players.lock().unwrap();
    for p in closed {
        if let Some(pl) = players.get(&p) {
            send(&pl.tx, Buf::packet(0x2E).u8(MENU_WIN).take());
        }
    }
}

// ---------- пакеты ----------

fn fixed(v: f64) -> i32 {
    (v * 32.0).floor() as i32
}

fn angle(deg: f32) -> i8 {
    ((deg.rem_euclid(360.0)) * 256.0 / 360.0) as i32 as u8 as i8
}

fn stand(eid: i32, f: Frame, x: f64, y: f64, z: f64, yaw: f32, name: Option<&str>, marker: bool) -> Vec<u8> {
    let mut b = Buf::packet(0x0F);
    b.varint(eid).u8(30).i32(fixed(f.x(x))).i32(fixed(f.y(y))).i32(fixed(f.z(z))).i8(angle(yaw)).i8(0).i8(0).i16(0).i16(0).i16(0);
    b.u8(0).u8(0x20); // невидимая
    if let Some(n) = name {
        b.u8((4 << 5) | 2).string(n);
        b.u8(3).u8(1);
    }
    // 10: 0x01 маленькая, 0x02 без тяжести (клиент сам роняет сущности), 0x08 без подставки, 0x10 маркер (нет хитбокса)
    b.u8(10).u8(if marker { 0x01 | 0x02 | 0x08 | 0x10 } else { 0x02 | 0x08 });
    b.u8(0x7F);
    b.take()
}

/// Метаданные стойки; off — невидимая стойка, которая держит предмет левой руки.
fn stand_meta(b: &mut Buf, l: &StandLook, off: bool) {
    b.u8(0).u8(if l.invisible || off { 0x20 } else { 0 });
    let name = !off && !l.name.is_empty();
    b.u8((4 << 5) | 2).string(if name { &l.name } else { "" });
    b.u8(3).u8(u8::from(name && l.show_name));
    // без тяжести всегда: роняет стойку сервер (модуль), иначе у каждого игрока она упала бы по-своему
    let mut f = 0x02;
    if l.small {
        f |= 0x01;
    }
    if l.arms || off {
        f |= 0x04;
    }
    if !l.base || off {
        f |= 0x08;
    }
    if l.marker || off {
        f |= 0x10;
    }
    b.u8(10).u8(f);
    for (i, p) in l.pose.iter().enumerate() {
        // правой рукой помощника служит левая рука стойки
        let p = if off && i == 3 { &l.pose[2] } else { p };
        b.u8((7 << 5) | (11 + i as u8)).f32(p[0]).f32(p[1]).f32(p[2]);
    }
    b.u8(0x7F);
}

/// Где стоит помощник: его правая рука — на месте левой руки стойки (плечи в 12/16 блока друг от друга).
fn off_place(e: &Ent, l: &StandLook) -> (f64, f64) {
    let k = 0.75 * if l.small { 0.5 } else { 1.0 };
    let a = (e.yaw as f64).to_radians();
    (e.x + a.cos() * k, e.z + a.sin() * k)
}

fn stand_spawn(e: &Ent, l: &StandLook, f: Frame, off: bool) -> Vec<u8> {
    let (x, z) = if off { off_place(e, l) } else { (e.x, e.z) };
    let mut b = Buf::packet(0x0F);
    b.varint(e.eids[usize::from(off)]).u8(30).i32(fixed(f.x(x))).i32(fixed(f.y(e.y))).i32(fixed(f.z(z)));
    b.i8(angle(e.yaw)).i8(0).i8(angle(e.yaw)).i16(0).i16(0).i16(0);
    stand_meta(&mut b, l, off);
    b.take()
}

/// 0x04 с цветом кожаной брони (display.color) и блеском (пустой список чар).
fn wear(eid: i32, slot: i16, w: &Option<Wear>) -> Vec<u8> {
    let Some(w) = w else {
        return Buf::packet(0x04).varint(eid).i16(slot).i16(-1).take();
    };
    if w.color.is_none() && !w.glint && w.head.is_none() && w.fit.is_none() {
        return equip(eid, slot, w.item);
    }
    let mut b = Buf::packet(0x04);
    b.varint(eid).i16(slot).i16(w.item.0).u8(w.item.1).i16(w.item.2);
    nbt_name(&mut b, 10, "");
    if let Some(c) = w.color {
        nbt_name(&mut b, 10, "display");
        nbt_name(&mut b, 3, "color");
        b.i32(c);
        b.u8(0);
    }
    if w.glint {
        nbt_name(&mut b, 9, "ench");
        b.u8(10).i32(0);
    }
    if let Some(h) = &w.head {
        nbt_name(&mut b, 10, "SkullOwner");
        crate::heads::profile(&mut b, h);
    }
    if let Some(f) = &w.fit {
        nbt_name(&mut b, 8, "hoka");
        b.u16(f.len() as u16).bytes(f.as_bytes());
    }
    b.u8(0);
    b.take()
}

fn stand_wear(e: &Ent, l: &StandLook) -> Vec<Vec<u8>> {
    (0..5).map(|i| wear(e.eids[0], i as i16, &l.wear[i])).collect()
}

/// Помощник с предметом левой руки (если предмет есть).
fn stand_off(e: &Ent, l: &StandLook, f: Frame) -> Vec<Vec<u8>> {
    if l.wear[OFF].is_none() {
        return Vec::new();
    }
    vec![stand_spawn(e, l, f, true), wear(e.eids[1], 0, &l.wear[OFF])]
}

/// Стойка изменилась, а сущность та же: без мигания — метаданные, предметы, место. Помощника ставим заново.
fn stand_update(e: &Ent, l: &StandLook, f: Frame) -> Vec<Vec<u8>> {
    let mut m = Buf::packet(0x1C);
    m.varint(e.eids[0]);
    stand_meta(&mut m, l, false);
    let mut out = vec![m.take()];
    out.extend(stand_wear(e, l));
    out.push(tp(e.eids[0], f, e.x, e.y, e.z, e.yaw, 0.0));
    out.push(destroy(&e.eids[1..2]));
    out.extend(stand_off(e, l, f));
    out
}

fn name_meta(eid: i32, name: &str) -> Vec<u8> {
    Buf::packet(0x1C).varint(eid).u8((4 << 5) | 2).string(name).u8(3).u8(u8::from(!name.is_empty())).u8(0x7F).take()
}

fn destroy(eids: &[i32]) -> Vec<u8> {
    let mut b = Buf::packet(0x13);
    b.varint(eids.len() as i32);
    for e in eids {
        b.varint(*e);
    }
    b.take()
}

fn tp(eid: i32, f: Frame, x: f64, y: f64, z: f64, yaw: f32, pitch: f32) -> Vec<u8> {
    Buf::packet(0x18).varint(eid).i32(fixed(f.x(x))).i32(fixed(f.y(y))).i32(fixed(f.z(z))).i8(angle(yaw)).i8(angle(pitch)).bool(true).take()
}

fn equip(eid: i32, slot: i16, it: Item) -> Vec<u8> {
    let mut b = Buf::packet(0x04);
    b.varint(eid).i16(slot);
    crate::survival::write_slot(&mut b, Some(it));
    b.take()
}

/// Пакеты появления сущности у зрителя; команда (скрыть имя НПС) — её имя для удаления.
fn spawn(e: &Ent, f: Frame) -> (Vec<Vec<u8>>, Option<String>, Option<[u8; 16]>) {
    let mut out = Vec::new();
    let mut team = None;
    let mut tab = None;
    match &e.kind {
        Kind::Holo => {}
        Kind::Npc { uuid, name, skin, hand, model, .. } => {
            if let Some(s) = skin {
                out.push(s.clone()); // до появления: загрузчик берёт скин по имени из списка игроков
            }
            out.push(Buf::packet(0x38).varint(0).varint(1).uuid(uuid).string(name).varint(0).varint(0).varint(0).bool(false).take());
            let mut b = Buf::packet(0x0C);
            b.varint(e.eids[0]).uuid(uuid).i32(fixed(f.x(e.x))).i32(fixed(f.y(e.y))).i32(fixed(f.z(e.z))).i8(angle(e.yaw)).i8(angle(e.pitch)).i16(0);
            b.u8((3 << 5) | 6).f32(20.0).u8(10).u8(0x7F).u8(0x7F);
            out.push(b.take());
            out.push(Buf::packet(0x19).varint(e.eids[0]).i8(angle(e.yaw)).take());
            if let Some(h) = hand {
                out.push(equip(e.eids[0], 0, *h));
            }
            // модель Blockbench: клиент рисует её вместо игрока (нет в кэше — попросит по хэшу)
            if let Some(m) = model {
                out.push(Buf::packet(0x3F).string("MC189|Model").u8(1).string(&m.sha).take());
                out.push(Buf::packet(0x3F).string("MC189|Model").u8(3).i32(e.eids[0]).string(&m.sha).f32(m.scale).string(&m.anim).take());
            } else {
                // модели нет (или её убрали): клиент забывает прежнюю привязку этого eid — снова обычный игрок
                out.push(Buf::packet(0x3F).string("MC189|Model").u8(4).i32(e.eids[0]).take());
            }
            // имя над головой скрыто: команда с nameTagVisibility never; подпись — строки голограммы
            let t = format!("mc189n{}", e.eids[0]);
            out.push(Buf::packet(0x3E).string(&t).u8(0).string("").string("").string("").u8(0).string("never").u8(15).varint(1).string(name).take());
            team = Some(t);
            tab = Some(*uuid);
        }
        Kind::Show { item, .. } => {
            out.push(stand(e.eids[0], f, e.x, e.y, e.z, e.yaw, None, false));
            out.push(equip(e.eids[0], 4, *item));
        }
        Kind::Stand(l) => {
            out.push(stand_spawn(e, l, f, false));
            out.extend(stand_wear(e, l));
            out.extend(stand_off(e, l, f));
        }
        // панель: загрузчик рисует сам по мировым координатам (сдвиг окна высоты и образ мира — у клиента)
        Kind::Panel { json } => {
            out.push(Buf::packet(0x3F).string("MC189|Holo").u8(1).i32(e.eids[0]).f64(f.x(e.x)).f64(e.y).f64(f.z(e.z)).string(json).take());
        }
    }
    for (i, l) in e.lines.iter().enumerate() {
        let eid = e.eids[e.body() + i];
        out.push(stand(eid, f, e.x, e.line_y(i), e.z, 0.0, (!l.is_empty()).then_some(l.as_str()), true));
    }
    (out, team, tab)
}

fn unspawn(seen: &Seen) -> Vec<Vec<u8>> {
    if let Some(id) = seen.panel {
        return vec![Buf::packet(0x3F).string("MC189|Holo").u8(2).i32(id).take()];
    }
    let mut out = vec![destroy(&seen.eids)];
    if let Some(t) = &seen.team {
        out.push(Buf::packet(0x3E).string(t).u8(1).take());
    }
    if let Some((_, uuid)) = seen.tab {
        out.push(Buf::packet(0x38).varint(4).varint(1).uuid(&uuid).take());
    }
    out
}

fn reposition(e: &Ent, f: Frame) -> Vec<Vec<u8>> {
    let mut out = Vec::new();
    if matches!(e.kind, Kind::Panel { .. }) {
        return out; // мировые координаты — клиент сам переводит в своё окно
    }
    if let Kind::Stand(l) = &e.kind {
        out.push(tp(e.eids[0], f, e.x, e.y, e.z, e.yaw, 0.0));
        if l.wear[OFF].is_some() {
            let (x, z) = off_place(e, l);
            out.push(tp(e.eids[1], f, x, e.y, z, e.yaw, 0.0));
        }
        return out;
    }
    if e.body() == 1 {
        out.push(tp(e.eids[0], f, e.x, e.y, e.z, e.yaw, e.pitch));
    }
    for i in 0..e.lines.len() {
        out.push(tp(e.eids[e.body() + i], f, e.x, e.line_y(i), e.z, 0.0, 0.0));
    }
    out
}

// ---------- тик: кто что видит ----------

struct Eye {
    eid: i32,
    wid: usize,
    wy: i32,
    x: f64,
    y: f64,
    z: f64,
    tx: UnboundedSender<Out>,
}

/// Раз в 50 мс (поток ядра, main.rs): показать/спрятать/подвинуть сущности у всех игроков.
pub fn tick(sh: &Shared, n: u64) {
    if n % 20 == 0 {
        reload_models();
    }
    let eyes: Vec<Eye> = sh
        .players
        .lock()
        .unwrap()
        .iter()
        .map(|(id, p)| Eye { eid: *id, wid: p.wid, wy: p.wy, x: p.x, y: p.y, z: p.z, tx: p.tx.clone() })
        .collect();
    let now = Instant::now();
    let mut out: Vec<(UnboundedSender<Out>, Vec<u8>)> = Vec::new();
    with(|s| {
        s.views.retain(|eid, _| eyes.iter().any(|e| e.eid == *eid));
        s.clicks.retain(|_, t| now.duration_since(*t) < Duration::from_secs(2));
        // витрины крутятся у всех одинаково
        for e in s.ents.values_mut() {
            if let Kind::Show { spin, .. } = e.kind {
                e.yaw = (e.yaw + spin).rem_euclid(360.0);
            }
        }
        for eye in &eyes {
            let v = s.views.entry(eye.eid).or_default();
            if v.wid != eye.wid {
                // другой мир: клиент уже забыл все сущности (Respawn) — не шлём удаление
                v.seen.clear();
                v.wid = eye.wid;
            }
            let shifted = v.wy != eye.wy;
            v.wy = eye.wy;
            let gone: Vec<u32> = v.seen.keys().filter(|h| !s.ents.contains_key(h)).copied().collect();
            for h in gone {
                let seen = v.seen.remove(&h).unwrap();
                out.extend(unspawn(&seen).into_iter().map(|b| (eye.tx.clone(), b)));
            }
            for (h, e) in s.ents.iter() {
                let (dx, dy, dz) = (e.x - eye.x, e.y - eye.y, e.z - eye.z);
                let near = e.world == eye.wid && dx * dx + dz * dz < VIEW * VIEW && dy.abs() < VIEW;
                let fr = Frame::view(eye.wid, eye.wy, eye.x, eye.z, e.x, e.z);
                match v.seen.get_mut(h) {
                    Some(seen) if !near || seen.ver != e.ver => {
                        let seen = v.seen.remove(h).unwrap();
                        let only_text = near && seen.eids == e.eids && matches!(e.kind, Kind::Holo);
                        if only_text {
                            // та же голограмма, новый текст/место: без мигания
                            for (i, l) in e.lines.iter().enumerate() {
                                out.push((eye.tx.clone(), name_meta(e.eids[i], l)));
                            }
                            out.extend(reposition(e, fr).into_iter().map(|b| (eye.tx.clone(), b)));
                            v.seen.insert(*h, Seen { ver: e.ver, ..seen });
                            continue;
                        }
                        if let (true, Kind::Stand(l)) = (near && seen.eids == e.eids, &e.kind) {
                            out.extend(stand_update(e, l, fr).into_iter().map(|b| (eye.tx.clone(), b)));
                            v.seen.insert(*h, Seen { ver: e.ver, ..seen });
                            continue;
                        }
                        out.extend(unspawn(&seen).into_iter().map(|b| (eye.tx.clone(), b)));
                        if near {
                            let (pk, team, tab) = spawn(e, fr);
                            out.extend(pk.into_iter().map(|b| (eye.tx.clone(), b)));
                            v.seen.insert(*h, Seen { panel: matches!(e.kind, Kind::Panel { .. }).then_some(e.eids[0]), ver: e.ver, eids: e.eids.clone(), team, tab: tab.map(|u| (now + TAB_HIDE, u)), look: None });
                        }
                    }
                    Some(seen) => {
                        if shifted {
                            out.extend(reposition(e, fr).into_iter().map(|b| (eye.tx.clone(), b)));
                        }
                        if let Some((at, uuid)) = seen.tab {
                            if now >= at {
                                out.push((eye.tx.clone(), Buf::packet(0x38).varint(4).varint(1).uuid(&uuid).take()));
                                seen.tab = None;
                            }
                        }
                        match &e.kind {
                            Kind::Npc { look: true, .. } => {
                                // смотрит на этого игрока, пока он рядом (у каждого — на себя)
                                let (yaw, pitch) = if dx * dx + dz * dz < LOOK * LOOK && dy.abs() < LOOK {
                                    let (lx, ly, lz) = (-dx, eye.y + 1.62 - (e.y + 1.62), -dz);
                                    let yaw = (lz.atan2(lx).to_degrees() - 90.0) as f32;
                                    let pitch = -(ly.atan2((lx * lx + lz * lz).sqrt()).to_degrees()) as f32;
                                    (angle(yaw), angle(pitch))
                                } else {
                                    (angle(e.yaw), angle(e.pitch))
                                };
                                if seen.look != Some((yaw, pitch)) {
                                    seen.look = Some((yaw, pitch));
                                    out.push((eye.tx.clone(), Buf::packet(0x16).varint(e.eids[0]).i8(yaw).i8(pitch).bool(true).take()));
                                    out.push((eye.tx.clone(), Buf::packet(0x19).varint(e.eids[0]).i8(yaw).take()));
                                }
                            }
                            Kind::Show { .. } if n % 2 == 0 => {
                                out.push((eye.tx.clone(), Buf::packet(0x16).varint(e.eids[0]).i8(angle(e.yaw)).i8(0).bool(true).take()));
                            }
                            _ => {}
                        }
                    }
                    None if near => {
                        let (pk, team, tab) = spawn(e, fr);
                        out.extend(pk.into_iter().map(|b| (eye.tx.clone(), b)));
                        v.seen.insert(*h, Seen { panel: matches!(e.kind, Kind::Panel { .. }).then_some(e.eids[0]), ver: e.ver, eids: e.eids.clone(), team, tab: tab.map(|u| (now + TAB_HIDE, u)), look: None });
                    }
                    None => {}
                }
            }
        }
    });
    for (tx, b) in out {
        send(&tx, b);
    }
}

/// 0x02 от игрока: клик по сущности. true — это сущность лобби (обработана или нет — ядру делать нечего).
pub fn click(sh: &Shared, player: i32, target: i32, kind: i32) -> bool {
    let mut play: Option<(Vec<u8>, Vec<i32>)> = None;
    let hit = with(|s| {
        let (h, owner) = s.ents.iter().find(|(_, e)| e.eids.contains(&target)).map(|(h, e)| (*h, e.owner.clone()))?;
        let now = Instant::now();
        let action = if kind == 1 { mc189_module_api::click::LEFT } else { mc189_module_api::click::RIGHT };
        // ПКМ 1.8.9 — два пакета подряд (INTERACT_AT и INTERACT): засчитываем один
        let key = (player, h * 2 + action);
        if s.clicks.get(&key).is_some_and(|t| now.duration_since(*t) < CLICK_GAP) {
            return Some(None);
        }
        s.clicks.insert(key, now);
        // анимация по клику: всем, у кого НПС сейчас показан (MC189|Model 5 PLAY eid анимация)
        if let Some(e) = s.ents.get_mut(&h) {
            if let Kind::Npc { model: Some(m), .. } = &e.kind {
                if !m.click_anim.is_empty() && e.played.map_or(true, |t| now.duration_since(t) >= CLICK_ANIM_GAP) && !e.eids.is_empty() {
                    e.played = Some(now);
                    let pkt = Buf::packet(0x3F).string("MC189|Model").u8(5).i32(e.eids[0]).string(&m.click_anim).take();
                    let who: Vec<i32> = s.views.iter().filter(|(_, v)| v.seen.contains_key(&h)).map(|(p, _)| *p).collect();
                    play = Some((pkt, who));
                }
            }
        }
        Some(Some((owner, h, action)))
    });
    if let Some((pkt, who)) = play {
        let players = sh.players.lock().unwrap();
        for p in who {
            if let Some(pl) = players.get(&p) {
                send(&pl.tx, pkt.clone());
            }
        }
    }
    match hit {
        None => false,
        Some(None) => true,
        Some(Some((owner, h, action))) => {
            crate::modules::entity_click(&owner, player, h, action);
            true
        }
    }
}

/// Игрок вышел: меню закрыто (модулю — событие), его состояние видимости — прочь.
pub fn forget(player: i32) {
    crate::clientmods::forget(player);
    let m = with(|s| {
        s.views.remove(&player);
        s.clicks.retain(|(p, _), _| *p != player);
        s.menus.remove(&player)
    });
    if let Some(m) = m {
        crate::modules::menu_closed(&m.owner, player, &m.id);
    }
}

// ---------- меню ----------

fn menu_item(v: &Value) -> Option<(usize, MenuItem)> {
    let slot = v.get("slot")?.as_u64()? as usize;
    // голова с картинкой (ABI 8, docs/HEADS.md): "head" — хэш текстуры
    let item = match v.get("head").and_then(Value::as_str).map(str::to_ascii_lowercase).filter(|h| crate::heads::valid_hash(h)) {
        Some(h) => (crate::heads::ITEM, 1, crate::heads::PLAYER, crate::heads::learn(&h, v.get("name").and_then(Value::as_str).unwrap_or("Голова"))),
        None => item_of(v)?,
    };
    let name = v.get("name").and_then(Value::as_str).map(|s| s.chars().take(256).collect());
    let lore = v.get("lore").and_then(Value::as_array).map_or_else(Vec::new, |a| {
        a.iter().take(32).map(|l| l.as_str().unwrap_or("").chars().take(256).collect()).collect()
    });
    let glow = v.get("glow").and_then(Value::as_bool).unwrap_or(false);
    Some((slot, MenuItem { item, name, lore, glow }))
}

fn nbt_str(b: &mut Buf, s: &str) {
    b.i16(s.len() as i16).bytes(s.as_bytes());
}

fn nbt_name(b: &mut Buf, ty: u8, name: &str) {
    b.u8(ty);
    nbt_str(b, name);
}

/// Ячейка меню: своё имя и описание (NBT display), блеск — пустой список чар и HideFlags.
fn write_menu_slot(b: &mut Buf, m: &Option<MenuItem>) {
    let Some(m) = m else {
        b.i16(-1);
        return;
    };
    if m.name.is_none() && m.lore.is_empty() && !m.glow {
        return crate::survival::write_slot(b, Some(m.item));
    }
    b.i16(m.item.0).u8(m.item.1).i16(m.item.2);
    nbt_name(b, 10, "");
    if let Some((hash, _)) = (m.item.0 == crate::heads::ITEM && m.item.2 == crate::heads::PLAYER && m.item.3 != 0).then(|| crate::heads::get(m.item.3)).flatten() {
        nbt_name(b, 10, "SkullOwner");
        crate::heads::profile(b, &hash);
    }
    nbt_name(b, 10, "display");
    if let Some(n) = &m.name {
        nbt_name(b, 8, "Name");
        nbt_str(b, n);
    }
    if !m.lore.is_empty() {
        nbt_name(b, 9, "Lore");
        b.u8(8).i32(m.lore.len() as i32);
        for l in &m.lore {
            nbt_str(b, l);
        }
    }
    b.u8(0);
    if m.glow {
        nbt_name(b, 9, "ench");
        b.u8(10).i32(0);
        nbt_name(b, 3, "HideFlags");
        b.i32(63);
    }
    b.u8(0);
}

fn menu_items(m: &Menu) -> Vec<u8> {
    let mut b = Buf::packet(0x30);
    b.u8(MENU_WIN).i16(m.size as i16);
    for it in &m.items {
        write_menu_slot(&mut b, it);
    }
    b.take()
}

/// Открыть (или обновить) меню модуля owner у игрока.
pub fn menu_open(sh: &Shared, owner: &str, player: i32, spec: &str) -> bool {
    let v: Value = match serde_json::from_str(spec) {
        Ok(v) => v,
        Err(e) => {
            println!("[{owner}] меню: JSON: {e}");
            return false;
        }
    };
    let id: String = v.get("id").and_then(Value::as_str).unwrap_or("").chars().take(64).collect();
    let rows = v.get("rows").and_then(Value::as_u64).unwrap_or(3).clamp(1, 6) as usize;
    let title: String = v.get("title").and_then(Value::as_str).unwrap_or("").chars().take(32).collect();
    let size = rows * 9;
    let mut items = vec![None; size];
    for it in v.get("items").and_then(Value::as_array).into_iter().flatten() {
        if let Some((slot, mi)) = menu_item(it).filter(|(s, _)| *s < size) {
            items[slot] = Some(mi);
        }
    }
    let tx = match sh.players.lock().unwrap().get(&player) {
        Some(p) => p.tx.clone(),
        None => return false,
    };
    let m = Menu { owner: owner.to_string(), id, size, items };
    let (reopen, replaced) = with(|s| {
        let same = s.menus.get(&player).is_some_and(|o| o.owner == m.owner && o.id == m.id && o.size == m.size);
        let old = if same { None } else { s.menus.remove(&player) };
        (!same, old)
    });
    // чужое меню заменено — его модулю событие; своё модуль сменил сам — без события (он и так знает,
    // а событие из его же вызова пришло бы под его замком)
    if let Some(o) = replaced.filter(|o| o.owner != owner) {
        crate::modules::menu_closed(&o.owner, player, &o.id);
    }
    if reopen {
        let t = serde_json::to_string(&serde_json::json!({ "text": title })).unwrap_or_default();
        send(&tx, Buf::packet(0x2D).u8(MENU_WIN).string("minecraft:chest").string(&t).u8(size as u8).take());
    }
    send(&tx, menu_items(&m));
    with(|s| s.menus.insert(player, m));
    true
}

pub fn menu_close(sh: &Shared, owner: &str, player: i32) -> bool {
    let ok = with(|s| match s.menus.get(&player) {
        Some(m) if m.owner == owner => {
            s.menus.remove(&player);
            true
        }
        _ => false,
    });
    if ok {
        if let Some(p) = sh.players.lock().unwrap().get(&player) {
            send(&p.tx, Buf::packet(0x2E).u8(MENU_WIN).take());
        }
    }
    ok
}

/// Клик в окне меню (соединение игрока): (владелец, id, размер, пакет с ячейками меню для отката клиента).
pub fn menu_clicked(player: i32) -> Option<(String, String, usize, Vec<u8>)> {
    with(|s| s.menus.get(&player).map(|m| (m.owner.clone(), m.id.clone(), m.size, menu_items(m))))
}

/// Окно меню закрыто игроком.
pub fn menu_closed_by(player: i32) {
    if let Some(m) = with(|s| s.menus.remove(&player)) {
        crate::modules::menu_closed(&m.owner, player, &m.id);
    }
}

/// Для проверок: сколько сущностей у ядра.
#[allow(dead_code)]
pub fn count() -> usize {
    with(|s| s.ents.len())
}

/// Поток тика: сущности лобби и событие tick модулей ABI 4, 20 раз в секунду.
pub fn start(sh: Arc<Shared>) {
    std::thread::Builder::new()
        .name("lobby-tick".into())
        .spawn(move || {
            let mut n: u64 = 0;
            loop {
                let t0 = Instant::now();
                tick(&sh, n);
                crate::clientmods::tick(&sh, n);
                crate::modules::tick();
                n += 1;
                let dt = t0.elapsed();
                std::thread::sleep(Duration::from_millis(50).saturating_sub(dt));
            }
        })
        .expect("поток lobby-tick");
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stand_packets() {
        let spec = serde_json::json!({ "pose": { "head": [10, -20, 400], "larm": [-90, 0, 5] }, "base": false, "name": "§aИмя", "show_name": true,
            "wear": { "chest": { "id": 299, "color": 0x1234567, "glint": true }, "off": { "id": 276 }, "boots": { "id": 0 } } });
        let l = stand_look(&spec);
        assert_eq!(l.pose[0], [10.0, -20.0, 360.0]);
        assert!(l.arms && !l.base && !l.invisible && l.wear[1].is_none());
        let w = l.wear[3].clone().unwrap();
        assert_eq!((w.item.0, w.color, w.glint), (299, Some(0x234567), true));
        // броня с цветом читается как обычная ячейка с NBT
        let raw = wear(7, 3, &l.wear[3]);
        let mut r = crate::proto::Reader::new(&raw);
        assert_eq!((r.varint().unwrap(), r.varint().unwrap(), r.i16().unwrap()), (0x04, 7, 3));
        assert_eq!(r.slot().unwrap().unwrap().0, 299);
        assert!(raw.windows(9).any(|x| x == [b'c', b'o', b'l', b'o', b'r', 0, 0x23, 0x45, 0x67]));
        assert_eq!(wear(7, 1, &None), Buf::packet(0x04).varint(7).i16(1).i16(-1).take());
        // голова с картинкой и своё положение в руке
        let hash = "a".repeat(64);
        let l2 = stand_look(&serde_json::json!({ "wear": { "hand": { "id": 397, "damage": 3, "head": hash, "fit": [0.5, 0, -1, 0, 90, 0, 2] }, "off": { "id": 1, "head": hash, "fit": [1, 2] } } }));
        let raw = wear(7, 0, &l2.wear[0]);
        let mut r = crate::proto::Reader::new(&raw);
        assert_eq!((r.varint().unwrap(), r.varint().unwrap(), r.i16().unwrap()), (0x04, 7, 0));
        let s = r.slot().unwrap().unwrap();
        assert_eq!((s.0, s.1, s.2), (397, 1, 3));
        assert!(raw.windows(16).any(|x| x == b"0.5 0 -1 0 90 0 "));
        assert!(l2.wear[OFF].as_ref().is_some_and(|w| w.head.is_none() && w.fit.is_none()));
        // левая рука при взгляде на юг — на востоке
        let mut e = Ent { owner: "t".into(), world: 0, x: 10.0, y: 5.0, z: 20.0, yaw: 0.0, pitch: 0.0, lines: vec![], kind: Kind::Stand(Box::new(l.clone())), eids: vec![1, 2], ver: 1, spec: String::new(), played: None };
        let (x, z) = off_place(&e, &l);
        assert!((x - 10.75).abs() < 1e-9 && (z - 20.0).abs() < 1e-9);
        e.yaw = 90.0;
        let (x, z) = off_place(&e, &l);
        assert!((x - 10.0).abs() < 1e-9 && (z - 20.75).abs() < 1e-9);
        // метаданные: имя показано, помощник без имени, невидим и с позой левой руки в правой
        let mut b = Buf::packet(0x1C);
        stand_meta(&mut b, &l, true);
        let off = b.take();
        assert_eq!(off[1..3], [0, 0x20]);
        let at = off.iter().position(|x| *x == (7 << 5) | 14).unwrap();
        assert_eq!(off[at + 1..at + 5], (-90f32).to_be_bytes());
    }

    #[test]
    fn menu_slot_with_name_lore_glow_is_valid_nbt() {
        let m = Some(MenuItem { item: (130, 1, 0, 0), name: Some("§aКейс".into()), lore: vec!["a".into(), "b".into()], glow: true });
        let mut b = Buf::packet(0x2F);
        write_menu_slot(&mut b, &m);
        let raw = b.take();
        let mut r = crate::proto::Reader::new(&raw);
        r.varint().unwrap();
        let s = r.slot().unwrap().unwrap();
        assert_eq!((s.0, s.1, s.2), (130, 1, 0));
        assert_eq!(r.remaining(), 0, "NBT прочитан целиком");
    }

    #[test]
    fn angles_wrap() {
        assert_eq!(angle(0.0), 0);
        assert_eq!(angle(360.0), 0);
        assert_eq!(angle(90.0), 64);
        assert_eq!(angle(-90.0), -64);
    }
}
