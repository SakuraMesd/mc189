//! Список флагов: имена — как у WorldGuard (и дополнения ExtraFlags), чтобы привычные команды работали без переучивания.
use serde_json::{json, Value};

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Kind {
    /// allow / deny
    State,
    Num(f64, f64),
    Text,
    /// слова через запятую
    List,
    /// точка: мир, x, y, z, поворот
    Loc,
    Choice(&'static [&'static str]),
}

/// На кого действует флаг.
#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Group {
    All,
    Members,
    Owners,
    NonMembers,
    NonOwners,
}

impl Group {
    pub fn key(self) -> &'static str {
        match self {
            Group::All => "all",
            Group::Members => "members",
            Group::Owners => "owners",
            Group::NonMembers => "nonmembers",
            Group::NonOwners => "nonowners",
        }
    }
    pub fn parse(s: &str) -> Option<Group> {
        Some(match s.to_lowercase().replace(['_', '-'], "").as_str() {
            "all" | "everyone" | "все" => Group::All,
            "members" | "member" => Group::Members,
            "owners" | "owner" => Group::Owners,
            "nonmembers" | "nonmember" => Group::NonMembers,
            "nonowners" | "nonowner" => Group::NonOwners,
            _ => return None,
        })
    }
}

pub struct Def {
    pub k: &'static str,
    pub name: &'static str,
    pub about: &'static str,
    pub kind: Kind,
    pub cat: &'static str,
    /// на кого действует, если не сказано иначе
    pub group: Group,
}

const fn d(cat: &'static str, k: &'static str, kind: Kind, name: &'static str, about: &'static str) -> Def {
    Def { k, name, about, kind, cat, group: Group::All }
}
const fn out(cat: &'static str, k: &'static str, name: &'static str, about: &'static str) -> Def {
    Def { k, name, about, kind: Kind::State, cat, group: Group::NonMembers }
}
use Kind::*;

const GUARD: &str = "Защита";
const FIGHT: &str = "Бой";
const WAY: &str = "Вход и выход";
const MOVE: &str = "Движение";
const TALK: &str = "Сообщения";
const CHAT: &str = "Чат и команды";
const STATE: &str = "Игрок";
const LATER: &str = "Ждут механики";
/// Раздел флагов, которым на сервере пока нечего запрещать.
pub const NOT_YET: &str = LATER;

