// 3D-модель игрока (WebGL, без библиотек): кубы частей тела как в Blockbench, скин по развёртке Minecraft
// (64×64 со вторым слоем или старый 64×32), тонкие руки, плащ, расслабленная стойка с анимацией покоя.
// const h = createHero(canvas, {mode}) → h.setSkin(картинка | null, slim), h.setCape(картинка | null).
//   mode "home" — стоит вполоборота, голова смотрит на курсор (главная страница);
//   mode "show" — витрина: медленно вращается, показывая скин и плащ со всех сторон (профиль).
// Без своего скина — космонавт Cadance, нарисованный кодом (скин Стива — файл Mojang, его не вшиваем).
const createHero = (() => {
  // ---- матрицы 4×4 (по столбцам) ----
  const mul = (a, b) => {
    const o = new Array(16);
    for (let c = 0; c < 4; c++) for (let r = 0; r < 4; r++) o[c * 4 + r] = a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1] + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3];
    return o;
  };
  const Tr = (x, y, z) => [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, x, y, z, 1];
  const RX = (a) => { const c = Math.cos(a), s = Math.sin(a); return [1, 0, 0, 0, 0, c, s, 0, 0, -s, c, 0, 0, 0, 0, 1]; };
  const RY = (a) => { const c = Math.cos(a), s = Math.sin(a); return [c, 0, -s, 0, 0, 1, 0, 0, s, 0, c, 0, 0, 0, 0, 1]; };
  const RZ = (a) => { const c = Math.cos(a), s = Math.sin(a); return [c, s, 0, 0, -s, c, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]; };
  const Persp = (fov, asp, n, f) => { const t = 1 / Math.tan(fov / 2); return [t / asp, 0, 0, 0, 0, t, 0, 0, 0, 0, (f + n) / (n - f), -1, 0, 0, (2 * f * n) / (n - f), 0]; };
  const chain = (...m) => m.reduce(mul);
  const clamp = (v, m) => Math.max(-m, Math.min(m, v));
  const D = Math.PI / 180;
  const DIST = 86, FOV = 26 * D, EYE_Y = 16.4, VIEW_H = 2 * DIST * Math.tan(FOV / 2);
  const LOOK_Z = 26; // на таком расстоянии перед лицом «висит» курсор

  // ---- куб части тела: место (x,y,z), размер (w,h,d), развёртка (u,v), раздув i (второй слой) ----
  // Перёд модели смотрит на +Z; правая рука игрока — на −X (слева для зрителя), как в Blockbench.
  // o: {mirror — левая конечность старого скина; th — высота текстуры; back — лицевая сторона смотрит назад (плащ)}
  function box(out, x, y, z, w, h, d, u, v, i, o) {
    o = o || {};
    const th = o.th || 64;
    const X0 = x - i, X1 = x + w + i, Y0 = y - i, Y1 = y + h + i, Z0 = z - i, Z1 = z + d + i;
    // грань: 4 угла (верх-лево, верх-право, низ-право, низ-лево, если смотреть снаружи), нормаль, прямоугольник развёртки
    const faces = [
      [[X0, Y1, Z1], [X1, Y1, Z1], [X1, Y0, Z1], [X0, Y0, Z1], [0, 0, 1], [u + d, v + d, w, h]], // перёд
      [[X1, Y1, Z0], [X0, Y1, Z0], [X0, Y0, Z0], [X1, Y0, Z0], [0, 0, -1], [u + 2 * d + w, v + d, w, h]], // спина
      [[X0, Y1, Z0], [X0, Y1, Z1], [X0, Y0, Z1], [X0, Y0, Z0], [-1, 0, 0], [u, v + d, d, h]], // правый бок игрока
      [[X1, Y1, Z1], [X1, Y1, Z0], [X1, Y0, Z0], [X1, Y0, Z1], [1, 0, 0], [u + d + w, v + d, d, h]], // левый бок
      [[X0, Y1, Z0], [X1, Y1, Z0], [X1, Y1, Z1], [X0, Y1, Z1], [0, 1, 0], [u + d, v, w, d]], // верх
      [[X0, Y0, Z1], [X1, Y0, Z1], [X1, Y0, Z0], [X0, Y0, Z0], [0, -1, 0], [u + d + w, v, w, d]], // низ
    ];
    const swap = (a, b) => { const t = faces[a][5]; faces[a][5] = faces[b][5]; faces[b][5] = t; };
    if (o.mirror) swap(2, 3);
    if (o.back) { swap(0, 1); swap(2, 3); }
    const e = 0.02; // чуть внутрь тексела: без подтёков с соседней грани
    for (const [a, b, c, dd, n, r] of faces) {
      let u0 = r[0] + e, u1 = r[0] + r[2] - e;
      const v0 = r[1] + e, v1 = r[1] + r[3] - e;
      if (o.mirror) { const t = u0; u0 = u1; u1 = t; }
      const q = [[a, u0, v0], [b, u1, v0], [c, u1, v1], [a, u0, v0], [c, u1, v1], [dd, u0, v1]];
      for (const [p, uu, vv] of q) out.push(p[0], p[1], p[2], n[0], n[1], n[2], uu / 64, vv / th);
    }
  }

  // ---- свой скин по умолчанию: космонавт Cadance (рисуется кодом, 64×64) ----
  function defaultSkin() {
    const c = document.createElement("canvas");
    c.width = c.height = 64;
    const g = c.getContext("2d");
    const f = (col, x, y, w, h) => { g.fillStyle = col; g.fillRect(x, y, w, h); };
    const W = "#e6ecf7", W2 = "#cfd8ea", B = "#2a5cff", K = "#2b3350", SK = "#d9a37c", H = "#3b2a1e";
    // голова: кожа, волосы сверху/сзади/по бокам, лицо
    f(SK, 0, 0, 32, 16); f(H, 8, 0, 8, 8); f(H, 0, 8, 8, 3); f(H, 16, 8, 8, 3); f(H, 24, 8, 8, 8); f(H, 8, 8, 8, 2);
    f("#fff", 9, 12, 2, 1); f("#fff", 13, 12, 2, 1); f("#24324f", 10, 12, 1, 1); f("#24324f", 13, 12, 1, 1); f("#b9805c", 11, 14, 2, 1);
    // шлем (второй слой): сверху, сзади, по бокам; спереди — рамка с открытым забралом
    f(W, 40, 0, 16, 8); f(W, 32, 8, 8, 8); f(W, 48, 8, 16, 8); f(W2, 56, 8, 8, 8);
    f(W, 40, 8, 8, 1); f(W, 40, 15, 8, 1); f(W, 40, 8, 1, 8); f(W, 47, 8, 1, 8); f(B, 33, 11, 6, 2); f(B, 49, 11, 6, 2);
    // тело: белый костюм, пояс, эмблема
    f(W, 16, 16, 24, 16); f(W2, 32, 20, 8, 12); f(K, 16, 30, 24, 2); f(B, 20, 20, 8, 1); f(B, 23, 23, 2, 2); f(B, 22, 24, 4, 1);
    // руки и ноги (правая и левая одинаковые)
    for (const [ax, ay] of [[40, 16], [32, 48]]) { f(W, ax, ay, 16, 16); f(B, ax, ay + 4, 16, 3); f(W2, ax, ay + 10, 16, 2); f(K, ax, ay + 14, 16, 2); f(B, ax + 4, ay, 4, 4); }
    for (const [lx, ly] of [[0, 16], [16, 48]]) { f(W, lx, ly, 16, 16); f(B, lx, ly + 9, 16, 2); f(K, lx, ly + 13, 16, 3); f(W2, lx + 4, ly, 4, 4); }
    return c;
  }

  return function createHero(canvas, opts) {
    const show = (opts && opts.mode) === "show";
    const gl = canvas.getContext("webgl", { alpha: true, antialias: true, premultipliedAlpha: true });
    if (!gl) return null;
    const sh = (type, src) => { const s = gl.createShader(type); gl.shaderSource(s, src); gl.compileShader(s); return s; };
    const prog = gl.createProgram();
    gl.attachShader(prog, sh(gl.VERTEX_SHADER, `attribute vec3 p; attribute vec3 n; attribute vec2 uv; uniform mat4 VP; uniform mat4 M; varying vec2 v; varying float l;
      void main(){ vec3 nn = normalize((M * vec4(n, 0.0)).xyz); l = 0.60 + 0.40 * max(dot(nn, normalize(vec3(-0.45, 0.75, 0.6))), 0.0); v = uv; gl_Position = VP * M * vec4(p, 1.0); }`));
    gl.attachShader(prog, sh(gl.FRAGMENT_SHADER, `precision mediump float; uniform sampler2D t; varying vec2 v; varying float l;
      void main(){ vec4 c = texture2D(t, v); if (c.a < 0.5) discard; gl_FragColor = vec4(c.rgb * l, 1.0); }`));
    gl.linkProgram(prog);
    if (!gl.getProgramParameter(prog, gl.LINK_STATUS)) return null;
    gl.useProgram(prog);
    const loc = { p: gl.getAttribLocation(prog, "p"), n: gl.getAttribLocation(prog, "n"), uv: gl.getAttribLocation(prog, "uv"), VP: gl.getUniformLocation(prog, "VP"), M: gl.getUniformLocation(prog, "M") };
    const buf = gl.createBuffer();
    const newTex = () => {
      const t = gl.createTexture();
      gl.bindTexture(gl.TEXTURE_2D, t);
      for (const [k, val] of [[gl.TEXTURE_MIN_FILTER, gl.NEAREST], [gl.TEXTURE_MAG_FILTER, gl.NEAREST], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, k, val);
      return t;
    };
    const skinTex = newTex(), capeTex = newTex();
    gl.enable(gl.DEPTH_TEST);
    gl.clearColor(0, 0, 0, 0);

    let bones = []; // {name, start, count, pivot, cape}
    let drawn = false; // кадр с нынешним скином уже показан
    let ready = false, slim = false, old = false, hasCape = false;
    const yaw0 = 0.42; // разворот корпуса на главной (мышью не крутится)
    let look = [0, 0], lookT = [0, 0];

    function build() {
      const v = [];
      bones = [];
      const bone = (name, pivot, f, cape) => { const s = v.length / 8; f(); bones.push({ name, start: s, count: v.length / 8 - s, pivot, cape: !!cape }); };
      const aw = slim && !old ? 3 : 4;
      bone("head", [0, 24, 0], () => { box(v, -4, 24, -4, 8, 8, 8, 0, 0, 0, { th: old ? 32 : 64 }); box(v, -4, 24, -4, 8, 8, 8, 32, 0, 0.5, { th: old ? 32 : 64 }); });
      if (old) {
        const o = { th: 32 }, m = { th: 32, mirror: true };
        bone("body", [0, 24, 0], () => box(v, -4, 12, -2, 8, 12, 4, 16, 16, 0, o));
        bone("armR", [-5, 22, 0], () => box(v, -8, 12, -2, 4, 12, 4, 40, 16, 0, o));
        bone("armL", [5, 22, 0], () => box(v, 4, 12, -2, 4, 12, 4, 40, 16, 0, m));
        bone("legR", [-2, 12, 0], () => box(v, -4, 0, -2, 4, 12, 4, 0, 16, 0, o));
        bone("legL", [2, 12, 0], () => box(v, 0, 0, -2, 4, 12, 4, 0, 16, 0, m));
      } else {
        bone("body", [0, 24, 0], () => { box(v, -4, 12, -2, 8, 12, 4, 16, 16, 0); box(v, -4, 12, -2, 8, 12, 4, 16, 32, 0.26); });
        bone("armR", [-5, 22, 0], () => { box(v, -4 - aw, 12, -2, aw, 12, 4, 40, 16, 0); box(v, -4 - aw, 12, -2, aw, 12, 4, 40, 32, 0.25); });
        bone("armL", [5, 22, 0], () => { box(v, 4, 12, -2, aw, 12, 4, 32, 48, 0); box(v, 4, 12, -2, aw, 12, 4, 48, 48, 0.25); });
        bone("legR", [-2, 12, 0], () => { box(v, -4, 0, -2, 4, 12, 4, 0, 16, 0); box(v, -4, 0, -2, 4, 12, 4, 0, 32, 0.24); });
        bone("legL", [2, 12, 0], () => { box(v, 0, 0, -2, 4, 12, 4, 16, 48, 0); box(v, 0, 0, -2, 4, 12, 4, 0, 48, 0.24); });
      }
      // плащ: 10×16×1 на спине, висит от плеч, лицевая сторона — назад
      if (hasCape) bone("cape", [0, 24, -2.3], () => box(v, -5, 8, -3.3, 10, 16, 1, 0, 0, 0, { th: 32, back: true }), true);
      gl.bindBuffer(gl.ARRAY_BUFFER, buf);
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(v), gl.STATIC_DRAW);
    }

    const upload = (tex, src) => {
      gl.bindTexture(gl.TEXTURE_2D, tex);
      gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, src);
    };

    function setSkin(img, isSlim) {
      drawn = false;
      const src = img || defaultSkin();
      old = src.height === 32;
      slim = !!isSlim && !!img;
      upload(skinTex, src);
      build();
      ready = true;
    }

    function setCape(img) {
      drawn = false;
      hasCape = !!img;
      if (img) upload(capeTex, img);
      if (ready) build();
    }

    if (!show) {
      // главная: голова смотрит на курсор
      window.addEventListener("pointermove", (e) => {
        const r = canvas.getBoundingClientRect();
        if (!r.height) return; // холст скрыт (открыта другая страница): размер 0 — делить нельзя
        // курсор → точка в мире (в единицах модели) относительно центра головы: голова смотрит ровно на неё
        const k = VIEW_H / r.height; // единиц модели на пиксель на глубине модели
        const headY = r.top + r.height / 2 - (28 - EYE_Y) / k;
        // плоскость курсора ближе к камере, чем модель, — там в пикселе меньше единиц
        const kc = (k * (DIST - LOOK_Z)) / DIST;
        lookT = [(e.clientX - (r.left + r.width / 2)) * kc, (headY - e.clientY) * kc];
      });
    }

    function frame(ms) {
      requestAnimationFrame(frame);
      if (!ready || !canvas.offsetParent) return; // страница скрыта — не рисуем
      if (drawn && !document.hasFocus()) return; // впереди игра (или другое окно) — персонаж замирает, не отнимая у неё кадры
      const dpr = window.devicePixelRatio || 1, w = Math.round(canvas.clientWidth * dpr), h = Math.round(canvas.clientHeight * dpr);
      if (!w || !h) return;
      if (canvas.width !== w || canvas.height !== h) { canvas.width = w; canvas.height = h; }
      drawn = true;
      gl.viewport(0, 0, w, h);
      gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
      const t = ms / 1000, s = Math.sin;
      for (const i of [0, 1]) {
        if (!Number.isFinite(lookT[i])) lookT[i] = 0;
        if (!Number.isFinite(look[i])) look[i] = 0; // страховка: испорченное значение не должно «съесть» голову
        look[i] += (lookT[i] - look[i]) * 0.18;
      }

      // камера чуть сверху, смотрит на середину роста
      const VP = chain(Persp(FOV, w / h, 1, 400), Tr(0, 0, -DIST), RX(7 * D), Tr(0, -EYE_Y, 0));
      // корпус: на главной — вполоборота с лёгким покачиванием; в витрине — медленный полный оборот
      const bodyYaw = show ? t * 0.55 : yaw0 + 2.2 * D * s(t * 0.45);
      const root = chain(RY(bodyYaw), RZ(0.8 * D * s(t * 0.6)));
      // голова: на главной — направление на курсор минус поворот корпуса (шея не выворачивается дальше 75°);
      // в витрине — спокойно осматривается
      const headYaw = show ? 9 * D * s(t * 0.5) : clamp(Math.atan2(look[0], LOOK_Z) - bodyYaw, 75 * D);
      const headPitch = show ? 3 * D * s(t * 0.72 + 1) : clamp(Math.atan2(-look[1], LOOK_Z), 50 * D);
      const up = Tr(0, 0.16 * s(t * 1.7), 0); // «дыхание»: верх тела чуть поднимается
      const pose = {
        head: chain(up, RY(headYaw), RX(headPitch)),
        body: up,
        armR: chain(up, RZ((-4.5 - 1.6 * s(t * 1.7)) * D), RX((3 + 2.6 * s(t * 0.85)) * D)), // чуть отведена, покачивается
        armL: chain(up, RZ((5.5 + 1.6 * s(t * 1.7)) * D), RX((-2 - 2.6 * s(t * 0.85)) * D)),
        legR: chain(RZ(-2.2 * D), RX(-4 * D)), // чуть вперёд — вес на левой
        legL: chain(RZ(2.6 * D), RX(2 * D)),
        cape: chain(up, RX((9 + 3.5 * s(t * 1.3)) * D)), // плащ слегка отходит от спины и колышется
      };
      gl.useProgram(prog);
      gl.bindBuffer(gl.ARRAY_BUFFER, buf);
      gl.enableVertexAttribArray(loc.p); gl.vertexAttribPointer(loc.p, 3, gl.FLOAT, false, 32, 0);
      gl.enableVertexAttribArray(loc.n); gl.vertexAttribPointer(loc.n, 3, gl.FLOAT, false, 32, 12);
      gl.enableVertexAttribArray(loc.uv); gl.vertexAttribPointer(loc.uv, 2, gl.FLOAT, false, 32, 24);
      gl.uniformMatrix4fv(loc.VP, false, new Float32Array(VP));
      for (const b of bones) {
        const [px, py, pz] = b.pivot;
        gl.bindTexture(gl.TEXTURE_2D, b.cape ? capeTex : skinTex);
        gl.uniformMatrix4fv(loc.M, false, new Float32Array(chain(root, Tr(px, py, pz), pose[b.name], Tr(-px, -py, -pz))));
        gl.drawArrays(gl.TRIANGLES, b.start, b.count);
      }
    }
    requestAnimationFrame(frame);
    return { setSkin, setCape };
  };
})();
