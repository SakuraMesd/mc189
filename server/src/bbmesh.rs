//! Модель Blockbench (.bbmodel) → сетка предмета: Rust-порт tools/bbmodel_to_blocks.py (функция convert).
//! Формат результата — как loader/res/mc189_bb/<id>.json: четырёхугольники `[текстура, (x y z u v)×4, nx ny nz]`
//! в долях блока, рамка `bounds`; текстуры — PNG из .bbmodel (base64 внутри). docs/ITEMS-V1.md §7.
//! Повороты — как в Blockbench (Эйлер ZYX), элемент вокруг своей точки, затем группы наружу; грани, целиком
//! закрытые снаружи другими непрозрачными кубами без поворотов, выбрасываются (как в Python-версии).
use flate2::read::ZlibDecoder;
use serde_json::Value;
use std::collections::{HashMap, HashSet};
use std::io::Read;

pub struct Mesh {
    /// [текстура, (x y z u v)×4, nx ny nz]
    pub quads: Vec<Vec<f64>>,
    pub lo: [f64; 3],
    pub hi: [f64; 3],
    /// PNG текстур по порядку
    pub textures: Vec<Vec<u8>>,
    /// раздел display из .bbmodel или null
    pub display: Value,
}

/// Порядок граней, в котором их пишет Blockbench (и обходит Python-версия по порядку ключей JSON).
pub(crate) const FACE_ORDER: [&str; 6] = ["north", "east", "south", "west", "up", "down"];

/// вершины грани в порядке игры (EnumFaceDirection 1.8)
pub(crate) fn face_corners(f: &str) -> Option<[[u8; 3]; 4]> {
    Some(match f {
        "down" => [[0, 0, 1], [0, 0, 0], [1, 0, 0], [1, 0, 1]],
        "up" => [[0, 1, 0], [0, 1, 1], [1, 1, 1], [1, 1, 0]],
        "north" => [[1, 1, 0], [1, 0, 0], [0, 0, 0], [0, 1, 0]],
        "south" => [[0, 1, 1], [0, 0, 1], [1, 0, 1], [1, 1, 1]],
        "west" => [[0, 1, 0], [0, 0, 0], [0, 0, 1], [0, 1, 1]],
        "east" => [[1, 1, 1], [1, 0, 1], [1, 0, 0], [1, 1, 0]],
        _ => return None,
    })
}

/// ось и знак грани
fn axis(f: &str) -> Option<(usize, i32)> {
    Some(match f {
        "west" => (0, -1),
        "east" => (0, 1),
        "down" => (1, -1),
        "up" => (1, 1),
        "north" => (2, -1),
        "south" => (2, 1),
        _ => return None,
    })
}

pub(crate) type M3 = [[f64; 3]; 3];

/// Эйлер ZYX как в three.js/Blockbench: M = Rz·Ry·Rx.
pub(crate) fn rot_matrix(r: [f64; 3]) -> M3 {
    let (x, y, z) = (r[0].to_radians(), r[1].to_radians(), r[2].to_radians());
    let (cx, sx, cy, sy, cz, sz) = (x.cos(), x.sin(), y.cos(), y.sin(), z.cos(), z.sin());
    let rx = [[1.0, 0.0, 0.0], [0.0, cx, -sx], [0.0, sx, cx]];
    let ry = [[cy, 0.0, sy], [0.0, 1.0, 0.0], [-sy, 0.0, cy]];
    let rz = [[cz, -sz, 0.0], [sz, cz, 0.0], [0.0, 0.0, 1.0]];
    mul(&mul(&rz, &ry), &rx)
}

fn mul(a: &M3, b: &M3) -> M3 {
    let mut m = [[0.0; 3]; 3];
    for i in 0..3 {
        for j in 0..3 {
            m[i][j] = (0..3).map(|k| a[i][k] * b[k][j]).sum();
        }
    }
    m
}

