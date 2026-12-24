# Cadance 26

Отдельное рабочее пространство Rust, egui. В Windows из port26/launcher26

1. Собрать соседний loader26 через ../loader26/build.ps1 или указать CADANCE26_LOADER (полный путь к доверенному loader26.jar с каталогом lib рядом).
2. cargo +stable-x86_64-pc-windows-gnu build --release --locked
3. target/release/Cadance26.exe --prepare-only (с CADANCE26_HOME на временную папку) скачивает Java, библиотеки, клиент и ресурсы, выводит команду без ключа. Не запускает клиент и не обращается к аккаунтам.
4. target/release/Cadance26.exe открывает окно входа. Для Mac использовать cargo +stable build --release --locked и target/release/Cadance26.

## Ядро и окно Mac (src/lib.rs, capi.rs — port26/mac-app/README.md)

Вся логика — библиотека `cadance_core` (src/lib.rs): окно egui (src/ui, бинарник Cadance26, feature `window` — по
умолчанию) и окно Mac на Swift (port26/mac-app) работают поверх одних и тех же модулей. Запуск игры без окна — play.rs,
часы окна загрузки — splash.rs, C API для Mac — capi.rs (заголовок port26/mac-app/core/cadance_core.h, ABI 1, только
дописывать). Ядро без окна: `cargo test --no-default-features`; staticlib для Mac — `cargo rustc --release --lib
--no-default-features --crate-type staticlib` (на Mac это делает tools/mac-app/build.sh).

## Окно (src/ui — как Cadance 1.8.9: launcher-tauri/ui, launcher-jar Ui.java)

Окно 1180×664 без рамки, прозрачное за ступенчатыми углами, свои «свернуть»/«закрыть», перетаскивание за шапку. Экраны
«Вход в Cadance» и «Создать аккаунт» (ник переносится, «Пароли не совпадают.», после регистрации — сразу вход, «Пароль
запомнен» и «Забыть»), главная (3D-герой смотрит на курсор, «ИГРАТЬ», режимы с онлайном справа, строка состояния с полосой,
карточка ошибки с «Проверить файлы»/«Открыть настройки», «Собрать отчёт» и крестиком), профиль (герой вращается, скин,
тонкие руки, плащ, «Сменить пароль», «Выйти из аккаунта»), настройки (память 1–8 ГБ шагом 512 МБ, автонастройка, «Папка
игры», «Проверить файлы»; «Дополнительно» — сборщик ZGC/G1 и журнал лаунчера, 40 строк). Выбора Java нет (только 25).
После «Играть»: загрузчик из выпуска upd26 → установка → «Игра запущена — подключаемся к серверу» → метка
`[mc189] JOINED` (loader26 Join.java) → «Вы подключены, приятной игры!». Пока игра открыта, окно не перерисовывается само,
режимы не опрашиваются, герой стоит. Картинки и шрифт Monocraft (OFL) — assets/ui (из launcher-jar/res = launcher-tauri/ui).

- `Cadance26.exe --shot <png> [auth|register|home|trouble|profile|settings|advanced|remembered|change]` — снимок страницы без
  показа окна (тот же кадр egui, закрашенный на процессоре, ui/shot.rs); сравнивать с `java -cp launcher-jar/build/classes
  mc189.launcher.Main --shot <png> <страница>` ветки pc/launcher-tauri.
- `--self-update-only` — проверка самообновления без окна; в начале запуска — отметка `ok-N` для Cadance26.exe.

В settings.json (src/settings.rs) — ник, запоминание, адрес сервера, автонастройка (auto), режим (mode), память игры mem_mb
(1024..8192, шаг 512, по умолчанию 4096), сборщик gc (zgc | g1), запись jfr; там же remember.rs ведёт remembered и session —
только ники, без ключей. Запись — слиянием. Наш адрес по умолчанию `node.hoka.ink:25591` хранится ПУСТЫМ (сменится в
выпуске — подхватится сам); прежние локальные 127.0.0.1:25699/25565 переезжают на него. server.txt рядом с exe (у игроков —
рядом с Cadance26.exe, путь в CADANCE_EXE) важнее. **Порт 26 согласовать с proxy26** (его ещё нет): сейчас 25565, как в
assets/modes26.json; поменять — в DEFAULT_SERVER и modes26.json вместе.

## Папка данных (src/home.rs, как 1.8.9 docs/LAUNCHER-FILES.md)

