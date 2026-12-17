# Страница скачивания (16 дек 2026)

- `site/cadance/` → https://node.hoka.ink:8444/cadance/ (nginx RU, sites-enabled/pack.node.hoka.ink; файлы в /opt/cadance/site).
- С 17 дек 2026 это полноценный сайт на https://mc-ru.org (docs/WEB-HOST.md); на старом адресе остаётся прежняя страница.
- Сама узнаёт систему: Windows — Cadance.exe, Mac и Linux — Cadance.jar, телефон — просит открыть на компьютере. Другую систему выбирают ссылкой.
- Кнопки ведут на Cadance.exe и Cadance.jar рядом — те же адреса, что и раньше; размер файла страница спрашивает сама.
- nginx: `location = /cadance { return 301 /cadance/; }` и `location /cadance/ { alias /opt/cadance/site/; index index.html; add_header Cache-Control "no-cache"; }`
  (точные `location =` для exe, jar и обновлений остаются и важнее).
