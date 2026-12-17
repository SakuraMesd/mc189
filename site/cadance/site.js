const $ = (id) => document.getElementById(id);

// система игрока: какую инструкцию показать и какой файл качать
const ua = navigator.userAgent, touchMac = /Macintosh/.test(ua) && navigator.maxTouchPoints > 1;
const guess = /Android|iPhone|iPad|Mobile/.test(ua) || touchMac ? "phone" : /Macintosh/.test(ua) ? "mac" : /Linux|X11/.test(ua) ? "linux" : "win";
function show(os) {
  for (const id of ["win", "mac", "linux", "phone"]) $(id).hidden = id !== os;
  for (const b of document.querySelectorAll("[data-os]")) b.hidden = b.dataset.os === os;
}
show(guess);
for (const b of document.querySelectorAll("[data-os]")) b.onclick = () => show(b.dataset.os);

// большая кнопка: качает файл и показывает, что делать дальше; на телефоне — только подсказка
for (const a of document.querySelectorAll("[data-get]")) a.onclick = () => {
  show(guess);
  const file = { win: "Cadance.exe", mac: "Cadance.jar", linux: "Cadance.jar" }[guess];
  if (file) setTimeout(() => { location.href = file; }, 600);
};

// размер берём у самого файла: он меняется с каждым выпуском
for (const p of document.querySelectorAll("[data-size]")) {
  fetch(p.dataset.size, { method: "HEAD" }).then((r) => {
    const n = +r.headers.get("content-length");
    if (r.ok && n) p.textContent = ", " + Math.round(n / 1048576) + " МБ";
  }).catch(() => {});
}

// онлайн
const ART = { sao: "odyssey", cham: "nebula", paper: "outpost" };
let modes = [{ id: "sao", name: "Лобби" }, { id: "cham", name: "Хамелеон" }, { id: "paper", name: "Призон" }];
async function online() {
  let live = false;
  try {
    const d = await (await fetch("account/online", { cache: "no-store" })).json();
    if (d.modes && d.modes.length) modes = d.modes;
    live = d.live === true;
  } catch { /* нет связи — покажем режимы без чисел */ }
  $("rows").replaceChildren(...modes.map((m) => {
    const li = document.createElement("li"), img = new Image(72, 48), name = document.createElement("span");
    img.src = "img/" + (ART[m.id] || "odyssey") + ".webp";
    img.alt = "";
    name.textContent = m.name;
    li.append(img, name);
    if (live) {
      const n = document.createElement("b");
      n.textContent = typeof m.online === "number" ? m.online : "закрыт";
      li.append(n);
    }
    return li;
  }));
  $("total").textContent = live ? modes.reduce((s, m) => s + (+m.online || 0), 0) : "";
  $("quiet").hidden = live;
}
online();
setInterval(() => { if (!document.hidden) online(); }, 30000);

// слои первого экрана чуть сдвигаются за мышью
const hero = document.querySelector(".hero");
if (matchMedia("(hover: hover) and (prefers-reduced-motion: no-preference)").matches) {
  hero.addEventListener("pointermove", (e) => {
    hero.style.setProperty("--px", (0.5 - e.clientX / innerWidth).toFixed(3));
    hero.style.setProperty("--py", (0.5 - e.clientY / innerHeight).toFixed(3));
  });
}