pub(crate) fn apply(m: &M3, o: [f64; 3], p: [f64; 3]) -> [f64; 3] {
    let d = [p[0] - o[0], p[1] - o[1], p[2] - o[2]];
    let mut r = [0.0; 3];
    for i in 0..3 {
        r[i] = (0..3).map(|k| m[i][k] * d[k]).sum::<f64>() + o[i];
    }
    r
}

pub(crate) fn v3(v: &Value, def: f64) -> [f64; 3] {
    let a = |i: usize| v.get(i).and_then(Value::as_f64).unwrap_or(def);
    if v.is_array() {
        [a(0), a(1), a(2)]
    } else {
        [def; 3]
    }
}

pub(crate) fn nonzero(v: &Value) -> bool {
    v.as_array().is_some_and(|a| a.iter().any(|x| x.as_f64().is_some_and(|f| f != 0.0)))
}

/// uuid элемента → группы от внутренней к внешней.
fn parents(outliner: &Value) -> HashMap<String, Vec<String>> {
    fn walk(nodes: &Value, chain: &[String], out: &mut HashMap<String, Vec<String>>) {
        for n in nodes.as_array().into_iter().flatten() {
            if let Some(s) = n.as_str() {
                out.insert(s.to_string(), chain.to_vec());
            } else {
                let mut c = vec![n["uuid"].as_str().unwrap_or("").to_string()];
                c.extend_from_slice(chain);
                walk(&n["children"], &c, out);
            }
        }
    }
    let mut out = HashMap::new();
    walk(outliner, &[], &mut out);
    out
}

pub(crate) fn is_false(v: &Value) -> bool {
    v == &Value::Bool(false)
}

/// номер текстуры грани (число или строка с числом); None — без текстуры
pub(crate) fn tex_index(face: &Value) -> Option<usize> {
    match &face["texture"] {
        Value::Number(n) => n.as_u64().map(|v| v as usize).or_else(|| n.as_f64().map(|f| f as usize)),
        Value::String(s) => s.parse().ok(),
        _ => None,
    }
}

pub(crate) fn has_texture(face: &Value) -> bool {
    !face.get("texture").map_or(true, Value::is_null)
}

// ---------- PNG: только альфа-канал (для «непрозрачна ли область UV») ----------

pub struct Alpha {
    pub w: usize,
    pub h: usize,
    pub a: Vec<u8>,
}

