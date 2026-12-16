//! Команды /lp (docs/ROLES.md §4): язык как у LuckPerms. Ими же правит меню — правила и проверки одни.
use crate::data::*;

/// Кто правит. root — оператор или консоль: можно всё.
pub struct Actor {
    pub name: String,
    pub root: bool,
    pub weight: i32,
    pub own: Resolved,
}

#[derive(Default, Debug)]
pub struct Out {
    pub lines: Vec<String>,
    /// есть что сохранить
    pub changed: bool,
}

pub struct Env<'a> {
    pub now: u64,
    pub server: &'a str,
    pub online: &'a [String],
}

type R = Result<Out, String>;

fn say(s: impl Into<String>) -> R {
    Ok(Out { lines: vec![s.into()], changed: false })
}

fn list(head: String, rows: impl Iterator<Item = String>) -> R {
    Ok(Out { lines: std::iter::once(head).chain(rows).collect(), changed: false })
}

fn done(s: impl Into<String>) -> R {
    Ok(Out { lines: vec![format!("§a{}", s.into())], changed: true })
}

/// Разбор строки: слова по одному, остаток — как написан (в приставках важны пробелы).
struct Args<'a>(&'a str);

impl<'a> Args<'a> {
    fn next(&mut self) -> &'a str {
        let s = self.0.trim_start();
        let i = s.find(char::is_whitespace).unwrap_or(s.len());
        self.0 = &s[i..];
        &s[..i]
    }
    fn need(&mut self, what: &str) -> Result<&'a str, String> {
        Some(self.next()).filter(|s| !s.is_empty()).ok_or_else(|| format!("Не хватает: {what}"))
    }
    /// Остаток; в кавычках — ровно то, что в них.
    fn rest(&mut self) -> (String, bool) {
        let s = self.0.trim();
        self.0 = "";
        match s.strip_prefix('"').and_then(|s| s.strip_suffix('"')) {
            Some(q) => (q.to_string(), true),
            None => (s.to_string(), false),
        }
    }
}

pub fn valid_group(g: &str) -> bool {
    !g.is_empty() && g.len() <= 24 && g.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_' || b == b'-')
}

fn valid_nick(n: &str) -> bool {
    !n.is_empty() && n.len() <= 16 && n.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
}

fn valid_perm(p: &str) -> bool {
    !p.is_empty() && p.len() <= 64 && p.chars().all(|c| c.is_alphanumeric() || "._-*:".contains(c)) && p.find('*').is_none_or(|i| i + 1 == p.len() && (i == 0 || p[..i].ends_with('.')))
}

enum Who {
    User(String),
    Group(String),
}

impl Who {
    fn label(&self, title: &str) -> String {
        match self {
            Who::User(_) => format!("Игрок {title}"),
            Who::Group(g) => format!("Группа {g}"),
        }
    }
}

fn group(d: &Data, g: &str) -> Result<String, String> {
    let g = g.to_lowercase();
    if d.groups.contains_key(&g) {
        Ok(g)
    } else {
        Err(format!("Нет группы «{g}» (/lp listgroups)"))
    }
}

impl Actor {
    /// Можно ли править этого игрока или группу: только тех, кто ниже.
    fn over(&self, d: &Data, w: &Who, e: &Env) -> Result<(), String> {
        let weight = match w {
            Who::User(u) => d.weight_of(u, e.now, e.server),
            Who::Group(g) => d.groups.get(g).map_or(0, |g| g.weight),
        };
        if self.root || weight < self.weight {
            Ok(())
        } else {
            Err("Это не ниже тебя — править может только старший".into())
        }
    }
    /// Выдавать и забирать можно лишь то, что есть у самого.
    fn may(&self, perm: &str) -> Result<(), String> {
        if self.root || self.own.check(perm).is_some_and(|c| c.0) {
            Ok(())
        } else {
            Err(format!("У тебя самого нет права {perm}"))
        }
    }
    fn may_all(&self, h: &Holder) -> Result<(), String> {
        h.nodes.iter().try_for_each(|n| self.may(&n.k))
    }
    fn may_group(&self, d: &Data, g: &str, e: &Env) -> Result<(), String> {
        if self.root {
            return Ok(());
        }
        self.over(d, &Who::Group(g.into()), e)?;
        let Some(h) = d.groups.get(g) else { return Ok(()) };
        // права всех предков, на любых режимах: иначе чужое право пришло бы через группу
        self.may_all(h)?;
        d.groups_of(h, e.now, "*", false).iter().filter_map(|g| d.groups.get(g)).try_for_each(|h| self.may_all(h))
    }
    fn may_parents(&self, d: &Data, h: &Holder, e: &Env) -> Result<(), String> {
        h.parents.iter().try_for_each(|p| self.may_group(d, &p.k, e))
    }
}

