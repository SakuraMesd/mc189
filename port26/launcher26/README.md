# Cadance 26

Отдельное рабочее пространство Rust, egui. В Windows из port26/launcher26

1. Собрать соседний loader26 через ../loader26/build.ps1 или указать CADANCE26_LOADER (полный путь к доверенному loader26.jar с каталогом lib рядом).
2. cargo +stable-x86_64-pc-windows-gnu build --release --locked
3. target/release/Cadance26.exe --prepare-only скачивает Java, библиотеки, клиент и ресурсы, выводит команду без ключа. Не запускает клиент и не обращается к аккаунтам.
4. target/release/Cadance26.exe открывает окно входа. Для Mac использовать cargo +stable build --release --locked и target/release/Cadance26.

В settings.json сохраняются ник, флаг запоминания и адрес сервера (изначально 127.0.0.1:25699).
Каталог данных %LOCALAPPDATA%/Cadance26, на macOS ~/Library/Application Support/Cadance26.
При запоминании входа ключ сохраняется через системное хранилище keyring.
Для повторного входа оставить пароль пустым. Для удаления ключа войти с паролем и снять галочку.
Регистрация создаёт аккаунт и продолжает запуск. Используется https://mc-ru.org/account/.
Запуск разрешает выдачу ответа HMAC только для выбранного адреса и порта.
Не передавать путь к недоверенному агенту. Удалённое обновление агента отключено до появления подписанного канала upd26.

Исходники net.rs и accounts.rs адаптированы из pc/launcher-tauri, install.rs, dual.rs и auth.rs из pc/port26.
Старый механизм обновлений 1.8.9 не используется во избежание подмены агента старым релизом.
