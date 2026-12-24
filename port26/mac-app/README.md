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
| `UpdateMac.swift` | самообновление: вопрос, полоса загрузки, запуск помощника (см. «Самообновление») | — |

| `News.swift` | вкладка «Новости» с сайта: `NewsFeed` (cad_news фоном не чаще раза в 10 мин, картинка первой новости по https, уменьшенная один раз), `drawNewsFeed` — первая новость крупно с картинкой, остальные карточками в две колонки; без сети — сохранённая копия; ничего нет — «Новостей пока нет». Подключение — раздел «Новости» ниже | — |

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
- новости: `cad_news` — список с сайта (`https://mc-ru.org/news.json`, запасной `node.hoka.ink:8444/cadance/news.json`),
  без сети — сохранённая копия `<папка данных>/news.json`; блокирует до ~8 с на адрес (src/news.rs).
- выпуски: `cad_update` — свой выпуск (`CADANCE_BUILD` при сборке), выпуск в подписанном списке upd26 и запись
  `app_mac` для приложения Mac; самообновление — `cad_mac_state`, `cad_mac_check`, `cad_mac_download`, `cad_mac_apply`
  (см. «Самообновление»).

## Новости

Источник один — блок `<section id="news">` страницы `site/cadance/index.html` (пишет владелец). `tools/site_news.py`
превращает его в `news.json` (`{"v":1,"items":[{"title","date","when","text","image"}]}`), `tools/publish_site.py`
выкладывает его вместе со страницей (последним движением: `news.json`, потом `index.html`). Ядро (`src/news.rs`,
`cad_news`) берёт его с сайта, сохраняет копию и отдаёт окну; `Sources/News.swift` рисует.

Подключить к окну — 2 строки в `Sources/Screens.swift`, первыми в теле `func drawNews(_ p: P)`:

```swift
        drawNewsFeed(p)
        return
```

(или то же самое одной правкой: в `drawMain` `case "news":` заменить `drawNews(p)` на `drawNewsFeed(p)` и удалить
прежний `drawNews`). Снимки `--shot` без ядра показывают «Новостей пока нет» — выдуманных новостей нет и там.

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

## Обновления и сайт

- Сайт: положить `Cadance26.dmg` рядом с `Cadance26.exe` (mc-ru.org/Cadance26.dmg) и кнопку «Для Mac» на странице
  скачивания. Выкладка — только по просьбе владельца.
- Загрузчик и игра обновляются как на Windows (upd26), без нового .dmg. Само приложение — см. «Самообновление».
- Подписать ключом разработчика Apple и нотариально заверить — по желанию владельца (нужен платный аккаунт); тогда
  шаг 3 у игроков исчезнет.

## Самообновление (25 дек 2026, ветка pe/mac-update)

Раньше приложение только говорило «вышел новый лаунчер — скачай .dmg». Теперь оно меняет себя само:

1. **Запись в подписанном списке.** В `manifest.json` upd26 (подпись ed25519 тем же ключом `upd26::PUBKEY`, что и
   `app_win26`) — `"app_mac": {"build": N, "sha256": "…", "size": байт, "url": "https://mc-ru.org/Cadance26.dmg"}`.
   Ядро (`launcher26/src/macupd.rs`, `MacApp::from_list`) принимает её только с номером > 0, sha256 из 64 hex,
   размером 1 Б…512 МБ и адресом https. Сам .dmg лежит на хостах выпусков как `files/<sha256>` (качаем оттуда: сайт,
   зеркала, запасной адрес), `url` — последний запасной и страница «Скачать вручную».
   Выпуск: `python tools/publish_client26.py --mac-dmg dist/mac-app/Cadance26.dmg --mac-build N` (dmg собран
   `CADANCE_BUILD=N bash tools/mac-app/build.sh`). Без этих ключей прежняя запись `app_mac` с хоста переносится в
   новый список как есть (выпуск Windows не отменяет обновление Mac). Только по просьбе владельца.