/// Альфа каждого пикселя PNG (8/16 бит, все типы цвета, без чересстрочности). None — не разобрать.
pub fn png_alpha(png: &[u8]) -> Option<Alpha> {
    if png.len() < 8 || &png[..8] != b"\x89PNG\r\n\x1a\n" {
        return None;
    }
    let (mut pos, mut idat, mut ihdr, mut trns) = (8usize, Vec::new(), None, None::<Vec<u8>>);
    while pos + 8 <= png.len() {
        let n = u32::from_be_bytes(png[pos..pos + 4].try_into().ok()?) as usize;
        let t = &png[pos + 4..pos + 8];
        let d = png.get(pos + 8..pos + 8 + n)?;
        match t {
            b"IHDR" => ihdr = Some(d.to_vec()),
            b"IDAT" => idat.extend_from_slice(d),
            b"tRNS" => trns = Some(d.to_vec()),
            b"IEND" => break,
            _ => {}
        }
        pos += 12 + n;
    }
    let ih = ihdr?;
    let w = u32::from_be_bytes(ih[0..4].try_into().ok()?) as usize;
    let h = u32::from_be_bytes(ih[4..8].try_into().ok()?) as usize;
    let (depth, ctype, interlace) = (ih[8] as usize, ih[9], ih[12]);
    if interlace != 0 || w == 0 || h == 0 || w * h > 16 * 1024 * 1024 {
        return None;
    }
    let ch = match ctype {
        0 => 1,
        2 => 3,
        3 => 1,
        4 => 2,
        6 => 4,
        _ => return None,
    };
    let bpp_bits = ch * depth;
    let stride = (w * bpp_bits + 7) / 8;
    let bpp = (bpp_bits + 7) / 8;
    let mut raw = Vec::new();
    ZlibDecoder::new(&idat[..]).read_to_end(&mut raw).ok()?;
    if raw.len() < h * (stride + 1) {
        return None;
    }
    let mut prev = vec![0u8; stride];
    let mut a = Vec::with_capacity(w * h);
    for y in 0..h {
        let f = raw[y * (stride + 1)];
        let mut line = raw[y * (stride + 1) + 1..(y + 1) * (stride + 1)].to_vec();
        for x in 0..stride {
            let l = if x >= bpp { line[x - bpp] } else { 0 };
            let u = prev[x];
            let ul = if x >= bpp { prev[x - bpp] } else { 0 };
            line[x] = match f {
                0 => line[x],
                1 => line[x].wrapping_add(l),
                2 => line[x].wrapping_add(u),
                3 => line[x].wrapping_add(((l as u16 + u as u16) / 2) as u8),
                4 => {
                    let p = l as i16 + u as i16 - ul as i16;
                    let (pa, pb, pc) = ((p - l as i16).abs(), (p - u as i16).abs(), (p - ul as i16).abs());
                    line[x].wrapping_add(if pa <= pb && pa <= pc { l } else if pb <= pc { u } else { ul })
                }
                _ => return None,
            };
        }
        for x in 0..w {
            let sample = |c: usize| -> u16 {
                // c-й канал пикселя x (значение в исходной разрядности)
                let bit = (x * ch + c) * depth;
                match depth {
                    8 => line[bit / 8] as u16,
                    16 => u16::from_be_bytes([line[bit / 8], line[bit / 8 + 1]]),
                    _ => ((line[bit / 8] >> (8 - depth - bit % 8)) & ((1 << depth) - 1) as u8) as u16,
                }
            };
            let alpha = match ctype {
                6 => (sample(3) >> (depth - 8).min(8)) as u8,
                4 => (sample(1) >> (depth - 8).min(8)) as u8,
                3 => trns.as_ref().and_then(|t| t.get(sample(0) as usize).copied()).unwrap_or(255),
                0 => match &trns {
                    Some(t) if t.len() >= 2 && u16::from_be_bytes([t[0], t[1]]) == sample(0) => 0,
                    _ => 255,
                },
                _ => match &trns {
                    Some(t) if t.len() >= 6 && (0..3).all(|c| u16::from_be_bytes([t[2 * c], t[2 * c + 1]]) == sample(c)) => 0,
                    _ => 255,
                },
            };
            a.push(alpha);
        }
        prev = line;
    }
    Some(Alpha { w, h, a })
}

/// Область UV грани на текстуре без прозрачных пикселей (как opaque_uv в Python: PIL crop, за краем — прозрачно).
fn opaque_uv(img: Option<&Alpha>, face: &Value, tw: f64, th: f64) -> bool {
    let Some(img) = img else { return false };
    let uv = v4(&face["uv"]);
    let (sx, sy) = (img.w as f64 / tw, img.h as f64 / th);
    let (x1, x2) = sorted(uv[0] * sx, uv[2] * sx);
    let (y1, y2) = sorted(uv[1] * sy, uv[3] * sy);
    let (x1, y1) = (x1.floor() as i64, y1.floor() as i64);
    let (x2, y2) = ((x1 + 1).max(x2.ceil() as i64), (y1 + 1).max(y2.ceil() as i64));
    let (x2, y2) = (x2.min(img.w as i64), y2.min(img.h as i64));
    if x2 <= x1 || y2 <= y1 {
        return false;
    }
    for y in y1..y2 {
        for x in x1..x2 {
            if x < 0 || y < 0 || img.a[y as usize * img.w + x as usize] != 255 {
                return false;
            }
        }
    }
    true
}

