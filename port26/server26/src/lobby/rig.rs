//! Копия server/src/rig.rs (1.8.9) без правок по сути.
//! Модель Blockbench (.bbmodel) с костями и анимациями → «оснастка» для клиента (docs/LOBBY.md §7).
//!
//! В отличие от bbmesh.rs (сетка предмета, всё запечено в одну позу), здесь каждая группа — кость: её элементы
//! лежат в мировых координатах модели (пиксели, 16 = блок) с поворотом самого элемента, а поворот группы и
//! анимация применяются клиентом при отрисовке: кость = T(pivot)·Rz·Ry·Rx(поворот + анимация)·S·T(−pivot),
//! снаружи — родители. Кубы — как bbmesh.rs (углы граней и UV проверены в игре), меши — треугольники/четырёхугольники.
//! Анимация — ключевые кадры (linear, catmullrom, step); как в Blockbench, поворот кадра по X и Y и сдвиг по X
//! идут с обратным знаком (Animator.displayRotation / displayPosition).
//!
//! Результат — JSON (zlib при отправке):
//! { "v":1, "tex":[base64 PNG…], "bones":[{"n":имя,"p":родитель|−1,"o":[pivot],"r":[поворот]}],
//!   "tris":[[кость, текстура, (x y z u v)×3, nx ny nz]…], "anims":[{"n","loop":0|1|2,"len",
//!   "ch":[[кость, 0 поворот|1 сдвиг|2 масштаб, [[t, x, y, z, интерп 0|1|2]…]]…]}], "lo":[…], "hi":[…] }
use super::bbmesh::{apply, face_corners, has_texture, is_false, rot_matrix, tex_index, v3, v4, FACE_ORDER};
use serde_json::{json, Value};
use std::collections::HashMap;

/// Число из кадра анимации: число или строка с числом (molang не считаем — 0).
fn num(v: &Value) -> f64 {
    match v {
        Value::Number(n) => n.as_f64().unwrap_or(0.0),
        Value::String(s) => s.trim().parse().unwrap_or(0.0),
        _ => 0.0,
    }
}

fn r4(v: f64) -> f64 {
    let r = (v * 10000.0).round() / 10000.0;
    if r == 0.0 { 0.0 } else { r }
}

fn sub(a: [f64; 3], b: [f64; 3]) -> [f64; 3] {
    [a[0] - b[0], a[1] - b[1], a[2] - b[2]]
}

fn cross(a: [f64; 3], b: [f64; 3]) -> [f64; 3] {
    [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]]
}

fn dot(a: [f64; 3], b: [f64; 3]) -> f64 {
    a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}

fn norm(n: [f64; 3]) -> Option<[f64; 3]> {
    let l = dot(n, n).sqrt();
    (l > 1e-9).then(|| [n[0] / l, n[1] / l, n[2] / l])
}

struct Bone {
    name: String,
    parent: i64,
    origin: [f64; 3],
    rot: [f64; 3],
}

/// Порядок обхода четырёхугольника меша: вершины в файле не обязательно идут по кругу (как getSortedVertices
/// в Blockbench) — берём порядок, при котором оба треугольника (0,1,2) и (0,2,3) смотрят в одну сторону.
fn quad_order(p: &[[f64; 3]; 4]) -> [usize; 4] {
    for o in [[0, 1, 2, 3], [0, 1, 3, 2], [0, 2, 1, 3]] {
        let n1 = cross(sub(p[o[1]], p[o[0]]), sub(p[o[2]], p[o[0]]));
        let n2 = cross(sub(p[o[2]], p[o[0]]), sub(p[o[3]], p[o[0]]));
        if dot(n1, n2) > 0.0 {
            return o;
        }
    }
    [0, 1, 2, 3]
}

/// Файл старше формата 5.0: кадры анимации записаны по-старому (поворот X и Y, сдвиг X — с обратным знаком);
/// Blockbench 5 при открытии их переворачивает (js/formats/bbmodel.js), файлы 5.0+ хранят значения как показывает.
fn old_keyframes(m: &Value) -> bool {
    let v = m["meta"]["format_version"].as_str().or(m["meta"]["format"].as_str()).unwrap_or("0");
    let mut it = v.split('.').map(|p| p.trim().parse::<u32>().unwrap_or(0));
    (it.next().unwrap_or(0), it.next().unwrap_or(0)) < (5, 0)
}

