//! Закреплённые предметы хотбара (docs/LOBBY-ITEMS.md): компас, сундук и прочее в лобби — их нельзя выбросить, переложить,
//! поставить блоком или потерять при смерти. Что и в какой ячейке — говорит модуль (ABI 10, `lock_items`), следит ядро.
//!
//! Предмет узнаётся по x (четвёртое поле Item): старшие 32 бита — метка, младшие — хэш описания. Поменяли описание —
//! x другой, старый предмет исчезнет сам. Название, строки и блеск — в таблице по x; клиенту — NBT с тем же x внутри
//! mc189, поэтому в творческом, где предметы двигает клиент, метка не теряется.
//!
//! Творческий и наблюдатель: двигать и убирать можно. Вернулся в выживание или приключение — `fix` ставит всё на место.
use crate::inventory::{Inv, Item, HOTBAR, SLOTS};
use crate::proto::{Buf, LOCK_TAG};
use serde_json::Value;
use std::collections::HashMap;
use std::sync::RwLock;

#[derive(Clone, Debug, PartialEq)]
pub struct Lock {
    /// ячейка окна игрока (36..44)
    pub slot: usize,
    pub item: Item,
}

#[derive(Clone, Default)]
struct Look {
    name: String,
    lore: Vec<String>,
    glow: bool,
    /// хэш текстуры головы (heads.rs); пусто — обычный предмет
    head: String,
}

static LOOKS: RwLock<Option<HashMap<u64, Look>>> = RwLock::new(None);

/// Закреплённый предмет? У своих предметов (5000..5999) x занят редкостью — их не закрепляем.
pub fn is(it: Item) -> bool {
    it.3 >> 32 == LOCK_TAG && !(5000..=5999).contains(&it.0)
}

/// Описание модуля: `[{"slot":0..8,"id","damage","name","lore":[…],"glow","head"}]`. Ошибка — словами для журнала.
pub fn parse(spec: &str) -> Result<Vec<Lock>, String> {
    let v: Value = serde_json::from_str(spec).map_err(|e| format!("JSON: {e}"))?;
    let mut out: Vec<Lock> = Vec::new();
    for e in v.as_array().ok_or("нужен список")? {
        let slot = e["slot"].as_u64().filter(|s| *s < 9).ok_or("slot: 0…8")? as usize + HOTBAR;
        if out.iter().any(|l| l.slot == slot) {
            return Err(format!("ячейка {} занята дважды", slot - HOTBAR));
        }
        let head = e["head"].as_str().unwrap_or("").to_ascii_lowercase();
        if !head.is_empty() && !crate::heads::valid_hash(&head) {
            return Err("head — хэш текстуры головы".into());
        }
        let (id, damage) = if head.is_empty() {
            let id = e["id"].as_i64().filter(|i| (1..=32000).contains(i) && !(5000..=5999).contains(i)).ok_or("id предмета")? as i16;
            (id, e["damage"].as_i64().unwrap_or(0).clamp(0, 32767) as i16)
        } else {
            (crate::heads::ITEM, crate::heads::PLAYER)
        };
        let cut = |s: &str| s.chars().take(128).collect::<String>();
        let look = Look {
            name: cut(e["name"].as_str().unwrap_or("")),
            lore: e["lore"].as_array().into_iter().flatten().take(16).filter_map(Value::as_str).map(cut).collect(),
            glow: e["glow"].as_bool().unwrap_or(false),
            head,
        };
        // ячейка — тоже в хэш: два одинаковых предмета в разных ячейках не перепутаются
        let mut h: u32 = 0x811c_9dc5; // FNV-1a
        for b in format!("{slot}\0{id}\0{damage}\0{}\0{}\0{}\0{}", look.name, look.lore.join("\n"), look.glow, look.head).bytes() {
            h = (h ^ b as u32).wrapping_mul(0x0100_0193);
        }
        let x = LOCK_TAG << 32 | h as u64;
        LOOKS.write().unwrap().get_or_insert_with(HashMap::new).insert(x, look);
        out.push(Lock { slot, item: (id, 1, damage, x) });
    }
    Ok(out)
}

