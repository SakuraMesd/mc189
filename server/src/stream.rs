//! Досылка столбцов и слоёв высокому клиенту в фоне (docs/RENDERER.md «Досылка столбцов»).
//!
//! Раньше соединение собирало все нужные столбцы само — под замком мира, на своей задаче: вход на планету при
//! дальности 16 стоял 9–15 с (пещеры генерируются по 0.5 мс на куб), пересечение чанка кораблём — 0.3–0.6 с, и всё это
//! время сервер не читал позы корабля (рывки, откаты, автовыход). Теперь соединение только ставит задания в очередь
//! (`State::add_col`, `add_secs`), а поток досылки берёт ближайшие, генерирует кубы вне замка мира (параллельно, с
//! кэшем `world::GenSrc`) и шлёт.
//!
//! Порядок сообщений клиенту сохраняется:
//! - всё, что меняет смысл номеров секций или набор столбцов (MC189|Win, Shift, Unl, смена мира), соединение шлёт под
//!   замком очереди и тут же меняет `epoch`/`base`/номера столбцов; поток досылки проверяет их под тем же замком прямо
//!   перед отправкой — устаревшее не уходит, номера секций считаются от окна на момент отправки;
//! - изменённые игроками кубы берутся и отправляются под замком мира: правка блока (под тем же замком) и её рассылка
//!   не обгонят и не отстанут от столбца со старым содержимым;
//! - столбец (Col) затирает у клиента весь столбец, поэтому слои (Sec) для столбца, чей Col ещё в очереди, вливаются в
//!   этот Col, а пакеты одного соединения уходят партиями строго по очереди.

use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use tokio::sync::mpsc::UnboundedSender;
use tokio::sync::Notify;

use crate::world::{BlockState, AIR};
use crate::{Out, Shared};

/// Столбцов в партии (одна партия — одна генерация вне замка и одна отправка под замком мира).
const BATCH_COLS: usize = 12;
/// Не больше стольких кубов на генерацию в партии (большие столбцы — партия меньше).
const BATCH_CUBES: usize = 160;

/// Поток досылки ждёт, пока в канале к игроку больше стольких байт тел рельефа (до сжатия): иначе на медленной
/// связи весь вид (десятки МБ) вставал бы в общий канал перед позами корабля, движением сущностей и keep-alive.
const MAX_PENDING: usize = 2 << 20;

/// Сколько потоков генерации сейчас занято (на весь сервер): новой партии — свободные, не меньше одного.
static BUSY: AtomicUsize = AtomicUsize::new(0);

/// Счётчики для замеров (весь сервер): столбцов и секций отправлено, микросекунд генерации.
pub static SENT_COLS: AtomicU64 = AtomicU64::new(0);
pub static SENT_SECS: AtomicU64 = AtomicU64::new(0);
pub static GEN_US: AtomicU64 = AtomicU64::new(0);

fn threads() -> usize {
    static N: std::sync::OnceLock<usize> = std::sync::OnceLock::new();
    *N.get_or_init(|| std::thread::available_parallelism().map_or(2, |n| n.get()).clamp(1, 8))
}

/// Задание на столбец: Col — весь столбец заново (с этими слоями), иначе Sec — только эти слои.
#[derive(Debug, Clone)]
pub struct Job {
    pub col: bool,
    /// мировые номера кубов по высоте (по возрастанию, без повторов)
    pub layers: Vec<i32>,
    seq: u64,
}

/// Каким столбцам клиента недавно слали рельеф. Рельеф клиент применяет из своей очереди, по несколько столбцов за кадр, а одиночный
/// блок (0x23) — сразу: обогнал бы ещё не применённый столбец, и тот стёр бы его старым содержимым. Пока столбец «свежий», правка идёт
/// кубом — в той же очереди. Замок — последний: держа его, других не брать.
#[derive(Default)]
pub struct Recent {
    cols: Mutex<HashMap<(i32, i32), Instant>>,
    /// байт тел рельефа в канале (уменьшает писатель после записи)
    pending: Arc<AtomicUsize>,
}

impl Recent {
    const FRESH: Duration = Duration::from_secs(10);
    /// канал забит рельефом (медленная связь): посланное дойдёт не сразу
    const SLOW: Duration = Duration::from_secs(60);

    pub fn mark(&self, c: (i32, i32)) {
        self.cols.lock().unwrap().insert(c, Instant::now());
    }