pub(crate) fn v4(v: &Value) -> [f64; 4] {
    let a = |i: usize| v.get(i).and_then(Value::as_f64).unwrap_or(0.0);
    [a(0), a(1), a(2), a(3)]
}

fn sorted(a: f64, b: f64) -> (f64, f64) {
    if a <= b { (a, b) } else { (b, a) }
}

/// Прямоугольник (a1, b1, a2, b2) целиком покрыт объединением rects (точно, сжатием координат).
fn covered(rect: [f64; 4], rects: &[[f64; 4]]) -> bool {
    let [a1, b1, a2, b2] = rect;
    let rs: Vec<[f64; 4]> = rects
        .iter()
        .map(|r| [a1.max(r[0]), b1.max(r[1]), a2.min(r[2]), b2.min(r[3])])
        .filter(|r| r[2] > r[0] + 1e-9 && r[3] > r[1] + 1e-9)
        .collect();
    if rs.is_empty() {
        return false;
    }
    let mut xs: Vec<f64> = vec![a1, a2];
    let mut ys: Vec<f64> = vec![b1, b2];
    for r in &rs {
        xs.extend([r[0], r[2]]);
        ys.extend([r[1], r[3]]);
    }
    xs.sort_by(|a, b| a.partial_cmp(b).unwrap());
    xs.dedup();
    ys.sort_by(|a, b| a.partial_cmp(b).unwrap());
    ys.dedup();
    for i in 0..xs.len() - 1 {
        if xs[i + 1] - xs[i] < 1e-9 {
            continue;
        }
        let cx = (xs[i] + xs[i + 1]) / 2.0;
        for j in 0..ys.len() - 1 {
            if ys[j + 1] - ys[j] < 1e-9 {
                continue;
            }
            let cy = (ys[j] + ys[j + 1]) / 2.0;
            if !rs.iter().any(|r| r[0] <= cx && cx <= r[2] && r[1] <= cy && cy <= r[3]) {
                return false;
            }
        }
    }
    true
}

fn group_hidden(groups: &HashMap<String, &Value>, g: &[String]) -> bool {
    g.iter().any(|u| groups.get(u).is_some_and(|gr| is_false(&gr["visibility"]) || is_false(&gr["export"])))
}

