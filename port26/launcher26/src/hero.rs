//! 3D-модель игрока в окне лаунчера — перенос ui/hero3d.js Cadance 1.8.9 на egui (свой Mesh через Painter, без новых
//! зависимостей): кубы головы, тела, рук и ног со вторым слоем, тонкие руки, плащ, расслабленная стойка с анимацией покоя.
//! Mode::Home — стоит вполоборота, голова смотрит на курсор (главная); Mode::Show — медленно вращается (профиль).
//! Без своего скина — космонавт Cadance (assets/astronaut.png, рисуется кодом astronaut(); скин Стива — файл Mojang).
//! pause(true) — пока открыта игра: модель замирает и не просит кадров (HeroView.java 1.8.9).
//! egui не знает глубины: грани сортируются от дальних к ближним, задние отбрасываются.
//! Геометрия (scene, prepare, look_target) — без egui, её же зовёт окно Mac (capi.rs); виджет Hero — только с окном egui.
pub use emath::{Pos2, Rect, Vec2};
#[cfg(feature = "window")]
use eframe::egui::{self, Color32, Mesh, Sense, TextureHandle, TextureOptions};
use image::RgbaImage;
use std::path::Path;

const ASTRONAUT: &[u8] = include_bytes!("../assets/astronaut.png");

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Mode {
    Home,
    Show,
}

// ---- матрицы 4×4 по столбцам, как в hero3d.js ----
type M4 = [f32; 16];

fn mul(a: &M4, b: &M4) -> M4 {
    let mut o = [0.0; 16];
    for c in 0..4 {
        for r in 0..4 {
            o[c * 4 + r] = a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1] + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3];
        }
    }
    o
}
fn tr(x: f32, y: f32, z: f32) -> M4 {
    [1., 0., 0., 0., 0., 1., 0., 0., 0., 0., 1., 0., x, y, z, 1.]
}
fn rx(a: f32) -> M4 {
    let (s, c) = a.sin_cos();
    [1., 0., 0., 0., 0., c, s, 0., 0., -s, c, 0., 0., 0., 0., 1.]
}
fn ry(a: f32) -> M4 {
    let (s, c) = a.sin_cos();
    [c, 0., -s, 0., 0., 1., 0., 0., s, 0., c, 0., 0., 0., 0., 1.]
}
fn rz(a: f32) -> M4 {
    let (s, c) = a.sin_cos();
    [c, s, 0., 0., -s, c, 0., 0., 0., 0., 1., 0., 0., 0., 0., 1.]
}
fn persp(fov: f32, asp: f32, n: f32, f: f32) -> M4 {
    let t = 1. / (fov / 2.).tan();
    [t / asp, 0., 0., 0., 0., t, 0., 0., 0., 0., (f + n) / (n - f), -1., 0., 0., (2. * f * n) / (n - f), 0.]
}
fn chain(m: &[M4]) -> M4 {
    m.iter().skip(1).fold(m[0], |a, b| mul(&a, b))
}
fn apply(m: &M4, p: [f32; 3], w: f32) -> [f32; 4] {
    let mut o = [0.0; 4];
    for (r, v) in o.iter_mut().enumerate() {
        *v = m[r] * p[0] + m[4 + r] * p[1] + m[8 + r] * p[2] + m[12 + r] * w;
    }
    o
}

const D: f32 = std::f32::consts::PI / 180.;
const DIST: f32 = 86.;
const FOV: f32 = 26. * D;
const EYE_Y: f32 = 16.4;
/// на таком расстоянии перед лицом «висит» курсор
const LOOK_Z: f32 = 26.;
fn view_h() -> f32 {
    2. * DIST * (FOV / 2.).tan()
}

/// Грань куба в модели: 4 угла (верх-лево, верх-право, низ-право, низ-лево снаружи), нормаль, развёртка 0..1.
#[derive(Clone, Copy, Debug)]
struct Face {
    p: [[f32; 3]; 4],
    n: [f32; 3],
    uv: [[f32; 2]; 4],
}