    pub fn fresh(&self, c: (i32, i32)) -> bool {
        let t = self.cols.lock().unwrap().get(&c).map(Instant::elapsed);
        t.is_some_and(|t| t < Self::FRESH || t < Self::SLOW && self.pending.load(Ordering::Relaxed) > 256 << 10)
    }

    fn prune(&self) {
        self.cols.lock().unwrap().retain(|_, t| t.elapsed() < Self::SLOW);
    }
}

/// Телепорт: сначала клиенту уходит земля вокруг цели, потом сам перенос, потом выгрузка прежнего места — игрок
/// оказывается сразу на готовой земле, а не висит в пустоте.
struct HeldTp {
    body: Vec<Vec<u8>>,
    unload: Vec<(i32, i32)>,
    at: Instant,
    /// вид у цели уже в очереди (до этого «ближних нет» ничего не значит)
    armed: bool,
}

/// Столбцы ближе этого — до переноса; дольше TP_WAIT не ждать.
const TP_NEAR: i32 = 2;
const TP_WAIT: Duration = Duration::from_millis(1200);

#[derive(Default)]
pub struct State {
    /// меняется при смене окна или мира: всё, что посчитано раньше, не отправляется
    pub epoch: u64,
    pub wid: usize,
    /// низ окна клиента в кубах (wy >> 4) и число секций окна
    pub base: i32,
    pub secs: i32,
    /// столбец игрока — от него ближние идут первыми
    pub center: (i32, i32),
    jobs: HashMap<(i32, i32), Job>,
    /// номер последнего Col каждого столбца в обзоре: задания старого номера не отправляются
    seqs: HashMap<(i32, i32), u64>,
    next_seq: u64,
    /// столбцы партии, которая сейчас генерируется
    inflight: Vec<(i32, i32)>,
    /// сообщения «после ближних столбцов» (ARRIVED перехода планеты, карты планет, двойники глыб): радиус в столбцах,
    /// мир (Some — только для этого мира: после смены мира не отправляется), тело
    deferred: Vec<(i32, Option<usize>, Vec<u8>)>,
    /// какие слои (мировые номера кубов, отрезок lo..=hi; lo > hi — ничего) у столбца в обзоре уже в очереди или
    /// посланы: при спуске и подъёме слои не шлются второй раз (раньше «забытые» слои слались заново всему виду)
    held: HashMap<(i32, i32), (i32, i32)>,
    /// телепорт ждёт ближних столбцов цели (hold_tp)
    tp: Option<HeldTp>,
    tx: Option<UnboundedSender<Out>>,
    recent: Arc<Recent>,
}

impl State {
    /// Отправить сейчас (под замком очереди — порядок с досылкой сохраняется).
    pub fn send(&self, body: Vec<u8>) {
        if let Some(tx) = &self.tx {
            crate::send(tx, body);
        }
    }

    /// Тело столбца или слоёв: сжимает писатель (вне замков), байты считаются в `pending`.
    fn send_body(&self, body: Vec<u8>) {
        if let Some(tx) = &self.tx {
            let n = body.len();
            let pending = &self.recent.pending;
            pending.fetch_add(n, Ordering::Relaxed);
            if tx.send(Out::Body(body, pending.clone())).is_err() {
                pending.fetch_sub(n, Ordering::Relaxed);
            }
        }
    }

    /// Начать телепорт: body уйдёт, когда отправлены ближние столбцы цели (arm_tp — вид уже в очереди). Прежний,
    /// ещё не отправленный, отменяется.
    pub fn hold_tp(&mut self, body: Vec<Vec<u8>>) {
        let unload = self.tp.take().map_or_else(Vec::new, |t| t.unload);
        self.tp = Some(HeldTp { body, unload, at: Instant::now(), armed: false });
    }

    pub fn arm_tp(&mut self) {
        if let Some(t) = &mut self.tp {
            t.armed = true;
        }
        self.flush_tp();
    }

    fn flush_tp(&mut self) {
        if self.tp.as_ref().is_some_and(|t| t.armed && (t.at.elapsed() > TP_WAIT || !self.near_pending(TP_NEAR))) {
            let t = self.tp.take().unwrap();
            for b in t.body {
                self.send(b);
            }
            for c in t.unload {
                self.send(unl(c));
            }
        }
    }

    /// Столбец ушёл из обзора: задания снять и выгрузить у клиента (во время телепорта — после переноса).
    pub fn unload_col(&mut self, c: (i32, i32)) {
        self.drop_col(c);
        match &mut self.tp {
            Some(t) => t.unload.push(c),
            None => self.send(unl(c)),
        }
    }

