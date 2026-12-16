//! Регионы и ответ на вопрос «что здесь действует». Правила — как у WorldGuard: выше приоритет — главнее, при равном запрет сильнее,
//! дочерний регион главнее родителя и берёт у него то, чего не сказано у самого.
use crate::flags::{self, Group};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet, HashSet};

pub const GLOBAL: &str = "__global__";
pub const MIN_Y: i32 = -15008;
pub const MAX_Y: i32 = 15007;

#[derive(Serialize, Deserialize, Clone, Default, Debug, PartialEq)]
#[serde(default)]
pub struct People {
    /// ники в нижнем регистре
    #[serde(skip_serializing_if = "BTreeSet::is_empty")]
    pub players: BTreeSet<String>,
    /// группы ролей
    #[serde(skip_serializing_if = "BTreeSet::is_empty")]
    pub groups: BTreeSet<String>,
}

impl People {
    pub fn is_empty(&self) -> bool {
        self.players.is_empty() && self.groups.is_empty()
    }
    pub fn has(&self, w: &Who) -> bool {
        self.players.contains(&w.name) || self.groups.iter().any(|g| w.groups.contains(g))
    }
    pub fn list(&self) -> String {
        self.players.iter().cloned().chain(self.groups.iter().map(|g| format!("g:{g}"))).collect::<Vec<_>>().join(", ")
    }
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Flag {
    pub v: Value,
    /// на кого действует; нет — как у флага принято
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub g: Option<String>,
}

#[derive(Serialize, Deserialize, Clone, Default, Debug, PartialEq)]
#[serde(default)]
pub struct Region {
    /// имя, как написали при создании
    pub title: String,
    pub world: u32,
    pub min: [i32; 3],
    pub max: [i32; 3],
    /// многоугольник (x, z); пусто — прямоугольник min…max
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub points: Vec<[i32; 2]>,
    pub priority: i32,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub parent: Option<String>,
    #[serde(skip_serializing_if = "People::is_empty")]
    pub owners: People,
    #[serde(skip_serializing_if = "People::is_empty")]
    pub members: People,
    pub flags: BTreeMap<String, Flag>,
}

impl Region {
    pub fn has(&self, x: i32, y: i32, z: i32) -> bool {
        let p = [x, y, z];
        (0..3).all(|i| p[i] >= self.min[i] && p[i] <= self.max[i]) && (self.points.is_empty() || in_poly(&self.points, x, z))
    }

    /// Задевает ли рамку a…b (у многоугольника — по его рамке, с запасом).
    pub fn touches(&self, a: [i32; 3], b: [i32; 3]) -> bool {
        (0..3).all(|i| self.min[i] <= b[i] && self.max[i] >= a[i])
    }

    /// Площадь по земле, блоков.
    pub fn area(&self) -> i64 {
        if self.points.is_empty() {
            return (self.max[0] as i64 - self.min[0] as i64 + 1) * (self.max[2] as i64 - self.min[2] as i64 + 1);
        }
        let n = self.points.len();
        let (mut s, mut edge) = (0i64, 0i64);
        for i in 0..n {
            let (a, b) = (self.points[i], self.points[(i + 1) % n]);
            s += a[0] as i64 * b[1] as i64 - b[0] as i64 * a[1] as i64;
            edge += (a[0] - b[0]).abs().max((a[1] - b[1]).abs()) as i64;
        }
        s.abs() / 2 + edge / 2 + 1
    }
}

/// Блок внутри многоугольника или на его краю (вершины — блоки).
pub fn in_poly(pts: &[[i32; 2]], x: i32, z: i32) -> bool {
    let n = pts.len();
    if n < 3 {
        return false;
    }
    let (px, pz) = (x as i64, z as i64);
    let mut inside = false;
    for i in 0..n {
        let (ax, az) = (pts[i][0] as i64, pts[i][1] as i64);
        let (bx, bz) = (pts[(i + 1) % n][0] as i64, pts[(i + 1) % n][1] as i64);
        let cross = (bx - ax) * (pz - az) - (bz - az) * (px - ax);
        if cross == 0 && px >= ax.min(bx) && px <= ax.max(bx) && pz >= az.min(bz) && pz <= az.max(bz) {
            return true;
        }
        if (az > pz) != (bz > pz) {
            // x пересечения правее точки? — без дробей
            let d = bz - az;
            let left = (px - ax) * d;
            let right = (bx - ax) * (pz - az);
            if if d > 0 { left < right } else { left > right } {
                inside = !inside;
            }
        }
    }
    inside
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(default)]
pub struct Limit {
    /// сколько регионов у одного игрока и сколько блоков по земле в каждом
    pub count: u32,
    pub area: i64,
}

impl Default for Limit {
    fn default() -> Self {
        Limit { count: 2, area: 2500 }
    }
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(default)]
pub struct Settings {
    /// свои регионы игроков (/rg claim, право regions.claim): обычный предел и по группам ролей
    pub claim: Limit,
    pub claim_groups: BTreeMap<String, Limit>,
    /// какие флаги владелец меняет сам, без права regions.admin
    pub owner_flags: BTreeSet<String>,
    /// ответ на запрет, если у региона нет своего
    pub deny: String,
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            claim: Limit::default(),
            claim_groups: [("vip".to_string(), Limit { count: 4, area: 6400 }), ("premium".to_string(), Limit { count: 6, area: 10000 })].into(),
            owner_flags: ["greeting", "farewell", "greeting-title", "farewell-title", "greeting-bar", "farewell-bar", "use", "chest-access", "interact", "block-break", "block-place", "item-pickup", "item-drop", "entry", "entry-deny-message", "deny-message", "teleport", "time-lock", "weather-lock"]
                .iter()
                .map(|s| s.to_string())
                .collect(),
            deny: "§cЗдесь нельзя: %what%".into(),
        }
    }
}