pub static LIST: &[Def] = &[
    d(GUARD, "build", State, "Строить и ломать", "главный запрет: без него чужие не могут ломать, ставить, открывать; разрешить — регион открыт всем"),
    d(GUARD, "passthrough", State, "Не защищать", "разрешить — регион сам ничего не запрещает, работают только его флаги"),
    d(GUARD, "block-break", State, "Ломать блоки", "отдельно от стройки: разрешить — ломать может любой"),
    d(GUARD, "block-place", State, "Ставить блоки", "отдельно от стройки"),
    d(GUARD, "interact", State, "Нажимать на блоки", "всё, что отвечает на правую кнопку: двери, кнопки, сундуки"),
    d(GUARD, "use", State, "Двери, кнопки, рычаги", "двери, люки, калитки, кнопки, рычаги"),
    d(GUARD, "chest-access", State, "Сундуки и печи", "открывать сундуки, бочки, печи"),
    d(GUARD, "use-anvil", State, "Верстак и ремонт", "верстак и стол ремонта; обычно можно всем"),
    d(GUARD, "use-npc", State, "НПС и голограммы", "нажимать на НПС и голограммы; обычно можно всем"),
    d(GUARD, "allow-block-break", List, "Что можно ломать всем", "номера блоков через запятую; hand — блок в руке"),
    d(GUARD, "deny-block-break", List, "Что нельзя ломать", "номера блоков: нельзя даже своим"),
    d(GUARD, "allow-block-place", List, "Что можно ставить всем", "номера блоков через запятую; hand — блок в руке"),
    d(GUARD, "deny-block-place", List, "Что нельзя ставить", "номера блоков: нельзя даже своим"),
    d(GUARD, "worldedit", State, "Редактор мира", "команды //set и прочие, кисть; запретить — нельзя и своим"),
    d(GUARD, "item-drop", State, "Выбрасывать вещи", "обычно можно всем"),
    d(GUARD, "item-pickup", State, "Подбирать вещи", "обычно можно всем"),
    d(GUARD, "deny-message", Text, "Ответ на запрет", "что увидит игрок; %what% — что запрещено; «-» — молчать"),
    d(FIGHT, "pvp", State, "Ранить игроков", "запретить — пули игроков не ранят"),
    d(FIGHT, "shoot", State, "Стрелять", "запретить — оружие не стреляет"),
    d(FIGHT, "invincible", State, "Бессмертие", "разрешить — урона нет никакого"),
    d(FIGHT, "fall-damage", State, "Урон от падения", "запретить — падать не больно"),
    d(FIGHT, "keep-inventory", State, "Вещи при смерти остаются", "разрешить — ничего не выпадает"),
    out(WAY, "entry", "Входить", "запретить — не войдут те, кого нет в регионе"),
    out(WAY, "exit", "Выходить", "запретить — не выйдут"),
    d(WAY, "exit-override", State, "Выпускать сюда", "разрешить — сюда можно выйти, даже если из соседнего региона нельзя"),
    d(WAY, "exit-via-teleport", State, "Уходить телепортом", "разрешить — /spawn и /tp работают и там, где выход закрыт"),
    d(WAY, "entry-deny-message", Text, "Ответ «не войти»", "«-» — молчать"),
    d(WAY, "exit-deny-message", Text, "Ответ «не выйти»", "«-» — молчать"),
    Def { k: "teleport", name: "Точка телепорта", about: "куда ведёт /rg tp", kind: Loc, cat: WAY, group: Group::Members },
    d(WAY, "teleport-message", Text, "Сообщение телепорта", "что сказать после /rg tp"),
    d(WAY, "spawn", Loc, "Место возрождения", "где появится погибший в этом регионе"),
    d(WAY, "teleport-on-entry", Loc, "Вошёл — перенести", "сразу переносит в эту точку"),
    d(WAY, "teleport-on-exit", Loc, "Вышел — перенести", "переносит того, кто вышел"),
    d(MOVE, "fly", State, "Полёт", "разрешить — летать может любой; запретить — никто, даже в творческом"),
    d(MOVE, "walk-speed", Num(0.0, 10.0), "Скорость ходьбы", "1 — обычная, 2 — вдвое быстрее"),
    d(MOVE, "fly-speed", Num(0.0, 10.0), "Скорость полёта", "1 — обычная"),
    d(TALK, "greeting", Text, "Приветствие в чат", "%player% — ник, %region% — регион, цвета — &a"),
    d(TALK, "farewell", Text, "Прощание в чат", "когда выходит"),
    d(TALK, "greeting-title", Text, "Приветствие на экран", "крупно; \\n — вторая строка мельче"),
    d(TALK, "farewell-title", Text, "Прощание на экран", "крупно; \\n — вторая строка мельче"),
    d(TALK, "greeting-bar", Text, "Приветствие над хотбаром", "строка над хотбаром"),
    d(TALK, "farewell-bar", Text, "Прощание над хотбаром", "строка над хотбаром"),
    d(TALK, "entry-sound", Text, "Звук при входе", "имя звука игры, например random.levelup"),
    d(TALK, "notify-enter", State, "Сообщать о входе", "разрешить — скажет тем, у кого право regions.notify"),
    d(TALK, "notify-leave", State, "Сообщать о выходе", "разрешить — скажет тем, у кого право regions.notify"),
    d(CHAT, "send-chat", State, "Писать в чат", "запретить — отсюда нельзя писать"),
    d(CHAT, "receive-chat", State, "Видеть чат", "запретить — сообщения игроков сюда не доходят"),
    d(CHAT, "allowed-cmds", List, "Только эти команды", "остальные не работают: /spawn, /hub"),
    d(CHAT, "blocked-cmds", List, "Закрытые команды", "через запятую: /tp, /gm"),
    d(CHAT, "command-on-entry", Text, "Команда при входе", "от имени игрока, с его правами"),
    d(CHAT, "command-on-exit", Text, "Команда при выходе", "от имени игрока, с его правами"),
    d(CHAT, "console-command-on-entry", Text, "Консоль при входе", "команда от сервера: say %player% пришёл"),
    d(CHAT, "console-command-on-exit", Text, "Консоль при выходе", "команда от сервера"),
    d(STATE, "game-mode", Choice(&["survival", "creative", "adventure", "spectator"]), "Режим игры", "пока внутри; вышел — прежний"),
    d(STATE, "time-lock", Text, "Время суток", "day, noon, sunset, night, midnight, sunrise или 0…23999 — только для тех, кто внутри"),
    d(STATE, "weather-lock", Choice(&["clear", "rain"]), "Погода", "только для тех, кто внутри"),
    d(STATE, "give-effects", List, "Эффекты", "speed:2, jump:1, night_vision, slowness, haste, fatigue, nausea, blindness"),
    d(STATE, "natural-health-regen", State, "Здоровье растёт само", "запретить — не восстанавливается"),
    d(STATE, "heal-amount", Num(-20.0, 20.0), "Лечить по", "сколько здоровья за раз; меньше нуля — ранить"),
    d(STATE, "heal-delay", Num(0.0, 3600.0), "Лечить раз в, секунд", "0 — сразу до предела"),
    d(STATE, "heal-min-health", Num(0.0, 20.0), "Ранить не ниже", "0 — может убить"),
    d(STATE, "heal-max-health", Num(0.0, 100.0), "Лечить не выше", "обычно до полного"),
    d(STATE, "exp-drops", State, "Опыт навыков", "запретить — навыки здесь не растут"),
    d(LATER, "sleep", State, "Спать", "кроватей для сна ещё нет"),
    d(LATER, "respawn-anchors", State, "Якорь возрождения", ""),
    d(LATER, "ride", State, "Ездить верхом", ""),
    d(LATER, "vehicle-place", State, "Ставить вагонетки", ""),
    d(LATER, "vehicle-destroy", State, "Ломать вагонетки", ""),
    d(LATER, "damage-animals", State, "Ранить животных", ""),
    d(LATER, "tnt", State, "Взрыв динамита", ""),
    d(LATER, "lighter", State, "Зажигалка", ""),
    d(LATER, "block-trampling", State, "Топтать грядки", ""),
    d(LATER, "item-frame-rotation", State, "Крутить рамки", ""),
    d(LATER, "use-dripleaf", State, "Капельник", ""),
    d(LATER, "firework-damage", State, "Урон фейерверка", ""),
    d(LATER, "wind-charge-burst", State, "Порыв ветра", ""),
    d(LATER, "potion-splash", State, "Бросать зелья", ""),
    d(LATER, "enderpearl", State, "Жемчуг Края", ""),
    d(LATER, "chorus-fruit-teleport", State, "Плод хоруса", ""),
    d(LATER, "natural-hunger-drain", State, "Голод", ""),
    d(LATER, "feed-amount", Num(-20.0, 20.0), "Кормить по", ""),
    d(LATER, "feed-delay", Num(0.0, 3600.0), "Кормить раз в, секунд", ""),
    d(LATER, "feed-min-hunger", Num(0.0, 20.0), "Сытость не ниже", ""),
    d(LATER, "feed-max-hunger", Num(0.0, 20.0), "Сытость не выше", ""),
    d(LATER, "mob-spawning", State, "Появление мобов", ""),
    d(LATER, "deny-spawn", List, "Какие мобы не появятся", ""),
    d(LATER, "mob-damage", State, "Урон от мобов", ""),
    d(LATER, "creeper-explosion", State, "Взрыв крипера", ""),
    d(LATER, "ghast-fireball", State, "Шар гаста", ""),
    d(LATER, "other-explosion", State, "Другие взрывы", ""),
    d(LATER, "wither-damage", State, "Разрушения визера", ""),
    d(LATER, "enderdragon-block-damage", State, "Разрушения дракона", ""),
    d(LATER, "enderman-grief", State, "Эндермен носит блоки", ""),
    d(LATER, "ravager-grief", State, "Разрушения разорителя", ""),
    d(LATER, "breeze-charge-explosion", State, "Заряд бриза", ""),
    d(LATER, "snowman-trails", State, "Следы снеговика", ""),
    d(LATER, "entity-painting-destroy", State, "Мобы ломают картины", ""),
    d(LATER, "entity-item-frame-destroy", State, "Мобы ломают рамки", ""),
    d(LATER, "fire-spread", State, "Распространение огня", ""),
    d(LATER, "lava-fire", State, "Лава поджигает", ""),
    d(LATER, "lightning", State, "Молнии", ""),
    d(LATER, "water-flow", State, "Вода течёт", ""),
    d(LATER, "lava-flow", State, "Лава течёт", ""),
    d(LATER, "pistons", State, "Поршни", ""),
    d(LATER, "snow-fall", State, "Снег ложится", ""),
    d(LATER, "snow-melt", State, "Снег тает", ""),
    d(LATER, "ice-form", State, "Вода замерзает", ""),
    d(LATER, "ice-melt", State, "Лёд тает", ""),
    d(LATER, "frosted-ice-form", State, "Ледоход морозит", ""),
    d(LATER, "frosted-ice-melt", State, "Ледоход тает", ""),
    d(LATER, "leaf-decay", State, "Листва опадает", ""),
    d(LATER, "grass-growth", State, "Трава растёт", ""),
    d(LATER, "mycelium-spread", State, "Мицелий растёт", ""),
    d(LATER, "mushroom-growth", State, "Грибы растут", ""),
    d(LATER, "vine-growth", State, "Лианы растут", ""),
    d(LATER, "rock-growth", State, "Капельник растёт", ""),
    d(LATER, "sculk-growth", State, "Скалк растёт", ""),
    d(LATER, "crop-growth", State, "Урожай растёт", ""),
    d(LATER, "soil-dry", State, "Грядки сохнут", ""),
    d(LATER, "coral-fade", State, "Кораллы умирают", ""),
    d(LATER, "copper-fade", State, "Медь зеленеет", ""),
];

