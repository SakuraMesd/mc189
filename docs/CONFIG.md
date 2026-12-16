# Где что настраивается

Серверы — в панели panel.hoka.ink: SAO id 14, «Хамелеон» id 17, «Призон» (Paper 26.3) id 18. Файлы правятся там же, во вкладке «Файлы».
После правки в консоли SAO — `reload` (всё) или `reload <что>`; перезапуск не нужен. Ошибка в файле — остаётся прежняя настройка,
причина видна в консоли. `help` — остальные команды.

| Что | Файл | Применить |
|---|---|---|
| Список режимов в игре | modes.json | reload modes |
| Свои предметы | items/ | reload items |
| Головы | heads/ | reload heads |
| НПС | module/npc/npcs.json | reload npc |
| Голограммы | module/holograms/holograms.json | reload holograms |
| Предметы лобби | module/lobbyitems/config.json | reload lobbyitems |
| Кейсы | module/cases/cases.json | reload cases |
| Адрес режима 26.3 | dual.json | сразу |
| Режимы в лаунчере | RU: /opt/mc189-proxy/launcher-modes.json | сразу |
| «Хамелеон» | module/chameleon/config.json | /cham reload (не посреди раунда) |
| Призон | server.properties, config/, plugins/ | перезапуск в панели |
| Модули Призона | plugins/HonokaModules/modules/ (docs/MODULES26.md) | /modules reload |

С ПК: `MC189_TARGET=sao|cham|paper tools/console.sh "команда"`.