#[derive(Clone, Copy, Debug, PartialEq)]
enum Bone {
    Head,
    Body,
    ArmR,
    ArmL,
    LegR,
    LegL,
    Cape,
}

struct Opts {
    mirror: bool,
    th: f32,
    back: bool,
}
const PLAIN: Opts = Opts { mirror: false, th: 64., back: false };

/// Куб части тела: место (x,y,z), размер (w,h,d), развёртка (u,v), раздув i (второй слой). Перёд — +Z.
#[allow(clippy::too_many_arguments)]
fn cube(out: &mut Vec<Face>, x: f32, y: f32, z: f32, w: f32, h: f32, d: f32, u: f32, v: f32, i: f32, o: &Opts) {
    let (x0, x1, y0, y1, z0, z1) = (x - i, x + w + i, y - i, y + h + i, z - i, z + d + i);
    let mut f: [([[f32; 3]; 4], [f32; 3], [f32; 4]); 6] = [
        ([[x0, y1, z1], [x1, y1, z1], [x1, y0, z1], [x0, y0, z1]], [0., 0., 1.], [u + d, v + d, w, h]),
        ([[x1, y1, z0], [x0, y1, z0], [x0, y0, z0], [x1, y0, z0]], [0., 0., -1.], [u + 2. * d + w, v + d, w, h]),
        ([[x0, y1, z0], [x0, y1, z1], [x0, y0, z1], [x0, y0, z0]], [-1., 0., 0.], [u, v + d, d, h]),
        ([[x1, y1, z1], [x1, y1, z0], [x1, y0, z0], [x1, y0, z1]], [1., 0., 0.], [u + d + w, v + d, d, h]),
        ([[x0, y1, z0], [x1, y1, z0], [x1, y1, z1], [x0, y1, z1]], [0., 1., 0.], [u + d, v, w, d]),
        ([[x0, y0, z1], [x1, y0, z1], [x1, y0, z0], [x0, y0, z0]], [0., -1., 0.], [u + d + w, v, w, d]),
    ];
    let swap = |f: &mut [([[f32; 3]; 4], [f32; 3], [f32; 4]); 6], a: usize, b: usize| {
        let t = f[a].2;
        f[a].2 = f[b].2;
        f[b].2 = t;
    };
    if o.mirror {
        swap(&mut f, 2, 3);
    }
    if o.back {
        swap(&mut f, 0, 1);
        swap(&mut f, 2, 3);
    }
    let e = 0.02; // чуть внутрь тексела: без подтёков с соседней грани
    for (p, n, r) in f {
        let (mut u0, mut u1) = (r[0] + e, r[0] + r[2] - e);
        let (v0, v1) = (r[1] + e, r[1] + r[3] - e);
        if o.mirror {
            std::mem::swap(&mut u0, &mut u1);
        }
        let uv = |u: f32, v: f32| [u / 64., v / o.th];
        out.push(Face { p, n, uv: [uv(u0, v0), uv(u1, v0), uv(u1, v1), uv(u0, v1)] });
    }
}

