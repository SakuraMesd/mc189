//! Права модулей и те, что есть у всех, пока не запретишь: подсказки в меню. Остальные даёт ядро (perms.rs KNOWN) и то, о чём оно спрашивало.

/// (право, что даёт, разрешено ли всем без выдачи)
pub const LIST: &[(&str, &str, bool)] = &[
    ("*", "все права разом", false),
    ("roles.admin", "/lp — роли и права: выдавать можно только то, что есть у самого, и только младшим", false),
    ("chat.write", "писать в чат (запрети — будет молчать)", true),
    ("chat.color", "цвета &a в своих сообщениях", false),
    ("world.break", "ломать блоки", true),
    ("world.place", "ставить блоки", true),
    ("holograms.admin", "/holo — голограммы и их редактор", false),
    ("npc.admin", "/npc — НПС и их редактор", false),
    ("cases.admin", "/case — настройка донат-кейсов", false),
    ("chameleon.admin", "/cham — управление «Хамелеоном»", false),
    ("tacz.give", "/gun give, ammo — выдавать оружие", false),
    ("falldamage", "/falldamage — урон от падения", false),
    ("edit.*", "весь редактор мира вместе со схемами", false),
    ("command.spawn", "/spawn — на точку появления", true),
    ("command.hub", "/hub — в лобби", true),
    ("command.server", "/server — перейти в другой режим", true),
    ("command.menu", "/menu — меню режимов", true),
    ("command.modes", "/modes — меню режимов", true),
    ("command.list", "/list — кто в игре", true),
    ("command.help", "/help — список команд", true),
    ("command.skills", "/skills — свои навыки", true),
];
