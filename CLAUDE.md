# MC189 — правила для Claude (читать в начале каждого чата, на любой машине)

Проект ведётся с двух машин одновременно: Windows-ПК и MacBook (Intel). Память Claude у каждой машины своя,
поэтому всё общее записано здесь и в DEV.md / README.md. Новое важное правило — дописывать сюда и коммитить.

## Что это
Minecraft 1.8.9 + OptiFine без Forge/Fabric: свой загрузчик (`loader/`, Java --release 8), сервер на Rust (`server/`),
модули сервера (`module-api/`, `modules/*`), лаунчеры: `launcher/` (Windows .exe, Rust) и `launcher-jar/` (jar для Mac/всех).
Описание каждой части — README.md. Как делать модули сервера агенту в веб-версии Claude (через GitHub) — docs/MODULES-AGENT.txt.

## Git и параллельная работа
- Репозиторий: `honoka-ru:/srv/git/mc189.git` (ssh-хост honoka-ru = root@2.152.87.39). Основная ветка `main`.
- Перед работой `git pull --rebase`. Крупную задачу — в своей ветке (`pc/<тема>`, `mac/<тема>`), в main — когда готово.
- Не править одни и те же файлы с двух машин одновременно без нужды; при конфликте — rebase, не force-push в main.
- Коммиты: понятное сообщение по-русски.

## Сервер (боевой)
- Сервер MC189 в панели Pterodactyl (панель на DE, нода RU), id 13, uuid f1d52094-1b8b-4da0-8d1d-121ee3572eac,
  адрес игры 2.152.87.39:25590. Файлы: /var/lib/pterodactyl/volumes/<uuid>/ (mc189-server, world, world_space, module/).
- С 9 дек 2026 основной режим — **SAO: Bullet Ascension** (РПГ с огнестрелом, плоский мир): панель id 14, uuid 173411ac-e251-448b-903e-8b4b843a9b98,
  2.152.87.39:25591, startup `MC189_MODE=sao ./mc189-server` (docs/SAO-MODE.md). Выкладка/консоль: `MC189_TARGET=sao tools/deploy.sh`,
  `MC189_TARGET=sao tools/console.sh …`, бот `MC189_BOT_MODE=sao mc189-bot 2.152.87.39:25591` и `--sao`. Космос (id 13, 25590) — РЕЗЕРВ, остановлен;
  его код не удалять (выключается режимом), высокие чанки нужны обоим.
- Мини-режим «Хамелеон» (docs/CHAMELEON-MODE.md): панель id 17, uuid a078c817-62e2-4618-af8a-126fcdfc812a,
  копия SAO (`MC189_MODE=sao`), режим включает модуль chameleon (module/chameleon/config.json). Цель `MC189_TARGET=cham`.
- Режимы на настоящей 1.21.11 (docs/DUAL.md): сервер Paper в панели id 18, uuid 811f1186-3c7e-45ee-8d7f-ff07beb2db52,
  2.152.87.39:25593 напрямую (не через прокси), вход только по пропуску от хаба (плагин HonokaBridge, paper/honoka-bridge).
- С 10 дек 2026 игроки заходят через прокси **mc189-proxy** (docs/BRIDGE.md, служба systemd на RU, /opt/mc189-proxy/proxy.json):
  2.152.87.39:25591 → главный SAO, :25592 → сразу «Хамелеон». Серверы режимов — только внутри: SAO 172.22.0.1:25691,
  «Хамелеон» 172.22.0.1:25692 (в панели — 127.0.0.1). Переход: /hub, /server <режим>, /menu. Выкладка прокси —
  `MC189_TARGET=proxy tools/deploy.sh`. Боты ходят на 25591 как раньше (через прокси). Откат: /root/rollback/bridge-20261210-1411.
- Выкладка ТОЛЬКО через `tools/deploy.sh` (ядро+модули, перезапуск) или `tools/deploy.sh modules` (модули без перезапуска).
  Выкладывается закоммиченное и запушенное; две выкладки сразу не столкнутся (flock на сервере).
- Выкладка только из main и только если в коммите есть весь main с RU — скрипт это проверяет сам (иначе с сервера
  пропала бы чужая работа). Осознанно выложить ветку: `MC189_DEPLOY_BRANCH=1 tools/deploy.sh …` — только по просьбе юзера.
- Без просьбы юзера сервер не перезапускать и не останавливать (кроме выкладки, о которой он просил).
- Старая служба systemd `mc189` и /opt/mc189 — отключены, остались как бэкап.

