//! Блоки, которые отвечают на ПКМ пустой (или любой, без Shift) рукой: двери, люки, калитки — open; рычаг — powered;
//! кнопка — powered на время (каменная 1 с, деревянная 1,5 с). Железные двери/люки рукой не открываются (как в ванили).
//! Дверь — обе половины. Регионы спрашиваются (guard::USE) до вызова.

/// Что поменять: список (место, новое имя) и, для кнопки, через сколько мс вернуть (место, имя).
pub struct Change {
    pub set: Vec<((i32, i32, i32), String)>,
    pub back_after: Option<(u64, (i32, i32, i32), String)>,
}

fn base(n: &str) -> &str {
    n.split('[').next().unwrap_or(n)
}

fn flip(n: &str, prop: &str) -> Option<String> {
    let (on, off) = (format!("{prop}=true"), format!("{prop}=false"));
    if n.contains(&on) {
        Some(n.replacen(&on, &off, 1))
    } else if n.contains(&off) {
        Some(n.replacen(&off, &on, 1))
    } else {
        None
    }
}

pub fn is_usable(n: &str) -> bool {
    let b = base(n);
    (b.ends_with("_door") || b.ends_with("_trapdoor") || b.ends_with("_fence_gate") || b.ends_with("_button") || b == "minecraft:lever")
        && !b.contains("iron_")
}

/// ПКМ по блоку `n` в p; get — имя соседа.
pub fn use_block(p: (i32, i32, i32), n: &str, get: &dyn Fn((i32, i32, i32)) -> String) -> Option<Change> {
    if !is_usable(n) {
        return None;
    }
    let b = base(n);
    if b.ends_with("_button") {
        if n.contains("powered=true") {
            return None; // уже нажата
        }
        let on = flip(n, "powered")?;
        let ms = if b.contains("stone") { 1000 } else { 1500 };
        return Some(Change { set: vec![(p, on)], back_after: Some((ms, p, n.to_string())) });
    }
    if b == "minecraft:lever" {
        return Some(Change { set: vec![(p, flip(n, "powered")?)], back_after: None });
    }
    let mut set = vec![(p, flip(n, "open")?)];
    if b.ends_with("_door") {
        let other = if n.contains("half=lower") { (p.0, p.1 + 1, p.2) } else { (p.0, p.1 - 1, p.2) };
        let o = get(other);
        if base(&o) == b {
            if let Some(f) = flip(&o, "open") {
                set.push((other, f));
            }
        }
    }
    Some(Change { set, back_after: None })
}

#[cfg(test)]
mod tests {
    #[test]
    fn door_both_halves() {
        let lower = "minecraft:oak_door[facing=east,half=lower,hinge=left,open=false,powered=false]";
        let upper = "minecraft:oak_door[facing=east,half=upper,hinge=left,open=false,powered=false]";
        let c = super::use_block((0, 5, 0), lower, &|p| if p == (0, 6, 0) { upper.into() } else { "minecraft:air".into() }).unwrap();
        assert_eq!(c.set.len(), 2);
        assert!(c.set.iter().all(|(_, n)| n.contains("open=true")));
        assert!(super::use_block((0, 0, 0), "minecraft:iron_door[facing=east,half=lower,hinge=left,open=false,powered=false]", &|_| String::new()).is_none());
        let b = super::use_block((0, 0, 0), "minecraft:stone_button[face=wall,facing=north,powered=false]", &|_| String::new()).unwrap();
        assert!(b.set[0].1.contains("powered=true") && b.back_after.unwrap().0 == 1000);
    }
}
