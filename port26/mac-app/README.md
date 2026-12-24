# Cadance26 для macOS — родное приложение (Swift + ядро на Rust)

Решение владельца (24 дек 2026): лаунчер для Mac — настоящее приложение macOS (`Cadance26.app` в `Cadance26.dmg`), не
jar. Вечером 24 дек владелец уточнил вид: **обычное окно macOS** (системная шапка с родными кнопками «закрыть/свернуть»,
не своя рамка) и **гладкое оформление** — системный шрифт SF, скругления, мягкие тени, «стекло», без пиксельного
шрифта и без вращающегося 3D-героя в центре; раскладка — по превью владельца (логотип слева, вкладки «Главная»/«Новости»
по центру, «Настройки» справа, стеклянная колонка слева, ряд карточек режимов, большая синяя «Играть» внизу). Картинки —
наши (port26/launcher26/assets/ui). macOS 11 Big Sur и новее, Intel (x86_64, например MacBook Pro 2013) и Apple Silicon
(arm64) — одним «универсальным» файлом.

## Как устроено

```
port26/launcher26  (Rust)          ядро cadance_core: вход, настройки, режимы, установка, запуск, ошибки, отчёт, выпуски
  ├─ src/lib.rs                    вся логика без окна (одна на Windows и Mac)
  ├─ src/capi.rs                   C API для Mac (cad_*), проверка — src/capi/tests.rs
  ├─ src/play.rs, splash.rs        запуск игры и часы окна загрузки — общие для egui и Mac
  └─ src/ui/*  (feature "window")  окно egui для Windows, бинарник Cadance26 — как было
port26/mac-app     (Swift)         окно Mac: AppKit + Core Graphics
  ├─ core/cadance_core.h           заголовок C API (ABI 1), module.modulemap — модуль CadanceCore для Swift
  ├─ core/smoke.c                  проверка заголовка на C (Windows и Mac)
  ├─ Sources/*.swift               окно (см. ниже)
  └─ Info.plist                    шаблон (@BUILD@ подставляет сборка)
tools/mac-app/build.sh             сборка на Mac: обе половины ядра и окна, lipo, .app, подпись, .dmg
```

В Swift нет ни одной копии логики: все решения (что писать в settings.json, как входить, когда показывать карточку
ошибки, какой текст под «Автонастройкой», как вращается герой, как идёт кольцо загрузки) принимает ядро. Swift только
рисует и передаёт нажатия.

### Окно (Sources)

| файл | что | откуда перенесено |
|---|---|---|
| `main.swift` | NSApplication, обычное окно macOS (`.titled/.closable/.miniaturizable`, заголовок «Cadance», тёмная шапка), область 1180×664, меню ⌘Q и «Правка» (⌘C/⌘V/⌘A в полях), диалог «вышел новый лаунчер», ключ `--shot` | ui/mod.rs window |
| `Look.swift` | цвета, системный шрифт (SF), надписи, скруглённые фигуры, мягкие тени (кэш), размытие фона для «стекла» (Core Image), серые картинки режимов, переключатели, флажки, кружки выбора | — |
| `Screens.swift` | кадр: фон, шапка (логотип, вкладки «Главная»/«Новости», «Настройки»), стеклянная колонка (профиль, избранное), карточки режимов (выбранная — цветная в белой рамке, остальные серые; звёздочка — в избранное), «Играть», строка состояния с полосой, карточка ошибки, новости («Новостей пока нет» — у ядра нет источника новостей), профиль (плоский скин, плащ, тонкие руки, выход, смена пароля), настройки (память, автонастройка, эффекты, папка игры, проверка файлов; «Дополнительно» — сборщик, кэш классов, журнал), вход и регистрация | — |
| `Canvas.swift` | состояние экранов, мышь (наведение, нажатие, курсор-рука), плавные переходы, поля ввода (NSTextField поверх нарисованной рамки), перерисовка только при изменениях, избранные режимы (UserDefaults `cad.fav`) | ui/mod.rs App |
| `Hero.swift` | скин в профиле плоско, спереди (`SkinFlat`): части развёртки 64×64/64×32 и второй слой, без вращения | — |
| `Shot.swift` | `Cadance26 --shot <папка>`: снимки всех экранов в PNG на выдуманных данных, без ядра и сети (рисуется в память, `cacheDisplay`) — сборка на GitHub кладёт их в артефакт `shots/` | — |
| `Boot.swift` | окно загрузки после «Играть»: портал от кнопки, фон, луна, кольцо из 48 делений, надписи | ui/boot.rs paint |
| `Core.swift` | вызовы C API и разбор JSON | — |

Почему AppKit, а не SwiftUI: окно Windows — это холст с абсолютными координатами, градиентами и своими анимациями;
`NSView` + Core Graphics повторяет его один в один, а SwiftUI в macOS 11 не умеет ни окно без рамки с прозрачными углами
без AppKit, ни нужные поля ввода. Всё рисуется векторами и исходными картинками (они крупные: bg 1672×941, play
1140×244, logo 512×512) — на Retina чётко (масштаб `backingScaleFactor`, готовые картинки кэшируются под него).