pub fn get(k: &str) -> Option<&'static Def> {
    let k = k.to_lowercase().replace('_', "-");
    // прежние и ходовые имена
    let k = match k.as_str() {
        "respawn-location" | "respawn" => "spawn",
        "godmode" | "god" => "invincible",
        "glide" => return None,
        "blocks-break" => "block-break",
        "npc" => "use-npc",
        k => k,
    };
    LIST.iter().find(|d| d.k == k)
}

pub const EFFECTS: &[(&str, u8)] = &[("speed", 1), ("slowness", 2), ("haste", 3), ("fatigue", 4), ("jump", 8), ("nausea", 9), ("blindness", 15), ("night_vision", 16)];

/// «speed:2» → (номер эффекта, уровень от 0).
pub fn effect(s: &str) -> Option<(u8, u8)> {
    let (n, l) = s.split_once(':').unwrap_or((s, "1"));
    let id = EFFECTS.iter().find(|e| e.0 == n.trim().replace('-', "_")).map(|e| e.1)?;
    let l: u8 = l.trim().parse().ok().filter(|l| (1..=10).contains(l))?;
    Some((id, l - 1))
}

pub fn time(s: &str) -> Option<i64> {
    Some(match s {
        "day" | "день" => 1000,
        "noon" | "полдень" => 6000,
        "sunset" | "закат" => 12000,
        "night" | "ночь" => 13000,
        "midnight" | "полночь" => 18000,
        "sunrise" | "рассвет" => 23000,
        n => return n.parse().ok().filter(|t| (0..24000).contains(t)),
    })
}