#[derive(Serialize, Deserialize, Clone, Default, Debug, PartialEq)]
#[serde(default)]
pub struct Data {
    pub settings: Settings,
    /// «мир/имя» → регион; имя — в нижнем регистре
    pub regions: BTreeMap<String, Region>,
}

/// Кто спрашивает.
#[derive(Clone, Default, Debug)]
pub struct Who {
    pub name: String,
    pub groups: HashSet<String>,
}

pub fn key(world: u32, id: &str) -> String {
    format!("{world}/{}", id.to_lowercase())
}

pub fn name_of(key: &str) -> &str {
    key.split_once('/').map_or(key, |k| k.1)
}

impl Data {
    /// Файл мог править человек: привести в порядок. Возвращает, что пришлось выбросить.
    pub fn repair(&mut self) -> Vec<String> {
        let mut lost = Vec::new();
        for (k, r) in self.regions.iter_mut() {
            for i in 0..3 {
                if r.min[i] > r.max[i] {
                    std::mem::swap(&mut r.min[i], &mut r.max[i]);
                }
            }
            if !r.points.is_empty() && r.points.len() < 3 {
                r.points.clear();
            }
            r.flags.retain(|f, v| {
                let ok = flags::get(f).is_some_and(|d| d.k == f && flags::fits(d, &v.v)) && v.g.as_ref().map_or(true, |g| Group::parse(g).is_some());
                if !ok {
                    lost.push(format!("{k}: {f}"));
                }
                ok
            });
            let low = |p: &mut People| {
                p.players = p.players.iter().map(|s| s.to_lowercase()).collect();
                p.groups = p.groups.iter().map(|s| s.to_lowercase()).collect();
            };
            low(&mut r.owners);
            low(&mut r.members);
        }
        // родитель — из того же мира и без кругов
        let keys: Vec<String> = self.regions.keys().cloned().collect();
        for k in keys {
            let p = self.regions[&k].parent.clone();
            if let Some(p) = p {
                if !self.can_parent(&k, &p) {
                    lost.push(format!("{k}: родитель {p}"));
                    self.regions.get_mut(&k).unwrap().parent = None;
                }
            }
        }
        lost
    }

    pub fn parent_of(&self, k: &str) -> Option<(String, &Region)> {
        let r = self.regions.get(k)?;
        let p = key(r.world, r.parent.as_deref()?);
        self.regions.get(&p).map(|r| (p, r))
    }

    /// Родители от ближнего к дальнему.
    pub fn parents(&self, k: &str) -> Vec<String> {
        let mut out: Vec<String> = Vec::new();
        let mut at = k.to_string();
        while let Some((p, _)) = self.parent_of(&at) {
            if out.len() > 30 || out.contains(&p) || p == k {
                break;
            }
            out.push(p.clone());
            at = p;
        }
        out
    }