/// Кости модели: (кость, точка поворота, грани). Скин всегда 64×64 (старый 64×32 переводится skin::legacy_to_64).
fn bones(slim: bool, cape: bool) -> Vec<(Bone, [f32; 3], Vec<Face>)> {
    let aw = if slim { 3. } else { 4. };
    let mut out = Vec::new();
    let mut b = |bone, pivot, f: &dyn Fn(&mut Vec<Face>)| {
        let mut v = Vec::new();
        f(&mut v);
        out.push((bone, pivot, v));
    };
    b(Bone::Head, [0., 24., 0.], &|v| {
        cube(v, -4., 24., -4., 8., 8., 8., 0., 0., 0., &PLAIN);
        cube(v, -4., 24., -4., 8., 8., 8., 32., 0., 0.5, &PLAIN);
    });
    b(Bone::Body, [0., 24., 0.], &|v| {
        cube(v, -4., 12., -2., 8., 12., 4., 16., 16., 0., &PLAIN);
        cube(v, -4., 12., -2., 8., 12., 4., 16., 32., 0.26, &PLAIN);
    });
    b(Bone::ArmR, [-5., 22., 0.], &|v| {
        cube(v, -4. - aw, 12., -2., aw, 12., 4., 40., 16., 0., &PLAIN);
        cube(v, -4. - aw, 12., -2., aw, 12., 4., 40., 32., 0.25, &PLAIN);
    });
    b(Bone::ArmL, [5., 22., 0.], &|v| {
        cube(v, 4., 12., -2., aw, 12., 4., 32., 48., 0., &PLAIN);
        cube(v, 4., 12., -2., aw, 12., 4., 48., 48., 0.25, &PLAIN);
    });
    b(Bone::LegR, [-2., 12., 0.], &|v| {
        cube(v, -4., 0., -2., 4., 12., 4., 0., 16., 0., &PLAIN);
        cube(v, -4., 0., -2., 4., 12., 4., 0., 32., 0.24, &PLAIN);
    });
    b(Bone::LegL, [2., 12., 0.], &|v| {
        cube(v, 0., 0., -2., 4., 12., 4., 16., 48., 0., &PLAIN);
        cube(v, 0., 0., -2., 4., 12., 4., 0., 48., 0.24, &PLAIN);
    });
    if cape {
        // плащ: 10×16×1 на спине, висит от плеч, лицевая сторона — назад
        b(Bone::Cape, [0., 24., -2.3], &|v| {
            cube(v, -5., 8., -3.3, 10., 16., 1., 0., 0., 0., &Opts { mirror: false, th: 32., back: true })
        });
    }
    out
}

/// Грань на экране: углы, развёртка, свет 0..1, глубина (больше — дальше), плащ ли.
#[derive(Clone, Copy, Debug)]
pub struct Quad {
    pub pos: [Pos2; 4],
    pub uv: [Pos2; 4],
    pub light: f32,
    pub depth: f32,
    pub cape: bool,
}