    /// Новое окно или мир: всё в очереди и в работе — устарело.
    pub fn reset(&mut self, wid: usize, base: i32, secs: i32) {
        self.epoch += 1;
        self.wid = wid;
        self.base = base;
        self.secs = secs;
        self.jobs.clear();
        self.seqs.clear();
        self.held.clear();
    }

    /// Окно сдвинулось (MC189|Shift): слои вне нового окна клиент выбросил.
    pub fn shift_base(&mut self, base: i32) {
        self.base = base;
        let top = base + self.secs - 1;
        for h in self.held.values_mut() {
            h.0 = h.0.max(base);
            h.1 = h.1.min(top);
        }
    }

    /// Столбцу в обзоре нужны слои lo..=hi (мировые номера): в очередь те, которых у него ещё нет. true — что-то добавлено.
    pub fn want_range(&mut self, c: (i32, i32), lo: i32, hi: i32) -> bool {
        let Some(&(a, b)) = self.held.get(&c) else { return false };
        if lo > hi {
            return false;
        }
        let layers: Vec<i32> = if a > b {
            (lo..=hi).collect()
        } else {
            // отрезок держим сплошным: разрыв между старым и новым тоже шлётся
            (lo.min(a)..a).chain(b + 1..=hi.max(b)).collect()
        };
        if layers.is_empty() {
            return false;
        }
        self.add_secs(c, &layers);
        true
    }

    /// Столбец целиком (вошёл в обзор или окно пересобрано).
    pub fn add_col(&mut self, c: (i32, i32), layers: Vec<i32>) {
        if let Some(t) = &mut self.tp {
            t.unload.retain(|u| *u != c);
        }
        self.next_seq += 1;
        let seq = self.next_seq;
        self.seqs.insert(c, seq);
        let h = match (layers.first(), layers.last()) {
            (Some(&a), Some(&b)) => (a, b),
            _ => (1, 0),
        };
        self.held.insert(c, h);
        self.jobs.insert(c, Job { col: true, layers, seq });
    }

    /// Ещё слои столбца в обзоре: в задание, которое ещё ждёт, или отдельным заданием.
    pub fn add_secs(&mut self, c: (i32, i32), layers: &[i32]) {
        let Some(&seq) = self.seqs.get(&c) else { return };
        if let (Some(&a), Some(&b), Some(h)) = (layers.iter().min(), layers.iter().max(), self.held.get_mut(&c)) {
            *h = if h.0 > h.1 { (a, b) } else { (h.0.min(a), h.1.max(b)) };
        }
        match self.jobs.get_mut(&c) {
            Some(j) => {
                j.layers.extend_from_slice(layers);
                j.layers.sort_unstable();
                j.layers.dedup();
            }
            None => {
                self.jobs.insert(c, Job { col: false, layers: layers.to_vec(), seq });
            }
        }
    }

    /// Столбец ушёл из обзора: его задания не отправлять (MC189|Unl шлёт вызывающий — под этим же замком).
    pub fn drop_col(&mut self, c: (i32, i32)) {
        self.seqs.remove(&c);
        self.jobs.remove(&c);
        self.held.remove(&c);
    }

    fn d2(&self, c: (i32, i32)) -> i32 {
        (c.0 - self.center.0).pow(2) + (c.1 - self.center.1).pow(2)
    }

    /// Есть ли в очереди или в работе столбцы ближе r.
    fn near_pending(&self, r: i32) -> bool {
        self.jobs.keys().chain(self.inflight.iter()).any(|&c| self.d2(c) <= r * r)
    }

    /// Сообщение — когда столбцы ближе r будут отправлены (сразу, если таких нет).
    /// wid = Some(мир) — сообщение только для этого мира: если клиент уже в другом, оно не уходит.
    pub fn send_after_near_in(&mut self, r: i32, wid: Option<usize>, body: Vec<u8>) {
        if self.near_pending(r) {
            self.deferred.push((r, wid, body));
        } else if wid.map_or(true, |w| w == self.wid) {
            self.send(body);
        }
    }

    fn flush_deferred(&mut self) {
        self.flush_tp();
        let mut i = 0;
        while i < self.deferred.len() {
            if self.deferred[i].1.is_some_and(|w| w != self.wid) {
                self.deferred.remove(i); // мир сменился — устарело
            } else if self.near_pending(self.deferred[i].0) {
                i += 1;
            } else {
                let (_, _, b) = self.deferred.remove(i);
                self.send(b);
            }
        }
    }

