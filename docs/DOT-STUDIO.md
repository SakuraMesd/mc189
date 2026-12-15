# Студия для Dot (облачный агент ChatGPT рисует меню и HUD в игре)

Dot работает в облаке, на своём компьютере с терминалом: он ходит к нам по HTTPS командой curl. Его лимиты — отдельные
от Codex. Инструкцию (формат меню и HUD, запросы) он берёт сам: `GET https://node.hoka.ink:8444/studio/guide`
(`modules/canvas/dot_guide.md`).

## Как включить у игрока
`/ui dot` (право `canvas`) — новый ключ; клиент сам кладёт в буфер обмена готовое сообщение для Dot (ключ + команда
прочитать инструкцию). Новый `/ui dot` отменяет прежний ключ, `/ui dot off` — отключить. Ключи — sha256 в
`module/canvas/config.json` → `"dot"`. Работает, пока игрок в игре на SAO.

## Путь запроса
Dot → nginx на RU (`node.hoka.ink:8444`, TLS; `location /studio/` → `http://172.22.0.1:25691`) → порт сервера SAO →
ядро: соединение, которое начинается с `GET `/`POST`, — HTTP (`server/src/http.rs`, только `/studio/…`, тело до 4 МБ,
ответ до 30 с) → модуль canvas (ABI 9: событие `http`, ответ `http_reply`, можно позже) → `modules/canvas/src/dot.rs`.
Игроку — `MC189|Canvas`: 1 SHOW с `"draft": true` (черновик, кнопки не нажимаются), 8 HUD-черновик, 9 убрать черновики,
7 SHOT → клиент присылает PNG кадра частями `MC189|CanvasC` 6, 10 COPY (буфер обмена).

## Запросы (заголовок `Authorization: Bearer <ключ>`)
GET status · POST menu/show · POST menu/save · GET menu/load?id= · POST menu/restore?id= · POST hud/show · POST hud/save ·
GET hud/load · POST hud/reset · POST hud/restore · GET shot[?hud=1] (PNG) · POST image (PNG/JPG до 1,5 МБ → sha) ·
POST close · GET npcs · POST npc/bind. Сохранение проверяется как из игры (право canvas, разрешённые команды кнопок).

## Проверки
`tools/gpt-menu/test/dot_run.py` — curl-запросы → ядро → модуль → стенд-клиент через бота (26 проверок: ключи, черновики
только у автора, снимки меню и HUD, картинка, сохранение, опасная кнопка, НПС, отмена ключа).