/// Навести порядок: чужие и лишние закреплённые предметы убрать, в выживании и приключении (`keep`) — каждый на своё место.
/// Что лежало на этом месте — перекладывается. Возвращает: менялось ли что-то и что не влезло (выбросить рядом).
pub fn fix(inv: &mut Inv, locks: &[Lock], keep: bool) -> (bool, Vec<Item>) {
    let mut changed = false;
    let right = |slot: Option<usize>, it: Item| {
        let known = locks.iter().find(|l| l.item.3 == it.3);
        match known {
            None => false,                                   // описание сменилось или модуль выключен
            Some(l) => !keep || (slot == Some(l.slot) && it == l.item), // в творческом — лежит где угодно
        }
    };
    for i in 0..SLOTS {
        if inv.s[i].is_some_and(|it| is(it) && !right(Some(i), it)) {
            inv.s[i] = None;
            changed = true;
        }
    }
    for c in [&mut inv.cursor, &mut inv.offhand] {
        if c.is_some_and(|it| is(it) && !right(None, it)) {
            *c = None;
            changed = true;
        }
    }
    let mut out = Vec::new();
    if keep {
        let mut moved = Vec::new();
        for l in locks {
            if inv.s[l.slot] != Some(l.item) {
                moved.extend(inv.s[l.slot].replace(l.item));
                changed = true;
            }
        }
        for it in moved {
            let left = inv.add(it);
            if left > 0 {
                out.push((it.0, left, it.2, it.3));
            }
        }
    }
    (changed, out)
}

/// Клик в окне тронет закреплённый предмет? `total` — ячеек в окне; инвентарь игрока — последние 36 (у своего окна — 0..44).
pub fn click_hits(inv: &Inv, window: u8, total: usize, slot: i16, button: u8, mode: u8) -> bool {
    let at = |i: usize| inv.s.get(i).copied().flatten().is_some_and(is);
    // цифра над ячейкой: обмен с хотбаром
    if mode == 2 && button < 9 && at(HOTBAR + button as usize) {
        return true;
    }
    if mode == 5 || slot < 0 {
        return false; // растягивание кладёт только в пустые и такие же — закреплённый оно не тронет
    }
    let i = slot as usize;
    let mine = if window == 0 { Some(i) } else { (i + 36 >= total && i < total).then(|| i + 36 - total + 9) };
    mine.is_some_and(at)
}

fn nbt_str(b: &mut Buf, s: &str) {
    b.u16(s.len() as u16).bytes(s.as_bytes());
}

fn tag(b: &mut Buf, ty: u8, name: &str) {
    b.u8(ty);
    nbt_str(b, name);
}

