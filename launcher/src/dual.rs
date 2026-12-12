//! Режимы на настоящей 26.3 в том же окне (docs/DUAL.md): 1.8.9 и 26.3 (Fabric) в одном процессе.
//! Окно (jar LWJGL 2 с нашими Display/Mouse/Keyboard на SDL), его часть на LWJGL 3 и наш мод для Fabric — внутри
//! загрузчика (mc189/dual/lw2.jar, lw3.jar, honoka-dual.jar): приходят с обновлением клиента.
//! Тот же порядок — в launcher-jar OneWindow.java.
use super::{download_all, get_json, log, rules_allow, status, str_of, Job, Paths, Res, Shared, MANIFEST};
use serde_json::Value;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};

pub const V21: &str = "26.3";
/// Fabric для 26.3 (meta.fabricmc.net v2/versions/loader/26.3/0.20.1/profile/json): путь в maven.fabricmc.net и sha1
const FABRIC: [(&str, &str); 7] = [
    ("org/ow2/asm/asm/9.10.1/asm-9.10.1.jar", "ada2141c0cc52ee8f5c48cd5fa4ce0e794f22236"),
    ("org/ow2/asm/asm-analysis/9.10.1/asm-analysis-9.10.1.jar", "8d49f14d51f632cb1d87c88d1ceaf50db0d8af1b"),
    ("org/ow2/asm/asm-commons/9.10.1/asm-commons-9.10.1.jar", "4229e4c55fd8e01c23f9fe9884075cc628aacc50"),
    ("org/ow2/asm/asm-tree/9.10.1/asm-tree-9.10.1.jar", "e244332a17564c1d1572449399a842de35881be2"),
    ("org/ow2/asm/asm-util/9.10.1/asm-util-9.10.1.jar", "7bb9d450e8d4cbf9f9e04096c44bbfe7fba80b15"),
    ("net/fabricmc/sponge-mixin/0.17.5+mixin.0.8.7/sponge-mixin-0.17.5+mixin.0.8.7.jar", "0cef8519a91129d0c21fa03bb9378f0e8ca810e5"),
    ("net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar", "7c7f9831e9f27b303d5d08decb5f4258a9f03296"),
];

/// Ставить ли: нужна Java 21+; CADANCE_DUAL=0 — выключить.
pub fn wanted(java_major: u32) -> bool {
    java_major >= 21 && std::env::var("CADANCE_DUAL").as_deref() != Ok("0")
}

fn lw2(paths: &Paths) -> PathBuf {
    paths.libs().join("mc189").join("lwjgl2-onewindow.jar")
}

fn lw3(paths: &Paths) -> PathBuf {
    paths.libs().join("mc189").join("onewindow-lw3.jar")
}

pub fn conf(paths: &Paths) -> PathBuf {
    paths.root.join("onewindow.txt")
}

fn zip_file(jar: &Path, name: &str) -> Res<Vec<u8>> {
    let f = std::fs::File::open(jar).map_err(|e| format!("{}: {e}", jar.display()))?;
    let mut z = zip::ZipArchive::new(f).map_err(|e| e.to_string())?;
    let mut e = z.by_name(name).map_err(|_| format!("в загрузчике нет {name} (старый загрузчик)"))?;
    let mut b = Vec::new();
    e.read_to_end(&mut b).map_err(|e| e.to_string())?;
    Ok(b)
}

