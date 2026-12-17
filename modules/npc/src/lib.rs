//! НПС (docs/LOBBY.md §5): «игроки» лобби со скином, подписью над головой, предметом в руке и действиями по клику.
//! Хранятся в module/npc/npcs.json, показывает ядро (виртуальные сущности ABI 4). Скин — ник игрока (ядро сохраняет
//! его PNG в module/npc/skins/) или свой файл в module/npc/. Модель Blockbench — поле model (docs/LOBBY.md §7).
//! Редактор в игре — /npc edit (MC189|NpcEd, JSON как у редактора голограмм; docs/LOBBY.md §5).
use mc189_module_api::*;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::BTreeMap;
use std::sync::Mutex;
use std::time::SystemTime;

const DIR: &str = "module/npc";
const FILE: &str = "module/npc/npcs.json";
const PERM: &str = "npc.admin";
const CH: &str = "MC189|NpcEd";
/// зоны нажатия всех НПС — клиентскому модулю modules189/npc (docs/NPC-HITBOX.md)
const CH_BOX: &str = "MC189|NpcBox";
const MAX_LINES: usize = 8;
const MAX_LINE: usize = 64;
const MAX_ACTIONS: usize = 16;
const MAX_ACTION: usize = 200;

#[derive(Serialize, Deserialize, Clone, Default)]
struct Npc {
    world: u32,
    x: f64,
    y: f64,
    z: f64,
    #[serde(default)]
    yaw: f32,
    #[serde(default)]
    pitch: f32,
    #[serde(default)]
    lines: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    skin_player: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    skin_file: Option<String>,
    #[serde(default)]
    slim: bool,
    #[serde(default = "yes")]
    look: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    hand: Option<Hand>,
    /// модель Blockbench: module/npc/models/<model>.bbmodel (docs/LOBBY.md §7)
    #[serde(default, skip_serializing_if = "String::is_empty")]
    model: String,
    #[serde(default = "one", skip_serializing_if = "is_one")]
    model_scale: f32,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    model_anim: String,
    /// анимация по клику: проигрывается один раз у всех, кто видит НПС (сундук открывается и т.п.)
    #[serde(default, skip_serializing_if = "String::is_empty")]
    click_anim: String,
    /// действия по ПКМ: "msg:<текст>", "cmd:<команда от игрока>", "console:<команда консоли>"; {player} — ник
    #[serde(default)]
    actions: Vec<String>,
    /// зона нажатия; нет — по размеру модели
    #[serde(default, skip_serializing_if = "Option::is_none")]
    hit: Option<Hitbox>,
}

/// Куда нажимать: auto — по модели, own — свои размеры (блоков; w — запад-восток, d — север-юг) и сдвиг от ног, off — как у игрока.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(default)]
struct Hitbox {
    mode: String,
    w: f64,
    h: f64,
    d: f64,
    x: f64,
    y: f64,
    z: f64,
}

impl Default for Hitbox {
    fn default() -> Self {
        Hitbox { mode: "auto".into(), w: 1.0, h: 2.0, d: 1.0, x: 0.0, y: 0.0, z: 0.0 }
    }
}

impl Hitbox {
    /// Проверить и поджать до разумного; None — обычная настройка, хранить нечего.
    fn clean(mut self) -> Result<Option<Hitbox>, String> {
        if !matches!(self.mode.as_str(), "auto" | "own" | "off") {
            return Err("зона нажатия: auto, own или off".into());
        }
        if ![self.w, self.h, self.d, self.x, self.y, self.z].iter().all(|v| v.is_finite()) {
            return Err("зона нажатия: нужны числа".into());
        }
        for v in [&mut self.w, &mut self.h, &mut self.d] {
            *v = v.clamp(0.1, 24.0);
        }
        for v in [&mut self.x, &mut self.y, &mut self.z] {
            *v = v.clamp(-24.0, 24.0);
        }
        Ok(Some(self).filter(|h| *h != Hitbox::default()))
    }
}

#[derive(Serialize, Deserialize, Clone, Copy)]
struct Hand {
    id: i16,
    #[serde(default)]
    damage: i16,
}

fn yes() -> bool {
    true
}

fn one() -> f32 {
    1.0
}

fn is_one(v: &f32) -> bool {
    *v == 1.0
}

#[derive(Default)]
struct St {
    npcs: BTreeMap<String, Npc>,
    handles: BTreeMap<String, u32>,
    /// анимации моделей для редактора: имя → (время файла, названия)
    anims: BTreeMap<String, (Option<SystemTime>, Vec<String>)>,
}

#[derive(Default)]
struct Npcs {
    st: Mutex<St>,
}

fn color(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut it = s.chars().peekable();
    while let Some(c) = it.next() {
        if c == '&' && it.peek().is_some_and(|n| n.is_ascii_hexdigit() || "klmnorKLMNOR".contains(*n)) {
            out.push('§');
        } else {
            out.push(c);
        }
    }
    out
}

