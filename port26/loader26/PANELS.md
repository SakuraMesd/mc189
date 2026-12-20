# Каналы Honoka

Один custom payload honoka:panel содержит один UTF-8 JSON без длины или нулевого байта.

~~~json
{"op":"show","id":42,"x":1.5,"y":70,"z":2.5,"style":{"lines":["<gradient:#FF0000:#0099FF>Honoka</gradient>","&#33FF99Lobby"],"size":1,"align":"center","anchor":"bottom","opacity":1,"line_spacing":1,"color":"#ffffff","billboard":"full","bg":{"on":true,"color":"#000000","alpha":0.65,"padding":0.25}}}
~~~

Для картинки указать style.bg.image с именем файла и передать в корне объекта images с ключом-именем и значением base64 PNG без префикса. Размер до 1024×1024, весь пакет до 512 КиБ. Повторный show заменяет панель. Снятие — {"op":"hide","id":42}. Сервер снимает панели при смене мира и выходе из области видимости. Одновременно до 32 панелей.

Стиль простой панели — как Holo 1.8.9 (модуль holograms шлёт его как есть), раскладка и вид — Holo.draw:
- pages (до 12 страниц по 12 строк до 512 символов; без pages — lines), page_time (≥ 0,5, по умолчанию 4): смена с затуханием 0,3 с;
  у каждой страницы свой размер.
- Разметка — HoloText: &0…&f, &l/&o/&n/&m, &r, &#RRGGBB, <#hex>, <color:#hex>, имена цветов, <gradient:#a:#b:…>, <b> <i> <u> <s>, </…>, <reset>.
  <img:имя[:высота]> (картинка в строке, 0,2…16 строк), <font:имя>…</font> (TTF/OTF с сервера), <rainbow[:скорость]>, <wave>, <shake>,
  <obf>/&k, anim typewriter (18·speed знаков/с, пауза 2 с), video {src, width в блоках, position top/bottom/back, loop} — как Holo 1.8.9.
- Ресурсы (шрифты, картинки строк, видео .mjv) — по sha в style.assets {"вид/имя": sha}: сервер (server26 assets.rs) кладёт их сам
  по font, bg.image, video.src и тегам <img:>/<font:> в lines/pages; клиент берёт из <игра>/mc189/assets/<sha> или качает частями:
  honoka:assetc [1, 64, sha, i32 смещение] → honoka:asset [2, 64, sha, i32 смещение, i32 всего, байты ≤ 192 КиБ].
- Шрифт — атлас 1.8.9 (Monocraft, mc189_font, 36 точек на строку, как у окон), тень +0,08 строки цветом/4 (shadow, по умолчанию да).
- Строка — 0,25·size блока; bg.padding — в строках (0…4, по умолчанию 0,25; больше 4 — старый вид, в точках по 40 на строку),
  bg.alpha (0,25), bg.color, bg.image (растягивается на фон, непрозрачна, если не задан alpha/image_alpha), bg.border, bg.border_color,
  opacity, align, color, line_spacing.
- anchor bottom (по умолчанию) — низ текста в точке, фон на padding ниже; center — середина.
- billboard full (по умолчанию) — к камере целиком, y — по горизонтали, fixed — yaw/pitch. Обратная сторона fixed видна зеркально.
- anim (объект или массив): bob, spin, sway, pulse, fade, flicker (speed, amount). Дальше 160 блоков не видна.
- see_through — видна сквозь стены.

honoka:skin содержит длину имени u16 BE, ASCII имя игрока или npc с цифрами, один байт slim 0/1 и квадратный PNG со стороной 64, 128, 192 или 256. До 256 скинов за подключение. При закрытии подключения кэш сбрасывается. Лимит очереди декодирования 32, большие группы отправлять порциями.

## Холст (style.board) — голограммы модуля holograms

Если в style есть объект board, панель — холст 1.8.9 (modules189/holograms, docs/HOLO2.md); opacity и lines панели
не применяются (модуль шлёт opacity 0). Рисунки слоёв приходят в том же images, что bg.image: ключ — src слоя
(сервер собирает их из board.pages[*][*].src у слоёв paint/image). Значения по умолчанию — как Board/Layer 1.8.9:
холст w 300, h 160, ppb 100 (точек на блок), anchor center, look fixed, back read, range 64, pageTime 5, alpha 1;
слой x 0, y 0, w 100, h 40, alpha 1.

- Рисуются все слои 1.8.9 — text (разметка, TTF, тень, обводка, перенос), shape (фигуры, заливки, рамка, свечение), image, paint,
  video — и их анимации (bob, sway, spin, pulse, fade, blink, hue, slide, marquee, type): тот же Render модуля holograms (mods/holo).
- Страницы (до 12) сменяются по pageTime с затуханием на стыке (Render.board: fade, slide — со сдвигом).
- Без clip слои за краем холста видны (картинка расширяется, как в 1.8.9), с clip — обрезаются. Больше 1024 пикселей —
  картинка уменьшается, размер в мире прежний (w/ppb × h/ppb блоков).
- В мире: look fixed — неподвижно по yaw/pitch/roll; y — к игроку по горизонтали; full — к игроку целиком. back: read —
  сзади читается, mirror — насквозь, none — не видно. move: bob, spin, sway, pulse (moveSpeed, moveAmount). Дальше range
  не видна, за последние 20 % тает.