/// LWJGL 2 с нашими окном, мышью и клавиатурой: всё из оригинала, кроме них, плюс наш jar.
fn merge(src: &Path, own: &[u8], dst: &Path) -> Res<()> {
    let part = dst.with_extension("part");
    {
        let out = std::fs::File::create(&part).map_err(|e| e.to_string())?;
        let mut w = zip::ZipWriter::new(std::io::BufWriter::new(out));
        let opt = zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
        let replaced = |n: &str| {
            ["org/lwjgl/opengl/Display", "org/lwjgl/input/Mouse", "org/lwjgl/input/Keyboard"]
                .iter()
                .any(|p| n == format!("{p}.class") || (n.starts_with(&format!("{p}$")) && n.ends_with(".class")))
        };
        let mut add = |z: &mut zip::ZipArchive<std::io::Cursor<Vec<u8>>>, base: bool| -> Res<()> {
            for i in 0..z.len() {
                let mut e = z.by_index(i).map_err(|e| e.to_string())?;
                let n = e.name().to_string();
                // у LWJGL 2 «запечатанный» jar — свои классы в нём иначе нельзя
                if e.is_dir() || n.starts_with("META-INF/") || (base && replaced(&n)) {
                    continue;
                }
                let mut b = Vec::new();
                e.read_to_end(&mut b).map_err(|e| e.to_string())?;
                w.start_file(n, opt).map_err(|e| e.to_string())?;
                w.write_all(&b).map_err(|e| e.to_string())?;
            }
            Ok(())
        };
        let a = std::fs::read(src).map_err(|e| format!("{}: {e}", src.display()))?;
        add(&mut zip::ZipArchive::new(std::io::Cursor::new(a)).map_err(|e| e.to_string())?, true)?;
        add(&mut zip::ZipArchive::new(std::io::Cursor::new(own.to_vec())).map_err(|e| e.to_string())?, false)?;
        w.finish().map_err(|e| e.to_string())?;
    }
    let _ = std::fs::remove_file(dst);
    std::fs::rename(&part, dst).map_err(|e| e.to_string())
}