    /// Ближайшие задания в партию (Col раньше Sec при равном расстоянии).
    fn take_batch(&mut self) -> Vec<((i32, i32), Job)> {
        if self.jobs.is_empty() {
            return Vec::new();
        }
        let mut keys: Vec<((i32, i32), i32, bool)> = self.jobs.iter().map(|(&c, j)| (c, self.d2(c), !j.col)).collect();
        keys.sort_unstable_by_key(|&(c, d, sec)| (d, sec, c));
        let mut out = Vec::new();
        let mut cubes = 0;
        for (c, _, _) in keys {
            if out.len() >= BATCH_COLS || (cubes >= BATCH_CUBES && !out.is_empty()) {
                break;
            }
            let j = self.jobs.remove(&c).unwrap();
            cubes += j.layers.len();
            out.push((c, j));
        }
        self.inflight = out.iter().map(|(c, _)| *c).collect();
        out
    }
}

fn unl(c: (i32, i32)) -> Vec<u8> {
    crate::proto::Buf::packet(0x3F).string("MC189|Unl").i32(c.0).i32(c.1).take()
}

/// Очередь досылки одного соединения.
pub struct Stream {
    st: Mutex<State>,
    wake: Notify,
    pub recent: Arc<Recent>,
}

impl Stream {
    pub fn new(tx: UnboundedSender<Out>) -> Arc<Self> {
        let recent = Arc::new(Recent::default());
        Arc::new(Self { st: Mutex::new(State { tx: Some(tx), recent: recent.clone(), ..Default::default() }), wake: Notify::new(), recent })
    }

    /// Байт тел рельефа, ещё не записанных в сокет.
    fn pending(&self) -> usize {
        self.recent.pending.load(Ordering::Relaxed)
    }

    /// Замок очереди. Нельзя брать замок мира, держа этот (порядок замков: мир → очередь).
    pub fn lock(&self) -> MutexGuard<'_, State> {
        self.st.lock().unwrap()
    }

    /// Разбудить поток досылки (после add_col/add_secs).
    pub fn kick(&self) {
        self.wake.notify_one();
    }

    /// Поток досылки соединения: живёт, пока жива очередь у соединения и открыт канал к игроку.
    pub fn spawn(self: &Arc<Self>, sh: Arc<Shared>) {
        let s = self.clone();
        tokio::spawn(async move {
            loop {
                let closed = s.lock().tx.as_ref().map_or(true, |t| t.is_closed());
                if Arc::strong_count(&s) == 1 || closed {
                    break;
                }
                // канал к игроку полон рельефа — ждать, пока писатель его отдаст (связь медленнее генерации)
                if s.pending() > MAX_PENDING {
                    s.lock().flush_tp();
                    tokio::time::sleep(Duration::from_millis(10)).await;
                    continue;
                }
                let batch = {
                    let mut st = s.lock();
                    let b = st.take_batch();
                    if b.is_empty() {
                        st.flush_deferred();
                        None
                    } else {
                        Some((st.epoch, st.wid, b))
                    }
                };
                let Some((epoch, wid, jobs)) = batch else {
                    tokio::select! {
                        _ = s.wake.notified() => {}
                        _ = tokio::time::sleep(Duration::from_secs(1)) => {}
                    }
                    continue;
                };
                let (sh2, s2) = (sh.clone(), s.clone());
                let _ = tokio::task::spawn_blocking(move || run_batch(&sh2, &s2, epoch, wid, jobs)).await;
                let mut st = s.lock();
                st.inflight.clear();
                st.flush_deferred();
            }
        });
    }
}

/// Что делать с кубом партии.
enum Plan {
    /// изменён игроками — взять из мира при отправке
    Modified,
    /// сплошной в сплошном окружении — не слать (если при отправке ещё так)
    Hidden,
    /// из генератора: номер в списке генерации
    Gen(usize),
}

