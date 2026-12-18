//! Загрузка больших файлов: кусками в несколько соединений, с докачкой с места обрыва и уходом на другой адрес,
//! когда этот тянет медленно. Зачем: у части игроков (зарубежный маршрут до хостинга) одно соединение режется до
//! килобайт в секунду, а прежняя загрузка одним куском за 10 минут с начала при обрыве не успевала вообще.
//!
//! Хост не отдаёт кусок (ответ 200 на Range) — файл качается одним соединением, при обрыве с нуля.
//! Целостность проверяет вызывающий (sha1/sha256 и размер) — здесь только байты.
use std::io::Read;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::time::{Duration, Instant};

/// Всего принято по сети, байт — для скорости загрузки в окне лаунчера.
pub static NET: AtomicU64 = AtomicU64::new(0);

/// Файл меньше — одним соединением (куски не окупят лишних соединений).
const SPLIT_FROM: u64 = 4 << 20;
/// Примерный размер куска и наибольшее число соединений на файл.
const PART: u64 = 2 << 20;
const MAX_PARTS: u64 = 6;
/// Соединение медленнее SLOW_BPS за окно SLOW_WINDOW — уйти на следующий адрес (если он есть), продолжив с того же места.
const SLOW_WINDOW: Duration = Duration::from_secs(15);
const SLOW_BPS: u64 = 48 << 10;
const STOPPED: &str = "остановлено";

fn agent() -> ureq::Agent {
    crate::install::agent()
}

/// Сколько соединений на файл размера size (0 — размер не известен).
fn parts(size: u64) -> u64 {
    if size < SPLIT_FROM {
        1
    } else {
        (size / PART).clamp(2, MAX_PARTS)
    }
}

/// Скачать файл: urls — один и тот же файл на разных адресах (первый — основной), size — ожидаемый размер
/// (0 — не известен), больше limit байт не принимать.
pub fn get(urls: &[String], size: u64, limit: u64) -> Result<Vec<u8>, String> {
    if urls.is_empty() {
        return Err("нет адреса".into());
    }
    if size > limit {
        return Err(format!("{}: больше {limit} байт", urls[0]));
    }
    let n = parts(size);
    if n > 1 {
        let norange = AtomicBool::new(false);
        match split(urls, size, n, limit, &norange) {
            Ok(b) => return Ok(b),
            // кусками не отдают — ещё раз одним соединением; прочие ошибки — сеть, второй круг не поможет
            Err(e) if !norange.load(Ordering::Relaxed) => return Err(e),
            Err(_) => {}
        }
    }
    let b = span(
        urls,
        0,
        None,
        limit,
        &AtomicBool::new(false),
        &AtomicBool::new(false),
    )?;
    if size > 0 && b.len() as u64 != size {
        return Err(format!(
            "{}: пришло {} байт вместо {size}",
            urls[0],
            b.len()
        ));
    }
    Ok(b)
}

/// n кусков в n потоков; ошибка одного останавливает остальные.
fn split(
    urls: &[String],
    size: u64,
    n: u64,
    limit: u64,
    norange: &AtomicBool,
) -> Result<Vec<u8>, String> {
    let step = size.div_ceil(n);
    let stop = AtomicBool::new(false);
    let res: Vec<Result<Vec<u8>, String>> = std::thread::scope(|s| {
        let hs: Vec<_> = (0..n)
            .map(|i| {
                let (a, b) = (i * step, ((i + 1) * step).min(size));
                let stop = &stop;
                s.spawn(move || {
                    let r = span(urls, a, Some(b), limit, stop, norange);
                    if r.is_err() {
                        stop.store(true, Ordering::Relaxed);
                    }
                    r
                })
            })
            .collect();
        hs.into_iter()
            .map(|h| {
                h.join()
                    .unwrap_or_else(|_| Err("поток загрузки упал".into()))
            })
            .collect()
    });
    let mut out = Vec::with_capacity(size as usize);
    let mut first: Option<String> = None;
    for r in res {
        match r {
            Ok(b) => out.extend_from_slice(&b),
            // «остановлено» — следствие чужой ошибки: в журнал — причина
            Err(e) if first.as_deref().is_none_or(|f| f == STOPPED) => first = Some(e),
            Err(_) => {}
        }
    }
    match first {
        Some(e) => Err(e),
        None if out.len() as u64 == size => Ok(out),
        None => Err(format!(
            "{}: собралось {} байт вместо {size}",
            urls[0],
            out.len()
        )),
    }
}

/// Чем кончился один запрос.
enum Pull {
    /// всё, что просили, получено
    Done,
    /// соединение живое, но медленное — попробовать другой адрес
    Slow,
    /// оборвалось или ошибка — повторить (с другого адреса, с того же места)
    Retry(String),
    /// повторять бессмысленно
    Fatal(String),
}