/// (индекс элемента, грань) — грани, закрытые снаружи другими непрозрачными кубами без поворотов.
fn hidden_faces(
    els: &[Value],
    chain: &HashMap<String, Vec<String>>,
    groups: &HashMap<String, &Value>,
    images: &HashMap<usize, Alpha>,
    tw: f64,
    th: f64,
) -> HashSet<(usize, &'static str)> {
    let empty = Vec::new();
    let chain_of = |e: &Value| chain.get(e["uuid"].as_str().unwrap_or("")).unwrap_or(&empty);
    let mut boxes: Vec<Option<([f64; 3], [f64; 3])>> = Vec::new();
    for e in els {
        if e["type"].as_str().unwrap_or("cube") != "cube" {
            boxes.push(None);
            continue;
        }
        let g = chain_of(e);
        if nonzero(&e["rotation"]) || g.iter().any(|u| groups.get(u).is_some_and(|gr| nonzero(&gr["rotation"]))) {
            boxes.push(None);
            continue;
        }
        let inf = e["inflate"].as_f64().unwrap_or(0.0);
        let (f, t) = (v3(&e["from"], 0.0), v3(&e["to"], 0.0));
        boxes.push(Some(([f[0] - inf, f[1] - inf, f[2] - inf], [t[0] + inf, t[1] + inf, t[2] + inf])));
    }
    let mut occ = Vec::new();
    for (idx, e) in els.iter().enumerate() {
        let Some(b) = boxes[idx] else { continue };
        if is_false(&e["export"]) || is_false(&e["visibility"]) || group_hidden(groups, chain_of(e)) {
            continue;
        }
        if (0..3).any(|i| b.1[i] - b.0[i] < 1e-6) {
            continue; // плоскость — не тело
        }
        let faces = &e["faces"];
        let ok = ["west", "east", "down", "up", "north", "south"].iter().all(|fname| {
            let f = &faces[*fname];
            f.is_object() && has_texture(f) && f.get("uv").is_some() && opaque_uv(tex_index(f).and_then(|i| images.get(&i)), f, tw, th)
        });
        if ok {
            occ.push((idx, b));
        }
    }
    let mut out = HashSet::new();
    for (idx, e) in els.iter().enumerate() {
        let Some((f0, t0)) = boxes[idx] else { continue };
        let Some(faces) = e["faces"].as_object() else { continue };
        for fname in FACE_ORDER {
            if !faces.contains_key(fname) {
                continue;
            }
            let (ax, sg) = axis(fname).unwrap();
            let plane = if sg > 0 { t0[ax] } else { f0[ax] };
            let o: Vec<usize> = (0..3).filter(|&i| i != ax).collect();
            let (o0, o1) = (o[0], o[1]);
            let mut rects = Vec::new();
            for &(j, (lo, hi)) in &occ {
                if j != idx
                    && lo[ax] - 1e-6 <= plane
                    && plane <= hi[ax] + 1e-6
                    && ((sg > 0 && hi[ax] > plane + 1e-6) || (sg < 0 && lo[ax] < plane - 1e-6))
                {
                    rects.push([lo[o0], lo[o1], hi[o0], hi[o1]]);
                }
            }
            if covered([f0[o0], f0[o1], t0[o0], t0[o1]], &rects) {
                out.insert((idx, fname));
            }
        }
    }
    out
}

fn round(v: f64, d: i32) -> f64 {
    let k = 10f64.powi(d);
    (v * k).round() / k
}

// ---------- порядок граней: serde_json::Value хранит ключи по алфавиту, а Python обходит их в порядке файла ----------

struct FaceOrder(Vec<String>);
struct Elem(Vec<String>);
struct Model(Vec<Vec<String>>);

macro_rules! map_visitor {
    ($t:ident, $v:ident, $what:expr, |$a:ident| $body:block) => {
        struct $v;
        impl<'de> serde::de::Visitor<'de> for $v {
            type Value = $t;
            fn expecting(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
                f.write_str($what)
            }
            fn visit_map<A: serde::de::MapAccess<'de>>(self, mut $a: A) -> Result<$t, A::Error> $body
        }
        impl<'de> serde::Deserialize<'de> for $t {
            fn deserialize<D: serde::Deserializer<'de>>(d: D) -> Result<Self, D::Error> {
                d.deserialize_map($v)
            }
        }
    };
}

map_visitor!(FaceOrder, FaceOrderV, "грани", |a| {
    let mut v = Vec::new();
    while let Some(k) = a.next_key::<String>()? {
        a.next_value::<serde::de::IgnoredAny>()?;
        v.push(k);
    }
    Ok(FaceOrder(v))
});
map_visitor!(Elem, ElemV, "элемент", |a| {
    let mut v = Vec::new();
    while let Some(k) = a.next_key::<String>()? {
        if k == "faces" {
            v = a.next_value::<Option<FaceOrder>>()?.map_or(Vec::new(), |f| f.0);
        } else {
            a.next_value::<serde::de::IgnoredAny>()?;
        }
    }
    Ok(Elem(v))
});
map_visitor!(Model, ModelV, "модель", |a| {
    let mut v = Vec::new();
    while let Some(k) = a.next_key::<String>()? {
        if k == "elements" {
            v = a.next_value::<Vec<Elem>>()?.into_iter().map(|e| e.0).collect();
        } else {
            a.next_value::<serde::de::IgnoredAny>()?;
        }
    }
    Ok(Model(v))
});