pub const HELP: &[&str] = &[
    "§6Роли и права. §e/lp §7— меню. Команды — как у LuckPerms:",
    "§e/lp user <ник> info§7, §eparent add|set|remove <группа>§7, §eparent addtemp <группа> <срок>",
    "§e/lp user <ник> permission set <право> [true|false]§7, §esettemp <право> true <срок>§7, §eunset§7, §echeck <право>",
    "§e/lp user <ник> meta setprefix|setsuffix|setcolor|settag <текст>§7, §eaddtempprefix <срок> <текст>§7, §eclear <что>",
    "§e/lp user <ник> promote|demote <лестница>§7, §eclear§7, §eclone <ник>",
    "§e/lp group <группа> info|listmembers|setweight <n>|setdisplayname <название>|rename|clone <id>§7 и те же permission, parent, meta",
    "§e/lp creategroup|deletegroup <id>§7, §elistgroups§7, §ecreatetrack|deletetrack|listtracks§7, §etrack <id> append|insert|remove",
    "§e/lp search <право>§7, §echeck <ник> <право>§7, §elog§7, §esettings chat|tab|join|quit <вид>§7, §ereload",
    "§7Срок: 30d, 12h, 1h30m, 2w, 1mo, 1y. В конце server=cham — только на этом режиме. Право с * — вся ветка: edit.*",
];

pub fn run(d: &mut Data, a: &Actor, line: &str, e: &Env) -> R {
    // «server=…» — последним словом, но не в тексте приставки
    let (line, server) = match line.trim_end().rsplit_once(char::is_whitespace) {
        Some((l, s)) if s.starts_with("server=") && !l.contains(" meta ") => (l, s[7..].to_lowercase()),
        _ => (line, String::new()),
    };
    let mut x = Args(line);
    let out = match x.next().to_lowercase().as_str() {
        "user" | "u" => {
            let n = x.need("ник")?;
            if !valid_nick(n) {
                return Err("Ник: латиница, цифры и _, до 16".into());
            }
            holder(d, a, Who::User(n.to_lowercase()), n, &mut x, &server, e)
        }
        "group" | "g" => {
            let g = group(d, x.need("группа")?)?;
            holder(d, a, Who::Group(g.clone()), &g, &mut x, &server, e)
        }
        "creategroup" => {
            let g = x.need("id группы")?.to_lowercase();
            if !valid_group(&g) {
                return Err("id группы: латиница, цифры, _ и -, до 24".into());
            }
            if d.groups.contains_key(&g) {
                return Err(format!("Группа {g} уже есть"));
            }
            let weight = match x.next() {
                "" => 1,
                w => w.parse::<i32>().map_err(|_| "Вес — целое число")?.clamp(0, 499),
            };
            if !a.root && weight >= a.weight {
                return Err("Вес новой группы должен быть меньше твоего".into());
            }
            let (t, _) = x.rest();
            let title = if t.is_empty() { g.clone() } else { t.chars().take(32).collect() };
            d.groups.insert(g.clone(), Holder { title, weight, ..Default::default() });
            done(format!("Группа {g} создана"))
        }
        "deletegroup" => {
            let g = group(d, x.need("группа")?)?;
            if g == DEFAULT {
                return Err("Группу default удалить нельзя — она у всех".into());
            }
            a.over(d, &Who::Group(g.clone()), e)?;
            d.groups.remove(&g);
            d.repair();
            done(format!("Группа {g} удалена"))
        }
        "listgroups" | "groups" => {
            let mut v: Vec<_> = d.groups.iter().collect();
            v.sort_by_key(|(_, g)| -g.weight);
            list(format!("§6Группы ({}):", v.len()), v.iter().map(|(id, g)| format!("§e{id} §7вес {}, прав {} §f{}", g.weight, g.nodes.len(), paint(g.meta("prefix", e.now).unwrap_or(&g.title)))))
        }
        "listtracks" | "tracks" => list("§6Лестницы:".into(), d.tracks.iter().map(|(t, g)| format!("§e{t}§7: {}", g.join(" → ")))),
        "createtrack" => {
            let t = x.need("id лестницы")?.to_lowercase();
            if !valid_group(&t) || d.tracks.contains_key(&t) {
                return Err("Такая лестница есть или id не подходит (латиница, цифры, _ и -)".into());
            }
            d.tracks.insert(t.clone(), Vec::new());
            done(format!("Лестница {t} создана"))
        }
        "deletetrack" => {
            let t = x.need("лестница")?.to_lowercase();
            d.tracks.remove(&t).ok_or("Нет такой лестницы")?;
            done(format!("Лестница {t} удалена"))
        }
        "track" => track(d, &mut x),
        "search" => {
            let p = x.need("право")?.to_lowercase();
            let mut v = Vec::new();
            for (kind, m) in [("группа", &d.groups), ("игрок", &d.users)] {
                for (id, h) in m {
                    v.extend(h.nodes.iter().filter(|n| n.k == p).map(|n| format!("§7{kind} §e{id}§7: {}", node_text(n, e.now))));
                }
            }
            if v.is_empty() {
                say("§7Этого права ни у кого нет")
            } else {
                Ok(Out { lines: v, changed: false })
            }
        }
        "check" => {
            let n = x.need("ник")?.to_string();
            let p = x.need("право")?;
            say(check(d, &d.user(&n), &n, p, e, true))
        }
        "log" => {
            let n = x.next().parse::<usize>().unwrap_or(10).clamp(1, 50);
            list("§6Последние правки:".into(), d.log.iter().rev().take(n).map(|l| format!("§8{} назад §e{}§7: {}", left(e.now.saturating_sub(l.t)), l.by, l.what)))
        }
        "settings" => settings(d, &mut x),
        _ => Ok(Out { lines: HELP.iter().map(|s| s.to_string()).collect(), changed: false }),
    }?;
    if out.changed {
        d.log.push(Entry { t: e.now, by: a.name.clone(), what: format!("{}{}", line.trim(), if server.is_empty() { String::new() } else { format!(" server={server}") }) });
        d.tidy(e.now);
    }
    Ok(out)
}