pub fn convert(src: &[u8]) -> Result<Value, String> {
    let m: Value = serde_json::from_slice(src).map_err(|e| format!("не JSON: {e}"))?;
    let flip = old_keyframes(&m);
    let tw = m["resolution"]["width"].as_f64().filter(|v| *v > 0.0).unwrap_or(16.0);
    let th = m["resolution"]["height"].as_f64().filter(|v| *v > 0.0).unwrap_or(16.0);
    // текстуры: PNG внутри .bbmodel; свой размер UV у каждой (формат 5.0) или общий resolution
    let mut tex = Vec::new();
    let mut tex_uv = Vec::new();
    for t in m["textures"].as_array().into_iter().flatten() {
        let s = t["source"].as_str().unwrap_or("");
        let Some(b64) = s.strip_prefix("data:image/png;base64,") else {
            return Err("текстура не встроена в .bbmodel (сохраните с текстурами внутри)".into());
        };
        tex.push(b64.to_string());
        let uw = t["uv_width"].as_f64().filter(|v| *v > 0.0).unwrap_or(tw);
        let uh = t["uv_height"].as_f64().filter(|v| *v > 0.0).unwrap_or(th);
        tex_uv.push((uw, uh));
    }
    if tex.is_empty() {
        return Err("в модели нет текстур".into());
    }
    // группы: в формате 5.0 — отдельный список groups (в outliner только uuid), раньше — прямо в outliner
    let mut gdef: HashMap<String, Value> = HashMap::new();
    for g in m["groups"].as_array().into_iter().flatten() {
        if let Some(u) = g["uuid"].as_str() {
            gdef.insert(u.to_string(), g.clone());
        }
    }
    let mut bones: Vec<Bone> = Vec::new();
    let mut bone_of_group: HashMap<String, usize> = HashMap::new();
    let mut bone_of_el: HashMap<String, usize> = HashMap::new();
    let mut hidden_bone: Vec<bool> = Vec::new();
    fn walk(
        nodes: &Value,
        parent: Option<usize>,
        gdef: &HashMap<String, Value>,
        bones: &mut Vec<Bone>,
        hidden: &mut Vec<bool>,
        bog: &mut HashMap<String, usize>,
        boe: &mut HashMap<String, usize>,
        root: &mut Option<usize>,
    ) {
        for n in nodes.as_array().into_iter().flatten() {
            if let Some(el) = n.as_str() {
                let b = match parent {
                    Some(b) => b,
                    None => *root.get_or_insert_with(|| {
                        bones.push(Bone { name: "_root".into(), parent: -1, origin: [0.0; 3], rot: [0.0; 3] });
                        hidden.push(false);
                        bones.len() - 1
                    }),
                };
                boe.insert(el.to_string(), b);
                continue;
            }
            let uuid = n["uuid"].as_str().unwrap_or("").to_string();
            let g = gdef.get(&uuid).unwrap_or(n);
            let idx = bones.len();
            bones.push(Bone {
                name: g["name"].as_str().unwrap_or("bone").to_string(),
                parent: parent.map_or(-1, |p| p as i64),
                origin: v3(&g["origin"], 0.0),
                rot: v3(&g["rotation"], 0.0),
            });
            let ph = parent.is_some_and(|p| hidden[p]);
            // «visibility» — только видимость в редакторе Blockbench: ModelEngine/BetterModel такие части рисуют
            // (рога Лики с фермы скрыты в редакторе); не попадает в модель лишь «export: false»
            hidden.push(ph || is_false(&g["export"]));
            bog.insert(uuid, idx);
            walk(&n["children"], Some(idx), gdef, bones, hidden, bog, boe, root);
        }
    }
    let mut root = None;
    walk(&m["outliner"], None, &gdef, &mut bones, &mut hidden_bone, &mut bone_of_group, &mut bone_of_el, &mut root);

    let mut tris: Vec<Value> = Vec::new();
    let (mut lo, mut hi) = ([1e9f64; 3], [-1e9f64; 3]);
    let mut push = |bone: usize, ti: usize, p: [[f64; 3]; 3], uv: [(f64, f64); 3]| {
        let Some(n) = norm(cross(sub(p[1], p[0]), sub(p[2], p[0]))) else { return };
        let (uw, uh) = tex_uv[ti.min(tex_uv.len() - 1)];
        let mut t = vec![json!(bone), json!(ti)];
        for k in 0..3 {
            for i in 0..3 {
                lo[i] = lo[i].min(p[k][i]);
                hi[i] = hi[i].max(p[k][i]);
            }
            t.extend([r4(p[k][0]), r4(p[k][1]), r4(p[k][2]), r4(uv[k].0 / uw), r4(uv[k].1 / uh)].map(|v| json!(v)));
        }
        t.extend(n.map(|v| json!(r4(v))));
        tris.push(Value::Array(t));
    };
    for e in m["elements"].as_array().into_iter().flatten() {
        if is_false(&e["export"]) {
            continue;
        }
        let uuid = e["uuid"].as_str().unwrap_or("");
        let Some(&bone) = bone_of_el.get(uuid) else { continue };
        if hidden_bone[bone] {
            continue;
        }
        let origin = v3(&e["origin"], 0.0);
        let rm = rot_matrix(v3(&e["rotation"], 0.0));
        match e["type"].as_str().unwrap_or("cube") {
            "cube" => {
                let inf = e["inflate"].as_f64().unwrap_or(0.0);
                let (f, t) = (v3(&e["from"], 0.0), v3(&e["to"], 0.0));
                let f0 = [f[0] - inf, f[1] - inf, f[2] - inf];
                let t0 = [t[0] + inf, t[1] + inf, t[2] + inf];
                let Some(faces) = e["faces"].as_object() else { continue };
                for fname in FACE_ORDER {
                    let Some(face) = faces.get(fname) else { continue };
                    let Some(ti) = tex_index(face).filter(|_| has_texture(face)) else { continue };
                    if face.get("uv").is_none() || ti >= tex.len() {
                        continue;
                    }
                    let mut pts = [[0.0; 3]; 4];
                    for (k, c) in face_corners(fname).unwrap().iter().enumerate() {
                        let mut p = [0.0; 3];
                        for i in 0..3 {
                            p[i] = if c[i] == 0 { f0[i] } else { t0[i] };
                        }
                        pts[k] = apply(&rm, origin, p);
                    }
                    let uv = v4(&face["uv"]);
                    let uvc = [(uv[0], uv[1]), (uv[0], uv[3]), (uv[2], uv[3]), (uv[2], uv[1])];
                    let r = ((face["rotation"].as_f64().unwrap_or(0.0) as i64).div_euclid(90)).rem_euclid(4) as usize;
                    let q: Vec<(f64, f64)> = (0..4).map(|k| uvc[(k + r) % 4]).collect();
                    push(bone, ti, [pts[0], pts[1], pts[2]], [q[0], q[1], q[2]]);
                    push(bone, ti, [pts[0], pts[2], pts[3]], [q[0], q[2], q[3]]);
                }
            }
            "mesh" => {
                let verts = &e["vertices"];
                let Some(faces) = e["faces"].as_object() else { continue };
                for face in faces.values() {
                    let Some(ti) = tex_index(face).filter(|_| has_texture(face)) else { continue };
                    if ti >= tex.len() {
                        continue;
                    }
                    let ids: Vec<&str> = face["vertices"].as_array().into_iter().flatten().filter_map(Value::as_str).collect();
                    let mut p = Vec::new();
                    let mut uv = Vec::new();
                    for id in &ids {
                        let local = v3(&verts[*id], 0.0);
                        let world = [local[0] + origin[0], local[1] + origin[1], local[2] + origin[2]];
                        p.push(apply(&rm, origin, world));
                        let u = &face["uv"][*id];
                        uv.push((u.get(0).and_then(Value::as_f64).unwrap_or(0.0), u.get(1).and_then(Value::as_f64).unwrap_or(0.0)));
                    }
                    match p.len() {
                        3 => push(bone, ti, [p[0], p[1], p[2]], [uv[0], uv[1], uv[2]]),
                        4 => {
                            let o = quad_order(&[p[0], p[1], p[2], p[3]]);
                            push(bone, ti, [p[o[0]], p[o[1]], p[o[2]]], [uv[o[0]], uv[o[1]], uv[o[2]]]);
                            push(bone, ti, [p[o[0]], p[o[2]], p[o[3]]], [uv[o[0]], uv[o[2]], uv[o[3]]]);
                        }
                        n if n > 4 => {
                            for k in 1..n - 1 {
                                push(bone, ti, [p[0], p[k], p[k + 1]], [uv[0], uv[k], uv[k + 1]]);
                            }
                        }
                        _ => {}
                    }
                }
            }
            _ => {}
        }
    }
    if tris.is_empty() {
        return Err("в модели нет видимых граней с текстурой".into());
    }

    // анимации
    let name_to_bone: HashMap<&str, usize> = bones.iter().enumerate().map(|(i, b)| (b.name.as_str(), i)).collect();
    let mut anims = Vec::new();
    for a in m["animations"].as_array().into_iter().flatten() {
        let loop_mode = match a["loop"].as_str().unwrap_or("once") {
            "loop" => 1,
            "hold" => 2,
            _ => 0,
        };
        let mut chans = Vec::new();
        for (uuid, an) in a["animators"].as_object().into_iter().flatten() {
            if an["type"].as_str().is_some_and(|t| t != "bone") {
                continue;
            }
            let bone = bone_of_group.get(uuid).copied().or_else(|| an["name"].as_str().and_then(|n| name_to_bone.get(n).copied()));
            let Some(bone) = bone else { continue };
            for (ci, ch) in ["rotation", "position", "scale"].iter().enumerate() {
                let mut kf: Vec<(f64, [f64; 3], u8)> = an["keyframes"]
                    .as_array()
                    .into_iter()
                    .flatten()
                    .filter(|k| k["channel"].as_str() == Some(ch))
                    .map(|k| {
                        let d = &k["data_points"][0];
                        let mut v = [num(&d["x"]), num(&d["y"]), num(&d["z"])];
                        match ci {
                            0 if flip => {
                                v[0] = -v[0];
                                v[1] = -v[1];
                            }
                            1 if flip => v[0] = -v[0],
                            _ => {}
                        }
                        let it = match k["interpolation"].as_str().unwrap_or("linear") {
                            "catmullrom" => 1,
                            "step" => 2,
                            _ => 0,
                        };
                        (k["time"].as_f64().unwrap_or(0.0), v, it)
                    })
                    .collect();
                if kf.is_empty() {
                    continue;
                }
                kf.sort_by(|a, b| a.0.total_cmp(&b.0));
                let pts: Vec<Value> = kf.iter().map(|(t, v, it)| json!([r4(*t), r4(v[0]), r4(v[1]), r4(v[2]), it])).collect();
                chans.push(json!([bone, ci, pts]));
            }
        }
        anims.push(json!({ "n": a["name"].as_str().unwrap_or("anim"), "loop": loop_mode, "len": a["length"].as_f64().unwrap_or(0.0), "ch": chans }));
    }
    let bones_json: Vec<Value> = bones.iter().map(|b| json!({ "n": b.name, "p": b.parent, "o": b.origin, "r": b.rot })).collect();
    Ok(json!({ "v": 1, "tex": tex, "bones": bones_json, "tris": tris, "anims": anims, "lo": lo, "hi": hi }))
}