/// Что известно о том, кто пишет команду: место — для «here», предмет — для «hand».
#[derive(Default, Clone)]
pub struct Here {
    pub pos: Option<[f64; 5]>,
    pub held: Option<i32>,
}

/// Текст из команды или меню → значение флага.
pub fn parse(f: &Def, text: &str, here: &Here) -> Result<Value, String> {
    let t = text.trim();
    match f.kind {
        State => match t.to_lowercase().as_str() {
            "allow" | "true" | "yes" | "on" | "да" | "разрешить" => Ok(json!(true)),
            "deny" | "false" | "no" | "off" | "нет" | "запретить" => Ok(json!(false)),
            _ => Err(format!("{}: allow (разрешить) или deny (запретить)", f.k)),
        },
        Num(a, b) => t
            .replace(',', ".")
            .parse::<f64>()
            .ok()
            .filter(|v| v.is_finite() && (a..=b).contains(v))
            .map(|v| json!(v))
            .ok_or_else(|| format!("{}: число от {a} до {b}", f.k)),
        Text => {
            if t.chars().count() > 200 {
                return Err("Не длиннее 200 знаков".into());
            }
            if f.k == "time-lock" && time(&t.to_lowercase()).is_none() {
                return Err("Время: day, noon, sunset, night, midnight, sunrise или число 0…23999".into());
            }
            let one = f.k.contains("command-on") || f.k == "entry-sound";
            Ok(json!(if one { t.trim_start_matches('/').to_string() } else if f.k == "time-lock" { t.to_lowercase() } else { t.to_string() }))
        }
        Choice(v) => v.iter().find(|x| x.eq_ignore_ascii_case(t)).map(|x| json!(x)).ok_or_else(|| format!("{}: {}", f.k, v.join(", "))),
        List => {
            let mut out: Vec<String> = Vec::new();
            for w in t.split(',').map(|w| w.trim().to_lowercase()).filter(|w| !w.is_empty()) {
                let w = if f.k.ends_with("-cmds") {
                    format!("/{}", w.trim_start_matches('/'))
                } else if f.k.contains("-block-") {
                    if w == "hand" {
                        here.held.map(|h| h.to_string()).ok_or("Возьми блок в руку")?
                    } else {
                        let (id, meta) = w.split_once(':').unwrap_or((&w, "0"));
                        if id.parse::<u16>().ok().filter(|i| (1..4096).contains(i)).is_none() || meta.parse::<u8>().ok().filter(|m| *m < 16).is_none() {
                            return Err(format!("«{w}» — не номер блока. Пиши номера (1, 35:14) или hand — блок в руке"));
                        }
                        w
                    }
                } else {
                    if f.k == "give-effects" && effect(&w).is_none() {
                        return Err(format!("«{w}» — нет такого эффекта. Есть: {}; уровень 1…10 через двоеточие", EFFECTS.iter().map(|e| e.0).collect::<Vec<_>>().join(", ")));
                    }
                    w
                };
                if !out.contains(&w) {
                    out.push(w);
                }
            }
            if out.is_empty() || out.len() > 100 {
                return Err("Список через запятую, до 100 слов".into());
            }
            Ok(json!(out))
        }
        Loc => {
            if t.is_empty() || t.eq_ignore_ascii_case("here") {
                return here.pos.map(|p| json!(p)).ok_or_else(|| "«here» — только из игры".into());
            }
            let n: Vec<f64> = t.split([',', ' ']).filter(|s| !s.is_empty()).filter_map(|s| s.parse().ok()).filter(|v: &f64| v.is_finite()).collect();
            match n[..] {
                [x, y, z] => Ok(json!([here.pos.map_or(0.0, |p| p[0]), x, y, z, 0.0])),
                _ => Err(format!("{}: here (где стоишь) или x y z", f.k)),
            }
        }
    }
}