/// Кадр в момент t (с): видимые грани от дальних к ближним. look — точка курсора (единицы модели) для Mode::Home.
pub fn scene(mode: Mode, slim: bool, cape: bool, t: f32, look: [f32; 2], rect: Rect) -> Vec<Quad> {
    let (w, h) = (rect.width().max(1.), rect.height().max(1.));
    let s = f32::sin;
    let vp = chain(&[persp(FOV, w / h, 1., 400.), tr(0., 0., -DIST), rx(7. * D), tr(0., -EYE_Y, 0.)]);
    let show = mode == Mode::Show;
    // корпус: на главной — вполоборота с лёгким покачиванием; в витрине — медленный полный оборот
    let body_yaw = if show { t * 0.55 } else { 0.42 + 2.2 * D * s(t * 0.45) };
    let root = chain(&[ry(body_yaw), rz(0.8 * D * s(t * 0.6))]);
    // голова: на главной — на курсор (шея не дальше 75°), в витрине — спокойно осматривается
    let head_yaw = if show { 9. * D * s(t * 0.5) } else { (look[0].atan2(LOOK_Z) - body_yaw).clamp(-75. * D, 75. * D) };
    let head_pitch = if show { 3. * D * s(t * 0.72 + 1.) } else { (-look[1]).atan2(LOOK_Z).clamp(-50. * D, 50. * D) };
    let up = tr(0., 0.16 * s(t * 1.7), 0.); // «дыхание»
    let pose = |b: Bone| -> M4 {
        match b {
            Bone::Head => chain(&[up, ry(head_yaw), rx(head_pitch)]),
            Bone::Body => up,
            Bone::ArmR => chain(&[up, rz((-4.5 - 1.6 * s(t * 1.7)) * D), rx((3. + 2.6 * s(t * 0.85)) * D)]),
            Bone::ArmL => chain(&[up, rz((5.5 + 1.6 * s(t * 1.7)) * D), rx((-2. - 2.6 * s(t * 0.85)) * D)]),
            Bone::LegR => chain(&[rz(-2.2 * D), rx(-4. * D)]),
            Bone::LegL => chain(&[rz(2.6 * D), rx(2. * D)]),
            Bone::Cape => chain(&[up, rx((9. + 3.5 * s(t * 1.3)) * D)]),
        }
    };
    let light_dir = {
        let l = [-0.45f32, 0.75, 0.6];
        let n = (l[0] * l[0] + l[1] * l[1] + l[2] * l[2]).sqrt();
        [l[0] / n, l[1] / n, l[2] / n]
    };
    let mut out = Vec::new();
    for (bone, [px, py, pz], faces) in bones(slim, cape) {
        let m = chain(&[root, tr(px, py, pz), pose(bone), tr(-px, -py, -pz)]);
        let mvp = mul(&vp, &m);
        for f in faces {
            let mut pos = [Pos2::ZERO; 4];
            let mut depth = 0.;
            let mut ok = true;
            for (k, p) in f.p.iter().enumerate() {
                let c = apply(&mvp, *p, 1.);
                if c[3] <= 0.01 {
                    ok = false;
                }
                let (x, y, z) = (c[0] / c[3], c[1] / c[3], c[2] / c[3]);
                pos[k] = Pos2::new(rect.left() + (x + 1.) / 2. * w, rect.top() + (1. - y) / 2. * h);
                depth += z / 4.;
            }
            // задняя грань (обход по часовой на экране) — не видна
            let (a, b, c) = (pos[0], pos[1], pos[2]);
            if !ok || (b - a).x * (c - a).y - (b - a).y * (c - a).x <= 0. {
                continue;
            }
            let n = apply(&m, f.n, 0.);
            let nl = (n[0] * n[0] + n[1] * n[1] + n[2] * n[2]).sqrt().max(1e-6);
            let dot = (n[0] * light_dir[0] + n[1] * light_dir[1] + n[2] * light_dir[2]) / nl;
            out.push(Quad {
                pos,
                uv: f.uv.map(|[u, v]| Pos2::new(u, v)),
                light: 0.60 + 0.40 * dot.max(0.),
                depth,
                cape: bone == Bone::Cape,
            });
        }
    }
    out.sort_by(|a, b| b.depth.total_cmp(&a.depth));
    out
}

/// Космонавт Cadance — скин по умолчанию, рисуется кодом (как defaultSkin() в hero3d.js).
pub fn astronaut() -> RgbaImage {
    let mut im = RgbaImage::new(64, 64);
    let mut f = |c: u32, x: u32, y: u32, w: u32, h: u32| {
        let px = image::Rgba([(c >> 16) as u8, (c >> 8) as u8, c as u8, 255]);
        for j in y..y + h {
            for i in x..x + w {
                im.put_pixel(i, j, px);
            }
        }
    };
    let (w, w2, b, k, sk, h) = (0xe6ecf7, 0xcfd8ea, 0x2a5cff, 0x2b3350, 0xd9a37c, 0x3b2a1e);
    // голова: кожа, волосы сверху/сзади/по бокам, лицо
    f(sk, 0, 0, 32, 16);
    f(h, 8, 0, 8, 8);
    f(h, 0, 8, 8, 3);
    f(h, 16, 8, 8, 3);
    f(h, 24, 8, 8, 8);
    f(h, 8, 8, 8, 2);
    f(0xffffff, 9, 12, 2, 1);
    f(0xffffff, 13, 12, 2, 1);
    f(0x24324f, 10, 12, 1, 1);
    f(0x24324f, 13, 12, 1, 1);
    f(0xb9805c, 11, 14, 2, 1);
    // шлем (второй слой): сверху, сзади, по бокам; спереди — рамка с открытым забралом
    f(w, 40, 0, 16, 8);
    f(w, 32, 8, 8, 8);
    f(w, 48, 8, 16, 8);
    f(w2, 56, 8, 8, 8);
    f(w, 40, 8, 8, 1);
    f(w, 40, 15, 8, 1);
    f(w, 40, 8, 1, 8);
    f(w, 47, 8, 1, 8);
    f(b, 33, 11, 6, 2);
    f(b, 49, 11, 6, 2);
    // тело: белый костюм, пояс, эмблема
    f(w, 16, 16, 24, 16);
    f(w2, 32, 20, 8, 12);
    f(k, 16, 30, 24, 2);
    f(b, 20, 20, 8, 1);
    f(b, 23, 23, 2, 2);
    f(b, 22, 24, 4, 1);
    // руки и ноги (правая и левая одинаковые)
    for (ax, ay) in [(40, 16), (32, 48)] {
        f(w, ax, ay, 16, 16);
        f(b, ax, ay + 4, 16, 3);
        f(w2, ax, ay + 10, 16, 2);
        f(k, ax, ay + 14, 16, 2);
        f(b, ax + 4, ay, 4, 4);
    }
    for (lx, ly) in [(0, 16), (16, 48)] {
        f(w, lx, ly, 16, 16);
        f(b, lx, ly + 9, 16, 2);
        f(k, lx, ly + 13, 16, 3);
        f(w2, lx + 4, ly, 4, 4);
    }
    im
}