## Проверки
- Тестовый сервер — локально на порту 25599 с временным миром, гасить по PID с порта, не по имени.
- Тест-бот `mc189-bot <адрес>` (`MC189_BOT_MODULES=1` — проверить модуль hello). На боевом — только если тест сам убирает за собой.
  Боту нужны права: локально — perms.json с ops [bota, botb, botc, bott, botv, bote, botfix, botw, bots]; на боевом — перед тестом
  `tools/console.sh "op BotA" …` (BotA BotB BotC BotT BotV BotE BotFix BotW BotS), после — `mc189-bot <адрес> --cleanup` (BotFix ещё оператор: уборке нужен /y), потом `deop`. Не трогать операторов юзера.
  С 5 дек вход по паролю (accounts.json на сервере): боты регистрируются сами своим ключом; аккаунты юзера не трогать.
  Пароль ботов на БОЕВОМ — секрет вне git: файл ~/.mc189-bot-pass (на ПК лежит; на Mac — скопировать с ПК), запуск:
  `MC189_BOT_PASS=$(cat ~/.mc189-bot-pass) mc189-bot 2.152.87.39:25590` (и так же `--cleanup`). Локально — без переменной.
- Клиент Minecraft самому не запускать: юзер играет сам. Проверка клиента без окна:
  `Launcher189.exe --prepare-only --verify` или `java -jar dist/MC189-Launcher.jar --prepare-only --verify`.
- `--prepare-only` меняет установку в %LOCALAPPDATA%\MC189. Игра на этом ПК открыта (есть javaw) — не запускать: подменит файлы режима
  26.3 под ногами. Тогда — с `LOCALAPPDATA` на временную папку.
- Небо/двойники можно рендерить без игры (LWJGL Pbuffer) — см. README «Мир космоса».
- Блоки новых версий: после правки генератора/моделей — `java -jar dist/MC189-Launcher.jar --prepare-only --verify --no-optifine`
  (печёт все модели как игра). id в `loader/res/mc189_blocks.txt` не менять никогда — на них стоят миры.

## Обновления клиента (docs/CLIENT-UPDATES.md)
- Игроки не перекачивают Cadance: правки клиента (loader/, списки в launcher/assets) выпускаются командой
  `python tools/publish_client.py` (новый лаунчер — `--cadance` из ветки pc/launcher-tauri). Скрипт не выпустит коммит без всего
  origin/main (иначе у игроков пропала бы чужая работа) — сначала влить main. Только по просьбе юзера,
  как выкладку сервера. Ключ подписи — ~/.mc189-sign.key (вне git; копия honoka-ru:/root/keys), не терять и не публиковать.

- Новые окна клиента — модулем с сервера, а не в загрузчике: 1.8.9 — `modules189/` (docs/CLIENT-MODULES.md), 26.3 — `modules26/`
  (docs/MODULES26.md). Тогда правка не требует выпуска лаунчера и перезапуска игры. Методы `Kit` и `ClientApi` не менять, только дописывать.

## Нельзя
- Класть OptiFine в git. Он вшит только в лаунчеры для игроков — Cadance.exe и Cadance.jar (автор OptiFine разрешил юзеру
  по почте, 9 дек 2026; jar — по решению юзера 13 дек). Файл подкладывается при сборке из launcher-tauri/optifine/
  (в .gitignore) или CADANCE_OPTIFINE. Launcher189.exe по-прежнему берёт jar, скачанный игроком с optifine.net.
- Класть в git/лаунчер файлы Mojang (client.jar, текстуры): их качает лаунчер или build-loader у себя.
- Тратить токены на многоагентные проверки (Workflow) без прямой просьбы.

## Codex (GPT) на ПК
- Работает в своей рабочей копии `D:\HOKARIA-Project\mc189-codex`, ветки `codex/<тема>`. Его зона — только модули сервера
  (`modules/<свой модуль>/`): пишет, проверяет и сам выкладывает (`tools/deploy.sh modules`, из main). Всё остальное —
  только по прямой просьбе юзера. Правила для него — AGENTS.md и docs/CODEX-MODULES.txt.

## Агент в веб-версии Claude (облако, GitHub SakuraMesd/mc189)
- Если ты работаешь в облачной машине с копией с GitHub: у тебя НЕТ доступа к серверам проекта (ssh honoka-ru, панель,
  tools/deploy.sh, tools/console.sh) — не пытайся. Работа: ветка `web/<тема>` → pull request в main. Модули — по
  docs/MODULES-AGENT.txt (там же сборка и проверка локальным сервером и ботом в облаке).
- GitHub — зеркало: основной репозиторий остаётся honoka-ru. Синхронизация на ПК: после слияния PR —
  `git pull github main && git push origin main`; после своих коммитов в main — `git push github main`.
