// Окно лаунчера Cadance. Вся работа — в командах Rust (src/main.rs): state, save, play, progress, pick_skin,
// clear_skin, set_slim, skin_png, open, win. Без Tauri (файл открыт в браузере) — заглушка для вёрстки.
const T = window.__TAURI__;
const mockState = { nick: "Player", server: "127.0.0.1:25565", ram_mb: 4096, java: 25, gc: "zgc", jfr: false, vrd: 16, renderer: false, has_key: true, nick_ok: true, min_pass: 4, skin: null, cape: null, slim: false };
const invoke = T ? T.core.invoke : async (c) => (c === "state" ? mockState : c === "progress" ? { busy: false, status: "", done: 0, total: 0, log: [] } : null);
const $ = (s) => document.querySelector(s);
const $$ = (s) => [...document.querySelectorAll(s)];
let st = {};
let busy = false;

// ---- значки точками (пока нет своих картинок) ----
const IC = {
  "ic_home.png": [".....#.....", "....###....", "...#####...", "..#######..", ".#########.", "###########", "..#######..", "..###.###..", "..###.###..", "..###.###..", "..........."],
  "ic_profile.png": ["....###....", "...#####...", "...#####...", "...#####...", "....###....", "...........", "..#######..", ".#########.", ".#########.", ".#########.", "..........."],
  "ic_settings.png": ["....###....", ".##.###.##.", ".#########.", "..#######..", "####...####", "####...####", "####...####", "..#######..", ".#########.", ".##.###.##.", "....###...."],
  "logo.png": [".........ww", "...bbbb.ww.", "..bggbbbw..", ".bgggbbwbb.", ".bggbbwbbb.", ".bbbbwbggb.", ".bbbwbbggb.", ".bbwbbbbgb.", "..wbbbbbb..", ".ww.bbbb...", "ww........."],
  min: [".......", ".......", ".......", ".......", ".......", ".......", "#######"],
  close: ["#.....#", ".#...#.", "..#.#..", "...#...", "..#.#..", ".#...#.", "#.....#"],
  play: ["#.....", "##....", "###...", "####..", "#####.", "######", "#####.", "####..", "###...", "##....", "#....."],
};
// Надписи на кнопках рисуются по сетке 5×7, в пиксельном стиле Minecraft.
const MC = {
  "И": ["#...#", "#...#", "#..##", "#.#.#", "##..#", "#...#", "#...#"],
  "Г": ["#####", "#....", "#....", "#....", "#....", "#....", "#...."],
  "Р": ["####.", "#...#", "#...#", "####.", "#....", "#....", "#...."],
  "А": [".###.", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"],
  "Т": ["#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."],
  "Ь": ["#....", "#....", "#....", "####.", "#...#", "#...#", "####."],
  "В": ["####.", "#...#", "#...#", "####.", "#...#", "#...#", "####."],
  "О": [".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."],
  "Й": ["..#..", ".....", "#...#", "#..##", "#.#.#", "##..#", "#...#"],
  "З": [".###.", "#...#", "....#", "..##.", "....#", "#...#", ".###."],
  "Е": ["#####", "#....", "#....", "####.", "#....", "#....", "#####"],
  "С": [".####", "#....", "#....", "#....", "#....", "#....", ".####"],
  "Я": [".####", "#...#", "#...#", ".####", "..#.#", ".#..#", "#...#"],
};
/** Слово буквами MC, жирное как в игре (§l: буква рисуется дважды со сдвигом на точку); тень — на точку вправо-вниз. */
const BOLD = 2; // толщина штриха в точках (в игре жирный = 2)
function mcWord(word, px, color, shadow) {
  let r = "", x0 = 0;
  const dot = (x, y, col) => (r += `<rect x="${x * px}" y="${y * px}" width="${px}" height="${px}" fill="${col}"/>`);
  for (const ch of word) {
    const g = MC[ch];
    for (const [sh, col] of [[1, shadow], [0, color]])
      g.forEach((row, y) => [...row].forEach((c, x) => { if (c === "#") for (let k = 0; k < BOLD; k++) dot(x0 + x + k + sh, y + sh, col); }));
    x0 += 5 + BOLD;
  }
  // размер — ровно по буквам (без тени и хвостового зазора), тень рисуется за краем: так слово центрируется точно
  return `<svg width="${(x0 - 1) * px}" height="${7 * px}" overflow="visible" shape-rendering="crispEdges">${r}</svg>`;
}
const PLAY_LABEL = () => mcWord("ИГРАТЬ", 5, "#081442", "rgba(8, 20, 66, .25)");
const COL = { "#": "currentColor", b: "#3478ff", g: "#58c860", w: "#ecf4ff" };
function pix(rows, px) {
  let r = "";
  rows.forEach((row, y) => [...row].forEach((c, x) => { if (c !== ".") r += `<rect x="${x * px}" y="${y * px}" width="${px}" height="${px}" fill="${COL[c]}"/>`; }));
  return `<svg width="${rows[0].length * px}" height="${rows.length * px}" shape-rendering="crispEdges">${r}</svg>`;
}

// ---- слоты картинок: файла нет → значок-заглушка или пунктир с именем ----
function slots() {
  $$(".slot").forEach((s) => {
    const img = s.querySelector("img");
    img.onerror = () => {
      s.classList.add("empty");
      const f = s.dataset.file;
      if (IC[f]) {
        s.classList.add("fallback");
        s.insertAdjacentHTML("beforeend", pix(IC[f], 4));
      }
    };
    img.src = img.dataset.src;
  });
}

// 3D-модели: на главной (смотрит на курсор) и витрина в профиле (вращается). Скин и плащ игрока, если выбраны;
// без своего скина — космонавт по умолчанию.
let heroes = [];
function png(cmd) {
  return new Promise(async (done) => {
    const bytes = await invoke(cmd);
    if (!bytes) return done(null);
    const im = new Image();
    im.onload = () => done(im);
    im.onerror = () => done(null);
    im.src = URL.createObjectURL(new Blob([new Uint8Array(bytes)], { type: "image/png" }));
  });
}
async function heroSkin() {
  let skin = st.skin ? await png("skin_png") : null;
  if (skin && !(skin.width === 64 && (skin.height === 64 || skin.height === 32))) skin = null;
  const cape = st.cape ? await png("cape_png") : null;
  for (const h of heroes) {
    h.setSkin(skin, st.slim);
    h.setCape(cape);
  }
}

// ---- страницы ----
function page(name) {
  $$(".page").forEach((p) => p.classList.toggle("on", p.id === name));
  $$(".navb").forEach((b) => b.classList.toggle("on", b.dataset.page === name));
}

// ---- состояние ↔ поля ----
function fill() {
  $("#acc_nick").textContent = st.nick;
  $("#f_ram").value = st.ram_mb;
  updateRam();
  $$('input[name="java"]').forEach((r) => (r.checked = +r.value === (st.java === 8 ? 8 : 25)));
  $$('input[name="gc"]').forEach((r) => (r.checked = r.value === st.gc));
  marks();
}
function updateRam() {
  const ram = $("#f_ram");
  const progress = (ram.value - ram.min) / (ram.max - ram.min);
  ram.style.setProperty("--ram-progress", `${progress * 100}%`);
  $("#o_ram").value = ram.value + " МБ";
}
function marks() {
  const own = (el, v, none) => {
    el.textContent = v || none;
    el.title = v || "";
    el.classList.toggle("own", !!v);
  };
  own($("#skin_cur"), st.skin, "Стандартный");
  own($("#cape_cur"), st.cape, "Не выбран");
  $("#skin_clear").hidden = !st.skin;
  $("#cape_clear").hidden = !st.cape;
  $("#slim_row").hidden = !st.skin;
  $("#f_slim").checked = st.slim;
  $("#gc_settings").hidden = st.java === 8;
}

// ---- вход: отдельный экран, пока нет сохранённого аккаунта ----
const logged = () => !!(st.has_key && st.nick_ok);
function showAuth(on) {
  document.body.classList.toggle("auth", on);
  if (on) {
    $("#a_nick").value = st.nick || "";
    $("#a_pass").value = "";
    $("#a_msg").textContent = "";
    setTimeout(() => (st.nick ? $("#a_pass") : $("#a_nick")).focus(), 50);
  }
}

function showRegistration(on) {
  const form = $("#registerform");
  $("#authform").hidden = on;
  form.hidden = !on;
  if (on) {
    $("#r_pass").minLength = st.min_pass ?? mockState.min_pass;
    $("#r_nick").focus();
    return;
  }
  form.reset();
  $("#r_msg").textContent = "";
  $("#r_repeat").removeAttribute("aria-invalid");
  $("#a_register").focus();
}

function previewRegistration(e) {
  e.preventDefault();
  const repeat = $("#r_repeat");
  if ($("#r_pass").value !== repeat.value) {
    $("#r_msg").textContent = "Пароли не совпадают.";
    repeat.setAttribute("aria-invalid", "true");
    repeat.focus();
    return;
  }
  $("#r_msg").textContent = "Создание аккаунта пока недоступно в лаунчере.";
}

async function doLogin(e) {
  e.preventDefault();
  const nick = $("#a_nick").value.trim(), pass = $("#a_pass").value;
  try {
    await invoke("login", { nick, pass });
  } catch (err) {
    $("#a_msg").textContent = String(err);
    return;
  }
  st = (await invoke("state")) || st;
  fill();
  heroSkin();
  page("home");
  showAuth(false);
}
async function doLogout() {
  try {
    await invoke("logout");
  } catch (err) {
    const pm = $("#prof_msg");
    pm.className = "msg";
    pm.textContent = String(err);
    return;
  }
  st = (await invoke("state")) || st;
  lastStatus = "";
  status("");
  showAuth(true);
}
let lastStatus = "";
function status(text, warn, frac) {
  const s = $("#status");
  s.hidden = !text;
  s.classList.toggle("warn", !!warn);
  $("#statustext").textContent = text;
  $("#bar").style.width = frac ? `calc(${Math.min(1, frac) * 100}% - 10px)` : "0";
}

let saveT = 0;
function changed(e) {
  if (e && !e.isTrusted) return; // только действия человека, не автозаполнение
  clearTimeout(saveT);
  saveT = setTimeout(save, 250);
}
async function save() {
  clearTimeout(saveT);
  const s = {
    nick: st.nick, server: st.server, ram_mb: +$("#f_ram").value,
    java: +($('input[name="java"]:checked') || { value: 25 }).value, gc: ($('input[name="gc"]:checked') || { value: "zgc" }).value,
    jfr: st.jfr, vrd: st.vrd, renderer: st.renderer,
  };
  // пишем файл настроек, только если что-то действительно изменилось
  if (Object.keys(s).every((k) => s[k] === st[k])) return;
  await invoke("save", { s });
  const n = await invoke("state");
  if (n) st = n;
  marks();
}

// ---- запуск ----
async function play() {
  if (busy) return;
  await save();
  if (!logged()) return showAuth(true);
  try {
    await invoke("play");
  } catch (e) {
    lastStatus = String(e);
    status(lastStatus, true);
    return;
  }
  setBusy(true);
  poll();
}
function setBusy(b) {
  busy = b;
  $("#play").classList.toggle("busy", b);
  if (b) $("#playtext").textContent = "Подготовка…";
  else $("#playtext").innerHTML = PLAY_LABEL();
  $$(".sheet input, .sheet select, .sheet button:not([data-open])").forEach((e) => (e.disabled = b));
}
async function poll() {
  const p = await invoke("progress");
  if (!p) return;
  lastStatus = p.status || "";
  status(lastStatus, lastStatus.startsWith("Ошибка"), p.busy && p.total > 0 ? p.done / p.total : 0);
  const log = $("#log");
  log.textContent = p.log.join("\n");
  log.scrollTop = log.scrollHeight;
  if (p.busy) setTimeout(poll, 150);
  else {
    if (busy) setBusy(false);
    if (p.wait) setTimeout(poll, 700); // игра запущена — ждём «Вы подключены»
  }
}

async function init() {
  $$(".wbtn button").forEach((b) => {
    // значок — картинка img/w_<имя>.png; если файла нет — точками
    const im = new Image();
    im.onerror = () => (b.innerHTML = pix(IC[b.dataset.win], 2));
    im.src = "img/w_" + b.dataset.win + ".png";
    b.append(im);
    b.onclick = () => invoke("win", { a: b.dataset.win });
  });
  $("#playtext").innerHTML = PLAY_LABEL();
  const top = $("#top");
  top.onmousedown = (e) => { if (e.button === 0 && !e.target.closest("button") && e.detail === 1) invoke("win", { a: "drag" }); };
  window.addEventListener("contextmenu", (e) => { if (!e.target.closest("input, pre")) e.preventDefault(); });
  $$(".navb").forEach((b) => (b.onclick = () => page(b.dataset.page)));
  $("#play").onclick = play;
  const odyssey = $("#server-odyssey");
  odyssey.onclick = () => {
    odyssey.setAttribute("aria-pressed", "true");
    $("#odyssey-state").textContent = "Выбрано";
    page("home");
  };

  $("#a_gotext").innerHTML = mcWord("ВОЙТИ", 4, "#081442", "rgba(8, 20, 66, .25)");
  $("#r_gotext").innerHTML = mcWord("ЗАРЕГИСТРИРОВАТЬСЯ", 2, "#081442", "rgba(8, 20, 66, .25)");
  $("#authform").addEventListener("submit", doLogin);
  $("#a_register").onclick = () => showRegistration(true);
  $("#r_back").onclick = () => showRegistration(false);
  $("#registerform").addEventListener("submit", previewRegistration);
  $("#registerform").addEventListener("input", () => {
    $("#r_msg").textContent = "";
    $("#r_repeat").removeAttribute("aria-invalid");
  });
  $("#logout").onclick = doLogout;

  st = (await invoke("state")) || mockState;
  fill();
  slots();
  heroes = [createHero($("#hero3d"), { mode: "home" }), createHero($("#hero_prof"), { mode: "show" })].filter(Boolean);
  heroSkin();
  showAuth(!logged());

  $$("#f_ram, input[name=java], input[name=gc]").forEach((e) => e.addEventListener("input", changed));
  $("#f_ram").addEventListener("input", updateRam);
  $("#f_slim").onchange = async () => { await invoke("set_slim", { slim: $("#f_slim").checked }); st.slim = $("#f_slim").checked; heroSkin(); };
  for (const cape of [false, true]) {
    const id = cape ? "cape" : "skin";
    $(`#${id}_pick`).onclick = async () => {
      const pm = $("#prof_msg");
      try {
        const r = await invoke("pick_skin", { cape });
        if (!r) return;
        pm.className = "msg ok";
        pm.textContent = "Готово — увидишь в игре после входа на сервер";
      } catch (e) {
        pm.className = "msg";
        pm.textContent = String(e);
      }
      st = (await invoke("state")) || st;
      marks();
      heroSkin();
    };
    $(`#${id}_clear`).onclick = async () => { await invoke("clear_skin", { cape }); st = (await invoke("state")) || st; marks(); heroSkin(); };
  }
  $$("[data-open]").forEach((b) => (b.onclick = () => invoke("open", { what: b.dataset.open })));
}
init();
