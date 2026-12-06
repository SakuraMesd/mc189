# Общий договор: оружие TACZ в MC189, этап «как в моде» (клиент + сервер)

Два агента работают параллельно, каждый в своей ветке. Этот файл — единственное, о чём они договорились.
Серверный агент (S) копирует его в репозиторий как docs/TACZ-CLIENT.md и коммитит.

## Что хочет владелец
1. Оружие в руке красиво, как настоящее и как в моде TACZ: и от 1-го лица (модель снизу справа, видны руки игрока), и от 3-го
   (обе руки держат автомат, как у TACZ поза «rifle»). Прицеливание на ПКМ (модель к центру, на линию прицела, FOV меньше).
2. Видимые пули (трассеры) и звуки TACZ (выстрел, перезарядка, сухой щелчок, доставание).
3. Перезарядка на R.
4. Никакого текста в action bar; справа внизу — картинка (значок оружия из TACZ) + патроны «30 / 120» + режим огня.
5. Красивый прицел (вместо ванильного креста, когда в руке оружие; при прицеливании скрыт).

## Разделение
- **S (ветка pc/tacz-fx-server, папка D:\HOKARIA-Project\mc189-a)**: server/, modules/tacz189, тест-бот;
  ассеты TACZ → `loader/res/assets/tacz189/` (ТОЛЬКО эта папка в loader/); пакет `mc189.loader.gun` — чистая Java
  без классов игры: разбор bedrock geo.json и animation.json (см. ниже, ТОЛЬКО эта папка в loader/src).
- **C (ветка pc/tacz-fx-client, папка D:\HOKARIA-Project\mc189-b)**: весь остальной loader/ (хуки, рендер, HUD, прицел,
  ввод, трассеры, приём пакетов), launcher-jar при необходимости. Пакет mc189.loader.gun использует по API ниже;
  до готовности S может временно писать свою заглушку с тем же API — при слиянии побеждает версия S.

## Ассеты (кладёт S) — `loader/res/assets/tacz189/`, без изменений содержимого, лицензия CC BY-NC-ND 4.0
Источник: github.com/MCModderAnchor/TACZ, ветка 1.20.1, `src/main/resources/assets/tacz/custom/tacz_default_gun/assets/tacz/`
(уже скачано частично в D:\HOKARIA-Project\tacz-assets-dl).
- `geo/ak47_geo.json`, `textures/gun/ak47.png` (uv), `animations/ak47.animation.json` (если в TACZ анимация лежит
  иначе — например общая rifle_default — положить то, что использует ak47_display.json), `display/ak47_display.json`
- `textures/hud/ak47.png` (HUD-картинка, если в TACZ есть `textures/gun/hud/ak47.png`; иначе slot-значок),
  `textures/gun/slot/ak47.png`
- `geo/762x39.json`, `textures/ammo/762x39.png`
- прицел: текстуры прицела TACZ (`textures/crosshair/...` из основного assets/tacz, не из пака) → `textures/crosshair/`;
  хит-маркер (`textures/crosshair/hit/...` или как в TACZ) → туда же
- звуки: `sounds/ak47/*.ogg` (shoot, shoot_3p если есть, reload_tactical, reload_empty, draw, put_away, dry_fire …) +
  `sounds.json` для 1.8.9 (формат 1.8: `{"ak47.shoot":{"category":"player","sounds":["tacz189:ak47/ak47_shoot"]}}`)
- `ATTRIBUTION.txt` (что, откуда, авторы, лицензия, «без изменений»)
Имена звуков (ResourceLocation в домене tacz189): `tacz189:ak47.shoot`, `tacz189:ak47.reload_tactical`,
`tacz189:ak47.reload_empty`, `tacz189:ak47.draw`, `tacz189:ak47.dry`, `tacz189:hit`, `tacz189:headshot` (последние два —
если в TACZ есть звук хит-маркера, иначе не надо).
**C** обязан сделать, чтобы домен `tacz189` из jar загрузчика грузился игрой как ресурсы (текстуры + sounds.json):
ванильный DefaultResourcePack знает только minecraft/realms.

