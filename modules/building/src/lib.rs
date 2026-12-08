//! Модуль «строительные блоки»: обшивка из пяти материалов (свои блоки 1043..1047 из loader/res/mc189_blocks.txt,
//! у каждого свой верх — «пол», низ и боковина — «стена»).
//! /blocks — список; /blocks give <материал|all> [кол-во] — выдать (право `blocks.give`).
//! Сами блоки (id, текстуры, модели) живут в загрузчике и в списке ядра; новый материал — строка в BLOCKS здесь
//! и блок в mc189_blocks.txt (id не менять никогда: на них стоят миры).
use mc189_module_api::*;

/// (ключ для команды, id блока, название)
const BLOCKS: &[(&str, i16, &str)] = &[
    ("iron", 1043, "Железная обшивка"),
    ("titanium", 1044, "Титановая обшивка"),
    ("steel", 1045, "Стальная обшивка"),
    ("copper", 1046, "Медная обшивка"),
    ("emerald", 1047, "Изумрудная обшивка"),
];

/// Русские названия материалов — тоже годятся как ключ: /blocks give железо
const ALIASES: &[(&str, &str)] = &[("железо", "iron"), ("титан", "titanium"), ("сталь", "steel"), ("медь", "copper"), ("изумруд", "emerald")];

pub const PERM_GIVE: &str = "blocks.give";

fn find(key: &str) -> Option<&'static (&'static str, i16, &'static str)> {
    let k = key.to_lowercase();
    let k = ALIASES.iter().find(|(ru, _)| *ru == k).map(|(_, en)| *en).unwrap_or(k.as_str()).to_string();
    BLOCKS.iter().find(|(key, id, _)| *key == k || id.to_string() == k)
}

/// Что выдать по аргументам «<материал|all> [кол-во]»: список (id, сколько) или текст ошибки.
fn parse_give(args: &str) -> Result<Vec<(i16, u8)>, String> {
    let mut it = args.split_whitespace();
    let what = it.next().ok_or("§e/blocks give <материал|all> [кол-во] — материалы: /blocks")?;
    let n = match it.next() {
        None => 64,
        Some(s) => s.parse::<u32>().ok().filter(|n| (1..=64).contains(n)).ok_or("§cКоличество — от 1 до 64")?,
    } as u8;
    if what.eq_ignore_ascii_case("all") || what.to_lowercase() == "все" {
        return Ok(BLOCKS.iter().map(|b| (b.1, n)).collect());
    }
    find(what).map(|b| vec![(b.1, n)]).ok_or_else(|| format!("§cНет материала «{what}». Список: /blocks"))
}

/// Положить стопку в первую пустую ячейку: сначала хотбар (36..44), потом рюкзак (9..35). false — места нет.
fn give(s: &Server, p: Player, id: i16, count: u8) -> bool {
    (36..=44).chain(9..=35).any(|slot| matches!(s.get_slot(p, slot), Some(it) if it.is_empty()) && s.set_slot(p, slot, Some(-1), Item::new(id, count, 0)))
}

#[derive(Default)]
struct Building;

impl Module for Building {
    fn enable(&self, s: &Server) {
        s.register_command("blocks", "строительные блоки: список; give <материал|all> [кол-во]");
        s.log(&format!("модуль building включён: блоков {}", BLOCKS.len()));
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if name != "blocks" {
            return false;
        }
        let (sub, rest) = args.trim().split_once(char::is_whitespace).unwrap_or((args.trim(), ""));
        match sub {
            "" | "list" => {
                s.send_message(p, "§bСтроительные блоки (у каждого свой пол и стена):");
                for (key, id, title) in BLOCKS {
                    s.send_message(p, &format!("§f{title} §7— {key}, id {id}"));
                }
                if s.has_perm(p, PERM_GIVE) {
                    s.send_message(p, "§7Выдать: /blocks give <материал|all> [кол-во]");
                }
            }
            "give" => {
                if !s.has_perm(p, PERM_GIVE) {
                    s.send_message(p, "§cНет прав");
                    return true;
                }
                match parse_give(rest) {
                    Err(e) => {
                        s.send_message(p, &e);
                    }
                    Ok(list) => {
                        let given = list.iter().filter(|(id, n)| give(s, p, *id, *n)).count();
                        if given == list.len() {
                            s.send_message(p, &format!("§aВыдано стопок: {given}"));
                        } else {
                            s.send_message(p, &format!("§eВыдано стопок: {given} из {} — в инвентаре нет места", list.len()));
                        }
                    }
                }
            }
            _ => {
                s.send_message(p, "§e/blocks — список; /blocks give <материал|all> [кол-во]");
            }
        }
        true
    }
}

module!(Building, "building", "0.1.0");

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keys_and_aliases() {
        assert_eq!(find("iron").unwrap().1, 1043);
        assert_eq!(find("Медь").unwrap().1, 1046);
        assert_eq!(find("1047").unwrap().0, "emerald");
        assert!(find("gold").is_none());
    }

    #[test]
    fn give_args() {
        assert_eq!(parse_give("steel").unwrap(), vec![(1045, 64)]);
        assert_eq!(parse_give("титан 8").unwrap(), vec![(1044, 8)]);
        assert_eq!(parse_give("all 2").unwrap().len(), 5);
        assert!(parse_give("").is_err());
        assert!(parse_give("iron 0").is_err());
        assert!(parse_give("iron 65").is_err());
        assert!(parse_give("wood").is_err());
    }

    /// Блоки модуля — те же id и имена, что в списке ядра.
    #[test]
    fn matches_core_list() {
        let list = include_str!("../../../loader/res/mc189_blocks.txt");
        for (key, id, title) in BLOCKS {
            let line = list.lines().find(|l| l.starts_with(&format!("{id};"))).unwrap_or_else(|| panic!("нет блока {id}"));
            let f: Vec<&str> = line.split(';').collect();
            assert_eq!(f[1], format!("mc189_build_{key}"));
            assert_eq!(f[2], *title);
        }
    }
}