fn rgba(png: &[u8]) -> Option<RgbaImage> {
    image::load_from_memory_with_format(png, image::ImageFormat::Png).ok().map(|i| i.to_rgba8())
}

/// Скин для модели: 64×64, старый 64×32 — переводом; не PNG или другой размер — космонавт (None).
fn skin_image(png: Option<&[u8]>) -> Option<RgbaImage> {
    let im = rgba(png?)?;
    match im.dimensions() {
        (64, 64) => Some(im),
        (64, 32) => Some(crate::skin::legacy_to_64(&im)),
        _ => None,
    }
}

/// Текстуры модели: свой скин (64×64; старый 64×32 — переводом) или космонавт, плащ (неверного размера — нет, как не
/// примет его и игра), тонкие руки — только своему скину.
pub struct Skin {
    pub skin: RgbaImage,
    pub cape: Option<RgbaImage>,
    /// свой скин есть (иначе — космонавт)
    pub own: bool,
    pub slim: bool,
}

pub fn prepare(skin: Option<&[u8]>, cape: Option<&[u8]>, slim: bool) -> Skin {
    let own = skin_image(skin);
    let is_own = own.is_some();
    let im = own.unwrap_or_else(|| rgba(ASTRONAUT).unwrap_or_else(astronaut));
    let cape = cape.filter(|b| crate::skin::normalize_cape(b).is_ok()).and_then(rgba);
    Skin { skin: im, cape, own: is_own, slim: slim && is_own }
}

/// Скин и плащ из game/mc189 (skin.rs).
pub fn prepare_from(game: &Path) -> Skin {
    let (s, c) = (crate::skin::png(game, false), crate::skin::png(game, true));
    prepare(s.as_deref(), c.as_deref(), crate::skin::is_slim(game))
}

/// Mode::Home: курсор (точка окна) → точка в мире (единицы модели) относительно центра головы: голова смотрит на неё.
/// Модель плавно догоняет её: look += (цель − look) · 0,18 за кадр.
pub fn look_target(p: Pos2, rect: Rect) -> [f32; 2] {
    let k = view_h() / rect.height().max(1.);
    let head_y = rect.center().y - (28. - EYE_Y) / k;
    let kc = k * (DIST - LOOK_Z) / DIST;
    [(p.x - rect.center().x) * kc, (head_y - p.y) * kc]
}

#[cfg(feature = "window")]
fn texture(ctx: &egui::Context, name: &str, im: &RgbaImage) -> TextureHandle {
    let img = egui::ColorImage::from_rgba_unmultiplied([im.width() as usize, im.height() as usize], im.as_raw());
    ctx.load_texture(name, img, TextureOptions::NEAREST)
}