/// Установить: окно, 1.21.11 и её ресурсы. Меняет LWJGL 2 в classpath 1.8.9 на наш; возвращает строки onewindow.txt.
pub fn install(p: &Shared, paths: &Paths, classpath: &mut [PathBuf]) -> Res<Vec<String>> {
    let at = classpath
        .iter()
        .rposition(|f| f.file_name().and_then(|n| n.to_str()).is_some_and(|n| n.starts_with("lwjgl-2.") && n.ends_with(".jar")))
        .ok_or("в описании 1.8.9 нет LWJGL 2")?;
    let src = classpath[at].clone();
    let own = zip_file(&paths.loader_jar(), "mc189/dual/lw2.jar")?;
    let l3 = zip_file(&paths.loader_jar(), "mc189/dual/lw3.jar")?;
    let modj = zip_file(&paths.loader_jar(), "mc189/dual/honoka-dual.jar")?;
    let mark = lw2(paths).with_extension("jar.src");
    let want = format!("{} {}", sha1_smol::Sha1::from(&own).digest(), std::fs::metadata(&src).map(|m| m.len()).unwrap_or(0));
    if !lw2(paths).is_file() || std::fs::read_to_string(&mark).ok().as_deref() != Some(want.as_str()) {
        std::fs::create_dir_all(lw2(paths).parent().unwrap()).map_err(|e| e.to_string())?;
        merge(&src, &own, &lw2(paths))?;
        std::fs::write(&mark, &want).map_err(|e| e.to_string())?;
    }
    if std::fs::read(lw3(paths)).ok().as_deref() != Some(l3.as_slice()) {
        std::fs::write(lw3(paths), &l3).map_err(|e| e.to_string())?;
    }

    status(p, format!("Minecraft {V21}: описание версии"));
    let dir = paths.root.join("versions").join(V21);
    let vj = dir.join(format!("{V21}.json"));
    let v: Value = match std::fs::read(&vj).ok().and_then(|b| serde_json::from_slice(&b).ok()) {
        Some(v) => v,
        None => {
            let man = get_json(MANIFEST)?;
            let url = man["versions"]
                .as_array()
                .and_then(|a| a.iter().find(|x| x["id"] == V21))
                .and_then(|x| x["url"].as_str())
                .ok_or(format!("в манифесте Mojang нет {V21}"))?
                .to_string();
            let v = get_json(&url)?;
            std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
            std::fs::write(&vj, serde_json::to_vec(&v).unwrap()).map_err(|e| e.to_string())?;
            v
        }
    };
    let jar = dir.join(format!("{V21}.jar"));
    let cl = &v["downloads"]["client"];
    let mut jobs = vec![Job { url: str_of(cl, "url")?.to_string(), path: jar.clone(), sha1: cl["sha1"].as_str().map(String::from), size: cl["size"].as_u64(), stamp: false }];
    let mut lines = vec![format!("lw3={}", lw3(paths).display())];
    for lib in v["libraries"].as_array().ok_or("нет libraries")? {
        if !rules_allow(lib) {
            continue;
        }
        let Some(a) = lib["downloads"].get("artifact").filter(|a| a.is_object()) else { continue };
        let rel = str_of(a, "path")?;
        if rel.ends_with("-arm64.jar") || rel.ends_with("-x86.jar") {
            continue;
        }
        let f = paths.libs().join(rel);
        jobs.push(Job { url: str_of(a, "url")?.to_string(), path: f.clone(), sha1: a["sha1"].as_str().map(String::from), size: a["size"].as_u64(), stamp: false });
        lines.push(format!("{}={}", if rel.starts_with("org/lwjgl/") { "lw3" } else { "game" }, f.display()));
    }
    lines.push(format!("game={}", jar.display()));
    for (rel, sha) in FABRIC {
        // Fabric: свой загрузчик классов; его jar — и в списке игры (Knot ищет себя там)
        let f = paths.libs().join(rel);
        jobs.push(Job { url: format!("https://maven.fabricmc.net/{rel}"), path: f.clone(), sha1: Some(sha.into()), size: None, stamp: false });
        lines.push(format!("fab={}", f.display()));
        lines.push(format!("game={}", f.display()));
    }
    download_all(p, &format!("Minecraft {V21} и Fabric"), jobs)?;

    status(p, format!("Ресурсы {V21}: индекс"));
    let ai = &v["assetIndex"];
    let id = str_of(ai, "id")?.to_string();
    let idx = paths.assets().join("indexes").join(format!("{id}.json"));
    let ij = Job { url: str_of(ai, "url")?.to_string(), path: idx.clone(), sha1: ai["sha1"].as_str().map(String::from), size: None, stamp: true };
    if !ij.ok() || !idx.exists() {
        ij.fetch()?;
    }
    let index: Value = serde_json::from_slice(&std::fs::read(&idx).map_err(|e| e.to_string())?).map_err(|e| e.to_string())?;
    let mut jobs = Vec::new();
    for (_, o) in index["objects"].as_object().ok_or("пустой индекс ресурсов")? {
        let h = str_of(o, "hash")?;
        jobs.push(Job {
            url: format!("https://resources.download.minecraft.net/{}/{h}", &h[..2]),
            path: paths.assets().join("objects").join(&h[..2]).join(h),
            sha1: Some(h.to_string()),
            size: o["size"].as_u64(),
            stamp: true,
        });
    }
    download_all(p, &format!("Ресурсы {V21}"), jobs)?;
    let g21 = paths.root.join(format!("game-{V21}"));
    std::fs::create_dir_all(g21.join("mods")).map_err(|e| e.to_string())?;
    let mj = g21.join("mods").join("honoka-dual.jar");
    if std::fs::read(&mj).ok().as_deref() != Some(modj.as_slice()) {
        std::fs::write(&mj, &modj).map_err(|e| e.to_string())?;
    }
    // ядро модов Fabric (tools/dual_mods.py): не скачались — без них (неполный набор Fabric не запустил бы)
    if let Err(e) = core_mods(p, paths, &g21) {
        log(p, format!("Моды Fabric для {V21} не скачались: {e} — режим без них"));
    }
    if let Err(e) = options(paths, &g21) {
        log(p, format!("options.txt для {V21}: {e}"));
    }
    if let Err(e) = pack_config(paths, &g21) {
        log(p, format!("Настройки модов для {V21}: {e}"));
    }
    for a in ["--version", V21, "--gameDir", &g21.display().to_string(), "--assetsDir", &paths.assets().display().to_string(), "--assetIndex", &id, "--accessToken", "0", "--versionType", "release"] {
        lines.push(format!("arg={a}"));
    }
    classpath[at] = lw2(paths); // только когда всё на месте: иначе обычный LWJGL 2
    Ok(lines)
}