%LOCALAPPDATA%/Cadance26, на macOS ~/Library/Application Support/Cadance26, на Linux ~/.cadance26; CADANCE26_HOME — своя (проверки).

- `game/` — своё у игрока (options.txt, mc189/ со скином, logs/, crash-reports/, reports/, сохранения настроек загрузчика).
- `system/` — assets, libraries, versions, runtime (Java Mojang), loader26 (копия загрузчика, если путь до него не годится
  для -javaagent), verified-v1.txt (штамп). Лишнее удаляется перед каждым запуском; в game/ — папка mods, чужие
  jar/dll/exe (кроме resourcepacks, shaderpacks, saves), журналы, отчёты о сбоях и hs_err старше 14 дней.
- `launcher/` — сам лаунчер (Cadance26.exe распаковывает), `upd26/` — обновления, `settings.json`.
- Прежняя раскладка (всё в корне) переезжает в system/ переименованием при первом запуске; открыта игра — пока по-старому.

## Установка и запуск (src/install.rs — как install.rs 1.8.9)

- Java 25 Mojang (java-runtime-epsilon; на Linux — linux, не windows-x64), её список файлов хранится рядом (.manifest.json).
  Код — client.jar, библиотеки, Java — сверяется полной sha1 при каждом запуске. Ресурсы: до 64 КБ — по размеру, больше — по
  sha1 со штампом system/verified-v1.txt (сутки, время «из будущего» не принимается), полная проверка — фоном после
  запуска игры (`Installed::verify`); упала установка — сразу полная проверка и повтор. Конфиг логов Mojang (client.logging).
- Прогресс: «Библиотеки: 312 из 590 МБ · 8,4 МБ/с · ещё 35 с» (net::NET, окно 6 с), мелочь — «Ресурсы: 12/40».
- `repair()` («Проверить файлы»): стирает штамп, .ok Java и копию загрузчика, ставит заново, возвращает число исправленных.
- `command()`: -Xmx = -Xms = mem_mb, ZGC или G1 (-XX:MaxGCPauseMillis=10), -XX:+UseCompactObjectHeaders,
  --enable-native-access, --sun-misc-unsafe-memory-access=allow, UTF-8 (file/stdout/stderr), -Dhonoka.auto, конфиг логов.
  Убраны JAVA_TOOL_OPTIONS, _JAVA_OPTIONS, JDK_JAVA_OPTIONS, CLASSPATH. -javaagent — только относительный ASCII-путь без «=»
  и только jar с `Premain-Class: honoka.loader26.Agent` (иначе копия в system/loader26). Текущая папка — game/.
  `--quickPlayMultiplayer` — ИМЯ хоста (settings::quick_play), IP — только для HOKA26_IP (settings::resolve).
  HOKA26_HOSTS — наш адрес, выбранный и адреса режимов (settings::hosts): им загрузчик отвечает ключом.
- Первый запуск: game/options.txt — ru_ru (или язык 1.8.9 из %LOCALAPPDATA%/MC189/game/options.txt), без онбординга,
  renderDistance 8, simulationDistance 6, чувствительность мыши и FOV из 1.8.9.
- Журнал вывода игры — game/logs/cadance26-game.log (прошлый — .prev.log, home::game_log).

## Ошибки и отчёт (src/trouble.rs, report.rs, assets/troubles26.txt)

Таблица как 1.8.9 (docs/LAUNCHER-ERRORS.md), приметы — под 26.4.1 (LWJGL 3, GLFW, драйверы, память, Vulkan/GL).
`from_error(e)` — не скачалось/не запустилось; `from_game(paths, код, вошла, когда)` — по свежему crash-report, hs_err или
«Game crashed!», код выхода до входа; `watch()` ждёт метку `[mc189] JOINED`. Карточка: title, text, `buttons()`.
`report::report()` — game/reports/cadance26-report-<время>.zip: журналы игры и загрузчика, crash-reports, hs_err,
settings.json без ключей, выпуск, ОС, память; ключи (и любые 64 hex подряд) вырезаны, папка пользователя — «~».

Проверки: `cargo test`; без окна — `CADANCE26_HOME=<временная> LOCALAPPDATA=<временная> Cadance26.exe --prepare-only`.

## Аккаунты (src/accounts.rs, auth.rs, remember.rs — как Cadance 1.8.9)

- База: https://mc-ru.org/account/, запасной адрес https://node.hoka.ink:8444/account/ (следующий — если этот не ответил
  или ответил ошибкой). CADANCE_ACCOUNTS — свои адреса через пробел (проверки).