#[cfg(feature = "window")]
/// Виджет egui. Окно (W2-launcher-ui): `hero.load(&game)` при старте и после смены скина, `hero.pause(игра открыта)`,
/// `hero.ui(ui, размер)` в разметке.
pub struct Hero {
    pub mode: Mode,
    skin: Option<TextureHandle>,
    cape: Option<TextureHandle>,
    /// свой скин есть (иначе — космонавт, тонкие руки ему не положены)
    own: bool,
    slim: bool,
    want: Option<(Option<Vec<u8>>, Option<Vec<u8>>, bool)>,
    paused: bool,
    t: f64,
    last: Option<f64>,
    look: [f32; 2],
}

#[cfg(feature = "window")]
impl Hero {
    pub fn new(mode: Mode) -> Self {
        Self { mode, skin: None, cape: None, own: false, slim: false, want: None, paused: false, t: 0., last: None, look: [0., 0.] }
    }

    /// Новые скин и плащ (PNG); текстуры загрузятся в следующем ui().
    pub fn set(&mut self, skin: Option<Vec<u8>>, cape: Option<Vec<u8>>, slim: bool) {
        self.want = Some((skin, cape, slim));
    }

    /// Скин, плащ и «тонкие руки» из game/mc189 (skin.rs).
    pub fn load(&mut self, game: &Path) {
        self.set(crate::skin::png(game, false), crate::skin::png(game, true), crate::skin::is_slim(game));
    }

    /// Пока игра открыта — замереть и не просить кадров.
    pub fn pause(&mut self, on: bool) {
        self.paused = on;
        self.last = None;
    }

    /// Снимок окна (--shot): замереть в момент t, как HeroView.shotT в 1.8.9.
    pub fn freeze(&mut self, t: f64) {
        self.t = t;
        self.pause(true);
    }

    pub fn ui(&mut self, ui: &mut egui::Ui, size: Vec2) -> egui::Response {
        let ctx = ui.ctx().clone();
        if self.skin.is_none() && self.want.is_none() {
            self.want = Some((None, None, false));
        }
        if let Some((s, c, slim)) = self.want.take() {
            let sk = prepare(s.as_deref(), c.as_deref(), slim);
            self.own = sk.own;
            self.skin = Some(texture(&ctx, "hero-skin", &sk.skin));
            self.cape = sk.cape.as_ref().map(|i| texture(&ctx, "hero-cape", i));
            self.slim = sk.slim;
        }
        let (rect, resp) = ui.allocate_exact_size(size, Sense::hover());
        let now = ctx.input(|i| i.time);
        if !self.paused {
            if let Some(l) = self.last {
                self.t += (now - l).clamp(0., 0.1);
            }
            self.last = Some(now);
            if self.mode == Mode::Home {
                // курсор → точка в мире (единицы модели) относительно центра головы: голова смотрит ровно на неё
                if let Some(p) = ctx.pointer_hover_pos() {
                    let target = look_target(p, rect);
                    for i in 0..2 {
                        if target[i].is_finite() {
                            self.look[i] += (target[i] - self.look[i]) * 0.18;
                        }
                    }
                }
            }
            ctx.request_repaint_after(std::time::Duration::from_millis(16));
        }
        if ui.is_rect_visible(rect) {
            self.paint(ui.painter(), rect);
        }
        resp
    }