/// Свои моды в game-26.3/mods: список из загрузчика (mc189/dual/mods.json), качаем с Modrinth; что прежде ставили
/// мы, а в списке больше нет, — убрать (список своих — .cadance-mods.txt). Моды игрока не трогаем.
fn core_mods(p: &Shared, paths: &Paths, g21: &Path) -> Res<()> {
    let dir = g21.join("mods");
    let mark = dir.join(".cadance-mods.txt");
    let old: Vec<String> = std::fs::read_to_string(&mark).unwrap_or_default().lines().map(str::to_string).filter(|s| !s.is_empty()).collect();
    let list: Value = match zip_file(&paths.loader_jar(), "mc189/dual/mods.json") {
        Ok(b) => serde_json::from_slice(&b).map_err(|e| e.to_string())?,
        Err(_) => serde_json::json!({ "mods": [] }),
    };
    // указание авторов модов — игроку рядом с игрой (в самой игре — Mod Menu)
    if let Some(c) = list["credits"].as_str() {
        let _ = std::fs::write(g21.join("МОДЫ-АВТОРЫ.txt"), c);
    }
    let mut want = Vec::new();
    let mut jobs = Vec::new();
    for m in list["mods"].as_array().into_iter().flatten() {
        let file = str_of(m, "file")?;
        if file.contains(['/', '\\']) || file.starts_with('.') {
            return Err(format!("mods.json: странное имя {file}"));
        }
        want.push(file.to_string());
        jobs.push(Job { url: str_of(m, "url")?.to_string(), path: dir.join(file), sha1: m["sha1"].as_str().map(String::from), size: m["size"].as_u64(), stamp: false });
    }
    let drop = |names: &[String]| {
        for n in names {
            let _ = std::fs::remove_file(dir.join(n));
        }
    };
    drop(&old.iter().filter(|n| !want.contains(n)).cloned().collect::<Vec<_>>());
    std::fs::write(&mark, want.join("\n")).map_err(|e| e.to_string())?;
    if let Err(e) = download_all(p, &format!("Моды Fabric для {V21}"), jobs) {
        drop(&want);
        let _ = std::fs::remove_file(&mark);
        return Err(e);
    }
    Ok(())
}

/// Ключи options.txt, которые остаются нашими поверх настроек сборки (окно общее — только OpenGL; язык, приветствия).
const OWN_KEYS: [&str; 8] = ["lang", "onboardAccessibility", "joinedFirstServer", "skipMultiplayerWarning", "tutorialStep", "preferredGraphicsBackend", "mouseSensitivity", "fov"];