## Пакет `mc189.loader.gun` (пишет S, чистая Java 8 + gson из loader/lib, без классов игры, с самопроверкой в main или
в Verify-строке)
```java
package mc189.loader.gun;
public final class Geo {            // bedrock geo.json (format 1.12.0 / 1.16), как TACZ
  public static Geo load(java.io.Reader r);
  public final int texW, texH;
  public final java.util.List<Bone> bones;          // в порядке файла
  public Bone bone(String name);                      // или null
  public static final class Bone {
    public final String name; public final Bone parent;   // parent может быть null
    public final float[] pivot, rotation;               // как в файле (градусы, bedrock-оси)
    public final java.util.List<Cube> cubes;
    public final java.util.Map<String,float[]> locators;  // locator-ы кости (если есть)
  }
  public static final class Cube {
    public final float[] origin, size, pivot, rotation; public final float inflate; public final boolean mirror;
    // UV для 6 граней: faceUv[face] = {u0,v0,u1,v1} в пикселях текстуры или null; порядок граней north,east,south,west,up,down
    public final float[][] faceUv;
  }
}
public final class Anim {            // bedrock animation.json
  public static java.util.Map<String,Anim> load(java.io.Reader r);   // ключ — имя анимации, как в файле
  public final String name; public final float length; public final String loop; // "true"/"false"/"hold_on_last_frame"
  /** Значение на время t (сек): сдвиги/повороты/масштабы костей, которые анимирует эта анимация.
   *  out.get(bone) = float[9] {rx,ry,rz, px,py,pz, sx,sy,sz} (градусы, пиксели, множители) — ДОБАВЛЯЕТСЯ к тому, что уже в out
   *  (масштаб — умножается). Интерполяция linear и catmullrom (lerp_mode), pre/post кадры, выражения-числа. */
  public void sample(float t, java.util.Map<String,float[]> out);
  public final java.util.List<float[]> soundTimes; public final java.util.List<String> soundNames; // sound_effects (если есть)
}
```
Анимации, нужные C (имена как в TACZ, взять из файла): static_idle/idle, shoot, reload_tactical, reload_empty, draw,
put_away, inspect (если есть), run/walk (если есть). C сам решает, какие использовать.

## Протокол
Клиент → сервер, канал `MC189|Gun`, 1 байт действия (уже есть в модуле): 0 отпущена ЛКМ, 1 нажата ЛКМ (огонь),
2 перезарядка (R), 3 режим огня, 4 прицел вкл, 5 прицел выкл. **Новое: 6 — HELLO** (клиент с поддержкой; шлёт при входе
и после смены мира/перезахода, можно повторять). C: с оружием в руке ЛКМ стреляет (ваниль: удар/ломание блока — подавить),
ПКМ — прицел (зажатие, use-пакет 0x08 НЕ слать), R — перезарядка, B (или V) — режим огня. Q — обычный выброс.
S: игроку, приславшему HELLO, — не писать action bar, не стрелять по 0x08 (use_item RIGHT с оружием → вернуть true и
ничего), Q — обычный выброс (не перезарядка); старым клиентам — всё как сейчас (ПКМ, Q, action bar, ванильные звуки).

Сервер → клиент, канал `MC189|GunFx` (0x3F), первый байт — тип, числа big-endian как в протоколе MC:
- **1 SHOT**: i32 eid стрелка, u8 оружие (0 = ak47). Всем в радиусе 128 (и стрелку). C: вспышка, отдача/анимация shoot
  (своя — камера дёргается вверх), у чужих — анимация в 3-м лице.
- **2 BULLET**: i32 eid стрелка, i32 id пули, f64 x0,y0,z0, f64 x1,y1,z1, u8 флаги (бит0 — пуля кончилась на этом
  отрезке, бит1 — попала в игрока, бит2 — в блок). Каждый тик на каждую живую пулю (отрезок пути за тик), первый отрезок —
  сразу при выстреле. Всем в радиусе 128 от отрезка. C: трассер (яркая полоска ~2–3 блока, летит вдоль отрезков с
  интерполяцией по partialTicks; у своих первый отрезок визуально начинать от дула на экране).