/// Разобрать .bbmodel и испечь сетку.
pub fn convert(src: &[u8]) -> Result<Mesh, String> {
    let m: Value = serde_json::from_slice(src).map_err(|e| format!("не JSON: {e}"))?;
    let orders = serde_json::from_slice::<Model>(src).map(|m| m.0).unwrap_or_default();
    let free = m["meta"]["model_format"].as_str() != Some("java_block");
    let shift = if free { 8.0 } else { 0.0 };
    let mut groups: HashMap<String, &Value> = HashMap::new();
    for g in m["groups"].as_array().into_iter().flatten() {
        if let Some(u) = g["uuid"].as_str() {
            groups.insert(u.to_string(), g);
        }
    }
    let chain = parents(&m["outliner"]);
    let tw = m["resolution"]["width"].as_f64().filter(|v| *v > 0.0).ok_or("нет resolution.width")?;
    let th = m["resolution"]["height"].as_f64().filter(|v| *v > 0.0).ok_or("нет resolution.height")?;
    let mut textures = Vec::new();
    let mut images = HashMap::new();
    for (i, t) in m["textures"].as_array().into_iter().flatten().enumerate() {
        let s = t["source"].as_str().unwrap_or("");
        let Some(b64) = s.strip_prefix("data:image/png;base64,") else {
            return Err("текстура не встроена в .bbmodel".into());
        };
        let png = b64_decode(b64).ok_or("плохой base64 текстуры")?;
        if let Some(a) = png_alpha(&png) {
            images.insert(i, a);
        }
        textures.push(png);
    }
    let empty_els = Vec::new();
    let els = m["elements"].as_array().unwrap_or(&empty_els);
    let hidden = hidden_faces(els, &chain, &groups, &images, tw, th);
    let (mut quads, mut lo, mut hi) = (Vec::new(), [1e9f64; 3], [-1e9f64; 3]);
    let empty = Vec::new();
    for (idx, e) in els.iter().enumerate() {
        if e["type"].as_str().unwrap_or("cube") != "cube" || is_false(&e["export"]) || is_false(&e["visibility"]) {
            continue;
        }
        let g = chain.get(e["uuid"].as_str().unwrap_or("")).unwrap_or(&empty);
        if group_hidden(&groups, g) {
            continue;
        }
        let inf = e["inflate"].as_f64().unwrap_or(0.0);
        let (f, t) = (v3(&e["from"], 0.0), v3(&e["to"], 0.0));
        let f0 = [f[0] - inf, f[1] - inf, f[2] - inf];
        let t0 = [t[0] + inf, t[1] + inf, t[2] + inf];
        let mut steps = vec![(rot_matrix(v3(&e["rotation"], 0.0)), v3(&e["origin"], 0.0))];
        for u in g {
            if let Some(gr) = groups.get(u) {
                if nonzero(&gr["rotation"]) {
                    steps.push((rot_matrix(v3(&gr["rotation"], 0.0)), v3(&gr["origin"], 0.0)));
                }
            }
        }
        let Some(faces) = e["faces"].as_object() else { continue };
        let order: Vec<&str> = match orders.get(idx) {
            Some(o) if o.len() == faces.len() => o.iter().map(String::as_str).collect(),
            _ => FACE_ORDER.to_vec(),
        };
        for fname in order {
            let Some(face) = faces.get(fname) else { continue };
            let fname: &'static str = match FACE_ORDER.iter().find(|f| **f == fname) {
                Some(f) => f,
                None => continue,
            };
            let Some(ti) = tex_index(face).filter(|_| has_texture(face)) else { continue };
            if face.get("uv").is_none() || hidden.contains(&(idx, fname)) {
                continue;
            }
            let corners = face_corners(fname).unwrap();
            let mut pts = Vec::with_capacity(4);
            for c in corners {
                let mut p = [0.0; 3];
                for i in 0..3 {
                    p[i] = if c[i] == 0 { f0[i] } else { t0[i] };
                }
                for (mtx, o) in &steps {
                    p = apply(mtx, *o, p);
                }
                pts.push([p[0] + shift, p[1], p[2] + shift]);
            }
            let a = [pts[1][0] - pts[0][0], pts[1][1] - pts[0][1], pts[1][2] - pts[0][2]];
            let b = [pts[3][0] - pts[0][0], pts[3][1] - pts[0][1], pts[3][2] - pts[0][2]];
            let n = [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]];
            let ln = (n[0] * n[0] + n[1] * n[1] + n[2] * n[2]).sqrt();
            if ln < 1e-9 {
                continue;
            }
            let uv = v4(&face["uv"]);
            let uvc = [(uv[0], uv[1]), (uv[0], uv[3]), (uv[2], uv[3]), (uv[2], uv[1])];
            let r = ((face["rotation"].as_f64().unwrap_or(0.0) as i64).div_euclid(90)).rem_euclid(4) as usize;
            let mut q = vec![ti as f64];
            for (k, p) in pts.iter().enumerate() {
                let (u, v) = uvc[(k + r) % 4];
                q.extend([round(p[0] / 16.0, 5), round(p[1] / 16.0, 5), round(p[2] / 16.0, 5), round(u / tw, 5), round(v / th, 5)]);
                for i in 0..3 {
                    lo[i] = lo[i].min(p[i]);
                    hi[i] = hi[i].max(p[i]);
                }
            }
            q.extend(n.iter().map(|v| round(v / ln, 4)));
            quads.push(q);
        }
    }
    Ok(Mesh {
        quads,
        lo: lo.map(|v| v / 16.0),
        hi: hi.map(|v| v / 16.0),
        textures,
        display: m.get("display").cloned().unwrap_or(Value::Null),
    })
}

