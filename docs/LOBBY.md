# Лобби: голограммы, НПС, донат-кейсы, модели Blockbench

Просьба юзера (10 дек): «делаем лобби на этом сервере — базовые модули: НПС, донат-кейсы, НПС с моделями, голограммы».

## 1. Как устроено
- **Ядро** (`server/src/lobby.rs`) держит «виртуальные сущности» модулей: в мире их нет, не сохраняются, модуль создаёт
  их заново при включении. Раз в тик (50 мс) ядро сверяет у каждого игрока, что он видит: тот же мир и ближе 64 блоков —
  показать; дальше/другой мир — убрать; сдвиг окна высокого мира — переставить. Клик (пакет 0x02) уходит модулю-владельцу.
- **Меню** — окно-сундук ядра (`MENU_WIN` = 120): ячейки описывает модуль, клик всегда отменяется (забрать предмет нельзя),
  модулю — событие. Повторный `menu_open` с тем же id — только новые ячейки (так едет рулетка кейса).
- **API модулей v4** (`module-api`): `entity_create/update/remove`, `menu_open/close`, `run_command` (от игрока — с его
  правами; от консоли), события `entity_click`, `menu_click`, `menu_closed`, `tick` (20 Гц). Сервер грузит и модули ABI 3
  (всё старое — оружие, кредиты, окна Codex — без пересборки). Команды модулей работают и из консоли (отправитель CONSOLE).

## 2. Описание сущности (JSON для entity_create)
Общие поля: `type`, `world` (0 — основной), `x y z`, `yaw`, `pitch`, `lines` (строки над сущностью, § — цвета).
- `"hologram"` — только строки (верхняя первая; `y` — высота верхней строки).
- `"npc"` — игрок: `skin_player` (ник; скин игрока онлайн сохраняется в `module/<модуль>/skins/<ник>.png` и берётся
  оттуда, когда его нет) или `skin_file` (PNG внутри папки модуля) + `slim`; `look` (смотрит на игрока ближе 8 блоков);
  `hand` {id, damage}; `model`, `model_scale`, `model_anim` — модель Blockbench (§7). Имя над головой скрыто, подпись — `lines`.
- `"display"` — невидимая стойка с предметом на голове (`item` {id, damage}), крутится (`spin`, °/тик), по ней кликают.

## 3. Меню (JSON для menu_open)
`{"id":"…","title":"…","rows":1..6,"items":[{"slot":0,"id":54,"count":1,"damage":0,"name":"§a…","lore":["…"],"glow":true}]}`

## 4. Модуль holograms (право `holograms.admin`)
`/holo create <id> <текст>` (над тобой), `add`, `set <id> <n> <текст>`, `insert`, `remove <id> <n>`, `move <id>`, `delete`,
`list`, `near`, `reload`. Цвета `&a`, подстановка `{online}`. Файл: `module/holograms/holograms.json`.

## 5. Модуль npc (право `npc.admin`)
`/npc create <id> [подпись]` (на твоём месте, смотрит как ты), `move`, `delete`, `list`, `near`, `reload`,
`line <id> add|set <n>|remove <n> [текст]`, `skin <id> <ник>`, `skinfile <id> <файл.png> [slim]`, `look <id> on|off`,
`hand <id>` (твой предмет в руке — ему), `model <id> <модель|-> [масштаб] [анимация]`,
`action <id> add msg:<текст>|cmd:<команда от игрока>|console:<команда консоли>`, `action <id> list|clear`.
В действиях `{player}` — ник кликнувшего. Кейс по НПС: `/npc action guide add cmd:case open common`. Файл: `module/npc/npcs.json`.

## 6. Модуль cases (право `cases.admin`)
- Кейсы и награды — `module/cases/cases.json` (нет файла — пишется пример `modules/cases/cases.example.json`).
  Награда: `name`, `icon`, `weight` (шанс = вес / сумма), `console` (команды консоли, `{player}`), `items`, `announce`.
- Ключи — `keys.json`; выдача: `case give <ник> <кейс> [кол-во]` (консоль или админ — так же подключается сайт доната),
  `case take`, `case keys <ник>`. Игрок: `/case`, `/case open <кейс>`, `/case claim` (предметы, что не влезли).
- Витрины — `/case station add <кейс>` (здесь), `station remove` (ближняя), `station list`; файл `stations.json`.
- Открытие: ключ списывается сразу, победитель выбирается по весам сразу, полоса наград едет и замедляется ~5 с;
  закрыл окно раньше или вышел — награда всё равно выдаётся.

## 7. НПС с моделью Blockbench
- Файл: `module/npc/models/<имя>.bbmodel` (текстуры внутри файла). Поддержано: кубы и меши, группы-кости с поворотами,
  анимации (linear, catmullrom, step; molang не считается). Лицо модели — на север (−Z), как обычно в Blockbench.
  Кость `head`/`голова` доворачивается за взглядом. По умолчанию играет `idle` (или первая зацикленная).
  Скрытое в редакторе («глаз» в Blockbench) рисуется, как в ModelEngine/BetterModel; не попадает в модель только
  «Export: off». Модели с фермы (ModelEngine `blueprints/*.bbmodel`) кладутся как есть — так перенесена Лика (`lika`).
- Перевод и снимок без игры: `MC189_RIG_IN=<файл.bbmodel> MC189_RIG_OUT=<папка> cargo test --release sample_models`
  → `<папка>/<имя>.rig.json`, потом RigShot (ниже).
- Сервер (`server/src/rig.rs`) переводит модель в оснастку, раздаёт по SHA-256 (`MC189|Model`: DEF/DATA/BIND,
  клиент просит `MC189|ModelC` GET); клиент кэширует в `<игра>/mc189/models/`. Нужен загрузчик с поддержкой — новый Cadance.
- Проверка без игры: `java mc189.loader.RigShot <rig.json> <out.png> [анимация] [время]` — пять видов модели.

## 8. Проверки
- `mc189-bot <адрес> --lobby` (`MC189_BOT_NPC_MODEL=<имя>` — ещё и модель): голограмма, НПС + клик, кейс с рулеткой; убирает за собой.
- `cargo test -p holograms -p npc -p cases`, `cargo test --bin mc189-server lobby rig`.
- Клиент: `--prepare-only --verify` → «НПС-модели: вставка в RenderPlayer true, оснастка и анимация — верно».