Отличия от Windows (по природе macOS): игра после окна загрузки прячет окно лаунчера (`orderOut`), а не делает его
точкой 1×1; по закрытии игры окно возвращается само (и по щелчку на значок в Dock). Место окна для игры
(`-Dhonoka.win`) — в точках экрана, верх слева, как у Cadance26.jar. Журнал в «Дополнительно» прокручивается колесом.

## C API (port26/launcher26/src/capi.rs, core/cadance_core.h)

Строки — UTF-8; ответы — JSON (`cad_free`). События — callback из фонового потока: `state` (снимок при изменении),
`log` (строки журнала), `notice` (новый выпуск приложения).

- `cad_version`, `cad_init(root, resources, cb, user)` — папка данных (NULL → `~/Library/Application Support/Cadance26`,
  те же папки, что у Rust- и jar-лаунчера), ресурсы приложения (вшитый загрузчик, если есть).
- аккаунты: `cad_accounts`, `cad_has_key`, `cad_login`, `cad_register`, `cad_change_pass`, `cad_forget`, `cad_logout` —
  ключ в связке ключей macOS (служба `Cadance26`, имя — ник строчными: та же запись, что у Cadance26.jar).
- настройки: `cad_settings_get` (settings.json + `view`: память и сборщик по факту, подписи, эффекты, скин),
  `cad_settings_set` (слиянием, + `"effects"`), режимы `cad_modes`, скин `cad_skin_set/clear/slim`, `cad_open_game_dir`.
- игра: `cad_play({"mode","win"})`, `cad_cancel` (Java не запустится, когда кончится текущая подготовка), `cad_state`,
  `cad_log`, `cad_boot` (окно загрузки: портал, появление, прозрачность, кольцо, конец), `cad_repair`, `cad_report`
  (zip в game/reports, выделить в Finder), `cad_trouble_close`.
- герой: `cad_hero_info`, `cad_hero_texture` (RGBA 64×64; `cad_free_bytes`), `cad_hero_scene` (18 чисел на грань),
  `cad_hero_look`.
- выпуски: `cad_update` — свой выпуск (`CADANCE_BUILD` при сборке), выпуск в подписанном списке upd26 и запись
  `app_mac` для приложения Mac (см. «Обновления»).

## Что проверено на Windows (этот ПК)

- `cargo +stable-x86_64-pc-windows-gnu test` в port26/launcher26 — все проверки прежние (окно egui, установка, вход,
  режимы, AOT, отчёт…) и новые: `capi::tests::whole_window_flow` — весь путь окна Mac через C API в том же процессе
  (поддельная база аккаунтов, ключи в памяти, поддельная игра: регистрация, вход, запомненный ключ, смена пароля,
  настройки, режимы с базы, герой, «Играть» → события, сбой → карточка, «Отмена», отчёт, «Забыть»),
  `capi::tests::mac_update_entry`.
- `cargo test --no-default-features` — ядро без окна egui (так его собирает Mac).
- `cargo rustc --release --lib --no-default-features --crate-type staticlib` → `libcadance_core.a`, все 31 `cad_*` на
  месте; `core/smoke.c` собран MinGW с этой библиотекой и прошёл (заголовок совпадает с ядром).
- Окно Windows не изменилось: `Cadance26.exe --shot … home|settings|…` рисует как раньше, `cargo build --release --locked`.

## Что проверяется только на Mac

Swift здесь не собрать: компиляция `Sources/*.swift` (SDK macOS 11+), вид окна на Retina и без него, шрифт и
базовая линия надписей, поля ввода (вставка ⌘V, Tab, Enter, курсор), перетаскивание окна, свернуть/закрыть, связка
ключей (первый доступ к записи, созданной Cadance26.jar, спросит «Разрешить всегда»), выбор скина, окно загрузки и
переход в окно игры, запуск игры на Intel и Apple Silicon, сборка .dmg. Чек-лист — ниже.

## Сборка на Mac

```bash
xcode-select --install                 # один раз: Xcode Command Line Tools (swiftc, lipo, codesign, hdiutil)
git clone honoka-ru:/srv/git/mc189.git && cd mc189      # или git pull в своей копии
git checkout pe/mac-swift              # пока ветка не влита в main
bash tools/mac-app/build.sh            # Rust (rustup) ставится сам; итог — dist/mac-app/Cadance26.dmg
```

Необязательно: `CADANCE_BUILD=45 bash tools/mac-app/build.sh` (номер выпуска), `ARCHS=x86_64` (только Intel — быстрее
для проверки), `NO_DMG=1`, `CADANCE26_LOADER=/путь/loader26.jar` (вшить свой загрузчик; без него — подписанный выпуск
с mc-ru.org/upd26, как у Windows). Запуск без установки: `open dist/mac-app/Cadance26.app`; со своей папкой данных —
`CADANCE26_HOME=/tmp/c26 dist/mac-app/Cadance26.app/Contents/MacOS/Cadance26`.