/// Значение для чата.
pub fn show(f: &Def, v: &Value) -> String {
    match (f.kind, v) {
        (State, Value::Bool(b)) => if *b { "§aallow§7" } else { "§cdeny§7" }.into(),
        (List, Value::Array(a)) => a.iter().filter_map(Value::as_str).collect::<Vec<_>>().join(", "),
        (Loc, Value::Array(a)) => a.iter().skip(1).take(3).filter_map(Value::as_f64).map(|x| format!("{x:.1}")).collect::<Vec<_>>().join(" "),
        (_, Value::String(s)) => format!("«{s}§7»"),
        (_, v) => v.to_string(),
    }
}

/// Значение подходит флагу (файл мог править человек).
pub fn fits(f: &Def, v: &Value) -> bool {
    match f.kind {
        State => v.is_boolean(),
        Num(a, b) => v.as_f64().is_some_and(|x| (a..=b).contains(&x)),
        Text => v.is_string(),
        Choice(c) => v.as_str().is_some_and(|s| c.contains(&s)),
        List => v.as_array().is_some_and(|a| a.iter().all(Value::is_string)),
        Loc => v.as_array().is_some_and(|a| a.len() == 5 && a.iter().all(|x| x.as_f64().is_some_and(f64::is_finite))),
    }
}

