# mc189-render — открытая часть рендерера MC189 (LGPL-3.0)

Пакет `mc189.render` — отдельный модуль под GNU LGPL версии 3 (тексты: `LICENSE-LGPL-3.0.txt`, `LICENSE-GPL-3.0.txt`).
Остальной MC189 (в том числе связь с игрой `loader/src-mc/Mc189Render.java`, `Mc189Mesher.java`) только *использует*
этот модуль через его API (`Backend`, `RenderSectionManager`) и под LGPL не подпадает. Исходники модуля лежат в
`loader/src/mc189/render/` и копируются в `mc189-loader.jar` рядом с классами (`mc189/render/*.java`), модуль можно
заменить своей сборкой (классы `mc189/render/*.class` в jar загрузчика).

## Откуда код
Celeritas — https://github.com/GTNewHorizons/Celeritas (ветка `nh-main`, модуль `common`, LGPL-3.0; форк
Embeddium/Sodium: JellySquid, embeddedt, участники Celeritas/GTNH). Используется Angelica (GTNewHorizons/Angelica,
LGPL-3.0). В исходных файлах Celeritas нет заголовков лицензии — в каждом перенесённом файле добавлен заголовок с
происхождением, лицензией и строкой «изменено для MC189 1.8.9: …».

| Файл | Происхождение | Что изменено |
|---|---|---|
| `GraphDirection.java` | перенос: `render/chunk/occlusion/GraphDirection` | порядок = EnumFacing 1.8.9, смещения по осям |
| `GraphDirectionSet.java` | перенос: `render/chunk/occlusion/GraphDirectionSet` | только нужные операции |
| `VisibilityEncoding.java` | перенос: `render/chunk/occlusion/VisibilityEncoding` (почти дословно) | Java 8 |
| `OcclusionCuller.java` | перенос: `render/chunk/occlusion/OcclusionCuller` | кольцо секций вместо SectionLattice/регионов, без растрового отсечения и апертуры, фильтр пустых столбцов |
| `ChunkBuilder.java` | перенос: `render/chunk/compile/executor/ChunkBuilder` | число потоков ядра−2, простая очередь, буферы у задачи |
| `RenderSectionManager.java` | по мотивам: `render/chunk/RenderSectionManager`, `DefaultChunkRenderer` | этап R1: кольцо 3 осей, сдвиг окна, VBO на секцию, фиксированный конвейер |
| `RenderSection.java` | по мотивам: `render/chunk/RenderSection` | поля для кольца и версий сборки |
| `BuildResult.java` | по мотивам: `ChunkBuildOutput` / `ChunkSortOutput` | буферы WorldRenderer игры |
| `Backend.java`, `CullerSelfTest.java` | своё (MC189), под LGPL как часть модуля | — |

Изменения сделаны в декабре 2026 для MC189 (Minecraft 1.8.9, свой загрузчик, Java 8).