fn settings(d: &mut Data, x: &mut Args) -> R {
    let k = x.need("chat, tab, join или quit")?.to_lowercase();
    let (v, _) = x.rest();
    if v.chars().count() > 160 {
        return Err("Не длиннее 160 знаков".into());
    }
    let def = Settings::default();
    let reset = v == "default";
    match k.as_str() {
        "chat" => {
            let v = if reset { def.chat } else { v };
            if !v.contains("{msg}") || !v.contains("{name}") && !v.contains("{player}") {
                return Err("В чате нужны {name} и {msg}".into());
            }
            d.settings.chat = v;
        }
        "tab" => {
            let v = if reset { def.tab } else { v };
            if !v.contains("{name}") && !v.contains("{player}") {
                return Err("В списке игроков нужен {name}".into());
            }
            d.settings.tab = v;
        }
        "join" => d.settings.join = if reset { def.join } else { v },
        "quit" => d.settings.quit = if reset { def.quit } else { v },
        _ => return Err("chat, tab, join или quit".into()),
    }
    done("Настройка изменена")
}

fn node_text(n: &Node, now: u64) -> String {
    let mut s = format!("{}{}", if n.v { "§a" } else { "§c−" }, n.k);
    if n.until > 0 {
        s += &format!(" §7(ещё {})", left(n.until.saturating_sub(now)));
    }
    if !n.server.is_empty() {
        s += &format!(" §8[{}]", n.server);
    }
    s
}

fn check(d: &Data, h: &Holder, name: &str, perm: &str, e: &Env, user: bool) -> String {
    match d.resolve(h, e.now, e.server, user).check(perm) {
        None => format!("§7{name}: {perm} — §eне задано"),
        Some((v, k, from)) => format!("§7{name}: {perm} — {} §7(«{k}» от {})", if v { "§aда" } else { "§cнет" }, if from.is_empty() { "себя".to_string() } else { format!("группы {from}") }),
    }
}

fn until(t: &str, e: &Env) -> Result<u64, String> {
    duration(t).map(|s| e.now + s).ok_or_else(|| format!("Срок «{t}» не понял: 30d, 12h, 1h30m, 2w, 1mo"))
}