/// Настройки сборки модов (mc189/dual/config.zip, tools/dual_pack.py): config/** — в game-26.3/config, options.txt —
/// поверх своего (кроме OWN_KEYS). Один раз на каждую новую сборку (метка .cadance-config — sha1 архива).
fn pack_config(paths: &Paths, g21: &Path) -> Res<()> {
    let Ok(zip) = zip_file(&paths.loader_jar(), "mc189/dual/config.zip") else { return Ok(()) };
    let mark = g21.join(".cadance-config");
    let sum = sha1_smol::Sha1::from(&zip).digest().to_string();
    if std::fs::read_to_string(&mark).ok().as_deref() == Some(sum.as_str()) {
        return Ok(());
    }
    let mut z = zip::ZipArchive::new(std::io::Cursor::new(zip)).map_err(|e| e.to_string())?;
    let mut pack_opts = None;
    for i in 0..z.len() {
        let mut e = z.by_index(i).map_err(|e| e.to_string())?;
        let name = e.name().replace('\\', "/");
        if e.is_dir() || name.contains("..") || name.starts_with('/') {
            continue;
        }
        let mut b = Vec::new();
        e.read_to_end(&mut b).map_err(|e| e.to_string())?;
        if name == "options.txt" {
            pack_opts = Some(String::from_utf8_lossy(&b).to_string());
        } else if name.starts_with("config/") {
            let dst = g21.join(&name);
            if let Some(d) = dst.parent() {
                std::fs::create_dir_all(d).map_err(|e| e.to_string())?;
            }
            std::fs::write(&dst, &b).map_err(|e| e.to_string())?;
        }
    }
    if let Some(po) = pack_opts {
        let own = std::fs::read_to_string(g21.join("options.txt")).unwrap_or_default();
        let key = |l: &str| l.split(':').next().unwrap_or("").to_string();
        let mut out: Vec<String> = po.lines().filter(|l| !OWN_KEYS.contains(&key(l).as_str())).map(str::to_string).collect();
        out.extend(own.lines().filter(|l| OWN_KEYS.contains(&key(l).as_str())).map(str::to_string));
        if !out.iter().any(|l| key(l) == "preferredGraphicsBackend") {
            out.push("preferredGraphicsBackend:\"opengl\"".into());
        }
        std::fs::write(g21.join("options.txt"), out.join("\n") + "\n").map_err(|e| e.to_string())?;
    }
    std::fs::write(&mark, sum).map_err(|e| e.to_string())
}

/// Первый запуск 26.3: без приветственных экранов, язык, чувствительность и угол обзора — как в 1.8.9.
fn options(paths: &Paths, g21: &Path) -> Res<()> {
    let f = g21.join("options.txt");
    if f.is_file() {
        return Ok(());
    }
    let (mut lang, mut sens, mut fov) = ("ru_ru".to_string(), None, None);
    if let Ok(t) = std::fs::read_to_string(paths.game().join("options.txt")) {
        for l in t.lines() {
            if let Some(v) = l.strip_prefix("lang:") {
                lang = v.trim().to_lowercase();
            } else if let Some(v) = l.strip_prefix("mouseSensitivity:") {
                sens = Some(v.trim().to_string());
            } else if let Some(v) = l.strip_prefix("fov:") {
                fov = Some(v.trim().to_string());
            }
        }
    }
    let mut s = format!("lang:{lang}\nonboardAccessibility:false\njoinedFirstServer:true\nskipMultiplayerWarning:true\ntutorialStep:none\nrealmsNotifications:false\nnarrator:0\nrenderDistance:8\nsimulationDistance:6\npreferredGraphicsBackend:\"opengl\"\n");
    if let Some(v) = sens {
        s += &format!("mouseSensitivity:{v}\n");
    }
    if let Some(v) = fov {
        s += &format!("fov:{v}\n");
    }
    std::fs::write(&f, s).map_err(|e| e.to_string())
}

/// Память ПК, МБ (0 — не узнать).
#[cfg(windows)]
fn physical_mb() -> u64 {
    #[repr(C)]
    struct Mem {
        len: u32,
        load: u32,
        total: u64,
        rest: [u64; 6],
    }
    extern "system" {
        fn GlobalMemoryStatusEx(m: *mut Mem) -> i32;
    }
    let mut m = Mem { len: std::mem::size_of::<Mem>() as u32, load: 0, total: 0, rest: [0; 6] };
    // SAFETY: структура MEMORYSTATUSEX нужного размера, len заполнен
    if unsafe { GlobalMemoryStatusEx(&mut m) } != 0 { m.total >> 20 } else { 0 }
}

#[cfg(not(windows))]
fn physical_mb() -> u64 {
    0
}

/// Потолок памяти двух игр: выбор игрока, но не меньше половины памяти ПК (от 3 до 8 ГБ).
fn heap_mb(chosen: u32, physical: u64) -> u32 {
    let half = if physical == 0 { 4096 } else { (physical / 2).clamp(3072, 8000) as u32 };
    chosen.max(half)
}