    /// Можно ли назначить региону k родителя с именем parent.
    pub fn can_parent(&self, k: &str, parent: &str) -> bool {
        let Some(r) = self.regions.get(k) else { return false };
        let p = key(r.world, parent);
        // круг через самого себя: идём от будущего родителя вверх с пределом — данные могли прийти с кругом
        let mut at = p.clone();
        for _ in 0..40 {
            if at == k {
                return false;
            }
            let Some(q) = self.regions.get(&at) else { return at != p };
            match &q.parent {
                Some(n) => at = key(q.world, n),
                None => return name_of(&p) != GLOBAL && name_of(k) != GLOBAL,
            }
        }
        false
    }

    pub fn owner(&self, k: &str, w: &Who) -> bool {
        self.chain(k).any(|r| r.owners.has(w))
    }

    pub fn member(&self, k: &str, w: &Who) -> bool {
        self.chain(k).any(|r| r.owners.has(w) || r.members.has(w))
    }

    fn chain<'a>(&'a self, k: &str) -> impl Iterator<Item = &'a Region> {
        let up = if self.regions.get(k).is_some_and(|r| r.parent.is_some()) { self.parents(k) } else { Vec::new() };
        self.regions.get(k).into_iter().chain(up.into_iter().filter_map(|p| self.regions.get(&p)))
    }

    /// Флаг региона для этого игрока: свой, иначе родителя. Второе — у кого нашёлся.
    pub fn flag(&self, k: &str, f: &str, w: &Who) -> Option<&Value> {
        let def = flags::get(f)?;
        self.chain(k).find_map(|r| {
            let v = r.flags.get(f)?;
            let g = v.g.as_deref().and_then(Group::parse).unwrap_or(def.group);
            let fits = match g {
                Group::All => true,
                Group::Members => self.member(k, w),
                Group::Owners => self.owner(k, w),
                Group::NonMembers => !self.member(k, w),
                Group::NonOwners => !self.owner(k, w),
            };
            fits.then_some(&v.v)
        })
    }

    /// Регионы в точке: сначала главные, общий для мира — последним.
    pub fn at(&self, world: u32, x: i32, y: i32, z: i32) -> Set<'_> {
        self.set(world, |r| r.has(x, y, z))
    }

    /// Регионы, которых касается рамка.
    pub fn over(&self, world: u32, a: [i32; 3], b: [i32; 3]) -> Set<'_> {
        self.set(world, |r| r.touches(a, b))
    }

    fn set(&self, world: u32, f: impl Fn(&Region) -> bool) -> Set<'_> {
        let mut v: Vec<(&str, &Region)> = self.regions.iter().filter(|(k, r)| r.world == world && name_of(k) != GLOBAL && f(r)).map(|(k, r)| (k.as_str(), r)).collect();
        // при равном приоритете дети — раньше родителей
        v.sort_by_key(|(k, r)| (std::cmp::Reverse(r.priority), std::cmp::Reverse(if r.parent.is_some() { self.parents(k).len() } else { 0 })));
        let g = key(world, GLOBAL);
        if let Some((k, r)) = self.regions.get_key_value(&g) {
            v.push((k, r));
        }
        Set { d: self, v }
    }

    /// Всё, что действует в регионе, для меню: флаг → [значение, у кого, на кого].
    pub fn effective(&self, k: &str) -> Value {
        let mut out = serde_json::Map::new();
        for q in std::iter::once(k.to_string()).chain(self.parents(k)) {
            for (f, v) in self.regions.get(&q).into_iter().flat_map(|r| &r.flags) {
                out.entry(f.clone()).or_insert_with(|| json!([v.v, name_of(&q), v.g]));
            }
        }
        Value::Object(out)
    }
}

/// Регионы одной точки.
pub struct Set<'a> {
    d: &'a Data,
    pub v: Vec<(&'a str, &'a Region)>,
}

impl<'a> Set<'a> {
    pub fn keys(&self) -> Vec<String> {
        self.v.iter().filter(|(k, _)| name_of(k) != GLOBAL).map(|(k, _)| k.to_string()).collect()
    }

    fn priority(k: &str, r: &Region) -> i64 {
        if name_of(k) == GLOBAL { i64::MIN } else { r.priority as i64 }
    }