/// Игрок или группа: права, родители, вид.
fn holder(d: &mut Data, a: &Actor, w: Who, typed: &str, x: &mut Args, server: &str, e: &Env) -> R {
    let user = matches!(w, Who::User(_));
    let mut h = match &w {
        Who::User(u) => d.user(u),
        Who::Group(g) => d.groups[g].clone(),
    };
    if let Who::User(u) = &w {
        // ник — как он пишется на самом деле
        h.title = e.online.iter().find(|o| o.eq_ignore_ascii_case(u)).cloned().unwrap_or(if d.users.contains_key(u) { h.title } else { typed.to_string() });
    }
    let label = w.label(&h.title);
    let op = x.next().to_lowercase();
    let msg = match op.as_str() {
        "info" | "" => return info(d, &h, &label, e, user),
        "permission" | "perm" | "p" => {
            let act = x.need("set, unset, settemp, check")?.to_lowercase();
            match act.as_str() {
                "info" | "list" => return list(format!("§6{label}, права:"), h.nodes.iter().map(|n| format!("§7- {}", node_text(n, e.now)))),
                "check" => return say(check(d, &h, &h.title, x.need("право")?, e, user)),
                _ => {}
            }
            a.over(d, &w, e)?;
            if act == "clear" {
                a.may_all(&h)?;
                h.nodes.clear();
                "права убраны".to_string()
            } else {
                permission(a, &mut h, &act, x, server, e)?
            }
        }
        "parent" => {
            let act = x.need("add, set, remove, addtemp")?.to_lowercase();
            if act == "info" || act == "list" {
                return list(format!("§6{label}, группы:"), h.parents.iter().map(|n| format!("§7- {}", node_text(n, e.now))));
            }
            a.over(d, &w, e)?;
            if act == "clear" {
                a.may_parents(d, &h, e)?;
                h.parents.clear();
                "группы убраны".into()
            } else {
                parent(d, a, &w, &mut h, &act, x, server, e)?
            }
        }
        "meta" => {
            let act = x.need("setprefix, setsuffix, setcolor, settag, set, clear")?.to_lowercase();
            if act == "info" {
                return list(format!("§6{label}, значения:"), h.meta.iter().map(|(k, v)| format!("§7- §e{k} §f{} §8({})", paint(&v.v), v.v)));
            }
            a.over(d, &w, e)?;
            meta(&mut h, &act, x, e)?
        }
        "promote" | "demote" if user => {
            let t = x.need("лестница")?.to_lowercase();
            let steps = d.tracks.get(&t).filter(|t| !t.is_empty()).ok_or("Нет такой лестницы (/lp listtracks)")?.clone();
            a.over(d, &w, e)?;
            let at = h.parents.iter().filter(|p| p.until == 0 && p.server == server).filter_map(|p| steps.iter().position(|s| *s == p.k)).max();
            let to = match (op.as_str(), at) {
                ("promote", None) => Some(0),
                ("promote", Some(i)) if i + 1 < steps.len() => Some(i + 1),
                ("promote", _) => return Err(format!("{} уже на верхней ступени", h.title)),
                (_, None) => return Err(format!("{} на этой лестнице не стоит", h.title)),
                (_, Some(i)) => i.checked_sub(1),
            };
            at.iter().chain(&to).try_for_each(|i| a.may_group(d, &steps[*i], e))?;
            h.parents.retain(|p| !(p.until == 0 && p.server == server && steps.contains(&p.k)));
            match to {
                Some(i) => {
                    h.parents.push(Node { server: server.into(), ..Node::new(&steps[i]) });
                    format!("{} до {}", if op == "promote" { "повышение" } else { "понижение" }, steps[i])
                }
                None => format!("больше не на лестнице {t}"),
            }
        }
        "clear" if user => {
            a.over(d, &w, e)?;
            a.may_all(&h)?;
            a.may_parents(d, &h, e)?;
            h = Holder { title: h.title, ..Default::default() };
            "всё убрано, остались обычные права".into()
        }
        "clone" if user => {
            let n = x.need("ник, кому скопировать")?;
            if !valid_nick(n) {
                return Err("Ник: латиница, цифры и _, до 16".into());
            }
            a.over(d, &Who::User(n.to_lowercase()), e)?;
            a.may_all(&h)?;
            a.may_parents(d, &h, e)?;
            let title = d.user(n).title;
            d.users.insert(n.to_lowercase(), Holder { title, ..h.clone() });
            return done(format!("{n}: всё то же, что у {}", h.title));
        }
        "setweight" if !user => {
            a.over(d, &w, e)?;
            let n = x.need("вес")?.parse::<i32>().map_err(|_| "Вес — целое число")?;
            if !(0..500).contains(&n) {
                return Err("Вес — от 0 до 499".into());
            }
            if !a.root && n >= a.weight {
                return Err("Вес должен быть меньше твоего".into());
            }
            h.weight = n;
            format!("вес {n}")
        }
        "setdisplayname" if !user => {
            a.over(d, &w, e)?;
            let (t, _) = x.rest();
            if t.is_empty() || t.chars().count() > 32 {
                return Err("Название — от 1 до 32 знаков".into());
            }
            h.title = t.clone();
            format!("название «{t}»")
        }
        "listmembers" | "members" | "rename" | "clone" if !user => {
            let Who::Group(g) = &w else { return Err("Это не группа".into()) };
            if op.ends_with("members") {
                let v: Vec<String> = d
                    .users
                    .values()
                    .filter_map(|u| {
                        let p = u.parents.iter().find(|p| p.k == *g && (p.until == 0 || p.until > e.now))?;
                        Some(if p.until > 0 { format!("{} §8({})§7", u.title, left(p.until - e.now)) } else { u.title.clone() })
                    })
                    .collect();
                return say(format!("§6{label}§7, игроков {}: {}", v.len(), v.join(", ")));
            }
            let to = x.need("новый id")?.to_lowercase();
            if !valid_group(&to) || d.groups.contains_key(&to) {
                return Err("Такая группа есть или id не подходит (латиница, цифры, _ и -)".into());
            }
            a.may_group(d, g, e)?;
            if op == "clone" {
                d.groups.insert(to.clone(), h);
                return done(format!("Группа {to} — копия {g}"));
            }
            if g == DEFAULT {
                return Err("Группу default переименовать нельзя, название — setdisplayname".into());
            }
            d.groups.remove(g);
            d.groups.insert(to.clone(), h);
            for o in d.groups.values_mut().chain(d.users.values_mut()) {
                o.parents.iter_mut().filter(|p| p.k == *g).for_each(|p| p.k = to.clone());
            }
            d.tracks.values_mut().flatten().filter(|s| *s == g).for_each(|s| *s = to.clone());
            return done(format!("Группа {g} теперь {to}"));
        }
        _ => return Err(format!("Не понял «{op}». /lp help")),
    };
    match w {
        Who::User(u) => d.users.insert(u, h),
        Who::Group(g) => d.groups.insert(g, h),
    };
    done(format!("{label}: {msg}"))
}