/// Байты [start, end) (end None — до конца файла): повторы с места обрыва, по кругу адресов.
fn span(
    urls: &[String],
    start: u64,
    end: Option<u64>,
    limit: u64,
    stop: &AtomicBool,
    norange: &AtomicBool,
) -> Result<Vec<u8>, String> {
    let mut buf = Vec::new();
    let mut at = 0;
    let mut idle = 0; // попыток подряд без единого байта
    let mut why = String::new();
    loop {
        if stop.load(Ordering::Relaxed) {
            return Err(STOPPED.into());
        }
        if end.is_some_and(|e| start + buf.len() as u64 >= e) {
            return Ok(buf);
        }
        let before = buf.len();
        match pull(
            &urls[at],
            start,
            end,
            &mut buf,
            limit,
            stop,
            urls.len() > 1,
            norange,
        ) {
            Pull::Done => return Ok(buf),
            Pull::Fatal(e) => return Err(e),
            Pull::Slow => {}
            Pull::Retry(e) => why = e,
        }
        idle = if buf.len() > before { 0 } else { idle + 1 };
        // каждый адрес дважды подряд без толку — сдаёмся
        if idle > 2 * urls.len() {
            return Err(if why.is_empty() {
                format!("{}: слишком медленно", urls[at])
            } else {
                why
            });
        }
        at = (at + 1) % urls.len();
        if idle > 0 {
            std::thread::sleep(Duration::from_millis(400 * idle as u64));
        }
    }
}

/// Один запрос: дописывает в buf байты с позиции start + buf.len().
#[allow(clippy::too_many_arguments)]
fn pull(
    url: &str,
    start: u64,
    end: Option<u64>,
    buf: &mut Vec<u8>,
    limit: u64,
    stop: &AtomicBool,
    others: bool,
    norange: &AtomicBool,
) -> Pull {
    let pos = start + buf.len() as u64;
    let mut req = agent().get(url);
    let ranged = pos > 0 || end.is_some();
    if ranged {
        let r = match end {
            Some(e) => format!("bytes={pos}-{}", e - 1),
            None => format!("bytes={pos}-"),
        };
        req = req.set("Range", &r);
    }
    let r = match req.call() {
        Ok(r) => r,
        // 416: просим за концом файла — файл на хосте другой длины
        Err(ureq::Error::Status(416, _)) => {
            return Pull::Fatal(format!("{url}: файл на хосте другой длины"))
        }
        Err(ureq::Error::Status(c, _)) => return Pull::Retry(format!("{url}: ответ {c}")),
        Err(e) => return Pull::Retry(format!("{url}: {e}")),
    };
    // сколько ещё байт ждём от этого ответа (None — до конца)
    let mut want = end.map(|e| e - pos);
    if ranged && r.status() == 206 {
        let cr = r.header("Content-Range").unwrap_or("");
        if !cr.starts_with(&format!("bytes {pos}-")) {
            return Pull::Retry(format!("{url}: хост отдал не тот кусок ({cr})"));
        }
    } else if ranged {
        // кусками хост не отдаёт (пришёл весь файл): годится, только если нужен файл целиком — тогда с нуля
        if start > 0 || end.is_some() {
            norange.store(true, Ordering::Relaxed);
            return Pull::Fatal(format!("{url}: хост не отдаёт файл кусками"));
        }
        buf.clear();
        want = None;
    }
    let mut rd = r.into_reader();
    let mut chunk = vec![0u8; 64 << 10];
    let (mut t0, mut b0) = (Instant::now(), buf.len());
    loop {
        if stop.load(Ordering::Relaxed) {
            return Pull::Fatal(STOPPED.into());
        }
        let cap = match want {
            Some(0) => return Pull::Done,
            Some(w) => w.min(chunk.len() as u64) as usize,
            None => chunk.len(),
        };
        let n = match rd.read(&mut chunk[..cap]) {
            // соединение закрылось: конец файла — или обрыв раньше конца куска
            Ok(0) => {
                return if want.is_some() {
                    Pull::Retry(format!("{url}: оборвалось"))
                } else {
                    Pull::Done
                }
            }
            Ok(n) => n,
            Err(e) => return Pull::Retry(format!("{url}: {e}")),
        };
        buf.extend_from_slice(&chunk[..n]);
        NET.fetch_add(n as u64, Ordering::Relaxed);
        if let Some(w) = &mut want {
            *w -= n as u64;
        }
        if start + buf.len() as u64 > limit {
            return Pull::Fatal(format!("{url}: больше {limit} байт"));
        }
        let dt = t0.elapsed();
        if dt >= SLOW_WINDOW {
            if others && ((buf.len() - b0) as u64) < SLOW_BPS * dt.as_secs() {
                return Pull::Slow;
            }
            (t0, b0) = (Instant::now(), buf.len());
        }
    }
}