    /// Обойти регионы от главных к общему: первый уровень приоритета, где кто-то ответил, — последний. Ответивший снимает вопрос со
    /// своих родителей.
    fn ask<T>(&self, mut f: impl FnMut(&str, &Region) -> Option<T>) -> Vec<T> {
        let mut level = None;
        let mut skip: Vec<String> = Vec::new();
        let mut out = Vec::new();
        for (k, r) in &self.v {
            let p = Self::priority(k, r);
            if level.is_some_and(|l| p < l) {
                break;
            }
            if skip.iter().any(|s| s == k) {
                continue;
            }
            if let Some(v) = f(k, r) {
                level = Some(p);
                skip.extend(self.d.parents(k));
                out.push(v);
            }
        }
        out
    }

    /// allow/deny здесь для игрока; None — нигде не сказано.
    pub fn state(&self, f: &str, w: &Who) -> Option<bool> {
        self.ask(|k, _| self.d.flag(k, f, w).and_then(Value::as_bool)).into_iter().reduce(|a, b| a && b)
    }

    /// Не «да/нет»: значение у самого главного.
    pub fn value(&self, f: &str, w: &Who) -> Option<&'a Value> {
        self.ask(|k, _| self.d.flag(k, f, w)).into_iter().next()
    }

    /// Можно ли здесь строить: самый главный уровень решает; на нём — флаг build, иначе свой ли игрок.
    pub fn build(&self, w: &Who) -> bool {
        self.ask(|k, r| {
            if let Some(v) = self.d.flag(k, "build", w).and_then(Value::as_bool) {
                return Some(v);
            }
            let open = self.d.flag(k, "passthrough", w).and_then(Value::as_bool);
            if open == Some(true) || (name_of(k) == GLOBAL && open.is_none() && r.members.is_empty() && r.owners.is_empty()) {
                return None; // сам не защищает
            }
            Some(self.d.member(k, w))
        })
        .into_iter()
        .all(|v| v)
    }

    /// Правка рамки a…b редактором мира: разрешать должен каждый задетый регион; общий — если рамка не целиком внутри какого-то.
    pub fn edit(&self, a: [i32; 3], b: [i32; 3], w: &Who) -> bool {
        let inside = self.v.iter().any(|(k, r)| name_of(k) != GLOBAL && r.points.is_empty() && (0..3).all(|i| r.min[i] <= a[i] && r.max[i] >= b[i]));
        self.v.iter().filter(|(k, _)| !inside || name_of(k) != GLOBAL).all(|q| {
            let one = Set { d: self.d, v: vec![*q] };
            one.state("worldedit", w) != Some(false) && one.build(w)
        })
    }

    /// Действие с блоком: запрет любого из флагов — нельзя; разрешение — можно даже чужому; иначе — как со стройкой.
    pub fn may(&self, flags: &[&str], w: &Who) -> bool {
        let s: Vec<Option<bool>> = flags.iter().map(|f| self.state(f, w)).collect();
        !s.contains(&Some(false)) && (s.contains(&Some(true)) || self.build(w))
    }
}

/// Кто в какие регионы вошёл и из каких вышел.
pub fn crossed(old: &[String], new: &[String]) -> (Vec<String>, Vec<String>) {
    (new.iter().filter(|k| !old.contains(k)).cloned().collect(), old.iter().filter(|k| !new.contains(k)).cloned().collect())
}

/// Сколько регионов у игрока и сколько можно.
pub fn limit(d: &Data, w: &Who) -> (u32, Limit) {
    let have = d.regions.values().filter(|r| r.owners.players.contains(&w.name)).count() as u32;
    let mut l = d.settings.claim.clone();
    for (g, x) in &d.settings.claim_groups {
        if w.groups.contains(g) {
            l = Limit { count: l.count.max(x.count), area: l.area.max(x.area) };
        }
    }
    (have, l)
}

#[cfg(test)]
pub mod tests {
    use super::*;

    pub fn who(n: &str) -> Who {
        Who { name: n.into(), groups: HashSet::new() }
    }

    pub fn region(min: [i32; 3], max: [i32; 3]) -> Region {
        Region { min, max, ..Default::default() }
    }