fn permission(a: &Actor, h: &mut Holder, act: &str, x: &mut Args, server: &str, e: &Env) -> Result<String, String> {
    let k = x.need("право")?.to_lowercase();
    if !valid_perm(&k) {
        return Err("Право: буквы, цифры, точки; * — только в конце: edit.*".into());
    }
    a.may(&k)?;
    match act {
        "set" | "settemp" => {
            let temp = act == "settemp";
            let v = match x.next() {
                "" | "true" | "да" => true,
                "false" | "нет" => false,
                _ => return Err("После права — true или false".into()),
            };
            let until = if temp { until(x.need("срок")?, e)? } else { 0 };
            h.nodes.retain(|n| !(n.k == k && n.server == server && (n.until > 0) == temp));
            if h.nodes.len() >= 500 {
                return Err("Больше 500 прав в одном месте нельзя — собери их в группу".into());
            }
            let n = Node { k, v, until, server: server.into() };
            let t = format!("{}§a", node_text(&n, e.now));
            h.nodes.push(n);
            Ok(t)
        }
        "unset" | "unsettemp" | "remove" => {
            let was = h.nodes.len();
            h.nodes.retain(|n| !(n.k == k && n.server == server && (act != "unsettemp" || n.until > 0)));
            if h.nodes.len() == was {
                return Err(format!("Права {k} здесь и не было"));
            }
            Ok(format!("право {k} убрано"))
        }
        _ => Err("permission set|unset|settemp|check|info|clear".into()),
    }
}

