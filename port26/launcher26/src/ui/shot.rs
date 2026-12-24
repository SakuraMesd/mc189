//! `--shot <png> <страница>`: кадр окна без показа окна (сравнение с Cadance: launcher-jar --shot). Тот же код окна
//! (egui) рисует кадр, а треугольники egui закрашиваются здесь, на процессоре, — как это делает egui_glow
//! (цвет вершины × текстура, смешивание в готовой альфе в гамма-пространстве).
use eframe::egui::{self, epaint, Color32, Pos2, Rect, Vec2};
use image::RgbImage;
use std::collections::HashMap;

struct T {
    w: usize,
    h: usize,
    px: Vec<Color32>,
    nearest: bool,
}

fn apply(tex: &mut HashMap<egui::TextureId, T>, d: egui::TexturesDelta) {
    for (id, del) in d.set {
        let (w, h) = (del.image.width(), del.image.height());
        let px: Vec<Color32> = match &del.image {
            egui::ImageData::Color(c) => c.pixels.clone(),
            egui::ImageData::Font(f) => f.srgba_pixels(None).collect(),
        };
        let nearest = del.options.magnification == egui::TextureFilter::Nearest;
        match del.pos {
            None => {
                tex.insert(id, T { w, h, px, nearest });
            }
            Some([x0, y0]) => {
                if let Some(t) = tex.get_mut(&id) {
                    for y in 0..h {
                        for x in 0..w {
                            if x0 + x < t.w && y0 + y < t.h {
                                t.px[(y0 + y) * t.w + x0 + x] = px[y * w + x];
                            }
                        }
                    }
                }
            }
        }
    }
    for id in d.free {
        tex.remove(&id);
    }
}

fn sample(t: &T, u: f32, v: f32) -> [f32; 4] {
    let get = |x: i64, y: i64| {
        let c = t.px[(y.clamp(0, t.h as i64 - 1) as usize) * t.w + x.clamp(0, t.w as i64 - 1) as usize];
        [c.r() as f32, c.g() as f32, c.b() as f32, c.a() as f32]
    };
    let (x, y) = (u * t.w as f32 - 0.5, v * t.h as f32 - 0.5);
    if t.nearest {
        return get((u * t.w as f32).floor() as i64, (v * t.h as f32).floor() as i64);
    }
    let (x0, y0) = (x.floor(), y.floor());
    let (fx, fy) = (x - x0, y - y0);
    let (x0, y0) = (x0 as i64, y0 as i64);
    let (a, b, c, d) = (get(x0, y0), get(x0 + 1, y0), get(x0, y0 + 1), get(x0 + 1, y0 + 1));
    [0, 1, 2, 3].map(|i| (a[i] * (1. - fx) + b[i] * fx) * (1. - fy) + (c[i] * (1. - fx) + d[i] * fx) * fy)
}

/// Закрасить треугольники кадра в картинку w×h (фон bg).
fn raster(prims: &[epaint::ClippedPrimitive], tex: &HashMap<egui::TextureId, T>, w: usize, h: usize, bg: Color32) -> RgbImage {
    let mut px = vec![[bg.r() as f32 / 255., bg.g() as f32 / 255., bg.b() as f32 / 255., 1.]; w * h];
    for cp in prims {
        let epaint::Primitive::Mesh(m) = &cp.primitive else { continue };
        let Some(t) = tex.get(&m.texture_id) else { continue };
        let clip = cp.clip_rect.intersect(Rect::from_min_size(Pos2::ZERO, Vec2::new(w as f32, h as f32)));
        if clip.width() <= 0. || clip.height() <= 0. {
            continue;
        }
        for tri in m.indices.chunks_exact(3) {
            let mut v = [m.vertices[tri[0] as usize], m.vertices[tri[1] as usize], m.vertices[tri[2] as usize]];
            let area = (v[1].pos - v[0].pos).x * (v[2].pos - v[0].pos).y - (v[1].pos - v[0].pos).y * (v[2].pos - v[0].pos).x;
            if area.abs() < 1e-9 {
                continue;
            }
            if area < 0. {
                v.swap(1, 2);
            }
            let area = area.abs();
            let (mut lo, mut hi) = (v[0].pos, v[0].pos);
            for q in &v[1..] {
                lo = lo.min(q.pos);
                hi = hi.max(q.pos);
            }
            let x0 = lo.x.max(clip.min.x).floor().max(0.) as usize;
            let y0 = lo.y.max(clip.min.y).floor().max(0.) as usize;
            let x1 = (hi.x.min(clip.max.x).ceil() as usize).min(w);
            let y1 = (hi.y.min(clip.max.y).ceil() as usize).min(h);
            // ребро a→b: точка на самом ребре достаётся только одному из двух соседних треугольников
            let edge = |a: Pos2, b: Pos2, p: Pos2| -> Option<f32> {
                let e = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x);
                let (dx, dy) = (b.x - a.x, b.y - a.y);
                (e > 0. || (e == 0. && (dy < 0. || (dy == 0. && dx > 0.)))).then_some(e)
            };
            for y in y0..y1 {
                for x in x0..x1 {
                    let p = Pos2::new(x as f32 + 0.5, y as f32 + 0.5);
                    if !clip.contains(p) {
                        continue;
                    }
                    let (Some(w0), Some(w1), Some(w2)) = (edge(v[1].pos, v[2].pos, p), edge(v[2].pos, v[0].pos, p), edge(v[0].pos, v[1].pos, p)) else {
                        continue;
                    };
                    let (b0, b1, b2) = (w0 / area, w1 / area, w2 / area);
                    let u = v[0].uv.x * b0 + v[1].uv.x * b1 + v[2].uv.x * b2;
                    let vv = v[0].uv.y * b0 + v[1].uv.y * b1 + v[2].uv.y * b2;
                    let col = |i: usize| (v[0].color[i] as f32 * b0 + v[1].color[i] as f32 * b1 + v[2].color[i] as f32 * b2) / 255.;
                    let s = sample(t, u, vv);
                    let src = [0, 1, 2, 3].map(|i| col(i) * s[i] / 255.);
                    let d = &mut px[y * w + x];
                    for i in 0..4 {
                        d[i] = src[i] + d[i] * (1. - src[3]);
                    }
                }
            }
        }
    }
    let mut o = RgbImage::new(w as u32, h as u32);
    for (i, p) in o.pixels_mut().enumerate() {
        let d = px[i];
        *p = image::Rgb([0, 1, 2].map(|k| (d[k] * 255.).round().clamp(0., 255.) as u8));
    }
    o
}

/// Прогнать кадры окна (frames раз) и закрасить последний.
pub fn render(ctx: &egui::Context, frames: usize, mut ui: impl FnMut(&egui::Context)) -> RgbImage {
    let (w, h) = (super::look::W as usize, super::look::H as usize);
    let mut tex = HashMap::new();
    let mut last = None;
    for i in 0..frames {
        let input = egui::RawInput {
            screen_rect: Some(Rect::from_min_size(Pos2::ZERO, Vec2::new(w as f32, h as f32))),
            time: Some(i as f64 / 60.),
            focused: true,
            ..Default::default()
        };
        let out = ctx.run(input, |c| ui(c));
        apply(&mut tex, out.textures_delta);
        last = Some((out.shapes, out.pixels_per_point));
    }
    let (shapes, ppp) = last.unwrap();
    let prims = ctx.tessellate(shapes, ppp);
    raster(&prims, &tex, w, h, Color32::from_rgb(0x20, 0x20, 0x20))
}