- through — видна сквозь стены; pageFx fade (по умолчанию), slide, none. Слои без pixel — сглаживание при увеличении, вдали — мип-уровни.

## Как рисуются (обе: простые и холсты)

В мире, как Holo.render / World.draw 1.8.9 в конце renderEntities: правка panelsWorld (Agent) вызывает Panels.world в конце
LevelRenderer.submitEntities. Рисунок — код 1.8.9 (mods/holo InWorld: Simple = Holo.draw, Render = холст модуля holograms) тем же
GL поверх kit: glBegin…glEnd копятся частями (kit.GL11.beginCapture), Panels.submit подаёт их через submitCustomGeometry в позе
панели; части подряд с одной картинкой — одной подачей, смена картинки — следующий порядок (order 100…), чтобы фон, тень и буква
шли в своём порядке (без сортировки при выгрузке). Картинки kit (атлас, TTF, слои, кадры видео) — под именами honoka:holo/<n>,
живые: кадр видео подменяется на месте. Свой конвейер (honoka:pipeline/holo): шейдер position_tex_color ванили — без тумана
(в 1.8.9 GL_FOG выключен), отбрасывает только alpha 0 (в 1.8.9 glAlphaFunc 0,004), без отсечения граней (GL_CULL_FACE выключен),
проверка глубины со сдвигом к камере (как glPolygonOffset). Проходы как Holo/World 1.8.9 (GL11.passes): сначала цвет всех частей
БЕЗ записи глубины (honoka:pipeline/holo, glDepthMask false) — слои в одной плоскости (фон, тень, буква, рисунок поверх фона) не
«дерутся»; потом невидимый проход глубины (honoka:pipeline/holo_depth, цвет не пишется) — части холста с alpha вершин ≥ 0,3, простой —
≥ 0,05, чтобы облака и вода не просвечивали. through/see_through — без глубины. Картинки с GL_GENERATE_MIPMAP — с мип-уровнями
(среднее 2×2, до MAX_LEVEL 4, пока меньшая сторона ≥ 1: видеокарта 26.4.1 делит стороны без «не меньше 1»), уменьшение
LINEAR_MIPMAP_LINEAR. Не собрался свой тип — текстовый ванили, без прохода глубины (в журнал).
Дальние подаются раньше ближних. Рука рисуется позже поверх очищенной глубины — голограммы её не закрывают.
Поза (PanelData.boardPose/simplePose) сверяется в PanelCheck с GL-вызовами 1.8.9, рисунок — в HoloTextCheck (снимки port26-ext/holo-shots, holo-shots2).
- При F1 голограммы видны (как в 1.8.9), HUD canvas — нет; очередь скинов и панелей разбирается всегда.
- Видео: кадры раскодирует свой поток (Media.Video, как Clips 1.8.9), игре — только загрузить готовые точки.
- Отличие от 1.8.9: в проходе глубины отбрасываются только точки с alpha 0 (у ванильного шейдера нет порога 0,3 — порог по вершинам);
  правка /holo edit видна в мире после сохранения на сервере.
- 20 дек: «кейс» над сундуками рвался и мерцал — запись глубины в проходе цвета (слои l3/l4 в одной плоскости «дрались»), а рисунки 30×13
  с 5 мип-уровнями роняли запись картинки (уровень 1×0). Проверка — HoloTextCheck п. 9, снимки port26-ext/holo-shots2.

## Журнал

Загрузчик пишет `honoka-loader.log` в папку игры (лаунчер делает её текущей; `-Dhoka26.log=` — другой путь), прошлый
запуск — `honoka-loader.prev.log`. Там: старт агента, каждая применённая правка (класс, метод, число вставок), выключенные
правки с полным стеком, при выходе — правки, класс которых так и не загрузился; пакеты каналов пришёл/ушёл (первые 40 на
канал, дальше каждый сотый), ошибки разбора с началом пакета и стеком, панели, скины, картинки canvas, HUD.
Лаунчер Cadance26 пишет stdout/stderr игры в `<папка игры>/logs/cadance26-game.log` (прошлый — `.prev.log`).

## HUD canvas (honoka:canvas op 6, hud.json)

Как HudLayer 1.8.9: координаты в точках интерфейса от якоря anchor (top_left, top, top_right, left, center, right,
bottom_left, bottom — по умолчанию, bottom_right). x, y, w, h, x2, y2, value, max, alpha — число или выражение
(`"-90+20*{slot}"`; переменные health, max_health, armor, air, food, level, xp, slot, survival, screen_w, screen_h, i);
repeat 1…64 (номер — {i}), show_if, {переменные} в text. Типы rect, pixels, bar, line, image, text. hide — части HUD игры:
hotbar (фон и выделение; предметы остаются), crosshair, health, armor, food, air, xp; без hide — health и xp.

## Итог приёмки (W4, 20 дек)
Сделано и проверено PanelCheck/HoloTextCheck/Check: простые панели со всей разметкой 1.8.9 (<img>, <font> TTF, rainbow, wave, shake,
obf, typewriter, video), холсты (слои text, shape, image, paint, video), докачка ресурсов, мип-уровни, свой конвейер без тумана,
скины honoka:skin, HUD canvas, окна администрирования. Не как в 1.8.9 — docs/PORT26-ACCEPT.md (п. 103: правка /holo edit видна после сохранения).