#[allow(clippy::too_many_arguments)]
fn parent(d: &Data, a: &Actor, w: &Who, h: &mut Holder, act: &str, x: &mut Args, server: &str, e: &Env) -> Result<String, String> {
    let g = group(d, x.need("группа")?)?;
    a.may_group(d, &g, e)?;
    match w {
        Who::Group(me) if *me == g || d.groups_of(&d.groups[&g], e.now, "*", false).contains(me) => return Err(format!("{g} уже стоит на {me} — вышел бы круг")),
        Who::User(_) if g == DEFAULT && act != "set" => return Err("Группа default и так у всех".into()),
        _ => {}
    }
    match act {
        "add" | "addtemp" | "set" => {
            let end = if act == "addtemp" { until(x.need("срок")?, e)? } else { 0 };
            if act == "set" {
                a.may_parents(d, h, e)?;
                h.parents.clear();
            }
            let same = |p: &Node| p.k == g && p.server == server;
            if end > 0 && h.parents.iter().any(|p| same(p) && p.until == 0) {
                return Err(format!("Группа {g} уже есть навсегда"));
            }
            // повторная выдача на срок продлевает
            let more = h.parents.iter().filter(|p| end > 0 && same(p) && p.until > e.now).map(|p| p.until - e.now).max().unwrap_or(0);
            h.parents.retain(|p| !same(p));
            if !matches!(w, Who::User(_)) || g != DEFAULT {
                h.parents.push(Node { until: if end > 0 { end + more } else { 0 }, server: server.into(), ..Node::new(&g) });
            }
            Ok(if end > 0 { format!("{g} на {}", left(end + more - e.now)) } else { format!("теперь в группе {g}") })
        }
        "remove" | "removetemp" => {
            let was = h.parents.len();
            h.parents.retain(|p| !(p.k == g && p.server == server && (act == "remove" || p.until > 0)));
            if h.parents.len() == was {
                return Err(format!("Группы {g} здесь и не было"));
            }
            Ok(format!("группа {g} убрана"))
        }
        _ => Err("parent add|set|remove|addtemp|removetemp|info|clear".into()),
    }
}

fn meta(h: &mut Holder, act: &str, x: &mut Args, e: &Env) -> Result<String, String> {
    if matches!(act, "clear" | "unset" | "removeprefix" | "removesuffix") {
        let k = act.strip_prefix("remove").map_or_else(|| x.next().to_lowercase(), str::to_string);
        if k.is_empty() {
            h.meta.clear();
        } else if h.meta.remove(&k).is_none() {
            return Err(format!("Значения {k} здесь и не было"));
        }
        return Ok("убрано".into());
    }
    // setprefix, addprefix, settempprefix, addtempprefix, set <ключ>, settemp <ключ>
    let temp = act.contains("temp");
    let short = act.replacen("temp", "", 1);
    let mut k = short.strip_prefix("set").or(short.strip_prefix("add")).ok_or("meta setprefix|setsuffix|setcolor|settag|seticon|set <что> <текст>, clear")?.to_string();
    if k.is_empty() {
        k = x.need("название значения")?.to_lowercase();
    }
    if !valid_group(&k) || h.meta.len() >= 64 && !h.meta.contains_key(&k) {
        return Err("Название значения: латиница, цифры, _ и -, до 24; всего до 64".into());
    }
    let until = if temp { until(x.need("срок")?, e)? } else { 0 };
    let (mut v, quoted) = x.rest();
    if v.is_empty() {
        return Err("Не хватает: текст".into());
    }
    // без кавычек пробел с краю не написать — ставим сами, чтобы приставка не слиплась с ником
    if !quoted && (k == "prefix" || k == "tag") {
        v.push(' ');
    } else if !quoted && k == "suffix" {
        v.insert(0, ' ');
    }
    let max = if LOOK.contains(&k.as_str()) { 48 } else { 256 };
    if v.chars().count() > max || v.chars().any(char::is_control) {
        return Err(format!("Не длиннее {max} знаков"));
    }
    if k == "color" {
        let p = paint(&v);
        if p.is_empty() || p.chars().count() % 2 != 0 || p.chars().step_by(2).any(|c| c != '§') {
            return Err("Цвет ника: &a, &l, &#FF8800 — можно вместе: &c&l".into());
        }
    }
    let t = format!("{k} = §f{}§a", paint(&v));
    h.meta.insert(k, Val { v, until });
    Ok(t)
}

fn info(d: &Data, h: &Holder, label: &str, e: &Env, user: bool) -> R {
    let r = d.resolve(h, e.now, e.server, user);
    let mut v = vec![format!("§6{label}{}", if user { String::new() } else { format!(" «{}», вес {}", h.title, h.weight) })];
    v.push(format!("§7Группы: §f{}", if h.parents.is_empty() { "—".into() } else { h.parents.iter().map(|p| node_text(p, e.now)).collect::<Vec<_>>().join("§7, ") }));
    if user {
        v.push(format!("§7С наследованием: §f{}", r.groups.join(" → ")));
        v.push(format!("§7Вид: {}", d.style(&h.title, &r)["tab"].as_str().unwrap_or("")));
    }
    let own = h.nodes.iter().take(12).map(|n| node_text(n, e.now)).collect::<Vec<_>>().join("§7, ");
    v.push(format!("§7Своих прав {}, всего {} {own}", h.nodes.len(), r.perms.len()));
    Ok(Out { lines: v, changed: false })
}

