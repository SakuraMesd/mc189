//! mc189-proxy — прокси MC189, как Velocity (docs/BRIDGE.md): игроки заходят на один адрес, прокси ведёт каждого на
//! сервер режима (SAO, «Хамелеон»…). Переход между режимами — переподключением: сервер шлёт клиенту MC189|Transfer,
//! клиент отвечает прокси MC189|Go <режим> и заходит заново на тот же адрес — прокси помнит, куда его вести (30 с).
//!
//!   mc189-proxy [proxy.json]
//!
//! Пакеты игры прокси не разбирает: только рамки (длина) — чтобы поймать MC189|Go от клиента и сжатие при входе.
//! Серверам режимов передаёт настоящий адрес игрока строкой PROXY v1 (у них MC189_PROXY_PROTOCOL=1).
use anyhow::{bail, Context, Result};
use serde::Deserialize;
use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};

#[derive(Deserialize, Clone, Debug)]
pub struct Listen {
    /// адрес для игроков, например 0.0.0.0:25591
    pub addr: String,
    /// куда вести по умолчанию (имя из servers или "hub")
    #[serde(default = "hub_name")]
    pub default: String,
}

fn hub_name() -> String {
    "hub".into()
}

#[derive(Deserialize, Clone, Debug)]
pub struct Cfg {
    pub listen: Vec<Listen>,
    /// имя режима → адрес сервера (127.0.0.1:25691)
    pub servers: HashMap<String, String>,
    /// главный сервер: куда /hub и куда, если нужный недоступен
    pub hub: String,
    /// слать серверам строку PROXY v1 с адресом игрока
    #[serde(default = "yes")]
    pub proxy_protocol: bool,
    /// одновременных соединений с одного адреса
    #[serde(default = "per_ip")]
    pub max_per_ip: usize,
}

fn yes() -> bool {
    true
}
fn per_ip() -> usize {
    8
}

impl Cfg {
    pub fn check(&self) -> Result<()> {
        if self.listen.is_empty() {
            bail!("нет listen");
        }
        if !self.servers.contains_key(&self.hub) {
            bail!("hub «{}» нет в servers", self.hub);
        }
        for l in &self.listen {
            if self.resolve(&l.default).is_none() {
                bail!("listen {}: default «{}» нет в servers", l.addr, l.default);
            }
        }
        Ok(())
    }
    /// имя режима (или "hub") → (имя, адрес)
    pub fn resolve(&self, id: &str) -> Option<(String, String)> {
        let id = if id == "hub" { self.hub.as_str() } else { id };
        self.servers.get(id).map(|a| (id.to_string(), a.clone()))
    }
}

/// Общее: куда вести игрока при следующем входе, кто где, сколько соединений с адреса.
#[derive(Default)]
pub struct State {
    /// ник → (режим, адрес игрока, когда): переход берёт только вход того же ника с того же адреса
    pending: Mutex<HashMap<String, (String, IpAddr, Instant)>>,
    pub online: Mutex<HashMap<String, String>>,
    per_ip: Mutex<HashMap<IpAddr, usize>>,
}

const PENDING_TTL: Duration = Duration::from_secs(30);

impl State {
    pub fn go(&self, name: &str, ip: IpAddr, id: &str) {
        self.pending.lock().unwrap().insert(name.to_lowercase(), (id.to_string(), ip, Instant::now()));
    }
    pub fn take(&self, name: &str, ip: IpAddr) -> Option<String> {
        let mut p = self.pending.lock().unwrap();
        p.retain(|_, (_, _, t)| t.elapsed() < PENDING_TTL);
        let k = name.to_lowercase();
        // чужой адрес — не трогать (и не съедать заказ хозяина)
        if p.get(&k).is_some_and(|(_, a, _)| *a == ip) {
            p.remove(&k).map(|(id, _, _)| id)
        } else {
            None
        }
    }
}

// ---------- рамки протокола ----------

fn varint(b: &[u8]) -> Option<(i32, usize)> {
    let mut v: u32 = 0;
    for (i, &x) in b.iter().take(5).enumerate() {
        v |= ((x & 0x7F) as u32) << (7 * i);
        if x & 0x80 == 0 {
            return Some((v as i32, i + 1));
        }
    }
    None
}