    fn data() -> Data {
        let mut d = Data::default();
        let mut a = region([0, 0, 0], [99, 99, 99]);
        a.owners.players.insert("anna".into());
        d.regions.insert("0/town".into(), a);
        let mut b = region([10, 0, 10], [19, 99, 19]);
        b.members.players.insert("boris".into());
        b.parent = Some("town".into());
        d.regions.insert("0/house".into(), b);
        d
    }

    fn set(d: &mut Data, k: &str, f: &str, v: Value, g: Option<&str>) {
        d.regions.get_mut(k).unwrap().flags.insert(f.into(), Flag { v, g: g.map(str::to_string) });
    }

    #[test]
    fn membership() {
        let d = data();
        let (anna, boris, vera) = (who("anna"), who("boris"), who("vera"));
        assert!(d.at(0, 200, 5, 200).build(&vera), "вне регионов — можно");
        let town = d.at(0, 50, 5, 50);
        assert!(town.build(&anna) && !town.build(&boris) && !town.build(&vera));
        // дом внутри города, тот же приоритет: жилец дома строит, хозяин города — тоже (родитель)
        let house = d.at(0, 15, 5, 15);
        assert_eq!(house.v.len(), 2);
        assert!(house.build(&boris) && house.build(&anna) && !house.build(&vera));
        assert!(d.at(1, 15, 5, 15).build(&vera), "другой мир");
    }

    #[test]
    fn same_priority_strangers_do_not_mix() {
        let mut d = data();
        let mut c = region([15, 0, 15], [30, 99, 30]);
        c.owners.players.insert("vera".into());
        d.regions.insert("0/shop".into(), c);
        // пересечение чужих регионов равного приоритета: нужно быть своим в обоих
        assert!(!d.at(0, 16, 5, 16).build(&who("vera")) && !d.at(0, 16, 5, 16).build(&who("boris")));
        d.regions.get_mut("0/shop").unwrap().priority = 5;
        assert!(d.at(0, 16, 5, 16).build(&who("vera")) && !d.at(0, 16, 5, 16).build(&who("anna")));
    }

    #[test]
    fn flags_and_groups() {
        let mut d = data();
        let (anna, boris, vera) = (who("anna"), who("boris"), who("vera"));
        set(&mut d, "0/town", "pvp", json!(false), None);
        assert_eq!(d.at(0, 15, 5, 15).state("pvp", &vera), Some(false), "от родителя");
        set(&mut d, "0/house", "pvp", json!(true), None);
        assert_eq!(d.at(0, 15, 5, 15).state("pvp", &vera), Some(true), "дочерний главнее");
        assert_eq!(d.at(0, 50, 5, 50).state("pvp", &vera), Some(false));
        // двери: чужому нельзя, пока не разрешат
        assert!(!d.at(0, 50, 5, 50).may(&["interact", "use"], &vera) && d.at(0, 50, 5, 50).may(&["interact", "use"], &anna));
        set(&mut d, "0/town", "use", json!(true), None);
        assert!(d.at(0, 50, 5, 50).may(&["interact", "use"], &vera) && !d.at(0, 50, 5, 50).may(&["interact", "chest-access"], &vera));
        set(&mut d, "0/town", "use", json!(false), None);
        assert!(!d.at(0, 50, 5, 50).may(&["interact", "use"], &anna), "запрет — и своим");
        // вход: по умолчанию — для чужих
        set(&mut d, "0/house", "entry", json!(false), None);
        let s = d.at(0, 15, 5, 15);
        assert_eq!((s.state("entry", &vera), s.state("entry", &boris), s.state("entry", &anna)), (Some(false), None, None));
        set(&mut d, "0/house", "entry", json!(false), Some("all"));
        assert_eq!(d.at(0, 15, 5, 15).state("entry", &boris), Some(false));
        set(&mut d, "0/town", "greeting", json!("город"), None);
        set(&mut d, "0/house", "greeting", json!("дом"), None);
        assert_eq!(d.at(0, 15, 5, 15).value("greeting", &vera), Some(&json!("дом")));
    }

    #[test]
    fn priority_beats() {
        let mut d = data();
        set(&mut d, "0/town", "pvp", json!(false), None);
        let mut arena = region([40, 0, 40], [60, 99, 60]);
        arena.priority = 10;
        arena.flags.insert("pvp".into(), Flag { v: json!(true), g: None });
        arena.flags.insert("passthrough".into(), Flag { v: json!(true), g: None });
        d.regions.insert("0/arena".into(), arena);
        let s = d.at(0, 50, 5, 50);
        assert_eq!(s.state("pvp", &who("vera")), Some(true));
        assert!(!s.build(&who("vera")) && s.build(&who("anna")), "арена сама не защищает — решает город");
        // флаг build разрешает всем
        set(&mut d, "0/arena", "build", json!(true), None);
        assert!(d.at(0, 50, 5, 50).build(&who("vera")));
    }

