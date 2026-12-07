# Картинки для лаунчера Cadance: слоты и промты для GPT

Рамки, кнопки, углы, текст и кнопку «Играть» рисует код (CSS) — их у GPT просить НЕ нужно.
От GPT нужны только картинки ниже. Готовый файл кладётся в `launcher-tauri/ui/img/` под указанным именем —
и сразу встаёт на своё место (пока файла нет, на его месте пунктир с именем или значок-заглушка).

| Файл | Размер | Фон | Где |
|---|---|---|---|
| `bg.png` | 1920×1080 | непрозрачный | фон на всё окно (панели поверх полупрозрачные) |
| `character.png` | 800×1200 | прозрачный | персонаж в центре |
| `ship.png` | 800×500 | прозрачный | корабль справа сверху |
| `logo.png` | 256×256 | прозрачный | логотип слева от «Cadance» |
| `ic_home.png`, `ic_profile.png`, `ic_settings.png` | 128×128 | прозрачный | значки навигации |
| `news/<имя>.png` | 900×600 | непрозрачный | картинка карточки новости |

Новости: в `ui/news.json` список `[{"title": "Заголовок", "image": "news/имя.png"}]`. Пустой список — «Пока новостей нет».
Писать туда только настоящие новости сервера.

## Как давать промты
1. К КАЖДОМУ запросу прикладывай `reference.png` (макет) — и говори, что это ориентир по стилю.
2. Один запрос — одна картинка. Промт копируй целиком, вместе с общим блоком стиля.
3. Если GPT не умеет прозрачный фон — проси «ровный фон цвета #FF00FF без теней и градиента», я вырежу сам.
4. Если размер получился другой — не страшно, главное пропорции; подгоню сам.

## Общий блок стиля (вставляется в начало каждого промта)
```
Style: Minecraft-like voxel / pixel art, clean and readable, like a polished indie game key art.
Palette: deep royal blue space (#0A2AB8 – #0C34D2), dark navy (#070D2C), white and light-grey hull panels,
bright blue accents (#3A80FF), cyan highlights (#8ADEFF). Crisp hard pixel edges, blocky cubes, flat shading with
2-3 tones per surface, soft simple lighting from the upper left. NO text, NO letters, NO logos, NO UI, NO frames,
NO borders, NO watermark, NO glow bloom, NO photo-realism, NO blur. Match the attached reference image style.
```

## 1. bg.png — космос (1920×1280, без прозрачности)
```
[общий блок стиля]
Image: wide background, 3:2, 1920x1280. A deep royal blue pixel-art outer space with a soft stepped (pixelated)
lighter-blue diagonal band of the galaxy from the upper right to the left, sparse small square white stars of
2-3 sizes. In the bottom-left corner a large blocky voxel Earth-like planet (blue oceans, green and sand-colored
blocky continents, white blocky clouds) — only about a quarter of the planet is visible, cut by the left and
bottom edges. The whole center and the right side of the image must stay EMPTY (only space and stars), because a
character and a button will be placed there. No characters, no ships, no text.
```

## 2. character.png — персонаж (800×1200, прозрачный фон)
```
[общий блок стиля]
Image: a single character, 2:3, 800x1200, TRANSPARENT background. A Minecraft-style blocky astronaut standing
straight, full body, front view with a slight 3D volume (you can see a little of the top and side of the cubes),
arms slightly away from the body. White space suit with royal blue stripes on shoulders, forearms, knees and belt,
dark grey gloves and boots, a small blue ringed-planet emblem on the chest. Square helmet with an open visor,
blocky face with dark brown hair and simple square eyes. The character fills about 90% of the image height and is
centered. No ground, no shadow on the ground, no background, no stars.
```

## 3. ship.png — корабль (800×500, прозрачный фон)
```
[общий блок стиля]
Image: a single object, 8:5, 800x500, TRANSPARENT background. A small blocky voxel spaceship (space shuttle-like
fighter) seen in three-quarter view from above, nose pointing to the lower left. White and light-grey hull made
of cubes, royal blue stripes and wing tips, dark blue glass cockpit, dark grey engine block at the back.
No flames, no trails, no stars, no background, no shadow.
```

## 4. logo.png — логотип (256×256, прозрачный фон)
```
[общий блок стиля]
Image: an icon, 1:1, 256x256, TRANSPARENT background. A small voxel cube-planet (a cube Earth: blue water blocks,
green land blocks) tilted in isometric view, with one thin white pixel-art orbit ring around it (the ring passes
behind the cube and in front of it). Simple, bold, readable at 44x44 pixels. No text, no letters, no background.
```

## 5. Значки навигации (128×128, прозрачный фон) — три отдельных запроса
Общее для всех трёх:
```
[общий блок стиля]
Image: a UI icon, 1:1, 128x128, TRANSPARENT background. Pure WHITE flat pixel-art glyph (single color #FFFFFF,
no shading, no outline, no frame, no button, no background), drawn on a coarse 16x16 pixel grid with hard square
pixels, centered, filling about 75% of the canvas.
```
- `ic_home.png`: `Glyph: a simple house — triangular roof and a square body with a door opening.`
- `ic_profile.png`: `Glyph: a user silhouette — a round-square head and shoulders (bust).`
- `ic_settings.png`: `Glyph: a gear (cog wheel) with 8 square teeth and a square hole in the center.`

## 6. Картинка новости (900×600, без прозрачности) — по одной на новость
```
[общий блок стиля]
Image: an illustration for a news card, 3:2, 900x600, no transparency, the picture fills the whole frame.
Scene: <ОПИСАНИЕ НОВОСТИ ПО-АНГЛИЙСКИ, например: a white-and-blue voxel spaceship flying over a blocky planet
horizon in deep blue space>. Keep the main subject in the center, leave no empty borders. No text.
```

## Что присылать мне
Просто файлы картинок (можно с любыми именами — скажи, что есть что). Я проверю размер и прозрачность, подгоню,
положу в `ui/img/`, соберу лаунчер и пришлю снимок окна.