fn put_varint(out: &mut Vec<u8>, v: i32) {
    let mut v = v as u32;
    loop {
        let b = (v & 0x7F) as u8;
        v >>= 7;
        if v == 0 {
            out.push(b);
            return;
        }
        out.push(b | 0x80);
    }
}

fn string(b: &[u8], max: usize) -> Option<(String, usize)> {
    let (n, k) = varint(b)?;
    let n = n as usize;
    if n > max * 4 || b.len() < k + n {
        return None;
    }
    let s = std::str::from_utf8(&b[k..k + n]).ok()?.to_string();
    Some((s, k + n))
}

/// Рамка целиком (длина + тело) и тело отдельно. Пусто — соединение закрыто.
async fn read_frame<R: AsyncRead + Unpin>(r: &mut R, max: usize) -> Result<Option<(Vec<u8>, usize)>> {
    let mut head = Vec::with_capacity(5);
    let mut len: u32 = 0;
    for i in 0..5 {
        let mut b = [0u8; 1];
        if r.read(&mut b).await? == 0 {
            if i == 0 {
                return Ok(None);
            }
            bail!("обрыв посреди длины");
        }
        head.push(b[0]);
        len |= ((b[0] & 0x7F) as u32) << (7 * i);
        if b[0] & 0x80 == 0 {
            let len = len as usize;
            if len == 0 || len > max {
                bail!("плохая длина пакета {len}");
            }
            let hl = head.len();
            head.resize(hl + len, 0);
            r.read_exact(&mut head[hl..]).await?;
            return Ok(Some((head, hl)));
        }
    }
    bail!("длина пакета длиннее 5 байт")
}

fn frame(body: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(body.len() + 5);
    put_varint(&mut out, body.len() as i32);
    out.extend_from_slice(body);
    out
}

/// Тело пакета без сжатия (id + данные) из тела рамки; None — пакет сжат (большой, не наш).
fn plain(body: &[u8], compressed: bool) -> Option<&[u8]> {
    if !compressed {
        return Some(body);
    }
    let (dl, k) = varint(body)?;
    (dl == 0).then(|| &body[k..])
}

/// Пакет «отключить» при входе (до сжатия): JSON текста.
fn login_kick(text: &str) -> Vec<u8> {
    let mut b = Vec::new();
    put_varint(&mut b, 0);
    let j = serde_json::json!({ "text": text }).to_string();
    put_varint(&mut b, j.len() as i32);
    b.extend_from_slice(j.as_bytes());
    frame(&b)
}