#[cfg(test)]
mod tests {
    use super::*;

    const CUBE: &str = r#"{"meta":{"format_version":"5.0","model_format":"free","box_uv":false},"resolution":{"width":16,"height":16},
      "elements":[{"name":"c","type":"cube","from":[0,0,0],"to":[2,2,2],"origin":[0,0,0],"uuid":"e1",
        "faces":{"north":{"uv":[0,0,2,2],"texture":0},"up":{"uv":[2,0,4,2],"texture":0}}},
        {"name":"m","type":"mesh","origin":[0,0,0],"rotation":[0,0,0],"uuid":"e2","vertices":{"a":[0,0,0],"b":[1,0,0],"c":[1,1,0],"d":[0,1,0]},
        "faces":{"f":{"vertices":["a","b","d","c"],"uv":{"a":[0,0],"b":[1,0],"c":[1,1],"d":[0,1]},"texture":0}}}],
      "groups":[{"uuid":"g1","name":"body","origin":[0,8,0],"rotation":[10,0,0]}],
      "outliner":[{"uuid":"g1","children":["e1","e2"]}],
      "textures":[{"source":"data:image/png;base64,iVBORw0KGgo="}],
      "animations":[{"name":"idle","loop":"loop","length":2,"animators":{"g1":{"name":"body","type":"bone","keyframes":[
        {"channel":"rotation","data_points":[{"x":"5","y":"2","z":"1"}],"time":1,"interpolation":"catmullrom"},
        {"channel":"rotation","data_points":[{"x":0,"y":0,"z":0}],"time":0,"interpolation":"linear"}]}}}]}"#;

    #[test]
    fn cube_mesh_bones_anims() {
        let r = convert(CUBE.as_bytes()).unwrap();
        assert_eq!(r["bones"][0]["n"], "body");
        assert_eq!(r["bones"][0]["r"][0], 10.0);
        // куб: 2 грани × 2 треугольника; меш-квадрат (вершины не по кругу) — 2 треугольника
        assert_eq!(r["tris"].as_array().unwrap().len(), 6);
        let a = &r["anims"][0];
        assert_eq!(a["loop"], 1);
        let pts = &a["ch"][0][2];
        assert_eq!(pts[0][0], 0.0, "кадры по времени");
        // формат 5.0: кадры как в Blockbench (js/formats/bbmodel.js: переворот только у файлов < 5.0)
        assert_eq!(pts[1][1], 5.0, "поворот X кадра — как в файле");
        assert_eq!(pts[1][2], 2.0, "поворот Y кадра — как в файле");
        assert_eq!(pts[1][3], 1.0, "поворот Z — как есть");
        assert_eq!(pts[1][4], 1, "catmullrom");
        // старый файл (4.10): X и Y поворота с обратным знаком, Z как есть
        let old = convert(CUBE.replace("\"format_version\":\"5.0\"", "\"format_version\":\"4.10\"").as_bytes()).unwrap();
        let op = &old["anims"][0]["ch"][0][2];
        assert_eq!((op[1][1].as_f64(), op[1][2].as_f64(), op[1][3].as_f64()), (Some(-5.0), Some(-2.0), Some(1.0)));
    }

    #[test]
    fn version_compare() {
        let v = |s: &str| old_keyframes(&json!({"meta": {"format_version": s}}));
        assert!(v("4.10") && v("4.5") && v("3.6") && !v("5.0") && !v("5.1") && !v("10.0"));
    }

    /// Образцы с этого ПК (если есть): конвертируются, в выводе — сводка. Записывает JSON для проверки отрисовки.
    #[test]
    fn sample_models() {
        // любой файл: MC189_RIG_IN=<путь .bbmodel> MC189_RIG_OUT=<папка> → <папка>/<имя>.rig.json
        if let (Ok(inp), Ok(out)) = (std::env::var("MC189_RIG_IN"), std::env::var("MC189_RIG_OUT")) {
            let p = std::path::Path::new(&inp);
            let r = convert(&std::fs::read(p).unwrap()).unwrap();
            println!("{inp}: костей {}, треугольников {}, анимаций {}", r["bones"].as_array().unwrap().len(), r["tris"].as_array().unwrap().len(), r["anims"].as_array().unwrap().len());
            std::fs::write(format!("{out}/{}.rig.json", p.file_stem().unwrap().to_string_lossy()), r.to_string()).unwrap();
        }
        let root = std::path::Path::new("../../blockbench_live/models");
        for f in ["нпс/Девушка с нимбом.bbmodel", "kitty_girl/kitty_girl.bbmodel"] {
            let Ok(src) = std::fs::read(root.join(f)) else { continue };
            let r = convert(&src).unwrap();
            println!("{f}: костей {}, треугольников {}, анимаций {}", r["bones"].as_array().unwrap().len(), r["tris"].as_array().unwrap().len(), r["anims"].as_array().unwrap().len());
            if let Ok(out) = std::env::var("MC189_RIG_OUT") {
                let name = if f.starts_with("kitty") { "kitty" } else { "halo" };
                std::fs::write(format!("{out}/{name}.rig.json"), r.to_string()).unwrap();
            }
        }
    }

    #[test]
    fn unordered_mesh_quad_is_not_bow_tie() {
        // a b d c — порядок «бабочкой»: треугольники должны покрыть квадрат, а не скреститься
        let p = [[0.0, 0.0, 0.0], [1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [1.0, 1.0, 0.0]];
        let o = quad_order(&p);
        let n1 = cross(sub(p[o[1]], p[o[0]]), sub(p[o[2]], p[o[0]]));
        let n2 = cross(sub(p[o[2]], p[o[0]]), sub(p[o[3]], p[o[0]]));
        assert!(dot(n1, n2) > 0.0);
    }
}