fn track(d: &mut Data, x: &mut Args) -> R {
    let id = x.need("лестница")?.to_lowercase();
    let t = d.tracks.get(&id).ok_or("Нет такой лестницы (/lp listtracks)")?;
    let act = x.next().to_lowercase();
    match act.as_str() {
        "" | "info" => return say(format!("§e{id}§7: {}", t.join(" → "))),
        "clear" => {
            d.tracks.insert(id.clone(), Vec::new());
            return done(format!("Лестница {id} пуста"));
        }
        "rename" => {
            let to = x.need("новый id")?.to_lowercase();
            if !valid_group(&to) || d.tracks.contains_key(&to) {
                return Err("Такая лестница есть или id не подходит".into());
            }
            let t = d.tracks.remove(&id).unwrap_or_default();
            d.tracks.insert(to.clone(), t);
            return done(format!("Лестница {id} теперь {to}"));
        }
        _ => {}
    }
    let g = group(d, x.need("группа")?)?;
    let Some(t) = d.tracks.get_mut(&id) else { return Err("Нет такой лестницы".into()) };
    let was = t.iter().position(|s| *s == g);
    match act.as_str() {
        "append" | "insert" => {
            if g == DEFAULT {
                return Err("default есть у всех — на лестнице она не нужна".into());
            }
            let at = if act == "insert" { x.need("место, с 1")?.parse::<usize>().ok().filter(|n| *n > 0).ok_or("Место — число с 1")? - 1 } else { usize::MAX };
            if let Some(i) = was {
                t.remove(i);
            }
            t.insert(at.min(t.len()), g);
        }
        "remove" => {
            t.remove(was.ok_or("Этой группы на лестнице нет")?);
        }
        _ => return Err("track <id> info|append|insert|remove|clear|rename".into()),
    }
    let s = t.join(" → ");
    done(format!("Лестница {id}: {s}"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    const NOW: u64 = 1_000_000;

    fn root() -> Actor {
        Actor { name: "CONSOLE".into(), root: true, weight: i32::MAX, own: Resolved::default() }
    }
    fn actor(d: &Data, n: &str) -> Actor {
        Actor { name: n.into(), root: false, weight: d.weight_of(n, NOW, "sao"), own: d.resolve(&d.user(n), NOW, "sao", true) }
    }
    fn env() -> Env<'static> {
        Env { now: NOW, server: "sao", online: &[] }
    }
    fn ok(d: &mut Data, l: &str) -> String {
        run(d, &root(), l, &env()).unwrap_or_else(|e| panic!("{l}: {e}")).lines.join("\n")
    }
    fn has(d: &Data, n: &str, p: &str) -> bool {
        d.resolve(&d.user(n), NOW, "sao", true).check(p).is_some_and(|c| c.0)
    }

    #[test]
    fn players() {
        let mut d = Data::starter(&Value::Null);
        ok(&mut d, "user Bob parent add vip");
        ok(&mut d, "user bob parent addtemp premium 30d");
        ok(&mut d, "user bob parent addtemp premium 30d"); // продление
        assert_eq!(d.users["bob"].parents.iter().find(|p| p.k == "premium").unwrap().until, NOW + 60 * 86400);
        assert_eq!(d.users["bob"].title, "Bob");
        ok(&mut d, "user bob permission set fly");
        ok(&mut d, "user bob permission set cham.x true server=cham");
        ok(&mut d, "user bob permission settemp kick false 1h");
        assert!(has(&d, "BOB", "fly") && !has(&d, "bob", "cham.x"));
        ok(&mut d, "user bob permission unset fly");
        assert!(!has(&d, "bob", "fly") && run(&mut d, &root(), "user bob permission unset fly", &env()).is_err());
        ok(&mut d, "user bob parent set moder");
        assert_eq!(d.users["bob"].parents.len(), 1);
        assert!(ok(&mut d, "check bob ban").contains("да"));
        assert!(ok(&mut d, "user bob info").contains("moder → helper → default"));
        ok(&mut d, "user bob clear");
        assert!(!d.users.contains_key("bob")); // пустая запись не хранится
        assert_eq!(d.log.len(), 9);
    }

    #[test]
    fn look_keeps_spaces() {
        let mut d = Data::starter(&Value::Null);
        ok(&mut d, "group vip meta setprefix &a[Вип]");
        assert_eq!(d.groups["vip"].meta["prefix"].v, "&a[Вип] ");
        ok(&mut d, r#"group vip meta setprefix "&aВип server=x ""#);
        assert_eq!(d.groups["vip"].meta["prefix"].v, "&aВип server=x ");
        ok(&mut d, "user bob meta addtempprefix 7d &d[Праздник]");
        assert_eq!(d.users["bob"].meta["prefix"], Val { v: "&d[Праздник] ".into(), until: NOW + 7 * 86400 });
        ok(&mut d, "user bob meta setcolor &c&l");
        ok(&mut d, "user bob meta set homes 5");
        assert!(run(&mut d, &root(), "user bob meta setcolor красный", &env()).is_err());
        ok(&mut d, "user bob meta clear prefix");
        assert_eq!(d.users["bob"].meta.keys().collect::<Vec<_>>(), ["color", "homes"]);
    }

    #[test]
    fn groups_and_tracks() {
        let mut d = Data::starter(&Value::Null);
        ok(&mut d, "creategroup builder 30 Строитель мира");
        assert_eq!((d.groups["builder"].title.as_str(), d.groups["builder"].weight), ("Строитель мира", 30));
        ok(&mut d, "group builder permission set edit.*");
        ok(&mut d, "group builder parent add vip");
        assert!(run(&mut d, &root(), "group vip parent add builder", &env()).unwrap_err().contains("круг"));
        ok(&mut d, "user a parent add builder");
        ok(&mut d, "track donate insert builder 1");
        ok(&mut d, "group builder rename masters");
        assert_eq!((d.users["a"].parents[0].k.as_str(), d.tracks["donate"][0].as_str()), ("masters", "masters"));
        ok(&mut d, "deletegroup masters");
        assert!(d.users.get("a").is_none_or(|u| u.parents.is_empty()) && d.tracks["donate"] == ["vip", "premium"]);
        assert!(run(&mut d, &root(), "deletegroup default", &env()).is_err());
        for want in ["helper", "moder", "admin"] {
            ok(&mut d, "user b promote staff");
            assert_eq!(d.users["b"].parents[0].k, want);
        }
        assert!(run(&mut d, &root(), "user b promote staff", &env()).is_err());
        ok(&mut d, "user b demote staff");
        assert_eq!(d.users["b"].parents[0].k, "moder");
    }

    /// Младший не поднимет себя и никого выше себя.
    #[test]
    fn no_escalation() {
        let mut d = Data::starter(&Value::Null);
        for l in ["group admin permission set roles.admin", "user adm parent add admin", "user boss parent add owner", "user adm2 parent add admin", "creategroup trap 1", "group trap permission set secret.right server=cham", "creategroup trap2 2", "group trap2 parent add trap server=cham"] {
            ok(&mut d, l);
        }
        let a = actor(&d, "adm");
        for bad in [
            "user adm parent add owner",
            "user x parent add owner",
            "user x parent add admin",
            "user x parent add trap",
            "user x parent add trap2",
            "user adm permission set *",
            "user x permission set *",
            "user x permission set secret.right",
            "user boss clear",
            "user boss clone adm3",
            "user adm2 parent remove admin",
            "group owner permission set tp",
            "group owner clone o2",
            "group admin permission set op",
            "group vip permission set ship.*",
            "group vip parent add trap",
            "group vip setweight 80",
            "group trap clone t2",
            "creategroup x 90",
        ] {
            let before = serde_json::to_string(&d).unwrap();
            assert!(run(&mut d, &a, bad, &env()).is_err(), "{bad}");
            assert_eq!(before, serde_json::to_string(&d).unwrap(), "{bad}");
        }
        for good in ["user x parent add moder", "user x permission set tp", "group vip permission set edit.set", "user x promote donate", "creategroup event 5", "user x clear"] {
            run(&mut d, &a, good, &env()).unwrap_or_else(|e| panic!("{good}: {e}"));
        }
        assert_eq!(d.log.last().unwrap().by, "adm");
    }

    #[test]
    fn bad_input() {
        let mut d = Data::starter(&Value::Null);
        for bad in [
            "user",
            "user плохой info",
            "user bob permission set a*b",
            "user bob permission set *.x",
            "user bob permission settemp x true",
            "user bob parent add нет",
            "group нет info",
            "settings chat привет",
            "creategroup Плохая",
            "user bob meta setprefix",
            "user bob meta fly x",
            "user bob fly",
            "group vip setweight 900",
        ] {
            assert!(run(&mut d, &root(), bad, &env()).is_err(), "{bad}");
        }
        assert!(d.log.is_empty() && d.users.is_empty());
        assert!(ok(&mut d, "help").contains("LuckPerms"));
        ok(&mut d, "settings join -");
        assert_eq!(d.settings.join, "-");
    }
}
