//! Переход между серверами режимов 26.4.1 (как bridge.rs 1.8.9, но без своего прокси): в 26.x есть пакет Transfer —
//! клиент сам переподключается к адресу другого сервера (вход заново, тем же аккаунтом: honoka:auth).
//!   MC26_SERVER_ID — имя этого сервера (sao, cham…); MC26_HUB_ID — главный (по умолчанию sao);
//!   MC26_SERVERS="sao=mc-ru.org:25699,cham=mc-ru.org:25698" — куда вести (адрес для игрока, не внутренний).

pub fn server_id() -> Option<String> {
    std::env::var("MC26_SERVER_ID").ok().map(|s| s.trim().to_lowercase()).filter(|s| !s.is_empty())
}

pub fn hub_id() -> String {
    std::env::var("MC26_HUB_ID").ok().map(|s| s.trim().to_lowercase()).filter(|s| !s.is_empty()).unwrap_or_else(|| "sao".into())
}

/// Этот сервер — главный (или одиночный): /hub — на точку появления.
pub fn is_hub() -> bool {
    server_id().is_none_or(|id| id == hub_id())
}

/// Адрес сервера режима id ("hub" — главный): (хост, порт).
pub fn addr(id: &str) -> Option<(String, u32)> {
    let id = if id == "hub" { hub_id() } else { id.to_lowercase() };
    parse(&std::env::var("MC26_SERVERS").unwrap_or_default(), &id)
}

fn parse(list: &str, id: &str) -> Option<(String, u32)> {
    list.split(',').filter_map(|e| e.split_once('=')).find(|(k, _)| k.trim().eq_ignore_ascii_case(id)).and_then(|(_, a)| {
        let (h, p) = a.trim().rsplit_once(':')?;
        Some((h.to_string(), p.parse().ok()?))
    })
}

pub fn known() -> Vec<String> {
    std::env::var("MC26_SERVERS").unwrap_or_default().split(',').filter_map(|e| e.split_once('=')).map(|(k, _)| k.trim().to_lowercase()).collect()
}

#[cfg(test)]
mod tests {
    #[test]
    fn parse_list() {
        assert_eq!(super::parse("sao=a.org:25699, cham=b.org:25698", "cham"), Some(("b.org".into(), 25698)));
        assert_eq!(super::parse("sao=a.org:25699", "x"), None);
    }
}
