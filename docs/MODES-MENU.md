# Меню выбора режима

Окно в стиле лаунчера Cadance. Рисует его сам мод (`loader/src/mc189/loader/ModeSelect.java`) картинками из атласа.
Что в нём показать, решает сервер (`server/src/modes.rs`, файл `modes.json`).

## Как открыть
- Игрок: `/modes` (или `/menu`).
- НПС: `/npc action <id> add cmd:modes`. Команда выполняется от игрока, сервер присылает меню именно ему.
  `console:modes` не подойдёт: у консоли нет игрока.
- Модуль: `s.run_command(Some(игрок), "modes")`.
- Перечитать файл: `/modes reload` (право `modes.admin`). Если в файле ошибка, остаётся прежнее меню, а в чат приходит причина.

## modes.json (папка сервера; другой путь — `MC189_MODES`)
Если файла нет, при первом обращении сервер записывает пример (`server/modes.example.json`).
```json
{
  "title": "Выбор режима",
  "modes": [
    { "id": "sao", "name": "SAO: Bullet Ascension", "icon": "rifle", "color": "#0C34D2", "badge": "new",
      "desc": "Строка под карточками при наведении", "online": "server", "command": "spawn" },
    { "id": "bedwars", "name": "BedWars", "icon": "bed", "locked": true, "desc": "Скоро" }
  ]
}
```
| Поле | Что это |
|---|---|
| `id` | обязательно, уникально |
| `name` | подпись на карточке (длинная обрезается с «…») |
| `icon` | `farm sword bed crafting cubes party pistol tnt pickaxe island rifle soon`; другое имя рисуется как `soon` |
| `color` | `#RRGGBB`, лёгкая подсветка верха карточки |
| `badge` | `new` (зелёный), `popular` (фиолетовый), `event` (оранжевый); `badge_text` — свой текст ярлыка |
| `desc` | строка внизу окна при наведении |
| `online` | число, `"server"` (все на сервере) или `"world:<номер>"`; без поля счётчика нет |
| `locked` | закрыт: серая карточка с замком, клик не срабатывает |
| `perm` | право, без которого игрок режим не видит |
| `command` | команда от игрока, без `/`; `{player}` заменяется ником |
| `console` | команда от консоли (вместо `command`); `{player}` заменяется ником |

Режим на другом сервере: `"command": "server cham"` — переход через прокси (docs/BRIDGE.md); главный — `"command": "hub"`;
режим на настоящей 1.21.11 — `"command": "dual paper"` (docs/DUAL.md).

В шапке показаны все игроки сервера и кредиты игрока.

## Протокол
- Сервер → клиент, `MC189|Modes`: JSON `{title, online, currency?, modes:[{id, name, icon, locked, color?, badge?, badge_text?, desc?, online?}]}`.
  Если окно уже открыто, данные в нём обновляются. Если открыт чужой экран (чат, инвентарь), окно не открывается.
  `{"close":true}` закрывает окно.
- Клиент → сервер, `MC189|ModesC`: id режима (UTF-8). Сервер принимает клик, только если меню открыл он сам
  (один клик на одно открытие), режим не закрыт и у игрока есть право.

## Картинки
Холсты GPT лежат в `loader/art/modes/` (промты — в истории задачи; сетка 4×3 на фоне #FF00FF).
Атлас собирает `python tools/cut_menu_atlas.py loader/art/modes/ui_kit.webp loader/art/modes/icons.webp <папка>`,
готовые `modes_atlas.png` и `modes_atlas.txt` кладутся в `loader/res/mc189_gui/`. Новый значок: перерисовать холст значков
(или добавить третий) и дописать имя в `ICONS` скрипта, в `modes.rs` и в эту таблицу.

## Проверки
- Без окна: `--prepare-only --verify` рисует `game/ui-modes-test.png` (наведение) и `ui-modes-scroll.png` (прокрутка),
  а также проверяет клик и закрытый режим.
- Бот: `mc189-bot <адрес> --modes` проверяет: клик без меню игнорируется, `/modes` присылает JSON, закрытый режим
  не срабатывает, `sao` выполняет `spawn`.