/// Сетка в JSON как у mc189_bb/<id>.json (tex — имена текстур).
pub fn mesh_json(mesh: &Mesh, tex_names: &[String]) -> Value {
    let quads: Vec<Value> = mesh
        .quads
        .iter()
        .map(|q| {
            let mut v: Vec<Value> = vec![Value::from(q[0] as u64)];
            v.extend(q[1..].iter().map(|f| num(*f)));
            Value::Array(v)
        })
        .collect();
    serde_json::json!({
        "tex": tex_names,
        "quads": quads,
        "bounds": [mesh.lo.iter().map(|v| num(*v)).collect::<Vec<_>>(), mesh.hi.iter().map(|v| num(*v)).collect::<Vec<_>>()],
        "display": mesh.display,
    })
}

/// Число в JSON: целые без «.0» не нужны — пишем как f64 (клиент читает числа).
fn num(f: f64) -> Value {
    serde_json::Number::from_f64(if f == 0.0 { 0.0 } else { f }).map(Value::Number).unwrap_or(Value::from(0))
}

// ---------- base64 ----------

const B64: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

pub fn b64_encode(d: &[u8]) -> String {
    let mut s = String::with_capacity((d.len() + 2) / 3 * 4);
    for c in d.chunks(3) {
        let n = (c[0] as u32) << 16 | (*c.get(1).unwrap_or(&0) as u32) << 8 | *c.get(2).unwrap_or(&0) as u32;
        for i in 0..4 {
            if i <= c.len() {
                s.push(B64[(n >> (18 - 6 * i) & 63) as usize] as char);
            } else {
                s.push('=');
            }
        }
    }
    s
}