/// NBT закреплённого предмета: название, строки, блеск, голова и метка; false — предмет обычный.
pub fn write_item_tag(b: &mut Buf, it: Item) -> bool {
    if !is(it) {
        return false;
    }
    let look = LOOKS.read().unwrap().as_ref().and_then(|m| m.get(&it.3).cloned()).unwrap_or_default();
    tag(b, 10, "");
    tag(b, 10, "display");
    if !look.name.is_empty() {
        tag(b, 8, "Name");
        nbt_str(b, &look.name);
    }
    if !look.lore.is_empty() {
        tag(b, 9, "Lore");
        b.u8(8).i32(look.lore.len() as i32);
        for l in &look.lore {
            nbt_str(b, l);
        }
    }
    b.u8(0);
    tag(b, 3, "HideFlags");
    b.i32(63);
    if look.glow {
        tag(b, 9, "ench");
        b.u8(10).i32(0);
    }
    if !look.head.is_empty() {
        tag(b, 10, "SkullOwner");
        crate::heads::profile(b, &look.head);
    }
    tag(b, 10, "mc189");
    tag(b, 4, "x");
    b.i64(it.3 as i64);
    b.u8(0);
    b.u8(0);
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    const SPEC: &str = r#"[{"slot":0,"id":345,"name":"§bРежимы","lore":["§7ПКМ"]},{"slot":4,"id":54,"name":"Кейсы","glow":true}]"#;

    #[test]
    fn given_moved_back_and_kept() {
        let l = parse(SPEC).unwrap();
        let mut v = Inv::default();
        v.s[36] = Some((1, 5, 0, 0)); // камень лежал на месте компаса
        assert_eq!(fix(&mut v, &l, true), (true, vec![]));
        assert_eq!(v.s[36], Some(l[0].item));
        assert_eq!(v.s[40], Some(l[1].item));
        assert!(v.s.iter().flatten().any(|i| i.0 == 1 && i.1 == 5), "камень не пропал");
        assert_eq!(fix(&mut v, &l, true), (false, vec![]), "всё на месте — ничего не меняем");
        // творческий: унёс компас в рюкзак, сундук убрал — не трогаем
        v.s[20] = v.s[36].take();
        v.s[40] = None;
        assert_eq!(fix(&mut v, &l, false), (false, vec![]));
        // назад в выживание — снова на местах, без второй копии
        assert!(fix(&mut v, &l, true).0);
        assert_eq!(v.s.iter().flatten().filter(|i| is(**i)).count(), 2);
        assert_eq!((v.s[36], v.s[20]), (Some(l[0].item), None));
    }

    #[test]
    fn full_inventory_drops_what_did_not_fit() {
        let l = parse(SPEC).unwrap();
        let mut v = Inv::default();
        for i in 9..SLOTS {
            v.s[i] = Some((1, 64, 0, 0));
        }
        let (c, out) = fix(&mut v, &l, true);
        assert!(c);
        assert_eq!(out, vec![(1, 64, 0, 0), (1, 64, 0, 0)]);
    }

    #[test]
    fn changed_or_removed_description_takes_old_item_away() {
        let l = parse(SPEC).unwrap();
        let mut v = Inv::default();
        fix(&mut v, &l, true);
        let new = parse(r#"[{"slot":0,"id":345,"name":"Другое"}]"#).unwrap();
        fix(&mut v, &new, true);
        assert_eq!(v.s.iter().flatten().count(), 1);
        assert_eq!(v.s[36], Some(new[0].item));
        fix(&mut v, &[], false); // модуль выгрузили
        assert_eq!(v.s.iter().flatten().count(), 0);
    }

    #[test]
    fn clicks() {
        let l = parse(SPEC).unwrap();
        let mut v = Inv::default();
        fix(&mut v, &l, true);
        assert!(click_hits(&v, 0, 45, 36, 0, 0)); // взять мышью
        assert!(click_hits(&v, 0, 45, 36, 0, 1)); // Shift
        assert!(click_hits(&v, 0, 45, 36, 1, 4)); // Q над ячейкой
        assert!(click_hits(&v, 0, 45, 20, 0, 2)); // цифра 1 над рюкзаком
        assert!(!click_hits(&v, 0, 45, 20, 1, 2)); // цифра 2 — обычная ячейка
        assert!(!click_hits(&v, 0, 45, 37, 0, 0));
        assert!(!click_hits(&v, 0, 45, -999, 0, 0));
        // сундук: 27 своих + 36 игрока, хотбар — последние 9
        assert!(click_hits(&v, 1, 63, 54, 0, 1));
        assert!(!click_hits(&v, 1, 63, 55, 0, 1));
        assert!(!click_hits(&v, 1, 63, 0, 0, 0));
    }

    #[test]
    fn mark_survives_the_client() {
        let l = parse(SPEC).unwrap();
        let mut b = Buf::default();
        crate::survival::write_slot(&mut b, Some(l[1].item));
        assert_eq!(crate::proto::Reader::new(&b.0).slot().unwrap(), Some(l[1].item));
        // обычный предмет с чужим x метку не получает
        assert!(!is((345, 1, 0, 0)) && !is((5000, 1, 0, LOCK_TAG << 32)));
    }

    #[test]
    fn bad_specs() {
        for s in ["{}", r#"[{"slot":9,"id":1}]"#, r#"[{"slot":0}]"#, r#"[{"slot":0,"id":5001}]"#, r#"[{"slot":0,"id":1},{"slot":0,"id":2}]"#, r#"[{"slot":0,"head":"x"}]"#] {
            assert!(parse(s).is_err(), "{s}");
        }
    }
}
