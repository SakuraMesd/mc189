//! (Перенос server/src/http.rs 1.8.9 для server26 — то же поведение.)
//! HTTP на порту игры (docs/DOT-STUDIO.md): соединение, которое начинается с «GET » или «POST», — не игрок, а запрос.
//! Пакет Minecraft так начаться не может (за длиной идёт id 0 рукопожатия). Принимаем только /studio/…, отдаём модулям
//! (ABI 9). Порт снаружи закрыт: к нему ходит nginx хоста (TLS, docs/DOT-STUDIO.md), прямо из интернета — только прокси игры.
type Result<T> = std::result::Result<T, Box<dyn std::error::Error + Send + Sync>>;
macro_rules! bail {
    ($($t:tt)*) => { return Err(format!($($t)*).into()) };
}
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;

const MAX_HEAD: usize = 16 * 1024;
const MAX_BODY: usize = 4 * 1024 * 1024;
const WAIT: std::time::Duration = std::time::Duration::from_secs(30);

/// Это HTTP? (первые байты уже пришли — смотрим, не забирая)
pub async fn is_http(stream: &TcpStream) -> bool {
    let mut head = [0u8; 5];
    matches!(tokio::time::timeout(std::time::Duration::from_secs(5), stream.peek(&mut head)).await, Ok(Ok(n)) if n >= 4 && (&head[..4] == b"GET " || &head[..4] == b"POST"))
}

struct Req {
    method: String,
    path: String,
    auth: String,
    body: Vec<u8>,
}

async fn read_req(s: &mut TcpStream) -> Result<Req> {
    let mut buf = Vec::with_capacity(4096);
    let mut tmp = [0u8; 4096];
    let end = loop {
        if let Some(i) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            break i;
        }
        if buf.len() > MAX_HEAD {
            bail!("заголовок слишком длинный");
        }
        let n = tokio::time::timeout(std::time::Duration::from_secs(10), s.read(&mut tmp)).await??;
        if n == 0 {
            bail!("оборвалось");
        }
        buf.extend_from_slice(&tmp[..n]);
    };
    let head = String::from_utf8_lossy(&buf[..end]).to_string();
    let mut lines = head.split("\r\n");
    let first: Vec<&str> = lines.next().unwrap_or("").split(' ').collect();
    let (method, path) = (first.first().copied().unwrap_or("").to_string(), first.get(1).copied().unwrap_or("").to_string());
    let (mut len, mut auth) = (0usize, String::new());
    for l in lines {
        let Some((k, v)) = l.split_once(':') else { continue };
        match k.trim().to_ascii_lowercase().as_str() {
            "content-length" => len = v.trim().parse().unwrap_or(usize::MAX),
            "authorization" => auth = v.trim().chars().take(200).collect(),
            "transfer-encoding" => bail!("chunked не принимаем"),
            _ => {}
        }
    }
    if len > MAX_BODY {
        bail!("тело больше {} МБ", MAX_BODY >> 20);
    }
    let mut body = buf[end + 4..].to_vec();
    while body.len() < len {
        let n = tokio::time::timeout(std::time::Duration::from_secs(20), s.read(&mut tmp)).await??;
        if n == 0 {
            bail!("тело оборвалось");
        }
        body.extend_from_slice(&tmp[..n]);
    }
    body.truncate(len);
    Ok(Req { method, path, auth, body })
}

async fn answer(s: &mut TcpStream, status: u16, ctype: &str, body: &[u8]) -> Result<()> {
    let reason = match status {
        200 => "OK",
        400 => "Bad Request",
        401 => "Unauthorized",
        404 => "Not Found",
        409 => "Conflict",
        413 => "Payload Too Large",
        429 => "Too Many Requests",
        504 => "Gateway Timeout",
        _ => "Error",
    };
    let head = format!("HTTP/1.1 {status} {reason}\r\nContent-Type: {ctype}\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n", body.len());
    s.write_all(head.as_bytes()).await?;
    s.write_all(body).await?;
    s.shutdown().await.ok();
    Ok(())
}

fn err(text: &str) -> Vec<u8> {
    serde_json::json!({ "ok": false, "error": text }).to_string().into_bytes()
}

pub async fn serve(mut s: TcpStream) -> Result<()> {
    let r = match read_req(&mut s).await {
        Ok(r) => r,
        Err(e) => return answer(&mut s, 400, "application/json", &err(&e.to_string())).await,
    };
    if !(r.path == "/studio" || r.path.starts_with("/studio/") || r.path.starts_with("/studio?")) {
        return answer(&mut s, 404, "application/json", &err("нет такой страницы")).await;
    }
    let rx = {
        let (m, p, a) = (r.method.clone(), r.path.clone(), r.auth.clone());
        // модули могут держать свои замки — не в потоке приёма
        tokio::task::spawn_blocking(move || crate::modules::http(&m, &p, &a, &r.body)).await?
    };
    let Some(rx) = rx else {
        return answer(&mut s, 404, "application/json", &err("студия выключена: модуль canvas не загружен")).await;
    };
    let out = match tokio::time::timeout(WAIT, rx).await {
        Ok(Ok(o)) => o,
        _ => {
            crate::modules::http_forget_old(64);
            (504, "application/json".into(), err("игра не ответила за 30 с"))
        }
    };
    answer(&mut s, out.0, &out.1, &out.2).await
}

#[cfg(test)]
mod tests {
    #[test]
    fn handshake_is_not_http() {
        // рукопожатие: длина (≥ 16), id 0, версия 47 (varint 0x2F)…
        let h = [0x10u8, 0x00, 0x2F, 0x09];
        assert!(&h[..4] != b"GET " && &h[..4] != b"POST");
        // «P» (80) как длина — следом id 0, не «O»
        let p = [b'P', 0x00, 0x2F, 0x09];
        assert!(&p[..4] != b"POST");
    }
}