Проверка заголовка на Mac (без окна): `cc port26/mac-app/core/smoke.c -Iport26/mac-app/core
-Ltarget/mac-app/rust/x86_64-apple-darwin/release -lcadance_core -framework Security -framework CoreFoundation -liconv
-o /tmp/smoke && CADANCE_UPD=0 /tmp/smoke /tmp/c26-smoke`.

## Как игроку поставить

1. Скачать `Cadance26.dmg` с сайта, открыть двойным щелчком.
2. Перетащить значок **Cadance** на папку **«Программы»** в том же окне.
3. Первый запуск: в «Программах» **правой кнопкой по Cadance → «Открыть» → «Открыть»** (приложение подписано «для
   себя», без нотариата Apple — Gatekeeper спрашивает один раз). На macOS 15 и новее, если кнопки «Открыть» нет:
   «Системные настройки → Конфиденциальность и безопасность → Всё равно открыть». Совсем не открывается — в Терминале
   `xattr -dr com.apple.quarantine /Applications/Cadance26.app`.
4. Дальше — как на Windows: вход, «Играть». Java 25 для Mac (Intel/Apple Silicon) и игру лаунчер скачает сам.
   Данные — `~/Library/Application Support/Cadance26` (общие с Cadance26.jar — переходить можно без потерь).
5. Связка ключей может спросить доступ к записи «Cadance26» — «Разрешить всегда» (после обновления приложения — ещё раз:
   подпись «для себя» у каждой сборки своя).

## Обновления и сайт (позже, не сделано)

- Сайт: положить `Cadance26.dmg` рядом с `Cadance26.exe` (mc-ru.org/Cadance26.dmg) и кнопку «Для Mac» на странице
  скачивания. Выкладка — только по просьбе владельца.
- Новое приложение: в подписанный список выпусков upd26 (tools/publish_client26.py) добавить запись
  `"app_mac": {"build": N, "url": "https://mc-ru.org/Cadance26.dmg", "sha256": "…", "size": …}` (адрес — только https и
  `.dmg`). Приложение сборки с меньшим `CADANCE_BUILD` при запуске покажет «Вышел новый лаунчер — Скачать» и откроет
  адрес в браузере. Сам себя .app не заменяет (без нотариата так надёжнее). Загрузчик и игра обновляются как на Windows
  (upd26), без нового .dmg.
- Подписать ключом разработчика Apple и нотариально заверить — по желанию владельца (нужен платный аккаунт); тогда
  шаг 3 у игроков исчезнет.

## Чек-лист самопроверки Swift (до первой сборки на Mac)

Писалось без компилятора — при первой сборке пройтись по ошибкам swiftc и по списку:

- [x] Только API macOS 11 SDK: AppKit, Core Graphics, Core Text, без SwiftUI, без async/await, без `if let x {`
      (Swift 5.7), без regex-литералов, без `any`/`some` — собирается Swift 5.5 (Command Line Tools для Big Sur).
- [x] `NSOpenPanel.allowedFileTypes` (на SDK 12+ — только предупреждение об устаревании).
- [x] Тернарники и массивы из `Field`/`SecureField` приведены к `NSTextField` явно.
- [x] У `NSWindow` своего init нет (`LauncherWindow.make()`), у `NSView` — `init(frame:)` + `required init?(coder:)`.
- [x] Callback ядра — замыкание без захвата (`@convention(c)`), в главный поток — через `DispatchQueue.main.async`.
- [x] Все строки ядра освобождаются (`Core.take` → `cad_free`), текстура — `cad_free_bytes`.
- [x] Вид перевёрнут (`isFlipped`), картинки рисуются с переворотом (`P.image`), текст — `textMatrix` (1, −1).
- [x] Шрифт полей — по PostScript-имени зарегистрированного Monocraft (`nsFont`), без приведения CTFont → NSFont.
- [ ] После сборки: сравнить экраны с Windows (`Cadance26.exe --shot <png> auth|register|home|trouble|profile|settings|
      advanced|remembered|change` на ПК) — шапка, «Играть», карточки режимов, панель входа с тенью, витрина профиля.
- [ ] Поля: набор, Tab, Enter → вход/регистрация, ⌘V, подсказка «Пароль запомнен», «Забыть».
- [ ] Окно: перетаскивание за шапку, «свернуть» (в Dock), «закрыть», щелчок по значку в Dock.
- [ ] «Играть»: портал, кольцо, окно игры встаёт на место лаунчера, лаунчер растворяется и возвращается после игры.
- [ ] Intel (MacBook Pro 2013, Big Sur) и Apple Silicon; `lipo -info` → x86_64 arm64.
