//! Панель строительных инструментов поверх существующего редактора мира.
use crate::{ui, Conn};
use serde_json::{json, Value};

// Разрешённый набор команд: данные клиента никогда не становятся произвольной командой.
const TOOLS: &[(&str, &str, &str, &str, &[&str])] = &[
    ("pos1", "Точка 1", "Поставить первую точку под ногами", "pos1", &[]),
    ("pos2", "Точка 2", "Поставить вторую точку под ногами", "pos2", &[]),
    ("clear", "Снять выделение", "Очистить обе точки", "sel", &[]),
    ("copy", "Копировать", "Скопировать область относительно игрока", "copy", &[]),
    ("paste", "Вставить", "Вставить буфер относительно текущего положения", "paste", &[]),
    ("paste_solid", "Вставить без воздуха", "Не заменять существующие блоки воздухом", "paste", &["-a"]),
    ("rotate", "Повернуть буфер", "Поворот на 90 градусов", "rotate", &["90"]),
    ("undo", "Отменить", "Отменить последнее изменение в этом мире", "undo", &[]),
    ("redo", "Повторить", "Повторить отменённое изменение", "redo", &[]),
    ("brush_stone", "Кисть: камень", "Включить каменную кисть радиусом 2 для ПКМ топориком", "brush", &["stone", "2"]),
    ("brush_held", "Кисть: блок в руке", "Включить кисть блоком из выбранной ячейки, затем взять топор", "held_brush", &[]),
    ("brush_off", "Выключить кисть", "Вернуть ПКМ топорика к выделению второй точки", "brush", &["off"]),
    ("held", "Заполнить блоком в руке", "Заполнить выделение выбранным в хотбаре блоком", "held_set", &[]),
    ("held_walls", "Стены из блока в руке", "Построить стены из выбранного в хотбаре блока", "held_walls", &[]),
    ("held_sphere", "Шар из блока в руке", "Создать шар радиусом 3 вокруг ног", "held_sphere", &[]),
    ("held_hsphere", "Полый шар из блока в руке", "Создать оболочку радиусом 3 вокруг ног", "held_hsphere", &[]),
    ("stone", "Заполнить камнем", "Заменить все блоки выделения камнем", "set", &["stone"]),
    ("dirt", "Заполнить землёй", "Заменить все блоки выделения землёй", "set", &["dirt"]),
    ("air", "Очистить область", "Заменить все блоки выделения воздухом", "set", &["air"]),
];

fn tool(key: &str) -> Option<&'static (&'static str, &'static str, &'static str, &'static str, &'static [&'static str])> {
    TOOLS.iter().find(|t| t.0 == key)
}

fn destructive(key: &str) -> bool { matches!(key, "stone" | "dirt" | "air" | "paste" | "paste_solid" | "held" | "held_walls" | "held_sphere" | "held_hsphere") }

fn panel(selected: &str, a: Option<(i32, i32, i32)>, b: Option<(i32, i32, i32)>, copied: bool, confirm: bool, brush: Option<(crate::world::BlockState, i32)>) -> Value {
    let t = tool(selected).unwrap_or(&TOOLS[0]);
    let point = |p: Option<(i32, i32, i32)>| p.map_or("не задана".to_string(), |(x, y, z)| format!("{x}, {y}, {z}"));
    json!({"id":"builder", "type":"list", "title":"СТРОИТЕЛЬ", "subtitle":"Инструменты редактирования мира",
        "items": TOOLS.iter().map(|t| json!({"key":t.0,"title":t.1,"sub":t.2})).collect::<Vec<_>>(),
        "selected": t.0,
        "detail":{"title":t.1,"text":t.2,"rows":[["Точка 1",point(a)],["Точка 2",point(b)],["Буфер",if copied {"есть"} else {"пуст"}.to_string()],["Кисть",brush.map_or("выключена".to_string(), |(b,r)| format!("{} · радиус {r}", crate::edit::block_name(b)))]]},
        "buttons":[{"id":"apply","label":if confirm {"Подтвердить"} else {"Применить"},"style":if confirm {"danger"} else {"primary"}},{"id":"close","label":"Закрыть"}],
        "hint":"Выделение: //wand и ЛКМ/ПКМ · Esc — закрыть"})
}

impl Conn {
    fn builder_show(&self, selected: &str) {
        let json = ui::window_text(&panel(selected, self.edit.pos1, self.edit.pos2, self.edit.clip.is_some(), self.edit.confirm_action.as_deref() == Some(selected), self.edit.brush));
        self.send(ui::show_msg(&json));
    }

    pub fn builder_open(&mut self) {
        if !self.can("edit") { self.msg("§cНет прав (нужно: edit)"); return; }
        self.edit.panel_open = true;
        self.edit.confirm_action = None;
        self.builder_show("pos1");
        self.edit_selection_sync();
    }

    pub fn builder_select(&mut self, selected: &str) {
        if !self.edit.panel_open || !self.can("edit") || tool(selected).is_none() { return; }
        self.edit.confirm_action = None;
        self.builder_show(selected);
    }

    pub fn builder_button(&mut self, button: &str, selected: &str) {
        if !self.edit.panel_open || !self.can("edit") { return; }
        if button != "apply" { return; }
        let Some(t) = tool(selected) else { return };
        if destructive(selected) && self.edit.confirm_action.as_deref() != Some(selected) {
            self.edit.confirm_action = Some(selected.to_string());
            self.builder_show(selected);
            return;
        }
        self.edit.confirm_action = None;
        if t.3 == "held_set" || t.3 == "held_walls" || t.3 == "held_brush" || t.3 == "held_sphere" || t.3 == "held_hsphere" {
            let held = self.inv.s.get(crate::inventory::HOTBAR + self.held).copied().flatten();
            if let Some((id, _, meta, _)) = held {
                let block = format!("{id}:{meta}");
                if crate::edit::parse_block(&block).is_some() {
                    let command = match t.3 { "held_set" => "set", "held_walls" => "walls", "held_sphere" => "sphere", "held_hsphere" => "hsphere", _ => "brush" };
                    if command == "sphere" || command == "hsphere" { self.edit_command(command, &[&block, "3"]); }
                    else { self.edit_command(command, &[&block]); }
                } else { self.msg("§cВ руке нужен блок с допустимым состоянием"); }
            } else { self.msg("§cВозьмите блок в руку"); }
        } else {
            self.edit_command(t.3, t.4);
        }
        self.builder_show(selected);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn panel_uses_whitelisted_tools_and_selection() {
        let p = panel("copy", Some((1, -90000, 3)), None, false, false, None);
        assert_eq!(p["selected"], "copy");
        assert_eq!(p["detail"]["rows"][0][1], "1, -90000, 3");
        assert!(tool("schem delete anything").is_none());
        assert_eq!(panel("unknown", None, None, false, false, None)["selected"], "pos1");
        assert_eq!(panel("air", None, None, false, true, None)["buttons"][0]["label"], "Подтвердить");
        for t in TOOLS { assert_eq!(TOOLS.iter().filter(|x| x.0 == t.0).count(), 1); }
    }
}