2. **C API** (`core/cadance_core.h`):
   - `cad_mac_state()` — без сети: скачан ли новый выпуск (`staged`) и итог прошлой замены (`last`, один раз);
   - `cad_mac_check()` — сеть: ответ `cad_update` + `staged`, `last`;
   - `cad_mac_download(cb, user)` — блокирует: качает в `~/Library/Application Support/Cadance26/upd26/mac/
     Cadance26-<N>.dmg`, ход — `cb(user, сделано, всего)` не чаще ~1%; файл не принят, пока размер и sha256 не
     сошлись со списком (до того — `.part`, при ошибке удаляется); уже скачанный и целый — повторно не качает;
   - `cad_mac_apply(app_path)` — пока идёт подготовка или игра — отказ; проверяет путь (не .app, запуск прямо из
     `/Volumes/…` или из «временной копии» macOS (App Translocation), нет прав писать в папку — понятный отказ
     «перетащи в Программы» / «скачай вручную»), ещё раз сверяет sha256, кладёт помощника `apply.sh` и запускает его
     отдельной группой процессов. Ответ ok — окну сразу выйти (`NSApp.terminate`).
3. **Помощник** `update.sh` (вшит в ядро `include_str!`, копия — `upd26/mac/apply.sh`): ждёт закрытия окна (до минуты),
   ещё раз сверяет sha256, снимает карантин только с нашего проверенного .dmg, `hdiutil attach -nobrowse -noautoopen
   -readonly` во временную точку, проверяет в нём `Cadance26.app`: bundle id `org.mc-ru.cadance26`, `CFBundleVersion`
   равен N из списка, есть `Contents/MacOS/Cadance26`, `codesign --verify --deep --strict`. Дальше `ditto` в
   `.<имя>.new.<pid>` рядом с прежним (та же папка — тот же диск), `xattr -dr com.apple.quarantine` только с этой
   копии, ещё раз `codesign --verify`, отключает .dmg; обмен: прежнее → `.<имя>.old.<pid>`, новое → на место; прежнее
   удаляется только после успеха. Любая ошибка — прежнее остаётся/возвращается, .dmg отключается, приложение
   открывается снова, причина — в `upd26/mac/result` («fail N причина») и `apply.log`; окно покажет её при запуске.
   Успех — `result` «ok N», .dmg удалён, `open` нового приложения.
4. **Окно** — один новый файл `Sources/UpdateMac.swift` (`enum MacUpdate`): вопрос «Обновить / Позже / Скачать
   вручную», окошко с полосой загрузки, отказ — «Скачать вручную»; при запуске — сообщение о неудачной прошлой
   замене. Существующие файлы Swift не тронуты.

**Что дописать в существующие файлы Swift** (их сейчас правит другой агент, ветка pe/mac-swift):

```swift
// main.swift, AppDelegate.applicationDidFinishLaunching — вместо строки `Updates.watch()`:
MacUpdate.watch()
// (необязательно) Screens/Canvas — кнопка «Проверить обновления» в настройках, по нажатию:
MacUpdate.checkNow()
```

После этого `enum Updates` в main.swift больше не нужен — можно удалить.

Связка ключей после самообновления спросит доступ к записи «Cadance26» ещё раз («Разрешить всегда») — подпись «для
себя» у каждой сборки своя. Карантина у новой копии нет (качало ядро, не браузер, и снимаем его сами), поэтому
Gatekeeper второй раз не спрашивает. Прав администратора не просим: если папка приложения не наша — «скачай вручную».

Проверено на Windows: `cargo test` в launcher26 (`macupd::tests::*` — разбор записи, загрузка со сверкой sha256 и
размера с локального HTTP, битый/чужой хост → следующий адрес, `.part` не остаётся, итог прошлой замены, правила
пути, команда помощника; `capi::tests::whole_window_flow` — `cad_mac_*` через C API; `capi::tests::mac_update_entry`),
`cargo test` в upd26 (`file_urls_all_hosts`), помощник — `sh port26/mac-app/update-test.sh` (заглушки hdiutil, ditto,
codesign, xattr, PlistBuddy, open; Git Bash или macOS): обычная замена, не тот sha256, не тот выпуск, чужой bundle
id, сломанная подпись, путь не .app — прежнее приложение цело, .dmg отключён, рядом нет мусора.
Только на Mac: компиляция `UpdateMac.swift`, настоящие `hdiutil`/`ditto`/`codesign` на настоящем .dmg, замена в
`/Applications` и в `~/Applications`, повторный запуск, отказ из `/Volumes` и из App Translocation.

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