pub fn b64_decode(s: &str) -> Option<Vec<u8>> {
    let mut out = Vec::with_capacity(s.len() * 3 / 4);
    let (mut acc, mut bits) = (0u32, 0u32);
    for ch in s.bytes() {
        let v = match ch {
            b'A'..=b'Z' => ch - b'A',
            b'a'..=b'z' => ch - b'a' + 26,
            b'0'..=b'9' => ch - b'0' + 52,
            b'+' | b'-' => 62,
            b'/' | b'_' => 63,
            b'=' | b'\n' | b'\r' | b' ' => continue,
            _ => return None,
        } as u32;
        acc = acc << 6 | v;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push((acc >> bits) as u8);
            acc &= (1 << bits) - 1;
        }
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base64_roundtrip() {
        for d in [&b""[..], b"a", b"ab", b"abc", b"abcd", b"\x00\xff\x10\x80"] {
            assert_eq!(b64_decode(&b64_encode(d)).unwrap(), d);
        }
        assert_eq!(b64_encode(b"Man"), "TWFu");
        assert_eq!(b64_encode(b"Ma"), "TWE=");
    }

    /// Совпадение с Python-версией (tools/bbmodel_to_blocks.py): модели из models/bbmodel/blocks.txt против
    /// loader/res/mc189_bb/<id>.json — квады и рамка с точностью 1e-4.
    #[test]
    fn same_as_python() {
        let root = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("..");
        let list = std::fs::read_to_string(root.join("models/bbmodel/blocks.txt")).unwrap();
        let mut checked = 0;
        for line in list.lines().map(str::trim).filter(|l| !l.is_empty() && !l.starts_with('#')) {
            let p: Vec<&str> = line.split(';').collect();
            let (rel, id) = (p[0], p[1]);
            let Ok(src) = std::fs::read(root.join("models/bbmodel").join(rel)) else { continue };
            let Ok(want) = std::fs::read(root.join("loader/res/mc189_bb").join(format!("{id}.json"))) else { continue };
            let want: Value = serde_json::from_slice(&want).unwrap();
            let mesh = convert(&src).unwrap_or_else(|e| panic!("{rel}: {e}"));
            let wq = want["quads"].as_array().unwrap();
            assert_eq!(mesh.quads.len(), wq.len(), "{id}: число квадов");
            for (k, (a, b)) in mesh.quads.iter().zip(wq).enumerate() {
                let b = b.as_array().unwrap();
                assert_eq!(a.len(), b.len(), "{id}: квад {k}");
                for (i, (x, y)) in a.iter().zip(b).enumerate() {
                    let y = y.as_f64().unwrap();
                    assert!((x - y).abs() <= 1e-4, "{id}: квад {k} поле {i}: {x} против {y}");
                }
            }
            for (i, side) in [&mesh.lo, &mesh.hi].iter().enumerate() {
                for c in 0..3 {
                    let y = want["bounds"][i][c].as_f64().unwrap();
                    assert!((side[c] - y).abs() <= 1e-4, "{id}: bounds");
                }
            }
            assert_eq!(mesh.textures.len(), want["tex"].as_array().unwrap().len());
            checked += 1;
        }
        assert!(checked >= 1, "ни одной модели не проверено");
        println!("bbmesh = Python: моделей {checked}");
    }

    #[test]
    fn png_alpha_rgba() {
        // 2×1 RGBA: непрозрачный и прозрачный пиксель
        let raw = [0u8, 255, 0, 0, 255, 0, 0, 0, 0];
        let mut z = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::default());
        std::io::Write::write_all(&mut z, &raw).unwrap();
        let idat = z.finish().unwrap();
        let mut png = b"\x89PNG\r\n\x1a\n".to_vec();
        let chunk = |png: &mut Vec<u8>, t: &[u8], d: &[u8]| {
            png.extend((d.len() as u32).to_be_bytes());
            png.extend(t);
            png.extend(d);
            png.extend([0u8; 4]);
        };
        chunk(&mut png, b"IHDR", &[0, 0, 0, 2, 0, 0, 0, 1, 8, 6, 0, 0, 0]);
        chunk(&mut png, b"IDAT", &idat);
        chunk(&mut png, b"IEND", &[]);
        let a = png_alpha(&png).unwrap();
        assert_eq!((a.w, a.h, a.a.clone()), (2, 1, vec![255, 0]));
    }
}