- Ключ — PBKDF2 от пароля, пароль не хранится и в сеть не уходит. Ключи — в системном хранилище (служба Cadance26, имя — ник
  строчными). Несколько запомненных ников; вход с пустым паролем — по запомненному ключу; база не ответила, а ключ есть —
  пускаем (пароль проверит сервер игры). База ответила «неверный» — ключ забыт: «Пароль этого аккаунта сменили — введи новый.»
- Регистрация и смена пароля — не короче 6 символов (NEW_LEN), вход — прежний минимум 4 (старые пароли работают).
- Store: list, has, login, register, change_pass (/account/change), forget («Забыть»), logout (ключ и ник остаются).
- Проверки: cargo test (поддельная база на 127.0.0.1); живая база — только `cargo test live -- --ignored` по просьбе юзера.

## Режимы (src/modes.rs)

Пока игра не запущена, лаунчер раз в 30 с спрашивает `<база>status26` (ответ кэшируется в Cadance26/launcher/modes26.json;
без сети — кэш, при первом запуске — вшитый assets/modes26.json). Отдаёт его прокси клиента 26 из файла launcher-modes26.json
на RU — правка действует без выпуска лаунчера. Формат (до трёх режимов, лишнее и непонятное пропускается):

```json
{"ok": true, "modes": [
  {"id": "sao", "name": "Лобби", "desc": "Все режимы в одном месте", "image": "odyssey", "server": "хост:порт", "go": "", "online": 12},
  {"id": "cham", "name": "Хамелеон", "desc": "Прятки с раскраской", "image": "nebula", "server": "хост:порт", "go": "cham", "online": 3}
]}
```

id и go — a-z, 0-9, _ и -; name до 40 знаков, desc до 60; image — odyssey, nebula или outpost; online — число игроков или null.
«Призон» (id или go = paper, 1.21.11) клиенту 26 недоступен и не показывается. go — режим, в который игра войдёт сразу из лобби
(`-Dhonoka.go=<go>`, только если адрес сервера совпадает с адресом режима).

## Ключи игре

- `-Dhonoka.auto=1|0` — галочка «Автонастройка графики»; «Подобрать заново» (и повторное включение) пишет `fresh=1` в
  game/.cadance-auto.
- `-Dhonoka.go=<режим>` — см. выше.
- `-Dhonoka.pilot=<настройки>` — если задан CADANCE_PILOT (прогон без человека, docs/PILOT.md).

Запуск разрешает выдачу ответа HMAC только для выбранного адреса и порта.
Не передавать путь к недоверенному агенту. Удалённое обновление агента заменено подписанным каналом upd26 (docs/CLIENT-UPDATES26.md; подключено в окне: загрузчик выпуска перед запуском, самообновление фоном). Один exe для игроков — stub/ (Cadance26.exe).

Исходники net.rs и accounts.rs адаптированы из pc/launcher-tauri, install.rs, dual.rs и auth.rs из pc/port26.
Старый механизм обновлений 1.8.9 не используется во избежание подмены агента старым релизом.

## Скин и плащ (src/skin.rs, hero.rs — как Cadance 1.8.9)

- Скин: PNG 64×64 или старый 64×32 (переводится в 64×64, как это делает игра: левые рука и нога — зеркала правых),
  «Тонкие руки» — метка skin_slim; плащ: 64×32 (или 128×64 … 512×256). Всё пересжимается и кладётся в game/mc189/
  (skin.png, cape.png, skin_slim) — их при входе шлёт серверу загрузчик (loader26 Skins.java). Скин и плащ вместе — до
  31 000 байт (Skins.MAX_SEND). «Сбросить» — стандартный. Подписи: «Стандартный», «64×64», «Готово — увидишь в игре после
  входа на сервер» (skin::label, skin::DONE). Функции для окна: set/set_bytes, clear, current, png, set_slim/is_slim.
- 3D-модель (hero::Hero, виджет egui без новых зависимостей): Mode::Home — вполоборота, голова смотрит на курсор,
  Mode::Show — медленно вращается; второй слой, тонкие руки, плащ; без скина — космонавт (assets/astronaut.png = hero::astronaut()).
  `load(&game)` после смены скина, `pause(true)` пока открыта игра. Снимок без окна:
  `HERO_SHOT=<папка> cargo test hero -- --ignored shots` (программная отрисовка тех же граней).