/// Одна партия: план под замком мира → генерация вне замка → сборка и отправка под замком мира.
fn run_batch(sh: &Shared, s: &Stream, epoch: u64, wid: usize, jobs: Vec<((i32, i32), Job)>) {
    let Some(wm) = sh.worlds.get(wid) else { return };
    // 1. план (быстро: только проверки, без генерации)
    let mut todo: Vec<(i32, i32, i32)> = Vec::new();
    let (src, plans) = {
        let w = wm.lock().unwrap();
        let plans: Vec<Vec<(i32, Plan)>> = jobs
            .iter()
            .map(|(c, j)| {
                j.layers
                    .iter()
                    .map(|&cy| {
                        let p = if w.is_modified(c.0, cy, c.1) {
                            Plan::Modified
                        } else if w.enclosed(c.0, cy, c.1) {
                            Plan::Hidden
                        } else {
                            todo.push((c.0, cy, c.1));
                            Plan::Gen(todo.len() - 1)
                        };
                        (cy, p)
                    })
                    .collect()
            })
            .collect();
        (w.gen_src(), plans)
    };
    // 2. генерация вне замка мира, на свободных потоках
    let t0 = Instant::now();
    let n = threads().saturating_sub(BUSY.load(Ordering::Relaxed)).clamp(1, 4).min(todo.len().max(1));
    BUSY.fetch_add(n, Ordering::Relaxed);
    let mut got: Vec<Option<Arc<Vec<BlockState>>>> = vec![None; todo.len()];
    if n <= 1 {
        for (i, &(x, y, z)) in todo.iter().enumerate() {
            got[i] = src.cube(x, y, z);
        }
    } else {
        let next = AtomicUsize::new(0);
        let parts: Vec<Vec<(usize, Option<Arc<Vec<BlockState>>>)>> = std::thread::scope(|sc| {
            let hs: Vec<_> = (0..n)
                .map(|_| {
                    sc.spawn(|| {
                        let mut v = Vec::new();
                        loop {
                            let i = next.fetch_add(1, Ordering::Relaxed);
                            let Some(&(x, y, z)) = todo.get(i) else { break };
                            v.push((i, src.cube(x, y, z)));
                        }
                        v
                    })
                })
                .collect();
            hs.into_iter().map(|h| h.join().unwrap_or_default()).collect()
        });
        for part in parts {
            for (i, c) in part {
                got[i] = c;
            }
        }
    }
    BUSY.fetch_sub(n, Ordering::Relaxed);
    GEN_US.fetch_add(t0.elapsed().as_micros() as u64, Ordering::Relaxed);
    // 3. сборка под замком мира (правки блоков не обгонят столбец: тела встают в канал раньше их рассылки), проверки —
    //    под замком очереди; сжимает писатель соединения, уже без замков
    let w = wm.lock().unwrap();
    let st = s.lock();
    if st.epoch != epoch || st.wid != wid {
        return; // окно или мир сменились — сервер пошлёт заново
    }
    let (base, secs) = (st.base, st.secs);
    for ((c, j), plan) in jobs.iter().zip(plans) {
        if st.seqs.get(c) != Some(&j.seq) {
            continue; // столбец ушёл из обзора или послан заново
        }
        let mut entries: Vec<(u8, Arc<Vec<BlockState>>)> = Vec::new();
        for (cy, p) in plan {
            let i = cy - base;
            if !(0..secs).contains(&i) {
                continue;
            }
            // куб мог стать изменённым, пока шла генерация: изменённый важнее
            let cube = match w.modified_cube(c.0, cy, c.1) {
                Some(m) => Some(Arc::new(m)),
                None => match p {
                    Plan::Gen(k) => got[k].clone(),
                    Plan::Hidden if w.enclosed(c.0, cy, c.1) => None,
                    // был изменён или закрыт, а теперь нет — взять сейчас (редко)
                    _ => src.cube(c.0, cy, c.1),
                },
            };
            if let Some(cube) = cube.filter(|c| c.iter().any(|&b| b != AIR)) {
                entries.push((i as u8, cube));
            }
        }
        // под замком мира: правка блока (под ним же) увидит отметку
        st.recent.mark(*c);
        if entries.is_empty() {
            if j.col {
                st.send_body(crate::tall_entry_msg("MC189|Col", c.0, c.1, &[]));
                SENT_COLS.fetch_add(1, Ordering::Relaxed);
            }
            continue;
        }
        // ≤ 64 секций в сообщении: у пакета игры предел 1 МБ
        for (n, part) in entries.chunks(64).enumerate() {
            let refs: Vec<(u8, &[u16])> = part.iter().map(|(i, c)| (*i, c.as_slice())).collect();
            let first = if n == 0 && j.col { "MC189|Col" } else { "MC189|Sec" };
            st.send_body(crate::tall_entry_msg(first, c.0, c.1, &refs));
        }
        if j.col {
            SENT_COLS.fetch_add(1, Ordering::Relaxed);
        }
        SENT_SECS.fetch_add(entries.len() as u64, Ordering::Relaxed);
    }
    st.recent.prune();
    drop(st);
    drop(w);
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::world::{World, WorldKind, STONE};

    fn st() -> State {
        State::default()
    }

    /// Столбцу только что слали рельеф — одиночный блок его обогнал бы; другим столбцам — можно.
    #[test]
    fn recent_columns() {
        let r = Recent::default();
        assert!(!r.fresh((0, 0)));
        r.mark((0, 0));
        assert!(r.fresh((0, 0)) && !r.fresh((1, 0)));
        let old = Instant::now().checked_sub(Duration::from_secs(20)).unwrap();
        r.cols.lock().unwrap().insert((2, 0), old);
        assert!(!r.fresh((2, 0)));
        r.pending.store(1 << 20, Ordering::Relaxed);
        assert!(r.fresh((2, 0)));
        r.cols.lock().unwrap().insert((2, 0), Instant::now().checked_sub(Duration::from_secs(70)).unwrap());
        assert!(!r.fresh((2, 0)));
        r.prune();
        assert_eq!(r.cols.lock().unwrap().len(), 1);
    }

    /// Слои для столбца, чей Col ещё ждёт, вливаются в него (Col у клиента затирает столбец — Sec раньше него пропал
    /// бы); ушедший из обзора столбец не отправляется; смена окна выбрасывает всё.
    #[test]
    fn queue_order_rules() {
        let mut s = st();
        s.reset(3, 0, 128);
        s.add_col((0, 0), vec![20, 21]);
        s.add_secs((0, 0), &[19, 22]);
        s.add_secs((5, 5), &[1]); // не в обзоре — ничего
        assert_eq!(s.jobs.len(), 1);
        assert_eq!(s.jobs[&(0, 0)].layers, vec![19, 20, 21, 22]);
        assert!(s.jobs[&(0, 0)].col);
        // в работе: новые слои — отдельным Sec с тем же номером (уйдёт следующей партией)
        let b = s.take_batch();
        assert_eq!(b.len(), 1);
        s.add_secs((0, 0), &[23]);
        assert!(!s.jobs[&(0, 0)].col);
        assert_eq!(s.jobs[&(0, 0)].seq, b[0].1.seq);
        // ушёл из обзора — номер снят, задание старого номера не пройдёт проверку
        s.drop_col((0, 0));
        assert!(s.seqs.get(&(0, 0)).is_none() && s.jobs.is_empty());
        // ближние — первыми
        s.add_col((9, 0), vec![1]);
        s.add_col((1, 0), vec![1]);
        s.add_col((0, 4), vec![1]);
        let order: Vec<_> = s.take_batch().into_iter().map(|(c, _)| c).collect();
        assert_eq!(order, vec![(1, 0), (0, 4), (9, 0)]);
        let e = s.epoch;
        s.reset(3, 16, 128);
        assert!(s.epoch > e && s.jobs.is_empty() && s.seqs.is_empty());
    }

    /// Спуск ниже полосы поверхности и подъём обратно (и так много раз): глубокие слои уходят столбцу один раз.
    /// Раньше посланный отрезок «забывался» при подъёме — каждый спуск слал ~15 слоёв пещер всему виду заново.
    #[test]
    fn layers_not_resent_on_bounce() {
        let mut s = st();
        s.reset(3, 0, 128);
        s.add_col((0, 0), (19..=30).collect());
        let _ = s.take_batch();
        s.inflight.clear();
        // вниз: нужны 5..=30 — уходят 5..=18
        assert!(s.want_range((0, 0), 5, 30));
        assert_eq!(s.jobs[&(0, 0)].layers, (5..=18).collect::<Vec<_>>());
        let _ = s.take_batch();
        // вверх и снова вниз — ничего
        assert!(!s.want_range((0, 0), 19, 30));
        assert!(!s.want_range((0, 0), 5, 30));
        assert!(s.jobs.is_empty());
        // выше посланного с разрывом — разрыв тоже (отрезок у столбца сплошной)
        assert!(s.want_range((0, 0), 40, 45));
        assert_eq!(s.jobs[&(0, 0)].layers, (31..=45).collect::<Vec<_>>());
        let _ = s.take_batch();
        // сдвиг окна: слои вне окна клиент выбросил — при возврате их шлют снова
        s.shift_base(10);
        assert_eq!(s.held[&(0, 0)], (10, 45));
        assert!(s.want_range((0, 0), 5, 20));
        assert!(s.jobs.is_empty() == false);
        // столбец не в обзоре — ничего
        assert!(!s.want_range((7, 7), 1, 2));
    }

    /// Тела столбцов идут в канал несжатыми и учитываются в `pending`; писатель вычитает (здесь — вручную).
    #[test]
    fn body_bytes_counted() {
        let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel();
        let s = State { tx: Some(tx), ..Default::default() };
        s.send_body(vec![0u8; 1000]);
        s.send_body(vec![0u8; 500]);
        assert_eq!(s.recent.pending.load(Ordering::Relaxed), 1500);
        while let Ok(o) = rx.try_recv() {
            if let Out::Body(b, p) = o {
                p.fetch_sub(b.len(), Ordering::Relaxed);
            }
        }
        assert_eq!(s.recent.pending.load(Ordering::Relaxed), 0);
    }

    /// Кэш генератора: предел в байтах на весь сервер, не на мир — непустые кубы многих миров не растят его выше.
    #[test]
    fn gen_cache_budget() {
        let mut c = crate::world::GenCache::new(1 << 20);
        let cube = Some(Arc::new(vec![1u16; 4096]));
        for i in 0..2000 {
            let kind = WorldKind::Planet((i % 9) as u8);
            c.test_put((kind, (i, 0, 0)), cube.clone());
            assert!(c.bytes() <= (1 << 20) + 2 * 8400, "кэш {} байт", c.bytes());
        }
        assert!(c.bytes() > (1 << 19), "кэш работает: {}", c.bytes());
    }

    /// Сообщение «после ближних» ждёт, пока ближние столбцы в очереди или в работе.
    #[test]
    fn deferred_after_near() {
        let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel();
        let mut s = State { tx: Some(tx), ..Default::default() };
        s.add_col((0, 0), vec![1]);
        s.add_col((20, 0), vec![1]);
        s.send_after_near_in(4, None, vec![0x3F]);
        assert!(rx.try_recv().is_err());
        let _ = s.take_batch(); // обе в работе
        s.flush_deferred();
        assert!(rx.try_recv().is_err());
        s.inflight.clear();
        s.flush_deferred();
        assert!(rx.try_recv().is_ok());
    }

    /// Телепорт: ближние столбцы цели, перенос, потом выгрузка прежних; новый телепорт отменяет прежний.
    #[test]
    fn teleport_after_near() {
        let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel();
        let mut s = State { tx: Some(tx), ..Default::default() };
        s.add_col((0, 0), vec![1]);
        s.jobs.clear();
        s.hold_tp(vec![vec![0x08, 1]]);
        s.center = (50, 0);
        s.unload_col((0, 0));
        s.add_col((50, 0), vec![1]);
        s.arm_tp();
        assert!(rx.try_recv().is_err()); // земли ещё нет
        s.hold_tp(vec![vec![0x08, 2]]);
        s.add_col((0, 0), vec![1]); // снова в обзоре — не выгружать
        s.unload_col((9, 9));
        s.arm_tp();
        s.jobs.clear();
        s.flush_deferred();
        let mut n = 0;
        while let Ok(crate::Out::Pkt(b)) = rx.try_recv() {
            n += 1;
            if n == 1 {
                assert_eq!(b.last(), Some(&2));
            }
        }
        assert_eq!(n, 2); // перенос и одна выгрузка
        assert!(s.tp.is_none());
    }

    /// Сообщение для мира: после смены мира (reset с другим wid) не уходит, в том же мире — уходит после ближних.
    #[test]
    fn deferred_world_bound() {
        let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel();
        let mut s = State { tx: Some(tx), ..Default::default() };
        s.reset(3, 0, 128);
        s.add_col((0, 0), vec![1]);
        s.send_after_near_in(4, Some(3), vec![0x3F, 1]);
        s.send_after_near_in(4, Some(3), vec![0x3F, 2]);
        s.send_after_near_in(4, None, vec![0x3F, 3]);
        assert!(rx.try_recv().is_err());
        s.reset(5, 0, 128); // другой мир: очередь пуста, сообщения мира 3 — вон, общее — уходит
        s.flush_deferred();
        let got: Vec<u8> = std::iter::from_fn(|| rx.try_recv().ok()).filter_map(|o| match o {
            crate::Out::Pkt(b) => b.last().copied(),
            _ => None,
        }).collect();
        assert_eq!(got, vec![3]);
        s.send_after_near_in(4, Some(3), vec![0x3F, 4]); // не тот мир и ближних нет — не уходит сразу
        s.send_after_near_in(4, Some(5), vec![0x3F, 5]); // тот мир — сразу
        let got: Vec<u8> = std::iter::from_fn(|| rx.try_recv().ok()).filter_map(|o| match o {
            crate::Out::Pkt(b) => b.last().copied(),
            _ => None,
        }).collect();
        assert_eq!(got, vec![5]);
    }

    /// Кэш генератора: тот же куб, что без кэша; изменённый куб важнее кэша.
    #[test]
    fn gen_cache_consistent() {
        let dir = std::env::temp_dir().join(format!("mc189-gencache-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let r = 1;
        let mut w = World::new(dir.clone(), WorldKind::Planet(r as u8));
        let pw = crate::planet_world::get(r);
        let (lx, _, lz) = pw.landing();
        let (cx, cz) = ((lx as i32) >> 4, (lz as i32) >> 4);
        let src = w.gen_src();
        for cy in 18..28 {
            let a = src.cube(cx, cy, cz).map(|c| c.as_ref().clone());
            let b = src.cube(cx, cy, cz).map(|c| c.as_ref().clone());
            assert_eq!(a, pw.gen(cx, cy, cz));
            assert_eq!(a, b);
            // образ через период — тот же ключ
            let n = pw.w >> 4;
            assert_eq!(src.cube(cx + n, cy, cz - n).map(|c| c.as_ref().clone()), a);
        }
        let y = (crate::planet_world::Y0 - 20) as i32;
        let (x, z) = (cx * 16 + 3, cz * 16 + 4);
        assert!(w.set(x, y, z, STONE));
        assert_eq!(w.get(x, y, z), STONE);
        assert!(w.modified_cube(cx, y >> 4, cz).is_some());
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// Замер (cargo test --release -p mc189-server bench_planet_view -- --ignored --nocapture): вход на Верду при
    /// дальности 16 — какие кубы генерировать и сколько это стоит теперь (полоса поверхности, потоки, кэш).
    #[test]
    #[ignore]
    fn bench_planet_view() {
        let dir = std::env::temp_dir().join(format!("mc189-bench-view-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let r = 1;
        let w = World::new(dir.clone(), WorldKind::Planet(r as u8));
        let pw = crate::planet_world::get(r);
        let (lx, _, lz) = pw.landing();
        let (c0x, c0z) = ((lx as i32) >> 4, (lz as i32) >> 4);
        let (band_lo, band_hi) = pw.surface_band();
        let ycs = (crate::planet_world::Y0 + 21) >> 4; // «высота 19»
        let all: Vec<i32> = (ycs - 16..=ycs + 16).collect();
        let band: Vec<i32> = (band_lo.max(ycs - 16)..=(ycs + 16).max(band_hi)).collect();
        println!("Верда: полоса поверхности кубов {band_lo}..{band_hi}, слоёв было {}, стало {}", all.len(), band.len());
        // World::get ×1000 в одном кубе
        let t = Instant::now();
        let mut acc = 0u32;
        for i in 0..1000 {
            acc += w.get(lx as i32 + (i % 16), crate::planet_world::Y0 - 40 + (i / 64), lz as i32) as u32;
        }
        println!("World::get ×1000: {:.1} мс ({acc})", t.elapsed().as_secs_f64() * 1000.0);
        let src = w.gen_src();
        let mut todo = Vec::new();
        for dx in -16..=16 {
            for dz in -16..=16 {
                for &cy in &band {
                    if !w.enclosed(c0x + dx, cy, c0z + dz) {
                        todo.push((c0x + dx, cy, c0z + dz));
                    }
                }
            }
        }
        for (pass, n) in [("холодный", threads().min(4)), ("из кэша", threads().min(4))] {
            let t = Instant::now();
            let next = AtomicUsize::new(0);
            let nonempty = AtomicUsize::new(0);
            std::thread::scope(|sc| {
                for _ in 0..n {
                    sc.spawn(|| loop {
                        let i = next.fetch_add(1, Ordering::Relaxed);
                        let Some(&(x, y, z)) = todo.get(i) else { break };
                        if src.cube(x, y, z).is_some() {
                            nonempty.fetch_add(1, Ordering::Relaxed);
                        }
                    });
                }
            });
            println!(
                "вид 33×33 ({pass}, потоков {n}): кубов {}, непустых {}, {:.0} мс",
                todo.len(),
                nonempty.load(Ordering::Relaxed),
                t.elapsed().as_secs_f64() * 1000.0
            );
        }
        let _ = std::fs::remove_dir_all(&dir);
    }
}