/// MC189|Go <режим> от клиента (play, 0x17): имя режима.
fn go_target(p: &[u8]) -> Option<String> {
    let (id, k) = varint(p)?;
    if id != 0x17 {
        return None;
    }
    let (ch, n) = string(&p[k..], 20)?;
    if ch != "MC189|Go" {
        return None;
    }
    let s = std::str::from_utf8(&p[k + n..]).ok()?.trim().to_lowercase();
    (!s.is_empty() && s.len() <= 32 && s.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-' || b == b'_')).then_some(s)
}

fn valid_name(n: &str) -> bool {
    (1..=16).contains(&n.len()) && n.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
}

// ---------- соединение ----------

struct IpSlot {
    st: Arc<State>,
    ip: IpAddr,
}

impl Drop for IpSlot {
    fn drop(&mut self) {
        let mut m = self.st.per_ip.lock().unwrap();
        if let Some(n) = m.get_mut(&self.ip) {
            *n -= 1;
            if *n == 0 {
                m.remove(&self.ip);
            }
        }
    }
}

async fn connect(addr: &str) -> Result<TcpStream> {
    let s = tokio::time::timeout(Duration::from_secs(3), TcpStream::connect(addr)).await.context("сервер не отвечает")??;
    s.set_nodelay(true)?;
    Ok(s)
}

fn proxy_line(peer: SocketAddr, local: SocketAddr) -> Vec<u8> {
    let fam = if peer.is_ipv4() { "TCP4" } else { "TCP6" };
    let (pi, li) = match (peer.ip(), local.ip()) {
        (IpAddr::V4(a), IpAddr::V4(b)) => (a.to_string(), b.to_string()),
        (a, b) => (a.to_string(), b.to_string()),
    };
    format!("PROXY {fam} {pi} {li} {} {}\r\n", peer.port(), local.port()).into_bytes()
}

async fn client(mut c: TcpStream, peer: SocketAddr, local: SocketAddr, lis: Listen, cfg: Arc<Cfg>, st: Arc<State>) -> Result<()> {
    c.set_nodelay(true)?;
    // рукопожатие и имя — за 5 с, иначе это не игрок
    let t = Duration::from_secs(5);
    let Some((hs, hl)) = tokio::time::timeout(t, read_frame(&mut c, 1024)).await.context("нет рукопожатия")?? else { return Ok(()) };
    let b = &hs[hl..];
    let (id, mut k) = varint(b).context("рукопожатие")?;
    if id != 0 {
        bail!("не рукопожатие");
    }
    let (_proto, n) = varint(&b[k..]).context("рукопожатие")?;
    k += n;
    let (_host, n) = string(&b[k..], 255).context("рукопожатие: адрес")?;
    k += n + 2;
    let (next, _) = varint(b.get(k..).unwrap_or(&[])).context("рукопожатие: состояние")?;
    let pl = if cfg.proxy_protocol { proxy_line(peer, local) } else { Vec::new() };
    if next == 1 {
        // список серверов: как у сервера по умолчанию
        let (_, addr) = cfg.resolve(&lis.default).context("нет сервера по умолчанию")?;
        let mut s = connect(&addr).await?;
        s.write_all(&pl).await?;
        s.write_all(&hs).await?;
        let _ = tokio::time::timeout(Duration::from_secs(10), tokio::io::copy_bidirectional(&mut c, &mut s)).await;
        return Ok(());
    }
    if next != 2 {
        bail!("неизвестное состояние {next}");
    }
    let Some((ls, ll)) = tokio::time::timeout(t, read_frame(&mut c, 256)).await.context("нет входа")?? else { return Ok(()) };
    let lb = &ls[ll..];
    let (lid, k) = varint(lb).context("вход")?;
    let (name, _) = string(&lb[k..], 16).context("вход: ник")?;
    if lid != 0 || !valid_name(&name) {
        c.write_all(&login_kick("Неверный ник")).await?;
        return Ok(());
    }
    // куда: заказанный переход или режим этого адреса; недоступен — главный
    let want = st.take(&name, peer.ip()).unwrap_or_else(|| lis.default.clone());
    let mut tries = vec![cfg.resolve(&want).unwrap_or_else(|| cfg.resolve("hub").unwrap())];
    if tries[0].0 != cfg.hub {
        tries.push(cfg.resolve("hub").unwrap());
    }
    let mut back = None;
    for (sid, addr) in &tries {
        match connect(addr).await {
            Ok(s) => {
                back = Some((sid.clone(), s));
                break;
            }
            Err(e) => println!("{name} {}: сервер {sid} ({addr}) недоступен: {e}", peer.ip()),
        }
    }
    let Some((sid, mut s)) = back else {
        c.write_all(&login_kick("§cСервер режима сейчас недоступен. Попробуй через минуту.")).await?;
        return Ok(());
    };
    if sid != want && want != "hub" {
        println!("{name}: «{want}» недоступен — на {sid}");
    }
    println!("{name} {} → {sid}", peer.ip());
    s.write_all(&pl).await?;
    s.write_all(&hs).await?;
    s.write_all(&ls).await?;
    st.online.lock().unwrap().insert(name.clone(), sid.clone());

    let (cr, mut cw) = c.into_split();
    let (sr, mut sw) = s.into_split();
    // буфер: длину рамки читаем по байту — без него это был бы системный вызов на байт
    let (mut cr, mut sr) = (BufReader::with_capacity(1 << 16, cr), BufReader::with_capacity(1 << 16, sr));
    let comp = Arc::new(AtomicBool::new(false));
    // вход принят сервером (успех входа): до этого MC189|Go не принимаем — ник ещё никем не подтверждён
    let joined = Arc::new(AtomicBool::new(false));
    // сервер → клиент: при входе разбираем рамки (сжатие, успех входа), потом просто копируем
    let (comp2, joined2) = (comp.clone(), joined.clone());
    let down = tokio::spawn(async move {
        let r: Result<()> = async {
            loop {
                let Some((f, hl)) = read_frame(&mut sr, 2 << 20).await? else { return Ok(()) };
                cw.write_all(&f).await?;
                let compressed = comp2.load(Ordering::Relaxed);
                let Some(p) = plain(&f[hl..], compressed) else { continue };
                match varint(p) {
                    Some((0x03, k)) if !compressed => {
                        if varint(&p[k..]).is_some_and(|(th, _)| th >= 0) {
                            comp2.store(true, Ordering::Relaxed);
                        }
                    }
                    Some((0x02, _)) => {
                        joined2.store(true, Ordering::Relaxed);
                        break; // вход принят — дальше без разбора
                    }
                    Some((0x00, _)) => break, // отказ
                    _ => {}
                }
            }
            tokio::io::copy(&mut sr, &mut cw).await?;
            Ok(())
        }
        .await;
        let _ = cw.shutdown().await;
        r
    });
    // клиент → сервер: ловим MC189|Go (не пересылаем), остальное — как есть
    let up: Result<()> = async {
        loop {
            let Some((f, hl)) = read_frame(&mut cr, 2 << 20).await? else { return Ok(()) };
            let go = if joined.load(Ordering::Relaxed) { plain(&f[hl..], comp.load(Ordering::Relaxed)).and_then(go_target) } else { None };
            if let Some(go) = go {
                if go == "hub" || cfg.servers.contains_key(&go) {
                    println!("{name}: переход {sid} → {go}");
                    st.go(&name, peer.ip(), &go);
                } else {
                    println!("{name}: переход в неизвестный режим «{go}» — пропущен");
                }
                continue;
            }
            sw.write_all(&f).await?;
        }
    }
    .await;
    let _ = sw.shutdown().await;
    down.abort();
    {
        let mut on = st.online.lock().unwrap();
        if on.get(&name) == Some(&sid) {
            on.remove(&name);
        }
    }
    up
}

pub async fn run(cfg: Cfg) -> Result<()> {
    cfg.check()?;
    let cfg = Arc::new(cfg);
    let st = Arc::new(State::default());
    let mut tasks = Vec::new();
    for l in cfg.listen.clone() {
        let lis = TcpListener::bind(&l.addr).await.with_context(|| format!("не занять {}", l.addr))?;
        println!("mc189-proxy: слушаю {} → по умолчанию {}", l.addr, l.default);
        let (cfg, st) = (cfg.clone(), st.clone());
        tasks.push(tokio::spawn(async move {
            loop {
                let (c, peer) = match lis.accept().await {
                    Ok(x) => x,
                    Err(e) => {
                        // кончились дескрипторы и т.п. — не крутиться вхолостую
                        println!("приём {}: {e}", l.addr);
                        tokio::time::sleep(Duration::from_millis(100)).await;
                        continue;
                    }
                };
                let local = c.local_addr().unwrap_or(peer);
                let slot = {
                    let mut m = st.per_ip.lock().unwrap();
                    let n = m.entry(peer.ip()).or_default();
                    if *n >= cfg.max_per_ip {
                        None
                    } else {
                        *n += 1;
                        Some(IpSlot { st: st.clone(), ip: peer.ip() })
                    }
                };
                let Some(slot) = slot else { continue }; // слишком много соединений с адреса — молча закрыть
                let (l, cfg, st) = (l.clone(), cfg.clone(), st.clone());
                tokio::spawn(async move {
                    let _slot = slot;
                    if let Err(e) = client(c, peer, local, l, cfg, st).await {
                        let m = e.to_string();
                        if !m.contains("early eof") && !m.contains("reset by peer") && !m.contains("рукопожатия") {
                            println!("{}: {m}", peer.ip());
                        }
                    }
                });
            }
        }));
    }
    // раз в минуту — кто где
    let st2 = st.clone();
    tokio::spawn(async move {
        loop {
            tokio::time::sleep(Duration::from_secs(60)).await;
            let on = st2.online.lock().unwrap();
            if !on.is_empty() {
                let mut by: HashMap<&str, usize> = HashMap::new();
                for s in on.values() {
                    *by.entry(s.as_str()).or_default() += 1;
                }
                let mut v: Vec<String> = by.iter().map(|(s, n)| format!("{s} {n}")).collect();
                v.sort();
                println!("онлайн: {}", v.join(", "));
            }
        }
    });
    for t in tasks {
        let _ = t.await;
    }
    Ok(())
}

#[tokio::main]
async fn main() -> Result<()> {
    let path = std::env::args().nth(1).unwrap_or_else(|| "proxy.json".into());
    let text = std::fs::read_to_string(&path).with_context(|| format!("нет файла настроек {path}"))?;
    let cfg: Cfg = serde_json::from_str(&text).with_context(|| format!("{path}: не JSON"))?;
    tokio::select! {
        r = run(cfg) => r,
        _ = tokio::signal::ctrl_c() => {
            println!("mc189-proxy: остановка");
            Ok(())
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pkt(id: i32, data: &[u8]) -> Vec<u8> {
        let mut b = Vec::new();
        put_varint(&mut b, id);
        b.extend_from_slice(data);
        b
    }

    #[test]
    fn go_parsing() {
        let mut d = Vec::new();
        put_varint(&mut d, 8);
        d.extend_from_slice(b"MC189|Go");
        d.extend_from_slice(b"cham");
        assert_eq!(go_target(&pkt(0x17, &d)).as_deref(), Some("cham"));
        // сжатый формат: длина данных 0 + пакет
        let mut z = vec![0u8];
        z.extend(pkt(0x17, &d));
        assert_eq!(plain(&z, true).and_then(go_target).as_deref(), Some("cham"));
        // большой сжатый — не наш
        let mut big = Vec::new();
        put_varint(&mut big, 300);
        big.extend_from_slice(&[1, 2, 3]);
        assert!(plain(&big, true).is_none());
        let mut bad = Vec::new();
        put_varint(&mut bad, 8);
        bad.extend_from_slice(b"MC189|Go");
        bad.extend_from_slice(b"../x");
        assert!(go_target(&pkt(0x17, &bad)).is_none());
        let mut other = Vec::new();
        put_varint(&mut other, 9);
        other.extend_from_slice(b"MC189|Hi!");
        assert!(go_target(&pkt(0x17, &other)).is_none());
    }

    #[test]
    fn cfg_check() {
        let j = r#"{"listen":[{"addr":"0.0.0.0:25591"},{"addr":"0.0.0.0:25592","default":"cham"}],"servers":{"sao":"127.0.0.1:25691","cham":"127.0.0.1:25692"},"hub":"sao"}"#;
        let c: Cfg = serde_json::from_str(j).unwrap();
        c.check().unwrap();
        assert_eq!(c.resolve("hub").unwrap().0, "sao");
        assert!(c.proxy_protocol);
        let bad: Cfg = serde_json::from_str(r#"{"listen":[{"addr":"x","default":"nope"}],"servers":{"sao":"a"},"hub":"sao"}"#).unwrap();
        assert!(bad.check().is_err());
    }

    #[test]
    fn pending_expires_and_is_taken_once() {
        let st = State::default();
        let (me, other): (IpAddr, IpAddr) = ("1.2.3.4".parse().unwrap(), "5.6.7.8".parse().unwrap());
        st.go("Takuyamov", me, "cham");
        assert_eq!(st.take("takuyamov", other), None); // чужой адрес — не берёт и не съедает
        assert_eq!(st.take("takuyamov", me).as_deref(), Some("cham"));
        assert_eq!(st.take("takuyamov", me), None);
    }

    #[test]
    fn proxy_line_format() {
        let l = proxy_line("85.174.105.221:50424".parse().unwrap(), "172.18.0.1:25591".parse().unwrap());
        assert_eq!(l, b"PROXY TCP4 85.174.105.221 172.18.0.1 50424 25591\r\n");
    }
}