    fn paint(&self, painter: &egui::Painter, rect: Rect) {
        let (Some(skin), cape) = (&self.skin, &self.cape) else { return };
        let quads = scene(self.mode, self.slim, cape.is_some(), self.t as f32, self.look, rect);
        // подряд идущие грани одной текстуры — одним мешем (порядок от дальних к ближним сохраняется)
        let mut mesh: Option<Mesh> = None;
        for q in quads {
            let tex = if q.cape { cape.as_ref().unwrap().id() } else { skin.id() };
            if mesh.as_ref().is_some_and(|m| m.texture_id != tex) {
                painter.add(mesh.take().unwrap());
            }
            let m = mesh.get_or_insert_with(|| Mesh::with_texture(tex));
            let l = (q.light * 255.).round() as u8;
            let col = Color32::from_rgb(l, l, l);
            let i0 = m.vertices.len() as u32;
            for k in 0..4 {
                m.vertices.push(egui::epaint::Vertex { pos: q.pos[k], uv: q.uv[k], color: col });
            }
            m.indices.extend_from_slice(&[i0, i0 + 1, i0 + 2, i0, i0 + 2, i0 + 3]);
        }
        if let Some(m) = mesh {
            painter.add(m);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rect() -> Rect {
        Rect::from_min_size(Pos2::ZERO, Vec2::new(300., 400.))
    }

    /// Простая программная отрисовка тех же граней (для снимка без окна): от дальних к ближним, прозрачное — пропуск.
    pub(super) fn raster(quads: &[Quad], skin: &RgbaImage, cape: Option<&RgbaImage>, w: u32, h: u32) -> RgbaImage {
        let mut out = RgbaImage::from_pixel(w, h, image::Rgba([24, 28, 44, 255]));
        for q in quads {
            let tex = if q.cape { cape.unwrap() } else { skin };
            for (a, b, c) in [(0, 1, 2), (0, 2, 3)] {
                let (pa, pb, pc) = (q.pos[a], q.pos[b], q.pos[c]);
                let area = (pb - pa).x * (pc - pa).y - (pb - pa).y * (pc - pa).x;
                if area.abs() < 1e-6 {
                    continue;
                }
                let (x0, x1) = (pa.x.min(pb.x).min(pc.x).floor().max(0.) as u32, pa.x.max(pb.x).max(pc.x).ceil().min(w as f32 - 1.) as u32);
                let (y0, y1) = (pa.y.min(pb.y).min(pc.y).floor().max(0.) as u32, pa.y.max(pb.y).max(pc.y).ceil().min(h as f32 - 1.) as u32);
                for y in y0..=y1 {
                    for x in x0..=x1 {
                        let p = Pos2::new(x as f32 + 0.5, y as f32 + 0.5);
                        let wa = ((pb - p).x * (pc - p).y - (pb - p).y * (pc - p).x) / area;
                        let wb = ((pc - p).x * (pa - p).y - (pc - p).y * (pa - p).x) / area;
                        let wc = 1. - wa - wb;
                        if wa < 0. || wb < 0. || wc < 0. {
                            continue;
                        }
                        let u = q.uv[a].x * wa + q.uv[b].x * wb + q.uv[c].x * wc;
                        let v = q.uv[a].y * wa + q.uv[b].y * wb + q.uv[c].y * wc;
                        let tx = ((u * tex.width() as f32) as u32).min(tex.width() - 1);
                        let ty = ((v * tex.height() as f32) as u32).min(tex.height() - 1);
                        let t = tex.get_pixel(tx, ty).0;
                        if t[3] < 128 {
                            continue;
                        }
                        let l = q.light;
                        out.put_pixel(x, y, image::Rgba([(t[0] as f32 * l) as u8, (t[1] as f32 * l) as u8, (t[2] as f32 * l) as u8, 255]));
                    }
                }
            }
        }
        out
    }

    #[test]
    fn astronaut_asset_matches_code() {
        assert_eq!(rgba(ASTRONAUT).expect("assets/astronaut.png"), astronaut(), "переснять: cargo test hero -- --ignored write_astronaut");
    }

    /// Переснять assets/astronaut.png из кода.
    #[test]
    #[ignore]
    fn write_astronaut() {
        astronaut().save(concat!(env!("CARGO_MANIFEST_DIR"), "/assets/astronaut.png")).unwrap();
    }

    #[test]
    fn geometry() {
        // 6 костей × 2 куба × 6 граней + плащ 6; видна примерно половина
        assert_eq!(bones(false, true).iter().map(|b| b.2.len()).sum::<usize>(), 78);
        assert_eq!(bones(false, false).len(), 6);
        // тонкие руки уже
        let width = |slim| {
            let b = bones(slim, false);
            let arm = &b.iter().find(|x| x.0 == Bone::ArmR).unwrap().2[0];
            arm.p.iter().map(|p| p[0]).fold(f32::MIN, f32::max) - arm.p.iter().map(|p| p[0]).fold(f32::MAX, f32::min)
        };
        assert_eq!((width(false), width(true)), (4., 3.));
        for mode in [Mode::Home, Mode::Show] {
            let q = scene(mode, false, true, 1.0, [0., 0.], rect());
            assert!(q.len() > 25 && q.len() < 60, "{}", q.len());
            assert!(q.windows(2).all(|w| w[0].depth >= w[1].depth), "от дальних к ближним");
            assert!(q.iter().all(|x| x.pos.iter().all(|p| rect().contains(*p))), "модель в рамке");
        }
        // голова над ногами
        let q = scene(Mode::Show, false, false, 0., [0., 0.], rect());
        let ys: Vec<f32> = q.iter().flat_map(|x| x.pos.map(|p| p.y)).collect();
        let (top, bottom) = (ys.iter().cloned().fold(f32::MAX, f32::min), ys.iter().cloned().fold(f32::MIN, f32::max));
        assert!(top < 100. && bottom > 300., "{top}..{bottom}");
        // в витрине через полоборота виден плащ спереди: его грани на экране есть
        let back = scene(Mode::Show, false, true, std::f32::consts::PI / 0.55, [0., 0.], rect());
        assert!(back.iter().any(|x| x.cape));
    }

    /// Голова на главной поворачивается за курсором: курсор справа — лицо смещается вправо.
    #[test]
    fn looks_at_cursor() {
        let face_x = |look: [f32; 2]| {
            let q = scene(Mode::Home, false, false, 0., look, rect());
            // самая ближняя грань головы с развёрткой лица (u 8..16, v 8..16)
            let f = q.iter().filter(|x| (x.uv[0].x * 64.).round() == 8. && (x.uv[0].y * 64.).round() == 8.).last().unwrap();
            f.pos.iter().map(|p| p.x).sum::<f32>() / 4.
        };
        assert!(face_x([40., 0.]) > face_x([-40., 0.]) + 5.);
    }

    /// Контрольная сумма вершин кадра (эталон снят с этой версии): поменялась геометрия — проверить снимком и обновить.
    #[test]
    fn checksum() {
        let mut h: u64 = 1469598103934665603;
        for mode in [Mode::Home, Mode::Show] {
            for q in scene(mode, true, true, 2.5, [10., -5.], rect()) {
                for v in q.pos.iter().chain(q.uv.iter()) {
                    for x in [v.x, v.y] {
                        h = (h ^ ((x * 16.).round() as i64 as u64)).wrapping_mul(1099511628211);
                    }
                }
            }
        }
        assert_eq!(h, 16465488194747544770, "контрольная сумма {h}");
    }

    /// Снимки без окна: HERO_SHOT=<папка> cargo test hero -- --ignored shots
    #[test]
    #[ignore]
    fn shots() {
        let dir = std::path::PathBuf::from(std::env::var("HERO_SHOT").unwrap());
        let skin = astronaut();
        let cape = RgbaImage::from_fn(64, 32, |x, y| image::Rgba(if (x / 4 + y / 4) % 2 == 0 { [180, 30, 60, 255] } else { [240, 200, 60, 255] }));
        let r = Rect::from_min_size(Pos2::ZERO, Vec2::new(360., 480.));
        let mut sheet = RgbaImage::new(360 * 4, 480);
        for (i, (mode, t, look, c)) in [(Mode::Home, 0., [0., 0.], false), (Mode::Home, 1., [60., 20.], true), (Mode::Show, 0.8, [0., 0.], true), (Mode::Show, 5.2, [0., 0.], true)].into_iter().enumerate() {
            let q = scene(mode, false, c, t, look, r);
            let im = raster(&q, &skin, Some(&cape), 360, 480);
            image::imageops::overlay(&mut sheet, &im, 360 * i as i64, 0);
        }
        sheet.save(dir.join("hero-shots.png")).unwrap();
    }
}
