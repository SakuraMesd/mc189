# Прототип «одно окно»: 1.8.9 → настоящая 1.21.11 в одном процессе

Ветка `pc/one-window`. Игрокам не выкладывается, обычный Cadance не трогает (своя папка `MC189-OneWindow`).
Сборка: `dual\build.ps1` → `dist\Cadance-OneWindow.jar` (Windows и Mac, Java 25 скачивает сам).

- **F9** — переход 1.8.9 → 1.21.11 и назад. «Выйти из игры» в меню 1.21.11 тоже ведёт назад. Крестик закрывает всё.
- Окно одно и держит его GLFW (LWJGL 3, `dual/lw3/HostImpl`). 1.8.9 рисует по-прежнему через LWJGL 2: подменены только
  Display, Mouse и Keyboard (`dual/lw2`), контекст подхватывает `GLContext.useContext`.
- У окна два контекста OpenGL: старый (1.8.9) и 3.3 core (1.21.11) — от невидимого окна-помощника. Windows — `wglMakeCurrent`,
  Mac — `NSOpenGLContext setView:` (на Mac не проверено).
- Цикл 1.21.11 вызывается изнутри `Display.update` 1.8.9, в том же главном потоке. `Minecraft.destroy` 1.21.11 перехвачен:
  вместо выхода она засыпает, следующий переход продолжает тот же экземпляр.
- Имена классов 1.21.11 вписаны руками: `gfj` Minecraft (`j` run, `r` destroy, `u` stop, `aZ` running, `ap` звук), `w`, `amv`.
- Память: старт 512 МБ, ZGC держится около 2 ГБ (`SoftMaxHeapSize`), потолок из лаунчера (4 ГБ).
- Проверка без игры: `mc189.dual.Check` (скрытое окно), `java -jar dist/Cadance-OneWindow.jar --prepare-only --verify`.

Не сделано: вход 1.21.11 на наш сервер, моды под неё, кнопка вместо F9.