- **3 STATE** (только владельцу оружия, при любом изменении и при взятии оружия в руку): u8 режим (0 auto, 1 semi),
  u8 перезарядка (0 нет, 1 тактическая, 2 пустая), i32 мс до конца перезарядки, u8 прицел. C: HUD, анимация reload.
- **4 HIT** (стрелку): u8 голова (0/1), u8 убил (0/1). C: хит-маркер + звук tacz189:hit/headshot (если есть).
- **5 DRY** (стрелку): нет патронов — C может показать мигание HUD (звук шлёт сервер).
Магазин клиент берёт из damage предмета 5200 в руке, всего патронов — сумма 5201 в инвентаре (в творческом «∞»).
Звуки шлёт СЕРВЕР обычным 0x29 (named sound), всем в радиусе: клиентам с HELLO — `tacz189:ak47.*`, старым — ванильные
(как сейчас). Клиент сам звуки оружия не играет (кроме хит-маркера).

## Как сделано у S (уточнения к договору, 6 дек)
- **Координаты BULLET — клиентские**, как во всех пакетах игроку: y уже за вычетом сдвига высокого мира
  (клиентский y = мировой − база окна, см. MC189|Shift). x, z — как есть.
- Перезарядка R при пустом запасе патронов (выживание) — сервер шлёт **DRY** (вместо прежней строки «Нет патронов»).
- **HIT.убил** — оценка сервера (здоровье цели минус урон этого тика), урон ядро применяет на следующем пакете цели.
- Звуки (`loader/res/assets/tacz189/sounds.json`, все `tacz189:`): `ak47.shoot` (стерео, только самому стрелку),
  `ak47.shoot_3p` (моно, остальным с HELLO; громкость 6 → слышно ~96 блоков), `ak47.draw`, `ak47.put_away`, `ak47.dry`,
  `ak47.fire_select` (смена режима), `ak47.reload_tactical` / `ak47.reload_empty` — это ПЕРВЫЕ звуки перезарядки:
  сервер играет всю последовательность по времени анимации (`ak47.reload_magout` 0.35 с, `ak47.reload_mvt` 0.9,
  `ak47.reload_magin` 1.4, `ak47.reload_mvt2` 1.5, `ak47.reload_shoulder` 2.05; пустая — `ak47.reload_empty_maghit`
  0.4, `_magout` 0.5, `_magbump` 0.85, `_magin` 1.15, `_mag_drop` 1.3, `_chamber` 1.75, `_mvt` 2.05, `_shoulder` 2.65).
  Для клиента (хит-маркер): `tacz189:hit`, `tacz189:headshot`, `tacz189:kill`. Все .ogg — Vorbis 44.1/48/22 кГц,
  моно, кроме ak47_shoot и ak47_draw (стерео — у OpenAL без затухания по расстоянию, поэтому они только владельцу).
- Анимации: `animations/ak47.animation.json` (static_idle, static_auto/semi, draw, put_away, switch_auto/semi,
  reload_tactical, reload_empty (+ _xmag), inspect (+ _empty, _xmag), shoot) и `animations/rifle_default.animation.json`
  (idle, run_start/run/run_hold/run_end, walk_*, draw, put_away, ADS_up/ADS_down, melee_*, slide*) — ak47_display.json
  ссылается на неё через `"use_default_animation": "rifle"`: чего нет в ak47, берётся отсюда.
- Прицелы: `textures/crosshair/normal/*.png` (все варианты TACZ: dot_1, cross_1..6, circle_1..3, square_1..6, line_1..3,
  trident_1..2, empty), хит-маркер `textures/crosshair/hit/hit_marker.png`.
- Самопроверка пакета gun: `javac --release 8 -cp loader/lib/gson-2.2.4.jar -d <out> loader/src/mc189/loader/gun/*.java`,
  `java -cp <out>;loader/lib/gson-2.2.4.jar mc189.loader.gun.GunSelfTest loader/res/assets/tacz189`.
- API модулей поднят до **ABI 3** (send_plugin, play_sound_to, client_y_base): при выкладке пересобираются все модули.
