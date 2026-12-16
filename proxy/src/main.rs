//! mc189-proxy — прокси MC189, как Velocity (docs/BRIDGE.md): игроки заходят на один адрес, прокси ведёт каждого на
//! сервер режима (SAO, «Хамелеон»…). Переход между режимами: сервер шлёт клиенту MC189|Transfer, клиент отвечает прокси
//! MC189|Switch <режим> — прокси сам входит за него на новый сервер, клиент не отключается. Старый клиент шлёт
//! MC189|Go <режим> и заходит заново на тот же адрес — прокси помнит, куда его вести (30 с).
//!
//!   mc189-proxy [proxy.json]
//!
//! Пакеты игры прокси не разбирает: только рамки (длина) — чтобы поймать MC189|Go и MC189|Switch от клиента и сжатие при входе.
//! Серверам режимов передаёт настоящий адрес игрока строкой PROXY v1 (у них MC189_PROXY_PROTOCOL=1).
mod accounts;
mod status;

use anyhow::{bail, Context, Result};
use serde::Deserialize;
use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWriteExt, BufReader, BufWriter};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::oneshot;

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
    /// общая база аккаунтов (docs/ACCOUNTS.md); нет — прокси аккаунтами не занимается
    #[serde(default)]
    pub accounts: Option<accounts::Cfg>,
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
    /// соединение → игрок: один ник при перезаходе ненадолго есть дважды, старое соединение не должно стереть новое
    pub online: Mutex<HashMap<SocketAddr, Seat>>,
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
#[cfg(test)]
fn go_target(p: &[u8]) -> Option<String> {
    target(p, "MC189|Go")
}

