# Работа с двух машин (ПК + MacBook)

Общий код — в git на нашем RU-сервере, выкладка на боевой сервер — одной командой с любой машины.
Каждый чат Claude работает в своей копии репозитория; правила для него — в CLAUDE.md.

## Настройка MacBook (один раз)
1. Инструменты: Xcode CLT (`xcode-select --install`), [Homebrew](https://brew.sh), затем
   `brew install git` и JDK 25 (`brew install --cask temurin`), Rust: `curl https://sh.rustup.rs -sSf | sh`.
2. SSH-ключ и доступ к RU:
   ```
   ssh-keygen -t ed25519 -f ~/.ssh/honoka_ru -C mac
   cat ~/.ssh/honoka_ru.pub      # прислать в чат на ПК — его добавят в /root/.ssh/authorized_keys на RU
   ```
   В `~/.ssh/config`:
   ```
   Host honoka-ru
       HostName 2.152.87.39
       User root
       IdentityFile ~/.ssh/honoka_ru
   ```
3. Код: `git clone honoka-ru:/srv/git/mc189.git ~/mc189 && cd ~/mc189`
4. Сборка: `./build-loader.sh` (загрузчик), `./build-launcher-jar.sh` (лаунчер → dist/MC189-Launcher.jar),
   `cargo build --release -p mc189-server -p hello` (сервер и модули; модуль на Mac — `libhello.dylib`).

## Как работать вдвоём
- Начало сессии: `git pull --rebase`. Конец: `git commit` + `git push`.
- Крупное — в ветке `pc/…` или `mac/…`, потом слить в main. Мелкое — сразу в main с `pull --rebase` перед push.
- Выложить сервер: `./tools/deploy.sh` (ядро + модули, перезапуск ~2 с) или `./tools/deploy.sh modules`
  (только модули, без перезапуска — `module reload` в консоли сервера). Скрипт сам пушит текущую ветку,
  сервер собирает ровно этот коммит. На Windows — из Git Bash.
- Локальный сервер для проверок: `MC189_ADDR=127.0.0.1:25599 MC189_WORLD=/tmp/w189 MC189_MODULES=<папка с модулями>
  target/release/mc189-server`, бот: `target/release/mc189-bot 127.0.0.1:25599`.

## Модули сервера (папка module/)
Модуль — Rust-крейт в `modules/<имя>` с `crate-type = ["cdylib"]` и зависимостью `mc189-module-api`
(пример — `modules/hello`). Сервер грузит все `.so/.dll/.dylib` из `module/` при старте; консоль:
`module list | reload [id] | load <файл> | unload <id>`. Что умеет API (команды, вход/выход, чат, ломание/установка
блоков с отменой, сообщения, блоки мира, игроки) — документация в `module-api/src/lib.rs`.
Новый модуль = новая папка в `modules/` — выкладка подхватит его сама.

## Лаунчеры
- Windows: `dist/Launcher189.exe` (`./build.ps1`).
- Любая ОС: `dist/MC189-Launcher.jar` — двойной клик (нужна установленная Java 8+, для игры Java он скачает сам).
  На Mac по умолчанию Java 8 (старому LWJGL 2 так надёжнее), можно переключить на 25. Данные игры:
  `~/Library/Application Support/MC189`. OptiFine: кнопка «Скачать OptiFine», файл из «Загрузок» лаунчер найдёт сам.