    #[test]
    fn global_region() {
        let mut d = data();
        d.regions.insert(key(0, GLOBAL), Region::default());
        let vera = who("vera");
        assert!(d.at(0, 500, 5, 500).build(&vera), "пустой общий регион ничего не запрещает");
        set(&mut d, "0/__global__", "pvp", json!(false), None);
        assert_eq!(d.at(0, 500, 5, 500).state("pvp", &vera), Some(false));
        set(&mut d, "0/__global__", "build", json!(false), None);
        assert!(!d.at(0, 500, 5, 500).build(&vera));
        assert!(d.at(0, 15, 5, 15).build(&who("boris")), "в своём регионе — можно");
        assert!(d.at(0, 500, 5, 500).keys().is_empty());
        // редактор мира: внутри своего — можно, наполовину снаружи — решает и общий
        let ed = |a: [i32; 3], b: [i32; 3], n: &str| d.over(0, a, b).edit(a, b, &who(n));
        assert!(ed([20, 1, 20], [30, 9, 30], "anna") && !ed([20, 1, 20], [30, 9, 30], "vera"));
        assert!(!ed([90, 1, 90], [120, 9, 120], "anna") && ed([12, 1, 12], [13, 1, 13], "anna") && !ed([5, 1, 5], [13, 1, 13], "boris"));
    }

    #[test]
    fn polygons() {
        let mut r = region([0, 0, 0], [10, 10, 10]);
        r.points = vec![[0, 0], [10, 0], [0, 10]];
        assert!(r.has(0, 5, 0) && r.has(10, 5, 0) && r.has(5, 5, 5) && r.has(2, 5, 3));
        assert!(!r.has(6, 5, 5) && !r.has(10, 5, 10) && !r.has(2, 11, 3));
        assert_eq!(r.area(), 66);
        // вогнутый: вырез сверху
        let u = [[0, 0], [9, 0], [9, 9], [6, 9], [6, 3], [3, 3], [3, 9], [0, 9]];
        assert!(in_poly(&u, 1, 8) && in_poly(&u, 8, 8) && in_poly(&u, 5, 2) && !in_poly(&u, 5, 8) && !in_poly(&u, 10, 5));
        let count = (-2..14).flat_map(|x| (-2..14).map(move |z| (x, z))).filter(|(x, z)| in_poly(&u, *x, *z)).count();
        assert_eq!(count, 100 - 2 * 6);
    }

    #[test]
    fn repair_drops_nonsense() {
        let mut d = data();
        set(&mut d, "0/town", "pvp", json!("да"), None);
        set(&mut d, "0/town", "нет-такого", json!(true), None);
        set(&mut d, "0/town", "use", json!(true), Some("кто-то"));
        set(&mut d, "0/town", "entry", json!(true), Some("all"));
        d.regions.get_mut("0/town").unwrap().parent = Some("house".into());
        d.regions.get_mut("0/town").unwrap().min = [99, 0, 0];
        d.regions.get_mut("0/town").unwrap().max = [0, 99, 99];
        let lost = d.repair();
        assert_eq!(lost.len(), 4, "{lost:?}");
        assert_eq!(d.regions["0/town"].flags.len(), 1);
        assert_eq!(d.regions["0/town"].min, [0, 0, 0]);
        assert!(d.parents("0/house").len() <= 1 && d.parents("0/town").len() <= 1);
        let t = serde_json::to_string(&d).unwrap();
        assert_eq!(serde_json::from_str::<Data>(&t).unwrap(), d);
    }

    #[test]
    fn groups_of_roles() {
        let mut d = data();
        d.regions.get_mut("0/town").unwrap().members.groups.insert("vip".into());
        let mut v = who("vera");
        assert!(!d.at(0, 50, 5, 50).build(&v));
        v.groups.insert("vip".into());
        assert!(d.at(0, 50, 5, 50).build(&v));
        assert_eq!(limit(&d, &v).1.count, 4);
    }
}
