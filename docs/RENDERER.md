# Свой рендерер по пути Angelica (MC 1.8.9, загрузчик mc189)

Решения юзера (5 дек): OptiFine в лаунчер не встраиваем (лицензия), игра работает и без него; делаем свой аналог
Angelica (https://github.com/GTNewHorizons/Angelica, LGPL-3.0). Копировать их код можно: перенесённая часть
открывается (отдельный модуль `mc189-render` под LGPL-3.0 со своими заголовками и исходниками), остальной проект — закрыт.

## Что нашли (исследование 5 дек, заметки — scratchpad/renderer/*.md)
- Рендер чанков Angelica — библиотека Celeritas (GTNewHorizons/Celeritas, ветка nh-main, Sodium-подобный), есть порт
  на Forge 1.12.2 — по устройству ближе всего к 1.8.9 (имена методов RenderGlobal совпадают один в один:
  `bfr.a(Lpk;DLbia;IZ)V` setupTerrain, `bfr.a(Ladf;DILpk;)I` renderBlockLayer, `bfr.b(IIIIII)V` markBlocksForUpdate,
  `bfr.a(J)V` updateChunks, `bfr.a()V` loadRenderers). Celeritas требует Java 17+, у нас Java 8 (Mac) — переносим код
  под Java 8, а не подключаем готовый jar.
- Mac (Intel, GT 750M) — только OpenGL 2.1. Основной путь — GL 2.1 совместимый профиль, GLSL 1.20,
  `glMultiDrawArrays(GL_QUADS)` на регион; на Windows — быстрый путь GL 4.3 (multi-draw indirect). В LWJGL 2.9.4 нет
  `glMultiDrawElementsBaseVertex`.
- Замеры (с OptiFine, RD16, RTX 3050): ~1400 вызовов отрисовки за кадр (≈ половина кадра CPU), обход видимости ≈ 20 %,
  ожидание GPU в SwapBuffers ≈ 23 %, 180 МБ/с мусора на потоке отрисовки. Замера без OptiFine ещё нет (нужен F6).
- Наши вставки, которые рендерер обязан сохранить: высокий мир (2048 по высоте, кольцо TallView, сдвиг окна
  Tall.shift без пересборки), свет космоса Light (сейчас при сборке; цель — в шейдере), модели Blockbench
  (BakedQuad по 28 int, грани по сторонам), небо и двойники Space (небо до чанков, потом очистка глубины),
  корабли/метки (вставка в конец renderEntities, читают матрицы GL), туман Edge, замеры Perf/GLCount.
- Вместе с OptiFine нельзя (оба переписывают bfr/bht/bga/bgf) — при OptiFine свой рендерер выключается.

## Этапы
- **R0 (сделан 5 дек)**: переключатель в лаунчерах («Рендерер: свой», `-Dmc189.renderer=1`, `Render.java`), при
  OptiFine — выключается сам; режим в отчёте F6 («рендерер: …»); исправлен свет космоса без OptiFine (вставка в
  ванильные `bgf` renderModel*Quads → `Light.addQuadBlock`). Нужен замер без OptiFine (F6) как точка отсчёта.
- **R1 (сделан 5 дек, ветка pc/renderer, в игре ещё не проверен)**: при Render.active вставки TallTransformer.patchRenderer
  ведут setupTerrain/renderBlockLayer/markBlocksForUpdate/updateChunks/loadRenderers/setWorld в `loader/src-mc/Mc189Render`
  (ViewFrustum игры — 1×1×1); модуль `loader/src/mc189/render` (LGPL-3.0, перенос из Celeritas, NOTICE.md): кольцо
  секций 3 осей, OcclusionCuller, ChunkBuilder (ядра−2), VBO на секцию и слой, загрузка ≤4 мс/кадр, ближние — сразу,
  пересортировка прозрачного как у игры, Tall.shift → сдвиг кольца без пересборки; renderInfos игры — заглушки видимых
  секций (существа и блоки-содержимое рисует игра). Исправлено: `-Dmc189.renderer=1` раньше не включал (Boolean.getBoolean).
  Проверка `--verify --no-optifine`: сборка байт в байт как RenderChunk игры, картинка своим конвейером =
  картинке игры (game/render-r1-test.png / render-vanilla-test.png / render-r1-shift-test.png), обход на искусственном графе.
  Нужен замер F6 у юзера (свой/игра).
- План R1 был: менеджер секций (по RenderSectionManager/OcclusionCuller Celeritas) поверх методов bfr выше; сборка в пуле
  потоков (RegionRenderCache `bff` + BlockRendererDispatcher `bgd` в свой буфер + VisGraph `bhw`); высокий мир — своё
  трёхосевое кольцо, отсечение пустых столбцов, сдвиг без пересборки; пока по одному VBO на секцию — для проверки
  правильности. Счётчик вызовов отрисовки — сам рендерер (`Perf.draws`).
- **R2 (сделан 5 дек, ветка pc/renderer, docs/RENDERER-R2.md)**: регионы 8×4×8 секций, общие VBO регионов (RegionArena:
  рост, уплотнение, ArenaSelfTest), вершины от угла региона, один glMultiDrawArrays(GL_QUADS) на регион и слой, 7 групп граней
  (отвёрнутые от камеры — пропуск), Y региона от постоянной базы (сдвиг окна — без перекладки). Verify: сцена 15 вызовов
  (12 с отбрасыванием) против 28 у игры, картинка = игре (9 пикс., 0.004 %). Нужен замер F6 у юзера.
- **R2b**: сжатые вершины 24 байта, смещение региона униформой (вместе с шейдером R3).
- **R3**: сортировка прозрачного (вода/стекло), туман и свет космоса в шейдере (солнце плавно), плавное появление чанков.
- **R4**: пакетная отрисовка существ, частиц, тайл-энтити.
- **R5**: шейдерпаки по образцу Iris (программы с откатами, униформы, буферы, тени, composite/final).
- **R6**: core-профиль и эмуляция фиксированного конвейера — только если шейдерам нужен GLSL 330+ на Mac.

## Правила
- Работа над R1+ — в ветке `pc/renderer`; в main — когда этап проверен.
- Перенесённый код Angelica/Celeritas — в отдельном каталоге/jar `mc189-render`, с их заголовками LGPL-3.0 и пометкой
  наших правок; при раздаче лаунчера — исходники этой части открыты.
- Проверка без окна (`--verify`, Pbuffer) для каждого этапа; FPS и качество — замер F6 у юзера (свой рендерер вкл/выкл).
- С 5 дек: при галочке «Рендерер: свой» лаунчеры (оба) не подключают OptiFine, даже если он установлен
  (`install.rs`/`Install.java` command). Если OptiFine всё же в игре — рендерер выключается сам (`Render.decide`).