/// Сообщение клиента с именем режима в канале channel: MC189|Go — переподключится сам, MC189|Switch — переведёт прокси.
fn target(p: &[u8], channel: &str) -> Option<String> {
    let (id, k) = varint(p)?;
    if id != 0x17 {
        return None;
    }
    let (ch, n) = string(&p[k..], 20)?;
    if ch != channel {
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

    let (cr, cw) = c.into_split();
    let cw: ToClient = Arc::new(tokio::sync::Mutex::new(BufWriter::with_capacity(1 << 16, cw)));
    let (sr, mut sw) = s.into_split();
    // буфер: длину рамки читаем по байту — без него это был бы системный вызов на байт
    let mut cr = BufReader::with_capacity(1 << 16, cr);
    let comp = Arc::new(AtomicBool::new(false));
    // вход принят сервером (успех входа): до этого MC189|Go и MC189|Switch не принимаем — ник ещё никем не подтверждён
    let joined = Arc::new(AtomicBool::new(false));
    st.online.lock().unwrap().insert(peer, Seat { name: name.clone(), server: sid.clone(), joined: joined.clone() });
    let _seat = SeatGuard { st: st.clone(), peer };
    let mut sid = sid;
    let (mut stop, rx) = oneshot::channel();
    let mut down = tokio::spawn(down_pump(BufReader::with_capacity(1 << 16, sr), cw.clone(), rx, comp.clone(), joined.clone()));
    // после перехода: пакеты клиента из прежнего мира новому серверу не нужны — до его MC189|Hi идут только настройки
    let mut gate = false;
    // клиент → сервер: ловим MC189|Go и MC189|Switch (не пересылаем), остальное — как есть
    let up: Result<()> = async {
        loop {
            let Some((f, hl)) = read_frame(&mut cr, 2 << 20).await? else { return Ok(()) };
            let compressed = comp.load(Ordering::Relaxed);
            let p = if joined.load(Ordering::Relaxed) { plain(&f[hl..], compressed) } else { None };
            if let Some(go) = p.and_then(|p| target(p, "MC189|Go")) {
                if go == "hub" || cfg.servers.contains_key(&go) {
                    println!("{name}: переход {sid} → {go}");
                    st.go(&name, peer.ip(), &go);
                } else {
                    println!("{name}: переход в неизвестный режим «{go}» — пропущен");
                }
                continue;
            }
            if let Some(to) = p.and_then(|p| target(p, "MC189|Switch")) {
                let new = match cfg.resolve(&to) {
                    Some((id, addr)) if id != sid => login_to(&addr, &pl, &hs, &ls, compressed).await.map(|x| (id, x)),
                    _ => Err(anyhow::anyhow!("нет такого режима или игрок уже там")),
                };
                match new {
                    Ok((id, (sr2, sw2, join))) => {
                        println!("{name}: переход {sid} → {id} без переподключения");
                        let _ = stop.send(());
                        let _ = (&mut down).await; // прежний сервер больше ничего не шлёт; рамки не порваны
                        let _ = sw.shutdown().await;
                        {
                            let mut w = cw.lock().await;
                            for b in world_reset(&join).context("JoinGame")? {
                                w.write_all(&pack(&b, compressed)).await?;
                            }
                            w.flush().await?;
                        }
                        sw = sw2;
                        let (tx, rx) = oneshot::channel();
                        stop = tx;
                        down = tokio::spawn(down_pump(sr2, cw.clone(), rx, comp.clone(), joined.clone()));
                        if let Some(x) = st.online.lock().unwrap().get_mut(&peer) {
                            x.server = id.clone();
                        }
                        sid = id;
                        gate = true;
                    }
                    Err(e) => {
                        println!("{name}: переход {sid} → {to} не удался: {e:#}");
                        let mut w = cw.lock().await;
                        w.write_all(&pack(&payload(0x3F, "MC189|SwitchNo", to.as_bytes()), compressed)).await?;
                        w.flush().await?;
                    }
                }
                continue;
            }
            if gate {
                match p.and_then(varint) {
                    Some((0x15, _)) => {}
                    Some((0x17, k)) if p.and_then(|p| string(&p[k..], 20)).is_some_and(|(ch, _)| ch == "MC189|Hi") => gate = false,
                    _ => continue,
                }
            }
            sw.write_all(&f).await?;
        }
    }
    .await;
    let _ = sw.shutdown().await;
    down.abort();
    up
}

/// Игрок за прокси: ник, сервер, принят ли сервером вход (до этого в онлайн не считаем).
pub struct Seat {
    name: String,
    server: String,
    joined: Arc<AtomicBool>,
}

/// Соединение кончилось (как угодно) — убрать из онлайна только его.
struct SeatGuard {
    st: Arc<State>,
    peer: SocketAddr,
}

impl Drop for SeatGuard {
    fn drop(&mut self) {
        self.st.online.lock().unwrap().remove(&self.peer);
    }
}

/// Кто где: ник → сервер, каждый ник один раз.
fn players(on: &HashMap<SocketAddr, Seat>) -> HashMap<String, String> {
    on.values().filter(|s| s.joined.load(Ordering::Relaxed)).map(|s| (s.name.to_lowercase(), s.server.clone())).collect()
}

type ToClient = Arc<tokio::sync::Mutex<BufWriter<tokio::net::tcp::OwnedWriteHalf>>>;
type FromServer = BufReader<tokio::net::tcp::OwnedReadHalf>;

/// Сервер → клиент, целыми рамками (при переходе останавливается между ними). При входе замечает сжатие и успех входа.
/// Сервер закрыл соединение — закрыть и клиенту; остановлен переходом — клиента не трогать.
async fn down_pump(mut sr: FromServer, cw: ToClient, mut stop: oneshot::Receiver<()>, comp: Arc<AtomicBool>, joined: Arc<AtomicBool>) {
    loop {
        let f = tokio::select! {
            biased;
            _ = &mut stop => return,
            f = read_frame(&mut sr, 2 << 20) => f,
        };
        let Ok(Some((f, hl))) = f else { break };
        {
            let mut w = cw.lock().await;
            if w.write_all(&f).await.is_err() || (sr.buffer().is_empty() && w.flush().await.is_err()) {
                break;
            }
        }
        if !joined.load(Ordering::Relaxed) {
            let compressed = comp.load(Ordering::Relaxed);
            if let Some(p) = plain(&f[hl..], compressed) {
                match varint(p) {
                    Some((0x03, k)) if !compressed && varint(&p[k..]).is_some_and(|(th, _)| th >= 0) => comp.store(true, Ordering::Relaxed),
                    Some((0x02, _)) => joined.store(true, Ordering::Relaxed),
                    _ => {}
                }
            }
        }
    }
    let _ = cw.lock().await.shutdown().await;
}

/// Войти за игрока на другой сервер: его же рукопожатием и ником. Ответ — половинки соединения и тело JoinGame.
async fn login_to(addr: &str, pl: &[u8], hs: &[u8], ls: &[u8], compressed: bool) -> Result<(FromServer, tokio::net::tcp::OwnedWriteHalf, Vec<u8>)> {
    let mut s = connect(addr).await?;
    for b in [pl, hs, ls] {
        s.write_all(b).await?;
    }
    let (sr, sw) = s.into_split();
    let mut sr = BufReader::with_capacity(1 << 16, sr);
    let join = tokio::time::timeout(Duration::from_secs(5), async {
        let (mut z, mut ok) = (false, false);
        loop {
            let Some((f, hl)) = read_frame(&mut sr, 2 << 20).await? else { bail!("сервер закрыл соединение") };
            let Some(p) = plain(&f[hl..], z) else { bail!("сжатый пакет при входе") };
            match (ok, varint(p)) {
                (false, Some((0x03, k))) => z = varint(&p[k..]).is_some_and(|(th, _)| th >= 0),
                (false, Some((0x02, _))) => ok = true,
                (true, Some((0x01, _))) if z == compressed => return Ok(p.to_vec()),
                _ => bail!("вход не принят"),
            }
        }
    })
    .await
    .context("сервер не ответил")??;
    Ok((sr, sw, join))
}

fn pack(body: &[u8], compressed: bool) -> Vec<u8> {
    if !compressed {
        return frame(body);
    }
    let mut b = Vec::with_capacity(body.len() + 1);
    b.push(0);
    b.extend_from_slice(body);
    frame(&b)
}

fn payload(id: i32, ch: &str, data: &[u8]) -> Vec<u8> {
    let mut b = Vec::new();
    put_varint(&mut b, id);
    put_varint(&mut b, ch.len() as i32);
    b.extend_from_slice(ch.as_bytes());
    b.extend_from_slice(data);
    b
}

/// Клиенту — начать с чистого мира: JoinGame нового сервера (номер сущности игрока — его), но в другом измерении, и
/// Respawn в нужное — иначе клиент 1.8 оставит сущность игрока в прежнем мире (так же делает Velocity).
fn world_reset(join: &[u8]) -> Option<[Vec<u8>; 2]> {
    // 0x01, eid i32, режим u8, измерение i8, сложность u8, мест u8, тип мира (строка)…
    let (_, n) = string(join.get(9..)?, 16)?;
    let (gm, dim, diff) = (join[5], join[6] as i8, join[7]);
    let mut a = join.to_vec();
    a[6] = if dim == -1 { 0 } else { -1i8 as u8 };
    let mut r = vec![0x07];
    r.extend_from_slice(&(dim as i32).to_be_bytes());
    r.extend_from_slice(&[diff, gm & 7]);
    r.extend_from_slice(&join[9..9 + n]);
    Some([a, r])
}

pub async fn run(cfg: Cfg, st: Arc<State>) -> Result<()> {
    cfg.check()?;
    let cfg = Arc::new(cfg);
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
            let on = players(&st2.online.lock().unwrap());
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
    let st = Arc::new(State::default());
    if let Some(a) = cfg.accounts.clone() {
        let (modes, st) = (status::Status::new(&a.modes_file), st.clone());
        tokio::spawn(modes.clone().watch());
        let answer: accounts::Answer = Arc::new(move || modes.json(&players(&st.online.lock().unwrap())));
        // не поднялись — игроки всё равно играют: у серверов есть свои копии ключей
        if let Err(e) = accounts::run(a, answer).await {
            eprintln!("!! аккаунты не работают: {e:#}");
        }
    }
    tokio::select! {
        r = run(cfg, st) => r,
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
    fn world_reset_packets() {
        let join = [1, 0, 0, 0, 9, 1, 0, 1, 20, 4, b'f', b'l', b'a', b't', 0];
        let [a, r] = world_reset(&join).unwrap();
        assert_eq!(a, [1, 0, 0, 0, 9, 1, 0xFF, 1, 20, 4, b'f', b'l', b'a', b't', 0]);
        assert_eq!(r, [7, 0, 0, 0, 0, 1, 1, 4, b'f', b'l', b'a', b't']);
        assert!(world_reset(&[1, 2]).is_none());
        assert_eq!(target(&payload(0x17, "MC189|Switch", b"cham"), "MC189|Switch").as_deref(), Some("cham"));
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

    /// Игрок перезашёл раньше, чем закрылось старое соединение: в онлайне остаётся; не принятый сервером вход не считается.
    #[tokio::test]
    async fn online_survives_relogin() {
        let back = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let front = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let j = format!(r#"{{"listen":[{{"addr":"x","default":"hub"}}],"servers":{{"sao":"{}"}},"hub":"sao"}}"#, back.local_addr().unwrap());
        let cfg: Arc<Cfg> = Arc::new(serde_json::from_str(&j).unwrap());
        let st = Arc::new(State::default());
        // сервер: принимает вход всех, кроме Wait, и держит соединение
        tokio::spawn(async move {
            loop {
                let (mut s, _) = back.accept().await.unwrap();
                tokio::spawn(async move {
                    let mut b = vec![0u8; 4096];
                    let mut got = Vec::new();
                    while !got.windows(3).any(|w| w == b"Bob") && !got.windows(4).any(|w| w == b"Wait") {
                        let n = s.read(&mut b).await.unwrap();
                        assert!(n > 0);
                        got.extend_from_slice(&b[..n]);
                    }
                    if got.windows(3).any(|w| w == b"Bob") {
                        s.write_all(&frame(&pkt(2, b"ok"))).await.unwrap();
                    }
                    while s.read(&mut b).await.unwrap_or(0) > 0 {}
                });
            }
        });
        let to = front.local_addr().unwrap();
        let (cfg2, st2) = (cfg.clone(), st.clone());
        tokio::spawn(async move {
            loop {
                let (c, peer) = front.accept().await.unwrap();
                tokio::spawn(client(c, peer, to, cfg2.listen[0].clone(), cfg2.clone(), st2.clone()));
            }
        });
        let join = |name: &'static str| async move {
            let mut c = TcpStream::connect(to).await.unwrap();
            let mut hs = vec![47, 1, b'x', 0, 0];
            put_varint(&mut hs, 2);
            c.write_all(&frame(&pkt(0, &hs))).await.unwrap();
            let mut l = vec![name.len() as u8];
            l.extend_from_slice(name.as_bytes());
            c.write_all(&frame(&pkt(0, &l))).await.unwrap();
            c
        };
        let wait = |n: usize, seats: usize| {
            let st = st.clone();
            async move {
                for _ in 0..200 {
                    let on = st.online.lock().unwrap();
                    if players(&on).len() == n && on.len() == seats {
                        return;
                    }
                    drop(on);
                    tokio::time::sleep(Duration::from_millis(10)).await;
                }
                let on = st.online.lock().unwrap();
                panic!("ждали {n} игроков и {seats} соединений, есть {:?} и {}", players(&on), on.len());
            }
        };
        let first = join("Bob").await;
        wait(1, 1).await;
        let second = join("Wait").await; // сервер ещё не принял вход
        wait(1, 2).await;
        drop(second);
        let again = join("Bob").await;
        wait(1, 2).await; // один игрок, хоть соединений два
        drop(first);
        wait(1, 1).await; // раньше тут становилось 0
        assert_eq!(players(&st.online.lock().unwrap()).get("bob").map(String::as_str), Some("sao"));
        let idle = join("Wait").await;
        wait(1, 2).await;
        drop(idle);
        drop(again);
        wait(0, 0).await;
    }

    #[test]
    fn proxy_line_format() {
        let l = proxy_line("85.174.105.221:50424".parse().unwrap(), "172.18.0.1:25591".parse().unwrap());
        assert_eq!(l, b"PROXY TCP4 85.174.105.221 172.18.0.1 50424 25591\r\n");
    }
}