/// Описание всех флагов для меню.
pub fn catalog() -> Value {
    LIST.iter()
        .map(|f| {
            let (t, opt) = match f.kind {
                State => ("state", Value::Null),
                Num(a, b) => ("num", json!([a, b])),
                Text => ("text", Value::Null),
                List => ("list", Value::Null),
                Loc => ("loc", Value::Null),
                Choice(c) => ("choice", json!(c)),
            };
            json!({ "k": f.k, "n": f.name, "d": f.about, "t": t, "o": opt, "c": f.cat, "g": f.group.key() })
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn list_is_sane() {
        let mut seen = std::collections::HashSet::new();
        for f in LIST {
            assert!(seen.insert(f.k) && !f.name.is_empty() && f.k == f.k.to_lowercase(), "{}", f.k);
            assert!(f.cat == LATER || !f.about.is_empty(), "{}", f.k);
            assert!(std::ptr::eq(get(f.k).unwrap(), f));
        }
        assert!(LIST.len() > 110);
    }

    #[test]
    fn values() {
        let h = Here { pos: Some([0.0, 1.0, 2.0, 3.0, 90.0]), held: Some(35) };
        let p = |k: &str, t: &str| parse(get(k).unwrap(), t, &h);
        assert_eq!(p("pvp", "DENY"), Ok(json!(false)));
        assert!(p("pvp", "может").is_err());
        assert_eq!(p("walk-speed", "1,5"), Ok(json!(1.5)));
        assert!(p("walk-speed", "11").is_err());
        assert_eq!(p("blocked-cmds", "tp, /gm,tp"), Ok(json!(["/tp", "/gm"])));
        assert_eq!(p("allow-block-break", "1,35:14,hand"), Ok(json!(["1", "35:14", "35"])));
        assert!(p("allow-block-break", "stone").is_err());
        assert_eq!(p("spawn", "here"), Ok(json!([0.0, 1.0, 2.0, 3.0, 90.0])));
        assert_eq!(p("teleport", "5 6 7"), Ok(json!([0.0, 5.0, 6.0, 7.0, 0.0])));
        assert!(p("give-effects", "speed:2, fire").is_err());
        assert_eq!(effect("jump:3"), Some((8, 2)));
        assert!(p("time-lock", "вчера").is_err() && p("time-lock", "Night").is_ok());
        assert_eq!(p("command-on-entry", "/menu"), Ok(json!("menu")));
        for f in LIST {
            let t = match f.kind { State => "deny", Num(..) => "1", Text => "noon", List if f.k == "give-effects" => "speed", List => "1", Loc => "here", Choice(c) => c[0] };
            assert!(fits(f, &parse(f, t, &h).unwrap()), "{}", f.k);
        }
    }
}