fn valid_id(id: &str) -> bool {
    !id.is_empty() && id.len() <= 32 && id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

fn spec(n: &Npc) -> String {
    let mut v = serde_json::json!({
        "type": "npc", "world": n.world, "x": n.x, "y": n.y, "z": n.z, "yaw": n.yaw, "pitch": n.pitch,
        "lines": n.lines.iter().map(|l| color(l)).collect::<Vec<_>>(), "look": n.look, "slim": n.slim,
    });
    if let Some(sp) = &n.skin_player {
        v["skin_player"] = sp.clone().into();
    }
    if let Some(f) = &n.skin_file {
        v["skin_file"] = f.clone().into();
    }
    if let Some(h) = n.hand {
        v["hand"] = serde_json::json!({ "id": h.id, "damage": h.damage });
    }
    if !n.model.is_empty() {
        v["model"] = n.model.clone().into();
        v["model_scale"] = n.model_scale.into();
        if !n.model_anim.is_empty() {
            v["model_anim"] = n.model_anim.clone().into();
        }
        if !n.click_anim.is_empty() {
            v["model_click_anim"] = n.click_anim.clone().into();
        }
    }
    v.to_string()
}

fn load() -> Result<BTreeMap<String, Npc>, String> {
    match std::fs::read_to_string(FILE) {
        Ok(t) => serde_json::from_str(&t).map_err(|e| format!("{FILE}: {e}")),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(BTreeMap::new()),
        Err(e) => Err(format!("{FILE}: {e}")),
    }
}

fn save(n: &BTreeMap<String, Npc>) -> Result<(), String> {
    std::fs::create_dir_all("module/npc").map_err(|e| e.to_string())?;
    let tmp = format!("{FILE}.tmp");
    std::fs::write(&tmp, serde_json::to_string_pretty(n).unwrap()).map_err(|e| e.to_string())?;
    std::fs::rename(&tmp, FILE).map_err(|e| e.to_string())
}

/// Действие с подстановкой ника: (вид, текст).
fn action(a: &str, player: &str) -> Option<(&'static str, String)> {
    let (k, t) = a.split_once(':')?;
    let t = t.trim().replace("{player}", player);
    match k {
        "msg" => Some(("msg", color(&t))),
        "cmd" => Some(("cmd", t)),
        "console" => Some(("console", t)),
        _ => None,
    }
}

// ---------- редактор в игре (MC189|NpcEd) ----------

/// Имена файлов в папке модуля с расширением ext (без расширения, если strip), по алфавиту.
fn files(dir: &str, ext: &str, strip: bool) -> Vec<String> {
    let mut v: Vec<String> = std::fs::read_dir(dir)
        .map(|r| {
            r.flatten()
                .filter(|e| e.file_type().is_ok_and(|t| t.is_file()))
                .filter_map(|e| e.file_name().to_str().map(str::to_string))
                .filter(|n| !n.starts_with('.') && n.to_ascii_lowercase().ends_with(ext))
                .map(|n| if strip { n[..n.len() - ext.len()].to_string() } else { n })
                .collect()
        })
        .unwrap_or_default();
    v.sort();
    v
}

/// Модели: module/npc/models/<имя>.bbmodel.
fn models() -> Vec<String> {
    files(&format!("{DIR}/models"), ".bbmodel", true)
}

/// Файлы скинов (значение skin_file — путь внутри module/npc/): *.png в корне и skins/*.png.
fn skins() -> Vec<String> {
    let mut v = files(DIR, ".png", false);
    v.extend(files(&format!("{DIR}/skins"), ".png", false).into_iter().map(|f| format!("skins/{f}")));
    v
}

/// Названия анимаций из .bbmodel ("animations"[].name).
fn anim_names(bb: &Value) -> Vec<String> {
    bb.get("animations")
        .and_then(Value::as_array)
        .map(|a| a.iter().filter_map(|x| x.get("name").and_then(Value::as_str)).map(str::to_string).collect())
        .unwrap_or_default()
}

/// Поворот (yaw Minecraft), чтобы из (nx, nz) смотреть на (px, pz).
fn yaw_to(nx: f64, nz: f64, px: f64, pz: f64) -> f32 {
    let (dx, dz) = (px - nx, pz - nz);
    if dx.abs() < 1e-6 && dz.abs() < 1e-6 {
        return 0.0;
    }
    ((-dx).atan2(dz).to_degrees() as f32 * 10.0).round() / 10.0
}

fn valid_nick(n: &str) -> bool {
    (1..=16).contains(&n.len()) && n.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
}

/// Путь PNG внутри папки модуля, без выхода наружу.
fn valid_skin_file(f: &str) -> bool {
    !f.is_empty()
        && f.len() <= 96
        && f.to_ascii_lowercase().ends_with(".png")
        && !f.starts_with('/')
        && !f.contains('\\')
        && !f.contains(':')
        && f.split('/').all(|p| !p.is_empty() && p != "." && p != "..")
}

/// Подпись одной строкой для /npc name: «-» — убрать.
fn caption(text: &str) -> Result<Vec<String>, String> {
    let t = text.trim();
    if t == "-" {
        Ok(Vec::new())
    } else if t.is_empty() {
        Err("Текст подписи пуст (убрать — /npc name <id> -)".into())
    } else if t.chars().count() > MAX_LINE {
        Err(format!("Подпись длиннее {MAX_LINE} символов"))
    } else {
        Ok(vec![t.to_string()])
    }
}

/// Редактируемые поля НПС для редактора.
fn npc_json(n: &Npc) -> Value {
    json!({
        "world": n.world, "x": n.x, "y": n.y, "z": n.z, "yaw": n.yaw,
        "lines": n.lines,
        "skin_player": n.skin_player.clone().unwrap_or_default(),
        "skin_file": n.skin_file.clone().unwrap_or_default(),
        "slim": n.slim, "look": n.look,
        "model": n.model, "model_scale": n.model_scale, "model_anim": n.model_anim, "click_anim": n.click_anim,
        "actions": n.actions,
        "hand": n.hand.map(|h| h.id),
        "hit": n.hit.clone().unwrap_or_default(),
    })
}

fn strings(v: &Value, key: &str) -> Result<Option<Vec<String>>, String> {
    match v.get(key) {
        None | Some(Value::Null) => Ok(None),
        Some(Value::Array(a)) => a.iter().map(|x| x.as_str().map(str::to_string).ok_or_else(|| format!("{key}: не строка"))).collect::<Result<_, _>>().map(Some),
        _ => Err(format!("{key}: нужен список строк")),
    }
}

fn text(v: &Value, key: &str) -> Option<String> {
    v.get(key).and_then(Value::as_str).map(|s| s.trim().to_string())
}

/// Правка из редактора: проверить всё и только потом применить (ошибка — НПС не меняется).
/// Нет поля — остаётся как было. models — доступные модели (module/npc/models).
/// Поворот в 0..360.
fn norm_yaw(y: f32) -> f32 {
    y.rem_euclid(360.0)
}

fn apply_edit(n: &mut Npc, v: &Value, models: &[String]) -> Result<(), String> {
    if !v.is_object() {
        return Err("npc: нужен объект".into());
    }
    let mut m = n.clone();
    // проверяем только то, что меняется: НПС со старыми значениями (из команд/файла) остаётся редактируемым
    if let Some(mut lines) = strings(v, "lines")?.filter(|l| *l != n.lines) {
        while lines.last().is_some_and(|l| l.trim().is_empty()) {
            lines.pop();
        }
        if lines.len() > MAX_LINES {
            return Err(format!("подпись: не больше {MAX_LINES} строк"));
        }
        if lines.iter().any(|l| l.chars().count() > MAX_LINE) {
            return Err(format!("подпись: строка длиннее {MAX_LINE} символов"));
        }
        m.lines = lines;
    }
    if let Some(sp) = text(v, "skin_player").filter(|s| Some(s) != n.skin_player.as_ref() && !(s.is_empty() && n.skin_player.is_none())) {
        if !sp.is_empty() && !valid_nick(&sp) {
            return Err(format!("ник скина «{sp}»: латиница, цифры и _, до 16"));
        }
        m.skin_player = Some(sp).filter(|s| !s.is_empty());
    }
    if let Some(sf) = text(v, "skin_file").filter(|s| Some(s) != n.skin_file.as_ref() && !(s.is_empty() && n.skin_file.is_none())) {
        if !sf.is_empty() && !valid_skin_file(&sf) {
            return Err(format!("файл скина «{sf}»: PNG внутри module/npc/"));
        }
        m.skin_file = Some(sf).filter(|s| !s.is_empty());
    }
    if m.skin_file.is_some() {
        m.skin_player = None; // файл главнее ника (как /npc skinfile)
    }
    if let Some(b) = v.get("slim").and_then(Value::as_bool) {
        m.slim = b;
    }
    if let Some(b) = v.get("look").and_then(Value::as_bool) {
        m.look = b;
    }
    if let Some(md) = text(v, "model").filter(|m| *m != n.model) {
        if !md.is_empty() && !models.contains(&md) {
            return Err(format!("модели «{md}» нет в module/npc/models/"));
        }
        m.model = md;
    }
    if let Some(sc) = v.get("model_scale").and_then(Value::as_f64) {
        m.model_scale = if sc.is_finite() { (sc as f32).clamp(0.05, 16.0) } else { 1.0 };
    }
    if let Some(a) = text(v, "model_anim").filter(|a| *a != n.model_anim) {
        if a.chars().count() > MAX_LINE {
            return Err("название анимации слишком длинное".into());
        }
        m.model_anim = a;
    }
    if let Some(a) = text(v, "click_anim").filter(|a| *a != n.click_anim) {
        if a.chars().count() > MAX_LINE {
            return Err("название анимации слишком длинное".into());
        }
        m.click_anim = a;
    }
    if let Some(acts) = strings(v, "actions")?.filter(|a| *a != n.actions) {
        let acts: Vec<String> = acts.into_iter().map(|a| a.trim().to_string()).filter(|a| !a.is_empty()).collect();
        if acts.len() > MAX_ACTIONS {
            return Err(format!("действий не больше {MAX_ACTIONS}"));
        }
        for a in &acts {
            if a.chars().count() > MAX_ACTION {
                return Err(format!("действие длиннее {MAX_ACTION} символов"));
            }
            if action(a, "x").is_none() {
                return Err(format!("действие «{}»: начни с msg:, cmd: или console:", a.chars().take(24).collect::<String>()));
            }
        }
        m.actions = acts;
    }
    *n = m;
    Ok(())
}

/// Ответ редактору не больше 32000 байт: сначала выкидываются анимации, потом — ошибка.
fn fit_reply(mut v: Value) -> String {
    let d = v.to_string();
    if d.len() <= 32000 {
        return d;
    }
    if let Some(a) = v.get_mut("assets").and_then(Value::as_object_mut) {
        a.remove("anims");
    }
    let d = v.to_string();
    if d.len() <= 32000 {
        d
    } else {
        json!({ "msg": "ответ больше 32 КБ" }).to_string()
    }
}

impl Npcs {
    fn show(&self, s: &Server, st: &mut St, id: &str) {
        let Some(n) = st.npcs.get(id) else {
            if let Some(h) = st.handles.remove(id) {
                s.entity_remove(h);
            }
            return;
        };
        let sp = spec(n);
        match st.handles.get(id) {
            Some(&h) if s.entity_update(h, &sp) => {}
            _ => {
                if let Some(h) = st.handles.remove(id) {
                    s.entity_remove(h);
                }
                match s.entity_create(&sp) {
                    Some(h) => {
                        st.handles.insert(id.to_string(), h);
                    }
                    None => s.log(&format!("§cНПС {id}: ядро не приняло описание (см. журнал)")),
                }
            }
        }
    }

    /// Зоны всех НПС: номер показанного НПС → id и настройка. to — одному игроку, None — всем.
    fn boxes(s: &Server, st: &St, to: Option<Player>) {
        let npcs: serde_json::Map<String, Value> =
            st.handles.iter().filter_map(|(id, h)| {
                let n = st.npcs.get(id)?;
                // поворот и взгляд: игра сама тело за головой не поворачивает, это делает модуль клиента
                Some((h.to_string(), json!({ "id": id, "hit": n.hit, "yaw": n.yaw, "pitch": n.pitch, "look": n.look })))
            }).collect();
        let d = json!({ "npcs": npcs }).to_string();
        for p in to.map_or_else(|| s.players(), |p| vec![p]) {
            s.send_plugin(p, CH_BOX, d.as_bytes());
        }
    }

    fn show_all(&self, s: &Server, st: &mut St) {
        for (_, h) in std::mem::take(&mut st.handles) {
            s.entity_remove(h);
        }
        let ids: Vec<String> = st.npcs.keys().cloned().collect();
        for id in ids {
            self.show(s, st, &id);
        }
        Self::boxes(s, st, None);
    }

    fn changed(&self, s: &Server, p: Player, st: &mut St, id: &str, msg: &str) {
        self.show(s, st, id);
        Self::boxes(s, st, None);
        match save(&st.npcs) {
            Ok(()) => s.send_message(p, &format!("§a{msg}")),
            Err(e) => s.send_message(p, &format!("§cНе сохранено: {e}")),
        };
    }

    /// Правка из редактора: показать и сохранить без сообщений в чат; ошибка — текстом.
    fn commit(&self, s: &Server, st: &mut St, id: &str) -> Result<(), String> {
        self.show(s, st, id);
        Self::boxes(s, st, None);
        save(&st.npcs).map_err(|e| format!("не сохранено: {e}"))
    }

    fn reply(&self, s: &Server, p: Player, v: Value) {
        s.send_plugin(p, CH, fit_reply(v).as_bytes());
    }

    /// Анимации моделей (кэш по времени файла: .bbmodel бывают по мегабайту).
    fn anims(st: &mut St, models: &[String]) -> Value {
        st.anims.retain(|k, _| models.contains(k));
        let mut out = serde_json::Map::new();
        for m in models {
            let path = format!("{DIR}/models/{m}.bbmodel");
            let mt = std::fs::metadata(&path).and_then(|x| x.modified()).ok();
            let fresh = st.anims.get(m).is_some_and(|(t, _)| t.is_some() && *t == mt);
            if !fresh {
                let names = std::fs::read(&path).ok().and_then(|d| serde_json::from_slice::<Value>(&d).ok()).map(|v| anim_names(&v)).unwrap_or_default();
                st.anims.insert(m.clone(), (mt, names));
            }
            out.insert(m.clone(), json!(st.anims[m].1));
        }
        Value::Object(out)
    }

    /// Полное состояние для редактора: список, выбранный НПС, файлы.
    fn state(&self, st: &mut St, op: &str, sel: Option<&str>) -> Value {
        let models = models();
        let anims = Self::anims(st, &models);
        let mut v = json!({ "op": op, "ids": st.npcs.keys().collect::<Vec<_>>(), "assets": { "models": models, "skins": skins(), "anims": anims } });
        if let Some(id) = sel.filter(|id| st.npcs.contains_key(*id)) {
            v["id"] = json!(id);
            v["npc"] = npc_json(&st.npcs[id]);
        }
        v
    }

    /// Только выбранный НПС (после переноса/поворота — без чтения файлов).
    fn one(st: &St, id: &str, msg: Option<&str>) -> Value {
        let mut v = json!({ "op": "npc" });
        if let Some(n) = st.npcs.get(id) {
            v["id"] = json!(id);
            v["npc"] = npc_json(n);
        }
        if let Some(m) = msg {
            v["msg"] = json!(m);
        }
        v
    }

    fn new_id(st: &St) -> String {
        (1..).map(|n| format!("npc{n}")).find(|id| !st.npcs.contains_key(id)).unwrap()
    }

    /// Ближний НПС в мире игрока, иначе первый.
    fn nearest(s: &Server, p: Player, st: &St) -> Option<String> {
        let near = s.player_pos(p).and_then(|pos| {
            st.npcs
                .iter()
                .filter(|(_, n)| n.world == pos.world)
                .min_by(|a, b| {
                    let d = |n: &Npc| (n.x - pos.x).powi(2) + (n.y - pos.y).powi(2) + (n.z - pos.z).powi(2);
                    d(a.1).total_cmp(&d(b.1))
                })
                .map(|(id, _)| id.clone())
        });
        near.or_else(|| st.npcs.keys().next().cloned())
    }

    /// Сообщение редактора (JSON).
    fn editor(&self, s: &Server, p: Player, v: &Value) {
        let op = v["op"].as_str().unwrap_or("");
        let id = v["id"].as_str().unwrap_or("").to_string();
        let mut st = self.st.lock().unwrap();
        match op {
            "list" => {
                let sel = Self::nearest(s, p, &st);
                let r = self.state(&mut st, "state", sel.as_deref());
                self.reply(s, p, r);
            }
            "get" => {
                let r = self.state(&mut st, "state", Some(&id));
                self.reply(s, p, r);
            }
            "save" => {
                let models = models();
                let Some(n) = st.npcs.get_mut(&id) else { return self.reply(s, p, json!({ "msg": "нет такого НПС" })) };
                if let Err(e) = apply_edit(n, &v["npc"], &models) {
                    // вернуть редактору то, что на сервере на самом деле
                    let r = Self::one(&st, &id, Some(&e));
                    return self.reply(s, p, r);
                }
                if let Err(e) = self.commit(s, &mut st, &id) {
                    self.reply(s, p, json!({ "msg": e }));
                }
            }
            "hit" => {
                let hit = match serde_json::from_value::<Hitbox>(v["hit"].clone()).map_err(|_| "зона нажатия: не разобралась".to_string()).and_then(Hitbox::clean) {
                    Ok(h) => h,
                    Err(e) => return self.reply(s, p, json!({ "msg": e })),
                };
                let Some(n) = st.npcs.get_mut(&id) else { return self.reply(s, p, json!({ "msg": "нет такого НПС" })) };
                n.hit = hit;
                // сам НПС не меняется — не показывать его заново
                Self::boxes(s, &st, None);
                if let Err(e) = save(&st.npcs) {
                    self.reply(s, p, json!({ "msg": format!("не сохранено: {e}") }));
                }
            }
            "create" => {
                let Some(pos) = s.player_pos(p) else { return };
                let nid = Self::new_id(&st);
                let n = Npc { world: pos.world, x: pos.x, y: pos.y, z: pos.z, yaw: pos.yaw, lines: vec![format!("&e{nid}")], look: true, ..Default::default() };
                st.npcs.insert(nid.clone(), n);
                let e = self.commit(s, &mut st, &nid).err();
                let mut r = self.state(&mut st, "state", Some(&nid));
                r["msg"] = json!(e.unwrap_or_else(|| format!("НПС {nid} создан")));
                self.reply(s, p, r);
            }
            "delete" => {
                if st.npcs.remove(&id).is_none() {
                    return self.reply(s, p, json!({ "msg": "нет такого НПС" }));
                }
                let e = self.commit(s, &mut st, &id).err();
                let next = Self::nearest(s, p, &st);
                let mut r = self.state(&mut st, "state", next.as_deref());
                r["msg"] = json!(e.unwrap_or_else(|| format!("НПС {id} удалён")));
                self.reply(s, p, r);
            }
            "movehere" | "face" | "nudge" | "hand" | "turn" => {
                let pos = s.player_pos(p);
                let held = if op == "hand" { s.player_info(p).and_then(|i| s.get_slot(p, 36 + i.held as i32)).filter(|it| !it.is_empty()) } else { None };
                let Some(n) = st.npcs.get_mut(&id) else { return self.reply(s, p, json!({ "msg": "нет такого НПС" })) };
                let msg = match op {
                    "movehere" => {
                        let Some(pos) = pos else { return };
                        (n.world, n.x, n.y, n.z, n.yaw) = (pos.world, pos.x, pos.y, pos.z, pos.yaw);
                        "перенесён к тебе"
                    }
                    "face" => {
                        let Some(pos) = pos else { return };
                        n.yaw = yaw_to(n.x, n.z, pos.x, pos.z);
                        "повёрнут к тебе"
                    }
                    "turn" => {
                        let d = v["dyaw"].as_f64().filter(|x| x.is_finite()).unwrap_or(0.0).clamp(-360.0, 360.0) as f32;
                        n.yaw = norm_yaw(n.yaw + d);
                        "повёрнут"
                    }
                    "hand" => {
                        n.hand = held.map(|it| Hand { id: it.id, damage: it.damage });
                        if held.is_some() { "предмет в руке выдан" } else { "рука пуста" }
                    }
                    _ => {
                        let d = |k: &str| v[k].as_f64().filter(|x| x.is_finite()).unwrap_or(0.0).clamp(-16.0, 16.0);
                        n.x += d("dx");
                        n.y += d("dy");
                        n.z += d("dz");
                        "сдвинут"
                    }
                };
                let e = self.commit(s, &mut st, &id).err();
                let r = Self::one(&st, &id, Some(e.as_deref().unwrap_or(msg)));
                self.reply(s, p, r);
            }
            _ => {}
        }
    }
}

const HELP: &[&str] = &[
    "§e/npc edit [id] §7— редактор в игре (подпись, скин, модель, действия; без id — ближний)",
    "§e/npc name <id> <текст> §7— подпись одной строкой (&a — цвет) | §e/npc name <id> - §7— убрать подпись",
    "§e/npc create <id> [подпись] §7— НПС на твоём месте, смотрит как ты",
    "§e/npc move <id> §7— сюда | §e/npc delete <id> §7| §e/npc list §7| §e/npc near §7| §e/npc reload",
    "§e/npc line <id> add|set <n>|remove <n> [текст] §7— подпись над головой",
    "§e/npc skin <id> <ник> §7— скин игрока (запоминается) | §e/npc skinfile <id> <файл.png> [slim]",
    "§e/npc look <id> on|off §7— смотреть на игрока | §e/npc hand <id> §7— твой предмет в руке ему (пусто — убрать)",
    "§e/npc action <id> add msg:|cmd:|console:<текст> §7| §e/npc action <id> list|clear",
    "§e/npc model <id> <модель|-> [масштаб] [анимация] §7— модель Blockbench (module/npc/models/<модель>.bbmodel), анимация по умолчанию idle",
    "§e/npc clickanim <id> <анимация|-> §7— проиграть анимацию модели по клику (сундук открывается и т.п.)",
    "§e/npc hitbox <id> auto|off §7| §e/npc hitbox <id> <ширина> <высота> [глубина] §7— куда нажимать (по модели, как игрок, свои размеры)",
    "§e/npc rotate <id> <градусы|+N|-N> §7— повернуть (0 — на юг, 90 — на запад; +15 — на 15° по часовой)",
    "§7Цвета: &a … Подстановка в действиях: {player}",
];

impl Module for Npcs {
    fn enable(&self, s: &Server) {
        s.register_command("npc", "НПС (админ)");
        let mut st = self.st.lock().unwrap();
        match load() {
            Ok(n) => st.npcs = n,
            Err(e) => s.log(&format!("§c{e}")),
        }
        self.show_all(s, &mut st);
        s.log(&format!("НПС: {}", st.npcs.len()));
    }

    fn entity_click(&self, s: &Server, p: Player, handle: u32, act: u32) -> bool {
        if act != click::RIGHT {
            return true;
        }
        let actions = {
            let st = self.st.lock().unwrap();
            let Some(id) = st.handles.iter().find(|(_, h)| **h == handle).map(|(id, _)| id.clone()) else { return false };
            st.npcs.get(&id).map(|n| n.actions.clone()).unwrap_or_default()
        };
        let name = s.player_name(p).unwrap_or_default();
        for a in actions {
            match action(&a, &name) {
                Some(("msg", t)) => {
                    s.send_message(p, &t);
                }
                Some(("cmd", t)) => {
                    s.run_command(Some(p), &t);
                }
                Some(("console", t)) => {
                    s.run_command(None, &t);
                }
                _ => {}
            }
        }
        true
    }

    fn join(&self, s: &Server, p: Player) {
        Self::boxes(s, &self.st.lock().unwrap(), Some(p));
    }

    fn plugin_message(&self, s: &Server, p: Player, channel: &str, data: &[u8]) -> bool {
        if channel == CH_BOX {
            Self::boxes(s, &self.st.lock().unwrap(), Some(p)); // модуль клиента загрузился позже входа
            return true;
        }
        if channel != CH {
            return false;
        }
        if !s.has_perm(p, PERM) {
            self.reply(s, p, json!({ "msg": "нет прав (npc.admin)" }));
            return true;
        }
        if let Ok(v) = serde_json::from_slice::<Value>(data) {
            self.editor(s, p, &v);
        }
        true
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if name != "npc" {
            return false;
        }
        if !s.has_perm(p, PERM) {
            s.send_message(p, "§cНет прав (npc.admin)");
            return true;
        }
        let a: Vec<&str> = args.split_whitespace().collect();
        let rest = |n: usize| -> String { args.split_whitespace().skip(n).collect::<Vec<_>>().join(" ") };
        let mut st = self.st.lock().unwrap();
        let msg = |t: &str| {
            s.send_message(p, t);
        };
        // проверка id для команд с существующим НПС
        if let Some(id) = a.get(1) {
            if !matches!(a[0], "create") && !st.npcs.contains_key(*id) && !matches!(a[0], "list" | "near" | "reload") {
                msg("§cНет такого НПС (/npc list)");
                return true;
            }
        }
        match a.as_slice() {
            ["edit", more @ ..] => {
                let sel = more.first().map(|x| x.to_string()).or_else(|| Self::nearest(s, p, &st));
                let r = self.state(&mut st, "open", sel.as_deref());
                self.reply(s, p, r);
            }
            ["name", id, ..] if a.len() >= 3 => match caption(&rest(2)) {
                Ok(lines) => {
                    let gone = lines.is_empty();
                    st.npcs.get_mut(*id).unwrap().lines = lines;
                    self.changed(s, p, &mut st, id, if gone { "Подпись убрана" } else { "Подпись изменена" });
                }
                Err(e) => msg(&format!("§c{e}")),
            },
            ["create", id, ..] => {
                if !valid_id(id) {
                    msg("§cid: латиница, цифры, _ и -, до 32");
                } else if st.npcs.contains_key(*id) {
                    msg("§cТакой уже есть");
                } else if let Some(pos) = s.player_pos(p) {
                    let label = rest(2);
                    let n = Npc {
                        world: pos.world,
                        x: pos.x,
                        y: pos.y,
                        z: pos.z,
                        yaw: pos.yaw,
                        pitch: 0.0,
                        lines: if label.is_empty() { vec![format!("&e{id}")] } else { vec![label] },
                        look: true,
                        ..Default::default()
                    };
                    st.npcs.insert(id.to_string(), n);
                    self.changed(s, p, &mut st, id, &format!("НПС {id} создан. Скин: /npc skin {id} <ник>, действие: /npc action {id} add …"));
                } else {
                    msg("§cТолько в игре");
                }
            }
            ["rotate", id, deg] => {
                // «+15»/«-15» — повернуть на столько, «90» — поставить ровно
                let rel = deg.starts_with('+') || deg.starts_with('-');
                match deg.parse::<f32>().ok().filter(|v| v.is_finite()) {
                    Some(v) => {
                        let n = st.npcs.get_mut(*id).unwrap();
                        n.yaw = norm_yaw(if rel { n.yaw + v } else { v });
                        let txt = format!("Повёрнут: {:.0}°", n.yaw);
                        self.changed(s, p, &mut st, id, &txt);
                    }
                    None => msg("§c/npc rotate <id> <градусы|+N|-N>"),
                }
            }
            ["hitbox", id, how @ ..] if !how.is_empty() => {
                let num = |i: usize| how.get(i).and_then(|v| v.replace(',', ".").parse::<f64>().ok());
                let hit = match (how[0], num(0), num(1)) {
                    (m @ ("auto" | "off"), ..) => Hitbox { mode: m.into(), ..st.npcs[*id].hit.clone().unwrap_or_default() },
                    (_, Some(w), Some(h)) => Hitbox { mode: "own".into(), w, h, d: num(2).unwrap_or(w), ..Default::default() },
                    _ => {
                        msg("§c/npc hitbox <id> auto|off или <ширина> <высота> [глубина] в блоках");
                        return true;
                    }
                };
                match hit.clean() {
                    Ok(h) => {
                        st.npcs.get_mut(*id).unwrap().hit = h;
                        Self::boxes(s, &st, None);
                        match save(&st.npcs) {
                            Ok(()) => msg("§aЗона нажатия изменена. Посмотреть рамку: /npc edit"),
                            Err(e) => msg(&format!("§cНе сохранено: {e}")),
                        }
                    }
                    Err(e) => msg(&format!("§c{e}")),
                }
            }
            ["move", id] => {
                if let Some(pos) = s.player_pos(p) {
                    let n = st.npcs.get_mut(*id).unwrap();
                    (n.world, n.x, n.y, n.z, n.yaw) = (pos.world, pos.x, pos.y, pos.z, pos.yaw);
                    self.changed(s, p, &mut st, id, "Перенесён");
                }
            }
            ["delete", id] => {
                st.npcs.remove(*id);
                self.changed(s, p, &mut st, id, &format!("НПС {id} удалён"));
            }
            ["line", id, "add", ..] if a.len() >= 4 => {
                st.npcs.get_mut(*id).unwrap().lines.push(rest(3));
                self.changed(s, p, &mut st, id, "Строка добавлена");
            }
            ["line", id, op @ ("set" | "remove"), n, ..] => {
                let n = n.parse::<usize>().unwrap_or(0);
                let text = rest(4);
                let npc = st.npcs.get_mut(*id).unwrap();
                if !(1..=npc.lines.len()).contains(&n) {
                    msg("§cНет такой строки (с 1)");
                } else {
                    if *op == "set" {
                        npc.lines[n - 1] = text;
                    } else {
                        npc.lines.remove(n - 1);
                    }
                    self.changed(s, p, &mut st, id, "Подпись изменена");
                }
            }
            ["skin", id, nick] => {
                let n = st.npcs.get_mut(*id).unwrap();
                n.skin_player = Some(nick.to_string());
                n.skin_file = None;
                self.changed(s, p, &mut st, id, &format!("Скин {nick} (если {nick} не в сети и скин не сохранён — обычный)"));
            }
            ["skinfile", id, file, more @ ..] => {
                let n = st.npcs.get_mut(*id).unwrap();
                n.skin_file = Some(file.to_string());
                n.skin_player = None;
                n.slim = more.first() == Some(&"slim");
                self.changed(s, p, &mut st, id, &format!("Скин из module/npc/{file}"));
            }
            ["look", id, v @ ("on" | "off")] => {
                st.npcs.get_mut(*id).unwrap().look = *v == "on";
                self.changed(s, p, &mut st, id, "Готово");
            }
            ["hand", id] => {
                let held = s.player_info(p).and_then(|i| s.get_slot(p, 36 + i.held as i32)).filter(|it| !it.is_empty());
                st.npcs.get_mut(*id).unwrap().hand = held.map(|it| Hand { id: it.id, damage: it.damage });
                self.changed(s, p, &mut st, id, if held.is_some() { "Предмет в руке выдан" } else { "Рука пуста" });
            }
            ["model", id, m, more @ ..] => {
                let n = st.npcs.get_mut(*id).unwrap();
                if *m != n.model {
                    n.click_anim.clear(); // у другой модели такой анимации может не быть (как в редакторе)
                }
                if *m == "-" {
                    n.model.clear();
                } else {
                    n.model = m.to_string();
                    n.model_scale = more.first().and_then(|v| v.parse().ok()).filter(|v: &f32| *v > 0.04 && *v <= 16.0).unwrap_or(1.0);
                    n.model_anim = more.get(1).map(|a| a.to_string()).unwrap_or_default();
                }
                let txt = if n.model.is_empty() { "Модель убрана".to_string() } else { format!("Модель {m} (файл module/npc/models/{m}.bbmodel; если не появилась — ошибка в журнале сервера)") };
                self.changed(s, p, &mut st, id, &txt);
            }
            ["clickanim", id, an] => {
                let n = st.npcs.get_mut(*id).unwrap();
                n.click_anim = if *an == "-" { String::new() } else { an.chars().take(64).collect() };
                let txt = if n.click_anim.is_empty() { "Анимация по клику убрана".to_string() } else { format!("По клику — анимация «{an}» (один раз у всех рядом)") };
                self.changed(s, p, &mut st, id, &txt);
            }
            ["action", id, "add", ..] if a.len() >= 4 => {
                let t = rest(3);
                if action(&t, "x").is_none() {
                    msg("§cНачни с msg:, cmd: или console:");
                } else {
                    st.npcs.get_mut(*id).unwrap().actions.push(t);
                    self.changed(s, p, &mut st, id, "Действие добавлено");
                }
            }
            ["action", id, "clear"] => {
                st.npcs.get_mut(*id).unwrap().actions.clear();
                self.changed(s, p, &mut st, id, "Действия убраны");
            }
            ["action", id, "list"] => {
                for (i, a) in st.npcs[*id].actions.iter().enumerate() {
                    msg(&format!("§e{}. §f{a}", i + 1));
                }
            }
            ["list"] => {
                msg(&format!("§6НПС ({}):", st.npcs.len()));
                for (id, n) in &st.npcs {
                    msg(&format!("§e{id} §7мир {} {:.0} {:.0} {:.0}, действий {}", n.world, n.x, n.y, n.z, n.actions.len()));
                }
            }
            ["near"] => {
                let Some(pos) = s.player_pos(p) else { return true };
                let mut v: Vec<(f64, &String)> = st
                    .npcs
                    .iter()
                    .filter(|(_, n)| n.world == pos.world)
                    .map(|(id, n)| (((n.x - pos.x).powi(2) + (n.z - pos.z).powi(2)).sqrt(), id))
                    .collect();
                v.sort_by(|a, b| a.0.total_cmp(&b.0));
                for (d, id) in v.into_iter().take(5) {
                    msg(&format!("§e{id} §7— {d:.1} бл."));
                }
            }
            ["reload"] => match load() {
                Ok(n) => {
                    st.npcs = n;
                    self.show_all(s, &mut st);
                    msg(&format!("§aПеречитано: {}", st.npcs.len()));
                }
                Err(e) => msg(&format!("§c{e}")),
            },
            _ => {
                for l in HELP {
                    msg(l);
                }
            }
        }
        true
    }
}

module!(Npcs, "npc", "0.2.0");

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn actions_parse() {
        assert_eq!(action("cmd: case open gold", "Bob"), Some(("cmd", "case open gold".into())));
        assert_eq!(action("console:credits give {player} 5", "Bob"), Some(("console", "credits give Bob 5".into())));
        assert_eq!(action("msg:&aПривет, {player}", "Bob"), Some(("msg", "§aПривет, Bob".into())));
        assert!(action("tp 1 2 3", "Bob").is_none());
    }
    #[test]
    fn hitbox_is_checked() {
        let h = |v: Value| serde_json::from_value::<Hitbox>(v).map_err(|e| e.to_string()).and_then(Hitbox::clean);
        assert_eq!(h(json!({ "mode": "auto" })), Ok(None)); // обычная — в файл не пишется
        assert_eq!(h(json!({ "mode": "off" })).unwrap().unwrap().mode, "off");
        let o = h(json!({ "mode": "own", "w": 99, "h": 3.5, "d": 0, "x": -1.25 })).unwrap().unwrap();
        assert_eq!((o.w, o.h, o.d, o.x, o.y), (24.0, 3.5, 0.1, -1.25, 0.0));
        assert!(h(json!({ "mode": "big" })).is_err() && h(json!({ "mode": "own", "w": "x" })).is_err());
        // старый файл без зоны читается, правка из редактора зону не трогает
        let mut n: Npc = serde_json::from_value(json!({ "world": 0, "x": 0, "y": 0, "z": 0 })).unwrap();
        assert!(n.hit.is_none() && !serde_json::to_string(&n).unwrap().contains("hit"));
        n.hit = Some(o.clone());
        apply_edit(&mut n, &json!({ "lines": ["a"] }), &[]).unwrap();
        assert_eq!(n.hit, Some(o));
    }
    #[test]
    fn spec_roundtrip() {
        let n = Npc { world: 0, x: 1.0, y: 4.0, z: 2.0, lines: vec!["&eГид".into()], skin_player: Some("Steve".into()), look: true, ..Default::default() };
        let v: serde_json::Value = serde_json::from_str(&spec(&n)).unwrap();
        assert_eq!(v["type"], "npc");
        assert_eq!(v["lines"][0], "§eГид");
        assert_eq!(v["skin_player"], "Steve");
    }
    fn guide() -> Npc {
        Npc { lines: vec!["&eГид".into()], skin_player: Some("Steve".into()), look: true, model_scale: 1.0, ..Default::default() }
    }
    #[test]
    fn edit_applies_all_fields() {
        let mut n = guide();
        let models = vec!["lika".to_string()];
        let v = json!({ "lines": ["&aЛика", "&7кликни", ""], "skin_player": "", "skin_file": "skins/Lika.png", "slim": true, "look": false,
            "model": "lika", "model_scale": 99.0, "model_anim": "idle", "actions": ["msg:&aПривет, {player}", " cmd:case open gold "] });
        apply_edit(&mut n, &v, &models).unwrap();
        assert_eq!(n.lines, vec!["&aЛика", "&7кликни"]); // хвостовая пустая строка отброшена
        assert_eq!(n.skin_file.as_deref(), Some("skins/Lika.png"));
        assert!(n.skin_player.is_none());
        assert!(n.slim && !n.look);
        assert_eq!(n.model, "lika");
        assert_eq!(n.model_scale, 16.0);
        assert_eq!(n.actions[1], "cmd:case open gold");
        // убрать подпись и модель
        apply_edit(&mut n, &json!({ "lines": [], "model": "" }), &models).unwrap();
        assert!(n.lines.is_empty() && n.model.is_empty());
        assert_eq!(n.actions.len(), 2); // нет поля — не трогается
    }
    #[test]
    fn edit_rejects_bad_input_without_changes() {
        let models = vec!["lika".to_string()];
        let bad = [
            json!({ "lines": vec!["x"; 9] }),
            json!({ "lines": ["x".repeat(65)] }),
            json!({ "lines": "строка" }),
            json!({ "model": "halo" }),
            json!({ "skin_player": "плохой ник" }),
            json!({ "skin_file": "../npcs.json" }),
            json!({ "skin_file": "skins/../../x.png" }),
            json!({ "actions": ["tp 0 0 0"] }),
            json!({ "actions": vec!["msg:a"; 17] }),
            json!({ "actions": [format!("msg:{}", "a".repeat(200))] }),
            json!({ "lines": ["ok"], "model": "nope" }),
            json!("не объект"),
        ];
        for v in bad {
            let mut n = guide();
            assert!(apply_edit(&mut n, &v, &models).is_err(), "{v}");
            assert_eq!(n.lines, vec!["&eГид"], "{v}");
            assert!(n.model.is_empty());
        }
        let mut n = guide();
        apply_edit(&mut n, &json!({ "lines": ["я".repeat(64)], "model_scale": 0.0 }), &models).unwrap(); // 64 символа кириллицы — можно
        assert_eq!(n.model_scale, 0.05);
    }
    #[test]
    fn caption_and_face() {
        assert_eq!(caption(" &aЛика ").unwrap(), vec!["&aЛика"]);
        assert!(caption("-").unwrap().is_empty());
        assert!(caption("  ").is_err());
        assert!(caption(&"x".repeat(65)).is_err());
        // игрок на юге (+Z) — yaw 0, на западе (−X) — 90, на востоке (+X) — −90, на севере — 180
        assert_eq!(yaw_to(0.0, 0.0, 0.0, 5.0), 0.0);
        assert_eq!(yaw_to(0.0, 0.0, -5.0, 0.0), 90.0);
        assert_eq!(yaw_to(0.0, 0.0, 5.0, 0.0), -90.0);
        assert_eq!(yaw_to(0.0, 0.0, 0.0, -5.0).abs(), 180.0);
    }
    #[test]
    fn anims_and_reply_limit() {
        let bb = json!({ "animations": [{ "name": "idle" }, { "name": "wave" }, { "x": 1 }] });
        assert_eq!(anim_names(&bb), vec!["idle", "wave"]);
        assert!(anim_names(&json!({})).is_empty());
        let big: Vec<String> = (0..4000).map(|i| format!("anim{i}")).collect();
        let r: Value = serde_json::from_str(&fit_reply(json!({ "op": "state", "ids": ["a"], "assets": { "models": ["m"], "anims": { "m": big } } }))).unwrap();
        assert_eq!(r["ids"][0], "a");
        assert!(r["assets"].get("anims").is_none());
        assert_eq!(r["assets"]["models"][0], "m");
        assert!(valid_skin_file("skins/Steve.png") && valid_skin_file("guide.PNG"));
        assert!(!valid_skin_file("/etc/x.png") && !valid_skin_file("a.jpg") && !valid_skin_file("C:x.png"));
    }
}