/// На 4 ядрах (8 потоках) и меньше ZGC отнимает их у игры — там G1, как у обычных лаунчеров.
fn g1(chosen: &str, threads: usize) -> bool {
    chosen == "g1" || threads <= 8
}

/// Память, сборщик и окно для двух игр в одном процессе (замеры — docs/DUAL.md «Скорость в игре»). Мягкий предел
/// (SoftMaxHeapSize) не ставить: оказавшись ниже живых данных двух игр, он заставляет ZGC собирать без остановки.
pub fn flags(c: &mut std::process::Command, paths: &Paths, ram_mb: u32, gc: &str) {
    c.arg(format!("-Xmx{}M", heap_mb(ram_mb, physical_mb()))).arg("-Xms1536M");
    c.arg(format!("-Dmc189.dual.conf={}", conf(paths).display()));
    if g1(gc, std::thread::available_parallelism().map_or(4, |n| n.get())) {
        c.arg("-XX:+UseG1GC");
    } else {
        c.arg("-XX:+UseZGC").arg("-XX:-ZUncommit");
    }
}

pub fn write_conf(paths: &Paths, lines: &[String], nick: &str, uuid: &str) {
    let mut s = lines.join("\n");
    s += &format!("\narg=--username\narg={nick}\narg=--uuid\narg={uuid}\n");
    let _ = std::fs::write(conf(paths), s);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn memory_and_gc() {
        assert_eq!(heap_mb(2048, 16384), 8000); // умолчание лаунчера на 16 ГБ
        assert_eq!(heap_mb(2048, 8192), 4096);
        assert_eq!(heap_mb(2048, 4096), 3072);
        assert_eq!(heap_mb(10240, 32768), 10240); // выбор игрока больше — его
        assert_eq!(heap_mb(2048, 0), 4096);
        #[cfg(windows)]
        assert!(physical_mb() > 1024);
        assert!(g1("zgc", 8) && g1("g1", 32) && !g1("zgc", 12));
    }

    /// Склейка LWJGL 2: свои Display/Mouse/Keyboard вместо оригинальных, подписи META-INF выброшены.
    #[test]
    fn merge_replaces_classes() {
        let dir = std::env::temp_dir().join(format!("dual-merge-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let mk = |files: &[(&str, &[u8])]| {
            let mut w = zip::ZipWriter::new(std::io::Cursor::new(Vec::new()));
            for (n, b) in files {
                w.start_file(*n, zip::write::SimpleFileOptions::default()).unwrap();
                w.write_all(b).unwrap();
            }
            w.finish().unwrap().into_inner()
        };
        let src = dir.join("lwjgl-2.9.4.jar");
        std::fs::write(&src, mk(&[("org/lwjgl/opengl/Display.class", b"old"), ("org/lwjgl/opengl/Display$1.class", b"old1"), ("org/lwjgl/opengl/GL11.class", b"gl"), ("META-INF/MANIFEST.MF", b"Sealed: true")])).unwrap();
        let own = mk(&[("org/lwjgl/opengl/Display.class", b"new"), ("mc189/dual/Switch.class", b"sw")]);
        let dst = dir.join("out.jar");
        merge(&src, &own, &dst).unwrap();
        let mut z = zip::ZipArchive::new(std::fs::File::open(&dst).unwrap()).unwrap();
        let mut read = |n: &str| {
            let mut b = Vec::new();
            z.by_name(n).ok().map(|mut e| {
                e.read_to_end(&mut b).unwrap();
                b
            })
        };
        assert_eq!(read("org/lwjgl/opengl/Display.class").as_deref(), Some(&b"new"[..]));
        assert_eq!(read("org/lwjgl/opengl/GL11.class").as_deref(), Some(&b"gl"[..]));
        assert!(read("org/lwjgl/opengl/Display$1.class").is_none());
        assert!(read("META-INF/MANIFEST.MF").is_none());
        assert!(read("mc189/dual/Switch.class").is_some());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
