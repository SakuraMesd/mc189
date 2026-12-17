//! Тест-бот: проверяет список серверов, вход, чанки, чат, стройку и видимость второго игрока.
//! Запуск: mc189-bot [адрес]   (по умолчанию 127.0.0.1:25565)

#[allow(dead_code)]
mod blocks;
#[allow(dead_code)]
#[path = "proto.rs"]
mod proto;
#[allow(dead_code)]
#[path = "accounts.rs"]
mod accounts;
#[allow(dead_code)]
#[path = "inventory.rs"]
mod inventory;

use anyhow::{bail, Context, Result};
use proto::*;
use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;

/// Чтение пакетов, которое можно прервать (timeout/select) в любой момент: недочитанные байты остаются в `buf`,
/// а не теряются, как у read_exact (по настоящей сети пакет приходит частями — иначе поток сдвигается).
struct PktReader {
    half: tokio::net::tcp::OwnedReadHalf,
    buf: Vec<u8>,
}

impl PktReader {
    /// Целый кадр из начала буфера: (длина заголовка + тела) или None, если ещё не весь.
    fn frame_len(&self) -> Result<Option<usize>> {
        let mut v: u32 = 0;
        for i in 0..5 {
            let Some(&b) = self.buf.get(i) else { return Ok(None) };
            v |= ((b & 0x7F) as u32) << (7 * i);
            if b & 0x80 == 0 {
                if !(1..=2 * 1024 * 1024).contains(&v) {
                    bail!("плохая длина пакета {v}");
                }
                let total = i + 1 + v as usize;
                return Ok((self.buf.len() >= total).then_some(total));
            }
        }
        bail!("varint слишком длинный")
    }

    async fn packet(&mut self, compressed: bool) -> Result<Vec<u8>> {
        loop {
            if let Some(total) = self.frame_len()? {
                let frame: Vec<u8> = self.buf.drain(..total).collect();
                return read_packet(&mut &frame[..], compressed).await;
            }
            // read_buf отменяется без потери данных: либо байты уже в buf, либо не прочитаны вовсе
            if self.half.read_buf(&mut self.buf).await? == 0 {
                bail!("соединение закрыто");
            }
        }
    }
}

struct Bot {
    rd: PktReader,
    wr: tokio::net::tcp::OwnedWriteHalf,
    comp: Option<usize>,
}

/// Пароль аккаунтов ботов: MC189_BOT_PASS (для боевого сервера — секрет, только на машинах владельца, не в git);
/// без переменной — "test" (локальный сервер с временным миром).
fn bot_pass() -> String {
    std::env::var("MC189_BOT_PASS").ok().filter(|s| !s.is_empty()).unwrap_or_else(|| "test".into())
}

/// Ключ аккаунта бота (вместо пароля из лаунчера): sha256 от ника и соли.
fn bot_key(name: &str, pass: &str) -> [u8; 32] {
    use sha2::Digest;
    sha2::Sha256::digest(format!("mc189-bot:{}:{pass}", name.to_lowercase()).as_bytes()).into()
}

impl Bot {
    async fn connect(addr: &str, next: i32) -> Result<Bot> {
        let s = TcpStream::connect(addr).await?;
        let (rd, wr) = s.into_split();
        let mut b = Bot { rd: PktReader { half: rd, buf: Vec::with_capacity(1 << 16) }, wr, comp: None };
        let (host, port) = addr.rsplit_once(':').unwrap();
        b.send(Buf::packet(0).varint(PROTOCOL).string(host).u16(port.parse()?).varint(next).take()).await?;
        Ok(b)
    }
    async fn send(&mut self, body: Vec<u8>) -> Result<()> {
        self.wr.write_all(&frame(&body, self.comp)).await?;
        Ok(())
    }
    async fn recv(&mut self) -> Result<Vec<u8>> {
        Ok(tokio::time::timeout(Duration::from_secs(10), self.rd.packet(self.comp.is_some())).await??)
    }
    /// Вход + пароль (ответ на MC189|Hello). Пакеты до приветствия (Join Game, бренд) пропускаются.
    async fn login(addr: &str, name: &str) -> Result<Bot> {
        let mut b = Bot::login_raw(addr, name).await?;
        b.auth(name, &bot_pass()).await?;
        Ok(b)
    }

    async fn auth(&mut self, name: &str, pass: &str) -> Result<bool> {
        let mut st = Stats::default();
        let h = wait_payload(self, &mut st, "MC189|Hello").await?;
        if h.len() < 17 {
            bail!("MC189|Hello без вызова");
        }
        let key = bot_key(name, pass);
        let ans = if h[16] == 1 { accounts::answer(&key, &h[..16], name) } else { key };
        self.send(Buf::packet(0x17).string("MC189|Auth").bytes(&ans).take()).await?;
        Ok(h[16] == 1)
    }

    async fn login_raw(addr: &str, name: &str) -> Result<Bot> {
        let mut b = Bot::connect(addr, 2).await?;
        b.send(Buf::packet(0).string(name).take()).await?;
        loop {
            let p = b.recv().await?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x03 => b.comp = Some(r.varint()? as usize),
                0x02 => {
                    let uuid = r.string(36)?;
                    println!("  вход: {name} uuid={uuid}");
                    return Ok(b);
                }
                0x00 => bail!("кик при входе: {}", r.string(32767)?),
                x => bail!("неожиданный пакет при входе {x:#x}"),
            }
        }
    }
    /// Читает пакеты, пока не встретит нужный id; возвращает тело после id.
    async fn wait_for(&mut self, want: i32, stats: &mut Stats) -> Result<Vec<u8>> {
        loop {
            let p = self.recv().await?;
            let mut r = Reader::new(&p);
            let id = r.varint()?;
            stats.count(id);
            if id == want {
                return Ok(r.rest().to_vec());
            }
        }
    }
}

#[derive(Default)]
struct Stats {
    chunks: usize,
    spawns: usize,
    chats: Vec<String>,
}
impl Stats {
    fn count(&mut self, id: i32) {
        match id {
            0x21 => self.chunks += 1,
            0x0C => self.spawns += 1,
            _ => {}
        }
    }
}

/// Убрать следы шага 11 в живом мире: блок на (0,100,0) — убрать, камень на (0,-20,0) — вернуть.
/// Режим sao (MC189_BOT_MODE=sao): кораблей и навточек космоса нет, ниже y = 0 воздух — уборка только блока (0,100,0),
/// травы шага 23 и навыков BotS.
async fn cleanup(addr: &str) -> Result<()> {
    let sao = bot_sao();
    let mut t = Bot::login(addr, "BotFix").await?;
    let mut st = Stats::default();
    // первые 2 с после входа: позиция и корабли мира. Брошенные упавшим тестом стоят ровно там, где их ставит
    // BotE (x 0.5, z ≈ 9.11), без пилота — их уберём в конце
    let mut pos = None;
    let mut left: Vec<i32> = Vec::new();
    let t0 = tokio::time::Instant::now();
    while t0.elapsed() < Duration::from_secs(2) || pos.is_none() {
        let p = t.recv().await?;
        let mut r = Reader::new(&p);
        match r.varint()? {
            0x08 if pos.is_none() => pos = Some((r.f64()?, r.f64()?, r.f64()?)),
            0x3F => {
                if r.string(64)? != "MC189|Ship" || r.u8()? != 1 {
                    continue;
                }
                let id = r.i32()?;
                let _kind = r.string(32)?;
                let (sx, _sy, sz) = (r.f64()?, r.f64()?, r.f64()?);
                let _q = (r.f32()?, r.f32()?, r.f32()?, r.f32()?);
                if (sx - 0.5).abs() < 0.01 && (sz - 9.113).abs() < 0.05 && r.i32()? == -1 && !left.contains(&id) {
                    left.push(id);
                }
            }
            _ => {}
        }
    }
    let (x, y, z) = pos.unwrap();
    t.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
    t.send(Buf::packet(0x01).string("/y 40").take()).await?;
    let pl = t.wait_for(0x08, &mut st).await?;
    let mut r = Reader::new(&pl);
    let (x, cy, z) = (r.f64()?, r.f64()?, r.f64()?);
    let wy = (40.0 - cy) as i32;
    t.send(Buf::packet(0x06).f64(x).f64(cy).f64(z).f32(0.0).f32(0.0).bool(false).take()).await?;
    let mut slot = Buf::default();
    slot.i16(1).u8(1).i16(0).u8(0);
    t.send(Buf::packet(0x07).i8(0).position(0, 100 - wy, 0).i8(1).take()).await?;
    if sao {
        tokio::time::sleep(Duration::from_millis(800)).await;
        println!("уборка: (0,100,0) → воздух");
    } else {
        t.send(Buf::packet(0x08).position(0, -21 - wy, 0).u8(1).bytes(&slot.0).u8(8).u8(16).u8(8).take()).await?;
        tokio::time::sleep(Duration::from_millis(800)).await;
        println!("уборка: (0,100,0) → воздух, (0,-20,0) → камень");
        // корабли BotW (шаг 21) могут быть в ангаре или уничтожены — их нет среди SHOW: ищем в /ship list all
        t.send(Buf::packet(0x01).string("/ship list all").take()).await?;
        let t1 = tokio::time::Instant::now();
        while let Ok(Ok(p)) = tokio::time::timeout(Duration::from_millis(1500).saturating_sub(t1.elapsed()), t.recv()).await {
            let mut r = Reader::new(&p);
            if r.varint()? != 0x02 {
                continue;
            }
            let line = r.string(32767)?;
            if let (Some(i), true) = (line.find('#'), line.contains("[botw]")) {
                if let Ok(id) = line[i + 1..].chars().take_while(|c| c.is_ascii_digit()).collect::<String>().parse::<i32>() {
                    if !left.contains(&id) {
                        left.push(id);
                    }
                }
            }
        }
        for id in &left {
            t.send(Buf::packet(0x01).string(&format!("/ship remove {id}")).take()).await?;
        }
        tokio::time::sleep(Duration::from_millis(500)).await;
        println!("уборка: брошенные тестом корабли {left:?} убраны");
        // точка навигации шага 21 (если тест упал до /point remove)
        t.send(Buf::packet(0x01).string("/point remove botw_nav").take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        println!("уборка: точка навигации botw_nav убрана (если была)");
    }
    // шаг 23: трава у точки появления бота (−2, 3, 2) — вернуть, если сломана (и снова считать естественной); навыки BotS
    t.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    let mut grass = Buf::default();
    grass.i16(2).u8(1).i16(0).u8(0);
    t.send(Buf::packet(0x08).position(-2, 2 - wy, 2).u8(1).bytes(&grass.0).u8(8).u8(16).u8(8).take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    t.send(Buf::packet(0x01).string("/skills unplace -2 3 2").take()).await?;
    t.send(Buf::packet(0x01).string("/skills reset BotS").take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    println!("уборка: трава (−2,3,2) на месте, навыки BotS сброшены");
    Ok(())
}

/// Ждёт сообщение сервера с нужным каналом, возвращает данные.
async fn wait_payload(b: &mut Bot, st: &mut Stats, want: &str) -> Result<Vec<u8>> {
    loop {
        let body = b.wait_for(0x3F, st).await?;
        let mut r = Reader::new(&body);
        if r.string(64)? == want {
            return Ok(r.rest().to_vec());
        }
    }
}

/// Считает пакеты столбцов (0x21 с секциями), пока не наберёт 289 (видимость 8).
async fn count_chunks(a: &mut Bot) -> Result<(usize, u32)> {
    let (mut n, mut secs) = (0usize, 0u32);
    while n < 289 {
        let p = a.recv().await?;
        let mut r = Reader::new(&p);
        if r.varint()? == 0x21 {
            let (_cx, _cz, _gu, mask) = (r.i32()?, r.i32()?, r.bool()?, r.u16()?);
            n += 1;
            secs += mask.count_ones();
        }
    }
    Ok((n, secs))
}

#[tokio::main]
async fn main() -> Result<()> {
    let addr = std::env::args().nth(1).unwrap_or_else(|| "127.0.0.1:25565".into());
    if std::env::args().nth(2).as_deref() == Some("--cleanup") {
        return cleanup(&addr).await;
    }
    // только шаг 36 (вход на планету и выход кораблём)
    if std::env::args().nth(2).as_deref() == Some("--planet-warp") {
        planet_warp_step(&addr).await?;
        if let Ok(dir) = std::env::var("MC189_BOT_PLAYERS") {
            planet_safety_step(&addr, &dir).await?;
        }
        println!("ВСЁ ОК");
        return Ok(());
    }
    if std::env::args().nth(2).as_deref() == Some("--planet-entry") {
        planet_entry_step(&addr, 2).await?;
        planet_entry_step(&addr, 3).await?;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // только шаг оружия (отладка модуля tacz189)
    if std::env::args().nth(2).as_deref() == Some("--guns") {
        tacz_step(&addr).await?;
        println!("ВСЁ ОК");
        return Ok(());
    }
    if std::env::args().nth(2).as_deref() == Some("--builder") {
        builder_step(&addr).await?;
        println!("ВСЁ ОК");
        return Ok(());
    }
    if std::env::args().nth(2).as_deref() == Some("--credits") {
        credits_step(&addr).await?;
        println!("ВСЁ ОК");
        return Ok(());
    }
    if std::env::args().nth(2).as_deref() == Some("--offhand") {
        tokio::time::timeout(std::time::Duration::from_secs(60), offhand_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // только шаг 34 (руины в мирах планет)
    if std::env::args().nth(2).as_deref() == Some("--ruins") {
        tokio::time::timeout(std::time::Duration::from_secs(180), ruin_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // только шаг 39 (бур корабля)
    if std::env::args().nth(2).as_deref() == Some("--drill") {
        tokio::time::timeout(std::time::Duration::from_secs(180), drill_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // нагрузка мира планеты у высокого клиента: вход, полёт корабля у поверхности и на высоте, телепорт в том же окне
    if std::env::args().nth(2).as_deref() == Some("--planet-load") {
        tokio::time::timeout(std::time::Duration::from_secs(240), planet_load_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // только шаг 41 (быстрый вход: Hi до пароля, старый и ванильный клиенты)
    if std::env::args().nth(2).as_deref() == Some("--join-fast") {
        tokio::time::timeout(std::time::Duration::from_secs(90), join_fast_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    if std::env::args().nth(2).as_deref() == Some("--hobuild") {
        tokio::time::timeout(std::time::Duration::from_secs(60), hobuild_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // переход между серверами через прокси (docs/BRIDGE.md): адрес — прокси
    if std::env::args().nth(2).as_deref() == Some("--drops") {
        tokio::time::timeout(std::time::Duration::from_secs(60), drops_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    if std::env::args().nth(2).as_deref() == Some("--bridge") {
        tokio::time::timeout(std::time::Duration::from_secs(60), bridge_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // побыть в игре с людьми: mc189-bot <адрес> --idle <ник> [минут]
    if std::env::args().nth(2).as_deref() == Some("--idle") {
        let name = std::env::args().nth(3).unwrap_or_else(|| "BotA".into());
        let min = std::env::args().nth(4).and_then(|s| s.parse().ok()).unwrap_or(20);
        let say = std::env::args().nth(5);
        return idle_step(&addr, &name, min, say).await;
    }
    // задержка ответа сервера (диагностика лагов): mc189-bot <адрес> --rtt [N]
    if std::env::args().nth(2).as_deref() == Some("--rtt") {
        let n = std::env::args().nth(3).and_then(|s| s.parse().ok()).unwrap_or(20);
        return rtt_step(&addr, n).await;
    }
    // только мини-режим «Хамелеон» (модуль chameleon; docs/CHAMELEON-MODE.md) — тестовый сервер, меняет мир
    if std::env::args().nth(2).as_deref() == Some("--cham-maps") {
        tokio::time::timeout(std::time::Duration::from_secs(90), cham_maps_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    if std::env::args().nth(2).as_deref() == Some("--chameleon") {
        tokio::time::timeout(std::time::Duration::from_secs(90), chameleon_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // только редактор НПС (модуль npc, MC189|NpcEd; docs/LOBBY.md)
    if std::env::args().nth(2).as_deref() == Some("--npced") {
        tokio::time::timeout(std::time::Duration::from_secs(60), npced_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // режим на 1.21.11 (docs/DUAL.md): без MC189|Caps — отказ, с ним — адрес и пропуск
    if std::env::args().nth(2).as_deref() == Some("--dual") {
        tokio::time::timeout(std::time::Duration::from_secs(60), dual_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // «провод» для проверки меню-холстов (docs/GPT-MENU.md): --canvas-relay <порт> <ник>
    if std::env::args().nth(2).as_deref() == Some("--canvas-relay") {
        let port = std::env::args().nth(3).context("порт")?;
        return canvas_relay(&addr, &port, &std::env::args().nth(4).context("ник")?).await;
    }
    // мигание блоков при быстрой стройке (main.rs apply_block_ex, stream.rs Recent)
    if std::env::args().nth(2).as_deref() == Some("--blink") {
        tokio::time::timeout(std::time::Duration::from_secs(90), blink_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // стойки для брони и модули клиента (lobby.rs, clientmods.rs, модуль stands; docs/STANDS.md)
    if std::env::args().nth(2).as_deref() == Some("--stands") {
        tokio::time::timeout(std::time::Duration::from_secs(90), stands_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // голограммы-холсты (модуль holograms, docs/HOLO2.md): убирает за собой
    if std::env::args().nth(2).as_deref() == Some("--holo") {
        tokio::time::timeout(std::time::Duration::from_secs(90), holo_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // зоны нажатия НПС (модуль npc, docs/NPC-HITBOX.md): убирает за собой
    if std::env::args().nth(2).as_deref() == Some("--npc-hitbox") {
        tokio::time::timeout(std::time::Duration::from_secs(60), npc_hitbox_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // роли и права (модуль roles + perms.rs, docs/ROLES.md): убирает за собой
    if std::env::args().nth(2).as_deref() == Some("--roles") {
        tokio::time::timeout(std::time::Duration::from_secs(90), roles_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // регионы (модуль regions + zone.rs, docs/REGIONS.md): площадка далеко от всех, убирает за собой
    if std::env::args().nth(2).as_deref() == Some("--editor") {
        tokio::time::timeout(std::time::Duration::from_secs(120), editor_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    if std::env::args().nth(2).as_deref() == Some("--regions") {
        tokio::time::timeout(std::time::Duration::from_secs(120), regions_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // закреплённые предметы лобби (locks.rs + модуль lobbyitems, docs/LOBBY-ITEMS.md)
    if std::env::args().nth(2).as_deref() == Some("--lobby-items") {
        tokio::time::timeout(std::time::Duration::from_secs(90), lobby_items_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // головы с картинкой (heads.rs + модуль heads, docs/HEADS.md); нужна база heads/heads.json у сервера
    if std::env::args().nth(2).as_deref() == Some("--heads") {
        tokio::time::timeout(std::time::Duration::from_secs(90), heads_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // только меню выбора режима (modes.rs, docs/MODES-MENU.md)
    if std::env::args().nth(2).as_deref() == Some("--modes") {
        tokio::time::timeout(std::time::Duration::from_secs(60), modes_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // только звук установки блока свежей версии (медь → mc189s:block.copper.place)
    if std::env::args().nth(2).as_deref() == Some("--sounds") {
        tokio::time::timeout(std::time::Duration::from_secs(60), sounds_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // только лобби (lobby.rs + модули holograms, npc, cases; docs/LOBBY.md §8)
    if std::env::args().nth(2).as_deref() == Some("--lobby") {
        tokio::time::timeout(std::time::Duration::from_secs(120), lobby_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // только команды администратора (admin.rs): время, погода, режим, телепорт, лечение, очистка, кик, бан
    if std::env::args().nth(2).as_deref() == Some("--admin") {
        tokio::time::timeout(std::time::Duration::from_secs(120), admin_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // только шаг SAO (сервер с MC189_MODE=sao; docs/SAO-MODE.md §8)
    if std::env::args().nth(2).as_deref() == Some("--sao") {
        tokio::time::timeout(std::time::Duration::from_secs(120), sao_step(&addr)).await??;
        println!("ВСЁ ОК");
        return Ok(());
    }
    // MC189_BOT_MODE=sao: полный прогон на сервере режима sao — шаг SAO, космические шаги (8, 13, 18, 21, 22, 24, 25,
    // 34–39) пропускаются, шаги, завязанные на камень Земли ниже y = 0, проверяют плоский мир
    let sao = bot_sao();

    // 1. список серверов
    let mut s = Bot::connect(&addr, 1).await?;
    s.send(Buf::packet(0).take()).await?;
    let p = s.recv().await?;
    let mut r = Reader::new(&p);
    r.varint()?;
    println!("1) статус: {}", r.string(32767)?);
    s.send(Buf::packet(1).i64(12345).take()).await?;
    let p = s.recv().await?;
    let mut r = Reader::new(&p);
    r.varint()?;
    assert_eq!(r.i64()?, 12345);
    println!("   пинг ок");
    if sao {
        tokio::time::timeout(std::time::Duration::from_secs(120), sao_step(&addr)).await??;
    }

    // 2. вход первого бота
    println!("2) вход BotA");
    let mut a = Bot::login(&addr, "BotA").await?;
    let mut sa = Stats::default();
    let pl = a.wait_for(0x08, &mut sa).await?;
    let mut r = Reader::new(&pl);
    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
    println!("   позиция {x} {y} {z}, чанков до позиции: {}", sa.chunks);
    if sa.chunks < 289 {
        bail!("пришло мало чанков");
    }
    a.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;

    // 3. второй бот — оба должны увидеть друг друга
    println!("3) вход BotB");
    let mut b = Bot::login(&addr, "BotB").await?;
    let mut sb = Stats::default();
    let pl = b.wait_for(0x08, &mut sb).await?;
    let mut r = Reader::new(&pl);
    let (bx0, by0, bz0) = (r.f64()?, r.f64()?, r.f64()?);
    b.send(Buf::packet(0x06).f64(bx0).f64(by0).f64(bz0).f32(0.0).f32(0.0).bool(true).take()).await?;
    a.wait_for(0x0C, &mut sa).await?;
    println!("   BotA увидел BotB (spawn player)");
    if sb.spawns < 1 {
        bail!("BotB не получил spawn player для BotA");
    }
    println!("   BotB увидел BotA");

    // 4. чат
    b.send(Buf::packet(0x01).string("привет от B").take()).await?;
    loop {
        let body = a.wait_for(0x02, &mut sa).await?;
        let mut r = Reader::new(&body);
        let s = r.string(32767)?;
        if s.contains("привет от B") {
            println!("4) чат дошёл: {s}");
            sa.chats.push(s);
            break;
        }
    }

    // 5. стройка: B ставит камень на (3,4,3), A получает Block Change
    let mut slot = Buf::default();
    slot.i16(1).u8(1).i16(0).u8(0);
    let gy = y as i32 - 1; // клиентский Y травы
    b.send(Buf::packet(0x08).position(3, gy, 3).u8(1).bytes(&slot.0).u8(8).u8(16).u8(8).take()).await?;
    let body = a.wait_for(0x23, &mut sa).await?;
    let mut r = Reader::new(&body);
    let pos = r.position()?;
    let st = r.varint()?;
    println!("5) поставлен блок {pos:?} = {} ", st >> 4);
    // звук установки (в 1.8.9 его шлёт сервер, и самому строителю)
    let snd = b.wait_for(0x29, &mut sb).await?;
    if Reader::new(&snd).string(256)? != "dig.stone" {
        bail!("5) звук установки камня не dig.stone");
    }
    println!("5) звук установки: dig.stone");
    if pos != (3, gy + 1, 3) || st >> 4 != 1 {
        bail!("не тот блок");
    }
    // ломаем (креатив: status 0)
    b.send(Buf::packet(0x07).i8(0).position(3, gy + 1, 3).i8(1).take()).await?;
    let body = a.wait_for(0x23, &mut sa).await?;
    let mut r = Reader::new(&body);
    let _ = r.position()?;
    if r.varint()? != 0 {
        bail!("блок не сломан");
    }
    println!("   сломан");

    // 5б. блоки новых версий: ступеньки смотрят по взгляду (yaw 90 — на запад → meta 1),
    //     полублок снизу, клик по его верху — двойной (meta 2)
    b.send(Buf::packet(0x05).f32(90.0).f32(0.0).bool(true).take()).await?;
    let place = |id: i16| {
        let mut s = Buf::default();
        s.i16(id).u8(1).i16(0).u8(0);
        s.0
    };
    async fn change_at(a: &mut Bot, sa: &mut Stats, at: (i32, i32, i32)) -> Result<i32> {
        loop {
            let body = a.wait_for(0x23, sa).await?;
            let mut r = Reader::new(&body);
            if r.position()? == at {
                return Ok(r.varint()?);
            }
        }
    }
    let at = (3, gy + 1, 3);
    b.send(Buf::packet(0x08).position(3, gy, 3).u8(1).bytes(&place(221)).u8(8).u8(16).u8(8).take()).await?;
    let st = change_at(&mut a, &mut sa, at).await?;
    if st != (221 << 4 | 1) {
        bail!("ступеньки: {} meta {}, ждал 221 meta 1", st >> 4, st & 15);
    }
    b.send(Buf::packet(0x07).i8(0).position(3, gy + 1, 3).i8(1).take()).await?;
    change_at(&mut a, &mut sa, at).await?;
    b.send(Buf::packet(0x08).position(3, gy, 3).u8(1).bytes(&place(220)).u8(8).u8(16).u8(8).take()).await?;
    let st = change_at(&mut a, &mut sa, at).await?;
    b.send(Buf::packet(0x08).position(3, gy + 1, 3).u8(1).bytes(&place(220)).u8(8).u8(8).u8(8).take()).await?;
    let st2 = change_at(&mut a, &mut sa, at).await?;
    if st != 220 << 4 || st2 != (220 << 4 | 2) {
        bail!("полублок: {} → {}, ждал 220:0 → 220:2", st, st2);
    }
    b.send(Buf::packet(0x07).i8(0).position(3, gy + 1, 3).i8(1).take()).await?;
    change_at(&mut a, &mut sa, at).await?;
    // калитка (id 873) смотрит как игрок (yaw 90 → запад, meta 1); правый клик открывает (бит 4) и закрывает
    b.send(Buf::packet(0x08).position(3, gy, 3).u8(1).bytes(&place(873)).u8(8).u8(16).u8(8).take()).await?;
    let st = change_at(&mut a, &mut sa, at).await?;
    b.send(Buf::packet(0x08).position(3, gy + 1, 3).u8(1).bytes(&place(873)).u8(8).u8(8).u8(8).take()).await?;
    let open = change_at(&mut a, &mut sa, at).await?;
    b.send(Buf::packet(0x08).position(3, gy + 1, 3).u8(1).bytes(&place(873)).u8(8).u8(8).u8(8).take()).await?;
    let shut = change_at(&mut a, &mut sa, at).await?;
    if st != (873 << 4 | 1) || open != (873 << 4 | 5) || shut != (873 << 4 | 1) {
        bail!("калитка: {st} → {open} → {shut}, ждал 873:1 → 873:5 → 873:1");
    }
    b.send(Buf::packet(0x07).i8(0).position(3, gy + 1, 3).i8(1).take()).await?;
    change_at(&mut a, &mut sa, at).await?;
    // люк (id 874): на пол игра его не кладёт; к боку камня — прижат к нему (грань запад → meta 2), правый клик открывает (4)
    b.send(Buf::packet(0x08).position(3, gy, 3).u8(1).bytes(&place(874)).u8(8).u8(16).u8(8).take()).await?;
    let wall = (4, gy + 1, 3);
    b.send(Buf::packet(0x08).position(4, gy, 3).u8(1).bytes(&place(1)).u8(8).u8(16).u8(8).take()).await?;
    change_at(&mut a, &mut sa, wall).await?;
    b.send(Buf::packet(0x08).position(4, gy + 1, 3).u8(4).bytes(&place(874)).u8(16).u8(4).u8(8).take()).await?;
    let st = change_at(&mut a, &mut sa, at).await?;
    b.send(Buf::packet(0x08).position(3, gy + 1, 3).u8(1).bytes(&place(874)).u8(8).u8(8).u8(8).take()).await?;
    let open = change_at(&mut a, &mut sa, at).await?;
    if st != (874 << 4 | 2) || open != (874 << 4 | 6) {
        bail!("люк: {st} → {open}, ждал 874:2 → 874:6");
    }
    b.send(Buf::packet(0x07).i8(0).position(3, gy + 1, 3).i8(1).take()).await?;
    change_at(&mut a, &mut sa, at).await?;
    b.send(Buf::packet(0x07).i8(0).position(4, gy + 1, 3).i8(1).take()).await?;
    change_at(&mut a, &mut sa, wall).await?;
    // обычные блоки игры (взгляд на запад, клик по полу): поворот как у клиента (placing.rs)
    for (id, dmg, want) in [(53i16, 0i16, 53u16 << 4 | 1), (17, 1, 17 << 4 | 1), (61, 0, 61 << 4 | 5), (85, 0, 85 << 4), (107, 0, 107 << 4 | 1), (50, 0, 50 << 4 | 5), (44, 3, 44 << 4 | 3),
                            (86, 0, 86 << 4 | 3), (145, 1, 145 << 4 | 6), (331, 0, 55 << 4), (356, 0, 93 << 4 | 3), (18, 2, 18 << 4 | 6)] {
        let mut s = Buf::default();
        s.i16(id).u8(1).i16(dmg).u8(0);
        b.send(Buf::packet(0x08).position(3, gy, 3).u8(1).bytes(&s.0).u8(8).u8(16).u8(8).take()).await?;
        let st = change_at(&mut a, &mut sa, at).await?;
        if st != want as i32 {
            bail!("обычный блок {id}:{dmg}: встал {}:{}, ждал {}:{}", st >> 4, st & 15, want >> 4, want & 15);
        }
        if id == 44 {
            // вторая половинка на первую — двойной (43)
            b.send(Buf::packet(0x08).position(3, gy + 1, 3).u8(1).bytes(&s.0).u8(8).u8(8).u8(8).take()).await?;
            let d = change_at(&mut a, &mut sa, at).await?;
            if d != 43 << 4 | 3 {
                bail!("полублок игры не собрался в двойной: {}:{}", d >> 4, d & 15);
            }
        }
        b.send(Buf::packet(0x07).i8(0).position(3, gy + 1, 3).i8(1).take()).await?;
        change_at(&mut a, &mut sa, at).await?;
    }
    // дверь и кровать игры — из двух половин; ломаются целиком
    for (id, parts) in [(324i16, [(at, 64u16 << 4 | 2), ((3, gy + 2, 3), 64 << 4 | 8)]), (355, [(at, 26 << 4 | 1), ((2, gy + 1, 3), 26 << 4 | 9)])] {
        b.send(Buf::packet(0x08).position(3, gy, 3).u8(1).bytes(&place(id)).u8(8).u8(16).u8(8).take()).await?;
        for (p, want) in parts {
            let st = change_at(&mut a, &mut sa, p).await?;
            if st != want as i32 {
                bail!("{id}: в {p:?} встал {}:{}, ждал {}:{}", st >> 4, st & 15, want >> 4, want & 15);
            }
        }
        b.send(Buf::packet(0x07).i8(0).position(3, gy + 1, 3).i8(1).take()).await?;
        for (p, _) in parts {
            if change_at(&mut a, &mut sa, p).await? != 0 {
                bail!("{id}: половина в {p:?} осталась");
            }
        }
    }
    println!("5а) обычные блоки игры: ступеньки, брёвна, печь, калитка, факел, полублок в двойной, тыква, наковальня, редстоун, повторитель, листва, дверь, кровать");
    // дверь (id 929, дубовая): клик по верху земли кладёт обе половинки (yaw 90 → смотрит на запад → нижняя meta 2, верхняя 8)
    let at2 = (3, gy + 2, 3);
    b.send(Buf::packet(0x08).position(3, gy, 3).u8(1).bytes(&place(929)).u8(8).u8(16).u8(8).take()).await?;
    let low = change_at(&mut a, &mut sa, at).await?;
    let up = change_at(&mut a, &mut sa, at2).await?;
    if low != (929 << 4 | 2) || up != (929 << 4 | 8) {
        bail!("дверь: низ {low}, верх {up}, ждал {} и {}", 929 << 4 | 2, 929 << 4 | 8);
    }
    // правый клик по ВЕРХНЕЙ половинке открывает нижнюю (бит 4), повторный по нижней — закрывает
    b.send(Buf::packet(0x08).position(3, gy + 2, 3).u8(1).bytes(&place(929)).u8(8).u8(8).u8(8).take()).await?;
    let open = change_at(&mut a, &mut sa, at).await?;
    b.send(Buf::packet(0x08).position(3, gy + 1, 3).u8(1).bytes(&place(929)).u8(8).u8(8).u8(8).take()).await?;
    let shut = change_at(&mut a, &mut sa, at).await?;
    if open != (929 << 4 | 6) || shut != (929 << 4 | 2) {
        bail!("дверь: открыть {open}, закрыть {shut}, ждал {} и {}", 929 << 4 | 6, 929 << 4 | 2);
    }
    // ломаем верхнюю — исчезают обе
    b.send(Buf::packet(0x07).i8(0).position(3, gy + 2, 3).i8(1).take()).await?;
    let up = change_at(&mut a, &mut sa, at2).await?;
    let low = change_at(&mut a, &mut sa, at).await?;
    if up != 0 || low != 0 {
        bail!("дверь: после слома верх {up}, низ {low}, ждал воздух и воздух");
    }
    // кнопка (905) на полу: meta 5 (смотрит вверх); нажатие ставит бит 8, через ~1,5 с сама отпускается
    b.send(Buf::packet(0x08).position(3, gy, 3).u8(1).bytes(&place(905)).u8(8).u8(16).u8(8).take()).await?;
    let st = change_at(&mut a, &mut sa, at).await?;
    b.send(Buf::packet(0x08).position(3, gy + 1, 3).u8(1).bytes(&place(905)).u8(8).u8(8).u8(8).take()).await?;
    let pressed = change_at(&mut a, &mut sa, at).await?;
    let released = change_at(&mut a, &mut sa, at).await?;
    if st != (905 << 4 | 5) || pressed != (905 << 4 | 13) || released != (905 << 4 | 5) {
        bail!("кнопка: {st} → {pressed} → {released}, ждал 905:5 → 905:13 → 905:5");
    }
    b.send(Buf::packet(0x07).i8(0).position(3, gy + 1, 3).i8(1).take()).await?;
    change_at(&mut a, &mut sa, at).await?;
    // нажимная плита (906) и моховой ковёр (927) — meta 0
    for id in [906i16, 927] {
        b.send(Buf::packet(0x08).position(3, gy, 3).u8(1).bytes(&place(id)).u8(8).u8(16).u8(8).take()).await?;
        let st = change_at(&mut a, &mut sa, at).await?;
        if st != (id as i32) << 4 {
            bail!("плита/ковёр {id}: {st}, ждал meta 0");
        }
        b.send(Buf::packet(0x07).i8(0).position(3, gy + 1, 3).i8(1).take()).await?;
        change_at(&mut a, &mut sa, at).await?;
    }
    // факелы, фонарь, стержень, цепь, веер, камнерез, свеча (клик по верху земли, yaw 90 — на запад): ожидаемая meta по виду блока
    for (name, want) in [("copper_torch", 5u16), ("soul_torch", 5), ("lantern", 1), ("end_rod", 1), ("iron_chain", 0), ("tube_coral_fan", 1),
                         ("amethyst_cluster", 1), ("stonecutter", 5), ("candle", 0)] {
        let id = crate::blocks::id_by_name(name).ok_or_else(|| anyhow::anyhow!("нет блока {name}"))? as i16;
        b.send(Buf::packet(0x08).position(3, gy, 3).u8(1).bytes(&place(id)).u8(8).u8(16).u8(8).take()).await?;
        let st = change_at(&mut a, &mut sa, at).await?;
        if st != (id as i32) << 4 | want as i32 {
            bail!("{name}: {} meta {}, ждал meta {want}", st >> 4, st & 15);
        }
        b.send(Buf::packet(0x07).i8(0).position(3, gy + 1, 3).i8(1).take()).await?;
        change_at(&mut a, &mut sa, at).await?;
    }
    // двухэтажное растение (кувшинница): обе половинки, слом верхней убирает обе
    let id = crate::blocks::id_by_name("pitcher_plant").unwrap() as i16;
    b.send(Buf::packet(0x08).position(3, gy, 3).u8(1).bytes(&place(id)).u8(8).u8(16).u8(8).take()).await?;
    let low = change_at(&mut a, &mut sa, at).await?;
    let up = change_at(&mut a, &mut sa, at2).await?;
    if low != (id as i32) << 4 || up != (id as i32) << 4 | 8 {
        bail!("кувшинница: низ {low}, верх {up}, ждал meta 0 и 8");
    }
    b.send(Buf::packet(0x07).i8(0).position(3, gy + 2, 3).i8(1).take()).await?;
    let up = change_at(&mut a, &mut sa, at2).await?;
    let low = change_at(&mut a, &mut sa, at).await?;
    if up != 0 || low != 0 {
        bail!("кувшинница: после слома верх {up}, низ {low}");
    }
    println!("5б) новые блоки: ступеньки повёрнуты по взгляду, полублок собрался в двойной, калитка и люк открываются, дверь/кнопка/плита/ковёр, факелы/фонарь/цепь/веер/свеча, двухэтажное растение");

    // 6. движение B видно A
    b.send(Buf::packet(0x04).f64(5.5).f64(y).f64(5.5).bool(true).take()).await?;
    let body = a.wait_for(0x18, &mut sa).await?;
    let mut r = Reader::new(&body);
    r.varint()?;
    println!("6) телепорт B у A: x={}", r.i32()? as f64 / 32.0);

    // 7. выход B
    drop(b);
    a.wait_for(0x13, &mut sa).await?;
    println!("7) BotB вышел — сущность удалена у A");

    if !sao {
        // 8. /bench: телепорт в зону замеров, тяжёлые чанки, стройка запрещена
        a.send(Buf::packet(0x01).string("/bench").take()).await?;
        let body = a.wait_for(0x08, &mut sa).await?;
        let mut r = Reader::new(&body);
        let (bx, by, bz) = (r.f64()?, r.f64()?, r.f64()?);
        println!("8) /bench → {bx} {by} {bz}");
        a.send(Buf::packet(0x06).f64(bx).f64(by).f64(bz).f32(-90.0).f32(18.0).bool(false).take()).await?;
        let (mut n, mut bytes, mut sections) = (0usize, 0usize, 0u32);
        while n < 289 {
            let p = a.recv().await?;
            let mut r = Reader::new(&p);
            if r.varint()? == 0x21 {
                let (_cx, _cz, _gu, mask) = (r.i32()?, r.i32()?, r.bool()?, r.u16()?);
                if mask != 0 {
                    n += 1;
                    bytes += p.len();
                    sections += mask.count_ones();
                }
            }
        }
        println!("   чанков сцены {n}, секций в среднем {:.1}, {:.0} КБ сырых данных", sections as f64 / n as f64, bytes as f64 / 1024.0);
        let mut slot = Buf::default();
        slot.i16(1).u8(1).i16(0).u8(0);
        a.send(Buf::packet(0x08).position(9620, 200, 0).u8(1).bytes(&slot.0).u8(8).u8(16).u8(8).take()).await?;
        loop {
            let body = a.wait_for(0x02, &mut sa).await?;
            let mut r = Reader::new(&body);
            let s = r.string(32767)?;
            if s.contains("строить нельзя") {
                println!("   стройка в зоне запрещена: ок");
                break;
            }
        }
    }

    // 9. высота: /y, сдвиг окна при полёте, стройка на 99000
    for h in [99000, -99000, 1000] {
        a.send(Buf::packet(0x01).string(&format!("/y {h}")).take()).await?;
        let body = a.wait_for(0x08, &mut sa).await?;
        let mut r = Reader::new(&body);
        let (x, cy, z) = (r.f64()?, r.f64()?, r.f64()?);
        a.send(Buf::packet(0x06).f64(x).f64(cy).f64(z).f32(0.0).f32(0.0).bool(false).take()).await?;
        let (n, secs) = count_chunks(&mut a).await?;
        println!("9) /y {h} → клиентский Y {cy}, столбцов {n}, секций в среднем {:.1}", secs as f64 / n as f64);
        if secs < n as u32 {
            bail!("есть столбцы без секций — клиент 1.8 их выгрузит");
        }
        if !(48.0..=208.0).contains(&cy) || n < 289 {
            bail!("окно не там");
        }
        if h == 99000 {
            let mut slot = Buf::default();
            slot.i16(1).u8(1).i16(0).u8(0);
            let py = cy as i32 - 3;
            a.send(Buf::packet(0x08).position(0, py, 0).u8(1).bytes(&slot.0).u8(8).u8(16).u8(8).take()).await?;
            let body = a.wait_for(0x23, &mut sa).await?;
            let mut r = Reader::new(&body);
            let pos = r.position()?;
            let st = r.varint()?;
            println!("   блок на высоте {}: клиентский {:?} = {}", 99000 - 3 + 1, pos, st >> 4);
            if pos.1 != py + 1 || st >> 4 != 1 {
                bail!("стройка на высоте не работает");
            }
        }
        if h == 1000 {
            // летим вверх к краю окна → сервер сам сдвигает окно
            a.send(Buf::packet(0x06).f64(x).f64(215.0).f64(z).f32(0.0).f32(0.0).bool(false).take()).await?;
            let body = a.wait_for(0x08, &mut sa).await?;
            let mut r = Reader::new(&body);
            let (_, ny, _, _, _, flags) = (r.f64()?, r.f64()?, r.f64()?, r.f32()?, r.f32()?, r.i8()?);
            let world = 215.0 - cy + 1000.0;
            println!("   сдвиг окна: был Y {cy} → 215, новый клиентский Y {ny} (мировой {world}), флаги {flags:#x}");
            if flags != 0x1D || !(100.0..=160.0).contains(&ny) {
                bail!("сдвиг окна неверный");
            }
            a.send(Buf::packet(0x06).f64(x).f64(ny).f64(z).f32(0.0).f32(0.0).bool(false).take()).await?;
            let (n, _) = count_chunks(&mut a).await?;
            println!("   столбцы пересланы: {n}");
        }
    }
    // 10. клиент со сдвигом окна: приветствие, бесшовный сдвиг, новые секции, подтверждение
    println!("10) вход BotC (клиент со сдвигом окна)");
    let mut c = Bot::login(&addr, "BotC").await?;
    let mut sc = Stats::default();
    c.send(Buf::packet(0x17).string("MC189|Hi").take()).await?;
    let pl = c.wait_for(0x08, &mut sc).await?; // позиция при входе уходит раньше ответа на приветствие
    let mut r = Reader::new(&pl);
    let (x, cy, z) = (r.f64()?, r.f64()?, r.f64()?);
    c.send(Buf::packet(0x06).f64(x).f64(cy).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
    let win = wait_payload(&mut c, &mut sc, "MC189|Win").await?;
    println!("   приветствие: окно {}", i32::from_be_bytes(win[0..4].try_into()?));
    c.send(Buf::packet(0x01).string("/y 1000").take()).await?;
    let w0 = i32::from_be_bytes(wait_payload(&mut c, &mut sc, "MC189|Win").await?[0..4].try_into()?);
    let pl = c.wait_for(0x08, &mut sc).await?;
    let mut r = Reader::new(&pl);
    let (x, cy, z) = (r.f64()?, r.f64()?, r.f64()?);
    c.send(Buf::packet(0x06).f64(x).f64(cy).f64(z).f32(0.0).f32(0.0).bool(false).take()).await?;
    count_chunks(&mut c).await?;
    println!("   /y 1000: окно {w0}, клиентский Y {cy}");
    // летим вверх до клиентского 180 (порог 172) → сервер шлёт MC189|Shift без телепорта
    c.send(Buf::packet(0x06).f64(x).f64(180.0).f64(z).f32(0.0).f32(0.0).bool(false).take()).await?;
    let (mut k, mut nw, mut secs, mut cols, mut tp) = (0, 0, 0u32, 0usize, false);
    loop {
        let p = c.recv().await?;
        let mut r = Reader::new(&p);
        match r.varint()? {
            0x08 => tp = true,
            0x3F => {
                let ch = r.string(64)?;
                let d = r.rest();
                if ch == "MC189|Shift" {
                    k = i32::from_be_bytes(d[0..4].try_into()?);
                    nw = i32::from_be_bytes(d[4..8].try_into()?);
                } else if ch == "MC189|Sec" {
                    let mask = u16::from_be_bytes(d[8..10].try_into()?);
                    let n = mask.count_ones();
                    if d.len() != 10 + n as usize * 8192 {
                        bail!("размер MC189|Sec не сходится");
                    }
                    let lo = if k > 0 { 16 - k } else { 0 };
                    let hi = if k > 0 { 16 } else { -k };
                    for i in 0..16 {
                        if mask & (1 << i) != 0 && !(lo..hi).contains(&i) {
                            bail!("секция {i} вне освободившихся {lo}..{hi}");
                        }
                    }
                    secs += n;
                    cols += 1;
                    if cols == 289 {
                        break;
                    }
                }
            }
            _ => {}
        }
    }
    let world = 1000.0 - cy + 180.0;
    let ny = world - nw as f64;
    println!("   сдвиг на {k} секц.: окно {w0} → {nw}, столбцов {cols}, непустых секций {secs}, телепорт: {tp}");
    if tp || k == 0 || nw != w0 + 16 * k {
        bail!("сдвиг не бесшовный");
    }
    c.send(Buf::packet(0x17).string("MC189|Ack").i32(nw).take()).await?;
    // после подтверждения клиент шлёт координаты уже в новом окне
    c.send(Buf::packet(0x06).f64(x).f64(ny).f64(z).f32(0.0).f32(0.0).bool(false).take()).await?;
    let mut slot = Buf::default();
    slot.i16(1).u8(1).i16(0).u8(0);
    let py = ny as i32 - 3;
    c.send(Buf::packet(0x08).position(x as i32, py, z as i32).u8(1).bytes(&slot.0).u8(8).u8(16).u8(8).take()).await?;
    let body = c.wait_for(0x23, &mut sc).await?;
    let mut r = Reader::new(&body);
    let pos = r.position()?;
    println!("   после сдвига: клиентский Y {ny} (мировой {world}), блок поставлен в клиентский {:?} → мировой Y {}", pos, pos.1 + nw);
    if pos.1 != py + 1 {
        bail!("координаты после сдвига перепутаны");
    }
    // ещё раз вверх — сдвиг повторяется (нет зависания в ожидании подтверждения)
    c.send(Buf::packet(0x06).f64(x).f64(ny + 50.0).f64(z).f32(0.0).f32(0.0).bool(false).take()).await?;
    let d = wait_payload(&mut c, &mut sc, "MC189|Shift").await?;
    println!("   второй сдвиг: {} секц.", i32::from_be_bytes(d[0..4].try_into()?));
    let nw2 = i32::from_be_bytes(d[4..8].try_into()?);
    c.send(Buf::packet(0x17).string("MC189|Ack").i32(nw2).take()).await?;
    // у земли вниз: новые секции снизу — с камнем
    c.send(Buf::packet(0x01).string("/y 60").take()).await?;
    let _ = wait_payload(&mut c, &mut sc, "MC189|Win").await?;
    let pl = c.wait_for(0x08, &mut sc).await?;
    let mut r = Reader::new(&pl);
    let (x, cy, z) = (r.f64()?, r.f64()?, r.f64()?);
    c.send(Buf::packet(0x06).f64(x).f64(cy).f64(z).f32(0.0).f32(0.0).bool(false).take()).await?;
    count_chunks(&mut c).await?;
    c.send(Buf::packet(0x06).f64(x).f64(cy - 45.0).f64(z).f32(0.0).f32(0.0).bool(false).take()).await?;
    let d = wait_payload(&mut c, &mut sc, "MC189|Shift").await?;
    let k = i32::from_be_bytes(d[0..4].try_into()?);
    let (mut n, mut secs, mut stone) = (0, 0u32, 0usize);
    while n < 289 {
        let d = wait_payload(&mut c, &mut sc, "MC189|Sec").await?;
        let mask = u16::from_be_bytes(d[8..10].try_into()?);
        secs += mask.count_ones();
        stone += d[10..].chunks_exact(2).filter(|b| u16::from_le_bytes([b[0], b[1]]) == 1 << 4).count();
        n += 1;
    }
    println!("   сдвиг вниз у земли: {k} секц., непустых секций {secs}, блоков камня {stone}");
    // sao: ниже y = 0 воздух — новые секции снизу пустые, камня нет
    if k >= 0 || (!sao && (secs == 0 || stone == 0)) {
        bail!("новые секции снизу не пришли");
    }

    // 11. клиент высокого мира (Hi v2): окно 2048, свои столбцы, слои по вертикали, редкий сдвиг
    println!("11) вход BotT (высокий мир, дальность 4)");
    let mut t = Bot::login(&addr, "BotT").await?;
    let mut st = Stats::default();
    t.send(Buf::packet(0x15).string("ru_RU").i8(4).i8(0).bool(true).u8(0x7F).take()).await?;
    let pl = t.wait_for(0x08, &mut st).await?; // позиция обычного входа
    let mut r = Reader::new(&pl);
    let (x0, y0, z0) = (r.f64()?, r.f64()?, r.f64()?);
    t.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0).f32(0.0).f32(0.0).bool(true).take()).await?;
    t.send(Buf::packet(0x17).string("MC189|Hi").i32(2).i32(0).take()).await?; // вертикаль = горизонталь
    let win = wait_payload(&mut t, &mut st, "MC189|Win").await?;
    let wy = i32::from_be_bytes(win[0..4].try_into()?);
    let h = i32::from_be_bytes(win[4..8].try_into()?);
    let pl = t.wait_for(0x08, &mut st).await?;
    let mut r = Reader::new(&pl);
    let (x, cy, z) = (r.f64()?, r.f64()?, r.f64()?);
    t.send(Buf::packet(0x06).f64(x).f64(cy).f64(z).f32(0.0).f32(0.0).bool(false).take()).await?;
    println!("   окно {wy}, высота {h}, клиентский Y {cy} (мировой {})", cy + wy as f64);
    if h != 2048 || !(900.0..1150.0).contains(&cy) {
        bail!("окно высокого клиента неверное");
    }
    // столбцы: 9×9 при дальности 4
    let mut cols = std::collections::HashMap::new();
    while cols.len() < 81 {
        let body = t.wait_for(0x3F, &mut st).await?;
        let mut r = Reader::new(&body);
        let ch = r.string(64)?;
        let d = r.rest();
        if ch == "MC189|Col" {
            let (cx, cz) = (i32::from_be_bytes(d[0..4].try_into()?), i32::from_be_bytes(d[4..8].try_into()?));
            let mut idx = Vec::new();
            let mut at = 9;
            for _ in 0..d[8] {
                idx.push(d[at] as i32 + (wy >> 4));
                at += 8193;
            }
            cols.insert((cx, cz), idx);
        }
    }
    let spawn = &cols[&(0, 0)];
    println!("   столбцов {}, в столбце спавна кубы {:?} (закрытый камень ниже не прислан)", cols.len(), spawn);
    if sao {
        // плоский мир: только куб 0 (бедрок, земля, трава), ниже воздух
        if !spawn.contains(&0) || spawn.contains(&-1) {
            bail!("плоский мир: в столбце спавна ожидался куб 0 и не ожидался -1");
        }
    } else if !spawn.contains(&-1) || !spawn.contains(&0) || spawn.contains(&-4) {
        bail!("в столбце спавна ожидались кубы -1 и 0, а закрытый камень (-4) — нет");
    }
    // стройка на высоте 100 — приходит секцией
    let mut slot = Buf::default();
    slot.i16(1).u8(1).i16(0).u8(0);
    t.send(Buf::packet(0x08).position(0, 99 - wy, 0).u8(1).bytes(&slot.0).u8(8).u8(16).u8(8).take()).await?;
    let d = wait_payload(&mut t, &mut st, "MC189|Sec").await?;
    println!("   стройка на y=100: секция куба {} столбца ({}, {})", d[9] as i32 + (wy >> 4), i32::from_be_bytes(d[0..4].try_into()?), i32::from_be_bytes(d[4..8].try_into()?));
    if d[9] as i32 + (wy >> 4) != 6 {
        bail!("ожидался куб 6");
    }
    if !sao {
        // вскрываем закрытый камень на y=-20 (куб -2): приходят он и сплошные соседи
        t.send(Buf::packet(0x07).i8(0).position(0, -20 - wy, 0).i8(1).take()).await?;
        let mut got = Vec::new();
        while got.len() < 5 {
            let d = wait_payload(&mut t, &mut st, "MC189|Sec").await?;
            let (cx, cz) = (i32::from_be_bytes(d[0..4].try_into()?), i32::from_be_bytes(d[4..8].try_into()?));
            let mut ys = Vec::new();
            let mut at = 9;
            for _ in 0..d[8] {
                ys.push(d[at] as i32 + (wy >> 4));
                at += 8193;
            }
            got.push(((cx, cz), ys));
        }
        println!("   вскрыт куб -2: {:?}", got);
        if !got.iter().any(|(c, ys)| *c == (0, 0) && ys.contains(&-2) && ys.contains(&-3) && ys.contains(&-1)) {
            bail!("не пришли соседи вскрытого куба");
        }
    }

    // подъём до y=60: в дальность входят кубы 5..7 — куб 6 (с блоком) приходит слоем
    t.send(Buf::packet(0x06).f64(x).f64((60 - wy) as f64).f64(z).f32(0.0).f32(0.0).bool(false).take()).await?;
    let d = wait_payload(&mut t, &mut st, "MC189|Sec").await?;
    println!("   подъём: слой с кубом {} столбца ({}, {})", d[9] as i32 + (wy >> 4), i32::from_be_bytes(d[0..4].try_into()?), i32::from_be_bytes(d[4..8].try_into()?));
    // редкий сдвиг окна: выше клиентского 1536
    let up = 1600.0;
    t.send(Buf::packet(0x06).f64(x).f64(up).f64(z).f32(0.0).f32(0.0).bool(false).take()).await?;
    let d = wait_payload(&mut t, &mut st, "MC189|Shift").await?;
    let (k, nw) = (i32::from_be_bytes(d[0..4].try_into()?), i32::from_be_bytes(d[4..8].try_into()?));
    let world = up + wy as f64;
    println!("   сдвиг окна: {k} секц., окно {wy} → {nw}, мировой Y {world}, клиентский теперь {}", world - nw as f64);
    if nw != wy + 16 * k || !(900.0..1150.0).contains(&(world - nw as f64)) {
        bail!("сдвиг окна высокого клиента неверный");
    }
    t.send(Buf::packet(0x17).string("MC189|Ack").i32(nw).take()).await?;
    // уборка: вернуть мир как был (блок на y=100 убрать, камень на y=-20 вернуть)
    t.send(Buf::packet(0x01).string("/y 40").take()).await?;
    // телепорт в том же мире: окно сдвигается (MC189|Shift), Win — только при пересборке окна
    let pl = t.wait_for(0x08, &mut st).await?;
    let mut r = Reader::new(&pl);
    let (x, cy, z) = (r.f64()?, r.f64()?, r.f64()?);
    let wy2 = (40.0 - cy) as i32;
    t.send(Buf::packet(0x06).f64(x).f64(cy).f64(z).f32(0.0).f32(0.0).bool(false).take()).await?;
    t.send(Buf::packet(0x07).i8(0).position(0, 100 - wy2, 0).i8(1).take()).await?;
    if !sao {
        t.send(Buf::packet(0x08).position(0, -21 - wy2, 0).u8(1).bytes(&slot.0).u8(8).u8(16).u8(8).take()).await?;
    }
    tokio::time::sleep(Duration::from_millis(500)).await;
    println!("   уборка: мир возвращён");

    if !sao {
        // 13. мир космоса: /space — мир 1, платформа, время стоит; /earth — обратно
        t.send(Buf::packet(0x01).string("/space").take()).await?;
        let d = wait_payload(&mut t, &mut st, "MC189|World").await?;
        let world = i32::from_be_bytes(d[0..4].try_into()?);
        let bd = wait_payload(&mut t, &mut st, "MC189|Bodies").await?;
        let nb = u16::from_be_bytes(bd[0..2].try_into()?);
        println!("   тел (солнце + планеты): {nb}");
        if nb != 10 {
            bail!("ожидалось 10 тел (солнце + 9 планет v2)");
        }
        let tm = t.wait_for(0x03, &mut st).await?;
        let mut r = Reader::new(&tm);
        let (_age, tod) = (r.i64()?, r.i64()?);
        let win = wait_payload(&mut t, &mut st, "MC189|Win").await?;
        let swy = i32::from_be_bytes(win[0..4].try_into()?);
        let pl = t.wait_for(0x08, &mut st).await?;
        let mut r = Reader::new(&pl);
        let (sx, scy, sz) = (r.f64()?, r.f64()?, r.f64()?);
        t.send(Buf::packet(0x06).f64(sx).f64(scy).f64(sz).f32(0.0).f32(0.0).bool(false).take()).await?;
        let mut platform = false;
        // столбцы идут в фоне (stream.rs) — двойники глыб могут прийти и раньше, и позже столбца (0, 0)
        let (mut col00, mut rocks) = (false, None);
        while !col00 || rocks.is_none() {
            let body = t.wait_for(0x3F, &mut st).await?;
            let mut r = Reader::new(&body);
            let ch = r.string(64)?;
            let d = r.rest().to_vec();
            if ch == "MC189|Rocks" && rocks.is_none() {
                rocks = Some(d);
                continue;
            }
            if ch != "MC189|Col" || col00 {
                continue;
            }
            let (cx, cz) = (i32::from_be_bytes(d[0..4].try_into()?), i32::from_be_bytes(d[4..8].try_into()?));
            if (cx, cz) == (0, 0) {
                let mut at = 9;
                for _ in 0..d[8] {
                    if d[at] as i32 + (swy >> 4) == 4 {
                        platform = true;
                    }
                    at += 8193;
                }
                col00 = true;
            }
        }
        let rk = rocks.unwrap();
        let nr = u16::from_be_bytes(rk[24..26].try_into()?) as usize;
        println!("   двойников глыб вокруг: {nr}");
        if rk.len() != 26 + nr * 25 {
            bail!("MC189|Rocks: неверная длина {}", rk.len());
        }
        println!("13) /space: мир {world}, время суток {tod} (стоит), мировой Y {}, платформа на y=64: {platform}", scy + swy as f64);
        if !platform {
            // на живом сервере место появления могли перестроить (вставили схему) — это не ошибка сервера
            println!("   ВНИМАНИЕ: платформы на y=64 нет (место появления в космосе изменено в мире)");
        }
        if world != 1 || tod >= 0 {
            bail!("мир космоса неверный");
        }
        t.send(Buf::packet(0x01).string("/earth").take()).await?;
        let d = wait_payload(&mut t, &mut st, "MC189|World").await?;
        println!("   /earth: мир {}", i32::from_be_bytes(d[0..4].try_into()?));
    }

    // 14. модуль hello (если сервер запущен с ним: MC189_BOT_MODULES=1)
    if std::env::var("MC189_BOT_MODULES").is_ok() {
        t.send(Buf::packet(0x01).string("/hello").take()).await?;
        loop {
            let c = t.wait_for(0x02, &mut st).await?;
            let text = String::from_utf8_lossy(&c);
            if text.contains("модуль hello") || text.contains("Это модуль hello") {
                println!("14) модуль hello ответил на /hello");
                break;
            }
        }
    }

    // 12. дальность по вертикали из лаунчера: Hi(2, 1)
    let mut v = Bot::login(&addr, "BotV").await?;
    let mut sv = Stats::default();
    v.send(Buf::packet(0x15).string("ru_RU").i8(4).i8(0).bool(true).u8(0x7F).take()).await?;
    v.send(Buf::packet(0x17).string("MC189|Hi").i32(2).i32(1).take()).await?;
    wait_payload(&mut v, &mut sv, "MC189|Win").await?;
    println!("12) BotV: вертикаль 1 принята (см. журнал сервера)");

    // 15. скин из лаунчера: BotV шлёт MC189|Skin → сервер рассылает всем, в т.ч. BotT (ник + те же байты)
    let png: &[u8] = &[0x89, b'P', b'N', b'G', 1, 2, 3];
    let mut skin = Buf::default();
    skin.u8(1).u16(png.len() as u16).bytes(png).u16(0);
    v.send(Buf::packet(0x17).string("MC189|Skin").bytes(&skin.0).take()).await?;
    let mut want = Buf::default();
    want.string("BotV").bytes(&skin.0);
    loop {
        let d = wait_payload(&mut t, &mut st, "MC189|Skin").await?;
        if d == want.0 {
            break;
        }
    }
    v.send(Buf::packet(0x17).string("MC189|Skin").bytes(&[9, 9]).take()).await?; // мусор — сервер молча пропускает
    println!("15) скин BotV дошёл до BotT");
    // части скина (плащ + шляпа) из настроек клиента → метаданные 10 у всех игроков мира
    v.send(Buf::packet(0x15).string("ru_RU").i8(4).i8(0).bool(true).u8(0x41).take()).await?;
    loop {
        let m = t.wait_for(0x1C, &mut st).await?;
        if m.ends_with(&[10, 0x41, 0x7F]) {
            break;
        }
    }
    println!("15) части скина BotV (плащ, шляпа) дошли до BotT");
    drop(v);

    // 16. права и редактор мира. Боты BotA…BotV и BotE должны быть операторами (perms.json или «op» в консоли),
    //     BotN — нет. Всё, что ставит BotE, он сам отменяет (//undo), схему удаляет.
    async fn chat_until(b: &mut Bot, st: &mut Stats, want: &str) -> Result<String> {
        loop {
            let c = b.wait_for(0x02, st).await?;
            let t = String::from_utf8_lossy(&c).to_string();
            if t.contains(want) {
                return Ok(t);
            }
        }
    }
    let mut n = Bot::login(&addr, "BotN").await?;
    let mut sn = Stats::default();
    n.wait_for(0x08, &mut sn).await?;
    n.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    chat_until(&mut n, &mut sn, "Нет прав").await?;
    n.send(Buf::packet(0x01).string("//set stone").take()).await?;
    chat_until(&mut n, &mut sn, "Нет прав").await?;
    n.send(Buf::packet(0x01).string("/build").take()).await?;
    chat_until(&mut n, &mut sn, if sao { "Недоступно" } else { "Нет прав" }).await?;
    drop(n);
    let mut e = Bot::login(&addr, "BotE").await?;
    let mut se = Stats::default();
    let pl = e.wait_for(0x08, &mut se).await?;
    let mut r = Reader::new(&pl);
    let (ex, ey, ez) = (r.f64()?, r.f64()?, r.f64()?);
    e.send(Buf::packet(0x06).f64(ex).f64(ey).f64(ez).f32(0.0).f32(0.0).bool(true).take()).await?;
    let mut wand = Buf::default();
    wand.i16(271).u8(1).i16(0).u8(0);
    e.send(Buf::packet(0x10).i16(36).bytes(&wand.0).take()).await?;
    let (cx, cy, cz) = (ex as i32 + 20, ey as i32 + 30, ez as i32 + 20);
    e.send(Buf::packet(0x07).i8(0).position(cx, cy, cz).i8(1).take()).await?;
    chat_until(&mut e, &mut se, "Точка 1").await?;
    e.send(Buf::packet(0x08).position(cx + 2, cy + 2, cz + 2).u8(1).bytes(&wand.0).u8(8).u8(8).u8(8).take()).await?;
    chat_until(&mut e, &mut se, "27 блоков").await?;
    for (cmd, want) in [
        ("//set stone", "set: изменено блоков 27"),
        ("//copy", "Скопировано 3×3×3 (27"),
        ("//rotate 90", "повёрнут"),
        ("//schem save bottest", "Сохранено"),
        ("//schem load bottest", "Загружено"),
        ("//schem delete bottest", "Удалено"),
        ("//undo", "undo: блоков 27"),
        ("//count stone", "stone: 0"),
    ] {
        e.send(Buf::packet(0x01).string(cmd).take()).await?;
        chat_until(&mut e, &mut se, want).await?;
    }
    println!("16) права: не оператору нельзя; редактор: топорик, //set, //copy, //rotate, схема, //undo — ок");
    // 17. (MC189_BOT_PASTE=<схема>) вставить схему у ног BotE, замерить время и откатить
    if let Ok(name) = std::env::var("MC189_BOT_PASTE") {
        let t0 = std::time::Instant::now();
        e.send(Buf::packet(0x01).string(&format!("//schem load {name}")).take()).await?;
        println!("17) {}", chat_until(&mut e, &mut se, "Загружено").await?);
        e.send(Buf::packet(0x01).string("//paste -a").take()).await?;
        let m = chat_until(&mut e, &mut se, "paste:").await?;
        println!("    {m} за {:.1} с", t0.elapsed().as_secs_f64());
        let t1 = std::time::Instant::now();
        e.send(Buf::packet(0x01).string("//undo").take()).await?;
        let m = chat_until(&mut e, &mut se, "undo:").await?;
        println!("    {m} за {:.1} с", t1.elapsed().as_secs_f64());
    }
    // 18. корабли: BotE (оператор) создаёт corabll, BotW (не оператор) наблюдает. SHOW → BOARD/START → POSE (вперёд) →
    //     SHOW у BotW → нелепая поза → CORRECT → EXIT/END → /ship remove → HIDE. Всё убирается за собой.
    struct ShipMsg {
        id: i32,
        pos: [f64; 3],
        q: [f32; 4],
        pilot: i32,
    }
    // сообщение MC189|Ship с нужной операцией; show-подобные (1) и START (3) разбираются в ShipMsg
    async fn ship_msg(b: &mut Bot, st: &mut Stats, op: u8) -> Result<ShipMsg> {
        loop {
            let d = wait_payload(b, st, "MC189|Ship").await?;
            if d[0] != op {
                continue;
            }
            let mut r = Reader::new(&d[1..]);
            return Ok(match op {
                1 => {
                    let id = r.i32()?;
                    let _kind = r.string(32)?;
                    let pos = [r.f64()?, r.f64()?, r.f64()?];
                    let q = [r.f32()?, r.f32()?, r.f32()?, r.f32()?];
                    ShipMsg { id, pos, q, pilot: r.i32()? }
                }
                2 => ShipMsg { id: r.i32()?, pos: [0.0; 3], q: [0.0; 4], pilot: -1 },
                4 => ShipMsg { id: 0, pos: [0.0; 3], q: [0.0; 4], pilot: -1 },
                _ => {
                    // 3 START, 5 CORRECT: (id у START) x y z q
                    let id = if op == 3 { r.i32()? } else { 0 };
                    let pos = [r.f64()?, r.f64()?, r.f64()?];
                    let q = [r.f32()?, r.f32()?, r.f32()?, r.f32()?];
                    ShipMsg { id, pos, q, pilot: -1 }
                }
            });
        }
    }
    // то же, но только про корабль id (в мире могут стоять корабли игроков)
    async fn ship_of(b: &mut Bot, st: &mut Stats, op: u8, id: i32) -> Result<ShipMsg> {
        loop {
            let m = ship_msg(b, st, op).await?;
            if m.id == id || op == 4 || op == 5 {
                return Ok(m);
            }
        }
    }
    fn pose_pkt(p: [f64; 3], q: [f32; 4]) -> Vec<u8> {
        Buf::packet(0x17).string("MC189|ShipC").u8(1).f64(p[0]).f64(p[1]).f64(p[2]).f32(q[0]).f32(q[1]).f32(q[2]).f32(q[3]).take()
    }
    if !sao {
        let mut w = Bot::login(&addr, "BotW").await?;
        let mut sw = Stats::default();
        w.wait_for(0x08, &mut sw).await?;
        e.send(Buf::packet(0x01).string("/ship spawn corabll").take()).await?;
        // номер своего корабля — из ответа сервера («… создан, id N»)
        let sid: i32 = loop {
            let c = e.wait_for(0x02, &mut se).await?;
            let t = String::from_utf8_lossy(&c).to_string();
            if let Some(i) = t.find("создан, id ") {
                break t[i + "создан, id ".len()..].chars().take_while(|c| c.is_ascii_digit()).collect::<String>().parse()?;
            }
        };
        let r18 = async {
        // SHOW у BotE пришёл раньше ответа в чате (его съело ожидание чата) — корабль берём у BotW
        let seen = ship_of(&mut w, &mut sw, 1, sid).await.context("SHOW у BotW")?;
        let ship = ShipMsg { ..seen };
        if seen.pilot != -1 {
            bail!("корабль: BotW увидел другой корабль/пилота");
        }
        println!("18) корабль {} создан в ({:.1} {:.1} {:.1}), q {:?}; BotW его видит", ship.id, ship.pos[0], ship.pos[1], ship.pos[2], ship.q);
        e.send(Buf::packet(0x17).string("MC189|ShipC").u8(2).i32(ship.id).take()).await?;
        let start = ship_msg(&mut e, &mut se, 3).await.context("START")?;
        if start.id != ship.id || start.pos != ship.pos {
            bail!("корабль: START с другим кораблём или позой");
        }
        let boarded = loop {
            let m = ship_of(&mut w, &mut sw, 1, sid).await?;
            if m.pilot > 0 {
                break m;
            }
        };
        println!("   посадка: START получен, BotW видит пилота eid {}", boarded.pilot);
        let mut p = start.pos;
        for _ in 0..5 {
            tokio::time::sleep(Duration::from_millis(70)).await;
            p[2] += 1.5; // нос +Z: вперёд
            e.send(pose_pkt(p, start.q)).await?;
        }
        let moved = loop {
            let m = ship_of(&mut w, &mut sw, 1, sid).await?;
            if (m.pos[2] - p[2]).abs() < 1e-6 {
                break m;
            }
        };
        println!("   полёт: BotW получил позу z {:.1} (+{:.1} от старта), пилот eid {}", moved.pos[2], moved.pos[2] - start.pos[2], moved.pilot);
        if moved.pilot != boarded.pilot || moved.pos[2] - start.pos[2] < 7.0 {
            bail!("корабль: обновление позы неверное");
        }
        tokio::time::sleep(Duration::from_millis(70)).await;
        e.send(pose_pkt([p[0], p[1], p[2] + 1000.0], start.q)).await?; // телепорт на 1000 блоков
        let bad = ship_msg(&mut e, &mut se, 5).await?;
        println!("   нелепая поза (+1000) отклонена: CORRECT z {:.1}", bad.pos[2]);
        if (bad.pos[2] - p[2]).abs() > 1e-6 {
            bail!("корабль: CORRECT должен вернуть последнюю принятую позу");
        }
        e.send(Buf::packet(0x17).string("MC189|ShipC").u8(3).take()).await?;
        ship_msg(&mut e, &mut se, 4).await?;
        let tp = e.wait_for(0x08, &mut se).await?;
        let mut r = Reader::new(&tp);
        let (tx, ty, tz) = (r.f64()?, r.f64()?, r.f64()?);
        println!("   выход: END, телепорт пилота в ({tx:.1} {ty:.1} {tz:.1}) — рядом с кораблём (z корабля {:.1})", p[2]);
        loop {
            let m = ship_of(&mut w, &mut sw, 1, sid).await?;
            if m.pilot == -1 && (m.pos[2] - p[2]).abs() < 1e-6 {
                break;
            }
        }
        Ok::<(), anyhow::Error>(())
        }
        .await;
        if let Err(err) = r18 {
            // не оставлять свой корабль в мире: выйти и убрать
            let _ = e.send(Buf::packet(0x17).string("MC189|ShipC").u8(3).take()).await;
            let _ = e.send(Buf::packet(0x01).string(&format!("/ship remove {sid}")).take()).await;
            tokio::time::sleep(Duration::from_millis(500)).await;
            return Err(err);
        }
        e.send(Buf::packet(0x01).string(&format!("/ship remove {sid}")).take()).await?;
        ship_of(&mut w, &mut sw, 2, sid).await?;
        println!("18) корабли: spawn, BOARD/START, POSE→SHOW, отказ → CORRECT, EXIT/END, remove → HIDE — ок");
        drop(w);
    }

    drop(e);

    // 19. аккаунты: неверный пароль → выкинут; на своём сервере — профиль (место) сохраняется между входами
    {
        let mut x = Bot::login_raw(&addr, "BotV").await?;
        if !x.auth("BotV", "wrong").await? {
            bail!("аккаунт BotV не зарегистрирован после входа");
        }
        let kicked = loop {
            let p = match x.recv().await {
                Ok(p) => p,
                Err(_) => break String::new(),
            };
            let mut r = Reader::new(&p);
            if r.varint()? == 0x40 {
                break r.string(32767)?;
            }
        };
        if !kicked.contains("Неверный пароль") {
            bail!("с неверным паролем пустили (ответ: {kicked:?})");
        }
        println!("19) неверный пароль → выкинут: {kicked}");
        if addr.starts_with("127.0.0.1") {
            let mut p = Bot::login(&addr, "BotProf").await?;
            let mut sp = Stats::default();
            let pl = p.wait_for(0x08, &mut sp).await?;
            let mut r = Reader::new(&pl);
            let (x0, y0, z0) = (r.f64()?, r.f64()?, r.f64()?);
            p.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0).f32(0.0).f32(0.0).bool(true).take()).await?; // подтвердить
            for i in 1..=6 {
                tokio::time::sleep(Duration::from_millis(60)).await;
                p.send(Buf::packet(0x04).f64(x0 + i as f64 * 0.5).f64(y0).f64(z0).bool(true).take()).await?;
            }
            tokio::time::sleep(Duration::from_millis(200)).await;
            drop(p);
            tokio::time::sleep(Duration::from_millis(500)).await;
            let mut p = Bot::login(&addr, "BotProf").await?;
            let pl = p.wait_for(0x08, &mut sp).await?;
            let mut r = Reader::new(&pl);
            let x1 = r.f64()?;
            if (x1 - (x0 + 3.0)).abs() > 0.01 {
                bail!("профиль не сохранил место: было x {x0:.2} → ушёл на {:.2}, а при входе x {x1:.2}", x0 + 3.0);
            }
            println!("19) профиль: вышел на x {:.2} — при новом входе там же", x1);
        }
    }

    // 20. выживание (BotS — оператор): камень ставит в творческом, ломает в выживании → булыжник выпадает и подбирается;
    //     клики в инвентаре, выброс Q и подбор; падение с 10 блоков — урон; с 30 — смерть, добыча выпала, возрождение
    {
        async fn health(b: &mut Bot, st: &mut Stats) -> Result<f32> {
            let h = b.wait_for(0x06, st).await?;
            Ok(Reader::new(&h).f32()?)
        }
        async fn window(b: &mut Bot, st: &mut Stats) -> Result<Vec<Option<(i16, u8, i16, u64)>>> {
            let w = b.wait_for(0x30, st).await?;
            let mut r = Reader::new(&w);
            let (_win, n) = (r.u8()?, r.i16()?);
            (0..n).map(|_| r.slot()).collect()
        }
        let mut s = Bot::login(&addr, "BotS").await?;
        let mut ss = Stats::default();
        let pl = s.wait_for(0x08, &mut ss).await?;
        let mut r = Reader::new(&pl);
        let (x0, y0, z0) = (r.f64()?, r.f64()?, r.f64()?);
        s.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0).f32(0.0).f32(0.0).bool(true).take()).await?;
        window(&mut s, &mut ss).await?;
        let gy = y0 as i32 - 1;
        let (bx, bz) = (x0.floor() as i32 + 2, z0.floor() as i32);
        let mut st1 = Buf::default();
        st1.i16(1).u8(1).i16(0).u8(0);
        s.send(Buf::packet(0x10).i16(36).bytes(&st1.0).take()).await?;
        s.send(Buf::packet(0x08).position(bx, gy, bz).u8(1).bytes(&st1.0).u8(8).u8(16).u8(8).take()).await?;
        s.send(Buf::packet(0x10).i16(36).i16(-1).take()).await?; // убрать из руки (творческий)
        s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        s.send(Buf::packet(0x07).i8(0).position(bx, gy + 1, bz).i8(1).take()).await?;
        s.send(Buf::packet(0x07).i8(2).position(bx, gy + 1, bz).i8(1).take()).await?;
        s.wait_for(0x0E, &mut ss).await.context("булыжник не выпал")?;
        tokio::time::sleep(Duration::from_millis(500)).await;
        s.send(Buf::packet(0x04).f64(bx as f64 + 0.5).f64(y0).f64(bz as f64 + 0.5).bool(true).take()).await?;
        s.wait_for(0x0D, &mut ss).await.context("не подобрал")?;
        let w = window(&mut s, &mut ss).await?;
        if w[36] != Some((4, 1, 0, 0)) {
            bail!("после подбора в хотбаре не булыжник: {:?}", w[36]);
        }
        println!("20) выживание: камень сломан → выпал булыжник → подобран в хотбар");
        s.send(Buf::packet(0x0E).u8(0).i16(36).u8(0).i16(1).u8(0).bytes(&st1.0).take()).await?;
        s.send(Buf::packet(0x0E).u8(0).i16(9).u8(0).i16(2).u8(0).i16(-1).take()).await?;
        let mut w = Vec::new();
        for _ in 0..2 {
            w = window(&mut s, &mut ss).await?;
        }
        if w[9] != Some((4, 1, 0, 0)) || w[36].is_some() {
            bail!("клик в инвентаре: ячейка 9 = {:?}, 36 = {:?}", w[9], w[36]);
        }
        s.send(Buf::packet(0x0E).u8(0).i16(9).u8(0).i16(3).u8(2).i16(-1).take()).await?; // цифра 1 → обратно в хотбар
        window(&mut s, &mut ss).await?;
        s.send(Buf::packet(0x07).i8(4).position(0, 0, 0).i8(0).take()).await?; // Q
        s.wait_for(0x0E, &mut ss).await.context("Q: предмет не выпал")?;
        tokio::time::sleep(Duration::from_millis(1700)).await;
        s.send(Buf::packet(0x04).f64(bx as f64 + 0.5).f64(y0).f64(bz as f64 + 0.5).bool(true).take()).await?;
        s.wait_for(0x0D, &mut ss).await.context("выброшенное не подобралось")?;
        println!("   клик (взял/положил), цифра, Q и снова подбор — ок");
        // падение с 10 блоков: урон 7
        for (dy, og) in [(10.0, false), (5.0, false), (0.0, true)] {
            s.send(Buf::packet(0x04).f64(bx as f64 + 0.5).f64(y0 + dy).f64(bz as f64 + 0.5).bool(og).take()).await?;
            tokio::time::sleep(Duration::from_millis(60)).await;
        }
        let h = health(&mut s, &mut ss).await?;
        if (h - 13.0).abs() > 0.01 {
            bail!("падение с 10 блоков: здоровье {h}, ждали 13");
        }
        for (dy, og) in [(30.0, false), (10.0, false), (0.0, true)] {
            s.send(Buf::packet(0x04).f64(bx as f64 + 0.5).f64(y0 + dy).f64(bz as f64 + 0.5).bool(og).take()).await?;
            tokio::time::sleep(Duration::from_millis(60)).await;
        }
        let h = health(&mut s, &mut ss).await?;
        if h > 0.0 {
            bail!("падение с 30 блоков: здоровье {h}, ждали смерть");
        }
        s.wait_for(0x0E, &mut ss).await.context("добыча не выпала при смерти")?;
        s.send(Buf::packet(0x16).varint(0).take()).await?;
        s.wait_for(0x07, &mut ss).await.context("нет возрождения")?;
        let h = health(&mut s, &mut ss).await?;
        let w = window(&mut s, &mut ss).await?;
        if h != 20.0 || w.iter().any(|x| x.is_some()) {
            bail!("после возрождения здоровье {h}, инвентарь {:?}", w.iter().flatten().collect::<Vec<_>>());
        }
        println!("20) урон от падения 7 (здоровье 13), смерть с 30 блоков, добыча выпала, возрождение со здоровьем 20");
        s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
        tokio::time::sleep(Duration::from_millis(200)).await;
    }

    // 21. корабли v2 + навигация v2 (BotW — оператор, тест-бот без стартового корабля): /ship give → ангар;
    //     /ship call → SHOW и метка; BOARD → START + STATS + STATUS; /ship hurt 150 → щит 0, корпус 350, в бою;
    //     WARP в бою → WARP_CANCEL; /nav planet0 → NAV; через 10 с WARP → WARP_CHARGE → WARP_JUMP на 5000 в сторону planet0;
    //     /ship hurt 2000 → взрыв, END, HIDE; /ship call сразу → «восстанавливается».
    //     Точки (docs/NAV-V2.md): MARKS с описанием; /point add → точка в MARKS; /point info → описание; второй корабль:
    //     /nav - и WARP → прыжок ≈5000 по носу; /point remove → точки нет. Корабли и точка убираются в конце (и при сбое).
    if !sao {
        /// MC189|Ship с одной из операций ops → (операция, данные после неё).
        async fn ship_ops(b: &mut Bot, st: &mut Stats, ops: &[u8]) -> Result<(u8, Vec<u8>)> {
            loop {
                let d = wait_payload(b, st, "MC189|Ship").await?;
                if !d.is_empty() && ops.contains(&d[0]) {
                    return Ok((d[0], d[1..].to_vec()));
                }
            }
        }
        /// То же прямо с половины чтения (пока другая половина шлёт позы).
        async fn ship_ops_rd(rd: &mut PktReader, comp: bool, ops: &[u8]) -> Result<(u8, Vec<u8>)> {
            loop {
                let p = tokio::time::timeout(Duration::from_secs(15), rd.packet(comp)).await??;
                let mut r = Reader::new(&p);
                if r.varint()? != 0x3F || r.string(64)? != "MC189|Ship" {
                    continue;
                }
                let d = r.rest();
                if !d.is_empty() && ops.contains(&d[0]) {
                    return Ok((d[0], d[1..].to_vec()));
                }
            }
        }
        /// Ждать WARP_JUMP (10) или WARP_CANCEL (9), продолжая слать позу (конец зарядки сервер проверяет на пакетах пилота).
        async fn wait_jump(w: &mut Bot, pose: &[u8]) -> Result<(u8, Vec<u8>)> {
            let done = std::cell::Cell::new(false);
            let comp = w.comp;
            let (rd, wr) = (&mut w.rd, &mut w.wr);
            let reader = async {
                let r = ship_ops_rd(rd, comp.is_some(), &[9, 10]).await;
                done.set(true);
                r
            };
            let writer = async {
                while !done.get() {
                    tokio::time::sleep(Duration::from_millis(200)).await;
                    if done.get() || wr.write_all(&frame(pose, comp)).await.is_err() {
                        break;
                    }
                }
            };
            let (res, ()) = tokio::join!(reader, writer);
            res
        }
        /// MARKS → (id, x, y, z, радиус, вид, описание)
        #[allow(clippy::type_complexity)]
        fn parse_marks(d: &[u8]) -> Result<Vec<(String, [f64; 3], f32, u8, String)>> {
            let mut r = Reader::new(d);
            let n = r.u16()?;
            let mut v = Vec::new();
            for _ in 0..n {
                let id = r.string(64)?;
                let _name = r.string(256)?;
                let pos = [r.f64()?, r.f64()?, r.f64()?];
                let (rad, _rgb, kind) = (r.f32()?, r.i32()?, r.u8()?);
                let info = r.string(4096)?;
                v.push((id, pos, rad, kind, info));
            }
            if !r.rest().is_empty() {
                bail!("MARKS: лишние байты после {n} записей");
            }
            Ok(v)
        }
        /// Нос корабля (+Z системы корабля) в мире.
        fn nose(q: [f32; 4]) -> [f64; 3] {
            let (x, y, z, w) = (q[0] as f64, q[1] as f64, q[2] as f64, q[3] as f64);
            [2.0 * (x * z + w * y), 2.0 * (y * z - w * x), 1.0 - 2.0 * (x * x + y * y)]
        }
        /// Длина прыжка и косинус угла между ним и направлением want (≈5000 или меньше на шаги по 64 назад).
        fn jump_check(from: [f64; 3], to: [f64; 3], want: [f64; 3]) -> (f64, f64) {
            let d = [to[0] - from[0], to[1] - from[1], to[2] - from[2]];
            let n = (d[0] * d[0] + d[1] * d[1] + d[2] * d[2]).sqrt();
            let wn = (want[0] * want[0] + want[1] * want[1] + want[2] * want[2]).sqrt();
            (n, (d[0] * want[0] + d[1] * want[1] + d[2] * want[2]) / (n * wn).max(1e-9))
        }
        let ok_len = |n: f64| (5000.0 - 20.0 * 64.0 - 1.0..=5001.0).contains(&n);
        let mut w = Bot::login(&addr, "BotW").await?;
        let mut sw = Stats::default();
        let pl = w.wait_for(0x08, &mut sw).await?;
        let mut r = Reader::new(&pl);
        let (x0, y0, z0) = (r.f64()?, r.f64()?, r.f64()?);
        w.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0).f32(0.0).f32(0.0).bool(true).take()).await?;
        w.send(Buf::packet(0x01).string("/space").take()).await?;
        let pl = w.wait_for(0x08, &mut sw).await?;
        let mut r = Reader::new(&pl);
        let (x1, y1, z1) = (r.f64()?, r.f64()?, r.f64()?);
        w.send(Buf::packet(0x06).f64(x1).f64(y1).f64(z1).f32(0.0).f32(0.0).bool(true).take()).await?;
        let (_, md) = ship_ops(&mut w, &mut sw, &[11]).await.context("MARKS после /space")?;
        let marks = parse_marks(&md)?;
        let Some(planet0) = marks.iter().find(|m| m.0 == "planet0").cloned() else { bail!("в MARKS нет planet0") };
        if marks.iter().filter(|m| m.3 == 1).count() != 9 || !marks.iter().any(|m| m.0 == "sun") {
            bail!("MARKS: ждали солнце и 9 планет, пришло {:?}", marks.iter().map(|m| &m.0).collect::<Vec<_>>());
        }
        if !marks.iter().any(|m| m.0 == "sun" && m.4.starts_with("Звезда системы")) || !planet0.4.starts_with("Планета: ") || !planet0.4.contains("Вход — кораблём") {
            bail!("MARKS: нет описаний солнца/планеты: {:?} / {:?}", marks.iter().find(|m| m.0 == "sun").map(|m| &m.4), planet0.4);
        }
        println!("21) космос: меток {}, planet0 в ({:.0} {:.0} {:.0}) радиус {}, описание «{}»", marks.len(), planet0.1[0], planet0.1[1], planet0.1[2], planet0.2, planet0.4);
        w.send(Buf::packet(0x01).string("/ship give BotW").take()).await?;
        let t = chat_until(&mut w, &mut sw, "выдан корабль").await?;
        let sid: i32 = match t.find("id ") {
            Some(i) => t[i + 3..].chars().take_while(|c| c.is_ascii_digit()).collect::<String>().parse()?,
            None => bail!("ответ /ship give без id: {t}"),
        };
        let sid2: std::cell::Cell<Option<i32>> = std::cell::Cell::new(None);
        let r21 = async {
            w.send(Buf::packet(0x01).string(&format!("/ship call {sid}")).take()).await?;
            let seen = ship_of(&mut w, &mut sw, 1, sid).await.context("SHOW после /ship call")?;
            let (_, md) = ship_ops(&mut w, &mut sw, &[11]).await.context("MARKS после вызова")?;
            if !parse_marks(&md)?.iter().any(|m| m.0 == format!("ship{sid}") && m.3 == 3 && m.4.starts_with("Корпус 400/400")) {
                bail!("после вызова в MARKS нет своего корабля ship{sid} (с описанием «Корпус 400/400…»)");
            }
            println!("   /ship give → ангар (id {sid}); /ship call → SHOW в ({:.1} {:.1} {:.1}) и метка ship{sid}", seen.pos[0], seen.pos[1], seen.pos[2]);
            w.send(Buf::packet(0x17).string("MC189|ShipC").u8(2).i32(sid).take()).await?;
            let start = ship_msg(&mut w, &mut sw, 3).await.context("START")?;
            let (_, d) = ship_ops(&mut w, &mut sw, &[6]).await.context("STATS")?;
            let mut r = Reader::new(&d);
            let stats: Vec<f32> = (0..7).map(|_| r.f32()).collect::<Result<_>>()?;
            let (_, d) = ship_ops(&mut w, &mut sw, &[7]).await.context("STATUS")?;
            let mut r = Reader::new(&d);
            let (hull, shield) = (r.f32()?, r.f32()?);
            // навыки (docs/SKILLS.md §3): пилотирование +0.25 %/ур. к скорости и форсажу, навигация −0.2 %/ур. к зарядке
            let near = |v: f32, base: f32, lo: f32, hi: f32| v >= base * lo - 0.001 && v <= base * hi + 0.001;
            if !near(stats[0], 30.0, 1.0, 1.245) || !near(stats[1], 50.0, 1.0, 1.245) || stats[3] != 400.0 || stats[4] != 100.0
                || !near(stats[5], 5.0, 0.804, 1.0) || hull != 400.0 || shield != 100.0 {
                bail!("STATS {stats:?} / STATUS {hull} {shield} — ждали 30/50 (+навык), корпус 400, щит 100, варп 5 с (−навык)");
            }
            println!("   посадка: START, STATS {stats:?}, STATUS корпус {hull} щит {shield}");
            let pose = pose_pkt(start.pos, start.q);
            w.send(Buf::packet(0x01).string("/ship hurt 150").take()).await?;
            let (hull, shield, combat) = loop {
                let (_, d) = ship_ops(&mut w, &mut sw, &[7]).await?;
                let mut r = Reader::new(&d);
                let (h, s, _wl, c) = (r.f32()?, r.f32()?, r.f32()?, r.u8()?);
                if h != 400.0 {
                    break (h, s, c);
                }
            };
            if hull != 350.0 || shield != 0.0 || combat != 1 {
                bail!("после урона 150: корпус {hull}, щит {shield}, в бою {combat} — ждали 350, 0, 1");
            }
            println!("   /ship hurt 150 → STATUS корпус {hull}, щит {shield}, в бою");
            w.send(Buf::packet(0x17).string("MC189|ShipC").u8(4).take()).await?;
            let (op, d) = ship_ops(&mut w, &mut sw, &[8, 9]).await?;
            if op != 9 {
                bail!("варп в бою не отклонён");
            }
            println!("   WARP в бою → WARP_CANCEL «{}»", Reader::new(&d).string(256)?);
            w.send(Buf::packet(0x01).string("/nav planet0").take()).await?;
            let (_, d) = ship_ops(&mut w, &mut sw, &[12]).await?;
            let nav = Reader::new(&d).string(64)?;
            if nav != "planet0" {
                bail!("NAV: {nav:?}, ждали planet0");
            }
            println!("   /nav planet0 → NAV {nav}; ждём 11 с без урона (позы идут)");
            for _ in 0..22 {
                tokio::time::sleep(Duration::from_millis(500)).await;
                w.send(pose.clone()).await?;
            }
            w.send(Buf::packet(0x17).string("MC189|ShipC").u8(4).take()).await?;
            let (op, d) = ship_ops(&mut w, &mut sw, &[8, 9]).await?;
            let mut r = Reader::new(&d);
            if op != 8 {
                bail!("варп не начался: WARP_CANCEL «{}»", r.string(256)?);
            }
            let secs = r.f32()?;
            let t0 = std::time::Instant::now();
            let (op, d) = wait_jump(&mut w, &pose).await?;
            let mut r = Reader::new(&d);
            if op != 10 {
                bail!("варп сорван: «{}»", r.string(256)?);
            }
            let jp = [r.f64()?, r.f64()?, r.f64()?];
            let jq = [r.f32()?, r.f32()?, r.f32()?, r.f32()?];
            let to_p = [planet0.1[0] - start.pos[0], planet0.1[1] - start.pos[1], planet0.1[2] - start.pos[2]];
            let (len, cos) = jump_check(start.pos, jp, to_p);
            let (_, ncos) = jump_check(start.pos, jp, nose(jq));
            println!("   WARP к planet0 → WARP_CHARGE {secs} с → WARP_JUMP через {:.1} с в ({:.0} {:.0} {:.0}): прыжок {len:.1} блоков, cos к planet0 {cos:.5}",
                t0.elapsed().as_secs_f64(), jp[0], jp[1], jp[2]);
            if !(4.0..=5.0).contains(&secs) || !ok_len(len) || cos < 0.9999 || ncos < 0.9999 || t0.elapsed().as_secs_f32() < secs - 0.2 {
                bail!("варп: зарядка {secs} с, прыжок {len:.1} (ждали ≈5000), cos к цели {cos}, нос {ncos}");
            }
            w.send(Buf::packet(0x01).string("/ship hurt 2000").take()).await?;
            w.wait_for(0x27, &mut sw).await.context("взрыв 0x27")?;
            ship_msg(&mut w, &mut sw, 4).await.context("END после уничтожения")?;
            ship_of(&mut w, &mut sw, 2, sid).await.context("HIDE после уничтожения")?;
            println!("   /ship hurt 2000 → взрыв (0x27), END, HIDE");
            w.send(Buf::packet(0x01).string(&format!("/ship call {sid}")).take()).await?;
            let t = chat_until(&mut w, &mut sw, "восстанавливается").await?;
            let why = t.find("Корабль").map_or(t.as_str(), |i| &t[i..]);
            println!("   /ship call сразу → отказ: {}", why.split('"').next().unwrap_or(why));

            // точки навигации: /point add → в MARKS (вид 4, радиус 50), /point info → описание
            w.send(Buf::packet(0x01).string("/point add botw_nav 50 4 Точка бота").take()).await?;
            let m = loop {
                let (_, md) = ship_ops(&mut w, &mut sw, &[11]).await.context("MARKS после /point add")?;
                if let Some(m) = parse_marks(&md)?.into_iter().find(|m| m.0 == "botw_nav") {
                    break m;
                }
            };
            if m.3 != 4 || m.2 != 50.0 || !m.4.is_empty() {
                bail!("/point add: вид {}, радиус {}, описание {:?} — ждали 4, 50, пусто", m.3, m.2, m.4);
            }
            w.send(Buf::packet(0x01).string("/point info botw_nav Описание точки бота").take()).await?;
            loop {
                let (_, md) = ship_ops(&mut w, &mut sw, &[11]).await.context("MARKS после /point info")?;
                if parse_marks(&md)?.iter().any(|m| m.0 == "botw_nav" && m.4 == "Описание точки бота") {
                    break;
                }
            }
            println!("   /point add botw_nav → MARKS: вид 4, радиус 50 в ({:.0} {:.0} {:.0}); /point info → описание в MARKS", m.1[0], m.1[1], m.1[2]);

            // второй корабль (у первого перезарядка): без цели WARP → ≈5000 по носу
            w.send(Buf::packet(0x01).string("/ship give BotW").take()).await?;
            let t = chat_until(&mut w, &mut sw, "выдан корабль").await?;
            let s2: i32 = match t.find("id ") {
                Some(i) => t[i + 3..].chars().take_while(|c| c.is_ascii_digit()).collect::<String>().parse()?,
                None => bail!("ответ /ship give без id: {t}"),
            };
            sid2.set(Some(s2));
            w.send(Buf::packet(0x01).string(&format!("/ship call {s2}")).take()).await?;
            ship_of(&mut w, &mut sw, 1, s2).await.context("SHOW второго корабля")?;
            w.send(Buf::packet(0x17).string("MC189|ShipC").u8(2).i32(s2).take()).await?;
            let start2 = ship_msg(&mut w, &mut sw, 3).await.context("START второго корабля")?;
            w.send(Buf::packet(0x01).string("/nav -").take()).await?;
            loop {
                let (_, d) = ship_ops(&mut w, &mut sw, &[12]).await?;
                if Reader::new(&d).string(64)?.is_empty() {
                    break;
                }
            }
            let pose2 = pose_pkt(start2.pos, start2.q);
            w.send(pose2.clone()).await?;
            w.send(Buf::packet(0x17).string("MC189|ShipC").u8(4).take()).await?;
            let (op, d) = ship_ops(&mut w, &mut sw, &[8, 9]).await?;
            let mut r = Reader::new(&d);
            if op != 8 {
                bail!("варп без цели не начался: WARP_CANCEL «{}»", r.string(256)?);
            }
            let (op, d) = wait_jump(&mut w, &pose2).await?;
            let mut r = Reader::new(&d);
            if op != 10 {
                bail!("варп без цели сорван: «{}»", r.string(256)?);
            }
            let jp = [r.f64()?, r.f64()?, r.f64()?];
            let (len, cos) = jump_check(start2.pos, jp, nose(start2.q));
            println!("   корабль {s2}: /nav - → NAV \"\"; WARP без цели → прыжок {len:.1} блоков по носу (cos {cos:.5}) в ({:.0} {:.0} {:.0})", jp[0], jp[1], jp[2]);
            if !ok_len(len) || cos < 0.9999 {
                bail!("варп без цели: прыжок {len:.1} (ждали ≈5000), cos к носу {cos}");
            }
            Ok::<(), anyhow::Error>(())
        }
        .await;
        let _ = w.send(Buf::packet(0x17).string("MC189|ShipC").u8(3).take()).await;
        let mut rm: Vec<i32> = vec![sid];
        rm.extend(sid2.get());
        for id in &rm {
            w.send(Buf::packet(0x01).string(&format!("/ship remove {id}")).take()).await?;
            if r21.is_ok() {
                chat_until(&mut w, &mut sw, &format!("Корабль {id} убран")).await?;
            }
        }
        w.send(Buf::packet(0x01).string("/point remove botw_nav").take()).await?;
        if r21.is_ok() {
            loop {
                let (_, md) = ship_ops(&mut w, &mut sw, &[11]).await.context("MARKS после /point remove")?;
                if !parse_marks(&md)?.iter().any(|m| m.0 == "botw_nav") {
                    break;
                }
            }
            println!("   /point remove botw_nav → в MARKS точки нет; корабли {rm:?} убраны");
        } else {
            tokio::time::sleep(Duration::from_millis(500)).await;
        }
        r21?;
        println!("21) корабли v2 + навигация v2: ангар, вызов, STATS/STATUS, урон, щит, бой, NAV, мини-варп к planet0 и по носу, /point, уничтожение — ок");
    }

    // 22. окна интерфейса v1 (docs/UI-V1.md §5, BotW): OPEN "hangar" → SHOW с кораблём бота; SELECT → подробности;
    //     BUTTON call → корабль в мире (SHOW корабля + обновлённое окно); BUTTON store → в ангаре; /nav без аргументов →
    //     MC189|Ui NATIVE "navigator"; /ship без аргументов → снова ангар; CLOSED. Корабль убирается в конце (и при сбое).
    if !sao {
        /// MC189|Ui с одной из операций ops → (операция, строка после неё).
        async fn ui_msg(b: &mut Bot, st: &mut Stats, ops: &[u8]) -> Result<(u8, String)> {
            loop {
                let d = wait_payload(b, st, "MC189|Ui").await?;
                if !d.is_empty() && ops.contains(&d[0]) {
                    let s = Reader::new(&d[1..]).string(30000)?;
                    return Ok((d[0], s));
                }
            }
        }
        /// Следующий SHOW окна, для которого check вернул true (JSON разобран).
        async fn ui_show_until(b: &mut Bot, st: &mut Stats, check: impl Fn(&serde_json::Value) -> bool) -> Result<serde_json::Value> {
            loop {
                let (_, s) = ui_msg(b, st, &[1]).await?;
                if s.len() > 30000 {
                    bail!("JSON окна длиннее 30000 байт: {}", s.len());
                }
                let v: serde_json::Value = serde_json::from_str(&s).with_context(|| format!("JSON окна: {s}"))?;
                if check(&v) {
                    return Ok(v);
                }
            }
        }
        fn uic(op: u8, parts: &[&str]) -> Vec<u8> {
            let mut b = Buf::packet(0x17);
            b.string("MC189|UiC").u8(op);
            for p in parts {
                b.string(p);
            }
            b.take()
        }
        fn item<'a>(v: &'a serde_json::Value, key: &str) -> Option<&'a serde_json::Value> {
            v["items"].as_array()?.iter().find(|i| i["key"] == key)
        }
        fn button(v: &serde_json::Value, id: &str) -> Option<bool> {
            v["buttons"].as_array()?.iter().find(|b| b["id"] == id)?["enabled"].as_bool()
        }
        let mut w = Bot::login(&addr, "BotW").await?;
        let mut sw = Stats::default();
        let pl = w.wait_for(0x08, &mut sw).await?;
        let mut r = Reader::new(&pl);
        let (x0, y0, z0) = (r.f64()?, r.f64()?, r.f64()?);
        w.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0).f32(0.0).f32(0.0).bool(true).take()).await?;
        w.send(Buf::packet(0x01).string("/ship give BotW").take()).await?;
        let t = chat_until(&mut w, &mut sw, "выдан корабль").await?;
        let sid: i32 = match t.find("id ") {
            Some(i) => t[i + 3..].chars().take_while(|c| c.is_ascii_digit()).collect::<String>().parse()?,
            None => bail!("ответ /ship give без id: {t}"),
        };
        let key = format!("ship{sid}");
        let r22 = async {
            w.send(uic(1, &["hangar"])).await?;
            let v = ui_show_until(&mut w, &mut sw, |v| v["id"] == "hangar").await.context("SHOW ангара после OPEN")?;
            let it = item(&v, &key).with_context(|| format!("в ангаре нет {key}: {v}"))?;
            if v["type"] != "list" || v["title"] != "АНГАР" || it["sub"] != "В ангаре" || it["right"] != "100%" || it["icon"] != "ship" {
                bail!("окно ангара не то: {v}");
            }
            println!("22) OPEN hangar → SHOW «{}», {}: {} · {} · {}", v["title"].as_str().unwrap_or(""), key, it["title"], it["sub"], it["right"]);
            w.send(uic(2, &["hangar", &key])).await?;
            let v = ui_show_until(&mut w, &mut sw, |v| v["selected"] == key.as_str() && v["detail"].is_object()).await.context("SHOW после SELECT")?;
            let det = &v["detail"];
            if det["bars"][0]["max"] != 400.0 || det["bars"][1]["value"] != 100.0 || det["slots"][0]["value"] != "Двигатель I" {
                bail!("подробности корабля не те: {det}");
            }
            if button(&v, "call") != Some(true) || button(&v, "store") != Some(false) {
                bail!("кнопки в ангаре: вызвать {:?}, убрать {:?} — ждали да/нет", button(&v, "call"), button(&v, "store"));
            }
            println!("   SELECT → подробности «{}» ({}), корпус {}/{}, щит {}/{}, кнопки: вызвать да, убрать нет", det["title"].as_str().unwrap_or(""),
                det["subtitle"].as_str().unwrap_or(""), det["bars"][0]["value"], det["bars"][0]["max"], det["bars"][1]["value"], det["bars"][1]["max"]);
            w.send(uic(3, &["hangar", "call", &key])).await?;
            let seen = ship_of(&mut w, &mut sw, 1, sid).await.context("SHOW корабля после кнопки «Вызвать»")?;
            let v = ui_show_until(&mut w, &mut sw, |v| item(v, &key).is_some_and(|i| i["sub"].as_str().is_some_and(|s| s.starts_with("В мире"))))
                .await
                .context("обновлённое окно после «Вызвать»")?;
            if button(&v, "store") != Some(true) {
                bail!("корабль в мире, а «Убрать в ангар» недоступна: {v}");
            }
            println!("   BUTTON call → корабль {sid} в мире ({:.1} {:.1} {:.1}), окно: {}", seen.pos[0], seen.pos[1], seen.pos[2], item(&v, &key).unwrap()["sub"]);
            w.send(uic(3, &["hangar", "store", &key])).await?;
            ship_of(&mut w, &mut sw, 2, sid).await.context("HIDE после кнопки «Убрать в ангар»")?;
            ui_show_until(&mut w, &mut sw, |v| item(v, &key).is_some_and(|i| i["sub"] == "В ангаре")).await.context("окно после «Убрать в ангар»")?;
            println!("   BUTTON store → HIDE, окно: В ангаре");
            w.send(Buf::packet(0x01).string("/nav").take()).await?;
            let (_, id) = ui_msg(&mut w, &mut sw, &[3]).await.context("NATIVE после /nav")?;
            if id != "navigator" {
                bail!("/nav → NATIVE {id:?}, ждали navigator");
            }
            println!("   /nav → MC189|Ui NATIVE \"{id}\"");
            w.send(Buf::packet(0x01).string("/ship").take()).await?;
            ui_show_until(&mut w, &mut sw, |v| v["id"] == "hangar" && v["selected"] == key.as_str()).await.context("SHOW после /ship")?;
            println!("   /ship → ангар (выбор {key} сохранён)");
            w.send(uic(4, &["hangar"])).await?;
            Ok::<(), anyhow::Error>(())
        }
        .await;
        w.send(Buf::packet(0x01).string(&format!("/ship remove {sid}")).take()).await?;
        if r22.is_ok() {
            chat_until(&mut w, &mut sw, &format!("Корабль {sid} убран")).await?;
            // окно закрыто (CLOSED) — тикер больше не шлёт SHOW
            let quiet = tokio::time::timeout(Duration::from_millis(1600), wait_payload(&mut w, &mut sw, "MC189|Ui")).await;
            if quiet.is_ok() {
                bail!("после CLOSED пришло MC189|Ui");
            }
        } else {
            tokio::time::sleep(Duration::from_millis(500)).await;
        }
        r22?;
        println!("22) окна v1: ангар (OPEN, SELECT, «Вызвать», «Убрать в ангар», /ship), /nav → навигатор, CLOSED — ок");
    }

    // 23. навыки (docs/SKILLS.md §8, BotS — оператор): в выживании сломать естественный блок (трава рядом с ногами) →
    //     action bar «+… · Шахтёрство»; поставить и сломать камень → опыта нет; /skills addxp BotS mining 200000 →
    //     заголовок «Уровень 56» и спешка (0x1D id 3); /skills set BotS endurance 25 → 0x20 maxHealth 22;
    //     OPEN "skills" → окно с 13 навыками, SELECT, вкладка; уборка: блок вернуть (и снять отметку «поставлен»),
    //     поставленный камень убрать, /skills reset BotS.
    {
        /// Пакеты до первого, для которого f вернул true (за ms миллисекунд); false — не дождались.
        async fn until(b: &mut Bot, ms: u64, mut f: impl FnMut(i32, &[u8]) -> bool) -> Result<bool> {
            let t0 = tokio::time::Instant::now();
            loop {
                let left = Duration::from_millis(ms).saturating_sub(t0.elapsed());
                if left.is_zero() {
                    return Ok(false);
                }
                match tokio::time::timeout(left, b.recv()).await {
                    Err(_) => return Ok(false),
                    Ok(p) => {
                        let p = p?;
                        let mut r = Reader::new(&p);
                        let id = r.varint()?;
                        if f(id, r.rest()) {
                            return Ok(true);
                        }
                    }
                }
            }
        }
        /// Строка над хотбаром (0x02, позиция 2) с текстом want.
        fn bar_has(id: i32, d: &[u8], want: &str) -> bool {
            let mut r = Reader::new(d);
            id == 0x02 && r.string(32767).is_ok_and(|t| t.contains(want)) && r.i8().is_ok_and(|p| p == 2)
        }
        fn ui_json(id: i32, d: &[u8]) -> Option<serde_json::Value> {
            let mut r = Reader::new(d);
            if id != 0x3F || r.string(64).ok()? != "MC189|Ui" || r.u8().ok()? != 1 {
                return None;
            }
            serde_json::from_str(&r.string(30000).ok()?).ok()
        }
        fn uic(op: u8, parts: &[&str]) -> Vec<u8> {
            let mut b = Buf::packet(0x17);
            b.string("MC189|UiC").u8(op);
            for p in parts {
                b.string(p);
            }
            b.take()
        }
        fn item_pkt(id: i16) -> Vec<u8> {
            let mut s = Buf::default();
            s.i16(id).u8(1).i16(0).u8(0);
            s.0
        }
        let mut s = Bot::login(&addr, "BotS").await?;
        let mut ss = Stats::default();
        let pl = s.wait_for(0x08, &mut ss).await?;
        let mut r = Reader::new(&pl);
        let (x0, y0, z0) = (r.f64()?, r.f64()?, r.f64()?);
        s.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0).f32(0.0).f32(0.0).bool(true).take()).await?;
        let gy = y0 as i32 - 1; // клиентский Y земли
        let (fx, fz) = (x0.floor() as i32, z0.floor() as i32);
        let nat = (fx - 2, gy, fz + 2); // естественный блок земли
        let stone = (fx - 2, gy + 1, fz - 2); // сюда бот ставит камень
        let broke = std::cell::Cell::new(false);
        let placed = std::cell::Cell::new(false);
        let r23 = async {
            s.send(Buf::packet(0x01).string("/skills reset BotS").take()).await?;
            chat_until(&mut s, &mut ss, "навыки сброшены").await?;
            s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
            tokio::time::sleep(Duration::from_millis(300)).await;
            s.send(Buf::packet(0x07).i8(0).position(nat.0, nat.1, nat.2).i8(1).take()).await?;
            s.send(Buf::packet(0x07).i8(2).position(nat.0, nat.1, nat.2).i8(1).take()).await?;
            broke.set(true);
            let mut bar = String::new();
            let got = until(&mut s, 3000, |id, d| {
                let ok = bar_has(id, d, "Шахтёрство");
                if ok {
                    bar = Reader::new(d).string(32767).unwrap_or_default();
                }
                ok
            })
            .await?;
            if !got {
                bail!("сломал естественный блок {nat:?} в выживании — нет строки опыта «Шахтёрство»");
            }
            println!("23) естественный блок сломан → action bar {bar}");
            // поставленный игроком камень: опыта нет
            tokio::time::sleep(Duration::from_millis(600)).await; // строка опыта — не чаще 0.5 с
            s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
            s.send(Buf::packet(0x10).i16(36).bytes(&item_pkt(1)).take()).await?;
            s.send(Buf::packet(0x08).position(stone.0, stone.1 - 1, stone.2).u8(1).bytes(&item_pkt(1)).u8(8).u8(16).u8(8).take()).await?;
            placed.set(true);
            s.send(Buf::packet(0x10).i16(36).i16(-1).take()).await?;
            s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
            tokio::time::sleep(Duration::from_millis(300)).await;
            s.send(Buf::packet(0x07).i8(0).position(stone.0, stone.1, stone.2).i8(1).take()).await?;
            s.send(Buf::packet(0x07).i8(2).position(stone.0, stone.1, stone.2).i8(1).take()).await?;
            let mut dropped = false;
            let xp = until(&mut s, 1500, |id, d| {
                dropped |= id == 0x0E;
                bar_has(id, d, "Шахтёрство")
            })
            .await?;
            if xp {
                bail!("за поставленный игроком камень дали опыт");
            }
            if !dropped {
                bail!("поставленный камень не сломался (булыжник не выпал)");
            }
            placed.set(false);
            println!("   поставленный и сломанный камень — опыта нет");
            s.send(Buf::packet(0x01).string("/skills addxp BotS mining 200000").take()).await?;
            let (mut title, mut haste) = (String::new(), false);
            until(&mut s, 3000, |id, d| {
                let mut r = Reader::new(d);
                match id {
                    0x45 if r.varint().ok() == Some(0) => title = r.string(32767).unwrap_or_default(),
                    0x1D => haste |= r.varint().is_ok() && r.i8().ok() == Some(3) && r.i8().ok() == Some(0),
                    _ => {}
                }
                !title.is_empty() && haste
            })
            .await?;
            if !title.contains("Уровень 56") || !haste {
                bail!("addxp mining 200000: заголовок {title:?}, спешка I {haste} — ждали «Уровень 56» и 0x1D id 3");
            }
            println!("   /skills addxp BotS mining 200000 → заголовок {title}, спешка I (0x1D id 3)");
            s.send(Buf::packet(0x01).string("/skills set BotS endurance 25").take()).await?;
            let mut hp = 0.0;
            until(&mut s, 3000, |id, d| {
                let mut r = Reader::new(d);
                if id == 0x20 && r.varint().is_ok() && r.i32().ok() == Some(1) && r.string(64).ok().as_deref() == Some("generic.maxHealth") {
                    hp = r.f64().unwrap_or(0.0);
                }
                hp > 0.0
            })
            .await?;
            if hp != 22.0 {
                bail!("/skills set BotS endurance 25: maxHealth {hp}, ждали 22");
            }
            println!("   /skills set BotS endurance 25 → 0x20 generic.maxHealth {hp}");
            s.send(uic(1, &["skills"])).await?;
            let mut v = serde_json::Value::Null;
            until(&mut s, 3000, |id, d| {
                if let Some(j) = ui_json(id, d).filter(|j| j["id"] == "skills") {
                    v = j;
                }
                !v.is_null()
            })
            .await?;
            let items = v["items"].as_array().map_or(0, |a| a.len());
            let mining = v["items"].as_array().and_then(|a| a.iter().find(|i| i["key"] == "mining")).cloned().unwrap_or_default();
            if v["title"] != "НАВЫКИ" || items != 13 || mining["right"] != "56" {
                bail!("окно навыков не то ({items} навыков, шахтёрство {}): {v}", mining["right"]);
            }
            println!("   OPEN skills → «{}», {}, навыков {items}, шахтёрство: {}", v["title"].as_str().unwrap_or(""), v["subtitle"].as_str().unwrap_or(""), mining["sub"]);
            s.send(uic(2, &["skills", "mining"])).await?;
            let mut v = serde_json::Value::Null;
            until(&mut s, 3000, |id, d| {
                if let Some(j) = ui_json(id, d).filter(|j| j["selected"] == "mining") {
                    v = j;
                }
                !v.is_null()
            })
            .await?;
            if v["detail"]["title"] != "Шахтёрство" || !v["detail"]["slots"].as_array().is_some_and(|a| a.iter().any(|s| s["label"] == "Спешка")) {
                bail!("подробности шахтёрства не те: {}", v["detail"]);
            }
            let slots = v["detail"]["slots"].clone();
            s.send(uic(3, &["skills", "tab:pilot", "mining"])).await?;
            let mut v = serde_json::Value::Null;
            until(&mut s, 3000, |id, d| {
                if let Some(j) = ui_json(id, d).filter(|j| j["id"] == "skills") {
                    v = j;
                }
                !v.is_null()
            })
            .await?;
            if v["items"].as_array().map_or(0, |a| a.len()) != 3 || v["selected"] != "piloting" {
                bail!("вкладка «Пилотирование»: {v}");
            }
            println!("   SELECT mining → бонусы {slots}; вкладка pilot → 3 навыка");
            s.send(uic(4, &["skills"])).await?;
            Ok::<(), anyhow::Error>(())
        }
        .await;
        // уборка: камень (если остался), естественный блок — на место (и снова «естественный»), навыки — сброс
        s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
        tokio::time::sleep(Duration::from_millis(200)).await;
        if placed.get() {
            s.send(Buf::packet(0x07).i8(0).position(stone.0, stone.1, stone.2).i8(1).take()).await?;
        }
        // выпавшее (земля, булыжник) — подобрать, чтобы не лежало 5 минут
        for (px, pz) in [(stone.0, stone.2), (nat.0, nat.2)] {
            s.send(Buf::packet(0x04).f64(px as f64 + 0.5).f64(y0).f64(pz as f64 + 0.5).bool(true).take()).await?;
            tokio::time::sleep(Duration::from_millis(250)).await;
        }
        if broke.get() {
            s.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0).f32(0.0).f32(0.0).bool(true).take()).await?;
            s.send(Buf::packet(0x08).position(nat.0, nat.1 - 1, nat.2).u8(1).bytes(&item_pkt(2)).u8(8).u8(16).u8(8).take()).await?;
            s.send(Buf::packet(0x01).string("/skills unplace ~-2 ~-1 ~2").take()).await?;
            chat_until(&mut s, &mut ss, "естественн").await?;
        }
        s.send(Buf::packet(0x01).string("/skills reset BotS").take()).await?;
        chat_until(&mut s, &mut ss, "навыки сброшены").await?;
        r23?;
        println!("23) навыки: опыт за естественный блок, без опыта за поставленный, уровень/спешка, здоровье 22, окно — ок; уборка сделана");
    }

    // прежнее соединение BotT (шаги 11–15) больше не нужно (в sao шаг 24 пропущен — иначе следующий вход BotT откажут)
    drop(t);
    tokio::time::sleep(Duration::from_millis(500)).await;
    // 24. планеты (docs/PLANETS-V2.md §6; с v3 /tp planet0 — в мир планеты, PLANETS-V3 D.4; BotT — оператор): /nav planet0 → цель «Гея»;
    //     /tp planet0 — на поверхность Геи (мир 100) → столбцы приходят, блок под ногами — трава/земля. Мир не меняется — уборка не нужна.
    if !sao {
        let mut t = Bot::login(&addr, "BotT").await?;
        let mut st = Stats::default();
        t.send(Buf::packet(0x15).string("ru_RU").i8(4).i8(0).bool(true).u8(0x7F).take()).await?;
        let pl = t.wait_for(0x08, &mut st).await?;
        let mut r = Reader::new(&pl);
        let (x0, y0, z0) = (r.f64()?, r.f64()?, r.f64()?);
        t.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0).f32(0.0).f32(0.0).bool(true).take()).await?;
        t.send(Buf::packet(0x17).string("MC189|Hi").i32(2).i32(0).take()).await?;
        wait_payload(&mut t, &mut st, "MC189|Win").await?;
        t.send(Buf::packet(0x01).string("/space").take()).await?;
        wait_payload(&mut t, &mut st, "MC189|World").await?;
        t.send(Buf::packet(0x01).string("/nav planet0").take()).await?;
        let c = chat_until(&mut t, &mut st, "Цель").await?;
        if !c.contains("Гея") {
            bail!("/nav planet0: {c}");
        }
        println!("24) /nav planet0 → цель «Гея»");
        t.send(Buf::packet(0x01).string("/tp planet0").take()).await?;
        // ждём: окно (MC189|Win), позицию (0x08), затем столбец под ногами с нужной секцией
        let (mut wy, mut pos, mut tpmsg) = (None::<i32>, None::<(f64, f64, f64)>, String::new());
        let mut cols: std::collections::HashMap<(i32, i32), Vec<(i32, Vec<u8>)>> = std::collections::HashMap::new();
        let deadline = std::time::Instant::now() + Duration::from_secs(30);
        let under = loop {
            if std::time::Instant::now() > deadline {
                bail!("после /tp planet0 нет столбца под ногами (позиция {pos:?}, окно {wy:?}, столбцов {})", cols.len());
            }
            let p = t.recv().await?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x02 => {
                    let m = r.string(32767)?;
                    if m.contains("Телепорт") {
                        tpmsg = m;
                    }
                }
                0x08 if wy.is_some() => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    pos = Some((x, y + wy.unwrap() as f64, z));
                    t.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                }
                0x3F => {
                    let ch = r.string(64)?;
                    let d = r.rest();
                    if ch == "MC189|Win" && !tpmsg.is_empty() {
                        wy = Some(i32::from_be_bytes(d[0..4].try_into()?));
                    } else if ch == "MC189|Col" || ch == "MC189|Sec" {
                        let (cx, cz) = (i32::from_be_bytes(d[0..4].try_into()?), i32::from_be_bytes(d[4..8].try_into()?));
                        let Some(w) = wy else { continue };
                        let mut at = 9;
                        let e = cols.entry((cx, cz)).or_default();
                        for _ in 0..d[8] {
                            e.push((d[at] as i32 + (w >> 4), d[at + 1..at + 8193].to_vec()));
                            at += 8193;
                        }
                    }
                }
                _ => {}
            }
            if let Some((x, y, z)) = pos {
                let (bx, by, bz) = (x.floor() as i32, y.floor() as i32 - 1, z.floor() as i32);
                if let Some(secs) = cols.get(&(bx >> 4, bz >> 4)) {
                    if let Some((_, data)) = secs.iter().rev().find(|(cy, _)| *cy == by >> 4) {
                        let i = ((((by & 15) << 8) | ((bz & 15) << 4) | (bx & 15)) * 2) as usize;
                        break (u16::from_le_bytes([data[i], data[i + 1]]), (bx, by, bz), cols.len());
                    }
                }
            }
        };
        let (state, at, n) = under;
        println!("   {} → мировые {:?}; столбцов пришло {n}; блок под ногами {:?} = {}:{}", tpmsg.trim_matches('"'), pos.unwrap(), at, state >> 4, state & 15);
        if state >> 4 != 2 && state >> 4 != 3 {
            bail!("под ногами на Гее не трава/земля: {}:{}", state >> 4, state & 15);
        }
        t.send(Buf::packet(0x01).string("/earth").take()).await?;
        wait_payload(&mut t, &mut st, "MC189|World").await?;
        println!("24) планеты v2: Гея — трава под ногами, чанки пришли; BotT вернулся на землю");
    }

    // 25. мир построек (BotT — оператор): /build → мир 1 у клиента (небо космоса), креатив, свой пустой инвентарь;
    //     алмаз в мире построек; /build назад → прежний режим и инвентарь (камень), алмаза нет. Уборка: ячейка 36 пуста.
    if !sao {
        tokio::time::sleep(Duration::from_millis(300)).await;
        let mut t = Bot::login(&addr, "BotT").await?;
        let mut st = Stats::default();
        let pl = t.wait_for(0x08, &mut st).await?;
        let mut r = Reader::new(&pl);
        let (x0, y0, z0) = (r.f64()?, r.f64()?, r.f64()?);
        t.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0).f32(0.0).f32(0.0).bool(true).take()).await?;
        t.send(Buf::packet(0x17).string("MC189|Hi").i32(2).i32(0).take()).await?;
        wait_payload(&mut t, &mut st, "MC189|Win").await?;
        /// Окно 0 (0x30): id предметов по ячейкам (−1 — пусто).
        fn slots(p: &[u8]) -> Result<Vec<i16>> {
            let mut r = Reader::new(p);
            r.varint()?;
            r.u8()?;
            let n = r.i16()?;
            let mut v = Vec::new();
            for _ in 0..n {
                let id = r.i16()?;
                if id >= 0 {
                    r.u8()?;
                    r.i16()?;
                    r.u8()?; // NBT нет (0)
                }
                v.push(id);
            }
            Ok(v)
        }
        async fn window(t: &mut Bot, st: &mut Stats) -> Result<Vec<i16>> {
            loop {
                let p = t.recv().await?;
                let mut r = Reader::new(&p);
                if r.varint()? == 0x30 && r.u8()? == 0 {
                    return slots(&p);
                }
                let _ = st;
            }
        }
        let item = |id: i16| {
            let mut b = Buf::default();
            if id < 0 {
                b.i16(-1);
            } else {
                b.i16(id).u8(5).i16(0).u8(0);
            }
            b.0
        };
        t.send(Buf::packet(0x01).string("/gm 1").take()).await?;
        chat_until(&mut t, &mut st, "").await?;
        t.send(Buf::packet(0x10).i16(36).bytes(&item(1)).take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        t.send(Buf::packet(0x01).string("/gm 0").take()).await?;
        t.send(Buf::packet(0x01).string("/build").take()).await?;
        let w = wait_payload(&mut t, &mut st, "MC189|World").await?;
        if w.len() < 4 || i32::from_be_bytes(w[0..4].try_into()?) != 1 {
            bail!("/build: MC189|World {:?} — ждали 1 (небо космоса)", w);
        }
        let inv = window(&mut t, &mut st).await?;
        if inv.iter().any(|&i| i >= 0) {
            bail!("/build: инвентарь мира построек не пуст: {inv:?}");
        }
        chat_until(&mut t, &mut st, "Мир построек").await?;
        t.send(Buf::packet(0x10).i16(37).bytes(&item(264)).take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        println!("25) /build → мир построек: небо космоса, креатив, пустой инвентарь; алмаз в ячейке 37");
        t.send(Buf::packet(0x01).string("/build").take()).await?;
        wait_payload(&mut t, &mut st, "MC189|World").await?;
        let inv = window(&mut t, &mut st).await?;
        if inv.get(36) != Some(&1) || inv.get(37) != Some(&-1) {
            bail!("/build назад: ячейки 36/37 = {:?}/{:?}, ждали камень и пусто", inv.get(36), inv.get(37));
        }
        // уборка: камень из ячейки 36
        t.send(Buf::packet(0x01).string("/gm 1").take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        t.send(Buf::packet(0x10).i16(36).bytes(&item(-1)).take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        println!("25) мир построек: вход и выход, инвентари раздельно — ок; уборка сделана");
    }

    // 26. свои предметы (docs/ITEMS-V1.md, BotS — оператор): MC189|ItemsHave (нули) → MC189|Items, хэш верный;
    //     тот же хэш → ничего не шлёт; /item give laser_drill 1 3 → слот с NBT (r=3, в Lore 3 свойства);
    //     руда титана (поставлена в творческом) сломана буром в выживании → сырой титан в инвентаре, прочность −1
    //     (0 — если спасла бережливость). Уборка: блок сломан, инвентарь бота очищен, /gm 1.
    {
        /// NBT → JSON (числа как есть, long — числом).
        fn nbt(r: &mut Reader, ty: u8, depth: u32) -> Result<serde_json::Value> {
            use serde_json::Value as V;
            if depth > 32 {
                bail!("NBT слишком глубокий");
            }
            Ok(match ty {
                1 => V::from(r.i8()?),
                2 => V::from(r.i16()?),
                3 => V::from(r.i32()?),
                4 => V::from(r.i64()?),
                5 => V::from(r.f32()?),
                6 => V::from(r.f64()?),
                7 => {
                    let n = r.i32()?.max(0) as usize;
                    V::from(r.bytes(n)?.to_vec())
                }
                8 => {
                    let n = r.u16()? as usize;
                    V::from(String::from_utf8_lossy(r.bytes(n)?).to_string())
                }
                9 => {
                    let t = r.u8()?;
                    let n = r.i32()?.max(0);
                    V::Array((0..n).map(|_| nbt(r, t, depth + 1)).collect::<Result<_>>()?)
                }
                10 => {
                    let mut m = serde_json::Map::new();
                    loop {
                        let t = r.u8()?;
                        if t == 0 {
                            break;
                        }
                        let n = r.u16()? as usize;
                        let k = String::from_utf8_lossy(r.bytes(n)?).to_string();
                        m.insert(k, nbt(r, t, depth + 1)?);
                    }
                    V::Object(m)
                }
                11 => {
                    let n = r.i32()?.max(0);
                    V::Array((0..n).map(|_| r.i32().map(V::from)).collect::<Result<_>>()?)
                }
                _ => bail!("NBT тип {ty}"),
            })
        }
        type Slot = Option<(i16, u8, i16, serde_json::Value)>;
        fn slot_nbt(r: &mut Reader) -> Result<Slot> {
            let id = r.i16()?;
            if id < 0 {
                return Ok(None);
            }
            let (n, d, t) = (r.u8()?, r.i16()?, r.u8()?);
            let tag = if t == 0 {
                serde_json::Value::Null
            } else {
                let k = r.u16()? as usize;
                r.bytes(k)?;
                nbt(r, t, 0)?
            };
            Ok(Some((id, n, d, tag)))
        }
        async fn window26(b: &mut Bot) -> Result<Vec<Slot>> {
            loop {
                let p = b.recv().await?;
                let mut r = Reader::new(&p);
                if r.varint()? == 0x30 && r.u8()? == 0 {
                    let n = r.i16()?;
                    return (0..n).map(|_| slot_nbt(&mut r)).collect();
                }
            }
        }
        /// MC189|Items (или части MC189|ItemsP) → текст JSON; false в .1 — за ms ничего не пришло.
        async fn items_bundle(b: &mut Bot, ms: u64) -> Result<Option<String>> {
            let t0 = tokio::time::Instant::now();
            let mut parts: Vec<Option<Vec<u8>>> = Vec::new();
            loop {
                let left = Duration::from_millis(ms).saturating_sub(t0.elapsed());
                let Ok(p) = tokio::time::timeout(left, b.recv()).await else { return Ok(None) };
                let p = p?;
                let mut r = Reader::new(&p);
                if r.varint()? != 0x3F {
                    continue;
                }
                let z = match r.string(64)?.as_str() {
                    "MC189|Items" => r.rest().to_vec(),
                    "MC189|ItemsP" => {
                        let (i, n) = (r.u16()? as usize, r.u16()? as usize);
                        parts.resize(n, None);
                        parts[i] = Some(r.rest().to_vec());
                        if parts.iter().any(|p| p.is_none()) {
                            continue;
                        }
                        parts.iter().flatten().flatten().copied().collect()
                    }
                    _ => continue,
                };
                let mut text = String::new();
                std::io::Read::read_to_string(&mut flate2::read::ZlibDecoder::new(&z[..]), &mut text)?;
                return Ok(Some(text));
            }
        }
        tokio::time::sleep(Duration::from_millis(300)).await;
        let mut s = Bot::login(&addr, "BotS").await?;
        let mut ss = Stats::default();
        let pl = s.wait_for(0x08, &mut ss).await?;
        let mut r = Reader::new(&pl);
        let (x0, y0, z0) = (r.f64()?, r.f64()?, r.f64()?);
        s.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0).f32(0.0).f32(0.0).bool(true).take()).await?;
        // пакет предметов
        s.send(Buf::packet(0x17).string("MC189|ItemsHave").bytes(&[0u8; 32]).take()).await?;
        let text = items_bundle(&mut s, 5000).await?.context("MC189|ItemsHave → нет MC189|Items")?;
        let v: serde_json::Value = serde_json::from_str(&text).context("MC189|Items: не JSON")?;
        let hash = v["hash"].as_str().unwrap_or("").to_string();
        let rest = text.strip_prefix(&format!("{{\"hash\":\"{hash}\",")).context("MC189|Items: нет hash в начале")?;
        use sha2::Digest;
        let got: [u8; 32] = sha2::Sha256::digest(format!("{{{rest}").as_bytes()).into();
        let got_hex: String = got.iter().map(|b| format!("{b:02x}")).collect();
        if got_hex != hash {
            bail!("MC189|Items: хэш {hash}, а у содержимого {got_hex}");
        }
        let find = |key: &str| v["items"].as_array().and_then(|a| a.iter().find(|i| i["key"] == key).cloned());
        let drill = find("laser_drill").context("в MC189|Items нет laser_drill")?;
        let raw = find("raw_titanium").context("в MC189|Items нет raw_titanium")?;
        let (drill_id, raw_id) = (drill["id"].as_i64().unwrap_or(0) as i16, raw["id"].as_i64().unwrap_or(0) as i16);
        let nt = v["textures"].as_object().map_or(0, |t| t.len());
        println!("26) MC189|Items: предметов {}, текстур {nt}, {} байт JSON, хэш верный ({}…)", v["items"].as_array().map_or(0, |a| a.len()), text.len(), &hash[..12]);
        let mut hb = [0u8; 32];
        for i in 0..32 {
            hb[i] = u8::from_str_radix(&hash[2 * i..2 * i + 2], 16)?;
        }
        s.send(Buf::packet(0x17).string("MC189|ItemsHave").bytes(&hb).take()).await?;
        if items_bundle(&mut s, 1000).await?.is_some() {
            bail!("MC189|ItemsHave с верным хэшем — сервер всё равно прислал MC189|Items");
        }
        println!("   тот же хэш → сервер ничего не шлёт");
        // бур редкости 3
        s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
        chat_until(&mut s, &mut ss, "").await?;
        s.send(Buf::packet(0x01).string("/item give laser_drill 1 3").take()).await?;
        let mut w = window26(&mut s).await?;
        for _ in 0..5 {
            if w[36].as_ref().is_some_and(|i| i.0 == drill_id) {
                break;
            }
            w = window26(&mut s).await?;
        }
        let Some((_, _, d0, tag)) = w[36].clone().filter(|i| i.0 == drill_id) else { bail!("/item give: в ячейке 36 не бур: {:?}", w[36]) };
        let lore: Vec<String> = tag["display"]["Lore"].as_array().into_iter().flatten().filter_map(|l| l.as_str().map(String::from)).collect();
        let props = lore.iter().filter(|l| l.starts_with("§7")).count();
        if tag["mc189"]["r"] != 3 || props != 3 || tag["mc189"]["kind"] != "drill" || d0 != 0 {
            bail!("/item give laser_drill 1 3: NBT {tag}");
        }
        let dmax = tag["mc189"]["dmax"].as_i64().unwrap_or(0);
        let saver = lore.iter().any(|l| l.contains("Бережливость"));
        let magnet = lore.iter().any(|l| l.contains("Магнит"));
        println!("   бур: {} — {}, dmax {dmax}, spd {}", tag["display"]["Name"], lore.join(" | "), tag["mc189"]["spd"]);
        // руда титана рядом, бур в руке, выживание
        let gy = y0 as i32 - 1;
        let ore = (x0.floor() as i32 + 2, gy + 1, z0.floor() as i32 - 2);
        let mut ob = Buf::default();
        ob.i16(1028).u8(1).i16(0).u8(0);
        s.send(Buf::packet(0x10).i16(37).bytes(&ob.0).take()).await?;
        s.send(Buf::packet(0x09).i16(1).take()).await?;
        s.send(Buf::packet(0x08).position(ore.0, ore.1 - 1, ore.2).u8(1).bytes(&ob.0).u8(8).u8(16).u8(8).take()).await?;
        s.send(Buf::packet(0x10).i16(37).i16(-1).take()).await?;
        s.send(Buf::packet(0x09).i16(0).take()).await?;
        s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
        tokio::time::sleep(Duration::from_millis(400)).await;
        s.send(Buf::packet(0x07).i8(0).position(ore.0, ore.1, ore.2).i8(1).take()).await?;
        s.send(Buf::packet(0x07).i8(2).position(ore.0, ore.1, ore.2).i8(1).take()).await?;
        let mut got_raw = 0u32;
        let mut dmg = None;
        let t0 = tokio::time::Instant::now();
        while t0.elapsed() < Duration::from_secs(if saver { 4 } else { 6 }) && (got_raw == 0 || dmg.as_ref().map_or(true, |d: &(i16, Option<serde_json::Value>)| d.0 < 1)) {
            if !magnet {
                // подойти к выпавшему
                tokio::time::sleep(Duration::from_millis(500)).await;
                s.send(Buf::packet(0x04).f64(ore.0 as f64 + 0.5).f64(y0).f64(ore.2 as f64 + 0.5).bool(true).take()).await?;
            }
            let Ok(w) = tokio::time::timeout(Duration::from_millis(1500), window26(&mut s)).await else { continue };
            let w = w?;
            got_raw = w.iter().flatten().filter(|i| i.0 == raw_id).map(|i| i.1 as u32).sum();
            dmg = w[36].as_ref().filter(|i| i.0 == drill_id).map(|i| (i.2, i.3["display"]["Lore"].as_array().and_then(|l| l.last().cloned())));
        }
        let (d1, last) = dmg.clone().context("после ломания руды бура нет в ячейке 36")?;
        if got_raw == 0 {
            bail!("руда титана сломана буром — сырого титана ({raw_id}) в инвентаре нет");
        }
        if !(d1 == 1 || (saver && d1 == 0)) {
            bail!("прочность бура: урон {d1}, ждали 1 (бережливость: {saver})");
        }
        let want = format!("Прочность {} / {dmax}", dmax - d1 as i64);
        if !last.as_ref().and_then(|l| l.as_str()).is_some_and(|l| l.contains(&want)) {
            bail!("описание бура после ломания: {last:?}, ждали «{want}»");
        }
        println!("26) руда титана → сырой титан ×{got_raw} в инвентаре{}; бур: урон {d1} («{want}»)", if magnet { " (магнит)" } else { "" });
        // уборка: инвентарь бота очистить
        async fn clear_inv(s: &mut Bot) -> Result<()> {
            s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
            tokio::time::sleep(Duration::from_millis(300)).await;
            for i in 9..45i16 {
                s.send(Buf::packet(0x10).i16(i).i16(-1).take()).await?;
            }
            tokio::time::sleep(Duration::from_millis(300)).await;
            Ok(())
        }
        clear_inv(&mut s).await?;
        // кирка-молот (редкость 0 — без свойств): 3×3 камня в воздухе, удар сверху по центру → все 9 сломаны,
        // 9 булыжников, урон 9. Уборка: что осталось — сломать в творческом.
        let hammer_id = find("hammer_pick").and_then(|h| h["id"].as_i64()).map(|i| i as i16);
        if let Some(hammer_id) = hammer_id {
            s.send(Buf::packet(0x01).string("/item give hammer_pick 1 0").take()).await?;
            let mut stone = Buf::default();
            stone.i16(1).u8(64).i16(0).u8(0);
            s.send(Buf::packet(0x10).i16(37).bytes(&stone.0).take()).await?;
            s.send(Buf::packet(0x09).i16(1).take()).await?;
            let cells: Vec<(i32, i32, i32)> = (-1..=1).flat_map(|dx| (-1..=1).map(move |dz| (ore.0 + dx, ore.1, ore.2 + dz))).collect();
            for c in &cells {
                s.send(Buf::packet(0x08).position(c.0, c.1 - 1, c.2).u8(1).bytes(&stone.0).u8(8).u8(16).u8(8).take()).await?;
            }
            s.send(Buf::packet(0x10).i16(37).i16(-1).take()).await?;
            s.send(Buf::packet(0x09).i16(0).take()).await?;
            s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
            tokio::time::sleep(Duration::from_millis(400)).await;
            let res: Result<(u32, i16)> = async {
                s.send(Buf::packet(0x07).i8(0).position(ore.0, ore.1, ore.2).i8(1).take()).await?;
                s.send(Buf::packet(0x07).i8(2).position(ore.0, ore.1, ore.2).i8(1).take()).await?;
                let (mut cobble, mut hd) = (0u32, 0i16);
                let t0 = tokio::time::Instant::now();
                while t0.elapsed() < Duration::from_secs(6) && (cobble < 9 || hd < 9) {
                    tokio::time::sleep(Duration::from_millis(400)).await;
                    s.send(Buf::packet(0x04).f64(ore.0 as f64 + 0.5).f64(y0).f64(ore.2 as f64 + 0.5).bool(true).take()).await?;
                    let Ok(w) = tokio::time::timeout(Duration::from_millis(1500), window26(&mut s)).await else { continue };
                    let w = w?;
                    cobble = w.iter().flatten().filter(|i| i.0 == 4).map(|i| i.1 as u32).sum();
                    hd = w[36].as_ref().filter(|i| i.0 == hammer_id).map_or(0, |i| i.2);
                }
                Ok((cobble, hd))
            }
            .await;
            // уборка: оставшиеся камни (если молот не сломал) — в творческом
            s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
            tokio::time::sleep(Duration::from_millis(300)).await;
            for c in &cells {
                s.send(Buf::packet(0x07).i8(0).position(c.0, c.1, c.2).i8(1).take()).await?;
            }
            let (cobble, hd) = res?;
            if cobble != 9 || hd != 9 {
                bail!("кирка-молот по центру 3×3 камня: булыжников {cobble}, урон {hd} — ждали 9 и 9");
            }
            println!("26) кирка-молот: удар по центру 3×3 → 9 блоков сломано, 9 булыжников, урон 9");
            clear_inv(&mut s).await?;
        }
        // оружие TACZ (5200/5201): ключ с «:» и «-», вкладка "tacz", сетка есть, имя текстуры без «:»; патроны в
        // магазине (урон 30) у материала не дают в описании прочности/«сломан»
        if let (Some(ak), Some(pat)) = (find("taczfork:ak-47"), find("taczfork:ak-47-patron")) {
            let tex = v["textures"].as_object().cloned().unwrap_or_default();
            for it in [&ak, &pat] {
                let names: Vec<&str> = it["mesh"]["tex"].as_array().into_iter().flatten().filter_map(|t| t.as_str()).collect();
                let quads = it["mesh"]["quads"].as_array().map_or(0, |q| q.len());
                if it["tab"] != "tacz" || quads == 0 || names.is_empty() || names.iter().any(|n| n.contains(':') || !tex.contains_key(*n)) {
                    bail!("MC189|Items: {} — tab {}, квадов {quads}, текстуры {names:?}", it["key"], it["tab"]);
                }
            }
            let (ak_id, pat_id) = (ak["id"].as_i64().unwrap_or(0) as i16, pat["id"].as_i64().unwrap_or(0) as i16);
            if (ak_id, pat_id) != (5200, 5201) {
                bail!("TACZ: id {ak_id}/{pat_id}, ждали 5200/5201");
            }
            s.send(Buf::packet(0x01).string("/item give taczfork:ak-47").take()).await?;
            chat_until(&mut s, &mut ss, "Выдано").await?;
            let mut gun = Buf::default();
            gun.i16(5200).u8(1).i16(30).u8(0);
            s.send(Buf::packet(0x10).i16(36).bytes(&gun.0).take()).await?;
            s.send(Buf::packet(0x01).string("/item give taczfork:ak-47-patron 5").take()).await?;
            let res: Result<(Slot, u32)> = async {
                loop {
                    let w = tokio::time::timeout(Duration::from_secs(3), window26(&mut s)).await.context("окно после /item give")??;
                    let pats: u32 = w.iter().flatten().filter(|i| i.0 == pat_id).map(|i| i.1 as u32).sum();
                    if pats >= 5 && w[36].as_ref().is_some_and(|i| i.0 == ak_id && i.2 == 30) {
                        return Ok((w[36].clone(), pats));
                    }
                }
            }
            .await;
            clear_inv(&mut s).await?;
            let (slot, pats) = res?;
            let (_, n, d, tag) = slot.unwrap();
            let lore = tag["display"]["Lore"].to_string();
            if n != 1 || d != 30 || !tag["display"]["Name"].as_str().is_some_and(|t| t.contains("АК-47")) || tag["mc189"]["kind"] != "material" || lore.contains("Прочность") || lore.contains("Сломан") {
                bail!("АК-47 с магазином 30: ×{n}, урон {d}, NBT {tag}");
            }
            println!("26) TACZ: /item give taczfork:ak-47 и …-patron (×{pats}) — ок; АК-47 урон 30 → {} {lore}", tag["display"]["Name"]);
        }
        // 27. крафт (docs/CRAFT-V1.md): 2×2 — машинная рама из слитков (клик и shift-клик по результату);
        //     верстак (блок 58, ПКМ) 3×3 — тяжёлая головка по рисунку, результат забирается, закрытие возвращает вещи.
        async fn read_win(s: &mut Bot, wid: u8) -> Result<(Vec<Slot>, Slot)> {
            let t0 = tokio::time::Instant::now();
            let (mut w, mut cur): (Option<Vec<Slot>>, Option<Slot>) = (None, None);
            while t0.elapsed() < Duration::from_secs(3) && !(w.is_some() && cur.is_some()) {
                let Ok(p) = tokio::time::timeout(Duration::from_millis(500), s.recv()).await else { continue };
                let p = p?;
                let mut r = Reader::new(&p);
                match r.varint()? {
                    0x30 => {
                        if r.u8()? == wid {
                            let n = r.i16()?;
                            w = Some((0..n).map(|_| slot_nbt(&mut r)).collect::<Result<Vec<_>>>()?);
                            cur = None;
                        }
                    }
                    0x2F => {
                        if r.i8()? == -1 && r.i16()? == -1 && w.is_some() {
                            cur = Some(slot_nbt(&mut r)?);
                        }
                    }
                    _ => {}
                }
            }
            Ok((w.context("окно не пришло")?, cur.context("курсор не пришёл")?))
        }
        async fn click_read(s: &mut Bot, wid: u8, slot: i16, button: u8, mode: u8) -> Result<(Vec<Slot>, Slot)> {
            s.send(Buf::packet(0x0E).u8(wid).i16(slot).u8(button).i16(1).u8(mode).i16(-1).take()).await?;
            read_win(s, wid).await
        }
        let ic = |sl: &Slot| sl.as_ref().map(|i| (i.0, i.1));
        let creative_set = |slot: i16, id: i16, n: u8| {
            let mut b = Buf::default();
            b.i16(id).u8(n).i16(0).u8(0);
            Buf::packet(0x10).i16(slot).bytes(&b.0).take()
        };
        // --- 2×2
        s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        for i in 1..=4 {
            s.send(creative_set(i, 5032, 3)).await?;
        }
        s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
        tokio::time::sleep(Duration::from_millis(400)).await;
        let (w, cur) = click_read(&mut s, 0, 0, 0, 0).await?;
        if ic(&cur) != Some((5050, 1)) || ic(&w[1]) != Some((5032, 2)) {
            bail!("крафт 2×2: курсор {:?}, сетка {:?} — ждали машинную раму ×1 и слитки ×2", ic(&cur), ic(&w[1]));
        }
        let (w, cur) = click_read(&mut s, 0, 0, 0, 1).await?;
        let frames: u32 = w.iter().flatten().filter(|i| i.0 == 5050).map(|i| i.1 as u32).sum();
        if frames != 2 || ic(&cur) != Some((5050, 1)) || (0..=4).any(|i| w[i].is_some()) {
            bail!("shift-крафт 2×2: рам в окне {frames} (ждали 2), курсор {:?}, сетка/результат {:?}", ic(&cur), (0..=4).map(|i| ic(&w[i])).collect::<Vec<_>>());
        }
        println!("27) крафт 2×2: рама ×1 с курсора, shift — ещё ×2, ингредиенты потрачены");
        clear_inv(&mut s).await?;
        // --- верстак
        let tb = ore;
        let mut tbl = Buf::default();
        tbl.i16(58).u8(1).i16(0).u8(0);
        s.send(Buf::packet(0x08).position(tb.0, tb.1 - 1, tb.2).u8(1).bytes(&tbl.0).u8(8).u8(16).u8(8).take()).await?;
        s.send(creative_set(9, 5037, 4)).await?;
        s.send(creative_set(10, 5041, 4)).await?;
        s.send(creative_set(11, 5038, 3)).await?;
        s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
        tokio::time::sleep(Duration::from_millis(400)).await;
        s.send(Buf::packet(0x08).position(tb.0, tb.1, tb.2).u8(1).i16(-1).u8(8).u8(8).u8(8).take()).await?;
        let (w, _) = read_win(&mut s, 2).await.context("ПКМ по блоку 58 — окно верстака не открылось")?;
        if w.len() != 46 {
            bail!("окно верстака: {} ячеек, ждали 46", w.len());
        }
        // Т на 1,3,7,9; Н на 2,4,6,8; К в центр (5): рисунок TNT/NCN/TNT
        click_read(&mut s, 2, 10, 0, 0).await?;
        for c in [1, 3, 7, 9] {
            click_read(&mut s, 2, c, 1, 0).await?;
        }
        click_read(&mut s, 2, 11, 0, 0).await?;
        for c in [2, 4, 6, 8] {
            click_read(&mut s, 2, c, 1, 0).await?;
        }
        click_read(&mut s, 2, 12, 0, 0).await?;
        click_read(&mut s, 2, 5, 1, 0).await?;
        let (w, _) = click_read(&mut s, 2, 12, 0, 0).await?; // остаток кобальта обратно
        if ic(&w[0]) != Some((5053, 1)) {
            bail!("верстак: по рисунку результат {:?}, ждали тяжёлую головку (5053)", ic(&w[0]));
        }
        let (w, cur) = click_read(&mut s, 2, 0, 0, 0).await?;
        if ic(&cur) != Some((5053, 1)) || (1..=9).any(|i| w[i].is_some()) || w[0].is_some() {
            bail!("верстак: после взятия курсор {:?}, сетка {:?}", ic(&cur), (0..=9).map(|i| ic(&w[i])).collect::<Vec<_>>());
        }
        let (w, _) = click_read(&mut s, 2, 10, 0, 0).await?;
        if ic(&w[10]) != Some((5053, 1)) || ic(&w[12]) != Some((5038, 2)) {
            bail!("верстак: головка в рюкзаке {:?}, кобальт {:?} (ждали (5053,1), (5038,2))", ic(&w[10]), ic(&w[12]));
        }
        println!("27) верстак 3×3: головка по рисунку, ингредиенты потрачены, результат взят");
        // закрытие возвращает сетку и курсор
        click_read(&mut s, 2, 12, 0, 0).await?;
        click_read(&mut s, 2, 1, 1, 0).await?;
        s.send(Buf::packet(0x0D).u8(2).take()).await?;
        let (w, cur) = read_win(&mut s, 0).await?;
        let cobalt: u32 = w.iter().flatten().filter(|i| i.0 == 5038).map(|i| i.1 as u32).sum();
        if cobalt != 2 || cur.is_some() {
            bail!("закрытие верстака: кобальта в рюкзаке {cobalt} (ждали 2), курсор {:?}", ic(&cur));
        }
        println!("27) закрытие верстака вернуло вещи из сетки и курсора в рюкзак");
        // --- печь (блок 61): сырой титан + уголь → титановый слиток
        clear_inv(&mut s).await?;
        s.send(Buf::packet(0x07).i8(0).position(tb.0, tb.1, tb.2).i8(1).take()).await?; // верстак долой
        tokio::time::sleep(Duration::from_millis(300)).await;
        let mut fur = Buf::default();
        fur.i16(61).u8(1).i16(0).u8(0);
        s.send(Buf::packet(0x08).position(tb.0, tb.1 - 1, tb.2).u8(1).bytes(&fur.0).u8(8).u8(16).u8(8).take()).await?;
        s.send(creative_set(9, 5011, 1)).await?;
        s.send(creative_set(10, 263, 1)).await?;
        s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
        tokio::time::sleep(Duration::from_millis(400)).await;
        s.send(Buf::packet(0x08).position(tb.0, tb.1, tb.2).u8(1).i16(-1).u8(8).u8(8).u8(8).take()).await?;
        let (w, _) = read_win(&mut s, 3).await.context("ПКМ по блоку 61 — окно печи не открылось")?;
        if w.len() != 39 {
            bail!("окно печи: {} ячеек, ждали 39", w.len());
        }
        click_read(&mut s, 3, 3, 0, 0).await?; // сырьё на курсор
        click_read(&mut s, 3, 0, 0, 0).await?; // на вход
        click_read(&mut s, 3, 4, 0, 0).await?; // уголь на курсор
        let (w, cur) = click_read(&mut s, 3, 1, 0, 0).await?; // в топливо
        if ic(&w[0]) != Some((5011, 1)) || ic(&w[1]) != Some((263, 1)) || cur.is_some() {
            bail!("печь: вход {:?}, топливо {:?}, курсор {:?}", ic(&w[0]), ic(&w[1]), ic(&cur));
        }
        // ждём слиток в выходе (печь сама присылает ячейки и свойства), заодно смотрим смену блока на горящий
        let t0 = tokio::time::Instant::now();
        let (mut ingot, mut lit) = (false, false);
        while t0.elapsed() < Duration::from_secs(25) && !ingot {
            let Ok(p) = tokio::time::timeout(Duration::from_millis(500), s.recv()).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x2F => {
                    if r.i8()? == 3 && r.i16()? == 2 {
                        ingot = ic(&slot_nbt(&mut r)?) == Some((5039, 1));
                    }
                }
                0x23 => {
                    let _ = r.position()?;
                    lit |= r.varint()? >> 4 == 62;
                }
                _ => {}
            }
        }
        if !ingot {
            bail!("печь: за 25 с слиток (5039) в выходе не появился");
        }
        println!("28) печь: сырой титан + уголь → титановый слиток за {:.0} с, блок горел: {}", t0.elapsed().as_secs_f32(), if lit { "да" } else { "не замечено" });
        click_read(&mut s, 3, 3, 0, 0).await?; // (пустая ячейка рюкзака — ничего не делает)
        let (w, cur) = click_read(&mut s, 3, 2, 0, 0).await?; // забрать слиток
        if ic(&cur) != Some((5039, 1)) || w[2].is_some() || w[1].is_some() {
            bail!("печь: курсор {:?}, выход {:?}, топливо {:?} (ждали слиток на курсоре, уголь сгорел)", ic(&cur), ic(&w[2]), ic(&w[1]));
        }
        s.send(Buf::packet(0x0D).u8(3).take()).await?; // закрыть: курсор — в рюкзак
        let (w, cur) = read_win(&mut s, 0).await?;
        let got: u32 = w.iter().flatten().filter(|i| i.0 == 5039).map(|i| i.1 as u32).sum();
        if got != 1 || cur.is_some() {
            bail!("закрытие печи: слитков в рюкзаке {got} (ждали 1), курсор {:?}", ic(&cur));
        }
        println!("28) слиток забран из выхода, закрытие вернуло курсор в рюкзак");
        // --- станция ремонта (блок 834): сломанный бур (урон = прочность) + 4 титановых слитка → чинится наполовину
        clear_inv(&mut s).await?;
        s.send(Buf::packet(0x07).i8(0).position(tb.0, tb.1, tb.2).i8(1).take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        let mut st = Buf::default();
        st.i16(834).u8(1).i16(0).u8(0);
        s.send(Buf::packet(0x08).position(tb.0, tb.1 - 1, tb.2).u8(1).bytes(&st.0).u8(8).u8(16).u8(8).take()).await?;
        let mut broken = Buf::default();
        broken.i16(5100).u8(1).i16(1200).u8(0);
        s.send(Buf::packet(0x10).i16(9).bytes(&broken.0).take()).await?;
        s.send(creative_set(10, 5039, 4)).await?;
        s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
        tokio::time::sleep(Duration::from_millis(400)).await;
        s.send(Buf::packet(0x08).position(tb.0, tb.1, tb.2).u8(1).i16(-1).u8(8).u8(8).u8(8).take()).await?;
        let (w, _) = read_win(&mut s, 4).await.context("ПКМ по блоку 834 — окно станции ремонта не открылось")?;
        if w.len() != 41 {
            bail!("окно станции ремонта: {} ячеек, ждали 41", w.len());
        }
        click_read(&mut s, 4, 5, 0, 0).await?; // бур на курсор
        click_read(&mut s, 4, 0, 0, 0).await?; // в ячейку инструмента
        click_read(&mut s, 4, 6, 0, 0).await?; // слитки на курсор
        let (w, cur) = click_read(&mut s, 4, 1, 0, 0).await?; // в ячейку материала
        let dm = |sl: &Slot| sl.as_ref().map(|i| (i.0, i.2));
        if dm(&w[0]) != Some((5100, 1200)) || ic(&w[1]) != Some((5039, 4)) || dm(&w[4]) != Some((5100, 600)) || cur.is_some() {
            bail!("станция: инструмент {:?}, материал {:?}, результат {:?}, курсор {:?} — ждали бур(1200), слитки 4, результат бур(600)", dm(&w[0]), ic(&w[1]), dm(&w[4]), ic(&cur));
        }
        let (w, cur) = click_read(&mut s, 4, 4, 0, 0).await?; // забрать результат
        if dm(&cur) != Some((5100, 600)) || w[0].is_some() || ic(&w[1]) != Some((5039, 2)) || w[4].is_some() {
            bail!("станция после ремонта: курсор {:?}, инструмент {:?}, материал {:?}", dm(&cur), dm(&w[0]), ic(&w[1]));
        }
        println!("29) станция ремонта: сломанный бур (1200/1200) починен до 600, потрачено 2 слитка");
        s.send(Buf::packet(0x0D).u8(4).take()).await?; // закрыть: курсор и ячейки — в рюкзак
        let (w, cur) = read_win(&mut s, 0).await?;
        let drill = w.iter().flatten().find(|i| i.0 == 5100).map(|i| i.2);
        let ing: u32 = w.iter().flatten().filter(|i| i.0 == 5039).map(|i| i.1 as u32).sum();
        if drill != Some(600) || ing != 2 || cur.is_some() {
            bail!("закрытие станции: бур {:?}, слитков {ing} (ждали 600 и 2), курсор {:?}", drill, ic(&cur));
        }
        println!("29) закрытие станции вернуло бур и остаток материала в рюкзак");
        // уборка
        clear_inv(&mut s).await?;
        s.send(Buf::packet(0x07).i8(0).position(tb.0, tb.1, tb.2).i8(1).take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        println!("26) свои предметы — ок; уборка сделана");
    }

    // 30. модуль tacz189 (MC189_BOT_GUNS=1, сервер с module/libtacz189): BotS (стрелок) и BotT (цель), оба операторы.
    //     /gun give → AK-47 (магазин 30 в «уроне»); одиночный: ПКМ → у BotT падает здоровье, магазин 29;
    //     Q → перезарядка (не выброс): через 1.55 с магазин 31 (закрытый затвор), патроны −2; авто: MC189|Gun
    //     нажат/отпущен → очередь. Затем клиент с поддержкой (docs/TACZ-CLIENT.md): MC189|Gun [6] HELLO → STATE;
    //     [3]/[4] → STATE; ПКМ не стреляет; [1]/[0] → SHOT, BULLET (в BotT, флаги 3), HIT, звук tacz189:ak47.shoot;
    //     BotT без HELLO — ванильный звук и без MC189|GunFx; R [2] → STATE перезарядка; строки над хотбаром нет.
    //     Уборка: творческий режим, ячейки оружия и патронов пусты.
    if std::env::var("MC189_BOT_GUNS").is_ok() {
        tacz_step(&addr).await?;
    }

    // 31. модуль building (MC189_BOT_BUILDING=1, сервер с module/libbuilding): /blocks — список из 5 блоков;
    //     /blocks give iron 3 (BotS — оператор) → Set Slot с блоком 1043 ×3. Уборка: творческий режим, ячейка пуста.
    if std::env::var("MC189_BOT_BUILDING").is_ok() {
        building_step(&addr).await?;
    }

    if std::env::var("MC189_BOT_CREDITS").is_ok() {
        credits_step(&addr).await?;
    }

    if std::env::var("MC189_BOT_INFOWINDOWS").is_ok() {
        infowindows_step(&addr).await?;
    }

    if std::env::var("MC189_BOT_BUILDER").is_ok() {
        builder_step(&addr).await?;
    }

    // 33. сундуки (docs/RUINS-V1.md §1): поставить, положить, закрыть/открыть (на месте), забрать, shift-клик,
    //     второй сундук рядом отказан, слом → окно больше не открывается. Уборка: блоки и инвентарь.
    chest_step(&addr).await?;

    // 34. руины (docs/RUINS-V1.md §2; только MC189_BOT_RUINS=1 — на боевом сервере съест лут настоящего сундука руины):
    //     /planet tp Гея, /ruin tp, /ruin near → сундук руины; открыть → есть лут; забрать стопку; закрыть/открыть → её нет,
    //     остальное на месте; сломать, поставить новый на том же месте → пусто (лута второй раз нет). Уборка: блок и инвентарь.
    if !sao {
        if std::env::var("MC189_BOT_RUINS").is_ok() {
            ruin_step(&addr).await?;
            // 38. башня ИИ (docs/TOWERS-DRILL-5G.md §11): зона, узлы, ядро, тайник, повторное заражение
            tower_step(&addr).await?;
            // 39. бур корабля (docs/TOWERS-DRILL-5G.md §11): порода исчезает, руда — в рюкзак, отказы (рюкзак, варп, постройка)
            drill_step(&addr).await?;
        }

        // 35а. миры планет (docs/PLANETS-V3.md C, этап 1; BotT — оператор): /planet list; /planet tp Гея → MC189|World 100,
        //      блок под ногами — трава или земля; столбец cx с содержимым как у cx + W/16 (мир замкнут: игрок уходит на x + W);
        //      /planet tp Нексус → MC189|World 108. Уборка: /earth.
        planet_world_step(&addr).await?;

        // 35. замыкание мира планеты (docs/PLANETS-V3.md B.4, этап 2; BotA и BotB — операторы, оба на Гее у шва x = 0 ≡ W):
        //     A на x = W − 2, B на x = 2 — видят друг друга в 4 блоках (A видит B на W + 2, B видит A на −2);
        //     столбцы A с cx ≥ W/16 побайтно равны столбцам B с cx − W/16, и после перехода A через шов тоже;
        //     A ставит и ломает блок на W + 1 → B получает 0x23 на x = 1; A бросает предмет у шва, B подбирает его
        //     с другой стороны; сундук, поставленный A на W + 1, B открывает на x = 1 — тот же (с вещами A).
        //     Уборка: блоки, инвентари, /earth.
        drop(a);
        planet_seam_step(&addr).await?;

        // 36. вход на планету и выход на орбиту кораблём (docs/PLANETS-V3.md E, этап 4; BotW — оператор): /space, /tp к Гее
        //     на s ≈ 330 по оси +X, /ship give + call, посадка, полёт к модели до s ≤ 300.
        //     Старый клиент (Hi 2): «Вход в атмосферу», MC189|World 100, WARP_JUMP на Y_IN над центром карты, нос вниз 20°,
        //     SHOW своего корабля в мире планеты; подъём выше Y_OUT → MC189|World 1, WARP_JUMP на s ≈ 500, нос от планеты.
        //     Клиент v3 (Hi 3): START (вход, Гея) → READY → MC189|World 100, ENV, COMMIT, столбцы, ARRIVED; подъём →
        //     START (выход) → READY → World 1, COMMIT на s ≈ 500 → ARRIVED. Уборка: выход из корабля, /ship remove, /earth.
        planet_entry_step(&addr, 2).await?;
        planet_entry_step(&addr, 3).await?;

        // 37. космос без блочных планет (docs/PLANETS-V3.md D.1/D.4, этап 5; BotW — оператор): варп к Гее по диагонали
        //     модели останавливается на s = 400 (не по шару «радиус + 400»), корабль убирается.
        //     MC189_BOT_PLAYERS=<папка players локального сервера>: страховка при входе — игрок с сохранённой позицией
        //     там, где была блочная планета (внутри модели, на её поверхности, точка возврата из мира построек), появляется
        //     на станции-хабе (пишет и стирает файл профиля — только локально).
        planet_warp_step(&addr).await?;
        if let Ok(dir) = std::env::var("MC189_BOT_PLAYERS") {
            planet_safety_step(&addr, &dir).await?;
        }
    }

    // 41. быстрый вход (docs/FAST-START.md Б1): Hi до пароля → сразу наш вид без ванильных столбцов; старый загрузчик
    //     и ванильный клиент — прежний путь, вид строится один раз с дальностью из настроек
    join_fast_step(&addr).await?;

    println!("ВСЁ ОК");
    Ok(())
}

/// Шаг 41: быстрый вход (docs/FAST-START.md Б1–Б3). Три клиента, у всех настройки (дальность 8 → 17×17 = 289 столбцов)
/// уходят до пароля, как у настоящей игры (Settings на JoinGame):
/// - новый загрузчик (BotT: MC189|Hi 3 ДО пароля) — ни одного ванильного 0x21, MC189|Win до единственного 0x08, столбцы
///   MC189|Col — все 289, по одному разу, ближние 5×5 — среди первых; чат «зашёл»;
/// - старый загрузчик (BotV: Hi после пароля) — прежний путь: ванильный вид ровно 289 столбцов (вид строится один раз —
///   уже с его дальностью), потом Win и наш вид;
/// - ванильный клиент без Hi (BotE, дальность 4) — 81 столбец 0x21, 0x08, ни одного Win.
/// Печатает мс от входа до 0x08, 25 ближних и всех столбцов — для замеров.
async fn join_fast_step(addr: &str) -> Result<()> {
    #[derive(Default, Debug)]
    struct J {
        c21: usize,
        pos: Vec<u128>,
        wins: Vec<u128>,
        world: Option<u128>,
        cols: Vec<(i32, i32)>,
        col_at: Vec<u128>,
        chat_joined: bool,
        bytes: usize,
    }
    async fn run(addr: &str, name: &str, vd: i8, hi: Option<(bool, i32)>, want_cols: usize) -> Result<J> {
        let mut b = Bot::login_raw(addr, name).await?;
        let t0 = std::time::Instant::now();
        let mut st = Stats::default();
        let h = wait_payload(&mut b, &mut st, "MC189|Hello").await?;
        if h.len() < 17 {
            bail!("MC189|Hello без вызова");
        }
        let key = bot_key(name, &bot_pass());
        let ans = if h[16] == 1 { accounts::answer(&key, &h[..16], name) } else { key };
        b.send(Buf::packet(0x15).string("ru_RU").i8(vd).i8(0).bool(true).u8(0x7F).take()).await?;
        if let Some((true, ver)) = hi {
            b.send(Buf::packet(0x17).string("MC189|Hi").i32(ver).i32(0).take()).await?;
        }
        b.send(Buf::packet(0x17).string("MC189|Auth").bytes(&ans).take()).await?;
        if let Some((false, ver)) = hi {
            b.send(Buf::packet(0x17).string("MC189|Hi").i32(ver).i32(0).take()).await?;
        }
        let mut j = J::default();
        let deadline = std::time::Duration::from_secs(20);
        while t0.elapsed() < deadline && !(j.cols.len() >= want_cols && j.chat_joined && !j.pos.is_empty()) {
            let Ok(p) = tokio::time::timeout(std::time::Duration::from_millis(200), b.recv()).await else {
                if hi.is_none() && j.c21 >= want_cols && !j.pos.is_empty() && j.chat_joined {
                    break; // ванильный: Col не будет
                }
                continue;
            };
            let p = p?;
            j.bytes += p.len();
            let ms = t0.elapsed().as_millis();
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x00 => {
                    let id = r.varint()?;
                    b.send(Buf::packet(0x00).varint(id).take()).await?;
                }
                0x21 => j.c21 += 1,
                0x08 => {
                    j.pos.push(ms);
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                }
                0x02 => {
                    if r.string(32767)?.contains(&format!("{name} зашёл")) {
                        j.chat_joined = true;
                    }
                }
                0x3F => {
                    let ch = r.string(64)?;
                    let d = r.rest();
                    match ch.as_str() {
                        "MC189|Win" => j.wins.push(ms),
                        "MC189|World" => j.world = j.world.or(Some(ms)),
                        "MC189|Col" if d.len() >= 8 => {
                            j.cols.push((i32::from_be_bytes(d[0..4].try_into()?), i32::from_be_bytes(d[4..8].try_into()?)));
                            j.col_at.push(ms);
                        }
                        _ => {}
                    }
                }
                _ => {}
            }
            if hi.is_none() && j.c21 >= want_cols && !j.pos.is_empty() && j.chat_joined {
                break;
            }
        }
        Ok(j)
    }
    let tag = "41)";
    // новый загрузчик: Hi до пароля
    let n = run(addr, "BotT", 8, Some((true, 3)), 289).await?;
    let first_pos = *n.pos.first().context("нет 0x08")?;
    let c0 = (0, 0); // тест-боты входят в точке появления Земли (0.5, 4, 0.5) — world.rs SPAWN
    let near: Vec<usize> = n.cols.iter().enumerate().filter(|(_, c)| (c.0 - c0.0).abs() <= 2 && (c.1 - c0.1).abs() <= 2).map(|(i, _)| i).collect();
    let uniq: std::collections::HashSet<_> = n.cols.iter().copied().collect();
    let near_ms = near.get(24).map(|&i| n.col_at[i]);
    println!(
        "{tag} быстрый вход (Hi до пароля): 0x21 {}, Win {:?} мс, 0x08 {:?} мс, World {:?} мс, Col {} (разных {}), ближние 5×5 — {} шт., последняя на месте {:?} в очереди, к {:?} мс; все 289 к {:?} мс; тел {} КБ",
        n.c21, n.wins, n.pos, n.world, n.cols.len(), uniq.len(), near.len(), near.last(), near_ms, n.col_at.get(288), n.bytes / 1024
    );
    if n.c21 != 0 {
        bail!("{tag} высокий клиент получил {} ванильных столбцов 0x21", n.c21);
    }
    if n.wins.len() != 1 || n.pos.len() != 1 || n.wins[0] > first_pos {
        bail!("{tag} ждали один Win до единственного 0x08: Win {:?}, 0x08 {:?}", n.wins, n.pos);
    }
    if uniq.len() != 289 || n.cols.len() != 289 {
        bail!("{tag} столбцов {} (разных {}), ждали 289 — дальность из настроек до пароля не применилась?", n.cols.len(), uniq.len());
    }
    if near.len() != 25 || near.last().is_some_and(|&i| i >= 40) {
        bail!("{tag} ближние 5×5 не первыми: {near:?}");
    }
    if !n.chat_joined {
        bail!("{tag} нет «BotT зашёл»");
    }
    // старый загрузчик: Hi после пароля — прежний путь
    let o = run(addr, "BotV", 8, Some((false, 3)), 289).await?;
    println!(
        "{tag} старый вход (Hi после пароля): 0x21 {}, Win {:?} мс, 0x08 {:?} мс, Col {}, все 289 к {:?} мс; тел {} КБ",
        o.c21, o.wins, o.pos, o.cols.len(), o.col_at.get(288), o.bytes / 1024
    );
    if o.c21 != 289 || o.wins.is_empty() || o.cols.len() < 289 || o.pos.len() < 2 {
        bail!("{tag} старый загрузчик: 0x21 {} (ждали 289 — один вид с дальностью 8), Win {:?}, Col {}, 0x08 {:?}", o.c21, o.wins, o.cols.len(), o.pos);
    }
    // ванильный клиент без Hi, дальность 4
    let v = run(addr, "BotE", 4, None, 81).await?;
    println!("{tag} ванильный (без Hi, дальность 4): 0x21 {}, 0x08 {:?} мс, Win {}", v.c21, v.pos, v.wins.len());
    if v.c21 != 81 || v.pos.is_empty() || !v.wins.is_empty() || !v.cols.is_empty() {
        bail!("{tag} ванильный клиент: 0x21 {} (ждали 81), 0x08 {:?}, Win {}, Col {}", v.c21, v.pos, v.wins.len(), v.cols.len());
    }
    println!("{tag} быстрый вход: новый, старый и ванильный клиенты — ок");
    Ok(())
}


/// Вход с повтором: прежнее соединение с тем же ником сервер мог ещё не убрать.
async fn login_retry(addr: &str, name: &str) -> Result<Bot> {
    let mut last = None;
    for _ in 0..20 {
        match Bot::login(addr, name).await {
            Ok(b) => return Ok(b),
            Err(e) => {
                last = Some(e);
                tokio::time::sleep(Duration::from_millis(500)).await;
            }
        }
    }
    Err(last.unwrap())
}

/// Шаг 35: два бота у шва мира планеты (B.4).
async fn planet_seam_step(addr: &str) -> Result<()> {
    use std::collections::HashMap;
    use std::hash::{Hash, Hasher};
    fn hash(d: &[u8]) -> u64 {
        let mut h = std::collections::hash_map::DefaultHasher::new();
        d.hash(&mut h);
        h.finish()
    }
    /// Что бот увидел за время чтения.
    #[derive(Default)]
    struct Seen {
        /// столбцы 0x21: (cx, cz) → хэш тела после номера
        cols: HashMap<(i32, i32), u64>,
        /// игроки: последний X (0x0C/0x18)
        player_x: Vec<f64>,
        /// блоки 0x23
        blocks: Vec<((i32, i32, i32), i32)>,
        /// предметы 0x0E (eid, x) и подборы 0x0D (кого подобрали)
        drops: Vec<(i32, f64)>,
        /// перестановки сущностей 0x18 (eid, x)
        moved: Vec<(i32, f64)>,
        collected: Vec<i32>,
        chats: Vec<String>,
        /// окно 0x30 (id окна, ячейки) и последний телепорт 0x08
        window: Option<(u8, Vec<Option<(i16, u8)>>)>,
        tp: Option<(f64, f64, f64)>,
    }
    /// Читает пакеты до ms или пока done не скажет «хватит»; 0x08 подтверждает сразу (как клиент).
    async fn pump(b: &mut Bot, s: &mut Seen, ms: u64, done: impl Fn(&Seen) -> bool) -> Result<bool> {
        let t0 = tokio::time::Instant::now();
        while t0.elapsed() < Duration::from_millis(ms) {
            if done(s) {
                return Ok(true);
            }
            let left = Duration::from_millis(ms).saturating_sub(t0.elapsed()).min(Duration::from_millis(300));
            let Ok(p) = tokio::time::timeout(left, b.recv()).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x08 => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    s.tp = Some((x, y, z));
                    b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                }
                0x21 => {
                    let (cx, cz) = (r.i32()?, r.i32()?);
                    let rest = r.rest();
                    // выгрузка (маска 0) — не столбец
                    if rest.len() >= 3 && u16::from_be_bytes([rest[1], rest[2]]) != 0 {
                        s.cols.insert((cx, cz), hash(rest));
                    }
                }
                0x0C => {
                    let _eid = r.varint()?;
                    let _uuid = (r.i64()?, r.i64()?);
                    s.player_x.push(r.i32()? as f64 / 32.0);
                }
                0x18 => {
                    let eid = r.varint()?;
                    let x = r.i32()? as f64 / 32.0;
                    s.player_x.push(x);
                    s.moved.push((eid, x));
                }
                0x23 => {
                    let at = r.position()?;
                    s.blocks.push((at, r.varint()?));
                }
                0x0E => {
                    let eid = r.varint()?;
                    if r.i8()? == 2 {
                        s.drops.push((eid, r.i32()? as f64 / 32.0));
                    }
                }
                0x0D => s.collected.push(r.varint()?),
                0x02 => s.chats.push(r.string(32767)?),
                0x30 => {
                    let w = r.u8()?;
                    let n = r.i16()?;
                    let v = (0..n).map(|_| Ok(r.slot()?.map(|i| (i.0, i.1)))).collect::<Result<Vec<_>>>()?;
                    s.window = Some((w, v));
                }
                _ => {}
            }
        }
        Ok(done(s))
    }
    async fn cmd(b: &mut Bot, s: &mut Seen, text: &str) -> Result<(f64, f64, f64)> {
        s.tp = None;
        b.send(Buf::packet(0x01).string(text).take()).await?;
        if !pump(b, s, 15000, |s| s.tp.is_some()).await? {
            bail!("35) {text}: нет телепорта");
        }
        Ok(s.tp.unwrap())
    }
    fn item(id: i16, n: u8) -> Vec<u8> {
        let mut s = Buf::default();
        s.i16(id).u8(n).i16(0).u8(0);
        s.0
    }
    tokio::time::sleep(Duration::from_millis(300)).await;
    let mut a = login_retry(addr, "BotA").await?;
    let mut b = login_retry(addr, "BotB").await?;
    let (mut sa, mut sb) = (Seen::default(), Seen::default());
    pump(&mut a, &mut sa, 10000, |s| s.tp.is_some()).await?;
    pump(&mut b, &mut sb, 10000, |s| s.tp.is_some()).await?;
    // координаты в клиенте: окно по высоте у обоих одно (одна высота) — wy = мировой Y − клиентский
    const Y: f64 = 480.0;
    let (mut wa, mut wb) = (0i32, 0i32);
    let (mut w, mut zc) = (0i32, 0f64);
    let res: Result<()> = async {
        for (bot, s) in [(&mut a, &mut sa), (&mut b, &mut sb)] {
            bot.send(Buf::packet(0x01).string("/gm 1").take()).await?;
            for i in 9..45i16 {
                bot.send(Buf::packet(0x10).i16(i).i16(-1).take()).await?;
            }
            pump(bot, s, 300, |_| false).await?;
        }
        // размер Геи — из /planet list
        a.send(Buf::packet(0x01).string("/planet list").take()).await?;
        pump(&mut a, &mut sa, 5000, |s| s.chats.iter().any(|c| c.contains("Гея") && c.contains("размер"))).await?;
        let line = sa.chats.iter().find(|c| c.contains("Гея") && c.contains("размер")).context("35) /planet list: нет строки Геи")?.clone();
        w = line.split("размер ").nth(1).context("нет размера")?.split(|c: char| !c.is_ascii_digit()).next().unwrap_or("").parse()?;
        if w < 2560 || w % 512 != 0 {
            bail!("35) размер Геи {w}");
        }
        let n = w / 16;
        let land = cmd(&mut a, &mut sa, "/planet tp Гея").await?;
        cmd(&mut b, &mut sb, "/planet tp Гея").await?;
        zc = land.2.floor() + 0.5;
        // A — у шва с «восточной» стороны (x = W − 1.5), B — с «западной» (x = 2.5)
        let xa = w as f64 - 1.5;
        let ta = cmd(&mut a, &mut sa, &format!("/tp {xa} {Y} {zc}")).await?;
        wa = (Y - ta.1).round() as i32;
        sa.cols.clear();
        pump(&mut a, &mut sa, 15000, |s| s.cols.len() >= 289).await?;
        sb.player_x.clear();
        let tb = cmd(&mut b, &mut sb, &format!("/tp 2.5 {Y} {zc}")).await?;
        wb = (Y - tb.1).round() as i32;
        if wa != wb {
            bail!("35) окна по высоте разные: A {wa}, B {wb}");
        }
        sb.cols.clear();
        pump(&mut b, &mut sb, 15000, |s| s.cols.len() >= 289).await?;
        // видят друг друга в 4 блоках: B видит A на −1.5, A видит B на W + 2.5
        let near = |v: &[f64], want: f64| v.iter().any(|x| (x - want).abs() < 0.1);
        pump(&mut a, &mut sa, 3000, |s| s.player_x.iter().any(|x| (x - (w as f64 + 2.5)).abs() < 0.1)).await?;
        pump(&mut b, &mut sb, 1000, |_| false).await?;
        if !near(&sb.player_x, -1.5) {
            bail!("35) B не видит A на x = −1.5 (пришло {:?})", sb.player_x);
        }
        if !near(&sa.player_x, w as f64 + 2.5) {
            bail!("35) A не видит B на x = W + 2.5 = {} (пришло {:?})", w as f64 + 2.5, sa.player_x);
        }
        println!("35) шов W = {w}: A на {xa} видит B на {}, B на 2.5 видит A на −1.5 — 4 блока", w as f64 + 2.5);
        // столбцы за швом: A (cx ≥ W/16) = B (cx − W/16)
        let cmp = |sa: &Seen, sb: &Seen| -> Result<usize> {
            let mut same = 0;
            for (&(cx, cz), h) in sa.cols.iter().filter(|((cx, _), _)| *cx >= n) {
                match sb.cols.get(&(cx - n, cz)) {
                    Some(g) if g == h => same += 1,
                    Some(_) => bail!("35) столбец A ({cx}, {cz}) не равен столбцу B ({}, {cz})", cx - n),
                    None => {}
                }
            }
            Ok(same)
        };
        let same = cmp(&sa, &sb)?;
        if same < 100 {
            bail!("35) столбцов A за швом, совпавших с B: {same} (A {}, B {})", sa.cols.len(), sb.cols.len());
        }
        // A идёт через шов: x = W + 3.5 (столбец W/16) — новые столбцы cx = W/16 + дальность
        sa.cols.clear();
        sb.player_x.clear();
        a.send(Buf::packet(0x04).f64(w as f64 + 3.5).f64(Y - wa as f64).f64(zc).bool(true).take()).await?;
        pump(&mut a, &mut sa, 5000, |s| s.cols.len() >= 17).await?;
        let fresh = cmp(&sa, &sb)?;
        if fresh < 17 || sa.cols.keys().any(|(cx, _)| *cx < n) {
            bail!("35) после шва A получил столбцы {:?}, совпавших с B {fresh}", sa.cols.keys().collect::<Vec<_>>());
        }
        pump(&mut b, &mut sb, 2000, |s| s.player_x.iter().any(|x| (x - 3.5).abs() < 0.1)).await?;
        if !near(&sb.player_x, 3.5) {
            bail!("35) A перешёл шов, а B не видит его на x = 3.5 ({:?})", sb.player_x);
        }
        println!("35) столбцы за швом совпали побайтно: {same} до перехода, {fresh} новых после; B видит A на 3.5");
        // блок: A ставит камень на W + 1 и ломает — B получает 0x23 на x = 1
        let (bx, by, bz) = (w + 1, Y as i32 + 1, zc.floor() as i32 + 2);
        sb.blocks.clear();
        a.send(Buf::packet(0x08).position(bx, by - 1 - wa, bz).u8(1).bytes(&item(1, 1)).u8(8).u8(16).u8(8).take()).await?;
        let want = (1, by - wb, bz);
        pump(&mut b, &mut sb, 3000, |s| s.blocks.iter().any(|(p, st)| *p == want && st >> 4 == 1)).await?;
        if !sb.blocks.iter().any(|(p, st)| *p == want && st >> 4 == 1) {
            bail!("35) A поставил камень на W + 1, B не получил 0x23 на {want:?} ({:?})", sb.blocks);
        }
        a.send(Buf::packet(0x07).i8(0).position(bx, by - wa, bz).i8(1).take()).await?;
        pump(&mut b, &mut sb, 3000, |s| s.blocks.iter().any(|(p, st)| *p == want && *st == 0)).await?;
        if !sb.blocks.iter().any(|(p, st)| *p == want && *st == 0) {
            bail!("35) A сломал блок на W + 1, B не получил воздух на {want:?} ({:?})", sb.blocks);
        }
        println!("35) A поставил и сломал блок на x = {bx} → B получил 0x23 на x = 1");
        // бросок через шов: A на W − 0.5 бросает булыжник, B на 0.5 видит его на −0.5 и подбирает
        a.send(Buf::packet(0x04).f64(w as f64 - 0.5).f64(Y - wa as f64).f64(zc).bool(true).take()).await?;
        b.send(Buf::packet(0x04).f64(0.5).f64(Y - wb as f64).f64(zc).bool(true).take()).await?;
        a.send(Buf::packet(0x10).i16(36).bytes(&item(4, 1)).take()).await?;
        a.send(Buf::packet(0x09).i16(0).take()).await?;
        pump(&mut a, &mut sa, 300, |_| false).await?;
        sb.drops.clear();
        a.send(Buf::packet(0x07).i8(4).position(0, 0, 0).i8(0).take()).await?;
        pump(&mut b, &mut sb, 3000, |s| !s.drops.is_empty()).await?;
        let Some(&(de, dx)) = sb.drops.first() else { bail!("35) B не увидел брошенный A предмет") };
        if (dx + 0.5).abs() > 0.1 {
            bail!("35) предмет у B на x = {dx}, ждали −0.5 (образ рядом с B)");
        }
        // B облетает мир (x = W + 10.5, предмет в 11 блоках) — сервер сам переставляет предмет в новый ближайший
        // образ W − 0.5, а по возвращении на 0.5 — обратно в −0.5 (ревью: иначе клиент рисует его за W)
        for (bx, want) in [(w as f64 + 10.5, w as f64 - 0.5), (0.5, -0.5)] {
            sb.moved.clear();
            b.send(Buf::packet(0x04).f64(bx).f64(Y - wb as f64).f64(zc).bool(true).take()).await?;
            pump(&mut b, &mut sb, 5000, |s| s.moved.iter().any(|(e, x)| *e == de && (x - want).abs() < 0.1)).await?;
            if !sb.moved.iter().any(|(e, x)| *e == de && (x - want).abs() < 0.1) {
                bail!("35) B ушёл на x = {bx}, предмет {de} не переставлен в образ {want} ({:?})", sb.moved);
            }
            if sb.collected.contains(&de) {
                bail!("35) предмет {de} подобран издалека (B на x = {bx})");
            }
        }
        println!("35) B облетел мир до W + 10.5 и вернулся — предмет переставлен в образ W − 0.5 и обратно в −0.5");
        tokio::time::sleep(Duration::from_millis(600)).await;
        b.send(Buf::packet(0x04).f64(0.5).f64(Y - wb as f64).f64(zc).bool(true).take()).await?;
        pump(&mut b, &mut sb, 3000, |s| s.collected.contains(&de)).await?;
        if !sb.collected.contains(&de) {
            bail!("35) B не подобрал предмет {de} через шов");
        }
        println!("35) A бросил предмет на x = W − 0.5, B увидел его на −0.5 и подобрал");
        // сундук: A ставит на W + 1 и кладёт булыжник ×5, B открывает на x = 1 — тот же сундук
        let c = (w + 1, Y as i32 + 1, zc.floor() as i32 - 2);
        a.send(Buf::packet(0x10).i16(36).bytes(&item(4, 5)).take()).await?;
        a.send(Buf::packet(0x08).position(c.0, c.1 - 1 - wa, c.2).u8(1).bytes(&item(54, 1)).u8(8).u8(16).u8(8).take()).await?;
        pump(&mut a, &mut sa, 500, |_| false).await?;
        for (bot, s) in [(&mut a, &mut sa), (&mut b, &mut sb)] {
            bot.send(Buf::packet(0x01).string("/gm 0").take()).await?;
            pump(bot, s, 400, |_| false).await?;
        }
        sa.window = None;
        a.send(Buf::packet(0x08).position(c.0, c.1 - wa, c.2).u8(1).i16(-1).u8(8).u8(8).u8(8).take()).await?;
        pump(&mut a, &mut sa, 3000, |s| s.window.as_ref().is_some_and(|w| w.0 == 5)).await?;
        if !sa.window.as_ref().is_some_and(|w| w.0 == 5 && w.1.len() == 63 && w.1[54] == Some((4, 5))) {
            bail!("35) A: сундук на W + 1 не открылся или нет булыжника в хотбаре");
        }
        for slot in [54i16, 0] {
            sa.window = None;
            a.send(Buf::packet(0x0E).u8(5).i16(slot).u8(0).i16(1).u8(0).i16(-1).take()).await?;
            pump(&mut a, &mut sa, 3000, |s| s.window.as_ref().is_some_and(|w| w.0 == 5)).await?;
        }
        if !sa.window.as_ref().is_some_and(|w| w.1[0] == Some((4, 5))) {
            bail!("35) A не положил булыжник в сундук: {:?}", sa.window.as_ref().map(|w| (w.0, w.1.first().cloned(), w.1.get(54).cloned())));
        }
        a.send(Buf::packet(0x0D).u8(5).take()).await?;
        sb.window = None;
        b.send(Buf::packet(0x08).position(1, c.1 - wb, c.2).u8(1).i16(-1).u8(8).u8(8).u8(8).take()).await?;
        pump(&mut b, &mut sb, 3000, |s| s.window.as_ref().is_some_and(|w| w.0 == 5)).await?;
        if !sb.window.as_ref().is_some_and(|w| w.0 == 5 && w.1.first() == Some(&Some((4, 5)))) {
            bail!("35) B открыл сундук на x = 1 — не тот же (ячейка 0 {:?})", sb.window.as_ref().map(|w| w.1.first().cloned()));
        }
        // забрать (shift-клик) — сундук пуст, вещей не прибавилось
        sb.window = None;
        b.send(Buf::packet(0x0E).u8(5).i16(0).u8(0).i16(1).u8(1).i16(-1).take()).await?;
        pump(&mut b, &mut sb, 3000, |s| s.window.as_ref().is_some_and(|w| w.0 == 5)).await?;
        if !sb.window.as_ref().is_some_and(|w| w.1[0].is_none() && w.1.iter().filter(|s| s.is_some()).count() >= 1) {
            bail!("35) B: shift-клик из сундука не сработал");
        }
        b.send(Buf::packet(0x0D).u8(5).take()).await?;
        println!("35) сундук A на x = {} открыт B на x = 1 — тот же (булыжник ×5), забран", c.0);
        // уборка блока сундука (пустой — ничего не выпадет)
        a.send(Buf::packet(0x01).string("/gm 1").take()).await?;
        pump(&mut a, &mut sa, 400, |_| false).await?;
        sb.blocks.clear();
        a.send(Buf::packet(0x07).i8(0).position(c.0, c.1 - wa, c.2).i8(1).take()).await?;
        let cw = (1, c.1 - wb, c.2);
        pump(&mut b, &mut sb, 3000, |s| s.blocks.iter().any(|(p, st)| *p == cw && *st == 0)).await?;
        if !sb.blocks.iter().any(|(p, st)| *p == cw && *st == 0) {
            bail!("35) сундук на W + 1 не убран (B не получил воздух на {cw:?})");
        }
        Ok(())
    }
    .await;
    // уборка: блоки (если шаг упал раньше), инвентари, назад на землю
    if w > 0 {
        let _ = a.send(Buf::packet(0x01).string("/gm 1").take()).await;
        let _ = pump(&mut a, &mut sa, 300, |_| false).await;
        for (x, dz) in [(w + 1, 2), (w + 1, -2)] {
            let _ = a.send(Buf::packet(0x07).i8(0).position(x, Y as i32 + 1 - wa, zc.floor() as i32 + dz).i8(1).take()).await;
        }
    }
    for (bot, s) in [(&mut a, &mut sa), (&mut b, &mut sb)] {
        let _ = bot.send(Buf::packet(0x01).string("/gm 1").take()).await;
        let _ = pump(bot, s, 300, |_| false).await;
        for i in 9..45i16 {
            let _ = bot.send(Buf::packet(0x10).i16(i).i16(-1).take()).await;
        }
        let _ = bot.send(Buf::packet(0x01).string("/earth").take()).await;
        let _ = pump(bot, s, 1500, |_| false).await;
    }
    println!("35) уборка сделана");
    res
}

/// Миры планет: вход командой, блок под ногами, замыкание столбцов (шаг 35а).
async fn planet_world_step(addr: &str) -> Result<()> {
    tokio::time::sleep(Duration::from_millis(300)).await;
    let mut t = Bot::login(addr, "BotT").await?;
    let mut st = Stats::default();
    let pl = t.wait_for(0x08, &mut st).await?;
    let mut r = Reader::new(&pl);
    let (x0, y0, z0) = (r.f64()?, r.f64()?, r.f64()?);
    t.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0).f32(0.0).f32(0.0).bool(true).take()).await?;
    t.send(Buf::packet(0x17).string("MC189|Hi").i32(2).i32(0).take()).await?;
    wait_payload(&mut t, &mut st, "MC189|Win").await?;
    let res: Result<()> = async {
        // список миров: размер Геи
        t.send(Buf::packet(0x01).string("/planet list").take()).await?;
        let mut w_geya = 0i32;
        let mut seen = 0;
        while seen < 9 {
            let c = t.wait_for(0x02, &mut st).await?;
            let text = String::from_utf8_lossy(&c).to_string();
            if text.contains("Нет прав") {
                bail!("35а) /planet list: {text}");
            }
            if text.contains("размер") {
                seen += 1;
                if text.contains("Гея") {
                    let a = text.split("размер ").nth(1).context("нет размера")?;
                    w_geya = a.split(|c: char| !c.is_ascii_digit()).next().unwrap_or("").parse()?;
                }
            }
        }
        if w_geya < 2560 || w_geya % 512 != 0 {
            bail!("35а) размер Геи {w_geya}");
        }
        println!("35а) /planet list: 9 миров, W Геи = {w_geya}");
        // вход на Гею
        t.send(Buf::packet(0x01).string("/planet tp Гея").take()).await?;
        let (mut world, mut wy, mut pos) = (None::<i32>, None::<i32>, None::<(f64, f64, f64)>);
        let mut rel = (0.0, 0.0, 0.0);
        let mut cols: std::collections::HashMap<(i32, i32), Vec<(i32, Vec<u8>)>> = std::collections::HashMap::new();
        let deadline = std::time::Instant::now() + Duration::from_secs(30);
        let under = loop {
            if std::time::Instant::now() > deadline {
                bail!("35а) после /planet tp Гея нет столбца под ногами (мир {world:?}, позиция {pos:?}, столбцов {})", cols.len());
            }
            let p = t.recv().await?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x08 if wy.is_some() => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    rel = (x, y, z);
                    pos = Some((x, y + wy.unwrap() as f64, z));
                    t.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                }
                0x3F => {
                    let ch = r.string(64)?;
                    let d = r.rest();
                    if ch == "MC189|World" {
                        world = Some(i32::from_be_bytes(d[0..4].try_into()?));
                    } else if ch == "MC189|Win" && world.is_some() {
                        wy = Some(i32::from_be_bytes(d[0..4].try_into()?));
                        cols.clear();
                    } else if (ch == "MC189|Col" || ch == "MC189|Sec") && wy.is_some() {
                        let (cx, cz) = (i32::from_be_bytes(d[0..4].try_into()?), i32::from_be_bytes(d[4..8].try_into()?));
                        let w = wy.unwrap();
                        let mut at = 9;
                        let e = cols.entry((cx, cz)).or_default();
                        for _ in 0..d[8] {
                            e.push((d[at] as i32 + (w >> 4), d[at + 1..at + 8193].to_vec()));
                            at += 8193;
                        }
                    }
                }
                _ => {}
            }
            if let Some((x, y, z)) = pos {
                let (bx, by, bz) = (x.floor() as i32, y.floor() as i32 - 1, z.floor() as i32);
                if let Some(secs) = cols.get(&(bx >> 4, bz >> 4)) {
                    if let Some((_, data)) = secs.iter().rev().find(|(cy, _)| *cy == by >> 4) {
                        let i = ((((by & 15) << 8) | ((bz & 15) << 4) | (bx & 15)) * 2) as usize;
                        break (u16::from_le_bytes([data[i], data[i + 1]]), (bx, by, bz));
                    }
                }
            }
        };
        if world != Some(100) {
            bail!("35а) MC189|World на Гее {world:?}, ждали 100");
        }
        let (state, at) = under;
        if state >> 4 != 2 && state >> 4 != 3 {
            bail!("35а) под ногами на Гее не трава/земля: {}:{} в {at:?}", state >> 4, state & 15);
        }
        println!("35а) /planet tp Гея → мир 100, блок под ногами {}:{} в {at:?}", state >> 4, state & 15);
        // замыкание: уходим на x + W — столбцы за швом совпадают с исходными побайтно
        let w = wy.unwrap();
        let (bx, bz) = (at.0, at.2);
        let base: std::collections::HashMap<i32, Vec<u8>> = cols.get(&(bx >> 4, bz >> 4)).context("нет исходного столбца")?.iter().cloned().collect();
        if base.len() < 3 {
            bail!("35а) в исходном столбце секций {}", base.len());
        }
        t.send(Buf::packet(0x06).f64(rel.0 + w_geya as f64).f64(rel.1).f64(rel.2).f32(0.0).f32(0.0).bool(true).take()).await?;
        let want = ((bx >> 4) + w_geya / 16, bz >> 4);
        let deadline = std::time::Instant::now() + Duration::from_secs(20);
        let mut other: std::collections::HashMap<i32, Vec<u8>> = std::collections::HashMap::new();
        while other.len() < base.len() && std::time::Instant::now() < deadline {
            let Ok(p) = tokio::time::timeout(Duration::from_millis(500), t.recv()).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            if r.varint()? != 0x3F {
                continue;
            }
            let ch = r.string(64)?;
            let d = r.rest();
            if (ch == "MC189|Col" || ch == "MC189|Sec") && (i32::from_be_bytes(d[0..4].try_into()?), i32::from_be_bytes(d[4..8].try_into()?)) == want {
                let mut at = 9;
                for _ in 0..d[8] {
                    other.insert(d[at] as i32 + (w >> 4), d[at + 1..at + 8193].to_vec());
                    at += 8193;
                }
            }
        }
        let mut same = 0;
        for (cy, data) in &other {
            if let Some(b) = base.get(cy) {
                if b != data {
                    bail!("35а) столбец {want:?} секция {cy} не совпала с исходной (шов W = {w_geya})");
                }
                same += 1;
            }
        }
        if same < 3 {
            bail!("35а) за швом пришло совпавших секций {same} из {}", base.len());
        }
        println!("35а) столбец cx+{} совпал с исходным побайтно ({same} секций)", w_geya / 16);
        // другая планета: номер мира 100 + ранг
        t.send(Buf::packet(0x01).string("/planet tp Нексус").take()).await?;
        let d = wait_payload(&mut t, &mut st, "MC189|World").await?;
        let wd = i32::from_be_bytes(d[0..4].try_into()?);
        if wd != 108 {
            bail!("35а) Нексус: MC189|World {wd}, ждали 108");
        }
        println!("35а) /planet tp Нексус → мир 108");
        Ok(())
    }
    .await;
    // уборка: назад на землю
    let _ = t.send(Buf::packet(0x01).string("/earth").take()).await;
    let _ = tokio::time::timeout(Duration::from_secs(3), wait_payload(&mut t, &mut st, "MC189|World")).await;
    res
}

/// Шаг 36: вход на Гею кораблём и выход на орбиту; ver — версия MC189|Hi (2 — старый клиент, 3 — клиент планет v3).
async fn planet_entry_step(addr: &str, ver: i32) -> Result<()> {
    /// Что пришло, по порядку.
    #[derive(Debug, Clone)]
    enum Ev {
        World(i32),
        /// MC189|Ship: операция и данные после неё
        Ship(u8, Vec<u8>),
        /// MC189|Planet: операция и данные после неё
        Planet(u8, Vec<u8>),
        /// столбец высокого клиента
        Col,
        Chat(String),
        Tp,
    }
    struct S {
        ev: Vec<Ev>,
        wy: i32,
    }
    /// Читает до ms или пока done; 0x08 подтверждает сразу (как клиент).
    async fn pump(b: &mut Bot, s: &mut S, ms: u64, done: impl Fn(&S) -> bool) -> Result<bool> {
        let t0 = tokio::time::Instant::now();
        while t0.elapsed() < Duration::from_millis(ms) {
            if done(s) {
                return Ok(true);
            }
            let left = Duration::from_millis(ms).saturating_sub(t0.elapsed()).min(Duration::from_millis(200));
            let Ok(p) = tokio::time::timeout(left, b.recv()).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x08 => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                    s.ev.push(Ev::Tp);
                }
                0x02 => s.ev.push(Ev::Chat(r.string(32767)?)),
                0x3F => {
                    let ch = r.string(64)?;
                    let d = r.rest();
                    match ch.as_str() {
                        "MC189|World" if d.len() >= 4 => s.ev.push(Ev::World(i32::from_be_bytes(d[0..4].try_into()?))),
                        "MC189|Win" if d.len() >= 4 => s.wy = i32::from_be_bytes(d[0..4].try_into()?),
                        "MC189|Ship" if !d.is_empty() => s.ev.push(Ev::Ship(d[0], d[1..].to_vec())),
                        "MC189|Planet" if !d.is_empty() => s.ev.push(Ev::Planet(d[0], d[1..].to_vec())),
                        "MC189|Col" => s.ev.push(Ev::Col),
                        _ => {}
                    }
                }
                _ => {}
            }
        }
        Ok(done(s))
    }
    fn pose_q(d: &[u8]) -> Result<([f64; 3], [f32; 4])> {
        let mut r = Reader::new(d);
        Ok(([r.f64()?, r.f64()?, r.f64()?], [r.f32()?, r.f32()?, r.f32()?, r.f32()?]))
    }
    fn nose(q: [f32; 4]) -> [f64; 3] {
        let (x, y, z, w) = (q[0] as f64, q[1] as f64, q[2] as f64, q[3] as f64);
        [2.0 * (x * z + w * y), 2.0 * (y * z - w * x), 1.0 - 2.0 * (x * x + y * y)]
    }
    fn pose_pkt(p: [f64; 3], q: [f32; 4]) -> Vec<u8> {
        Buf::packet(0x17).string("MC189|ShipC").u8(1).f64(p[0]).f64(p[1]).f64(p[2]).f32(q[0]).f32(q[1]).f32(q[2]).f32(q[3]).take()
    }
    let tag = format!("36{})", if ver >= 3 { "б" } else { "а" });
    tokio::time::sleep(Duration::from_millis(300)).await;
    let mut b = login_retry(addr, "BotW").await?;
    let mut s = S { ev: Vec::new(), wy: 0 };
    pump(&mut b, &mut s, 15000, |s| s.ev.iter().any(|e| matches!(e, Ev::Tp))).await?;
    b.send(Buf::packet(0x17).string("MC189|Hi").i32(ver).i32(0).take()).await?;
    let sid: std::cell::Cell<Option<i32>> = std::cell::Cell::new(None);
    let res: Result<()> = async {
        // W Геи — из /planet list
        b.send(Buf::packet(0x01).string("/planet list").take()).await?;
        pump(&mut b, &mut s, 10000, |s| s.ev.iter().any(|e| matches!(e, Ev::Chat(c) if c.contains("Гея") && c.contains("размер")))).await?;
        let line = s.ev.iter().find_map(|e| match e { Ev::Chat(c) if c.contains("Гея") && c.contains("размер") => Some(c.clone()), _ => None }).context("нет строки Геи")?;
        let w: f64 = line.split("размер ").nth(1).context("нет размера")?.split(|c: char| !c.is_ascii_digit()).next().unwrap_or("").parse()?;
        // космос: метка planet0 — центр и радиус Геи
        s.ev.clear();
        b.send(Buf::packet(0x01).string("/space").take()).await?;
        let got = |s: &S| s.ev.iter().any(|e| matches!(e, Ev::Ship(11, d) if d.len() > 2));
        if !pump(&mut b, &mut s, 15000, got).await? {
            bail!("{tag} /space: нет MARKS");
        }
        let md = s.ev.iter().rev().find_map(|e| match e { Ev::Ship(11, d) => Some(d.clone()), _ => None }).unwrap();
        // карты планет (MAP, op 5): клиенту v3 при входе в космос — малые 64² всех девяти, старому — ничего
        /// (ранг, n) карт среди событий; данные распакованы и проверены по длине.
        fn maps(s: &S) -> Result<Vec<(u8, usize)>> {
            let mut v = Vec::new();
            for e in &s.ev {
                if let Ev::Planet(5, d) = e {
                    if d.len() < 4 {
                        bail!("MAP короче заголовка");
                    }
                    let n = u16::from_be_bytes([d[1], d[2]]) as usize;
                    let mut raw = Vec::new();
                    std::io::Read::read_to_end(&mut flate2::read::ZlibDecoder::new(&d[3..]), &mut raw)?;
                    if raw.len() != n * n * 4 {
                        bail!("MAP ранга {}: {} байт вместо {}", d[0], raw.len(), n * n * 4);
                    }
                    v.push((d[0], n));
                }
            }
            Ok(v)
        }
        if ver >= 3 {
            pump(&mut b, &mut s, 15000, |s| s.ev.iter().filter(|e| matches!(e, Ev::Planet(5, _))).count() >= 9).await?;
            let mut m = maps(&s)?;
            m.sort();
            if m != (0..9u8).map(|r| (r, 64usize)).collect::<Vec<_>>() {
                bail!("{tag} /space: карты планет {m:?} — ждали 64² всех девяти");
            }
            println!("{tag} MAP: малые карты 64² всех девяти планет");
        } else {
            pump(&mut b, &mut s, 800, |_| false).await?;
            if s.ev.iter().any(|e| matches!(e, Ev::Planet(..))) {
                bail!("{tag} старому клиенту в космосе пришёл MC189|Planet");
            }
        }
        let (c, r) = {
            let mut rd = Reader::new(&md);
            let n = rd.u16()?;
            let mut found = None;
            for _ in 0..n {
                let id = rd.string(64)?;
                let _name = rd.string(256)?;
                let pos = [rd.f64()?, rd.f64()?, rd.f64()?];
                let (rad, _rgb, _kind) = (rd.f32()?, rd.i32()?, rd.u8()?);
                let _info = rd.string(4096)?;
                if id == "planet0" {
                    found = Some((pos, rad as f64));
                }
            }
            found.context("в MARKS нет planet0")?
        };
        let sdist = |p: [f64; 3]| -> f64 {
            let d = [(p[0] - c[0]).abs(), (p[1] - c[1]).abs(), (p[2] - c[2]).abs()];
            (d[0].powi(6) + d[1].powi(6) + d[2].powi(6)).powf(1.0 / 6.0) - r
        };
        // к Гее по оси +X на s ≈ 330, корабль перед собой (+Z)
        let at = [c[0] + r + 330.0, c[1], c[2]];
        s.ev.clear();
        b.send(Buf::packet(0x01).string(&format!("/tp {} {} {}", at[0], at[1], at[2])).take()).await?;
        pump(&mut b, &mut s, 15000, |s| s.ev.iter().any(|e| matches!(e, Ev::Tp))).await?;
        // ближе 5000 к модели — большая карта 256² Геи (одна, остальным планетам — нет)
        if ver >= 3 {
            let big = |s: &S| maps(s).map_or(false, |m| m.contains(&(0, 256)));
            if !pump(&mut b, &mut s, 5000, big).await? {
                bail!("{tag} у Геи (s ≈ 330) нет MAP 256²: {:?}", maps(&s)?);
            }
            let m = maps(&s)?;
            if m.iter().any(|&(r, n)| r != 0 || n != 256) {
                bail!("{tag} у Геи лишние карты: {m:?}");
            }
            println!("{tag} MAP: у Геи — большая карта 256²");
        }
        b.send(Buf::packet(0x01).string("/ship give BotW").take()).await?;
        pump(&mut b, &mut s, 10000, |s| s.ev.iter().any(|e| matches!(e, Ev::Chat(c) if c.contains("выдан корабль")))).await?;
        let t = s.ev.iter().find_map(|e| match e { Ev::Chat(c) if c.contains("выдан корабль") => Some(c.clone()), _ => None }).context("нет ответа /ship give")?;
        let id: i32 = t.split("id ").nth(1).context("ответ /ship give без id")?.chars().take_while(|c| c.is_ascii_digit()).collect::<String>().parse()?;
        sid.set(Some(id));
        s.ev.clear();
        b.send(Buf::packet(0x01).string(&format!("/ship call {id}")).take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        b.send(Buf::packet(0x17).string("MC189|ShipC").u8(2).i32(id).take()).await?;
        if !pump(&mut b, &mut s, 10000, |s| s.ev.iter().any(|e| matches!(e, Ev::Ship(3, _)))).await? {
            bail!("{tag} нет START корабля {id}");
        }
        let st = s.ev.iter().find_map(|e| match e { Ev::Ship(3, d) => Some(d.clone()), _ => None }).unwrap();
        let (mut p, q) = pose_q(&st[4..])?;
        println!("{tag} корабль {id} у Геи: s = {:.0} (центр {:.0} {:.0} {:.0}, r {r}), W = {w}", sdist(p), c[0], c[1], c[2]);
        // полёт к модели: −X по 3 блока
        s.ev.clear();
        let entered = |s: &S| s.ev.iter().any(|e| matches!(e, Ev::World(100) | Ev::Planet(1, _)));
        let mut n = 0;
        while !entered(&s) {
            if n > 60 {
                bail!("{tag} долетели до s = {:.0}, а входа нет", sdist(p));
            }
            n += 1;
            p[0] -= 3.0;
            b.send(pose_pkt(p, q)).await?;
            pump(&mut b, &mut s, 60, |s| s.ev.iter().any(|e| matches!(e, Ev::World(100) | Ev::Planet(1, _)))).await?;
        }
        println!("{tag} вход сработал на s = {:.0}", sdist(p));
        // ---- вход ----
        let (jp, jq, env) = if ver >= 3 {
            let st = s.ev.iter().find_map(|e| match e { Ev::Planet(1, d) => Some(d.clone()), _ => None }).context("v3: нет START")?;
            if st[0] != 0 || st[1] != 0 {
                bail!("{tag} START: направление {}, ранг {} — ждали вход на Гею", st[0], st[1]);
            }
            if s.ev.iter().any(|e| matches!(e, Ev::World(_))) {
                bail!("{tag} мир сменился до READY");
            }
            let secs = f32::from_be_bytes(st[2..6].try_into()?);
            tokio::time::sleep(Duration::from_millis(1100)).await;
            s.ev.clear();
            b.send(Buf::packet(0x17).string("MC189|PlanetC").u8(1).take()).await?;
            if !pump(&mut b, &mut s, 15000, |s| s.ev.iter().any(|e| matches!(e, Ev::Planet(3, _)))).await? {
                bail!("{tag} после READY нет ARRIVED ({:?})", s.ev.iter().filter(|e| !matches!(e, Ev::Col)).collect::<Vec<_>>());
            }
            let idx = |f: &dyn Fn(&Ev) -> bool| s.ev.iter().position(|e| f(e));
            let (iw, ie, ic, ia) = (
                idx(&|e| matches!(e, Ev::World(100))).context("нет MC189|World 100")?,
                idx(&|e| matches!(e, Ev::Planet(0, _))).context("нет ENV")?,
                idx(&|e| matches!(e, Ev::Planet(2, _))).context("нет COMMIT")?,
                idx(&|e| matches!(e, Ev::Planet(3, _))).unwrap(),
            );
            let cols = s.ev[ic..ia].iter().filter(|e| matches!(e, Ev::Col)).count();
            if !(iw < ie && ie < ic && ic < ia) || cols == 0 {
                bail!("{tag} порядок: World {iw}, ENV {ie}, COMMIT {ic}, ARRIVED {ia}, столбцов между COMMIT и ARRIVED {cols}");
            }
            if s.ev.iter().any(|e| matches!(e, Ev::Ship(10, _))) {
                bail!("{tag} клиенту v3 пришёл WARP_JUMP");
            }
            let Ev::Planet(_, ed) = &s.ev[ie] else { unreachable!() };
            let mut rd = Reader::new(ed);
            let (rank, name, _t, ew, y0, amp, y_out) = (rd.u8()?, rd.string(64)?, rd.u8()?, rd.i32()?, rd.i32()?, rd.i32()?, rd.i32()?);
            if rank != 0 || name != "Гея" || ew as f64 != w {
                bail!("{tag} ENV: ранг {rank}, {name}, W {ew}");
            }
            let Ev::Planet(_, cd) = &s.ev[ic] else { unreachable!() };
            let (cp, cq) = pose_q(cd)?;
            println!("{tag} START (секунд до белого {secs}) → READY → World 100, ENV (Гея, W {ew}, Y0 {y0}, A {amp}, Y_OUT {y_out}), COMMIT, {cols} столбцов, ARRIVED");
            (cp, cq, Some((y0, amp, y_out)))
        } else {
            if !pump(&mut b, &mut s, 15000, |s| s.ev.iter().any(|e| matches!(e, Ev::Ship(10, _)))).await? {
                bail!("{tag} нет WARP_JUMP после MC189|World 100");
            }
            pump(&mut b, &mut s, 3000, |s| s.ev.iter().any(|e| matches!(e, Ev::Ship(1, d) if d.len() >= 4 && i32::from_be_bytes(d[0..4].try_into().unwrap()) == id))).await?;
            let iw = s.ev.iter().position(|e| matches!(e, Ev::World(100))).unwrap();
            let ij = s.ev.iter().position(|e| matches!(e, Ev::Ship(10, _))).unwrap();
            if ij < iw {
                bail!("{tag} WARP_JUMP пришёл раньше MC189|World 100");
            }
            if !s.ev.iter().any(|e| matches!(e, Ev::Chat(c) if c.contains("Вход в атмосферу") && c.contains("Гея"))) {
                bail!("{tag} нет строки «Вход в атмосферу: Гея»");
            }
            if s.ev.iter().any(|e| matches!(e, Ev::Planet(..))) {
                bail!("{tag} старому клиенту пришёл MC189|Planet");
            }
            let Ev::Ship(_, d) = &s.ev[ij] else { unreachable!() };
            let (jp, jq) = pose_q(d)?;
            println!("{tag} «Вход в атмосферу: Гея», World 100, WARP_JUMP в ({:.1} {:.1} {:.1})", jp[0], jp[1], jp[2]);
            (jp, jq, None)
        };
        // место: над центром карты (подлёт по +X), высота Y_IN, нос вниз на 20°
        let y_in_ok = match env {
            Some((y0, amp, _)) => (jp[1] - (y0 + amp + 400) as f64).abs() < 1e-6,
            None => (784.0..=845.0).contains(&jp[1]),
        };
        let nz = nose(jq);
        if !y_in_ok || (jp[0] - w / 2.0).abs() > 40.0 || (jp[2] - w / 2.0).abs() > 40.0 || !(0.0..w).contains(&jp[0]) || (nz[1] + 20f64.to_radians().sin()).abs() > 1e-3 {
            bail!("{tag} вход: место ({:.1} {:.1} {:.1}), нос {nz:?} — ждали ≈ (W/2, Y_IN, W/2), нос вниз на 20°", jp[0], jp[1], jp[2]);
        }
        // свой корабль в мире планеты (SHOW при смене мира)
        pump(&mut b, &mut s, 3000, |s| s.ev.iter().any(|e| matches!(e, Ev::Ship(1, d) if d.len() >= 4 && i32::from_be_bytes(d[0..4].try_into().unwrap()) == id))).await?;
        let shown = s.ev.iter().find_map(|e| match e {
            Ev::Ship(1, d) if d.len() >= 4 && i32::from_be_bytes(d[0..4].try_into().unwrap()) == id => Some(d.clone()),
            _ => None,
        });
        let Some(sd) = shown else { bail!("{tag} в мире планеты нет SHOW своего корабля") };
        let mut rd = Reader::new(&sd[4..]);
        let _kind = rd.string(32)?;
        let sp = [rd.f64()?, rd.f64()?, rd.f64()?];
        if (sp[0] - jp[0]).abs() > 1e-6 || (sp[1] - jp[1]).abs() > 1e-6 || (sp[2] - jp[2]).abs() > 1e-6 {
            bail!("{tag} SHOW корабля в мире планеты в {sp:?}, а встали в {jp:?}");
        }
        println!("{tag} корабль в мире планеты: ({:.1} {:.1} {:.1}), нос вниз на 20°", jp[0], jp[1], jp[2]);
        // ---- подъём выше Y_OUT ----
        let mut p = jp;
        s.ev.clear();
        let out = |s: &S| s.ev.iter().any(|e| matches!(e, Ev::World(1) | Ev::Planet(1, _)));
        let mut n = 0;
        while !out(&s) {
            if n > 150 {
                bail!("{tag} поднялись до y = {:.0}, а выхода нет", p[1]);
            }
            n += 1;
            p[1] += 4.0;
            b.send(pose_pkt(p, jq)).await?;
            pump(&mut b, &mut s, 60, |s| s.ev.iter().any(|e| matches!(e, Ev::World(1) | Ev::Planet(1, _)))).await?;
        }
        if let Some((_, _, y_out)) = env {
            if p[1] < y_out as f64 {
                bail!("{tag} выход на y = {:.0} ниже Y_OUT {y_out}", p[1]);
            }
        }
        println!("{tag} выход сработал на y = {:.0}", p[1]);
        let (xp, xq) = if ver >= 3 {
            let st = s.ev.iter().find_map(|e| match e { Ev::Planet(1, d) => Some(d.clone()), _ => None }).context("v3: нет START выхода")?;
            if st[0] != 1 || st[1] != 0 {
                bail!("{tag} START выхода: направление {}, ранг {}", st[0], st[1]);
            }
            tokio::time::sleep(Duration::from_millis(1100)).await;
            s.ev.clear();
            b.send(Buf::packet(0x17).string("MC189|PlanetC").u8(1).take()).await?;
            if !pump(&mut b, &mut s, 15000, |s| s.ev.iter().any(|e| matches!(e, Ev::Planet(3, _)))).await? {
                bail!("{tag} выход: после READY нет ARRIVED");
            }
            let iw = s.ev.iter().position(|e| matches!(e, Ev::World(1))).context("выход: нет MC189|World 1")?;
            let ic = s.ev.iter().position(|e| matches!(e, Ev::Planet(2, _))).context("выход: нет COMMIT")?;
            let ia = s.ev.iter().position(|e| matches!(e, Ev::Planet(3, _))).unwrap();
            if !(iw < ic && ic < ia) || s.ev.iter().any(|e| matches!(e, Ev::Planet(0, _))) {
                bail!("{tag} выход: порядок World {iw}, COMMIT {ic}, ARRIVED {ia} (или лишний ENV в космосе)");
            }
            let Ev::Planet(_, cd) = &s.ev[ic] else { unreachable!() };
            println!("{tag} выход: START → READY → World 1, COMMIT, ARRIVED");
            pose_q(cd)?
        } else {
            if !pump(&mut b, &mut s, 15000, |s| s.ev.iter().any(|e| matches!(e, Ev::Ship(10, _)))).await? {
                bail!("{tag} выход: нет WARP_JUMP");
            }
            if !s.ev.iter().any(|e| matches!(e, Ev::Chat(c) if c.contains("Выход на орбиту"))) {
                bail!("{tag} нет строки «Выход на орбиту»");
            }
            let d = s.ev.iter().find_map(|e| match e { Ev::Ship(10, d) => Some(d.clone()), _ => None }).unwrap();
            pose_q(&d)?
        };
        let sx = sdist(xp);
        let d = [xp[0] - c[0], xp[1] - c[1], xp[2] - c[2]];
        let dn = (d[0] * d[0] + d[1] * d[1] + d[2] * d[2]).sqrt();
        let nz = nose(xq);
        let cos = (nz[0] * d[0] + nz[1] * d[1] + nz[2] * d[2]) / dn;
        if (sx - 500.0).abs() > 1.0 || cos < 0.999 || d[0] / dn < 0.99 {
            bail!("{tag} выход: s = {sx:.1}, нос·n = {cos:.4}, направление {:?} — ждали s ≈ 500, нос от планеты над местом входа", [d[0] / dn, d[1] / dn, d[2] / dn]);
        }
        println!("{tag} на орбите: World 1, s = {sx:.1}, нос от планеты (cos {cos:.4}), над тем же местом (n.x {:.4})", d[0] / dn);
        Ok(())
    }
    .await;
    // уборка: выйти из корабля, убрать его, на землю
    let _ = b.send(Buf::packet(0x17).string("MC189|ShipC").u8(3).take()).await;
    tokio::time::sleep(Duration::from_millis(300)).await;
    if let Some(id) = sid.get() {
        let _ = b.send(Buf::packet(0x01).string(&format!("/ship remove {id}")).take()).await;
    }
    tokio::time::sleep(Duration::from_millis(300)).await;
    let _ = b.send(Buf::packet(0x01).string("/earth").take()).await;
    let _ = pump(&mut b, &mut s, 3000, |s| s.ev.iter().any(|e| matches!(e, Ev::World(0)))).await;
    res?;
    println!("{tag} вход и выход ({}) — ок; корабль убран", if ver >= 3 { "клиент v3" } else { "старый клиент" });
    Ok(())
}

/// Шаг 37а: варп к Гее по диагонали модели останавливается на s = 400 (D.4), а не по шару радиус + 400.
async fn planet_warp_step(addr: &str) -> Result<()> {
    /// Читает до ms или пока done; 0x08 подтверждает сразу; позу корабля шлёт каждые 200 мс (конец зарядки варпа сервер
    /// проверяет на пакетах пилота). Возвращает MC189|Ship (операция, данные), пока не пришла одна из ops.
    async fn ship_wait(b: &mut Bot, pose: Option<&[u8]>, ms: u64, ops: &[u8]) -> Result<Option<(u8, Vec<u8>)>> {
        let t0 = tokio::time::Instant::now();
        let mut last = tokio::time::Instant::now();
        while t0.elapsed() < Duration::from_millis(ms) {
            if let Some(pp) = pose {
                if last.elapsed() >= Duration::from_millis(200) {
                    b.send(pp.to_vec()).await?;
                    last = tokio::time::Instant::now();
                }
            }
            let Ok(p) = tokio::time::timeout(Duration::from_millis(100), b.recv()).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x08 => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                }
                0x3F => {
                    let ch = r.string(64)?;
                    let d = r.rest();
                    if ch == "MC189|Ship" && !d.is_empty() && ops.contains(&d[0]) {
                        return Ok(Some((d[0], d[1..].to_vec())));
                    }
                }
                _ => {}
            }
        }
        Ok(None)
    }
    tokio::time::sleep(Duration::from_millis(300)).await;
    let mut b = login_retry(addr, "BotW").await?;
    let mut st = Stats::default();
    b.wait_for(0x08, &mut st).await?;
    let sid: std::cell::Cell<Option<i32>> = std::cell::Cell::new(None);
    let res: Result<()> = async {
        b.send(Buf::packet(0x01).string("/space").take()).await?;
        // MARKS приходят и до /space (метки земли): ждём тот, где есть planet0
        let (c, r) = 'marks: loop {
            let (_, d) = ship_wait(&mut b, None, 15000, &[11]).await?.context("37) /space: нет MARKS с planet0")?;
            let mut rd = Reader::new(&d);
            let n = rd.u16()?;
            for _ in 0..n {
                let id = rd.string(64)?;
                let _name = rd.string(256)?;
                let pos = [rd.f64()?, rd.f64()?, rd.f64()?];
                let (rad, _rgb, _kind) = (rd.f32()?, rd.i32()?, rd.u8()?);
                let info = rd.string(4096)?;
                if id == "planet0" {
                    if !info.contains("Вход — кораблём") {
                        bail!("37) описание planet0 без «Вход — кораблём»: {info}");
                    }
                    break 'marks (pos, rad as f64);
                }
            }
        };
        let sdist = |p: [f64; 3]| -> f64 {
            let d = [(p[0] - c[0]).abs(), (p[1] - c[1]).abs(), (p[2] - c[2]).abs()];
            (d[0].powi(6) + d[1].powi(6) + d[2].powi(6)).powf(1.0 / 6.0) - r
        };
        // по диагонали (+1,+1,+1) от Геи на расстоянии центра 1.9 r — это s ≈ 0.9·r·… снаружи модели, дальше входа
        let k = r * 2.6 / 3f64.sqrt();
        let at = [c[0] + k, c[1] + k, c[2] + k];
        if sdist(at) < 600.0 {
            bail!("37) старт слишком близко: s = {:.0}", sdist(at));
        }
        b.send(Buf::packet(0x01).string(&format!("/tp {} {} {}", at[0], at[1], at[2])).take()).await?;
        tokio::time::sleep(Duration::from_millis(800)).await;
        b.send(Buf::packet(0x01).string("/ship give BotW").take()).await?;
        let mut id = None;
        let t0 = tokio::time::Instant::now();
        while id.is_none() && t0.elapsed() < Duration::from_secs(10) {
            let Ok(p) = tokio::time::timeout(Duration::from_millis(300), b.recv()).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x08 => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                }
                0x02 => {
                    let m = r.string(32767)?;
                    if let Some(t) = m.split("id ").nth(1).filter(|_| m.contains("выдан корабль")) {
                        id = t.chars().take_while(|c| c.is_ascii_digit()).collect::<String>().parse::<i32>().ok();
                    }
                }
                _ => {}
            }
        }
        let id = id.context("37) нет ответа /ship give")?;
        sid.set(Some(id));
        b.send(Buf::packet(0x01).string(&format!("/ship call {id}")).take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        b.send(Buf::packet(0x17).string("MC189|ShipC").u8(2).i32(id).take()).await?;
        let (_, d) = ship_wait(&mut b, None, 10000, &[3]).await?.context("37) нет START корабля")?;
        let mut rd = Reader::new(&d[4..]);
        let p0 = [rd.f64()?, rd.f64()?, rd.f64()?];
        let q0 = [rd.f32()?, rd.f32()?, rd.f32()?, rd.f32()?];
        let pose = Buf::packet(0x17).string("MC189|ShipC").u8(1).f64(p0[0]).f64(p0[1]).f64(p0[2]).f32(q0[0]).f32(q0[1]).f32(q0[2]).f32(q0[3]).take();
        b.send(Buf::packet(0x01).string("/nav planet0").take()).await?;
        ship_wait(&mut b, Some(&pose), 5000, &[12]).await?.context("37) нет NAV planet0")?;
        // зарядка варпа требует ~10 с без боя (как в шаге 21)
        for _ in 0..22 {
            tokio::time::sleep(Duration::from_millis(500)).await;
            b.send(pose.clone()).await?;
        }
        b.send(Buf::packet(0x17).string("MC189|ShipC").u8(4).take()).await?;
        let (op, d) = ship_wait(&mut b, Some(&pose), 8000, &[8, 9]).await?.context("37) нет ответа на WARP")?;
        if op != 8 {
            bail!("37) варп отклонён: «{}»", Reader::new(&d).string(256)?);
        }
        let (op, d) = ship_wait(&mut b, Some(&pose), 20000, &[9, 10]).await?.context("37) нет WARP_JUMP")?;
        if op != 10 {
            bail!("37) варп сорван: «{}»", Reader::new(&d).string(256)?);
        }
        let mut rd = Reader::new(&d);
        let jp = [rd.f64()?, rd.f64()?, rd.f64()?];
        let s_end = sdist(jp);
        let to_c = ((jp[0] - c[0]).powi(2) + (jp[1] - c[1]).powi(2) + (jp[2] - c[2]).powi(2)).sqrt();
        println!("37) варп к Гее по диагонали: старт s = {:.0}, конец s = {s_end:.1} (центр на {to_c:.0}, по шару r+400 было бы {:.0})", sdist(at), r + 400.0);
        if (s_end - 400.0).abs() > 1.5 {
            bail!("37) варп кончился на s = {s_end:.2}, ждали 400");
        }
        if to_c < r + 400.0 + 100.0 {
            bail!("37) остановка по шару, а не по модели: центр на {to_c:.0}");
        }
        Ok(())
    }
    .await;
    let _ = b.send(Buf::packet(0x17).string("MC189|ShipC").u8(3).take()).await;
    tokio::time::sleep(Duration::from_millis(300)).await;
    if let Some(id) = sid.get() {
        let _ = b.send(Buf::packet(0x01).string(&format!("/ship remove {id}")).take()).await;
    }
    tokio::time::sleep(Duration::from_millis(300)).await;
    let _ = b.send(Buf::packet(0x01).string("/earth").take()).await;
    tokio::time::sleep(Duration::from_millis(500)).await;
    res?;
    println!("37) варп до модели — ок; корабль убран");
    Ok(())
}

/// Шаг 37б (только локально): профиль игрока там, где была блочная планета, → при входе он на станции-хабе. Три случая:
/// внутри модели (s = −100), на старой поверхности (гора, s = +20 ≤ A + 13 — блоков там больше нет, иначе падал бы
/// в пустоте) и в мире построек без права build с точкой возврата на старой поверхности (возврат → хаб).
async fn planet_safety_step(addr: &str, players_dir: &str) -> Result<()> {
    // Гея (planet0): центр (−18000, −3000, 12000), радиус 2500
    let g = (-18_000i32, -3_000i32, 12_000i32, 2_500i32);
    let at = |s: i32| (g.0 as f64 + 0.5, (g.1 + g.3 + s) as f64, g.2 as f64 + 0.5);
    let prof = |wid: u32, p: (f64, f64, f64)| {
        serde_json::json!({"name": "SafeNet", "world": wid, "x": p.0, "y": p.1, "z": p.2,
            "yaw": 0.0, "pitch": 0.0, "gamemode": 0, "credits": 0, "health": 20.0, "inventory": {}})
    };
    let inside = prof(1, at(-100));
    let hill = prof(1, at(20));
    let mut build = prof(2, (0.5, 65.0, 0.5));
    build["gamemode"] = 1.into();
    build["back"] = serde_json::json!({"world": 1, "x": at(20).0, "y": at(20).1, "z": at(20).2, "yaw": 0.0, "pitch": 0.0, "gamemode": 0, "health": 20.0, "inventory": {}});
    for (label, p) in [("внутри планеты", inside), ("на старой поверхности (s = +20)", hill), ("в мире построек, возврат на старую поверхность", build)] {
        safety_case(addr, players_dir, &p, label).await?;
    }
    Ok(())
}

async fn safety_case(addr: &str, players_dir: &str, prof: &serde_json::Value, label: &str) -> Result<()> {
    let dir = std::path::PathBuf::from(players_dir);
    std::fs::create_dir_all(&dir)?;
    let file = dir.join("safenet.json");
    std::fs::write(&file, serde_json::to_vec_pretty(prof)?)?;
    let res: Result<()> = async {
        let mut b = Bot::login(addr, "SafeNet").await?;
        // позиция (0x08) и сообщение про хаб приходят в любом порядке
        let (mut pos, mut msg) = (None::<(f64, f64)>, None::<String>);
        tokio::time::timeout(Duration::from_secs(10), async {
            while pos.is_none() || msg.is_none() {
                let p = b.recv().await?;
                let mut r = Reader::new(&p);
                match r.varint()? {
                    0x08 => {
                        let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                        b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                        pos = Some((x, z));
                    }
                    0x02 => {
                        let m = r.string(32767)?;
                        if m.contains("блочной планеты") {
                            msg = Some(m);
                        }
                    }
                    _ => {}
                }
            }
            Ok::<(), anyhow::Error>(())
        })
        .await
        .with_context(|| format!("37б) {label}: нет позиции или сообщения про хаб"))??;
        let ((x, z), msg) = (pos.unwrap(), msg.unwrap());
        if (x - 0.5).abs() > 3.0 || z.abs() > 3.0 {
            bail!("37б) {label}: игрок появился в ({x:.1} _ {z:.1}), а не на хабе: {msg}");
        }
        println!("37б) вход {label} → станция-хаб ({x:.1} {z:.1}): {msg}");
        Ok(())
    }
    .await;
    tokio::time::sleep(Duration::from_millis(800)).await;
    let _ = std::fs::remove_file(&file);
    res
}

/// Только для изолированного тестового мира: обмен и сохранность стопки на сервере.
async fn hobuild_step(addr: &str) -> Result<()> {
    let mut b = Bot::login(addr, "BotA").await?;
    let mut st = Stats::default();
    let pos = b.wait_for(0x08, &mut st).await?;
    let mut r = Reader::new(&pos);
    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
    let (tx, ty, tz) = (x.floor() as i32 + 20, y.floor() as i32, z.floor() as i32);
    let block = |base_y: i32| Buf::packet(0x08).position(tx, base_y, tz).u8(1).i16(1).u8(1).i16(0).u8(0).u8(8).u8(8).u8(8).take();
    async fn state_at(b: &mut Bot, st: &mut Stats, pos: (i32, i32, i32)) -> Result<i32> {
        loop {
            let body = b.wait_for(0x23, st).await?;
            let mut r = Reader::new(&body);
            if r.position()? == pos { return r.varint(); }
        }
    }
    b.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    b.send(Buf::packet(0x17).string("MC189|HoHello").u8(1).take()).await?;
    b.send(Buf::packet(0x01).string("/hobuild on").take()).await?;
    if wait_payload(&mut b, &mut st, "MC189|HoBuild").await? != [1] { bail!("HoBuild не включился"); }
    let far = (x.floor() as i32 + 101, ty - 1, tz);
    b.send(Buf::packet(0x08).position(far.0, far.1, far.2).u8(1).i16(1).u8(1).i16(0).u8(0).u8(8).u8(8).u8(8).take()).await?;
    state_at(&mut b, &mut st, far).await?; // отказ и синхронизация блока за пределом 100
    b.send(block(ty - 1)).await?;
    if state_at(&mut b, &mut st, (tx, ty, tz)).await? >> 4 != 1 { bail!("не удалось поставить блок на расстоянии 20"); }
    b.send(Buf::packet(0x07).i8(0).position(tx, ty, tz).i8(1).take()).await?;
    if state_at(&mut b, &mut st, (tx, ty, tz)).await? != 0 { bail!("не удалось убрать блок на расстоянии 20"); }
    b.send(Buf::packet(0x01).string("/hobuild off").take()).await?;
    if wait_payload(&mut b, &mut st, "MC189|HoBuild").await? != [0] { bail!("HoBuild не выключился"); }
    println!("HoBuild: handshake, право оператора, включение, установка и удаление за 20 блоков, выключение — ок");
    Ok(())
}

async fn offhand_step(addr: &str) -> Result<()> {
    let mut b = Bot::login(addr, "BotA").await?;
    let mut st = Stats::default();
    b.wait_for(0x08, &mut st).await?;
    b.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    tokio::time::sleep(std::time::Duration::from_millis(300)).await;
    b.send(Buf::packet(0x10).i16(36).i16(1).u8(5).i16(2).u8(0).take()).await?;
    b.send(Buf::packet(0x01).string("/gm 0").take()).await?;
    b.send(Buf::packet(0x17).string("MC189|OffHand").u8(0).take()).await?;
    let state = wait_payload(&mut b, &mut st, "MC189|OffHand").await?;
    if state != [255, 255] { bail!("ожидалась пустая вторая рука: {state:?}"); }
    let mut observer = Bot::login(addr, "BotB").await?;
    let mut observer_stats = Stats::default();
    observer.wait_for(0x08, &mut observer_stats).await?;
    b.send(Buf::packet(0x17).string("MC189|OffHand").u8(1).take()).await?;
    let state = wait_payload(&mut b, &mut st, "MC189|OffHand").await?;
    let mut r = Reader::new(&state);
    if (r.i16()?, r.u8()?, r.i16()?, r.i64()?) != (1, 5, 2, 0) { bail!("предмет повреждён при обмене: {state:?}"); }
    let seen = wait_payload(&mut observer, &mut observer_stats, "MC189|OffP").await?;
    let mut r = Reader::new(&seen);
    let _eid = r.i32()?;
    if (r.i16()?, r.u8()?, r.i16()?, r.i64()?) != (1, 5, 2, 0) { bail!("другому игроку передан неверный предмет: {seen:?}"); }
    b.send(Buf::packet(0x17).string("MC189|OffHand").u8(2).u8(1).u8(0).take()).await?;
    let half = wait_payload(&mut b, &mut st, "MC189|OffHand").await?;
    if half.get(2) != Some(&2) { bail!("правая кнопка не разделила стопку: {half:?}"); }
    b.send(Buf::packet(0x17).string("MC189|OffHand").u8(2).u8(0).u8(0).take()).await?;
    let merged = wait_payload(&mut b, &mut st, "MC189|OffHand").await?;
    if merged.get(2) != Some(&5) { bail!("курсор не вернул предметы: {merged:?}"); }
    b.send(Buf::packet(0x17).string("MC189|OffHand").u8(3).u8(1).take()).await?;
    if wait_payload(&mut b, &mut st, "MC189|OffHand").await? != [255, 255] { bail!("обмен с хотбаром не освободил руку"); }
    b.send(Buf::packet(0x17).string("MC189|OffHand").u8(3).u8(1).take()).await?;
    if wait_payload(&mut b, &mut st, "MC189|OffHand").await?.get(2) != Some(&5) { bail!("обратный обмен с хотбаром"); }
    b.send(Buf::packet(0x17).string("MC189|OffHand").u8(4).u8(0).take()).await?;
    if wait_payload(&mut b, &mut st, "MC189|OffHand").await?.get(2) != Some(&4) { bail!("выброс одного предмета"); }
    b.send(Buf::packet(0x17).string("MC189|OffHand").u8(1).take()).await?;
    if wait_payload(&mut b, &mut st, "MC189|OffHand").await? != [255, 255] { bail!("рука не опустела после обратного обмена"); }
    b.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    b.send(Buf::packet(0x10).i16(36).i16(-1).take()).await?;
    println!("дополнительная рука: запрос и двусторонний обмен — ок");
    Ok(())
}

/// Шаг модуля credits: отдельные счета ботов и обязательная уборка, даже при ошибке проверки.
async fn credits_step(addr: &str) -> Result<()> {
    async fn chat(b: &mut Bot, st: &mut Stats, needle: &str) -> Result<String> {
        loop {
            let data = b.wait_for(0x02, st).await?;
            let text = String::from_utf8_lossy(&data).to_string();
            if text.to_lowercase().contains(&needle.to_lowercase()) { return Ok(text); }
        }
    }
    async fn cmd(b: &mut Bot, text: &str) -> Result<()> { b.send(Buf::packet(0x01).string(text).take()).await }
    let mut s = Bot::login(addr, "BotS").await?;
    let mut t = Bot::login(addr, "BotT").await?;
    let (mut ss, mut ts) = (Stats::default(), Stats::default());
    t.wait_for(0x08, &mut ts).await.context("32) BotT не вошёл в мир")?;
    let result: Result<()> = async {
        cmd(&mut s, "/credits reset BotS").await?; chat(&mut s, &mut ss, "счёт BotS удалён").await?;
        cmd(&mut s, "/credits reset BotT").await?; chat(&mut s, &mut ss, "счёт BotT удалён").await?;
        cmd(&mut s, "/credits set BotS 100").await?; chat(&mut s, &mut ss, "Установлено 100").await?;
        cmd(&mut s, "/balance").await?;
        let balance = chat(&mut s, &mut ss, "Кредиты:").await?;
        if !balance.contains("100") { bail!("32) баланс ожидался 100: {balance}"); }
        println!("32) кредиты: счёт BotS = 100");
        cmd(&mut s, "/pay BotT 30").await?;
        let sent = chat(&mut s, &mut ss, "Переведено").await?;
        if !sent.contains("30") || !sent.contains("70") { bail!("32) неверный перевод: {sent}"); }
        let received = chat(&mut t, &mut ts, "Получено").await?;
        if !received.contains("30") || !received.contains("BotS") { bail!("32) неверное зачисление: {received}"); }
        println!("32) BotS → BotT: 30, остаток 70, получатель уведомлён");
        cmd(&mut s, "/pay BotT 1000").await?; chat(&mut s, &mut ss, "не хватает").await?;
        cmd(&mut s, "/balance").await?;
        let balance = chat(&mut s, &mut ss, "Кредиты:").await?;
        if !balance.contains("70") { bail!("32) после отказа баланс не 70: {balance}"); }
        cmd(&mut s, "/pay BotS 5").await?; chat(&mut s, &mut ss, "самому себе").await?;
        println!("32) недостаток средств и перевод себе отклонены");
        Ok(())
    }.await;
    let cleanup: Result<()> = async {
        cmd(&mut s, "/credits reset BotS").await?; chat(&mut s, &mut ss, "счёт BotS удалён").await?;
        cmd(&mut s, "/credits reset BotT").await?; chat(&mut s, &mut ss, "счёт BotT удалён").await?;
        Ok(())
    }.await;
    match (result, cleanup) {
        (Err(e), Err(c)) => bail!("32) ошибка проверки: {e:#}; уборка счетов также не удалась: {c:#}"),
        (Ok(()), Err(c)) => return Err(c.context("32) не удалась уборка счетов BotS/BotT")),
        (Err(e), Ok(())) => return Err(e),
        (Ok(()), Ok(())) => {}
    }
    println!("32) кредиты — ок; счета BotS и BotT удалены");
    Ok(())
}

async fn builder_step(addr: &str) -> Result<()> {
    fn uic(op: u8, parts: &[&str]) -> Vec<u8> {
        let mut b = Buf::packet(0x17);
        b.string("MC189|UiC").u8(op);
        for part in parts { b.string(part); }
        b.take()
    }
    async fn show(bot: &mut Bot, stats: &mut Stats) -> Result<serde_json::Value> {
        let data = wait_payload(bot, stats, "MC189|Ui").await?;
        let mut r = Reader::new(&data);
        if r.u8()? != 1 { bail!("builder: ожидался SHOW"); }
        Ok(serde_json::from_str(&r.string(30000)?)?)
    }
    async fn count_stone(bot: &mut Bot, stats: &mut Stats, expected: &str) -> Result<()> {
        bot.send(Buf::packet(0x01).string("//count stone").take()).await?;
        loop {
            let msg = bot.wait_for(0x02, stats).await?;
            let text = String::from_utf8_lossy(&msg);
            if text.contains("stone:") {
                if !text.contains(expected) { bail!("builder: неверное число блоков: {text}"); }
                wait_payload(bot, stats, "MC189|EditSel").await?;
                return Ok(());
            }
        }
    }
    let mut bot = Bot::login(addr, "BotS").await?;
    let mut stats = Stats::default();
    tokio::time::sleep(Duration::from_millis(500)).await;
    bot.send(Buf::packet(0x01).string("/builder").take()).await?;
    let first = show(&mut bot, &mut stats).await?;
    if first["id"] != "builder" { bail!("builder: неверное окно"); }
    let initial = wait_payload(&mut bot, &mut stats, "MC189|EditSel").await?;
    if initial != [0, 0] { bail!("builder: новое выделение не пустое"); }
    let mut point = (0, 0, 0);
    for (key, flags) in [("pos1", (1, 0)), ("pos2", (1, 1))] {
        bot.send(uic(3, &["builder", "apply", key])).await?;
        let data = wait_payload(&mut bot, &mut stats, "MC189|EditSel").await?;
        let mut r = Reader::new(&data);
        if r.u8()? != flags.0 { bail!("builder: первая точка отсутствует"); }
        point = (r.i32()?, r.i32()?, r.i32()?);
        if r.u8()? != flags.1 { bail!("builder: неверная вторая точка"); }
        let result = show(&mut bot, &mut stats).await?;
        if result["selected"] != key { bail!("builder: неверная выбранная команда"); }
    }
    bot.send(uic(3, &["builder", "apply", "stone"])).await?;
    let v = show(&mut bot, &mut stats).await?;
    if v["buttons"][0]["label"] != "Подтвердить" { bail!("builder: нет подтверждения заполнения"); }
    bot.send(uic(3, &["builder", "apply", "stone"])).await?;
    let v = show(&mut bot, &mut stats).await?;
    if v["selected"] != "stone" { bail!("builder: заполнение не выполнено"); }
    count_stone(&mut bot, &mut stats, "stone: 1").await?;
    bot.send(uic(3, &["builder", "apply", "undo"])).await?;
    let v = show(&mut bot, &mut stats).await?;
    if v["selected"] != "undo" { bail!("builder: отмена не подтверждена"); }
    count_stone(&mut bot, &mut stats, "stone: 0").await?;
    bot.send(uic(3, &["builder", "apply", "clear"])).await?;
    let data = wait_payload(&mut bot, &mut stats, "MC189|EditSel").await?;
    if data != [0, 0] { bail!("builder: выделение не очищено"); }
    show(&mut bot, &mut stats).await?;
    bot.send(uic(3, &["builder", "apply", "brush_stone"])).await?;
    let brush = show(&mut bot, &mut stats).await?;
    if !brush["detail"]["rows"][3][1].as_str().unwrap_or("").contains("stone") { bail!("builder: кисть не включена"); }
    println!("33) кисть включена, проверяем мазок");
    bot.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    let mut axe = Buf::default();
    axe.i16(271).u8(1).i16(0).u8(0);
    let client_base = ((point.1 - 128) >> 4) << 4;
    bot.send(Buf::packet(0x08).position(point.0, point.1 - 1 - client_base, point.2).u8(1).bytes(&axe.0).u8(8).u8(8).u8(8).take()).await?;
    loop {
        let chat = tokio::time::timeout(Duration::from_secs(8), bot.wait_for(0x02, &mut stats)).await.context("builder: нет ответа кисти")??;
        let text = String::from_utf8_lossy(&chat);
        if text.contains("Кисть:") && !text.contains("изменено блоков") { bail!("builder: ошибка мазка: {text}"); }
        if text.contains("Кисть: изменено блоков") {
            if text.contains("блоков 0") { bail!("builder: кисть не изменила блоки"); }
            break;
        }
    }
    bot.send(uic(3, &["builder", "apply", "undo"])).await?;
    show(&mut bot, &mut stats).await?;
    bot.send(uic(3, &["builder", "apply", "brush_off"])).await?;
    show(&mut bot, &mut stats).await?;
    bot.send(Buf::packet(0x01).string("//sphere stone 1").take()).await?;
    loop {
        let chat = tokio::time::timeout(Duration::from_secs(8), bot.wait_for(0x02, &mut stats)).await.context("builder: нет ответа шара")??;
        let text = String::from_utf8_lossy(&chat);
        if text.contains("Шар: изменено блоков") {
            if text.contains("блоков 0") { bail!("builder: шар не изменил блоки"); }
            break;
        }
    }
    bot.send(uic(3, &["builder", "apply", "undo"])).await?;
    show(&mut bot, &mut stats).await?;
    bot.send(Buf::packet(0x01).string("/gm 0").take()).await?;
    let mut guest = Bot::login(addr, "BotN").await?;
    let mut gs = Stats::default();
    guest.send(Buf::packet(0x01).string("/builder").take()).await?;
    loop {
        let chat = guest.wait_for(0x02, &mut gs).await?;
        if String::from_utf8_lossy(&chat).contains("Нет прав") { break; }
    }
    println!("33) строитель: панель, точки, заполнение, кисть, шар, отмена и очистка — ок");
    Ok(())
}

async fn infowindows_step(addr: &str) -> Result<()> {
    let mut bot = Bot::login(addr, "BotS").await?;
    let mut stats = Stats::default();
    tokio::time::sleep(Duration::from_millis(500)).await;
    bot.send(Buf::packet(0x01).string("/info welcome").take()).await?;
    let payload = wait_payload(&mut bot, &mut stats, "MC189|Ui").await?;
    let mut reader = Reader::new(&payload);
    if reader.u8()? != 1 { bail!("/info: ожидался UI SHOW"); }
    let json = reader.string(30000)?;
    let value: serde_json::Value = serde_json::from_str(&json)?;
    if value["id"] != "info_welcome" || value["detail"]["text"].as_str().unwrap_or("").is_empty() {
        bail!("/info: неверное содержимое окна");
    }
    println!("32) /info welcome: информационное окно SHOW получено");
    Ok(())
}

/// Шаг 31: строительные блоки модуля building.
async fn building_step(addr: &str) -> Result<()> {
    const IRON: i16 = 1043;
    let mut s = Bot::login(addr, "BotS").await?;
    let mut st = Stats::default();
    tokio::time::sleep(Duration::from_millis(500)).await;
    s.send(Buf::packet(0x01).string("/blocks").take()).await?;
    let mut seen = 0;
    while seen < 5 {
        let c = s.wait_for(0x02, &mut st).await.context("/blocks: нет ответа — модуль building не загружен?")?;
        let t = String::from_utf8_lossy(&c).to_string();
        if t.contains("обшивка") && t.contains("id 104") {
            seen += 1;
        }
    }
    println!("31) /blocks: в списке 5 строительных блоков");
    s.send(Buf::packet(0x01).string("/blocks give iron 3").take()).await?;
    let slot = loop {
        let p = s.wait_for(0x2F, &mut st).await.context("/blocks give: блок не выдан")?;
        let mut r = Reader::new(&p);
        let (w, slot) = (r.i8()?, r.i16()?);
        if let Some((i, n, _, _)) = r.slot()? {
            if w == 0 && i == IRON && n == 3 {
                break slot;
            }
        }
    };
    println!("31) /blocks give iron 3: блок {IRON} ×3 в ячейке {slot}");
    // уборка
    s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    s.send(Buf::packet(0x10).i16(slot).i16(-1).take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    println!("31) строительные блоки — ок; уборка сделана");
    Ok(())
}

/// Шаг 26: оружие модуля tacz189.
async fn tacz_step(addr: &str) -> Result<()> {
    const GUN: i16 = 5200;
    const AMMO: i16 = 5201;
    async fn chat_has(b: &mut Bot, st: &mut Stats, want: &str) -> Result<String> {
        loop {
            let c = b.wait_for(0x02, st).await?;
            let t = String::from_utf8_lossy(&c).to_string();
            if t.contains(want) {
                return Ok(t);
            }
        }
    }
    /// Ждать Set Slot (0x2F) окна 0 с предметом id, для которого ok(урон, кол-во); вернуть (ячейка, урон, кол-во).
    async fn slot_until(b: &mut Bot, st: &mut Stats, id: i16, ok: impl Fn(i16, u8) -> bool) -> Result<(i16, i16, u8)> {
        loop {
            let p = b.wait_for(0x2F, st).await?;
            let mut r = Reader::new(&p);
            let (w, slot) = (r.i8()?, r.i16()?);
            if let Some((i, n, d, _)) = r.slot()? {
                if w == 0 && i == id && ok(d, n) {
                    return Ok((slot, d, n));
                }
            }
        }
    }
    async fn hurt(b: &mut Bot, st: &mut Stats) -> Result<f32> {
        loop {
            let h = b.wait_for(0x06, st).await?;
            let v = Reader::new(&h).f32()?;
            if v < 20.0 {
                return Ok(v);
            }
        }
    }
    let use_air = || {
        let mut p = Buf::packet(0x08);
        p.position(-1, -1, -1).u8(255).i16(-1).u8(0).u8(0).u8(0);
        p.take()
    };
    tokio::time::sleep(Duration::from_millis(300)).await;
    let mut s = Bot::login(addr, "BotS").await?;
    let mut ss = Stats::default();
    let pl = s.wait_for(0x08, &mut ss).await?;
    let mut r = Reader::new(&pl);
    let (x0, y0, z0) = (r.f64()?, r.f64()?, r.f64()?);
    let mut t = Bot::login(addr, "BotT").await?;
    let mut tt = Stats::default();
    t.wait_for(0x08, &mut tt).await?;
    // цель в 2.5 блока к +Z, стрелок смотрит на +Z (yaw 0) и чуть вниз — в середину тела
    t.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0 + 2.5).f32(180.0).f32(0.0).bool(true).take()).await?;
    s.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0).f32(0.0).f32(16.0).bool(true).take()).await?;
    s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    tokio::time::sleep(Duration::from_millis(200)).await;
    // чистая рука: ячейка 36 пуста (творческий), выбрана ячейка 0
    s.send(Buf::packet(0x10).i16(36).i16(-1).take()).await?;
    s.send(Buf::packet(0x09).i16(0).take()).await?;
    s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
    t.send(Buf::packet(0x01).string("/gm 0").take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    s.send(Buf::packet(0x01).string("/gun give ak47").take()).await?;
    // сообщение «Выдано» приходит раньше ячейки (модуль пишет сразу, ячейку соединение шлёт после пакета)
    let (gslot, mag, _) = slot_until(&mut s, &mut ss, GUN, |_, _| true).await.context("оружие не выдано")?;
    if gslot != 36 || mag != 30 {
        bail!("/gun give: ячейка {gslot}, магазин {mag} — ждали 36 и 30");
    }
    s.send(Buf::packet(0x01).string("/gun ammo 64").take()).await?;
    let (aslot, _, an) = slot_until(&mut s, &mut ss, AMMO, |_, _| true).await.context("патроны не выданы")?;
    println!("30) /gun give: AK-47 в ячейке {gslot} (магазин {mag}), патроны {an} в ячейке {aslot}");
    // одиночный режим: один ПКМ — один выстрел
    s.send(Buf::packet(0x01).string("/gun mode").take()).await?;
    chat_has(&mut s, &mut ss, "одиночный").await?;
    tokio::time::sleep(Duration::from_millis(400)).await; // доставание 0.35 с
    s.send(use_air()).await?;
    let (_, mag, _) = slot_until(&mut s, &mut ss, GUN, |_, _| true).await?;
    tokio::time::sleep(Duration::from_millis(150)).await;
    t.send(Buf::packet(0x03).bool(true).take()).await?; // цель забирает очередь урона на своём пакете
    let hp = hurt(&mut t, &mut tt).await.context("BotT не получил урон")?;
    if mag != 29 || hp > 13.0 {
        bail!("выстрел: магазин {mag} (ждали 29), здоровье цели {hp} (ждали ≤ 13)");
    }
    println!("30) выстрел: магазин 29, у BotT здоровье {hp}");
    // Q — перезарядка, предмет не выпадает; через 1.55 с магазин 31, патронов на 2 меньше
    s.send(Buf::packet(0x07).i8(4).position(0, 0, 0).i8(0).take()).await?;
    tokio::time::sleep(Duration::from_millis(1800)).await;
    s.send(Buf::packet(0x03).bool(true).take()).await?;
    // ячейки патронов и оружия приходят вместе (сначала патроны)
    let (mut mag, mut ammo_left) = (29i16, an);
    while mag == 29 {
        let p = s.wait_for(0x2F, &mut ss).await.context("перезарядка")?;
        let mut r = Reader::new(&p);
        let (_w, slot) = (r.i8()?, r.i16()?);
        match r.slot()? {
            Some((GUN, _, d, _)) => mag = d,
            Some((AMMO, n, _, _)) if slot == aslot => ammo_left = n,
            _ => {}
        }
    }
    if mag != 31 || ammo_left != an - 2 {
        bail!("перезарядка: магазин {mag}, патронов {ammo_left} — ждали 31 и {}", an - 2);
    }
    println!("30) перезарядка Q: магазин 31 (патрон в патроннике), предмет не выброшен");
    // автоогонь: цель — в творческий (урон не идёт), MC189|Gun нажат 0.45 с → очередь
    t.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    s.send(Buf::packet(0x01).string("/gun mode").take()).await?;
    chat_has(&mut s, &mut ss, "авто").await?;
    tokio::time::sleep(Duration::from_millis(2300)).await; // ждём конца перезарядки (2.0 с)
    s.send(Buf::packet(0x17).string("MC189|Gun").bytes(&[1]).take()).await?;
    tokio::time::sleep(Duration::from_millis(450)).await;
    s.send(Buf::packet(0x17).string("MC189|Gun").bytes(&[0]).take()).await?;
    tokio::time::sleep(Duration::from_millis(100)).await;
    s.send(Buf::packet(0x03).bool(true).take()).await?;
    let (_, mag, _) = slot_until(&mut s, &mut ss, GUN, |d, _| d <= 28).await.context("автоогонь")?;
    println!("30) автоогонь 0.45 с: магазин {mag} (было 31)");

    // --- клиент с поддержкой (docs/TACZ-CLIENT.md): HELLO → эффекты каналом MC189|GunFx, без action bar ---
    let gun = |a: u8| Buf::packet(0x17).string("MC189|Gun").bytes(&[a]).take();
    /// Тело MC189|GunFx из 0x3F, иначе None.
    fn fx_of(id: i32, d: &[u8]) -> Option<Vec<u8>> {
        if id != 0x3F {
            return None;
        }
        let mut r = Reader::new(d);
        (r.string(32767).ok()? == "MC189|GunFx").then(|| r.rest().to_vec()).filter(|f| !f.is_empty())
    }
    /// Пакеты до ms мс, пока f не вернёт true (тогда true). Строка над хотбаром (0x02, позиция 2) — ошибка.
    async fn until_fx(b: &mut Bot, ms: u64, mut f: impl FnMut(i32, &[u8]) -> Result<bool>) -> Result<bool> {
        let t0 = tokio::time::Instant::now();
        loop {
            let left = Duration::from_millis(ms).saturating_sub(t0.elapsed());
            if left.is_zero() {
                return Ok(false);
            }
            let Ok(p) = tokio::time::timeout(left, b.recv()).await else { return Ok(false) };
            let p = p?;
            let mut r = Reader::new(&p);
            let id = r.varint()?;
            let d = r.rest();
            if id == 0x02 {
                let mut c = Reader::new(d);
                let text = c.string(32767)?;
                if c.i8()? == 2 {
                    bail!("клиенту с HELLO пришла строка над хотбаром: {text}");
                }
            }
            if f(id, d)? {
                return Ok(true);
            }
        }
    }
    /// STATE: [3, режим, перезарядка, мс i32, прицел].
    async fn state_until(b: &mut Bot, ms: u64, ok: impl Fn(&[u8]) -> bool) -> Result<Vec<u8>> {
        let mut got = None;
        until_fx(b, ms, |id, d| {
            if let Some(f) = fx_of(id, d).filter(|f| f[0] == 3 && f.len() == 8 && ok(f)) {
                got = Some(f);
                return Ok(true);
            }
            Ok(false)
        })
        .await?;
        got.context("нет нужного MC189|GunFx STATE")
    }
    s.send(gun(6)).await?;
    let st0 = state_until(&mut s, 3000, |_| true).await.context("HELLO → STATE")?;
    if st0[1] != 0 || st0[2] != 0 {
        bail!("HELLO → STATE {st0:?}: ждали режим 0 (авто) и без перезарядки");
    }
    println!("30) HELLO: STATE режим авто, перезарядки нет, прицел {}", st0[7]);
    s.send(gun(3)).await?;
    state_until(&mut s, 2000, |f| f[1] == 1).await.context("режим [3] → STATE одиночный")?;
    s.send(gun(4)).await?;
    state_until(&mut s, 2000, |f| f[7] == 1 && f[1] == 1).await.context("прицел [4] → STATE прицел 1")?;
    println!("30) MC189|Gun [3] → STATE одиночный, [4] → STATE прицел");
    // ПКМ (0x08) с оружием у клиента с HELLO не стреляет
    s.send(use_air()).await?;
    if until_fx(&mut s, 700, |id, d| Ok(fx_of(id, d).is_some_and(|f| f[0] == 1))).await? {
        bail!("HELLO: ПКМ (0x08) выстрелил — не должен");
    }
    // у BotT — забыть старые пакеты (звуки прежних выстрелов)
    while let Ok(p) = tokio::time::timeout(Duration::from_millis(150), t.recv()).await {
        p?;
    }
    // выстрел каналом: [1]/[0] → SHOT, BULLET (первый отрезок: попал в BotT и кончился), HIT, звук tacz189:ak47.shoot
    s.send(gun(1)).await?;
    s.send(gun(0)).await?;
    let (mut shot, mut bullet, mut hit, mut snd) = (None::<Vec<u8>>, None::<Vec<u8>>, None::<Vec<u8>>, false);
    until_fx(&mut s, 3000, |id, d| {
        if id == 0x29 && Reader::new(d).string(256)? == "tacz189:ak47.shoot" {
            snd = true;
        }
        if let Some(f) = fx_of(id, d) {
            match f[0] {
                1 if shot.is_none() => shot = Some(f),
                2 if bullet.is_none() => bullet = Some(f),
                4 if hit.is_none() => hit = Some(f),
                _ => {}
            }
        }
        Ok(shot.is_some() && bullet.is_some() && hit.is_some() && snd)
    })
    .await?;
    let shot = shot.context("выстрел [1]: нет SHOT")?;
    let bullet = bullet.context("выстрел [1]: нет BULLET")?;
    let hit = hit.context("выстрел [1]: нет HIT (BotT в 2.5 блоках)")?;
    if !snd {
        bail!("выстрел [1]: нет звука tacz189:ak47.shoot");
    }
    if shot.len() != 6 || shot[5] != 0 || bullet.len() != 58 || hit.len() != 3 {
        bail!("размеры: SHOT {shot:?}, BULLET {} байт, HIT {hit:?}", bullet.len());
    }
    let mut r = Reader::new(&bullet[1..]);
    let (beid, bid) = (r.i32()?, r.i32()?);
    let (bx0, by0, bz0, bx1, by1, bz1) = (r.f64()?, r.f64()?, r.f64()?, r.f64()?, r.f64()?, r.f64()?);
    let flags = r.u8()?;
    let seid = Reader::new(&shot[1..]).i32()?;
    // начало — глаза стрелка в координатах его клиента, конец — у цели (≈ z0+2.2), флаги «кончилась» + «в игрока»
    if beid != seid || flags & 3 != 3 || (bx0 - x0).abs() > 0.01 || (by0 - (y0 + 1.62)).abs() > 0.01 || (bz0 - z0).abs() > 0.01 || !(1.5..2.6).contains(&(bz1 - z0)) {
        bail!("BULLET: eid {beid} (SHOT {seid}), пуля {bid}, ({bx0:.2},{by0:.2},{bz0:.2})→({bx1:.2},{by1:.2},{bz1:.2}), флаги {flags}");
    }
    println!(
        "30) HELLO выстрел [1]/[0]: SHOT eid {seid}, BULLET #{bid} ({bx0:.2},{by0:.2},{bz0:.2})→({bx1:.2},{by1:.2},{bz1:.2}) флаги {flags}, HIT голова {} убил {}, звук tacz189:ak47.shoot",
        hit[1], hit[2]
    );
    // BotT без HELLO: ванильный звук выстрела, MC189|GunFx не получает
    let mut t_snd = false;
    tokio::time::timeout(Duration::from_millis(1500), async {
        loop {
            let p = t.recv().await?;
            let mut r = Reader::new(&p);
            let id = r.varint()?;
            let d = r.rest();
            if fx_of(id, d).is_some() {
                bail!("BotT без HELLO получил MC189|GunFx");
            }
            if id == 0x29 && Reader::new(d).string(256)? == "fireworks.blast" {
                t_snd = true;
                return Ok::<(), anyhow::Error>(());
            }
        }
    })
    .await
    .ok()
    .transpose()?;
    if !t_snd {
        bail!("BotT (без HELLO) не услышал ванильный выстрел fireworks.blast");
    }
    println!("30) BotT (старый клиент): ванильный звук fireworks.blast, без MC189|GunFx");
    // R → [2] → STATE перезарядка 1 (тактическая) с мс > 0 и звук tacz189:ak47.reload_tactical; потом STATE без перезарядки
    s.send(gun(2)).await?;
    let mut rsnd = false;
    let mut rst = None;
    until_fx(&mut s, 2000, |id, d| {
        if id == 0x29 && Reader::new(d).string(256)? == "tacz189:ak47.reload_tactical" {
            rsnd = true;
        }
        if let Some(f) = fx_of(id, d).filter(|f| f[0] == 3 && f.len() == 8 && f[2] == 1) {
            rst = Some(f);
        }
        Ok(rsnd && rst.is_some())
    })
    .await?;
    let rst = rst.context("R [2] → нет STATE с перезарядкой")?;
    let ms = Reader::new(&rst[3..7]).i32()?;
    if !rsnd || !(1000..=2600).contains(&ms) {
        bail!("R [2]: звук {rsnd}, мс до конца {ms}");
    }
    state_until(&mut s, 3500, |f| f[2] == 0).await.context("конец перезарядки → STATE")?;
    println!("30) R [2] → STATE перезарядка тактическая ({ms} мс), звук tacz189:ak47.reload_tactical, затем STATE без перезарядки");
    // ещё секунду — строки над хотбаром нет (until_fx падает, если придёт)
    s.send(gun(5)).await?;
    until_fx(&mut s, 1200, |_, _| Ok(false)).await?;
    println!("30) HELLO: строки над хотбаром нет");
    // Перезагрузка модуля не должна «забывать» HELLO (иначе у игрока пропадают анимации и звуки оружия до перезахода).
    // MC189_BOT_GUN_RELOAD=<секунд>: бот ждёт столько, пока снаружи в консоль сервера дают «module reload», и стреляет снова.
    if let Some(wait) = std::env::var("MC189_BOT_GUN_RELOAD").ok().and_then(|v| v.parse::<u64>().ok()) {
        println!("30) жду перезагрузку модуля {wait} с…");
        until_fx(&mut s, wait * 1000, |_, _| Ok(false)).await?;
        s.send(gun(1)).await?;
        s.send(gun(0)).await?;
        let (mut shot, mut snd) = (false, false);
        until_fx(&mut s, 4000, |id, d| {
            if id == 0x29 && Reader::new(d).string(256)? == "tacz189:ak47.shoot" {
                snd = true;
            }
            if fx_of(id, d).is_some_and(|f| f[0] == 1) {
                shot = true;
            }
            Ok(shot && snd)
        })
        .await?;
        if !shot || !snd {
            bail!("после перезагрузки модуля: SHOT {shot}, звук tacz189 {snd} — модуль забыл HELLO");
        }
        println!("30) после перезагрузки модуля: SHOT и звук tacz189:ak47.shoot на месте");
    }
    // уборка
    s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    for sl in (9..45).filter(|&i| i == gslot || i == aslot) {
        s.send(Buf::packet(0x10).i16(sl).i16(-1).take()).await?;
    }
    tokio::time::sleep(Duration::from_millis(300)).await;
    println!("30) оружие: выдача, выстрел, урон, перезарядка, автоогонь — ок; уборка сделана");
    Ok(())
}

/// Шаг 33: сундук (блок 54, окно 5, 63 ячейки).
async fn chest_step(addr: &str) -> Result<()> {
    type Sl = Option<(i16, u8)>;
    async fn read_win(s: &mut Bot, wid: u8) -> Result<(Vec<Sl>, Sl)> {
        let t0 = tokio::time::Instant::now();
        let (mut w, mut cur): (Option<Vec<Sl>>, Option<Sl>) = (None, None);
        while t0.elapsed() < Duration::from_secs(3) && !(w.is_some() && cur.is_some()) {
            let Ok(p) = tokio::time::timeout(Duration::from_millis(500), s.recv()).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x30 => {
                    if r.u8()? == wid {
                        let n = r.i16()?;
                        w = Some((0..n).map(|_| Ok(r.slot()?.map(|i| (i.0, i.1)))).collect::<Result<Vec<_>>>()?);
                        cur = None;
                    }
                }
                0x2F => {
                    if r.i8()? == -1 && r.i16()? == -1 && w.is_some() {
                        cur = Some(r.slot()?.map(|i| (i.0, i.1)));
                    }
                }
                _ => {}
            }
        }
        Ok((w.context("окно не пришло")?, cur.context("курсор не пришёл")?))
    }
    async fn click(s: &mut Bot, wid: u8, slot: i16, mode: u8) -> Result<(Vec<Sl>, Sl)> {
        s.send(Buf::packet(0x0E).u8(wid).i16(slot).u8(0).i16(1).u8(mode).i16(-1).take()).await?;
        read_win(s, wid).await
    }
    /// За ms: пришёл ли пакет окна (0x2D) / чат с текстом.
    async fn seen(s: &mut Bot, ms: u64, id: i32, text: &str) -> Result<bool> {
        let t0 = tokio::time::Instant::now();
        while t0.elapsed() < Duration::from_millis(ms) {
            let left = Duration::from_millis(ms).saturating_sub(t0.elapsed());
            let Ok(p) = tokio::time::timeout(left, s.recv()).await else { break };
            let p = p?;
            let mut r = Reader::new(&p);
            if r.varint()? == id && (text.is_empty() || String::from_utf8_lossy(&p).contains(text)) {
                return Ok(true);
            }
        }
        Ok(false)
    }
    let mut s = Bot::login(addr, "BotS").await?;
    let mut ss = Stats::default();
    let pl = s.wait_for(0x08, &mut ss).await?;
    let mut r = Reader::new(&pl);
    let (x0, y0, z0) = (r.f64()?, r.f64()?, r.f64()?);
    s.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0).f32(0.0).f32(0.0).bool(true).take()).await?;
    let gy = y0 as i32 - 1;
    let c1 = (x0.floor() as i32 + 3, gy + 1, z0.floor() as i32 + 3);
    let c2 = (c1.0 + 1, c1.1, c1.2);
    let mut chest = Buf::default();
    chest.i16(54).u8(1).i16(0).u8(0);
    let place = |c: (i32, i32, i32)| Buf::packet(0x08).position(c.0, c.1 - 1, c.2).u8(1).bytes(&chest.0).u8(8).u8(16).u8(8).take();
    let open = |c: (i32, i32, i32)| Buf::packet(0x08).position(c.0, c.1, c.2).u8(1).i16(-1).u8(8).u8(8).u8(8).take();
    let dig = |c: (i32, i32, i32)| Buf::packet(0x07).i8(0).position(c.0, c.1, c.2).i8(1).take();
    let res: Result<()> = async {
        s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        for i in 9..45i16 {
            s.send(Buf::packet(0x10).i16(i).i16(-1).take()).await?;
        }
        let mut cobble = Buf::default();
        cobble.i16(4).u8(5).i16(0).u8(0);
        s.send(Buf::packet(0x10).i16(9).bytes(&cobble.0).take()).await?;
        s.send(place(c1)).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        s.send(place(c2)).await?;
        if !seen(&mut s, 2000, 0x02, "рядом").await? {
            bail!("сундук: второй сундук вплотную не отклонён (нет сообщения)");
        }
        println!("33) сундуки: второй рядом отказан с сообщением");
        s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
        tokio::time::sleep(Duration::from_millis(400)).await;
        s.send(open(c1)).await?;
        let (w, _) = read_win(&mut s, 5).await.context("ПКМ по блоку 54 — окно сундука не открылось")?;
        if w.len() != 63 || w[27] != Some((4, 5)) {
            bail!("окно сундука: {} ячеек, ячейка 27 {:?} (ждали 63 и булыжник ×5)", w.len(), w[27]);
        }
        click(&mut s, 5, 27, 0).await?;
        let (w, cur) = click(&mut s, 5, 0, 0).await?;
        if w[0] != Some((4, 5)) || w[27].is_some() || cur.is_some() {
            bail!("сундук: после укладки ячейка 0 {:?}, 27 {:?}, курсор {:?}", w[0], w[27], cur);
        }
        // shift-клик: из сундука в игрока (хотбар) и обратно
        let (w, _) = click(&mut s, 5, 0, 1).await?;
        if w[0].is_some() || w[54] != Some((4, 5)) {
            bail!("shift из сундука: ячейка 0 {:?}, хотбар {:?}", w[0], w[54]);
        }
        let (w, _) = click(&mut s, 5, 54, 1).await?;
        if w[0] != Some((4, 5)) || w[54].is_some() {
            bail!("shift в сундук: ячейка 0 {:?}, хотбар {:?}", w[0], w[54]);
        }
        s.send(Buf::packet(0x0D).u8(5).take()).await?;
        read_win(&mut s, 0).await?;
        s.send(open(c1)).await?;
        let (w, _) = read_win(&mut s, 5).await.context("повторное открытие сундука")?;
        if w[0] != Some((4, 5)) {
            bail!("сундук после закрытия и открытия: ячейка 0 {:?} (ждали булыжник ×5)", w[0]);
        }
        click(&mut s, 5, 0, 0).await?;
        let (w, cur) = click(&mut s, 5, 27, 0).await?;
        if w[0].is_some() || w[27] != Some((4, 5)) || cur.is_some() {
            bail!("сундук: после забора ячейка 0 {:?}, 27 {:?}, курсор {:?}", w[0], w[27], cur);
        }
        s.send(Buf::packet(0x0D).u8(5).take()).await?;
        println!("33) сундук: положить, закрыть, открыть (на месте), shift туда-обратно, забрать — ок");
        s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        s.send(dig(c1)).await?;
        tokio::time::sleep(Duration::from_millis(400)).await;
        s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        s.send(open(c1)).await?;
        if seen(&mut s, 1200, 0x2D, "").await? {
            bail!("сундук сломан, а окно открылось");
        }
        println!("33) сундук сломан — окно больше не открывается");
        Ok(())
    }
    .await;
    // уборка: блоки и инвентарь
    s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    s.send(dig(c1)).await?;
    s.send(dig(c2)).await?;
    for i in 9..45i16 {
        s.send(Buf::packet(0x10).i16(i).i16(-1).take()).await?;
    }
    tokio::time::sleep(Duration::from_millis(400)).await;
    println!("33) уборка сделана");
    res
}

async fn ruin_step(addr: &str) -> Result<()> {
    type Sl = Option<(i16, u8)>;
    async fn read_win(s: &mut Bot, wid: u8) -> Result<(Vec<Sl>, Sl)> {
        let t0 = tokio::time::Instant::now();
        let (mut w, mut cur): (Option<Vec<Sl>>, Option<Sl>) = (None, None);
        while t0.elapsed() < Duration::from_secs(5) && !(w.is_some() && cur.is_some()) {
            let Ok(p) = tokio::time::timeout(Duration::from_millis(500), s.recv()).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x30 => {
                    if r.u8()? == wid {
                        let n = r.i16()?;
                        w = Some((0..n).map(|_| Ok(r.slot()?.map(|i| (i.0, i.1)))).collect::<Result<Vec<_>>>()?);
                        cur = None;
                    }
                }
                0x2F => {
                    if r.i8()? == -1 && r.i16()? == -1 && w.is_some() {
                        cur = Some(r.slot()?.map(|i| (i.0, i.1)));
                    }
                }
                0x02 => {
                    if std::env::var("MC189_BOT_DEBUG").is_ok() {
                        println!("  [чат] {}", r.string(32767)?);
                    }
                }
                0x08 if std::env::var("MC189_BOT_DEBUG").is_ok() => {
                    println!("  [позиция сервера] {:.1} {:.1} {:.1}", r.f64()?, r.f64()?, r.f64()?);
                }
                _ => {}
            }
        }
        Ok((w.context("окно не пришло")?, cur.context("курсор не пришёл")?))
    }
    async fn click(s: &mut Bot, slot: i16) -> Result<(Vec<Sl>, Sl)> {
        s.send(Buf::packet(0x0E).u8(5).i16(slot).u8(0).i16(1).u8(0).i16(-1).take()).await?;
        read_win(s, 5).await
    }
    /// Текст первого чат-пакета с подстрокой (или пакета окна 0x2D при needle пустом) за ms.
    async fn chat(s: &mut Bot, ms: u64, needle: &str) -> Result<Option<String>> {
        let t0 = tokio::time::Instant::now();
        while t0.elapsed() < Duration::from_millis(ms) {
            let left = Duration::from_millis(ms).saturating_sub(t0.elapsed());
            let Ok(p) = tokio::time::timeout(left, s.recv()).await else { break };
            let p = p?;
            let mut r = Reader::new(&p);
            let id = r.varint()?;
            let text = String::from_utf8_lossy(&p).to_string();
            if (needle.is_empty() && id == 0x2D) || (!needle.is_empty() && id == 0x02 && text.contains(needle)) {
                return Ok(Some(text));
            }
        }
        Ok(None)
    }
    async fn clear_inv(s: &mut Bot) -> Result<()> {
        s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        for i in 9..45i16 {
            s.send(Buf::packet(0x10).i16(i).i16(-1).take()).await?;
        }
        tokio::time::sleep(Duration::from_millis(300)).await;
        Ok(())
    }
    let mut s = Bot::login(addr, "BotS").await?;
    let mut ss = Stats::default();
    s.wait_for(0x08, &mut ss).await?;
    let mut chest = Buf::default();
    chest.i16(54).u8(1).i16(0).u8(0);
    let place = |c: (i32, i32, i32)| Buf::packet(0x08).position(c.0, c.1 - 1, c.2).u8(1).bytes(&chest.0).u8(8).u8(16).u8(8).take();
    let open = |c: (i32, i32, i32)| Buf::packet(0x08).position(c.0, c.1, c.2).u8(1).i16(-1).u8(8).u8(8).u8(8).take();
    let dig = |c: (i32, i32, i32)| Buf::packet(0x07).i8(0).position(c.0, c.1, c.2).i8(1).take();
    let mut target: Option<(i32, i32, i32)> = None;
    let res: Result<()> = async {
        // руины — в мире планеты (PLANETS-V3, этап 3): /planet tp Гея, потом /ruin tp
        s.send(Buf::packet(0x01).string("/planet tp Гея").take()).await?;
        tokio::time::sleep(Duration::from_millis(2500)).await;
        clear_inv(&mut s).await?;
        s.send(Buf::packet(0x01).string("/ruin tp").take()).await?;
        // координаты в пакетах клиента — относительно окна мира (wy): окно = абсолютный y игрока (из ответа) − y из пакета 0x08
        let (mut rel_y, mut abs_y) = (None, None);
        let t0 = tokio::time::Instant::now();
        while abs_y.is_none() && t0.elapsed() < Duration::from_secs(8) {
            let Ok(p) = tokio::time::timeout(Duration::from_millis(500), s.recv()).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x08 => {
                    // телепорт: подтвердить позицию (иначе сервер не верит нашим координатам окна)
                    let (px, py, pz) = (r.f64()?, r.f64()?, r.f64()?);
                    s.send(Buf::packet(0x06).f64(px).f64(py).f64(pz).f32(0.0).f32(0.0).bool(true).take()).await?;
                    rel_y = Some(py);
                    if std::env::var("MC189_BOT_DEBUG").is_ok() {
                        println!("  [после /ruin tp] {px:.1} {py:.1} {pz:.1}");
                    }
                }
                0x02 => {
                    let text = String::from_utf8_lossy(&p).to_string();
                    if text.contains("Телепорт к руине") {
                        let t = text.split("ты на y ").nth(1).context("в ответе /ruin tp нет y")?;
                        abs_y = t.split(|c: char| !(c.is_ascii_digit() || c == '-')).next().and_then(|v| v.parse::<i32>().ok());
                    }
                }
                _ => {}
            }
        }
        let abs_y = abs_y.context("/ruin tp: нет ответа (нужны права ruins.admin и planet.admin)")?;
        let wy = abs_y - rel_y.context("после /ruin tp не пришёл пакет позиции")?.floor() as i32;
        tokio::time::sleep(Duration::from_millis(1500)).await;
        s.send(Buf::packet(0x01).string("/ruin near").take()).await?;
        let text = chat(&mut s, 5000, "Руина:").await?.context("/ruin near: нет ответа")?;
        let after = text.split("сундук ").nth(1).context("в ответе /ruin near нет сундука")?;
        let n: Vec<i32> = after.split(|c: char| !(c.is_ascii_digit() || c == '-')).filter(|t| !t.is_empty()).take(3).filter_map(|t| t.parse().ok()).collect();
        if n.len() != 3 {
            bail!("не разобрал координаты сундука руины: {after}");
        }
        let c = (n[0], n[1] - wy, n[2]);
        target = Some(c);
        println!("34) руина найдена командой /ruin tp + near, сундук {c:?}");
        s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
        tokio::time::sleep(Duration::from_millis(500)).await;
        // издалека (дальше досягаемости) окно не открывается, лут не раскрывается
        s.send(open((c.0 + 60, c.1, c.2))).await?;
        if chat(&mut s, 800, "").await?.is_some() {
            bail!("сундук открылся с расстояния 60 блоков");
        }
        println!("34) клик издалека не открывает окно");
        // подойти к сундуку (после /ruin tp стоим у края руины, дальше досягаемости)
        s.send(Buf::packet(0x06).f64(c.0 as f64 + 0.5).f64(c.1 as f64 + 1.0).f64(c.2 as f64 + 2.5).f32(0.0).f32(0.0).bool(false).take()).await?;
        tokio::time::sleep(Duration::from_millis(600)).await;
        s.send(open(c)).await?;
        let (w, _) = read_win(&mut s, 5).await.context("сундук руины не открылся")?;
        let before: Vec<Sl> = w[..27].to_vec();
        let stacks = before.iter().flatten().count();
        if w.len() != 63 || stacks < 2 {
            bail!("лут руины: ячеек {}, стопок {stacks} (ждали 63 и не меньше 2)", w.len());
        }
        let k = before.iter().position(|s| s.is_some()).unwrap() as i16;
        click(&mut s, k).await?;
        let (w, cur) = click(&mut s, 27).await?;
        if w[k as usize].is_some() || w[27] != before[k as usize] || cur.is_some() {
            bail!("лут руины: после взятия ячейка {k} {:?}, рюкзак {:?}, курсор {:?}", w[k as usize], w[27], cur);
        }
        println!("34) в сундуке руины {stacks} стопок лута, одна взята");
        s.send(Buf::packet(0x0D).u8(5).take()).await?;
        read_win(&mut s, 0).await?;
        s.send(open(c)).await?;
        let (w, _) = read_win(&mut s, 5).await.context("повторное открытие сундука руины")?;
        for i in 0..27 {
            let want = if i == k as usize { None } else { before[i] };
            if w[i] != want {
                bail!("сундук руины при повторном открытии: ячейка {i} {:?}, ждали {:?} (лут не должен пополняться)", w[i], want);
            }
        }
        s.send(Buf::packet(0x0D).u8(5).take()).await?;
        read_win(&mut s, 0).await?;
        println!("34) повторное открытие: взятой стопки нет, остальное на месте");
        s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        s.send(dig(c)).await?;
        tokio::time::sleep(Duration::from_millis(500)).await;
        s.send(place(c)).await?;
        tokio::time::sleep(Duration::from_millis(500)).await;
        s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        s.send(open(c)).await?;
        let (w, _) = read_win(&mut s, 5).await.context("новый сундук на месте руины не открылся")?;
        if w[..27].iter().any(|s| s.is_some()) {
            bail!("новый сундук на месте сундука руины не пуст: {:?}", &w[..27]);
        }
        s.send(Buf::packet(0x0D).u8(5).take()).await?;
        println!("34) сломали и поставили сундук на том же месте — пусто, лута второй раз нет");
        Ok(())
    }
    .await;
    // уборка: новый сундук и инвентарь (предметы, выпавшие при поломке, бот подбирает — чистим дважды)
    if let Some(c) = target {
        s.send(Buf::packet(0x01).string("/gm 1").take()).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        s.send(dig(c)).await?;
        tokio::time::sleep(Duration::from_millis(1200)).await;
        // руина снова как новая (на боевом сервере это настоящая руина игроков): /ruin reset — сундук и лут заново
        s.send(Buf::packet(0x01).string("/ruin reset").take()).await?;
        let r1 = chat(&mut s, 5000, "Руина ").await?.context("34) /ruin reset: нет ответа")?;
        if res.is_ok() {
            // проверка reset: сундук открывается с лутом; потом ещё reset, чтобы лут не был раскрыт ботом
            s.send(Buf::packet(0x01).string("/gm 0").take()).await?;
            tokio::time::sleep(Duration::from_millis(300)).await;
            s.send(open(c)).await?;
            let (w, _) = read_win(&mut s, 5).await.context("34) после /ruin reset сундук не открылся")?;
            let n = w[..27].iter().flatten().count();
            s.send(Buf::packet(0x0D).u8(5).take()).await?;
            read_win(&mut s, 0).await?;
            if n < 2 {
                bail!("34) после /ruin reset в сундуке {n} стопок (ждали лут): {r1}");
            }
            s.send(Buf::packet(0x01).string("/ruin reset").take()).await?;
            chat(&mut s, 5000, "Руина ").await?.context("34) второй /ruin reset: нет ответа")?;
            println!("34) /ruin reset: сундук на месте, лут новый ({n} стопок); руина возвращена как была");
        }
    }
    clear_inv(&mut s).await?;
    tokio::time::sleep(Duration::from_millis(800)).await;
    clear_inv(&mut s).await?;
    s.send(Buf::packet(0x01).string("/earth").take()).await?;
    tokio::time::sleep(Duration::from_millis(500)).await;
    println!("34) уборка сделана");
    res
}

/// Шаг 38: башня ИИ (docs/TOWERS-DRILL-5G.md §11; только MC189_BOT_RUINS=1; BotT — оператор). Верда, учебная вышка:
/// ZONES и метка вида 5 → /tower tp → у ядра в выживании: урон излучения, INSIDE k ≥ 0.7, надпись «Излучение» →
/// ядро рукой «нужна кирка» → железной киркой «под щитом» → узлы сломаны (жила гаснет 1039 → 1038) → удар: трещина 0x25 →
/// /tower hp 15 → два удара: STATE 5, затем сундук-тайник, ZONES без живой башни, метки без неё, опыт шахтёрства →
/// тайник открывается с лутом. Уборка: тайник сломан, /tower reset (ядро и узлы на месте, ZONES alive 1), инвентарь, /earth.
async fn tower_step(addr: &str) -> Result<()> {
    #[derive(Default)]
    struct Seen {
        tp: Option<(f64, f64, f64)>,
        chats: Vec<(String, i8)>,
        blocks: Vec<((i32, i32, i32), i32)>,
        cracks: Vec<((i32, i32, i32), i8)>,
        /// последние ZONES: (id, core_y, alive)
        zones: Option<Vec<(String, f64, f64, i32, u8)>>,
        /// последняя метка: виды
        marks: Option<Vec<(String, u8)>>,
        states: Vec<(String, f32, u8)>,
        inside: Option<(String, f32)>,
        health: Option<f32>,
        window: Option<(u8, Vec<Option<(i16, u8)>>)>,
    }
    async fn pump(b: &mut Bot, s: &mut Seen, ms: u64, done: impl Fn(&Seen) -> bool) -> Result<bool> {
        let t0 = tokio::time::Instant::now();
        while t0.elapsed() < Duration::from_millis(ms) {
            if done(s) {
                return Ok(true);
            }
            let left = Duration::from_millis(ms).saturating_sub(t0.elapsed()).min(Duration::from_millis(300));
            let Ok(p) = tokio::time::timeout(left, b.recv()).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x08 => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    s.tp = Some((x, y, z));
                    b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                }
                0x02 => {
                    let t = r.string(32767)?;
                    let pos = r.i8().unwrap_or(0);
                    s.chats.push((t, pos));
                }
                0x06 => s.health = Some(r.f32()?),
                0x23 => {
                    let at = r.position()?;
                    s.blocks.push((at, r.varint()?));
                }
                0x25 => {
                    let _e = r.varint()?;
                    let at = r.position()?;
                    s.cracks.push((at, r.i8()?));
                }
                0x30 => {
                    let w = r.u8()?;
                    let n = r.i16()?;
                    let v = (0..n).map(|_| Ok(r.slot()?.map(|i| (i.0, i.1)))).collect::<Result<Vec<_>>>()?;
                    s.window = Some((w, v));
                }
                0x3F => {
                    let ch = r.string(64)?;
                    if ch == "MC189|Zone" {
                        match r.u8()? {
                            0 => {
                                let n = r.u16()?;
                                let mut v = Vec::new();
                                for _ in 0..n {
                                    let id = r.string(64)?;
                                    let _class = r.u8()?;
                                    let (x, z) = (r.f64()?, r.f64()?);
                                    let (_g, cy) = (r.i32()?, r.i32()?);
                                    let _rad = r.f32()?;
                                    v.push((id, x, z, cy, r.u8()?));
                                }
                                if !r.rest().is_empty() {
                                    bail!("ZONES: лишние байты");
                                }
                                s.zones = Some(v);
                            }
                            1 => {
                                let id = r.string(64)?;
                                let hp = r.f32()?;
                                let (_max, left, _all) = (r.f32()?, r.u8()?, r.u8()?);
                                s.states.push((id, hp, left));
                            }
                            2 => {
                                let id = r.string(64)?;
                                s.inside = Some((id, r.f32()?));
                            }
                            op => bail!("MC189|Zone: неизвестная операция {op}"),
                        }
                    } else if ch == "MC189|Ship" && r.u8()? == 11 {
                        let n = r.u16()?;
                        let mut v = Vec::new();
                        for _ in 0..n {
                            let id = r.string(64)?;
                            let _name = r.string(256)?;
                            let _pos = (r.f64()?, r.f64()?, r.f64()?);
                            let (_rad, _rgb, kind) = (r.f32()?, r.i32()?, r.u8()?);
                            let _info = r.string(4096)?;
                            v.push((id, kind));
                        }
                        s.marks = Some(v);
                    }
                }
                _ => {}
            }
        }
        Ok(done(s))
    }
    fn chat_has(s: &Seen, needle: &str) -> bool {
        s.chats.iter().any(|c| c.0.contains(needle))
    }
    fn nums(t: &str, after: &str) -> Option<Vec<i32>> {
        let rest = t.split(after).nth(1)?;
        let v: Vec<i32> = rest.split(|c: char| !(c.is_ascii_digit() || c == '-')).filter(|t| !t.is_empty()).take(3).filter_map(|t| t.parse().ok()).collect();
        (v.len() == 3).then_some(v)
    }
    async fn cmd(b: &mut Bot, text: &str) -> Result<()> {
        b.send(Buf::packet(0x01).string(text).take()).await
    }
    async fn clear_inv(b: &mut Bot, s: &mut Seen) -> Result<()> {
        cmd(b, "/gm 1").await?;
        pump(b, s, 300, |_| false).await?;
        for i in 9..45i16 {
            b.send(Buf::packet(0x10).i16(i).i16(-1).take()).await?;
        }
        pump(b, s, 300, |_| false).await?;
        Ok(())
    }
    let dig = |c: (i32, i32, i32), st: i8| Buf::packet(0x07).i8(st).position(c.0, c.1, c.2).i8(1).take();
    let pos = |x: f64, y: f64, z: f64| Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take();

    let mut b = login_retry(addr, "BotT").await?;
    let mut s = Seen::default();
    pump(&mut b, &mut s, 10000, |s| s.tp.is_some()).await?;
    let mut core_c: Option<(i32, i32, i32)> = None;
    let res: Result<()> = async {
        clear_inv(&mut b, &mut s).await?;
        s.zones = None;
        s.marks = None;
        cmd(&mut b, "/planet tp Верда").await?;
        if !pump(&mut b, &mut s, 15000, |s| s.zones.is_some() && s.marks.is_some()).await? {
            bail!("38) Верда: нет ZONES или меток");
        }
        let zones = s.zones.clone().unwrap();
        if !zones.iter().any(|z| z.4 == 1) {
            bail!("38) ZONES Верды без живой башни: {zones:?}");
        }
        if !s.marks.as_ref().unwrap().iter().any(|m| m.1 == 5) {
            bail!("38) метки Верды без башни (вид 5): {:?}", s.marks);
        }
        println!("38) Верда: ZONES {} (живых {}), метка башни вида 5", zones.len(), zones.iter().filter(|z| z.4 == 1).count());
        s.tp = None;
        s.chats.clear();
        cmd(&mut b, "/tower tp").await?;
        if !pump(&mut b, &mut s, 10000, |s| s.tp.is_some() && chat_has(s, "ты на y")).await? {
            bail!("38) /tower tp: нет ответа (нужны права towers.admin)");
        }
        let line = s.chats.iter().find(|c| c.0.contains("ты на y")).unwrap().0.clone();
        let abs_y: i32 = line.split("ты на y ").nth(1).and_then(|t| t.split(|c: char| !(c.is_ascii_digit() || c == '-')).next()).and_then(|v| v.parse().ok()).context("y в ответе /tower tp")?;
        let wy = abs_y - s.tp.unwrap().1.floor() as i32;
        pump(&mut b, &mut s, 1500, |_| false).await?;
        s.chats.clear();
        cmd(&mut b, "/tower near").await?;
        if !pump(&mut b, &mut s, 5000, |s| chat_has(s, "Башня ИИ:")).await? {
            bail!("38) /tower near: нет ответа");
        }
        let near = s.chats.iter().find(|c| c.0.contains("Башня ИИ:")).unwrap().0.clone();
        let core = nums(&near, "ядро x").context("ядро в /tower near")?;
        let core = (core[0], core[1], core[2]);
        let mut nodes = Vec::new();
        for part in near.split("узел ").skip(1) {
            let v: Vec<i32> = part.split(|c: char| !(c.is_ascii_digit() || c == '-')).filter(|t| !t.is_empty()).take(3).filter_map(|t| t.parse().ok()).collect();
            if v.len() == 3 {
                nodes.push((v[0], v[1], v[2]));
            }
        }
        if nodes.len() != 2 {
            bail!("38) у учебной вышки ждали 2 узла: {near}");
        }
        core_c = Some((core.0, core.1 - wy, core.2));
        let cc = core_c.unwrap();
        let g = core.1 - 2; // плита основания
        println!("38) /tower tp + near: ядро {core:?}, узлы {nodes:?}");
        // в выживание, в проём камеры (внутреннее кольцо)
        let at_core = pos(core.0 as f64 + 3.5, (g + 1 - wy) as f64, core.2 as f64 + 0.5);
        cmd(&mut b, "/gm 0").await?;
        b.send(at_core.clone()).await?;
        let h0 = 20.0f32;
        s.inside = None;
        s.health = None;
        s.chats.clear();
        let t0 = tokio::time::Instant::now();
        let mut ok = false;
        while t0.elapsed() < Duration::from_secs(25) {
            b.send(at_core.clone()).await?;
            pump(&mut b, &mut s, 500, |_| false).await?;
            if s.health.is_some_and(|h| h < h0) && s.inside.as_ref().is_some_and(|i| i.1 >= 0.7) && s.chats.iter().any(|c| c.1 == 2 && c.0.contains("Излучение")) {
                ok = true;
                break;
            }
        }
        if !ok {
            bail!("38) у ядра за 25 с: здоровье {:?}, INSIDE {:?}, надпись излучения {}", s.health, s.inside, s.chats.iter().any(|c| c.0.contains("Излучение")));
        }
        println!("38) излучение: здоровье {:?}, INSIDE k {:.2}, надпись «Излучение»", s.health, s.inside.as_ref().unwrap().1);
        // ядро рукой: блок на месте, «нужна кирка»
        s.blocks.clear();
        s.chats.clear();
        b.send(dig(cc, 0)).await?;
        b.send(dig(cc, 2)).await?;
        if !pump(&mut b, &mut s, 3000, |s| chat_has(s, "нужна кирка") && s.blocks.iter().any(|e| e.0 == cc && e.1 >> 4 == 1037)).await? {
            bail!("38) ядро рукой: ждали «нужна кирка» и 0x23 ядра; чат {:?}", s.chats);
        }
        println!("38) ядро рукой: «нужна кирка», ядро на месте");
        // железная кирка в руку (творческая ячейка) и снова выживание
        cmd(&mut b, "/gm 1").await?;
        pump(&mut b, &mut s, 300, |_| false).await?;
        let mut pick = Buf::default();
        pick.i16(257).u8(1).i16(0).u8(0);
        b.send(Buf::packet(0x10).i16(36).bytes(&pick.0).take()).await?;
        pump(&mut b, &mut s, 300, |_| false).await?;
        cmd(&mut b, "/gm 0").await?;
        pump(&mut b, &mut s, 400, |_| false).await?;
        s.chats.clear();
        b.send(at_core.clone()).await?;
        b.send(dig(cc, 0)).await?;
        tokio::time::sleep(Duration::from_millis(1300)).await;
        b.send(dig(cc, 2)).await?;
        if !pump(&mut b, &mut s, 3000, |s| chat_has(s, "под щитом: узлов осталось 2")).await? {
            bail!("38) ядро киркой при целых узлах: ждали «под щитом: узлов осталось 2»; чат {:?}", s.chats);
        }
        println!("38) ядро под щитом: узлов 2");
        // узлы
        s.blocks.clear();
        for n in &nodes {
            let nc = (n.0, n.1 - wy, n.2);
            let stand = pos(n.0 as f64 + 0.5, (n.1 - 2 - wy) as f64, n.2 as f64 + 1.5);
            b.send(stand.clone()).await?;
            pump(&mut b, &mut s, 300, |_| false).await?;
            // сразу 0 и 2 (подменённый клиент) — узел быстрее клиента не ломается: сервер возвращает его
            s.blocks.clear();
            b.send(dig(nc, 0)).await?;
            b.send(dig(nc, 2)).await?;
            if !pump(&mut b, &mut s, 2000, |s| s.blocks.iter().any(|e| e.0 == nc && e.1 >> 4 == 1036)).await? || s.blocks.iter().any(|e| e.0 == nc && e.1 == 0) {
                bail!("38) узел {n:?} сломан мгновенно (ждали возврат 1036): {:?}", s.blocks.iter().filter(|e| e.0 == nc).collect::<Vec<_>>());
            }
            b.send(dig(nc, 0)).await?;
            tokio::time::sleep(Duration::from_millis(1300)).await;
            b.send(dig(nc, 2)).await?;
            if !pump(&mut b, &mut s, 3000, |s| s.blocks.iter().any(|e| e.0 == nc && e.1 == 0)).await? {
                bail!("38) узел {n:?} не сломан; чат {:?}", s.chats);
            }
        }
        println!("38) узел мгновенно (0 и 2 разом) не ломается, за время кирки — ломается");
        if !pump(&mut b, &mut s, 2000, |s| s.blocks.iter().any(|e| e.1 >> 4 == 1038)).await? {
            bail!("38) жила узла не погасла (нет 0x23 с 1038)");
        }
        println!("38) узлы сломаны, жилы погасли (1039 → 1038)");
        // в режиме приключения ядро не бьётся (блок возвращается, трещины нет)
        cmd(&mut b, "/gm 2").await?;
        pump(&mut b, &mut s, 400, |_| false).await?;
        b.send(at_core.clone()).await?;
        s.cracks.clear();
        s.blocks.clear();
        b.send(dig(cc, 0)).await?;
        tokio::time::sleep(Duration::from_millis(1300)).await;
        b.send(dig(cc, 2)).await?;
        if !pump(&mut b, &mut s, 2000, |s| s.blocks.iter().any(|e| e.0 == cc && e.1 >> 4 == 1037)).await? || s.cracks.iter().any(|c| c.0 == cc && c.1 >= 0) {
            bail!("38) /gm 2: ядро не должно получать урон; трещины {:?}", s.cracks);
        }
        cmd(&mut b, "/gm 0").await?;
        pump(&mut b, &mut s, 400, |_| false).await?;
        println!("38) в приключении (/gm 2) удар по ядру не идёт");
        // удар по ядру: трещина
        b.send(at_core.clone()).await?;
        s.cracks.clear();
        s.states.clear();
        b.send(dig(cc, 0)).await?;
        tokio::time::sleep(Duration::from_millis(1300)).await;
        b.send(dig(cc, 2)).await?;
        if !pump(&mut b, &mut s, 3000, |s| s.cracks.iter().any(|c| c.0 == cc && c.1 >= 0)).await? {
            bail!("38) удар по ядру: нет трещины 0x25; чат {:?}", s.chats);
        }
        println!("38) удар по ядру: трещина {:?}", s.cracks.last());
        // прочность 15 → два удара: 5, потом тайник
        cmd(&mut b, "/tower hp 15").await?;
        pump(&mut b, &mut s, 500, |_| false).await?;
        s.states.clear();
        b.send(dig(cc, 0)).await?;
        tokio::time::sleep(Duration::from_millis(1300)).await;
        b.send(dig(cc, 2)).await?;
        // урон удара — 10 × (1 + (шахтёрство − 1)/100): после опыта за узлы чуть больше 10
        if !pump(&mut b, &mut s, 3000, |s| s.states.iter().any(|e| e.1 > 0.0 && e.1 <= 5.0)).await? {
            bail!("38) после /tower hp 15 и удара ждали STATE ≈5: {:?}", s.states);
        }
        s.blocks.clear();
        s.zones = None;
        s.marks = None;
        s.chats.clear();
        b.send(dig(cc, 0)).await?;
        tokio::time::sleep(Duration::from_millis(1300)).await;
        b.send(dig(cc, 2)).await?;
        let cleared = |s: &Seen| {
            s.blocks.iter().any(|e| e.0 == cc && e.1 >> 4 == 54)
                && s.zones.as_ref().is_some_and(|z| z.iter().all(|e| e.4 == 0))
                && s.marks.as_ref().is_some_and(|m| m.iter().all(|e| e.1 != 5))
                && s.chats.iter().any(|c| c.1 == 2 && c.0.contains("Шахтёрство"))
        };
        if !pump(&mut b, &mut s, 6000, cleared).await? {
            bail!(
                "38) зачистка: сундук {}, ZONES {:?}, метки {:?}, опыт {}",
                s.blocks.iter().any(|e| e.0 == cc && e.1 >> 4 == 54),
                s.zones,
                s.marks,
                s.chats.iter().any(|c| c.0.contains("Шахтёрство"))
            );
        }
        println!("38) ядро снесено: тайник на месте ядра, ZONES без живой башни, метка убрана, опыт шахтёрства");
        // тайник: участник открывает сразу
        s.window = None;
        b.send(Buf::packet(0x08).position(cc.0, cc.1, cc.2).u8(1).i16(-1).u8(8).u8(8).u8(8).take()).await?;
        if !pump(&mut b, &mut s, 4000, |s| s.window.as_ref().is_some_and(|w| w.0 == 5)).await? {
            bail!("38) тайник не открылся; чат {:?}", s.chats);
        }
        let n = s.window.as_ref().unwrap().1[..27].iter().flatten().count();
        if n == 0 {
            bail!("38) тайник пуст");
        }
        b.send(Buf::packet(0x0D).u8(5).take()).await?;
        println!("38) тайник открыт участником: стопок лута {n}");
        // дать «смерти» башни догореть (≈3 с)
        pump(&mut b, &mut s, 3500, |_| false).await?;
        Ok(())
    }
    .await;
    // уборка: тайник сломать, башню заразить снова, инвентарь, на Землю
    let mut clean = Ok(());
    if let Some(cc) = core_c {
        cmd(&mut b, "/gm 1").await?;
        pump(&mut b, &mut s, 300, |_| false).await?;
        b.send(dig(cc, 0)).await?;
        pump(&mut b, &mut s, 800, |_| false).await?;
        s.zones = None;
        s.chats.clear();
        cmd(&mut b, "/tower reset").await?;
        let back = pump(&mut b, &mut s, 5000, |s| s.zones.as_ref().is_some_and(|z| z.iter().any(|e| e.4 == 1)) && s.blocks.iter().any(|e| e.0 == cc && e.1 >> 4 == 1037)).await?;
        if !back && res.is_ok() {
            clean = Err(anyhow::anyhow!("38) /tower reset: башня не ожила; чат {:?}", s.chats));
        } else if back {
            println!("38) /tower reset: ядро и узлы на месте, ZONES alive 1");
        }
    }
    clear_inv(&mut b, &mut s).await?;
    pump(&mut b, &mut s, 800, |_| false).await?;
    clear_inv(&mut b, &mut s).await?;
    cmd(&mut b, "/earth").await?;
    pump(&mut b, &mut s, 500, |_| false).await?;
    println!("38) уборка сделана");
    res?;
    clean
}

// ---------- кватернионы (как ships.rs: (x, y, z, w), нос +Z) ----------

fn q_mul(a: [f64; 4], b: [f64; 4]) -> [f64; 4] {
    [
        a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
        a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
        a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
        a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2],
    ]
}

fn q_rot(q: [f64; 4], v: [f64; 3]) -> [f64; 3] {
    let u = [q[0], q[1], q[2]];
    let cross = |a: [f64; 3], b: [f64; 3]| [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]];
    let t = cross(u, v);
    let t = [2.0 * t[0], 2.0 * t[1], 2.0 * t[2]];
    let c = cross(u, t);
    [v[0] + q[3] * t[0] + c[0], v[1] + q[3] * t[1] + c[1], v[2] + q[3] * t[2] + c[2]]
}

fn q_look(f: [f64; 3]) -> [f64; 4] {
    let yaw = f[0].atan2(f[2]);
    let pitch = -f[1].clamp(-1.0, 1.0).asin();
    q_mul([0.0, (yaw / 2.0).sin(), 0.0, (yaw / 2.0).cos()], [(pitch / 2.0).sin(), 0.0, 0.0, (pitch / 2.0).cos()])
}

/// Угол между поворотами, градусы.
fn q_angle(a: [f64; 4], b: [f64; 4]) -> f64 {
    let d = (a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]).abs().min(1.0);
    2.0 * d.acos().to_degrees()
}

fn q_slerp(a: [f64; 4], b: [f64; 4], t: f64) -> [f64; 4] {
    let mut d = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3];
    let mut b = b;
    if d < 0.0 {
        d = -d;
        b = [-b[0], -b[1], -b[2], -b[3]];
    }
    let (ka, kb) = if d > 0.9995 {
        (1.0 - t, t)
    } else {
        let th = d.acos();
        ((th * (1.0 - t)).sin() / th.sin(), (th * t).sin() / th.sin())
    };
    let q = [a[0] * ka + b[0] * kb, a[1] * ka + b[1] * kb, a[2] * ka + b[2] * kb, a[3] * ka + b[3] * kb];
    let n = (q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]).sqrt();
    [q[0] / n, q[1] / n, q[2] / n, q[3] / n]
}

/// Шаг 39: бур корабля (docs/TOWERS-DRILL-5G.md §11; только MC189_BOT_RUINS=1 — режет настоящие астероиды; BotW —
/// оператор). /space → /rock tp → /rock near (порода и руда) → /ship give, /ship utility drill (команда игрока), /ship call,
/// BOARD → START, STATS, DRILL_INFO (1, 32, 50) → поворот к породе шагами ≤ 10° (POSE каждые 100 мс) → DRILL каждые 250 мс →
/// состояние 1 и трещина 0x25 → 0x23 воздух на месте породы, в рюкзаке ничего → поворот к руде → воздух, добыча в рюкзаке,
/// «Шахтёрство» → рюкзак полон: следующая руда — DRILL 3 → WARP: DRILL 5 и WARP_CHARGE (варп отменён) → блок породы,
/// поставленный руками перед носом → DRILL 4 «Тут строили». Уборка: поставленный блок, корабль, инвентарь, /earth.
async fn drill_step(addr: &str) -> Result<()> {
    const HALF_Z: f64 = 6.613; // corabll: половина длины (mc189_ships.txt)
    #[derive(Default)]
    struct Seen {
        tp: Option<(f64, f64, f64)>,
        chats: Vec<(String, i8)>,
        /// 0x23: (блок окна клиента, состояние, сумма предметов в рюкзаке в этот момент)
        blocks: Vec<((i32, i32, i32), i32, u32)>,
        cracks: Vec<((i32, i32, i32), i8)>,
        ship: Vec<(u8, Vec<u8>)>,
        /// сумма предметов в окне 0 (последний 0x30)
        inv: u32,
        inv_msgs: u32,
        pose: Option<Vec<u8>>,
        pose_at: Option<tokio::time::Instant>,
        drill: Option<Vec<u8>>,
        drill_at: Option<tokio::time::Instant>,
    }
    async fn pump(b: &mut Bot, s: &mut Seen, ms: u64, done: impl Fn(&Seen) -> bool) -> Result<bool> {
        let t0 = tokio::time::Instant::now();
        while t0.elapsed() < Duration::from_millis(ms) {
            if done(s) {
                return Ok(true);
            }
            if let Some(p) = s.pose.clone() {
                if s.pose_at.map_or(true, |t| t.elapsed() >= Duration::from_millis(100)) {
                    b.send(p).await?;
                    s.pose_at = Some(tokio::time::Instant::now());
                }
            }
            if let Some(p) = s.drill.clone() {
                if s.drill_at.map_or(true, |t| t.elapsed() >= Duration::from_millis(250)) {
                    b.send(p).await?;
                    s.drill_at = Some(tokio::time::Instant::now());
                }
            }
            let left = Duration::from_millis(ms).saturating_sub(t0.elapsed()).min(Duration::from_millis(50));
            let Ok(p) = tokio::time::timeout(left, b.recv()).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x08 => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    let (yaw, pitch) = (r.f32()?, r.f32()?);
                    s.tp = Some((x, y, z));
                    // взгляд — как прислал сервер (по нему /ship call ставит корабль)
                    b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(yaw).f32(pitch).bool(true).take()).await?;
                }
                0x02 => {
                    let t = r.string(32767)?;
                    let pos = r.i8().unwrap_or(0);
                    s.chats.push((t, pos));
                }
                0x23 => {
                    let at = r.position()?;
                    s.blocks.push((at, r.varint()?, s.inv));
                }
                0x25 => {
                    let _e = r.varint()?;
                    let at = r.position()?;
                    s.cracks.push((at, r.i8()?));
                }
                0x30 => {
                    if r.u8()? == 0 {
                        let n = r.i16()?;
                        let mut total = 0u32;
                        for _ in 0..n {
                            if let Some(it) = r.slot()? {
                                total += it.1 as u32;
                            }
                        }
                        s.inv = total;
                        s.inv_msgs += 1;
                    }
                }
                0x3F => {
                    let ch = r.string(64)?;
                    let d = r.rest();
                    if ch == "MC189|Ship" && !d.is_empty() {
                        s.ship.push((d[0], d[1..].to_vec()));
                    }
                }
                _ => {}
            }
        }
        Ok(done(s))
    }
    fn chat_has(s: &Seen, needle: &str) -> bool {
        s.chats.iter().any(|c| c.0.contains(needle))
    }
    fn nums(t: &str, after: &str) -> Option<(i32, i32, i32)> {
        let rest = t.split(after).nth(1)?;
        let v: Vec<i32> = rest.split(|c: char| !(c.is_ascii_digit() || c == '-')).filter(|t| !t.is_empty()).take(3).filter_map(|t| t.parse().ok()).collect();
        (v.len() == 3).then(|| (v[0], v[1], v[2]))
    }
    /// DRILL (14): состояние, цель, прогресс, причина.
    fn drill_states(s: &Seen) -> Vec<(u8, (i32, i32, i32), f32, String)> {
        s.ship
            .iter()
            .filter(|e| e.0 == 14)
            .filter_map(|e| {
                let mut r = Reader::new(&e.1);
                Some((r.u8().ok()?, (r.i32().ok()?, r.i32().ok()?, r.i32().ok()?), r.f32().ok()?, r.string(256).ok()?))
            })
            .collect()
    }
    async fn cmd(b: &mut Bot, text: &str) -> Result<()> {
        b.send(Buf::packet(0x01).string(text).take()).await
    }
    fn pose_pkt(p: [f64; 3], q: [f64; 4]) -> Vec<u8> {
        Buf::packet(0x17).string("MC189|ShipC").u8(1).f64(p[0]).f64(p[1]).f64(p[2]).f32(q[0] as f32).f32(q[1] as f32).f32(q[2] as f32).f32(q[3] as f32).take()
    }
    fn drill_pkt(on: bool) -> Vec<u8> {
        Buf::packet(0x17).string("MC189|ShipC").u8(6).u8(on as u8).f32(0.0).f32(0.0).f32(1.0).take()
    }
    /// Повернуть корабль (на месте p) носом на блок t шагами ≤ 10° (поза каждые 100 мс); возвращает новый поворот.
    async fn aim(b: &mut Bot, s: &mut Seen, p: [f64; 3], q: [f64; 4], t: (i32, i32, i32)) -> Result<[f64; 4]> {
        let d = [t.0 as f64 + 0.5 - p[0], t.1 as f64 + 0.5 - p[1], t.2 as f64 + 0.5 - p[2]];
        let l = (d[0] * d[0] + d[1] * d[1] + d[2] * d[2]).sqrt();
        let want = q_look([d[0] / l, d[1] / l, d[2] / l]);
        let steps = (q_angle(q, want) / 9.0).ceil().max(1.0) as usize;
        let mut cur = q;
        for i in 1..=steps {
            cur = q_slerp(q, want, i as f64 / steps as f64);
            s.pose = Some(pose_pkt(p, cur));
            s.pose_at = None;
            pump(b, s, 100, |_| false).await?;
        }
        pump(b, s, 300, |_| false).await?;
        Ok(cur)
    }
    async fn clear_inv(b: &mut Bot, s: &mut Seen) -> Result<()> {
        cmd(b, "/gm 1").await?;
        pump(b, s, 300, |_| false).await?;
        for i in 9..45i16 {
            b.send(Buf::packet(0x10).i16(i).i16(-1).take()).await?;
        }
        pump(b, s, 300, |_| false).await?;
        Ok(())
    }

    let mut b = login_retry(addr, "BotW").await?;
    let mut s = Seen::default();
    pump(&mut b, &mut s, 10000, |s| s.tp.is_some()).await?;
    let ship_id: std::cell::Cell<Option<i32>> = std::cell::Cell::new(None);
    let placed: std::cell::Cell<Option<(i32, i32, i32)>> = std::cell::Cell::new(None);
    let mut wy = 0;
    let res: Result<()> = async {
        clear_inv(&mut b, &mut s).await?;
        cmd(&mut b, "/space").await?;
        pump(&mut b, &mut s, 1500, |_| false).await?;
        s.tp = None;
        s.chats.clear();
        cmd(&mut b, "/rock tp").await?;
        if !pump(&mut b, &mut s, 15000, |s| s.tp.is_some() && chat_has(s, "ты на y")).await? {
            bail!("39) /rock tp: нет ответа; чат {:?}", s.chats);
        }
        let line = s.chats.iter().find(|c| c.0.contains("ты на y")).unwrap().0.clone();
        let abs_y: i32 = line.split("ты на y ").nth(1).and_then(|t| t.split(|c: char| !(c.is_ascii_digit() || c == '-')).next()).and_then(|v| v.parse().ok()).context("y в ответе /rock tp")?;
        wy = abs_y - s.tp.unwrap().1.floor() as i32;
        pump(&mut b, &mut s, 1000, |_| false).await?;
        s.chats.clear();
        cmd(&mut b, "/rock near").await?;
        if !pump(&mut b, &mut s, 10000, |s| chat_has(s, "Астероид:")).await? {
            bail!("39) /rock near: нет ответа");
        }
        let near = s.chats.iter().find(|c| c.0.contains("Астероид:")).unwrap().0.clone();
        let rock = nums(&near, "порода ").context("39) /rock near без открытой породы")?;
        let ore = nums(&near, "руда ").context("39) /rock near без руды")?;
        println!("39) /rock tp + near: {}", near.trim_start_matches("§7"));
        // корабль игрока с буром: выдать, отсек — бур (команда игрока), вызвать, сесть
        cmd(&mut b, "/gm 0").await?;
        s.chats.clear();
        cmd(&mut b, "/ship give BotW").await?;
        if !pump(&mut b, &mut s, 5000, |s| chat_has(s, "выдан корабль")).await? {
            bail!("39) нет ответа /ship give");
        }
        let m = s.chats.iter().find(|c| c.0.contains("выдан корабль")).unwrap().0.clone();
        let id: i32 = m.split("id ").nth(1).map(|t| t.chars().take_while(|c| c.is_ascii_digit()).collect::<String>()).and_then(|v| v.parse().ok()).context("id корабля")?;
        ship_id.set(Some(id));
        cmd(&mut b, &format!("/ship utility drill {id}")).await?;
        if !pump(&mut b, &mut s, 5000, |s| chat_has(s, "в отсеке — Бур")).await? {
            bail!("39) /ship utility drill: нет ответа; чат {:?}", s.chats);
        }
        cmd(&mut b, &format!("/ship call {id}")).await?;
        pump(&mut b, &mut s, 600, |_| false).await?;
        s.ship.clear();
        b.send(Buf::packet(0x17).string("MC189|ShipC").u8(2).i32(id).take()).await?;
        let has = |s: &Seen, op: u8| s.ship.iter().any(|e| e.0 == op);
        if !pump(&mut b, &mut s, 8000, |s| has(s, 3) && has(s, 6) && has(s, 13)).await? {
            bail!("39) посадка: START/STATS/DRILL_INFO не пришли ({:?})", s.ship.iter().map(|e| e.0).collect::<Vec<_>>());
        }
        let start = s.ship.iter().find(|e| e.0 == 3).unwrap().1.clone();
        let mut r = Reader::new(&start[4..]);
        let p0 = [r.f64()?, r.f64()?, r.f64()?];
        let mut q = [r.f32()? as f64, r.f32()? as f64, r.f32()? as f64, r.f32()? as f64];
        let info = s.ship.iter().find(|e| e.0 == 13).unwrap().1.clone();
        let mut r = Reader::new(&info);
        let (hd, rng, cone) = (r.u8()?, r.f32()?, r.f32()?);
        if hd != 1 || rng != 32.0 || cone != 50.0 {
            bail!("39) DRILL_INFO: ждали (1, 32, 50), пришло ({hd}, {rng}, {cone})");
        }
        // STATS раньше DRILL_INFO (старый клиент 13 пропускает)
        let (i6, i13) = (s.ship.iter().position(|e| e.0 == 6).unwrap(), s.ship.iter().position(|e| e.0 == 13).unwrap());
        if i6 > i13 {
            bail!("39) DRILL_INFO пришёл раньше STATS");
        }
        println!("39) корабль {id}: /ship utility drill, посадка: START, STATS, DRILL_INFO (1, 32, 50)");
        s.pose = Some(pose_pkt(p0, q));
        let cl = |c: (i32, i32, i32)| (c.0, c.1 - wy, c.2);

        // A. порода: режется, исчезает, в рюкзак ничего
        q = aim(&mut b, &mut s, p0, q, rock).await?;
        s.ship.clear();
        s.blocks.clear();
        s.cracks.clear();
        s.drill = Some(drill_pkt(true));
        s.drill_at = None;
        let rock_cut = |s: &Seen| -> Option<((i32, i32, i32), u32)> {
            let st = drill_states(s);
            s.blocks.iter().filter(|e| e.1 == 0).find_map(|e| {
                let w = (e.0 .0, e.0 .1 + wy, e.0 .2);
                st.iter().any(|d| d.0 == 1 && d.1 == w && d.3.contains("стероид")).then_some((w, e.2))
            })
        };
        if !pump(&mut b, &mut s, 20000, |s| rock_cut(s).is_some()).await? {
            bail!("39) порода не срезана за 20 с; DRILL {:?}", drill_states(&s).iter().rev().take(3).collect::<Vec<_>>());
        }
        let (cut, inv_then) = rock_cut(&s).unwrap();
        if !drill_states(&s).iter().any(|d| d.0 == 1) || s.cracks.is_empty() {
            bail!("39) нет состояния 1 или трещины 0x25 (трещин {})", s.cracks.len());
        }
        pump(&mut b, &mut s, 500, |_| false).await?;
        if s.inv != inv_then {
            bail!("39) порода дала добычу: рюкзак {inv_then} → {}", s.inv);
        }
        println!("39) порода {cut:?} срезана буром: состояние 1, трещины {}, в рюкзаке ничего не прибавилось", s.cracks.len());

        // B. руда: в рюкзак, опыт шахтёрства
        q = aim(&mut b, &mut s, p0, q, ore).await?;
        s.chats.clear();
        let inv0 = s.inv;
        let ore_c = cl(ore);
        if !pump(&mut b, &mut s, 30000, |s| s.blocks.iter().any(|e| e.0 == ore_c && e.1 == 0) && s.inv > inv0 && s.chats.iter().any(|c| c.1 == 2 && c.0.contains("Шахтёрство"))).await? {
            bail!(
                "39) руда {ore:?}: воздух {}, рюкзак {inv0} → {}, опыт {}; DRILL {:?}",
                s.blocks.iter().any(|e| e.0 == ore_c && e.1 == 0),
                s.inv,
                chat_has(&s, "Шахтёрство"),
                drill_states(&s).iter().rev().take(3).collect::<Vec<_>>()
            );
        }
        println!("39) руда {ore:?} добыта: рюкзак {inv0} → {}, «Шахтёрство»", s.inv);

        // C. рюкзак полон → следующая руда: DRILL 3
        s.drill = None;
        b.send(drill_pkt(false)).await?;
        cmd(&mut b, "/gm 1").await?;
        pump(&mut b, &mut s, 300, |_| false).await?;
        let mut stone = Buf::default();
        stone.i16(1).u8(64).i16(0).u8(0);
        for i in 9..45i16 {
            b.send(Buf::packet(0x10).i16(i).bytes(&stone.0).take()).await?;
        }
        pump(&mut b, &mut s, 400, |_| false).await?;
        cmd(&mut b, "/gm 0").await?;
        s.chats.clear();
        cmd(&mut b, "/rock near").await?;
        if !pump(&mut b, &mut s, 10000, |s| chat_has(s, "Астероид:")).await? {
            bail!("39) /rock near (2): нет ответа");
        }
        let near2 = s.chats.iter().find(|c| c.0.contains("Астероид:")).unwrap().0.clone();
        let ore2 = nums(&near2, "руда ").context("39) вторая руда")?;
        q = aim(&mut b, &mut s, p0, q, ore2).await?;
        s.ship.clear();
        s.drill = Some(drill_pkt(true));
        s.drill_at = None;
        if !pump(&mut b, &mut s, 30000, |s| drill_states(s).iter().any(|d| d.0 == 3)).await? {
            bail!("39) рюкзак полон: нет DRILL 3; {:?}", drill_states(&s).iter().rev().take(3).collect::<Vec<_>>());
        }
        let full = drill_states(&s).into_iter().find(|d| d.0 == 3).unwrap();
        println!("39) рюкзак полон: DRILL 3 «{}» у руды {:?}", full.3, full.1);

        // D. варп: зарядка гасит бур (DRILL 5), затем отмена
        s.ship.clear();
        b.send(Buf::packet(0x17).string("MC189|ShipC").u8(4).take()).await?;
        if !pump(&mut b, &mut s, 5000, |s| has(s, 8) && drill_states(s).iter().any(|d| d.0 == 5)).await? {
            bail!("39) WARP: WARP_CHARGE {} / DRILL 5 {:?}", has(&s, 8), drill_states(&s));
        }
        let five = drill_states(&s).into_iter().find(|d| d.0 == 5).unwrap();
        b.send(Buf::packet(0x17).string("MC189|ShipC").u8(4).take()).await?;
        if !pump(&mut b, &mut s, 3000, |s| has(s, 9)).await? {
            bail!("39) варп не отменён");
        }
        pump(&mut b, &mut s, 500, |_| false).await?;
        println!("39) варп: WARP_CHARGE и DRILL 5 «{}», варп отменён", five.3);

        // E. блок породы, поставленный руками перед носом: «Тут строили»
        cmd(&mut b, "/gm 1").await?;
        pump(&mut b, &mut s, 300, |_| false).await?;
        let f = q_rot(q, [0.0, 0.0, 1.0]);
        let at = [p0[0] + f[0] * (HALF_Z + 2.0), p0[1] + f[1] * (HALF_Z + 2.0), p0[2] + f[2] * (HALF_Z + 2.0)];
        let pb = (at[0].floor() as i32, at[1].floor() as i32, at[2].floor() as i32);
        s.blocks.clear();
        s.ship.clear();
        b.send(Buf::packet(0x08).position(pb.0, pb.1 - 1 - wy, pb.2).u8(1).i16(200).u8(1).i16(0).u8(0).u8(8).u8(16).u8(8).take()).await?;
        if !pump(&mut b, &mut s, 3000, |s| s.blocks.iter().any(|e| e.0 == cl(pb) && e.1 >> 4 == 200)).await? {
            bail!("39) блок породы перед носом не встал ({pb:?})");
        }
        placed.set(Some(pb));
        if !pump(&mut b, &mut s, 5000, |s| drill_states(s).iter().any(|d| d.0 == 4 && d.3.contains("Тут строили"))).await? {
            bail!("39) блок руками: нет DRILL 4 «Тут строили»; {:?}", drill_states(&s).iter().rev().take(3).collect::<Vec<_>>());
        }
        if !s.blocks.iter().any(|e| e.0 == cl(pb) && e.1 >> 4 == 200) {
            bail!("39) бур срезал блок, поставленный руками");
        }
        println!("39) блок породы руками перед носом {pb:?}: DRILL 4 «Тут строили», блок цел");
        Ok(())
    }
    .await;
    // уборка: бур выкл, выйти, поставленный блок, инвентарь, корабль, на Землю
    s.drill = None;
    s.pose = None;
    let _ = b.send(drill_pkt(false)).await;
    let _ = b.send(Buf::packet(0x17).string("MC189|ShipC").u8(3).take()).await;
    pump(&mut b, &mut s, 600, |_| false).await?;
    if let Some(pb) = placed.get() {
        cmd(&mut b, "/gm 1").await?;
        pump(&mut b, &mut s, 300, |_| false).await?;
        b.send(Buf::packet(0x07).i8(0).position(pb.0, pb.1 - wy, pb.2).i8(1).take()).await?;
        pump(&mut b, &mut s, 500, |_| false).await?;
    }
    clear_inv(&mut b, &mut s).await?;
    if let Some(id) = ship_id.get() {
        cmd(&mut b, &format!("/ship remove {id}")).await?;
        pump(&mut b, &mut s, 400, |_| false).await?;
    }
    cmd(&mut b, "/earth").await?;
    pump(&mut b, &mut s, 500, |_| false).await?;
    println!("39) уборка сделана (срезанные буром блоки астероида не возвращаются)");
    res
}


/// Шаг 40 (--planet-load): высокий клиент (Hi 3, дальность 16 и по вертикали 16) в мире Верды — то, на что жаловался
/// игрок 9 дек: «территория не прогружается», «корабль стопит и выкидывает», «пропадают чанки».
/// 1) /planet tp Верда: первый пакет — сразу (раньше 12–15 с тишины), весь вид 33×33 — за немного секунд;
/// 2) полёт корабля 30 б/с у поверхности и на высоте 800: ни одного отката (CORRECT), новые столбцы успевают;
/// 3) /tp в том же окне: без MC189|Win (Win выбрасывал у клиента очередь — дыры навсегда).
async fn planet_load_step(addr: &str) -> Result<()> {
    use std::collections::HashSet;
    #[derive(Default)]
    struct S {
        cols: HashSet<(i32, i32)>,
        col_n: usize,
        secs: usize,
        wins: usize,
        corrects: usize,
        tp: Option<(f64, f64, f64)>,
        chat: Vec<String>,
        ship: Vec<(u8, Vec<u8>)>,
        wy: i32,
        last: Option<tokio::time::Instant>,
        max_gap: Duration,
    }
    async fn pump(b: &mut Bot, s: &mut S, ms: u64, done: &dyn Fn(&S) -> bool) -> Result<bool> {
        let t0 = tokio::time::Instant::now();
        while t0.elapsed() < Duration::from_millis(ms) {
            if done(s) {
                return Ok(true);
            }
            let left = Duration::from_millis(ms).saturating_sub(t0.elapsed()).min(Duration::from_millis(100));
            let Ok(p) = tokio::time::timeout(left, b.recv()).await else { continue };
            let p = p?;
            let now = tokio::time::Instant::now();
            if let Some(l) = s.last {
                s.max_gap = s.max_gap.max(now - l);
            }
            s.last = Some(now);
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x00 => {
                    let id = r.varint()?;
                    b.send(Buf::packet(0x00).varint(id).take()).await?;
                }
                0x08 => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                    s.tp = Some((x, y, z));
                }
                0x02 => s.chat.push(r.string(32767)?),
                0x3F => {
                    let ch = r.string(64)?;
                    let d = r.rest();
                    match ch.as_str() {
                        "MC189|Win" if d.len() >= 4 => {
                            s.wy = i32::from_be_bytes(d[0..4].try_into()?);
                            s.wins += 1;
                            s.cols.clear();
                        }
                        "MC189|Shift" if d.len() >= 8 => {
                            s.wy = i32::from_be_bytes(d[4..8].try_into()?);
                            b.send(Buf::packet(0x17).string("MC189|Ack").i32(s.wy).take()).await?;
                        }
                        "MC189|Col" => {
                            s.cols.insert((i32::from_be_bytes(d[0..4].try_into()?), i32::from_be_bytes(d[4..8].try_into()?)));
                            s.col_n += 1;
                            s.secs += d[8] as usize;
                        }
                        "MC189|Sec" => s.secs += d[8] as usize,
                        "MC189|Unl" => {
                            s.cols.remove(&(i32::from_be_bytes(d[0..4].try_into()?), i32::from_be_bytes(d[4..8].try_into()?)));
                        }
                        "MC189|Ship" if !d.is_empty() => {
                            if d[0] == 5 {
                                s.corrects += 1;
                            }
                            s.ship.push((d[0], d[1..].to_vec()));
                        }
                        _ => {}
                    }
                }
                _ => {}
            }
        }
        Ok(done(s))
    }
    fn ring(c: (i32, i32), vd: i32) -> impl Iterator<Item = (i32, i32)> {
        (-vd..=vd).flat_map(move |dx| (-vd..=vd).map(move |dz| (c.0 + dx, c.1 + dz)))
    }
    let tag = "40)";
    tokio::time::sleep(Duration::from_millis(300)).await;
    let mut b = login_retry(addr, "BotW").await?;
    let mut s = S::default();
    b.send(Buf::packet(0x15).string("ru_RU").i8(16).i8(0).bool(true).u8(0x7F).take()).await?;
    pump(&mut b, &mut s, 15000, &|s| s.tp.is_some()).await?;
    b.send(Buf::packet(0x17).string("MC189|Hi").i32(3).i32(16).take()).await?;
    pump(&mut b, &mut s, 3000, &|s| s.wins > 0).await?;
    pump(&mut b, &mut s, 1500, &|_| false).await?;
    let sid: std::cell::Cell<Option<i32>> = std::cell::Cell::new(None);
    let res: Result<()> = async {
        let mut fails: Vec<String> = Vec::new();
        // ---- 1. вход в мир Верды ----
        s.tp = None;
        s.wins = 0;
        s.last = None;
        let t0 = tokio::time::Instant::now();
        b.send(Buf::packet(0x01).string("/planet tp Верда").take()).await?;
        pump(&mut b, &mut s, 15000, &|s| s.tp.is_some()).await?;
        let first = t0.elapsed();
        let (x, cy, z) = s.tp.context("нет позиции после /planet tp")?;
        let c0 = ((x.floor() as i32) >> 4, (z.floor() as i32) >> 4);
        let all = |s: &S| ring(c0, 16).all(|c| s.cols.contains(&c));
        let near = |s: &S| ring(c0, 4).all(|c| s.cols.contains(&c));
        pump(&mut b, &mut s, 30000, &near).await?;
        let t_near = t0.elapsed();
        s.max_gap = Duration::ZERO;
        let ok = pump(&mut b, &mut s, 30000, &all).await?;
        let t_all = t0.elapsed();
        println!(
            "{tag} /planet tp Верда: позиция через {} мс, ближние 9×9 через {} мс, весь вид 33×33 через {} мс ({} Col, {} секций), \
             наибольшая пауза между пакетами {} мс, мировой Y {:.0}",
            first.as_millis(), t_near.as_millis(), t_all.as_millis(), s.col_n, s.secs, s.max_gap.as_millis(), cy + s.wy as f64
        );
        if !ok {
            bail!("{tag} за 30 с пришли не все столбцы вида: {} из 1089", ring(c0, 16).filter(|c| s.cols.contains(c)).count());
        }
        if first > Duration::from_millis(1500) || t_near > Duration::from_secs(5) {
            fails.push("вход слишком долгий".to_string());
        }
        // ---- 2. полёт корабля ----
        b.send(Buf::packet(0x01).string("/ship give BotW").take()).await?;
        pump(&mut b, &mut s, 10000, &|s| s.chat.iter().any(|c| c.contains("выдан корабль"))).await?;
        let t = s.chat.iter().find(|c| c.contains("выдан корабль")).cloned().context("нет ответа /ship give")?;
        let id: i32 = t.split("id ").nth(1).context("ответ без id")?.chars().take_while(|c| c.is_ascii_digit()).collect::<String>().parse()?;
        sid.set(Some(id));
        b.send(Buf::packet(0x01).string(&format!("/ship call {id}")).take()).await?;
        pump(&mut b, &mut s, 400, &|_| false).await?;
        s.ship.clear();
        b.send(Buf::packet(0x17).string("MC189|ShipC").u8(2).i32(id).take()).await?;
        if !pump(&mut b, &mut s, 10000, &|s| s.ship.iter().any(|e| e.0 == 3)).await? {
            bail!("{tag} нет START корабля {id}");
        }
        let st = s.ship.iter().find(|e| e.0 == 3).unwrap().1.clone();
        let mut rd = Reader::new(&st[4..]);
        let mut p = [rd.f64()?, rd.f64()?, rd.f64()?];
        let q = [rd.f32()?, rd.f32()?, rd.f32()?, rd.f32()?];
        let pose = |p: [f64; 3]| Buf::packet(0x17).string("MC189|ShipC").u8(1).f64(p[0]).f64(p[1]).f64(p[2]).f32(q[0]).f32(q[1]).f32(q[2]).f32(q[3]).take();
        // фазы: (название, тиков, шаг за тик по x, по y)
        let surf = p[1];
        let phases: [(&str, usize, f64, f64); 4] =
            [("у поверхности +X", 200, 1.5, 0.0), ("подъём до ~800", (800.0 - surf).max(0.0) as usize / 2 + 1, 0.0, 2.0), ("на высоте 800 +X", 200, 1.5, 0.0), ("спуск", 150, 0.0, -2.0)];
        let mut total_c = 0;
        for (name, ticks, dx, dy) in phases {
            s.corrects = 0;
            let (c_before, t_ph) = (s.col_n, tokio::time::Instant::now());
            let mut lag = 0usize;
            for i in 0..ticks {
                let tk = tokio::time::Instant::now();
                p[0] += dx;
                p[1] += dy;
                b.send(pose(p)).await?;
                let left = Duration::from_millis(50).saturating_sub(tk.elapsed()).as_millis() as u64;
                pump(&mut b, &mut s, left.max(1), &|_| false).await?;
                if let Some(c) = s.ship.iter().rev().find(|e| e.0 == 5).map(|e| e.1.clone()) {
                    s.ship.clear();
                    let mut rd = Reader::new(&c);
                    p = [rd.f64()?, rd.f64()?, rd.f64()?]; // откат — как клиент
                }
                if i % 20 == 19 {
                    // ближние 5×5 вокруг корабля должны быть у клиента
                    let cc = ((p[0].floor() as i32) >> 4, (p[2].floor() as i32) >> 4);
                    lag += ring(cc, 2).filter(|c| !s.cols.contains(c)).count();
                }
            }
            total_c += s.corrects;
            println!(
                "{tag} полёт «{name}»: {ticks} тиков за {} мс, откатов {}, новых столбцов {}, недостающих ближних (5×5, раз в секунду) {lag}, y {:.0}",
                t_ph.elapsed().as_millis(), s.corrects, s.col_n - c_before, p[1]
            );
            if lag > 0 {
                fails.push(format!("«{name}»: столбцы вокруг корабля не успевают"));
            }
        }
        if total_c > 0 {
            fails.push(format!("откатов корабля за полёт: {total_c}"));
        }
        if s.chat.iter().any(|c| c.contains("автовыход")) {
            fails.push("пилота выкинуло из корабля".to_string());
        }
        // выход из корабля
        b.send(Buf::packet(0x17).string("MC189|ShipC").u8(3).take()).await?;
        pump(&mut b, &mut s, 2000, &|_| false).await?;
        // ---- 3. /tp в том же окне ----
        let wins = s.wins;
        s.tp = None;
        let (cx, cz) = (p[0] + 40.0, p[2]);
        b.send(Buf::packet(0x01).string(&format!("/tp {cx:.1} {:.1} {cz:.1}", p[1] + 30.0)).take()).await?;
        pump(&mut b, &mut s, 5000, &|s| s.tp.is_some()).await?;
        pump(&mut b, &mut s, 1000, &|_| false).await?;
        println!("{tag} /tp рядом в том же окне: позиция {}, MC189|Win {}", s.tp.is_some(), s.wins - wins);
        if s.tp.is_none() || s.wins != wins {
            fails.push("телепорт в том же окне прислал Win (или не прислал позицию)".to_string());
        }
        if !fails.is_empty() {
            bail!("{tag} {}", fails.join("; "));
        }
        Ok(())
    }
    .await;
    if let Some(id) = sid.get() {
        let _ = b.send(Buf::packet(0x01).string(&format!("/ship remove {id}")).take()).await;
        let _ = pump(&mut b, &mut s, 500, &|_| false).await;
    }
    let _ = b.send(Buf::packet(0x01).string("/hub").take()).await;
    let _ = pump(&mut b, &mut s, 500, &|_| false).await;
    res
}

/// Режим бота «SAO: Bullet Ascension» (docs/SAO-MODE.md §8): флаг `--sao` или MC189_BOT_MODE=sao (полный прогон).
fn bot_sao() -> bool {
    std::env::var("MC189_BOT_MODE").is_ok_and(|v| v.eq_ignore_ascii_case("sao")) || std::env::args().any(|a| a == "--sao")
}

/// Каналы космоса, которых в sao быть не должно (SAO-5).
const SAO_FORBIDDEN: [&str; 5] = ["MC189|Bodies", "MC189|Rocks", "MC189|Planet", "MC189|Zone", "MC189|Ship"];

/// Пакеты бота в шаге SAO: следит за запрещёнными каналами и сменой мира.
struct SaoSeen {
    bad: Vec<String>,
    worlds: Vec<i32>,
    chats: Vec<String>,
}

impl SaoSeen {
    /// Следующий пакет (id, тело после id); каналы космоса, MC189|World и чат запоминаются.
    async fn recv(&mut self, b: &mut Bot) -> Result<(i32, Vec<u8>)> {
        let p = b.recv().await?;
        let mut r = Reader::new(&p);
        let id = r.varint()?;
        let rest = r.rest().to_vec();
        if id == 0x3F {
            let mut r = Reader::new(&rest);
            let ch = r.string(64)?;
            if SAO_FORBIDDEN.contains(&ch.as_str()) {
                self.bad.push(ch.clone());
            }
            if ch == "MC189|World" {
                let d = r.rest();
                if d.len() >= 4 {
                    self.worlds.push(i32::from_be_bytes(d[0..4].try_into()?));
                }
            }
        } else if id == 0x02 {
            self.chats.push(Reader::new(&rest).string(32767)?);
        }
        Ok((id, rest))
    }

    /// Пакеты в течение ms миллисекунд.
    async fn drain(&mut self, b: &mut Bot, ms: u64) -> Result<()> {
        let t0 = tokio::time::Instant::now();
        while let Ok(r) = tokio::time::timeout(Duration::from_millis(ms).saturating_sub(t0.elapsed()), self.recv(b)).await {
            r?;
        }
        Ok(())
    }

    /// Ждёт строку чата с want (до 5 с).
    async fn chat(&mut self, b: &mut Bot, want: &str) -> Result<String> {
        let t0 = tokio::time::Instant::now();
        loop {
            if let Some(i) = self.chats.iter().position(|c| c.contains(want)) {
                return Ok(self.chats.remove(i));
            }
            if t0.elapsed() > Duration::from_secs(5) {
                bail!("нет сообщения «{want}» в чате");
            }
            let _ = tokio::time::timeout(Duration::from_millis(500), self.recv(b)).await;
        }
    }
}

/// Кубы столбца из MC189|Col/Sec высокого клиента: (куб мира, 4096 блоков).
fn sao_cubes(d: &[u8], wy: i32) -> Result<((i32, i32), Vec<(i32, Vec<u16>)>)> {
    let (cx, cz) = (i32::from_be_bytes(d[0..4].try_into()?), i32::from_be_bytes(d[4..8].try_into()?));
    let mut out = Vec::new();
    let mut at = 9;
    for _ in 0..d[8] {
        let cy = d[at] as i32 + (wy >> 4);
        let b: Vec<u16> = d[at + 1..at + 8193].chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
        out.push((cy, b));
        at += 8193;
    }
    Ok(((cx, cz), out))
}

/// Столбец плоского мира: куб 0 — бедрок/земля/земля/трава, выше воздух; остальные кубы (если пришли) — воздух.
fn sao_flat_ok(cubes: &[(i32, Vec<u16>)]) -> Result<()> {
    let Some((_, c)) = cubes.iter().find(|(cy, _)| *cy == 0) else { bail!("нет куба 0 (поверхность)") };
    for (y, want) in [(0usize, 7u16), (1, 3), (2, 3), (3, 2)] {
        if c[y << 8..(y + 1) << 8].iter().any(|&b| b >> 4 != want) {
            bail!("слой y={y}: ждал блок {want}, а там {:?}", c[y << 8..(y << 8) + 4].iter().map(|b| b >> 4).collect::<Vec<_>>());
        }
    }
    if c[4 << 8..].iter().any(|&b| b != 0) {
        bail!("выше y=3 не воздух");
    }
    if let Some((cy, _)) = cubes.iter().find(|(cy, b)| *cy != 0 && b.iter().any(|&x| x != 0)) {
        bail!("куб {cy} не пустой (ниже y=0 и выше поверхности — воздух)");
    }
    Ok(())
}

/// Шаг SAO (docs/SAO-MODE.md §8, SAO-1…5; сервер с MC189_MODE=sao; BotT — оператор). Мир не меняется — уборка не нужна.
/// MC189_BOT_DIR=<папка локального сервера> — ещё проверка диска (нет папок космоса, navpoints.json без планет).
async fn sao_step(addr: &str) -> Result<()> {
    // SAO-1: статус — название режима
    let mut s = Bot::connect(addr, 1).await?;
    s.send(Buf::packet(0).take()).await?;
    let p = s.recv().await?;
    let mut r = Reader::new(&p);
    r.varint()?;
    let status = r.string(32767)?;
    if !status.contains("Bullet Ascension") {
        bail!("SAO-1: в статусе нет «Bullet Ascension»: {status}");
    }
    println!("SAO-1) статус: {status}");
    drop(s);

    // SAO-2/SAO-4: вход BotT; Join Game (измерение 0, тип flat), пароль, Hi v3 → MC189|World 8 байт
    let mut sv = SaoSeen { bad: Vec::new(), worlds: Vec::new(), chats: Vec::new() };
    let mut t = Bot::login_raw(addr, "BotT").await?;
    let mut join = None;
    loop {
        let (id, d) = sv.recv(&mut t).await?;
        if id == 0x01 {
            let mut r = Reader::new(&d);
            let (_eid, _gm, dim, _diff, _max) = (r.i32()?, r.u8()?, r.i8()?, r.u8()?, r.u8()?);
            join = Some((dim, r.string(16)?));
        }
        if id == 0x3F {
            let mut r = Reader::new(&d);
            if r.string(64)? == "MC189|Hello" {
                let h = r.rest();
                let key = bot_key("BotT", &bot_pass());
                let ans = if h[16] == 1 { accounts::answer(&key, &h[..16], "BotT") } else { key };
                t.send(Buf::packet(0x17).string("MC189|Auth").bytes(&ans).take()).await?;
                break;
            }
        }
    }
    let t_join = tokio::time::Instant::now();
    match &join {
        Some((0, lt)) if lt == "flat" => {}
        j => bail!("SAO-4: Join Game {j:?}, ждал измерение 0 и тип flat"),
    }
    t.send(Buf::packet(0x15).string("ru_RU").i8(4).i8(0).bool(true).u8(0x7F).take()).await?;
    t.send(Buf::packet(0x17).string("MC189|Hi").i32(3).i32(0).take()).await?;
    let (mut world, mut wy, mut pos, mut col00, mut times) = (None::<Vec<u8>>, None, None, None, Vec::new());
    while world.is_none() || wy.is_none() || pos.is_none() || col00.is_none() {
        let (id, d) = sv.recv(&mut t).await?;
        match id {
            0x03 => times.push((tokio::time::Instant::now(), Reader::new(&d[8..]).i64()?)),
            0x08 => {
                let mut r = Reader::new(&d);
                let p = (r.f64()?, r.f64()?, r.f64()?);
                t.send(Buf::packet(0x06).f64(p.0).f64(p.1).f64(p.2).f32(0.0).f32(0.0).bool(true).take()).await?;
                if pos.is_none() && world.is_some() {
                    pos = Some(p);
                }
            }
            0x3F => {
                let mut r = Reader::new(&d);
                let ch = r.string(64)?;
                let rest = r.rest();
                match ch.as_str() {
                    "MC189|World" => world = Some(rest.to_vec()),
                    "MC189|Win" => wy = Some(i32::from_be_bytes(rest[0..4].try_into()?)),
                    "MC189|Col" if wy.is_some() => {
                        let (c, cubes) = sao_cubes(rest, wy.unwrap())?;
                        if c == (0, 0) {
                            col00 = Some(cubes);
                        }
                    }
                    _ => {}
                }
            }
            _ => {}
        }
    }
    let (world, wy, pos) = (world.unwrap(), wy.unwrap(), pos.unwrap());
    let wpos = (pos.0, pos.1 + wy as f64, pos.2);
    if world.len() != 8 || i32::from_be_bytes(world[0..4].try_into()?) != 0 || i32::from_be_bytes(world[4..8].try_into()?) & 1 != 1 {
        bail!("SAO-2: MC189|World {world:?}, ждал 8 байт: мир 0, флаг 1");
    }
    if (wpos.0 - 0.5).abs() > 0.01 || (wpos.1 - 4.0).abs() > 0.01 || (wpos.2 - 0.5).abs() > 0.01 {
        bail!("SAO-2: появился в {wpos:?}, ждал (0.5, 4, 0.5)");
    }
    println!("SAO-2) BotT (Hi 3) в ({:.1} {:.1} {:.1}), мир 0, MC189|World 8 байт, флаг «свет неба»", wpos.0, wpos.1, wpos.2);

    // SAO-3: плоский мир в столбце (0, 0)
    let col00 = col00.unwrap();
    sao_flat_ok(&col00).context("SAO-3: столбец (0, 0)")?;
    if col00.iter().any(|(cy, _)| *cy == -1) {
        bail!("SAO-3: куб -1 пришёл (ниже y=0 должен быть воздух)");
    }
    // бедрок y = 0 не ломается
    t.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    sv.chat(&mut t, "Режим игры: 1").await?;
    t.send(Buf::packet(0x07).i8(0).position(0, -wy, 0).i8(1).take()).await?;
    // сервер шлёт куб заново (MC189|Sec), потом отказ в чат (его запоминает SaoSeen)
    let deadline = tokio::time::Instant::now() + Duration::from_secs(5);
    let resync = loop {
        if tokio::time::Instant::now() > deadline {
            bail!("SAO-3: нет MC189|Sec с бедроком после отказа");
        }
        let (id, d) = sv.recv(&mut t).await?;
        if id != 0x3F {
            continue;
        }
        let mut r = Reader::new(&d);
        if r.string(64)? != "MC189|Sec" {
            continue;
        }
        let (c, cubes) = sao_cubes(r.rest(), wy)?;
        if c == (0, 0) {
            if let Some((_, b)) = cubes.into_iter().find(|(cy, _)| *cy == 0) {
                break b;
            }
        }
    };
    sv.chat(&mut t, "Бедрок").await.context("SAO-3: отказ сломать бедрок")?;
    if resync[0] >> 4 != 7 {
        bail!("SAO-3: после отказа в (0,0,0) блок {}", resync[0] >> 4);
    }
    println!("SAO-3) столбец (0,0): бедрок 0, земля 1–2, трава 3, выше и ниже воздух; бедрок не ломается");

    // SAO-4: время суток идёт (≥ 0, растёт)
    while times.len() < 2 || times.last().unwrap().0 - times[0].0 < Duration::from_secs(1) {
        let (id, d) = sv.recv(&mut t).await?;
        if id == 0x03 {
            times.push((tokio::time::Instant::now(), Reader::new(&d[8..]).i64()?));
        }
    }
    let (a, b) = (times[0].1, times.last().unwrap().1);
    if a < 0 || b <= a {
        bail!("SAO-4: время суток {a} → {b}, ждал ≥ 0 и рост");
    }
    println!("SAO-4) Join Game: измерение 0, flat; время суток {a} → {b}");

    // SAO-5: нет космоса — 5 с после входа, команды космоса, окно ангара
    let rest = Duration::from_secs(5).saturating_sub(t_join.elapsed());
    sv.drain(&mut t, rest.as_millis() as u64).await?;
    for cmd in ["/space", "/ship", "/nav", "/planet list", "/build", "/earth", "/bench", "/hangar"] {
        t.send(Buf::packet(0x01).string(cmd).take()).await?;
        sv.chat(&mut t, "Недоступно").await.with_context(|| format!("SAO-5: {cmd}"))?;
    }
    t.send(Buf::packet(0x17).string("MC189|UiC").u8(1).string("hangar").take()).await?;
    sv.chat(&mut t, "Недоступно").await.context("SAO-5: окно ангара")?;
    // далеко: /tp на 8000 (столбец 500, 500) — тот же плоский мир, без зоны замеров
    t.send(Buf::packet(0x01).string("/tp 8000.5 4 8000.5").take()).await?;
    let mut far = None;
    let mut tp_pos = None;
    let t_tp = tokio::time::Instant::now();
    while far.is_none() || t_tp.elapsed() < Duration::from_secs(5) {
        if t_tp.elapsed() > Duration::from_secs(20) {
            bail!("SAO-3: нет столбца (500, 500) после /tp");
        }
        let Ok(r) = tokio::time::timeout(Duration::from_millis(500), sv.recv(&mut t)).await else { continue };
        let (id, d) = r?;
        if id == 0x08 && tp_pos.is_none() {
            let mut r = Reader::new(&d);
            let p = (r.f64()?, r.f64()?, r.f64()?);
            t.send(Buf::packet(0x06).f64(p.0).f64(p.1).f64(p.2).f32(0.0).f32(0.0).bool(false).take()).await?;
            tp_pos = Some(p);
        }
        if id == 0x3F {
            let mut r = Reader::new(&d);
            if r.string(64)? == "MC189|Col" {
                let (c, cubes) = sao_cubes(r.rest(), wy)?;
                if c == (500, 500) {
                    far = Some(cubes);
                }
            }
        }
    }
    sao_flat_ok(&far.unwrap()).context("SAO-3: столбец (500, 500)")?;
    if !sv.bad.is_empty() {
        bail!("SAO-5: пришли сообщения космоса: {:?}", sv.bad);
    }
    if sv.worlds.iter().any(|w| *w != 0) || sv.worlds.len() != 1 {
        bail!("SAO-5: смена мира: MC189|World {:?}", sv.worlds);
    }
    println!("SAO-3) столбец (500,500) такой же (нет зоны замеров)");
    println!("SAO-5) за 5 с и после /tp на 8000 — ни Bodies/Rocks/Planet/Zone/Ship; /space /ship /nav /planet /build /earth /bench /hangar и окно ангара — отказ; мир 0");
    if let Ok(dir) = std::env::var("MC189_BOT_DIR") {
        let dir = std::path::PathBuf::from(dir);
        for d in std::fs::read_dir(&dir)?.flatten() {
            let n = d.file_name().to_string_lossy().to_string();
            if n.starts_with("world_") {
                bail!("SAO-5: на диске папка {n}");
            }
        }
        if let Ok(b) = std::fs::read(dir.join("navpoints.json")) {
            let v: serde_json::Value = serde_json::from_slice(&b)?;
            if v.as_array().is_some_and(|a| a.iter().any(|p| p["kind"].as_u64() == Some(1) || p["kind"].as_u64() == Some(0))) {
                bail!("SAO-5: в navpoints.json солнце или планеты");
            }
        }
        println!("SAO-5) диск: папок миров космоса нет, navpoints.json без солнца и планет");
    }
    Ok(())
}

/// Команды администратора (server/src/admin.rs). BotA — оператор, BotB — цель; BotC — бан и разбан.
/// Уборка: разбан BotC, ясно, день, режим BotB 0.
/// id блока по имени из loader/res/mc189_blocks.txt (боту — без ядра сервера).
fn blocks_id(name: &str) -> u16 {
    include_str!("../../loader/res/mc189_blocks.txt")
        .lines()
        .find_map(|l| {
            let p: Vec<&str> = l.split(';').collect();
            (p.get(1) == Some(&name)).then(|| p[0].parse().ok()).flatten()
        })
        .unwrap_or(0)
}

/// Звук установки: медный блок (471, группа copper) → 0x29 «mc189s:block.copper.place»; блок убирается.
/// Редактор НПС: /npc edit → open; create → новый НПС; save подписи → get видит её; «убрать подпись»;
/// /npc name; delete. Убирает за собой (созданный НПС удаляется в любом случае).
async fn npced_step(addr: &str) -> Result<()> {
    let mut a = Bot::login(addr, "BotA").await?;
    let mut sa = Stats::default();
    let pl = a.wait_for(0x08, &mut sa).await?;
    let mut r = Reader::new(&pl);
    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
    a.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
    async fn ed(a: &mut Bot, secs: f64, want: impl Fn(&serde_json::Value) -> bool) -> Result<Option<serde_json::Value>> {
        let end = tokio::time::Instant::now() + Duration::from_secs_f64(secs);
        while tokio::time::Instant::now() < end {
            a.send(Buf::packet(0x03).u8(1).take()).await?;
            let p = match tokio::time::timeout(Duration::from_millis(250), a.rd.packet(a.comp.is_some())).await {
                Ok(p) => p?,
                Err(_) => continue,
            };
            let mut r = Reader::new(&p);
            if r.varint()? != 0x3F || r.string(20).ok().as_deref() != Some("MC189|NpcEd") {
                continue;
            }
            if let Ok(v) = serde_json::from_slice::<serde_json::Value>(r.rest()) {
                if want(&v) {
                    return Ok(Some(v));
                }
            }
        }
        Ok(None)
    }
    let op = |j: serde_json::Value| Buf::packet(0x17).string("MC189|NpcEd").bytes(j.to_string().as_bytes()).take();
    a.send(Buf::packet(0x01).string("/npc edit").take()).await?;
    ed(&mut a, 5.0, |v| v["op"] == "open").await?.ok_or_else(|| anyhow::anyhow!("E) /npc edit: нет open"))?;
    a.send(op(serde_json::json!({"op": "create"}))).await?;
    let st = ed(&mut a, 5.0, |v| v["op"] == "state" && v["id"].as_str().is_some_and(|i| i.starts_with("npc"))).await?.ok_or_else(|| anyhow::anyhow!("E) create: нет state с новым НПС"))?;
    let id = st["id"].as_str().unwrap().to_string();
    let res: Result<()> = async {
        let mut npc = st["npc"].clone();
        npc["lines"] = serde_json::json!(["&aТест-ник"]);
        a.send(op(serde_json::json!({"op": "save", "id": id, "npc": npc}))).await?;
        tokio::time::sleep(Duration::from_millis(400)).await;
        let lines_of = |v: &serde_json::Value| v["npc"]["lines"].clone();
        a.send(op(serde_json::json!({"op": "get", "id": id}))).await?;
        let g = ed(&mut a, 5.0, |v| v["id"] == id.as_str() && v.get("npc").is_some()).await?.ok_or_else(|| anyhow::anyhow!("E) get: нет ответа"))?;
        if lines_of(&g) != serde_json::json!(["&aТест-ник"]) {
            bail!("E) подпись не сохранилась: {}", lines_of(&g));
        }
        npc["lines"] = serde_json::json!([]);
        a.send(op(serde_json::json!({"op": "save", "id": id, "npc": npc}))).await?;
        tokio::time::sleep(Duration::from_millis(400)).await;
        a.send(op(serde_json::json!({"op": "get", "id": id}))).await?;
        let g = ed(&mut a, 5.0, |v| v["id"] == id.as_str() && v.get("npc").is_some()).await?.ok_or_else(|| anyhow::anyhow!("E) get: нет ответа"))?;
        if lines_of(&g) != serde_json::json!([]) {
            bail!("E) подпись не убралась: {}", lines_of(&g));
        }
        a.send(Buf::packet(0x01).string(&format!("/npc name {id} &eПривет")).take()).await?;
        tokio::time::sleep(Duration::from_millis(400)).await;
        a.send(op(serde_json::json!({"op": "get", "id": id}))).await?;
        let g = ed(&mut a, 5.0, |v| v["id"] == id.as_str() && v.get("npc").is_some()).await?.ok_or_else(|| anyhow::anyhow!("E) get: нет ответа"))?;
        if lines_of(&g) != serde_json::json!(["&eПривет"]) {
            bail!("E) /npc name: {}", lines_of(&g));
        }
        // поворот: +45° из редактора, потом ровно 90° командой
        let y0 = g["npc"]["yaw"].as_f64().unwrap_or(0.0);
        a.send(op(serde_json::json!({"op": "turn", "id": id, "dyaw": 45}))).await?;
        tokio::time::sleep(Duration::from_millis(300)).await;
        a.send(op(serde_json::json!({"op": "get", "id": id}))).await?;
        let g2 = ed(&mut a, 5.0, |v| v["id"] == id.as_str() && v.get("npc").is_some()).await?.ok_or_else(|| anyhow::anyhow!("E) get после поворота: нет ответа"))?;
        let y1 = g2["npc"]["yaw"].as_f64().unwrap_or(-1.0);
        if ((y1 - (y0 + 45.0).rem_euclid(360.0)).abs()) > 0.01 {
            bail!("E) поворот +45: было {y0}, стало {y1}");
        }
        a.send(Buf::packet(0x01).string(&format!("/npc rotate {id} 90")).take()).await?;
        {
            let end = tokio::time::Instant::now() + Duration::from_millis(800);
            while tokio::time::Instant::now() < end {
                let p = match tokio::time::timeout(Duration::from_millis(200), a.rd.packet(a.comp.is_some())).await {
                    Ok(p) => p?,
                    Err(_) => continue,
                };
                let mut r = Reader::new(&p);
                if r.varint()? == 0x02 {
                    if std::env::var("MC189_BOT_DEBUG").is_ok() {
                        eprintln!("  E) чат: {}", r.string(32767).unwrap_or_default());
                    }
                }
            }
        }
        a.send(op(serde_json::json!({"op": "get", "id": id}))).await?;
        let g3 = ed(&mut a, 5.0, |v| v["id"] == id.as_str() && v.get("npc").is_some()).await?.ok_or_else(|| anyhow::anyhow!("E) get после /npc rotate: нет ответа"))?;
        if (g3["npc"]["yaw"].as_f64().unwrap_or(-1.0) - 90.0).abs() > 0.01 {
            bail!("E) /npc rotate 90: {}", g3["npc"]["yaw"]);
        }
        println!("E) поворот: +45° из редактора ({y0} → {y1}), /npc rotate 90");
        // плохая подпись (9 строк) — отказ, НПС прежний
        npc["lines"] = serde_json::json!(["1", "2", "3", "4", "5", "6", "7", "8", "9"]);
        a.send(op(serde_json::json!({"op": "save", "id": id, "npc": npc}))).await?;
        ed(&mut a, 5.0, |v| v.get("msg").is_some()).await?.ok_or_else(|| anyhow::anyhow!("E) 9 строк приняты без отказа"))?;
        println!("E) редактор НПС: open, create «{id}», подпись сменилась и убралась, /npc name, отказ на 9 строк");
        // анимация по клику: модель lika, по клику walk → MC189|Model 5 PLAY eid walk
        let has_lika = st["assets"]["models"].as_array().is_some_and(|m| m.iter().any(|x| x == "lika"));
        if has_lika {
            let mut npc2 = g["npc"].clone();
            npc2["model"] = serde_json::json!("lika");
            npc2["click_anim"] = serde_json::json!("walk");
            a.send(op(serde_json::json!({"op": "save", "id": id, "npc": npc2}))).await?;
            // BIND (MC189|Model 3): номер сущности НПС у бота
            let end = tokio::time::Instant::now() + Duration::from_secs(6);
            let mut eid = None;
            while tokio::time::Instant::now() < end && eid.is_none() {
                a.send(Buf::packet(0x03).u8(1).take()).await?;
                let p = match tokio::time::timeout(Duration::from_millis(250), a.rd.packet(a.comp.is_some())).await {
                    Ok(p) => p?,
                    Err(_) => continue,
                };
                let mut r = Reader::new(&p);
                if r.varint()? == 0x3F && r.string(20).ok().as_deref() == Some("MC189|Model") && r.u8()? == 3 {
                    eid = Some(r.i32()?);
                }
            }
            let eid = eid.ok_or_else(|| anyhow::anyhow!("E) нет привязки модели (BIND) у НПС с моделью"))?;
            a.send(Buf::packet(0x02).varint(eid).varint(0).take()).await?;
            let end = tokio::time::Instant::now() + Duration::from_secs(5);
            let mut played = false;
            while tokio::time::Instant::now() < end && !played {
                a.send(Buf::packet(0x03).u8(1).take()).await?;
                let p = match tokio::time::timeout(Duration::from_millis(250), a.rd.packet(a.comp.is_some())).await {
                    Ok(p) => p?,
                    Err(_) => continue,
                };
                let mut r = Reader::new(&p);
                if r.varint()? == 0x3F && r.string(20).ok().as_deref() == Some("MC189|Model") && r.u8()? == 5 {
                    played = r.i32()? == eid && r.string(64)? == "walk";
                }
            }
            if !played {
                bail!("E) клик по НПС: нет PLAY walk");
            }
            println!("E) клик по НПС с моделью → анимация «walk» у видящих (PLAY eid {eid})");
        } else {
            println!("E) модели lika нет на сервере — анимацию по клику не проверяю");
        }
        Ok(())
    }
    .await;
    a.send(op(serde_json::json!({"op": "delete", "id": id}))).await?;
    let gone = ed(&mut a, 5.0, |v| v["op"] == "state" && v["ids"].as_array().is_some_and(|ids| !ids.iter().any(|i| i == id.as_str()))).await?;
    res?;
    if gone.is_none() {
        bail!("E) delete: НПС «{id}» остался");
    }
    println!("E) НПС «{id}» удалён");
    Ok(())
}

/// Меню режимов: клик без меню — мимо; /modes → JSON; закрытый режим — ничего; «sao» → команда spawn (телепорт 0x08).
async fn dual_step(addr: &str) -> Result<()> {
    let mut a = Bot::login(addr, "BotA").await?;
    let mut sa = Stats::default();
    let pl = a.wait_for(0x08, &mut sa).await?;
    let mut r = Reader::new(&pl);
    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
    a.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    async fn next(a: &mut Bot, secs: f64, want: impl Fn(i32, &[u8]) -> bool) -> Result<Option<Vec<u8>>> {
        let end = tokio::time::Instant::now() + Duration::from_secs_f64(secs);
        while tokio::time::Instant::now() < end {
            a.send(Buf::packet(0x03).u8(1).take()).await?;
            let p = match tokio::time::timeout(Duration::from_millis(250), a.rd.packet(a.comp.is_some())).await {
                Ok(p) => p?,
                Err(_) => continue,
            };
            let mut r = Reader::new(&p);
            let id = r.varint()?;
            let rest = r.rest().to_vec();
            if want(id, &rest) {
                return Ok(Some(rest));
            }
        }
        Ok(None)
    }
    let is_dual = |id: i32, d: &[u8]| id == 0x3F && Reader::new(d).string(20).ok().as_deref() == Some("MC189|Dual");
    // 1) клиент не сказал, что умеет, — режим не даём
    a.send(Buf::packet(0x01).string("/dual paper").take()).await?;
    if next(&mut a, 1.5, is_dual).await?.is_some() {
        bail!("D) MC189|Dual без MC189|Caps");
    }
    // 2) умеет — адрес и пропуск
    a.send(Buf::packet(0x17).string("MC189|Caps").bytes(br#"{"dual":1}"#).take()).await?;
    a.send(Buf::packet(0x01).string("/dual paper").take()).await?;
    let d = next(&mut a, 5.0, is_dual).await?.ok_or_else(|| anyhow::anyhow!("D) нет MC189|Dual"))?;
    let mut r = Reader::new(&d);
    r.string(20)?;
    let v: serde_json::Value = serde_json::from_slice(r.rest())?;
    let t = v["ticket"].as_str().unwrap_or("");
    let p: Vec<&str> = t.split('~').collect();
    if v["port"].as_u64().is_none() || v["host"].as_str().is_none() || p.len() != 4 || p[0] != "hk1" || p[1] != "BotA" || p[3].len() != 32 {
        bail!("D) неверный MC189|Dual: {v}");
    }
    let until: u64 = p[2].parse()?;
    let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs();
    if until < now + 60 || until > now + 300 {
        bail!("D) срок пропуска {until} (сейчас {now})");
    }
    println!("D) режим: {}:{} «{}», пропуск {}…", v["host"], v["port"], v["name"].as_str().unwrap_or(""), &t[..t.len().min(24)]);
    // 3) неизвестный режим — сообщение, без MC189|Dual
    a.send(Buf::packet(0x01).string("/dual nope").take()).await?;
    if next(&mut a, 1.5, is_dual).await?.is_some() {
        bail!("D) неизвестный режим выдал пропуск");
    }
    Ok(())
}

/// Предметы лобби (docs/LOBBY-ITEMS.md): при входе компас в 1-й ячейке и сундук в 5-й, без надписи на весь экран; в
/// выживании их не взять, не выбросить, не поменять, не поставить; ПКМ компасом — меню режимов; в творческом двигаются,
/// вернулся в выживание — снова на местах и без второй копии; /clear и смерть — тоже. Нужны права /gm, /clear, /kill.
async fn lobby_items_step(addr: &str) -> Result<()> {
    type Sl = Option<(i16, u8, i16, u64)>;
    #[derive(Default)]
    struct W {
        s: Vec<Sl>,
        cur: Sl,
        raw: Vec<u8>,
        title: bool,
        chans: Vec<String>,
        no: usize,
    }
    /// читать ms мс: последнее окно 0, курсор, каналы модулей
    async fn look(b: &mut Bot, w: &mut W, ms: u64) -> Result<()> {
        let t0 = tokio::time::Instant::now();
        while let Some(left) = Duration::from_millis(ms).checked_sub(t0.elapsed()) {
            b.send(Buf::packet(0x03).u8(1).take()).await?;
            let Ok(p) = tokio::time::timeout(left.min(Duration::from_millis(50)), b.rd.packet(b.comp.is_some())).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x00 => {
                    let k = r.varint()?;
                    b.send(Buf::packet(0x00).varint(k).take()).await?;
                }
                0x08 => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                }
                0x30 => {
                    if r.u8()? == 0 {
                        let n = r.i16()?;
                        w.raw = p.clone();
                        w.s = (0..n).map(|_| r.slot()).collect::<Result<Vec<_>>>()?;
                    }
                }
                0x2F => {
                    let (win, i) = (r.i8()?, r.i16()?);
                    let it = r.slot()?;
                    if win == -1 {
                        w.cur = it;
                    } else if win == 0 && (0..w.s.len() as i16).contains(&i) {
                        w.s[i as usize] = it;
                    }
                }
                0x32 => {
                    r.u8()?;
                    r.i16()?;
                    w.no += !r.bool()? as usize;
                }
                0x45 => w.title = true,
                0x3F => w.chans.push(r.string(64)?),
                _ => {}
            }
        }
        Ok(())
    }
    fn good(w: &W, what: &str) -> Result<()> {
        let id = |i: usize| w.s.get(i).copied().flatten().map(|s| s.0);
        let n = |id: i16| w.s.iter().flatten().filter(|s| s.0 == id).count();
        if id(36) != Some(345) || id(40) != Some(54) || n(345) != 1 || n(54) != 1 || w.cur.is_some() {
            bail!("L) {what}: хотбар {:?}, компасов {}, сундуков {}, курсор {:?}", &w.s.get(36..), n(345), n(54), w.cur);
        }
        println!("L) {what}: на местах");
        Ok(())
    }
    let mut b = Bot::login(addr, "BotS").await?;
    let mut w = W::default();
    look(&mut b, &mut w, 1500).await?;
    let say = |t: &str| Buf::packet(0x01).string(t).take();
    if w.title {
        bail!("L) при входе — надпись на весь экран");
    }
    good(&w, "вход (тест-бот входит в творческом)")?;
    b.send(say("/gm 0")).await?;
    look(&mut b, &mut w, 600).await?;
    good(&w, "выживание")?;
    if !w.raw.windows("Выбор режима".len()).any(|x| x == "Выбор режима".as_bytes()) {
        bail!("L) у компаса нет названия");
    }
    // перекладывание: мышь, Shift, Q над ячейкой, цифра над рюкзаком, цифра над самим компасом
    for (what, slot, button, mode) in [("взять мышью", 36i16, 0u8, 0u8), ("половину", 36, 1, 0), ("Shift+клик", 36, 0, 1), ("Ctrl+Q в окне", 36, 1, 4), ("цифра 1 над рюкзаком", 20, 0, 2), ("цифра 3 над компасом", 36, 2, 2)] {
        w.no = 0;
        b.send(Buf::packet(0x0E).u8(0).i16(slot).u8(button).i16(7).u8(mode).i16(-1).take()).await?;
        look(&mut b, &mut w, 250).await?;
        if w.no == 0 {
            bail!("L) {what}: сервер не отказал");
        }
        good(&w, what)?;
    }
    for (what, st) in [("Q в руке", 4i8), ("Ctrl+Q в руке", 3)] {
        b.send(Buf::packet(0x07).i8(st).position(0, 0, 0).i8(0).take()).await?;
        look(&mut b, &mut w, 250).await?;
        good(&w, what)?;
    }
    b.send(Buf::packet(0x17).string("MC189|OffHand").u8(0).take()).await?;
    b.send(Buf::packet(0x17).string("MC189|OffHand").u8(1).take()).await?;
    look(&mut b, &mut w, 250).await?;
    good(&w, "во вторую руку")?;
    // ПКМ компасом в воздух → /modes
    w.chans.clear();
    b.send(Buf::packet(0x08).position(-1, -1, -1).u8(255).i16(-1).u8(0).u8(0).u8(0).take()).await?;
    look(&mut b, &mut w, 600).await?;
    if !w.chans.iter().any(|c| c == "MC189|Modes") {
        bail!("L) ПКМ компасом не открыл меню режимов: {:?}", w.chans);
    }
    println!("L) ПКМ компасом: меню режимов");
    // творческий: компас — в рюкзак (как это делает клиент, с NBT), сундук — убрать
    b.send(say("/gm 1")).await?;
    look(&mut b, &mut w, 500).await?;
    let x = w.s[36].context("L) нет компаса")?.3;
    let mut it = Buf::default();
    it.i16(345).u8(1).i16(0).u8(10).u16(0);
    it.u8(10).u16(5).bytes(b"mc189").u8(4).u16(1).bytes(b"x").i64(x as i64).u8(0).u8(0);
    b.send(Buf::packet(0x10).i16(36).i16(-1).take()).await?;
    b.send(Buf::packet(0x10).i16(20).bytes(&it.0).take()).await?;
    b.send(Buf::packet(0x10).i16(40).i16(-1).take()).await?;
    w.s.clear();
    look(&mut b, &mut w, 600).await?;
    if !w.s.is_empty() {
        bail!("L) в творческом сервер вернул предметы на место");
    }
    println!("L) творческий: двигать и убирать можно");
    b.send(say("/gm 2")).await?;
    look(&mut b, &mut w, 600).await?;
    good(&w, "назад в приключение")?;
    if w.s[20].is_some() {
        bail!("L) в рюкзаке осталась копия");
    }
    b.send(say("/clear")).await?;
    look(&mut b, &mut w, 600).await?;
    good(&w, "после /clear")?;
    b.send(say("/kill")).await?;
    look(&mut b, &mut w, 700).await?;
    b.send(Buf::packet(0x16).varint(0).take()).await?;
    look(&mut b, &mut w, 1000).await?;
    good(&w, "после смерти")?;
    b.send(say("/gm 0")).await?;
    look(&mut b, &mut w, 300).await?;
    Ok(())
}

/// Головы (docs/HEADS.md): /heads → категории с картинками, категория → 45 голов, клик → голова в инвентаре с картинкой,
/// поставить на пол → блок 144 и картинка (0x35), голова из творческого с новой картинкой — сервер её запоминает,
/// сломать — блока нет. Убирает за собой: блоки, инвентарь, режим.
async fn heads_step(addr: &str) -> Result<()> {
    const SKIN: &str = "eyJ0ZXh0dXJlcyI6"; // base64 начала {"textures":
    const NEW: &str = "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvYWJjZGVmMDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWYwMTIzNDU2Nzg5YWJjZGVmMDEyMzQ1Njc4OSJ9fX0=";
    let mut b = Bot::login(addr, "BotS").await?;
    let mut st = Stats::default();
    let pl = b.wait_for(0x08, &mut st).await?;
    let mut r = Reader::new(&pl);
    let (x0, y0, z0) = (r.f64()?, r.f64()?, r.f64()?);
    b.send(Buf::packet(0x06).f64(x0).f64(y0).f64(z0).f32(0.0).f32(0.0).bool(true).take()).await?;
    let has = |p: &[u8], t: &str| p.windows(t.len()).any(|w| w == t.as_bytes());
    /// пакет id, где есть строка `text` (пусто — любой), за ms; тело без id
    async fn want(b: &mut Bot, ms: u64, id: i32, text: &str) -> Result<Option<Vec<u8>>> {
        let t0 = tokio::time::Instant::now();
        while t0.elapsed() < Duration::from_millis(ms) {
            let left = Duration::from_millis(ms).saturating_sub(t0.elapsed());
            let Ok(p) = tokio::time::timeout(left, b.recv()).await else { break };
            let p = p?;
            let mut r = Reader::new(&p);
            if r.varint()? == 0x00 {
                let k = r.varint()?;
                b.send(Buf::packet(0x00).varint(k).take()).await?;
                continue;
            }
            let mut r = Reader::new(&p);
            if r.varint()? == id && (text.is_empty() || p.windows(text.len()).any(|w| w == text.as_bytes())) {
                return Ok(Some(r.rest().to_vec()));
            }
        }
        Ok(None)
    }
    let gy = y0.floor() as i32 - 1; // блок под ногами (клиентский y)
    let spot = (x0.floor() as i32 + 2, gy, z0.floor() as i32 + 2);
    let spot2 = (spot.0 + 1, gy, spot.2);
    let res: Result<()> = async {
        b.send(Buf::packet(0x01).string("/gm 1").take()).await?;
        b.send(Buf::packet(0x01).string("/clear").take()).await?;
        tokio::time::sleep(Duration::from_millis(600)).await;
        // 1) категории
        b.send(Buf::packet(0x01).string("/heads").take()).await?;
        let mut menu = None;
        for _ in 0..30 {
            if let Some(w) = want(&mut b, 1000, 0x30, SKIN).await? {
                menu = Some(w);
                break;
            }
        }
        let menu = menu.context("H) /heads: нет окна с картинками голов (база не загрузилась?)")?;
        let win = menu[0];
        println!("H) /heads: категории с картинками");
        // 2) категория «Буквы и цифры» (ячейка 10) → 45 голов
        b.send(Buf::packet(0x0E).u8(win).i16(10).u8(0).i16(1).u8(0).i16(-1).take()).await?;
        // сначала сервер возвращает прежнее окно (ответ на клик), потом — страница
        let mut heads = 0;
        let t0 = tokio::time::Instant::now();
        while heads != 45 && t0.elapsed() < Duration::from_secs(4) {
            let Some(page) = want(&mut b, 1000, 0x30, SKIN).await? else { continue };
            let mut r = Reader::new(&page);
            r.u8()?;
            let n = r.i16()?;
            heads = (0..n).map(|_| r.slot()).collect::<Result<Vec<_>>>()?.iter().take(45).filter(|s| s.is_some_and(|s| s.0 == 397 && s.2 == 3)).count();
        }
        if heads != 45 {
            bail!("H) на странице голов {heads}, а не 45");
        }
        println!("H) категория: 45 голов на странице");
        // 3) клик по первой — голова в инвентаре с картинкой
        b.send(Buf::packet(0x0E).u8(win).i16(0).u8(0).i16(2).u8(0).i16(-1).take()).await?;
        let mut inv = None;
        let t0 = tokio::time::Instant::now();
        while inv.is_none() && t0.elapsed() < Duration::from_secs(4) {
            inv = want(&mut b, 1000, 0x30, SKIN).await?.filter(|w| w[0] == 0);
        }
        let inv = inv.context("H) голова не пришла в инвентарь")?;
        let mut r = Reader::new(&inv);
        r.u8()?;
        let n = r.i16()?;
        let slots = (0..n).map(|_| r.slot()).collect::<Result<Vec<_>>>()?;
        let at = slots.iter().position(|s| s.is_some_and(|s| s.0 == 397 && s.2 == 3)).context("H) в инвентаре нет головы")?;
        if !(36..45).contains(&at) {
            bail!("H) голова не в хотбаре: ячейка {at}");
        }
        println!("H) клик: голова в ячейке {at}, с картинкой");
        b.send(Buf::packet(0x0D).u8(win).take()).await?;
        // 4) поставить на пол → блок и картинка
        b.send(Buf::packet(0x09).i16((at - 36) as i16).take()).await?;
        let mut hs = Buf::default();
        hs.i16(397).u8(1).i16(3).u8(0);
        b.send(Buf::packet(0x08).position(spot.0, spot.1, spot.2).u8(1).bytes(&hs.0).u8(8).u8(16).u8(8).take()).await?;
        let mut te = None;
        let t0 = tokio::time::Instant::now();
        while te.is_none() && t0.elapsed() < Duration::from_secs(4) {
            match want(&mut b, 1000, 0x35, "").await? {
                Some(p) if has(&p, SKIN) => te = Some(p),
                Some(p) => {
                    let mut r = Reader::new(&p);
                    println!("   0x35 без картинки в {:?}", r.position()?);
                }
                None => {}
            }
        }
        let te = te.context("H) нет картинки у головы-блока (0x35)")?;
        if !has(&te, "Owner") || !has(&te, "SkullType") {
            bail!("H) 0x35 без Owner/SkullType");
        }
        println!("H) поставлена: блок и картинка (0x35)");
        // 5) творческий: голова с новой картинкой от клиента → сервер запоминает и показывает её
        let mut cs = Buf::default();
        cs.i16(397).u8(1).i16(3).u8(10).u16(0);
        cs.u8(10).u16(10).bytes(b"SkullOwner");
        cs.u8(8).u16(4).bytes(b"Name").u16(4).bytes(b"Test");
        cs.u8(10).u16(10).bytes(b"Properties");
        cs.u8(9).u16(8).bytes(b"textures").u8(10).i32(1);
        cs.u8(8).u16(5).bytes(b"Value").u16(NEW.len() as u16).bytes(NEW.as_bytes());
        cs.u8(0).u8(0).u8(0).u8(0);
        b.send(Buf::packet(0x10).i16(37).bytes(&cs.0).take()).await?;
        b.send(Buf::packet(0x09).i16(1).take()).await?;
        tokio::time::sleep(Duration::from_millis(400)).await;
        b.send(Buf::packet(0x08).position(spot2.0, spot2.1, spot2.2).u8(1).bytes(&hs.0).u8(8).u8(16).u8(8).take()).await?;
        let mut got = None;
        let t0 = tokio::time::Instant::now();
        while got.is_none() && t0.elapsed() < Duration::from_secs(3) {
            match want(&mut b, 1000, 0x35, "").await? {
                Some(p) if has(&p, NEW) => got = Some(p),
                Some(p) => println!("   0x35 без новой картинки: {}", String::from_utf8_lossy(&p).chars().filter(|c| !c.is_control()).collect::<String>().chars().take(160).collect::<String>()),
                None => {}
            }
        }
        got.context("H) новая картинка из творческого не запомнилась")?;
        println!("H) творческий: новая картинка запомнена и показана");
        // 6) выживание: сломать первую — выпадает голова с той же картинкой (метаданные предмета на земле)
        b.send(Buf::packet(0x01).string("/gm 0").take()).await?;
        tokio::time::sleep(Duration::from_millis(500)).await;
        b.send(Buf::packet(0x07).i8(0).position(spot.0, spot.1 + 1, spot.2).i8(1).take()).await?;
        tokio::time::sleep(Duration::from_millis(1700)).await;
        b.send(Buf::packet(0x07).i8(2).position(spot.0, spot.1 + 1, spot.2).i8(1).take()).await?;
        want(&mut b, 4000, 0x1C, SKIN).await?.context("H) из сломанной головы не выпала голова с картинкой")?;
        println!("H) выживание: сломанная голова выпала с картинкой");
        b.send(Buf::packet(0x01).string("/gm 1").take()).await?;
        tokio::time::sleep(Duration::from_millis(400)).await;
        // 7) сломать остальное — блока нет
        for s in [spot, spot2] {
            b.send(Buf::packet(0x07).i8(0).position(s.0, s.1 + 1, s.2).i8(1).take()).await?;
        }
        tokio::time::sleep(Duration::from_millis(700)).await;
        println!("H) сломаны");
        Ok(())
    }
    .await;
    // уборка
    for s in [spot, spot2] {
        b.send(Buf::packet(0x07).i8(0).position(s.0, s.1 + 1, s.2).i8(1).take()).await?;
    }
    b.send(Buf::packet(0x01).string("/clear").take()).await?;
    b.send(Buf::packet(0x01).string("/gm 0").take()).await?;
    tokio::time::sleep(Duration::from_millis(500)).await;
    res
}

/// Бот входит на сервер и передаёт туда-сюда пакеты холста между сервером и стендом tools/gpt-menu/test/CanvasLab.java.
/// Кадр: u32 длина, байт вид, данные. От стенда: 0 — MC189|CanvasC, 1 — чат/команда. Стенду: 0 — MC189|Canvas, 1 — чат, 2 — MC189|Asset.
async fn canvas_relay(addr: &str, port: &str, name: &str) -> Result<()> {
    let l = tokio::net::TcpListener::bind(format!("127.0.0.1:{port}")).await?;
    let (s, _) = l.accept().await?;
    let (mut lr, mut lw) = s.into_split();
    let mut a = Bot::login(addr, name).await?;
    let mut st = Stats::default();
    let pl = a.wait_for(0x08, &mut st).await?;
    let mut r = Reader::new(&pl);
    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
    a.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
    let (tx, mut rx) = tokio::sync::mpsc::channel::<(u8, Vec<u8>)>(64);
    tokio::spawn(async move {
        loop {
            let Ok(n) = lr.read_u32().await else { return };
            let mut b = vec![0; n as usize];
            if n == 0 || lr.read_exact(&mut b).await.is_err() {
                return;
            }
            if tx.send((b[0], b[1..].to_vec())).await.is_err() {
                return;
            }
        }
    });
    let mut beat = tokio::time::interval(Duration::from_millis(50));
    loop {
        tokio::select! {
            _ = beat.tick() => a.send(Buf::packet(0x03).u8(1).take()).await?,
            m = rx.recv() => match m {
                None => return Ok(()),
                Some((0, d)) => a.send(Buf::packet(0x17).string("MC189|CanvasC").bytes(&d).take()).await?,
                Some((_, d)) => a.send(Buf::packet(0x01).string(&String::from_utf8_lossy(&d)).take()).await?,
            },
            p = a.rd.packet(a.comp.is_some()) => {
                let p = p?;
                let mut r = Reader::new(&p);
                let (kind, d) = match r.varint()? {
                    0x00 => { // keep-alive
                        let id = r.varint()?;
                        a.send(Buf::packet(0x00).varint(id).take()).await?;
                        continue;
                    }
                    0x02 => (1u8, r.string(32767)?.into_bytes()),
                    0x3F => match r.string(20)?.as_str() {
                        "MC189|Canvas" => (0, r.rest().to_vec()),
                        "MC189|Asset" => (2, r.rest().to_vec()),
                        _ => continue,
                    },
                    _ => continue,
                };
                lw.write_u32(d.len() as u32 + 1).await?;
                lw.write_u8(kind).await?;
                lw.write_all(&d).await?;
            }
        }
    }
}

async fn modes_step(addr: &str) -> Result<()> {
    let mut a = Bot::login(addr, "BotA").await?;
    let mut sa = Stats::default();
    let pl = a.wait_for(0x08, &mut sa).await?;
    let mut r = Reader::new(&pl);
    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
    a.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    // ждать пакет: Some(тело) по условию или None за время
    async fn next(a: &mut Bot, secs: f64, want: impl Fn(i32, &[u8]) -> bool) -> Result<Option<Vec<u8>>> {
        let end = tokio::time::Instant::now() + Duration::from_secs_f64(secs);
        while tokio::time::Instant::now() < end {
            a.send(Buf::packet(0x03).u8(1).take()).await?;
            let p = match tokio::time::timeout(Duration::from_millis(250), a.rd.packet(a.comp.is_some())).await {
                Ok(p) => p?,
                Err(_) => continue,
            };
            let mut r = Reader::new(&p);
            let id = r.varint()?;
            let rest = r.rest().to_vec();
            if want(id, &rest) {
                return Ok(Some(rest));
            }
        }
        Ok(None)
    }
    let click = |id: &str| Buf::packet(0x17).string("MC189|ModesC").bytes(id.as_bytes()).take();
    let is_menu = |id: i32, d: &[u8]| id == 0x3F && Reader::new(d).string(20).ok().as_deref() == Some("MC189|Modes");
    // 1) клик без открытого меню — сервер не слушает
    a.send(click("sao")).await?;
    if next(&mut a, 1.5, |id, _| id == 0x08).await?.is_some() {
        bail!("M) клик без меню сработал");
    }
    // 2) /modes → меню
    a.send(Buf::packet(0x01).string("/modes").take()).await?;
    let d = next(&mut a, 5.0, is_menu).await?.ok_or_else(|| anyhow::anyhow!("M) /modes: нет MC189|Modes"))?;
    let mut r = Reader::new(&d);
    r.string(20)?;
    let v: serde_json::Value = serde_json::from_slice(r.rest())?;
    let ids: Vec<&str> = v["modes"].as_array().map(|a| a.iter().filter_map(|m| m["id"].as_str()).collect()).unwrap_or_default();
    if !ids.contains(&"sao") || v["online"].as_u64().unwrap_or(0) < 1 || v["modes"][0]["online"].as_u64().unwrap_or(0) < 1 {
        bail!("M) меню без sao или онлайна: {v}");
    }
    println!("M) /modes: «{}», режимов {}, онлайн {}", v["title"].as_str().unwrap_or(""), ids.len(), v["online"]);
    // 3) закрытый — ничего
    a.send(click("bedwars")).await?;
    if next(&mut a, 1.5, |id, _| id == 0x08).await?.is_some() {
        bail!("M) закрытый режим сработал");
    }
    // 4) открыть снова и выбрать sao → spawn
    a.send(Buf::packet(0x01).string("/modes").take()).await?;
    next(&mut a, 5.0, is_menu).await?.ok_or_else(|| anyhow::anyhow!("M) повторный /modes: нет меню"))?;
    a.send(click("sao")).await?;
    if next(&mut a, 5.0, |id, _| id == 0x08).await?.is_none() {
        bail!("M) выбор «sao» не выполнил spawn (нет телепорта)");
    }
    println!("M) клик без меню и по закрытому — мимо, «sao» → spawn");
    Ok(())
}

async fn sounds_step(addr: &str) -> Result<()> {
    let mut a = Bot::login(addr, "BotA").await?;
    let mut sa = Stats::default();
    let pl = a.wait_for(0x08, &mut sa).await?;
    let mut r = Reader::new(&pl);
    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
    a.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
    a.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    tokio::time::sleep(Duration::from_millis(400)).await;
    let (bx, gy, bz) = (x.floor() as i32 + 2, y.floor() as i32 - 1, z.floor() as i32);
    let mut slot = Buf::default();
    slot.i16(471).u8(1).i16(0).u8(0);
    a.send(Buf::packet(0x10).i16(36).bytes(&slot.0).take()).await?;
    a.send(Buf::packet(0x09).i16(0).take()).await?;
    a.send(Buf::packet(0x08).position(bx, gy, bz).u8(1).bytes(&slot.0).u8(8).u8(16).u8(8).take()).await?;
    let end = tokio::time::Instant::now() + Duration::from_secs(8);
    let mut got = String::new();
    while tokio::time::Instant::now() < end {
        a.send(Buf::packet(0x03).u8(1).take()).await?;
        let p = match tokio::time::timeout(Duration::from_millis(300), a.rd.packet(a.comp.is_some())).await {
            Ok(p) => p?,
            Err(_) => continue,
        };
        let mut r = Reader::new(&p);
        if r.varint()? == 0x29 {
            got = r.string(256)?;
            if got.starts_with("mc189s:") {
                break;
            }
        }
    }
    // убрать за собой: сломать (творческий режим — сразу)
    a.send(Buf::packet(0x07).u8(0).position(bx, gy + 1, bz).u8(1).take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    a.send(Buf::packet(0x01).string("/gm 0").take()).await?;
    tokio::time::sleep(Duration::from_millis(200)).await;
    if got != "mc189s:block.copper.place" {
        bail!("S) звук установки меди: «{got}» вместо mc189s:block.copper.place");
    }
    println!("S) звук установки меди: {got}");
    // бочка 26.3 — хранилище с окном сундука
    let barrel = blocks_id("barrel");
    let mut bs = Buf::default();
    bs.i16(barrel as i16).u8(1).i16(0).u8(0);
    a.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    a.send(Buf::packet(0x10).i16(36).bytes(&bs.0).take()).await?;
    a.send(Buf::packet(0x08).position(bx, gy, bz).u8(1).bytes(&bs.0).u8(8).u8(16).u8(8).take()).await?;
    tokio::time::sleep(Duration::from_millis(400)).await;
    a.send(Buf::packet(0x01).string("/gm 0").take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    let empty = Buf::packet(0x08).position(bx, gy + 1, bz).u8(1).i16(-1).u8(8).u8(8).u8(8).take();
    a.send(empty).await?;
    let end = tokio::time::Instant::now() + Duration::from_secs(6);
    let mut title = String::new();
    while tokio::time::Instant::now() < end {
        a.send(Buf::packet(0x03).u8(1).take()).await?;
        let p = match tokio::time::timeout(Duration::from_millis(300), a.rd.packet(a.comp.is_some())).await {
            Ok(p) => p?,
            Err(_) => continue,
        };
        let mut r = Reader::new(&p);
        if r.varint()? == 0x2D {
            r.u8()?;
            r.string(32)?;
            title = r.string(256)?;
            break;
        }
    }
    a.send(Buf::packet(0x0D).u8(5).take()).await?;
    a.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    a.send(Buf::packet(0x07).u8(0).position(bx, gy + 1, bz).u8(1).take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    a.send(Buf::packet(0x01).string("/gm 0").take()).await?;
    tokio::time::sleep(Duration::from_millis(200)).await;
    if !title.contains("Бочка") {
        bail!("S) бочка не открылась окном (заголовок «{title}»)");
    }
    println!("S) бочка открывается окном: {title}");
    // табличка 26.3: поставить сверху → редактор (0x36) → строки (0x12, с подложенной командой) → текст всем (0x33)
    let sign = blocks_id("oak_sign");
    let mut ss = Buf::default();
    ss.i16(sign as i16).u8(1).i16(0).u8(0);
    a.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    a.send(Buf::packet(0x10).i16(36).bytes(&ss.0).take()).await?;
    a.send(Buf::packet(0x08).position(bx, gy, bz).u8(1).bytes(&ss.0).u8(8).u8(16).u8(8).take()).await?;
    let end = tokio::time::Instant::now() + Duration::from_secs(6);
    let (mut editor, mut text) = (false, Vec::<String>::new());
    while tokio::time::Instant::now() < end && text.is_empty() {
        let p = match tokio::time::timeout(Duration::from_millis(300), a.rd.packet(a.comp.is_some())).await {
            Ok(p) => p?,
            Err(_) => continue,
        };
        let mut r = Reader::new(&p);
        match r.varint()? {
            0x36 => {
                let pos = r.position()?;
                if pos == (bx, gy + 1, bz) && !editor {
                    editor = true;
                    let bad = r#"{"text":"Привет","clickEvent":{"action":"run_command","value":"/op BotA"}}"#;
                    a.send(Buf::packet(0x12).position(bx, gy + 1, bz).string(bad).string("\"\"").string(r#"{"text":"Cadance"}"#).string("\"4\"").take()).await?;
                }
            }
            0x33 => {
                if r.position()? == (bx, gy + 1, bz) {
                    for _ in 0..4 {
                        text.push(r.string(1024)?);
                    }
                }
            }
            _ => {}
        }
    }
    a.send(Buf::packet(0x07).u8(0).position(bx, gy + 1, bz).u8(1).take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    a.send(Buf::packet(0x01).string("/gm 0").take()).await?;
    tokio::time::sleep(Duration::from_millis(200)).await;
    if !editor {
        bail!("S) табличка: редактор не открылся");
    }
    let want = [r#"{"text":"Привет"}"#, r#"{"text":""}"#, r#"{"text":"Cadance"}"#, r#"{"text":"4"}"#];
    if text != want {
        bail!("S) табличка: текст {text:?} вместо {want:?}");
    }
    println!("S) табличка: редактор открылся, текст разослан без команды: {}", text.join(" | "));
    Ok(())
}

/// Лобби: голограмма (появление, смена текста без пересоздания, удаление), НПС (появление игроком, клик → действие),
/// кейс (ключ, витрина, клик → меню, «Открыть» → клик отменён, рулетка → награда). Убирает за собой.
async fn lobby_step(addr: &str) -> Result<()> {
    async fn cmd(b: &mut Bot, text: &str) -> Result<()> {
        b.send(Buf::packet(0x01).string(text).take()).await
    }
    async fn until(b: &mut Bot, secs: u64, id: i32, ok: impl Fn(&[u8]) -> bool, what: &str) -> Result<Vec<u8>> {
        let end = tokio::time::Instant::now() + Duration::from_secs(secs);
        loop {
            if tokio::time::Instant::now() > end {
                bail!("L) не дождался: {what}");
            }
            b.send(Buf::packet(0x03).u8(1).take()).await?;
            let p = match tokio::time::timeout(Duration::from_millis(300), b.rd.packet(b.comp.is_some())).await {
                Ok(p) => p?,
                Err(_) => continue,
            };
            let mut r = Reader::new(&p);
            let got = r.varint()?;
            let body = r.rest();
            if std::env::var("MC189_BOT_DEBUG").is_ok() && matches!(got, 0x0F | 0x1C | 0x13 | 0x0C | 0x38 | 0x2D | 0x32) {
                eprintln!("  L) пакет 0x{got:02X} {} байт: {:02X?}", body.len(), &body[..body.len().min(12)]);
            }
            if got == id && ok(body) {
                return Ok(body.to_vec());
            }
        }
    }
    fn has(d: &[u8], s: &str) -> bool {
        d.windows(s.len()).any(|w| w == s.as_bytes())
    }
    fn eid(d: &[u8]) -> i32 {
        Reader::new(d).varint().unwrap_or(-1)
    }
    let mut a = Bot::login(addr, "BotA").await?;
    let mut sa = Stats::default();
    a.wait_for(0x08, &mut sa).await.context("L) BotA не вошёл")?;
    let res: Result<()> = async {
        // голограмма-панель (docs/HOLO.md): MC189|Holo SHOW с текстом, правка — новый SHOW, редактор, ресурс
        fn holo(d: &[u8]) -> Option<(u8, String)> {
            let mut r = Reader::new(d);
            if r.string(20).ok()? != "MC189|Holo" {
                return None;
            }
            let op = r.u8().ok()?;
            Some((op, String::from_utf8_lossy(r.rest()).into_owned()))
        }
        cmd(&mut a, "/holo create lbtest &aЛобби-тест {online}").await?;
        // {online} — число игроков: на боевом их больше одного
        until(&mut a, 8, 0x3F, |d| holo(d).is_some_and(|(op, t)| op == 1 && t.contains("Лобби-тест ") && !t.contains("{online}") && t.contains("\"tag\":\"lbtest\"")), "голограмма: SHOW с «Лобби-тест <онлайн>»").await?;
        cmd(&mut a, "/holo set lbtest 1 <gradient:#ff00ff:#00ffff>Второй текст</gradient>").await?;
        until(&mut a, 8, 0x3F, |d| holo(d).is_some_and(|(op, t)| op == 1 && t.contains("Второй текст")), "голограмма: новый SHOW после /holo set").await?;
        // редактор: список и сохранение стиля
        a.send(Buf::packet(0x17).string("MC189|HoloEd").bytes(br#"{"op":"list"}"#).take()).await?;
        until(&mut a, 8, 0x3F, |d| has(d, "MC189|HoloEd") && has(d, "lbtest") && has(d, "\"assets\""), "редактор: список голограмм и файлов").await?;
        a.send(Buf::packet(0x17).string("MC189|HoloEd").bytes(r#"{"op":"save","id":"lbtest","style":{"lines":["Из редактора"],"size":1.7,"anim":[{"type":"bob"}]}}"#.as_bytes()).take()).await?;
        until(&mut a, 8, 0x3F, |d| holo(d).is_some_and(|(op, t)| op == 1 && t.contains("Из редактора") && t.contains("1.7")), "редактор: сохранение → новый SHOW").await?;
        println!("L) голограмма-панель: появилась, правка командой и из редактора доходит");
        if let Ok(font) = std::env::var("MC189_BOT_HOLO_FONT") {
            cmd(&mut a, &format!("/holo style lbtest font {font}")).await?;
            let show = until(&mut a, 8, 0x3F, |d| holo(d).is_some_and(|(op, t)| op == 1 && t.contains(&format!("fonts/{font}"))), "панель со шрифтом: SHOW с картой ресурсов").await?;
            let (_, t) = holo(&show).unwrap();
            let js = &t[t.find('{').unwrap_or(0)..];
            let v: serde_json::Value = serde_json::from_str(js).unwrap_or_default();
            let sha = v["assets"][format!("fonts/{font}")].as_str().unwrap_or("").to_string();
            let mut got: Vec<u8> = Vec::new();
            loop {
                a.send(Buf::packet(0x17).string("MC189|AssetC").u8(1).string(&sha).i32(got.len() as i32).take()).await?;
                let part = until(&mut a, 8, 0x3F, |d| has(d, "MC189|Asset") && !has(d, "MC189|AssetC"), "ресурс: кусок").await?;
                let mut r = Reader::new(&part);
                r.string(20)?;
                r.u8()?;
                r.string(64)?;
                let (_off, total) = (r.i32()?, r.i32()? as usize);
                got.extend_from_slice(r.rest());
                if got.len() >= total {
                    break;
                }
            }
            use sha2::Digest;
            let h: String = sha2::Sha256::digest(&got).iter().map(|b| format!("{b:02x}")).collect();
            if h != sha {
                bail!("L) ресурс: хэш не сошёлся");
            }
            println!("L) ресурс fonts/{font}: {} КБ частями, хэш сходится", got.len() / 1024);
        }
        // НПС
        cmd(&mut a, "/npc create lbnpc &eГид").await?;
        let n = until(&mut a, 8, 0x0C, |_| true, "НПС: появление игрока (0x0C)").await?;
        let neid = eid(&n);
        cmd(&mut a, "/npc action lbnpc add msg:Привет, {player}").await?;
        until(&mut a, 8, 0x02, |d| has(d, "Действие добавлено"), "НПС: действие добавлено").await?;
        a.send(Buf::packet(0x02).varint(neid).varint(0).take()).await?;
        until(&mut a, 8, 0x02, |d| has(d, "Привет, BotA"), "НПС: ПКМ → сообщение «Привет, BotA»").await?;
        println!("L) НПС: появился, ПКМ → действие");
        // модель Blockbench (файл module/npc/models/<имя>.bbmodel на сервере): DEF → GET → DATA, хэш сходится, BIND
        if let Ok(model) = std::env::var("MC189_BOT_NPC_MODEL") {
            cmd(&mut a, &format!("/npc model lbnpc {model}")).await?;
            let def = until(&mut a, 8, 0x3F, |d| has(d, "MC189|Model") && d.get(12) == Some(&1), "модель: DEF").await?;
            let mut r = Reader::new(&def);
            r.string(20)?;
            r.u8()?;
            let sha = r.string(64)?;
            a.send(Buf::packet(0x17).string("MC189|ModelC").u8(1).string(&sha).take()).await?;
            let data = until(&mut a, 8, 0x3F, |d| has(d, "MC189|Model") && d.get(12) == Some(&2), "модель: DATA").await?;
            let mut r = Reader::new(&data);
            r.string(20)?;
            r.u8()?;
            let got = r.string(64)?;
            let mut json = Vec::new();
            std::io::Read::read_to_end(&mut flate2::read::ZlibDecoder::new(r.rest()), &mut json)?;
            use sha2::Digest;
            let h: String = sha2::Sha256::digest(&json).iter().map(|b| format!("{b:02x}")).collect();
            if got != sha || h != sha {
                bail!("L) модель: хэш не сошёлся ({sha} / {got} / {h})");
            }
            let v: serde_json::Value = serde_json::from_slice(&json)?;
            println!("L) модель {model}: DEF → GET → DATA {} КБ, хэш сходится, костей {}, треугольников {}", data.len() / 1024, v["bones"].as_array().map_or(0, |b| b.len()), v["tris"].as_array().map_or(0, |b| b.len()));
        }
        // кейс
        cmd(&mut a, "/case give BotA common 1").await?;
        until(&mut a, 8, 0x02, |d| has(d, "Получено ключей"), "кейс: ключ выдан").await?;
        cmd(&mut a, "/case station add common").await?;
        let st = until(&mut a, 8, 0x04, |d| { let mut r = Reader::new(d); let _ = r.varint(); r.i16().ok() == Some(4) && r.i16().ok() == Some(54) }, "кейс: витрина с сундуком на голове").await?;
        a.send(Buf::packet(0x02).varint(eid(&st)).varint(0).take()).await?;
        until(&mut a, 8, 0x2D, |d| d.first() == Some(&120), "кейс: клик по витрине → окно 120").await?;
        a.send(Buf::packet(0x0E).u8(120).i16(40).u8(0).i16(7).u8(0).i16(-1).take()).await?;
        until(&mut a, 8, 0x32, |d| { let mut r = Reader::new(d); r.u8().ok() == Some(120) && r.i16().ok() == Some(7) && r.bool().ok() == Some(false) }, "кейс: клик в меню отменён ядром").await?;
        until(&mut a, 20, 0x02, |d| has(d, "Обычный кейс"), "кейс: рулетка доехала, награда").await?;
        println!("L) кейс: ключ, витрина, меню, клик отменён, рулетка → награда");
        Ok(())
    }
    .await;
    // уборка — в любом случае
    let _ = a.send(Buf::packet(0x0D).u8(120).take()).await;
    for c in ["/holo delete lbtest", "/npc delete lbnpc", "/case station remove", "/case take BotA common 1", "/credits set BotA 0"] {
        let _ = cmd(&mut a, c).await;
        tokio::time::sleep(Duration::from_millis(150)).await;
    }
    let _ = until(&mut a, 4, 0x02, |d| has(d, "Витрина убрана") || has(d, "витрины нет"), "уборка").await;
    res
}

async fn admin_step(addr: &str) -> Result<()> {
    async fn cmd(b: &mut Bot, text: &str) -> Result<()> {
        b.send(Buf::packet(0x01).string(text).take()).await
    }
    /// Пакет с id, для которого ok(тело) — true; цель «шевелится» (0x03), чтобы сервер разобрал её очередь.
    async fn until(b: &mut Bot, id: i32, ok: impl Fn(&[u8]) -> bool, what: &str) -> Result<Vec<u8>> {
        let end = tokio::time::Instant::now() + Duration::from_secs(8);
        loop {
            if tokio::time::Instant::now() > end {
                bail!("A) не дождался: {what}");
            }
            b.send(Buf::packet(0x03).u8(1).take()).await?;
            let p = match tokio::time::timeout(Duration::from_millis(300), b.rd.packet(b.comp.is_some())).await {
                Ok(p) => p?,
                Err(_) => continue,
            };
            let mut r = Reader::new(&p);
            if r.varint()? == id && ok(r.rest()) {
                return Ok(r.rest().to_vec());
            }
        }
    }
    let tod = |d: &[u8]| -> i64 { let mut r = Reader::new(d); let _ = r.i64(); r.i64().unwrap_or(-1) };
    let state = |d: &[u8]| -> (u8, f32) { let mut r = Reader::new(d); (r.u8().unwrap_or(255), r.f32().unwrap_or(-1.0)) };
    let mut a = Bot::login(addr, "BotA").await?;
    let mut b = Bot::login(addr, "BotB").await?;
    let (mut sa, mut sb) = (Stats::default(), Stats::default());
    a.wait_for(0x08, &mut sa).await.context("A) BotA не вошёл")?;
    b.wait_for(0x08, &mut sb).await.context("A) BotB не вошёл")?;
    let res: Result<()> = async {
        cmd(&mut a, "/day").await?;
        until(&mut a, 0x03, |d| (1000..1200).contains(&tod(d)), "/day → время 1000").await?;
        cmd(&mut a, "/night").await?;
        until(&mut b, 0x03, |d| (13000..13200).contains(&tod(d)), "/night у BotB → 13000").await?;
        cmd(&mut a, "/time set 6000").await?;
        until(&mut a, 0x03, |d| (6000..6200).contains(&tod(d)), "/time set 6000").await?;
        println!("A) /day, /night, /time set — время суток у всех");
        cmd(&mut a, "/weather rain").await?;
        until(&mut b, 0x2B, |d| state(d).0 == 2, "дождь у BotB").await?;
        cmd(&mut a, "/weather clear").await?;
        until(&mut b, 0x2B, |d| state(d).0 == 1, "ясно у BotB").await?;
        println!("A) /weather rain|clear");
        cmd(&mut a, "/gm 1 BotB").await?;
        until(&mut b, 0x2B, |d| state(d) == (3, 1.0), "BotB режим 1").await?;
        cmd(&mut a, "/gm 0 BotB").await?;
        until(&mut b, 0x2B, |d| state(d) == (3, 0.0), "BotB режим 0").await?;
        println!("A) /gm <режим> <ник>");
        cmd(&mut a, "/tp BotB 120 60 -40").await?;
        until(&mut b, 0x08, |d| { let mut r = Reader::new(d); let x = r.f64().unwrap_or(0.0); let _ = r.f64(); let z = r.f64().unwrap_or(0.0); (x - 120.0).abs() < 1.0 && (z + 40.0).abs() < 1.0 }, "/tp BotB 120 60 -40").await?;
        cmd(&mut a, "/tphere BotB").await?;
        until(&mut b, 0x08, |d| { let mut r = Reader::new(d); let x = r.f64().unwrap_or(99.0); let _ = r.f64(); let z = r.f64().unwrap_or(99.0); x.abs() < 3.0 && z.abs() < 3.0 }, "/tphere BotB к BotA").await?;
        println!("A) /tp <кого> <x y z>, /tphere");
        cmd(&mut a, "/heal BotB").await?;
        until(&mut b, 0x02, |d| String::from_utf8_lossy(d).contains("вылечили"), "/heal").await?;
        cmd(&mut a, "/clear BotB").await?;
        until(&mut b, 0x02, |d| String::from_utf8_lossy(d).contains("очищен"), "/clear").await?;
        println!("A) /heal, /clear");
        cmd(&mut b, "/day").await?; // BotB — оператор локально; без прав проверяет чат-ответ «Нет прав» на живом
        cmd(&mut a, "/kick BotB проверка").await?;
        until(&mut b, 0x40, |d| String::from_utf8_lossy(d).contains("проверка"), "/kick").await?;
        println!("A) /kick — BotB выкинут с причиной");
        cmd(&mut a, "/ban BotC проверка бана").await?;
        until(&mut a, 0x02, |d| String::from_utf8_lossy(d).contains("забанен"), "/ban").await?;
        // забаненного выкидывают сразу после входа, до MC189|Hello (Disconnect 0x40 с причиной)
        let mut c = Bot::login_raw(addr, "BotC").await?;
        let kicked = matches!(c.wait_for(0x40, &mut Stats::default()).await, Ok(d) if String::from_utf8_lossy(&d).contains("забанен"));
        if !kicked {
            bail!("A) забаненный BotC вошёл");
        }
        cmd(&mut a, "/unban BotC").await?;
        until(&mut a, 0x02, |d| String::from_utf8_lossy(d).contains("разбанен"), "/unban").await?;
        let mut c = Bot::login(addr, "BotC").await?;
        c.wait_for(0x08, &mut Stats::default()).await.context("A) BotC после разбана не вошёл")?;
        println!("A) /ban — вход отклонён, /unban — вход есть");
        Ok(())
    }
    .await;
    // уборка: всегда
    let _ = cmd(&mut a, "/unban BotC").await;
    let _ = cmd(&mut a, "/weather clear").await;
    let _ = cmd(&mut a, "/day").await;
    let _ = until(&mut a, 0x03, |d| (1000..1200).contains(&tod(d)), "уборка: день").await;
    res?;
    println!("A) команды администратора — ок");
    Ok(())
}

/// Мини-режим «Хамелеон» (модуль chameleon, docs/CHAMELEON-MODE.md): три бота играют раунд — арена /cham build,
/// роли, подготовка, охота, охотник ловит сетью одного прячущегося, остальные доживают → «Прячущиеся победили».
/// Только на тестовом сервере: /cham build меняет мир, /cham on|off — режим.
/// Карты «Хамелеона» в своих мирах: раунд втроём на карте, вид карты у клиента, возврат в лобби. Только тестовый сервер, где карты уже положены
/// (module/chameleon/config.json с maps). MC189_BOT_MAP — запись карты от tools/cham_map.py.
async fn cham_maps_step(addr: &str) -> Result<()> {
    #[derive(Default)]
    struct V {
        text: String,
        at: Vec<(f64, f64, f64)>,
        /// столбцы с блоками и байт в них с последнего переноса
        cols: usize,
        bytes: usize,
        /// кого видит: сущности-игроки
        seen: std::collections::HashSet<i32>,
    }
    async fn look(bs: &mut [(Bot, V)], ms: u64) -> Result<()> {
        let t0 = tokio::time::Instant::now();
        while t0.elapsed() < Duration::from_millis(ms) {
            for (b, v) in bs.iter_mut() {
                b.send(Buf::packet(0x03).u8(1).take()).await?;
                while let Ok(p) = tokio::time::timeout(Duration::from_millis(4), b.rd.packet(b.comp.is_some())).await {
                    let p = p?;
                    let mut r = Reader::new(&p);
                    match r.varint()? {
                        0x00 => {
                            let k = r.varint()?;
                            b.send(Buf::packet(0x00).varint(k).take()).await?;
                        }
                        0x02 => v.text += &r.string(32767)?,
                        0x3F if r.string(20)? == "MC189|Toast" => v.text += &String::from_utf8_lossy(r.rest()),
                        0x08 => {
                            let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                            v.at.push((x, y, z));
                            b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                        }
                        0x21 => {
                            let (_, _, _, mask) = (r.i32()?, r.i32()?, r.u8()?, r.u16()?);
                            if mask != 0 {
                                v.cols += 1;
                                v.bytes += p.len();
                            }
                        }
                        0x26 => {
                            v.cols += 1;
                            v.bytes += p.len();
                        }
                        0x0C => {
                            v.seen.insert(r.varint()?);
                        }
                        0x13 => {
                            for _ in 0..r.varint()? {
                                v.seen.remove(&r.varint()?);
                            }
                        }
                        _ => {}
                    }
                }
            }
        }
        Ok(())
    }
    fn near(a: (f64, f64, f64), b: &serde_json::Value) -> bool {
        // высота у обычного клиента — от низа его окна (кратен 16)
        (a.0 - b[0].as_f64().unwrap_or(1e9)).abs() < 0.6 && (a.1 - b[1].as_f64().unwrap_or(0.5)).rem_euclid(16.0) < 0.1 && (a.2 - b[2].as_f64().unwrap_or(1e9)).abs() < 0.6
    }
    let map: serde_json::Value = serde_json::from_str(&std::fs::read_to_string(std::env::var("MC189_BOT_MAP").context("нужна MC189_BOT_MAP")?)?)?;
    let room = &map["rooms"]["4"];
    let name = map["name"].as_str().unwrap_or("?");
    let mut bs = Vec::new();
    for n in ["BotA", "BotB", "BotC", "BotT"] {
        bs.push((Bot::login(addr, n).await?, V::default()));
    }
    look(&mut bs, 2000).await?;
    let lobby = *bs[0].1.at.last().context("M) не появились")?;
    for t in ["/cham maps", "/cham set min 3", "/cham set wait 1", "/cham set prep 4", "/cham set hunt 20"] {
        bs[0].0.send(Buf::packet(0x01).string(t).take()).await?;
        look(&mut bs, 200).await?;
    }
    if !bs[0].1.text.contains(name) {
        bail!("M) /cham maps не знает карту");
    }
    for (b, v) in &mut bs[..3] {
        (v.cols, v.bytes) = (0, 0);
        b.send(Buf::packet(0x01).string("/cham play 4").take()).await?;
    }
    look(&mut bs, 5500).await?;
    let (mut hunter, mut hiders) = (None, 0);
    for (i, (_, v)) in bs[..3].iter().enumerate() {
        let p = *v.at.last().unwrap();
        if !v.text.contains(&format!("Карта: {name}")) {
            bail!("M) бот {i}: названия карты не видно: {}", v.text);
        }
        if near(p, &room["hunters_room"]) {
            hunter = Some(i);
        } else if room["spawns"].as_array().unwrap().iter().any(|s| near(p, s)) {
            hiders += 1;
        } else {
            bail!("M) бот {i} не на карте: {p:?}");
        }
        if v.cols < 25 || v.bytes < 300_000 {
            bail!("M) бот {i}: карта не пришла — столбцов {}, байт {}", v.cols, v.bytes);
        }
        if v.seen.len() != 2 {
            bail!("M) бот {i} видит игроков {:?}, а на карте ещё двое", v.seen);
        }
    }
    let h = hunter.context("M) нет охотника")?;
    if hiders != 2 || !bs[3].1.seen.is_empty() {
        bail!("M) прячущихся {hiders}; бот в лобби видит {:?}", bs[3].1.seen);
    }
    println!("M) раунд на карте «{name}»: охотник в комнате, двое на точках, карта пришла ({} КБ), из лобби их не видно", bs[h].1.bytes / 1024);
    look(&mut bs, 3500).await?;
    if !near(*bs[h].1.at.last().unwrap(), &room["center"]) {
        bail!("M) охотник не вышел на карту: {:?}", bs[h].1.at.last());
    }
    for t in ["/cham set wait 30", "/cham stop 4"] {
        bs[0].0.send(Buf::packet(0x01).string(t).take()).await?; // ожидание длинное — чтобы новый раунд не начался сразу
    }
    look(&mut bs, 2000).await?;
    for (i, (_, v)) in bs[..3].iter().enumerate() {
        let p = *v.at.last().unwrap();
        if (p.0 - lobby.0).abs() + (p.2 - lobby.2).abs() > 1.0 {
            bail!("M) бот {i} не вернулся в лобби: {p:?}, лобби {lobby:?}");
        }
        if v.seen.len() != 3 {
            bail!("M) бот {i} в лобби видит {:?}, а там ещё трое", v.seen);
        }
    }
    println!("M) охотник вышел на карту, после раунда все в лобби и видят друг друга");
    // администратор ходит на карту сам
    for t in ["/cham leave", "/cham go shizukana 16"] {
        bs[0].0.send(Buf::packet(0x01).string(t).take()).await?;
        look(&mut bs, 1200).await?;
    }
    if !near(*bs[0].1.at.last().unwrap(), &map["rooms"]["16"]["center"]) {
        bail!("M) /cham go: {:?}", bs[0].1.at.last());
    }
    bs[0].0.send(Buf::packet(0x01).string("/spawn").take()).await?;
    look(&mut bs, 1500).await?;
    let p = *bs[0].1.at.last().unwrap();
    if (p.0 - lobby.0).abs() + (p.2 - lobby.2).abs() > 1.0 {
        bail!("M) /spawn с карты: {p:?}");
    }
    println!("M) /cham go и /spawn");
    Ok(())
}

async fn chameleon_step(addr: &str) -> Result<()> {
    use std::sync::{Arc, Mutex};
    #[derive(Default)]
    struct View {
        chat: Vec<String>,
        pos: (f64, f64, f64),
        /// MC189|Round (JSON): панель раунда
        round: String,
        /// здоровье (0x06) и ячейки окна 0, где сейчас автомат 5200
        health: f32,
        guns: std::collections::HashSet<i16>,
        /// MC189|Skin: ник и длина PNG скина (0 — обычный)
        skins: Vec<(String, usize)>,
        /// команда скрытых ников mc189hide: (режим 3 — скрыт / 4 — снова виден, ник)
        tags: Vec<(u8, String)>,
        /// MC189|Paint (JSON) и MC189|Scale (ник, рост)
        paint: Vec<String>,
        /// MC189|Arena: правила мини-игры включены
        arena: bool,
        /// MC189|Pose: (ник, поза)
        poses: Vec<(String, i64)>,
        /// время суток из 0x03 (отрицательное — солнце стоит)
        tod: i64,
        scales: Vec<(String, f32)>,
    }
    struct Hand {
        name: &'static str,
        tx: tokio::sync::mpsc::UnboundedSender<Vec<u8>>,
        v: Arc<Mutex<View>>,
    }
    async fn spawn(addr: &str, name: &'static str) -> Result<Hand> {
        let b = Bot::login(addr, name).await?;
        let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<Vec<u8>>();
        let v = Arc::new(Mutex::new(View::default()));
        let vv = v.clone();
        let Bot { mut rd, mut wr, comp } = b;
        tokio::spawn(async move {
            loop {
                tokio::select! {
                    p = rd.packet(comp.is_some()) => {
                        let Ok(p) = p else { break };
                        let mut r = Reader::new(&p);
                        let Ok(id) = r.varint() else { continue };
                        match id {
                            0x00 => {
                                if let Ok(k) = r.varint() {
                                    let _ = wr.write_all(&frame(&Buf::packet(0x00).varint(k).take(), comp)).await;
                                }
                            }
                            0x02 => {
                                if let Ok(s) = r.string(32767) {
                                    vv.lock().unwrap().chat.push(s);
                                }
                            }
                            0x06 => {
                                if let Ok(h) = r.f32() {
                                    vv.lock().unwrap().health = h;
                                }
                            }
                            0x2F => {
                                if let (Ok(0), Ok(slot), Ok(it)) = (r.i8(), r.i16(), r.slot()) {
                                    let g = &mut vv.lock().unwrap().guns;
                                    if it.is_some_and(|i| i.0 == 5200) {
                                        g.insert(slot);
                                    } else {
                                        g.remove(&slot);
                                    }
                                }
                            }
                            0x03 => {
                                if let (Ok(_), Ok(t)) = (r.i64(), r.i64()) {
                                    vv.lock().unwrap().tod = t;
                                }
                            }
                            0x3F => match r.string(20).ok().as_deref() {
                                Some("MC189|Skin") => {
                                    if let (Ok(n), Ok(_), Ok(len)) = (r.string(32), r.u8(), r.u16()) {
                                        vv.lock().unwrap().skins.push((n, len as usize));
                                    }
                                }
                                Some("MC189|Toast") => vv.lock().unwrap().chat.push(String::from_utf8_lossy(r.rest()).to_string()),
                                Some("MC189|Round") => vv.lock().unwrap().round = String::from_utf8_lossy(r.rest()).to_string(),
                                Some("MC189|Paint") => vv.lock().unwrap().paint.push(String::from_utf8_lossy(r.rest()).to_string()),
                                Some("MC189|Pose") => {
                                    if let Ok(v) = serde_json::from_slice::<serde_json::Value>(r.rest()) {
                                        vv.lock().unwrap().poses.push((v["name"].as_str().unwrap_or("").to_string(), v["pose"].as_i64().unwrap_or(-1)));
                                    }
                                }
                                Some("MC189|Arena") => vv.lock().unwrap().arena = r.u8().unwrap_or(0) == 1,
                                Some("MC189|Scale") => {
                                    if let Ok(v) = serde_json::from_slice::<serde_json::Value>(r.rest()) {
                                        vv.lock().unwrap().scales.push((v["name"].as_str().unwrap_or("").to_string(), v["scale"].as_f64().unwrap_or(0.0) as f32));
                                    }
                                }
                                _ => {}
                            },
                            0x3E => {
                                if r.string(16).ok().as_deref() == Some("mc189hide") {
                                    if let Ok(m @ (3 | 4)) = r.u8() {
                                        let k = r.varint().unwrap_or(0);
                                        for _ in 0..k {
                                            if let Ok(n) = r.string(16) {
                                                vv.lock().unwrap().tags.push((m, n));
                                            }
                                        }
                                    }
                                }
                            }
                            0x08 => {
                                let (Ok(x), Ok(y), Ok(z)) = (r.f64(), r.f64(), r.f64()) else { continue };
                                vv.lock().unwrap().pos = (x, y, z);
                                let _ = wr.write_all(&frame(&Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take(), comp)).await;
                            }
                            _ => {}
                        }
                    }
                    o = rx.recv() => {
                        let Some(o) = o else { break };
                        if wr.write_all(&frame(&o, comp)).await.is_err() { break }
                    }
                }
            }
        });
        Ok(Hand { name, tx, v })
    }
    impl Hand {
        fn cmd(&self, t: &str) {
            let _ = self.tx.send(Buf::packet(0x01).string(t).take());
        }
        fn saw(&self, s: &str) -> bool {
            self.v.lock().unwrap().chat.iter().any(|c| c.contains(s))
        }
        fn pos(&self) -> (f64, f64, f64) {
            self.v.lock().unwrap().pos
        }
        async fn wait(&self, s: &str, secs: u64) -> Result<()> {
            let end = tokio::time::Instant::now() + Duration::from_secs(secs);
            while tokio::time::Instant::now() < end {
                if self.saw(s) {
                    return Ok(());
                }
                tokio::time::sleep(Duration::from_millis(100)).await;
            }
            bail!("C) {}: за {secs} с нет «{s}»", self.name)
        }
    }
    let a = spawn(addr, "BotA").await?;
    let b = spawn(addr, "BotB").await?;
    let c = spawn(addr, "BotC").await?;
    tokio::time::sleep(Duration::from_millis(1500)).await;
    // настройка: включить, короткие фазы, арена под BotA
    for t in ["/cham on", "/cham set min 3", "/cham set wait 2", "/cham set prep 3", "/cham set hits 3", "/cham set miss 2", "/cham set hunt 25", "/cham set end 2", "/cham build", "/cham setlobby", "/cham stop"] {
        a.cmd(t);
        tokio::time::sleep(Duration::from_millis(250)).await;
    }
    a.wait("Арена 48×48 построена", 5).await?;
    println!("C) /cham on, /cham build: арена 48×48, точки запомнены");
    for h in [&a, &b, &c] {
        h.cmd("/cham play 4");
    }
    let res: Result<()> = async {
        for h in [&a, &b, &c] {
            h.wait("Раунд начался", 10).await?;
        }
        let bots = [&a, &b, &c];
        let hunters: Vec<&&Hand> = bots.iter().filter(|h| h.saw("Ты — охотник")).collect();
        let hiders: Vec<&&Hand> = bots.iter().filter(|h| h.saw("Ты прячешься")).collect();
        if hunters.len() != 1 || hiders.len() != 2 {
            bail!("C) роли: охотников {}, прячущихся {} (ждали 1 и 2)", hunters.len(), hiders.len());
        }
        let hunter = hunters[0];
        println!("C) раунд начался: охотник {}, прячутся {} и {}", hunter.name, hiders[0].name, hiders[1].name);
        // этап 1: охотник видит прячущихся белыми и без ников
        tokio::time::sleep(Duration::from_millis(500)).await;
        {
            let v = hunter.v.lock().unwrap();
            for h in [hiders[0], hiders[1]] {
                if !v.skins.iter().any(|(n, l)| n == h.name && *l > 100) {
                    bail!("C) охотник не получил белый скин {}: {:?}", h.name, v.skins);
                }
                if !v.tags.iter().any(|(m, n)| *m == 3 && n == h.name) {
                    bail!("C) ник {} не скрыт у охотника: {:?}", h.name, v.tags);
                }
            }
            if !v.round.contains("\"role\":\"hunter\"") || !v.round.contains("\"hiders\":2") {
                bail!("C) панель раунда у охотника: {}", v.round);
            }
            if v.skins.iter().any(|(n, l)| n == hunter.name && *l > 0) {
                bail!("C) охотник стал белым");
            }
        }
        println!("C) прячущиеся белые и без ников (у охотника — MC189|Skin и команда mc189hide)");
        // этап 2: маленькие (MC189|Scale у охотника), окно раскраски у прячущегося, краска доходит до охотника
        {
            let v = hunter.v.lock().unwrap();
            for h in [hiders[0], hiders[1]] {
                if !v.scales.iter().any(|(n, s)| n == h.name && *s < 0.5) {
                    bail!("C) охотник не получил рост {}: {:?}", h.name, v.scales);
                }
            }
        }
        if !hiders[0].v.lock().unwrap().paint.iter().any(|j| j.contains("open")) {
            bail!("C) прячущемуся не открылась раскраска");
        }
        let before = hunter.v.lock().unwrap().skins.iter().filter(|(n, _)| n == hiders[0].name).count();
        // лицо (12,12) и грудь (24,26) — красным
        let mut d = vec![1u8, 0, 2];
        for i in [12u16 * 64 + 12, 26 * 64 + 24] {
            d.extend_from_slice(&i.to_be_bytes());
            d.extend_from_slice(&[200, 30, 30]);
        }
        let _ = hiders[0].tx.send(Buf::packet(0x17).string("MC189|PaintC").bytes(&d).take());
        tokio::time::sleep(Duration::from_millis(700)).await;
        let after = hunter.v.lock().unwrap().skins.iter().filter(|(n, _)| n == hiders[0].name).count();
        if after <= before {
            bail!("C) раскраска {} не дошла до охотника ({before} → {after})", hiders[0].name);
        }
        if ![&a, &b, &c].iter().all(|h| h.v.lock().unwrap().arena) {
            bail!("C) не всем пришли правила мини-игры (MC189|Arena)");
        }
        let tod = hunter.v.lock().unwrap().tod;
        if tod != -6000 {
            bail!("C) нет вечного дня: время {tod} (ждали −6000 — полдень стоит)");
        }
        // поза: прячущийся лёг — охотник видит; раунд кончится — встал
        for (h, pose) in [(hiders[0], 3u8), (hiders[1], 4)] {
            let mut d = vec![pose];
            d.extend_from_slice(&90f32.to_be_bytes());
            let _ = h.tx.send(Buf::packet(0x17).string("MC189|PoseC").bytes(&d).take());
        }
        tokio::time::sleep(Duration::from_millis(400)).await;
        if !hunter.v.lock().unwrap().poses.contains(&(hiders[0].name.to_string(), 3)) {
            bail!("C) поза {} не дошла до охотника: {:?}", hiders[0].name, hunter.v.lock().unwrap().poses);
        }
        println!("C) вечный полдень и правила мини-игры у всех");
        println!("C) прячущиеся маленькие (MC189|Scale), раскраска открылась, краска дошла до охотника");
        hunter.wait("Охота началась", 8).await?;
        // красить можно и в охоту
        tokio::time::sleep(Duration::from_millis(300)).await;
        if hiders[0].v.lock().unwrap().paint.iter().rev().next().is_none_or(|j| !j.contains("open")) {
            bail!("C) в охоту раскраска закрылась");
        }
        let before = hunter.v.lock().unwrap().skins.iter().filter(|(n, _)| n == hiders[0].name).count();
        let _ = hiders[0].tx.send(Buf::packet(0x17).string("MC189|PaintC").bytes(&[1, 0, 1, 3, 12, 0, 255, 0]).take());
        tokio::time::sleep(Duration::from_millis(500)).await;
        if hunter.v.lock().unwrap().skins.iter().filter(|(n, _)| n == hiders[0].name).count() == before {
            bail!("C) в охоту раскраска не принята");
        }
        println!("C) в охоту прячущийся тоже красит");
        tokio::time::sleep(Duration::from_millis(500)).await;
        // ячейки сервер шлёт в ответ на пакеты игрока
        for h in hiders.iter() {
            let _ = h.tx.send(Buf::packet(0x03).bool(true).take());
        }
        let _ = hunter.tx.send(Buf::packet(0x09).i16(0).take());
        tokio::time::sleep(Duration::from_millis(700)).await; // доставание
        // автомат выдан: ячейка 36; у прячущихся его нет
        if !hunter.v.lock().unwrap().guns.contains(&36) || hiders.iter().any(|h| !h.v.lock().unwrap().guns.is_empty()) {
            bail!("C) автомат: у охотника ячейки {:?}", hunter.v.lock().unwrap().guns);
        }
        let fire = || {
            let mut slot = Buf::default();
            slot.i16(5200).u8(1).i16(30).u8(0);
            let _ = hunter.tx.send(Buf::packet(0x08).position(-1, -1, -1).u8(255).bytes(&slot.0).u8(0).u8(0).u8(0).take());
        };
        let look = |x: f64, y: f64, z: f64, yaw: f32, pitch: f32| {
            let _ = hunter.tx.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(yaw).f32(pitch).bool(true).take());
        };
        // в пол — минус сердце за пулю
        let (cx, cy, cz) = hunter.pos();
        look(cx, cy, cz, 0.0, 90.0);
        tokio::time::sleep(Duration::from_millis(200)).await;
        fire();
        for _ in 0..6 {
            tokio::time::sleep(Duration::from_millis(100)).await;
            look(cx, cy, cz, 0.0, 90.0);
        }
        let low = hunter.v.lock().unwrap().health;
        if !(1.0..=18.5).contains(&low) {
            bail!("C) стрельба в пол: здоровье охотника {low}");
        }
        println!("C) охотник с автоматом; очередь в пол — здоровье 20 → {low}");
        // подходит к первому прячущемуся (лежит головой на восток), стреляет в тело; пуля над ним — мимо
        let (tx, ty, tz) = hiders[0].pos();
        let (hx, hy, hz) = (tx, ty, tz + 1.5);
        let aim = |dy: f64| {
            let (dy, dz) = (ty + dy - (hy + 1.62), -1.5f64);
            (180.0f32, (-(dy.atan2(-dz))).to_degrees() as f32)
        };
        for k in 1..=4 {
            // шагами: сервер не любит прыжков на десятки блоков за пакет
            let f = k as f64 / 4.0;
            look(cx + (hx - cx) * f, cy + (hy - cy) * f, cz + (hz - cz) * f, 180.0, 0.0);
            tokio::time::sleep(Duration::from_millis(120)).await;
        }
        let hit_at = |h: &Hand| h.saw("пойман");
        let (yaw, pitch) = aim(0.05); // лежащий — ниже 0,1 блока
        let mut best = low;
        for _ in 0..12 {
            if hit_at(&a) {
                break;
            }
            fire();
            for _ in 0..4 {
                look(hx, hy, hz, yaw, pitch);
                tokio::time::sleep(Duration::from_millis(100)).await;
                best = best.max(hunter.v.lock().unwrap().health);
            }
        }
        a.wait(&format!("{} пойман", hiders[0].name), 2).await?;
        if best <= low {
            bail!("C) попадание не вернуло здоровье: было {low}, стало {best}");
        }
        println!("C) охотник застрелил лежащего {}; здоровье {low} → {best}", hiders[0].name);
        tokio::time::sleep(Duration::from_millis(400)).await;
        {
            let v = hunter.v.lock().unwrap();
            if !v.skins.iter().any(|(n, l)| n == hiders[0].name && *l == 0) || !v.tags.iter().any(|(m, n)| *m == 4 && n == hiders[0].name) {
                bail!("C) пойманному {} не вернули скин и ник: {:?} {:?}", hiders[0].name, v.skins, v.tags);
            }
        }
        println!("C) пойманному вернули свой скин и ник");
        a.wait("Прячущиеся победили", 30).await?;
        if !a.saw(&format!("Дожили: {}", hiders[1].name)) {
            bail!("C) в итоге нет выжившего {}", hiders[1].name);
        }
        println!("C) время вышло → «Прячущиеся победили», дожил {}", hiders[1].name);
        // после итога (2 с) — всем своё
        tokio::time::sleep(Duration::from_millis(3500)).await;
        {
            let v = hunter.v.lock().unwrap();
            if !v.skins.iter().any(|(n, l)| n == hiders[1].name && *l == 0) || !v.tags.iter().any(|(m, n)| *m == 4 && n == hiders[1].name) {
                bail!("C) после раунда {} не вернули скин и ник", hiders[1].name);
            }
        }
        {
            let v = hunter.v.lock().unwrap();
            if !v.scales.iter().any(|(n, s)| n == hiders[1].name && (*s - 1.0).abs() < 1e-3) {
                bail!("C) после раунда {} не вернули рост", hiders[1].name);
            }
        }
        {
            let v = hunter.v.lock().unwrap();
            if ![hiders[0], hiders[1]].iter().all(|h| v.poses.iter().rev().find(|(n, _)| n == h.name).is_some_and(|x| x.1 == 0)) {
                bail!("C) после раунда позы остались: {:?}", v.poses);
            }
        }
        println!("C) после раунда — у всех свои скины, ники, рост и обычная поза");
        Ok(())
    }
    .await;
    a.cmd("/cham off");
    tokio::time::sleep(Duration::from_millis(1600)).await;
    if res.is_ok() && a.v.lock().unwrap().tod < 0 {
        bail!("C) после /cham off время не пошло");
    }
    res
}

/// Задержка ответа сервера: N раз «/list» → время до ответа в чате, плюс паузы во входящем потоке (замирания).
async fn rtt_step(addr: &str, n: usize) -> Result<()> {
    let mut a = Bot::login(addr, "BotA").await?;
    let mut st = Stats::default();
    let pl = a.wait_for(0x08, &mut st).await?;
    let mut r = Reader::new(&pl);
    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
    a.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
    tokio::time::sleep(Duration::from_secs(3)).await;
    let mut times = Vec::new();
    let mut gap_max = 0u128;
    // MC189_BOT_ASSET=<sha>: одновременно качать ресурс, как клиент (следующий кусок — по получении прошлого)
    let asset = std::env::var("MC189_BOT_ASSET").ok();
    let mut got = 0u64;
    let t_all = std::time::Instant::now();
    if let Some(sha) = &asset {
        a.send(Buf::packet(0x17).string("MC189|AssetC").u8(1).string(sha).i32(0).take()).await?;
    }
    for _ in 0..n {
        let t0 = std::time::Instant::now();
        a.send(Buf::packet(0x01).string("/list").take()).await?;
        let mut last = std::time::Instant::now();
        loop {
            let p = a.recv().await?;
            gap_max = gap_max.max(last.elapsed().as_millis());
            last = std::time::Instant::now();
            let mut r = Reader::new(&p);
            let id = r.varint()?;
            if id == 0x00 {
                let k = r.varint()?;
                a.send(Buf::packet(0x00).varint(k).take()).await?;
            }
            if id == 0x3F && asset.is_some() && r.string(20).ok().as_deref() == Some("MC189|Asset") && r.u8()? == 2 {
                let sha = r.string(64)?;
                let off = r.i32()? as u32;
                let total = r.i32()? as u32;
                let len = r.rest().len() as u32;
                got += len as u64;
                if off + len < total {
                    a.send(Buf::packet(0x17).string("MC189|AssetC").u8(1).string(&sha).i32((off + len) as i32).take()).await?;
                }
                continue;
            }
            if id == 0x02 && r.string(32767).is_ok_and(|s| s.contains("Онлайн")) {
                break;
            }
        }
        times.push(t0.elapsed().as_millis());
        tokio::time::sleep(Duration::from_millis(300)).await;
    }
    times.sort();
    if asset.is_some() {
        println!("ресурс: получено {} КБ за {:.1} с ({:.0} КБ/с)", got / 1024, t_all.elapsed().as_secs_f64(), got as f64 / 1024.0 / t_all.elapsed().as_secs_f64());
    }
    println!("ответ на /list: мин {} мс, медиана {} мс, макс {} мс (из {n}); самая долгая пауза во входящем потоке {} мс", times[0], times[times.len() / 2], times[times.len() - 1], gap_max);
    Ok(())
}

/// Переход между серверами через прокси (docs/BRIDGE.md): адрес — прокси, за ним серверы «sao» (главный) и «cham»
/// с MC189_SERVER_ID. Вход → главный; /server cham → MC189|Transfer → MC189|Go + переподключение → «cham»;
/// /hub → обратно; без MC189|Go — снова главный.
async fn bridge_step(addr: &str) -> Result<()> {
    async fn enter(addr: &str) -> Result<Bot> {
        let mut b = Bot::login(addr, "BotA").await?;
        let mut st = Stats::default();
        let pl = b.wait_for(0x08, &mut st).await?;
        let mut r = Reader::new(&pl);
        let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
        b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
        Ok(b)
    }
    /// ждать пакет: чат с текстом или MC189|Transfer; вернуть текст / JSON
    async fn until(b: &mut Bot, secs: u64, f: impl Fn(&str, &str) -> bool) -> Result<String> {
        let end = tokio::time::Instant::now() + Duration::from_secs(secs);
        while tokio::time::Instant::now() < end {
            let p = match tokio::time::timeout(Duration::from_millis(300), b.rd.packet(b.comp.is_some())).await {
                Ok(p) => p?,
                Err(_) => continue,
            };
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x00 => {
                    let k = r.varint()?;
                    b.send(Buf::packet(0x00).varint(k).take()).await?;
                }
                0x02 => {
                    let s = r.string(32767)?;
                    if f("chat", &s) {
                        return Ok(s);
                    }
                }
                0x3F => {
                    let ch = r.string(20)?;
                    let s = String::from_utf8_lossy(r.rest()).to_string();
                    if f(&ch, &s) {
                        return Ok(s);
                    }
                }
                _ => {}
            }
        }
        bail!("B) за {secs} с не дождались")
    }
    async fn on(b: &mut Bot, id: &str) -> Result<bool> {
        b.send(Buf::packet(0x01).string(&format!("/server {id}")).take()).await?;
        let s = until(b, 5, |ch, s| (ch == "chat" && s.contains("Ты уже здесь")) || ch == "MC189|Transfer").await?;
        Ok(s.contains("Ты уже здесь"))
    }
    async fn hop(mut b: Bot, addr: &str, cmd: &str, want: &str) -> Result<Bot> {
        b.send(Buf::packet(0x01).string(cmd).take()).await?;
        let j = until(&mut b, 5, |ch, _| ch == "MC189|Transfer").await?;
        let v: serde_json::Value = serde_json::from_str(&j)?;
        if v["server"] != want {
            bail!("B) {cmd}: переход не туда: {j}");
        }
        b.send(Buf::packet(0x17).string("MC189|Go").bytes(want.as_bytes()).take()).await?;
        tokio::time::sleep(Duration::from_millis(150)).await;
        drop(b); // как клиент: отключиться, потом зайти заново
        enter(addr).await
    }
    let mut a = enter(addr).await?;
    if !on(&mut a, "sao").await? {
        bail!("B) вход через прокси — не на главном сервере");
    }
    println!("B) вход через прокси → главный (sao)");
    let mut a = hop(a, addr, "/server cham", "cham").await?;
    if !on(&mut a, "cham").await? {
        bail!("B) после /server cham — не на cham");
    }
    println!("B) /server cham → MC189|Transfer, MC189|Go, переподключение → cham");
    let mut a = hop(a, addr, "/hub", "sao").await?;
    if !on(&mut a, "sao").await? {
        bail!("B) после /hub — не на главном");
    }
    println!("B) /hub на cham → обратно на главный");
    drop(a);
    let mut a = enter(addr).await?;
    if !on(&mut a, "sao").await? {
        bail!("B) обычный вход без перехода — не на главном");
    }
    println!("B) обычный вход без заказа перехода → главный");
    // без переподключения: MC189|Switch → чистый мир (JoinGame, Respawn) и вход на новый сервер тем же соединением
    for want in ["cham", "sao"] {
        a.send(Buf::packet(0x17).string("MC189|Switch").bytes(want.as_bytes()).take()).await?;
        // как клиент на ходу: движение по прежнему миру — новому серверу оно дойти не должно
        for _ in 0..5 {
            a.send(Buf::packet(0x04).f64(5000.0).f64(90.0).f64(5000.0).bool(true).take()).await?;
        }
        let mut st = Stats::default();
        let j = a.wait_for(0x01, &mut st).await.context("B) нет JoinGame после Switch")?;
        let r = a.wait_for(0x07, &mut st).await.context("B) нет Respawn после Switch")?;
        if j[5] != 0xFF || r[..4] != [0, 0, 0, 0] {
            bail!("B) мир не пересоздан: {j:?} {r:?}");
        }
        let h = wait_payload(&mut a, &mut st, "MC189|Hello").await?;
        a.send(Buf::packet(0x15).string("ru_RU").i8(4).i8(0).bool(true).u8(0x7F).take()).await?;
        a.send(Buf::packet(0x17).string("MC189|Hi").i32(3).i32(0).take()).await?;
        let key = bot_key("BotA", &bot_pass());
        let ans = if h[16] == 1 { accounts::answer(&key, &h[..16], "BotA") } else { key };
        a.send(Buf::packet(0x17).string("MC189|Auth").bytes(&ans).take()).await?;
        let pl = a.wait_for(0x08, &mut st).await?;
        let mut r = Reader::new(&pl);
        let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
        a.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
        if !on(&mut a, want).await? {
            bail!("B) после Switch — не на {want}");
        }
        println!("B) MC189|Switch {want} → тем же соединением");
    }
    a.send(Buf::packet(0x17).string("MC189|Switch").bytes(b"nope").take()).await?;
    until(&mut a, 5, |ch, _| ch == "MC189|SwitchNo").await?;
    println!("B) неизвестный режим → MC189|SwitchNo, остались");
    Ok(())
}

/// Выброшенное: летит, падает; подбирает тот, кто подошёл к нему, а не тот, кто стоит, откуда бросил. Телепорт: видят
/// заново на новом месте. Нужны права (op BotA).
async fn drops_step(addr: &str) -> Result<()> {
    async fn enter(addr: &str, n: &str) -> Result<Bot> {
        let mut b = Bot::login(addr, n).await?;
        go(&mut b).await?;
        Ok(b)
    }
    /// принять телепорт
    async fn go(b: &mut Bot) -> Result<(f64, f64, f64)> {
        let pl = b.wait_for(0x08, &mut Stats::default()).await?;
        let mut r = Reader::new(&pl);
        let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
        b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
        Ok((x, y, z))
    }
    /// пакет id за secs секунд (первый varint = eid)
    async fn got(b: &mut Bot, id: i32, eid: Option<i32>, secs: u64) -> Result<Option<Vec<u8>>> {
        let end = tokio::time::Instant::now() + Duration::from_secs(secs);
        while let Ok(p) = tokio::time::timeout_at(end, b.rd.packet(b.comp.is_some())).await {
            let p = p?;
            let mut r = Reader::new(&p);
            if r.varint()? == id {
                let rest = r.rest().to_vec();
                if eid.is_none() || Reader::new(&rest).varint().ok() == eid {
                    return Ok(Some(rest));
                }
            }
        }
        Ok(None)
    }
    let mut a = enter(addr, "BotA").await?;
    let mut b = enter(addr, "BotB").await?;
    // положение предмета в руке: правит оператор, видят все; чужому без права — отказ
    for q in [&mut a, &mut b] {
        q.send(Buf::packet(0x17).string("MC189|ItemsHave").bytes(&[0; 32]).take()).await?;
    }
    async fn hands(b: &mut Bot, want: &str) -> Result<()> {
        for _ in 0..4 {
            let d = wait_payload(b, &mut Stats::default(), "MC189|Hands").await.context("D) нет MC189|Hands")?;
            if String::from_utf8_lossy(&d).contains(want) {
                return Ok(());
            }
        }
        bail!("D) в MC189|Hands нет {want}")
    }
    hands(&mut b, "{").await?;
    let edit = |p: &str| Buf::packet(0x17).string("MC189|HandC").bytes(format!(r#"{{"loc":"minecraft:bot_test#inventory","pose":{p}}}"#).as_bytes()).take();
    a.send(edit(r#"{"first":[1,2,3,4,5,6,0.5,0.5,0.5]}"#)).await?;
    hands(&mut b, "bot_test").await?;
    a.send(edit("{}")).await?;
    hands(&mut b, "{}").await?;
    println!("D) положение предмета: сохранил оператор — пришло другому, сброс — тоже");
    a.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    a.send(Buf::packet(0x01).string("/tp 30 4 30").take()).await?;
    let (ax, ay, az) = go(&mut a).await?;
    a.send(Buf::packet(0x10).i16(36).i16(264).u8(1).i16(0).u8(0).take()).await?;
    a.send(Buf::packet(0x01).string("/gm 0").take()).await?;
    a.send(Buf::packet(0x09).i16(0).take()).await?;
    tokio::time::sleep(Duration::from_millis(400)).await;
    a.send(Buf::packet(0x06).f64(ax).f64(ay).f64(az).f32(0.0).f32(-20.0).bool(true).take()).await?;
    a.send(Buf::packet(0x07).i8(4).position(0, 0, 0).i8(0).take()).await?;
    let sp = got(&mut b, 0x0E, None, 5).await?.context("D) предмет не появился")?;
    let eid = Reader::new(&sp).varint()?;
    let t = got(&mut b, 0x18, Some(eid), 6).await?.context("D) предмет не упал")?;
    let mut r = Reader::new(&t);
    r.varint()?;
    let (x, y, z) = (r.i32()? as f64 / 32.0, r.i32()? as f64 / 32.0, r.i32()? as f64 / 32.0);
    println!("D) брошен у {az:.1}, упал {x:.2} {y:.2} {z:.2}");
    if z - az < 2.0 {
        bail!("D) не улетел");
    }
    // хозяин стоит, откуда бросил: не должен притянуть
    for _ in 0..25 {
        a.send(Buf::packet(0x03).bool(true).take()).await?;
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    if got(&mut b, 0x0D, Some(eid), 1).await?.is_some() {
        bail!("D) притянулся к хозяину издалека");
    }
    a.send(Buf::packet(0x01).string(&format!("/tp BotB {x} 4 {z}")).take()).await?;
    for _ in 0..10 {
        b.send(Buf::packet(0x03).bool(true).take()).await?;
    }
    go(&mut b).await?;
    for _ in 0..5 {
        b.send(Buf::packet(0x03).bool(true).take()).await?;
    }
    got(&mut b, 0x0D, Some(eid), 4).await?.context("D) BotB подошёл и не подобрал")?;
    println!("D) хозяин издалека не притянул, BotB подошёл и подобрал");
    // появление на новом месте у других
    a.send(Buf::packet(0x01).string("/tp 400 4 400").take()).await?;
    go(&mut a).await?;
    got(&mut b, 0x13, None, 3).await?.context("D) после телепорта не исчез на старом месте")?;
    got(&mut b, 0x0C, None, 3).await?.context("D) после телепорта не появился на новом месте")?;
    println!("D) телепорт: у других исчез и появился на новом месте");
    Ok(())
}

/// Побыть в игре (для ручной проверки с людьми): mc189-bot <адрес> --idle <ник> [минут]. Отвечает на keep-alive,
/// принимает телепорты (стоит, где поставили), раз в секунду «я на месте», пишет в консоль чат.
async fn idle_step(addr: &str, name: &str, minutes: u64, say: Option<String>) -> Result<()> {
    let mut b = Bot::login(addr, name).await?;
    let end = tokio::time::Instant::now() + Duration::from_secs(minutes * 60);
    let mut pos = (0.0f64, 0.0f64, 0.0f64);
    let mut last = tokio::time::Instant::now();
    println!("{name}: в игре на {minutes} мин");
    // команда, как только вошёл (например «/cham play 4»)
    let mut say = say.map(|t| (tokio::time::Instant::now() + Duration::from_secs(3), t));
    while tokio::time::Instant::now() < end {
        if say.as_ref().is_some_and(|(t, _)| tokio::time::Instant::now() >= *t) {
            b.send(Buf::packet(0x01).string(&say.take().unwrap().1).take()).await?;
        }
        if last.elapsed() >= Duration::from_secs(1) {
            b.send(Buf::packet(0x04).f64(pos.0).f64(pos.1).f64(pos.2).bool(true).take()).await?;
            last = tokio::time::Instant::now();
        }
        let p = match tokio::time::timeout(Duration::from_millis(300), b.rd.packet(b.comp.is_some())).await {
            Ok(p) => p?,
            Err(_) => continue,
        };
        let mut r = Reader::new(&p);
        match r.varint()? {
            0x00 => {
                let k = r.varint()?;
                b.send(Buf::packet(0x00).varint(k).take()).await?;
            }
            0x08 => {
                pos = (r.f64()?, r.f64()?, r.f64()?);
                b.send(Buf::packet(0x06).f64(pos.0).f64(pos.1).f64(pos.2).f32(0.0).f32(0.0).bool(true).take()).await?;
            }
            0x02 => {
                if let Ok(s) = r.string(32767) {
                    if r.u8().unwrap_or(0) != 2 {
                        println!("{name} чат: {}", s.chars().take(200).collect::<String>());
                    }
                }
            }
            0x40 => {
                println!("{name}: выкинули: {}", r.string(32767).unwrap_or_default());
                return Ok(());
            }
            _ => {}
        }
    }
    println!("{name}: время вышло, ухожу");
    Ok(())
}

/// Мигание при быстрой стройке: высокий клиент ставит и ломает блоки подряд, не дожидаясь ответа, и сверяет каждое сообщение сервера со
/// своим миром. Стёр сервер то, что клиент уже поставил (или вернул сломанное), — на экране это мигнуло бы. Блоки за собой убирает.
async fn blink_step(addr: &str) -> Result<()> {
    use std::collections::HashMap;
    let mut b = Bot::login(addr, "BotS").await?;
    let mut st = Stats::default();
    b.send(Buf::packet(0x15).string("ru_RU").i8(4).i8(0).bool(true).u8(0x7F).take()).await?;
    let pl = b.wait_for(0x08, &mut st).await?;
    let mut r = Reader::new(&pl);
    let at = (r.f64()?, r.f64()?, r.f64()?);
    b.send(Buf::packet(0x06).f64(at.0).f64(at.1).f64(at.2).f32(0.0).f32(0.0).bool(true).take()).await?;
    b.send(Buf::packet(0x17).string("MC189|Hi").i32(2).i32(0).take()).await?;
    let win = wait_payload(&mut b, &mut st, "MC189|Win").await?;
    let wy = i32::from_be_bytes(win[0..4].try_into()?);
    b.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    // sao (там и боевой сервер): строить высоко в небе, а не у точки появления — чужого не сломать
    let sao = std::env::var("MC189_BOT_MODE").as_deref() == Ok("sao");
    // мир клиента: что он поставил сам и что об этих местах говорит сервер
    struct W {
        mine: HashMap<(i32, i32, i32), u16>,
        pos: (f64, f64, f64),
        /// низ окна высоты: мировой Y = клиентский + wy
        wy: i32,
        blinks: usize,
        bytes: usize,
        single: usize,
        cubes: usize,
        server: HashMap<(i32, i32, i32), u16>,
    }
    async fn look(b: &mut Bot, w: &mut W, ms: u64) -> Result<()> {
        let t0 = tokio::time::Instant::now();
        while let Some(left) = Duration::from_millis(ms).checked_sub(t0.elapsed()) {
            let Ok(p) = tokio::time::timeout(left, b.rd.packet(b.comp.is_some())).await else { break };
            let p = p?;
            let mut r = Reader::new(&p);
            let mut says: Vec<((i32, i32, i32), u16)> = Vec::new();
            match r.varint()? {
                0x00 => {
                    let k = r.varint()?;
                    b.send(Buf::packet(0x00).varint(k).take()).await?;
                }
                0x08 => {
                    w.pos = (r.f64()?, r.f64()?, r.f64()?);
                    b.send(Buf::packet(0x06).f64(w.pos.0).f64(w.pos.1).f64(w.pos.2).f32(0.0).f32(0.0).bool(true).take()).await?;
                }
                0x23 => {
                    let k = r.position()?;
                    says.push((k, r.varint()? as u16));
                    w.single += 1;
                    w.bytes += p.len();
                }
                0x3F => {
                    let ch = r.string(64)?;
                    let d = r.rest();
                    match ch.as_str() {
                        "MC189|Win" => w.wy = i32::from_be_bytes(d[0..4].try_into()?),
                        "MC189|Shift" => {
                            w.wy = i32::from_be_bytes(d[4..8].try_into()?);
                            b.send(Buf::packet(0x17).string("MC189|Ack").i32(w.wy).take()).await?;
                        }
                        _ => {}
                    }
                    if ch != "MC189|Sec" {
                        continue;
                    }
                    let (cx, cz) = (i32::from_be_bytes(d[0..4].try_into()?), i32::from_be_bytes(d[4..8].try_into()?));
                    for k in 0..d[8] as usize {
                        let o = 9 + k * 8193;
                        let cy = d[o] as i32;
                        for &(x, y, z) in w.mine.keys() {
                            if (x >> 4, y >> 4, z >> 4) == (cx, cy, cz) {
                                let i = o + 1 + 2 * ((y & 15) << 8 | (z & 15) << 4 | (x & 15)) as usize;
                                says.push(((x, y, z), u16::from_le_bytes([d[i], d[i + 1]])));
                            }
                        }
                    }
                    w.cubes += d[8] as usize;
                    w.bytes += d.len();
                }
                _ => {}
            }
            for (k, v) in says {
                if let Some(m) = w.mine.get(&k) {
                    w.server.insert(k, v);
                    if *m != v {
                        w.blinks += 1;
                    }
                }
            }
        }
        Ok(())
    }
    let mut w = W { mine: HashMap::new(), pos: (0.0, 0.0, 0.0), wy, blinks: 0, bytes: 0, single: 0, cubes: 0, server: HashMap::new() };
    look(&mut b, &mut w, 2000).await?;
    if sao {
        b.send(Buf::packet(0x01).string("/y 600").take()).await?;
    }
    look(&mut b, &mut w, 13000).await?; // столбцы пришли давно: одиночные блоки их не обгонят
    let (x0, y0, z0) = (w.pos.0.floor() as i32 + 2, w.pos.1.floor() as i32 + 3, w.pos.2.floor() as i32);
    if sao && y0 + w.wy < 590 {
        bail!("Bl) бот не поднялся в небо (мировой Y {}) — рядом могут быть постройки", y0 + w.wy);
    }
    (w.bytes, w.single, w.cubes) = (0, 0, 0);
    let slot = |id: i16, dmg: i16| {
        let mut s = Buf::default();
        s.i16(id).u8(64).i16(dmg).u8(0);
        s.0
    };
    println!("Bl) строю на мировом Y {}", y0 + w.wy);
    // столб в 6 блоков над воздухом: каждый — на предыдущий, без пауз; потом сломать снизу вверх
    for (id, dmg) in [(1i16, 0i16), (5, 2)] {
        // блок — в ячейку хотбара, где нет закреплённых предметов лобби, и взять его в руку
        b.send(Buf::packet(0x10).i16(36 + 5).bytes(&slot(id, dmg)).take()).await?;
        b.send(Buf::packet(0x09).i16(5).take()).await?;
        for i in 0..6 {
            let k = (x0, y0 + i, z0);
            w.mine.insert(k, (id as u16) << 4 | dmg as u16);
            b.send(Buf::packet(0x08).position(k.0, k.1 - 1, k.2).u8(1).bytes(&slot(id, dmg)).u8(8).u8(16).u8(8).take()).await?;
        }
        look(&mut b, &mut w, 700).await?;
        if w.mine.iter().any(|(k, v)| w.server.get(k) != Some(v)) {
            bail!("Bl) сервер не подтвердил блоки {id}:{dmg}: {:?}", w.server);
        }
        for i in 0..6 {
            let k = (x0, y0 + i, z0);
            w.mine.insert(k, 0);
            b.send(Buf::packet(0x07).i8(0).position(k.0, k.1, k.2).i8(1).take()).await?;
        }
        look(&mut b, &mut w, 700).await?;
        if w.mine.iter().any(|(k, v)| w.server.get(k) != Some(v)) {
            bail!("Bl) сервер не подтвердил ломание {id}:{dmg}: {:?}", w.server);
        }
        println!("Bl) {id}:{dmg}: миганий {}, одиночных {}, кубов {}, байт {}", w.blinks, w.single, w.cubes, w.bytes);
        if w.blinks > 0 {
            bail!("Bl) блоки мигают при быстрой стройке");
        }
    }
    // обычные блоки игры на камне, взгляд на юг: поворот и половинки (placing.rs)
    let base = (x0, y0, z0);
    let on = (x0, y0 + 1, z0);
    let item = |id: i16, dmg: i16| {
        let mut p = Buf::packet(0x10);
        p.i16(36 + 5).bytes(&slot(id, dmg));
        p.take()
    };
    let put = |at: (i32, i32, i32), face: u8, id: i16, dmg: i16, hy: u8| Buf::packet(0x08).position(at.0, at.1, at.2).u8(face).bytes(&slot(id, dmg)).u8(8).u8(hy).u8(8).take();
    let dig = |at: (i32, i32, i32)| Buf::packet(0x07).i8(0).position(at.0, at.1, at.2).i8(1).take();
    w.mine = HashMap::from([(base, 16)]);
    b.send(item(1, 0)).await?;
    b.send(put((x0, y0 - 1, z0), 1, 1, 0, 16)).await?;
    look(&mut b, &mut w, 400).await?;
    let mut seen = 0;
    for (id, dmg, want) in [(53i16, 0i16, 53u16 << 4 | 2), (61, 0, 61 << 4 | 2), (44, 0, 44 << 4), (85, 0, 85 << 4), (107, 0, 107 << 4), (50, 0, 50 << 4 | 5), (324, 0, 64 << 4 | 1), (356, 0, 93 << 4 | 2), (221, 0, 221 << 4 | 2)] {
        w.mine.insert(on, want);
        w.server.remove(&on);
        b.send(item(id, dmg)).await?;
        b.send(put(base, 1, id, dmg, 16)).await?;
        look(&mut b, &mut w, 400).await?;
        let got = w.server.get(&on).copied();
        if id == 44 && got == Some(want) {
            w.mine.insert(on, 43 << 4);
            b.send(put(on, 1, id, dmg, 8)).await?;
            look(&mut b, &mut w, 400).await?;
            if w.server.get(&on) != Some(&(43 << 4)) {
                bail!("Bl) полублок не собрался в двойной: {:?}", w.server.get(&on));
            }
        }
        w.mine.insert(on, 0);
        b.send(dig(on)).await?;
        look(&mut b, &mut w, 300).await?;
        if got != Some(want) {
            b.send(dig(base)).await?;
            bail!("Bl) {id}:{dmg} встал {:?}, ждали {}:{}", got.map(|g| (g >> 4, g & 15)), want >> 4, want & 15);
        }
        seen += 1;
    }
    w.mine.insert(base, 0);
    b.send(dig(base)).await?;
    look(&mut b, &mut w, 400).await?;
    if w.server.get(&base) != Some(&0) || w.server.get(&on) != Some(&0) {
        bail!("Bl) после проверки остались блоки: {:?}", w.server);
    }
    println!("Bl) повороты и половинки: {seen} видов — как в игре, всё убрано");
    // земля: закрытый со всех сторон камень клиенту не слали — вскрыли его, и приходит он сам и его сплошные соседи; дальше — по одному
    if !sao {
        let deep = (x0, -40 - w.wy, z0);
        w.mine = HashMap::from([(deep, 0)]);
        (w.single, w.cubes) = (0, 0);
        b.send(Buf::packet(0x07).i8(0).position(deep.0, deep.1, deep.2).i8(1).take()).await?;
        look(&mut b, &mut w, 900).await?;
        if w.server.get(&deep) != Some(&0) || w.cubes != 7 {
            bail!("Bl) вскрытый камень: кубов {} (ждали 7), одиночных {}", w.cubes, w.single);
        }
        look(&mut b, &mut w, 10500).await?;
        (w.single, w.cubes) = (0, 0);
        b.send(Buf::packet(0x08).position(deep.0, deep.1 - 1, deep.2).u8(1).bytes(&slot(1, 0)).u8(8).u8(16).u8(8).take()).await?;
        w.mine.insert(deep, 16);
        look(&mut b, &mut w, 900).await?;
        if w.server.get(&deep) != Some(&16) || w.single == 0 || w.cubes > 0 {
            bail!("Bl) камень на место: кубов {}, одиночных {}", w.cubes, w.single);
        }
        println!("Bl) закрытый камень: вскрыт — 7 кубов, вернули — одиночным");
    }
    b.send(Buf::packet(0x10).i16(36 + 5).i16(-1).take()).await?;
    b.send(Buf::packet(0x01).string("/gm 0").take()).await?;
    tokio::time::sleep(Duration::from_millis(300)).await;
    Ok(())
}

/// Стойки и модули клиента (docs/STANDS.md, docs/CLIENT-MODULES.md): список модулей и файл, редактор от начала до конца, кто без
/// права — мимо. Всё, что поставил, бот удаляет.
/// Голограммы-холсты: создать из редактора, прислать рисунок, показать с картой файлов, положить на пол, копия, новое имя, удаление.
async fn holo_step(addr: &str) -> Result<()> {
    use serde_json::{json, Value};
    #[derive(Default)]
    struct W {
        ed: Vec<Value>,
        /// показанные голограммы: номер → (место, стиль)
        show: std::collections::HashMap<i32, ([f64; 3], Value)>,
        pos: (f64, f64, f64),
        pitch: f32,
    }
    async fn look(b: &mut Bot, w: &mut W, ms: u64) -> Result<()> {
        let t0 = tokio::time::Instant::now();
        while let Some(left) = Duration::from_millis(ms).checked_sub(t0.elapsed()) {
            b.send(Buf::packet(0x05).f32(0.0).f32(w.pitch).bool(true).take()).await?;
            let Ok(p) = tokio::time::timeout(left.min(Duration::from_millis(50)), b.rd.packet(b.comp.is_some())).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x00 => {
                    let k = r.varint()?;
                    b.send(Buf::packet(0x00).varint(k).take()).await?;
                }
                0x08 => {
                    w.pos = (r.f64()?, r.f64()?, r.f64()?);
                    b.send(Buf::packet(0x06).f64(w.pos.0).f64(w.pos.1).f64(w.pos.2).f32(0.0).f32(w.pitch).bool(true).take()).await?;
                }
                0x3F => match r.string(64)?.as_str() {
                    "MC189|HoloEd" => w.ed.push(serde_json::from_slice(r.rest())?),
                    "MC189|Holo" => {
                        let (op, id) = (r.u8()?, r.i32()?);
                        if op == 1 {
                            let at = [r.f64()?, r.f64()?, r.f64()?];
                            w.show.insert(id, (at, serde_json::from_str(&r.string(40000)?)?));
                        } else {
                            w.show.remove(&id);
                        }
                    }
                    _ => {}
                },
                _ => {}
            }
        }
        Ok(())
    }
    async fn ask(b: &mut Bot, w: &mut W, v: Value) -> Result<Value> {
        w.ed.clear();
        b.send(Buf::packet(0x17).string("MC189|HoloEd").bytes(v.to_string().as_bytes()).take()).await?;
        look(b, w, 700).await?;
        Ok(w.ed.last().cloned().unwrap_or_default())
    }
    fn by_tag<'a>(w: &'a W, tag: &str) -> Option<&'a ([f64; 3], Value)> {
        w.show.values().find(|(_, v)| v["tag"] == tag)
    }
    let mut b = Bot::login(addr, "BotS").await?;
    let mut w = W::default();
    look(&mut b, &mut w, 1500).await?;
    let text = json!({ "id": "l1", "type": "text", "text": "Бот: {online}", "x": 10, "y": 10, "w": 180, "h": 30 });
    let r = ask(&mut b, &mut w, json!({ "op": "create", "style": { "board": { "w": 200, "h": 100, "pages": [[text]] } } })).await?;
    let id = r["id"].as_str().with_context(|| format!("H) не создалась: {r}"))?.to_string();
    let mut mine = vec![id.clone()];
    let res: Result<()> = async {
        let (at, v) = by_tag(&w, &id).context("H) холст не показан")?;
        let far = ((at[0] - w.pos.0).powi(2) + (at[2] - w.pos.2).powi(2)).sqrt();
        if v["board"]["pages"][0][0]["text"] != "Бот: {online}" || v["online"].as_u64().unwrap_or(0) < 1 || v["opacity"] != 0 || (far - 2.5).abs() > 0.2 {
            bail!("H) показан не так: {far} {v}");
        }
        println!("H) холст {id} создан перед игроком, онлайн {}", v["online"]);
        // рисунок двумя кусками: PNG 1×1
        let png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
        let name = format!("paint_{id}_l2.png");
        let part = |at: usize, d: &str| json!({ "op": "upload", "name": name, "at": at, "all": png.len(), "data": d });
        ask(&mut b, &mut w, part(0, &png[..40])).await?;
        let r = ask(&mut b, &mut w, part(40, &png[40..])).await?;
        if r["op"] != "uploaded" {
            bail!("H) рисунок не принят: {r}");
        }
        let r = ask(&mut b, &mut w, json!({ "op": "upload", "name": "../../x.png", "at": 0, "all": 4, "data": "AAAA" })).await?;
        if r["op"] == "uploaded" {
            bail!("H) принято имя с чужой папкой");
        }
        let paint = json!({ "id": "l2", "type": "paint", "src": name, "w": 200, "h": 100 });
        ask(&mut b, &mut w, json!({ "op": "save", "id": id, "style": { "board": { "w": 200, "h": 100, "pages": [[paint, text]] } } })).await?;
        let sha = by_tag(&w, &id).and_then(|(_, v)| v["assets"][format!("images/{name}")].as_str()).context("H) рисунка нет в карте файлов")?;
        println!("H) рисунок принят и показан: {}…", &sha[..8]);
        // смотрим в пол — голограмма ложится на него
        w.pitch = 90.0;
        look(&mut b, &mut w, 300).await?;
        let r = ask(&mut b, &mut w, json!({ "op": "wall", "id": id })).await?;
        let o = &r["style"]["board"];
        if r["turn"] != true || o["pitch"].as_f64() != Some(90.0) || o["anchor"] != "center" || r["far"][&id].as_f64().unwrap_or(99.0) > 1.0 {
            bail!("H) на пол: {r}");
        }
        println!("H) легла на пол");
        let r = ask(&mut b, &mut w, json!({ "op": "dup", "id": id })).await?;
        let two = r["id"].as_str().context("H) копии нет")?.to_string();
        mine.push(two.clone());
        if r["style"]["board"]["pages"][0][0]["src"] != format!("paint_{two}_l2.png") {
            bail!("H) у копии чужой рисунок: {r}");
        }
        let r = ask(&mut b, &mut w, json!({ "op": "rename", "id": two, "to": "botholo" })).await?;
        if r["id"] != "botholo" || by_tag(&w, &two).is_some() || by_tag(&w, "botholo").is_none() {
            bail!("H) переименование: {r}");
        }
        mine.push("botholo".into());
        println!("H) копия и новое имя — со своими рисунками");
        let [x, y, z] = by_tag(&w, &id).context("H) пропала")?.0; // высота мира, а не клиента
        ask(&mut b, &mut w, json!({ "op": "place", "id": id, "x": x, "y": y + 3.0, "z": z })).await?;
        if by_tag(&w, &id).is_none_or(|(at, _)| (at[1] - y - 3.0).abs() > 0.01) {
            bail!("H) не переехала");
        }
        // шаблон: сохранить, посмотреть вид и картинку, поставить на голограмму и новой, удалить
        let tpl = "Бот: проверка";
        let style = json!({ "board": { "w": 200, "h": 100, "look": "full", "pages": [[paint, text]] } });
        let r = ask(&mut b, &mut w, json!({ "op": "tpl_save", "name": tpl, "style": style })).await?;
        if r["op"] != "tpls" || !r["names"].as_array().is_some_and(|n| n.contains(&json!(tpl))) {
            bail!("H) шаблон не сохранился: {r}");
        }
        let r = ask(&mut b, &mut w, json!({ "op": "tpl_get", "name": tpl })).await?;
        let pic = r["style"]["board"]["pages"][0][0]["src"].as_str().unwrap_or("").to_string();
        if !pic.starts_with("paint_tpl") || r["use"] != false {
            bail!("H) у шаблона нет своего рисунка: {r}");
        }
        let r = ask(&mut b, &mut w, json!({ "op": "pic", "name": pic, "at": 0 })).await?;
        let foreign = ask(&mut b, &mut w, json!({ "op": "pic", "name": "../holograms.json", "at": 0 })).await?;
        if r["data"] != png || foreign["all"] != 0 {
            bail!("H) картинка шаблона: {r}; чужой файл: {foreign}");
        }
        let r = ask(&mut b, &mut w, json!({ "op": "tpl_get", "name": tpl, "use": true, "id": id })).await?;
        let own = r["style"]["board"]["pages"][0][0]["src"].as_str().unwrap_or("");
        if r["use"] != true || !own.starts_with(&format!("paint_{id}_")) || own == name {
            bail!("H) шаблон на голограмму: {r}");
        }
        let r = ask(&mut b, &mut w, json!({ "op": "create", "tpl": tpl })).await?;
        let three = r["id"].as_str().context("H) из шаблона не создалась")?.to_string();
        mine.push(three.clone());
        if r["style"]["board"]["look"] != "full" || by_tag(&w, &three).is_none_or(|(_, v)| v["assets"].as_object().is_none_or(|a| a.is_empty())) {
            bail!("H) новая из шаблона: {r}");
        }
        let r = ask(&mut b, &mut w, json!({ "op": "tpl_delete", "name": tpl })).await?;
        if r["names"].as_array().is_none_or(|n| n.contains(&json!(tpl))) {
            bail!("H) шаблон не удалился: {r}");
        }
        println!("H) шаблон: сохранён со своим рисунком, поставлен, новая из него, удалён");
        Ok(())
    }
    .await;
    for m in mine {
        ask(&mut b, &mut w, json!({ "op": "delete", "id": m })).await?;
        if by_tag(&w, &m).is_some() {
            bail!("H) {m} не удалилась");
        }
    }
    ask(&mut b, &mut w, json!({ "op": "tpl_delete", "name": "Бот: проверка" })).await?;
    res
}

/// Зоны нажатия НПС: приходят при входе и по запросу, меняются из редактора и командой; клик по номеру НПС доходит до модуля.
async fn npc_hitbox_step(addr: &str) -> Result<()> {
    use serde_json::{json, Value};
    #[derive(Default)]
    struct W {
        boxes: Vec<Value>,
        chat: String,
        /// uuid НПС → номер сущности: в uuid байты 8..12 — номер НПС на сервере
        eids: std::collections::HashMap<u32, i32>,
    }
    async fn look(b: &mut Bot, w: &mut W, ms: u64) -> Result<()> {
        let t0 = tokio::time::Instant::now();
        while let Some(left) = Duration::from_millis(ms).checked_sub(t0.elapsed()) {
            b.send(Buf::packet(0x03).u8(1).take()).await?;
            let Ok(p) = tokio::time::timeout(left.min(Duration::from_millis(50)), b.rd.packet(b.comp.is_some())).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x00 => {
                    let k = r.varint()?;
                    b.send(Buf::packet(0x00).varint(k).take()).await?;
                }
                0x02 => w.chat += &r.string(32767)?,
                0x08 => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                }
                0x0C => {
                    let eid = r.varint()?;
                    let u = r.rest();
                    if u.starts_with(b"mc18") && u.len() > 12 {
                        w.eids.insert(u32::from_be_bytes([u[8] & 0x3F, u[9], u[10], u[11]]), eid);
                    }
                }
                0x3F if r.string(64)? == "MC189|NpcBox" => w.boxes.push(serde_json::from_slice(r.rest())?),
                _ => {}
            }
        }
        Ok(())
    }
    fn mine(w: &W) -> Option<(u32, Value)> {
        let m = w.boxes.last()?["npcs"].as_object()?;
        m.iter().find(|(_, v)| v["id"] == "bothit").map(|(k, v)| (k.parse().unwrap_or(0), v["hit"].clone()))
    }
    let mut b = Bot::login(addr, "BotS").await?;
    let mut w = W::default();
    look(&mut b, &mut w, 1200).await?;
    if w.boxes.is_empty() {
        bail!("N) при входе зоны не пришли");
    }
    w.boxes.clear();
    b.send(Buf::packet(0x17).string("MC189|NpcBox").bytes(b"?").take()).await?;
    look(&mut b, &mut w, 400).await?;
    if w.boxes.len() != 1 {
        bail!("N) по запросу зоны не пришли");
    }
    b.send(Buf::packet(0x01).string("/npc create bothit &eТест").take()).await?;
    look(&mut b, &mut w, 700).await?;
    let res: Result<()> = async {
        let (h, hit) = mine(&w).context("N) нового НПС нет в списке зон")?;
        if !hit.is_null() {
            bail!("N) у нового НПС зона не обычная: {hit}");
        }
        let ed = |v: Value| Buf::packet(0x17).string("MC189|NpcEd").bytes(v.to_string().as_bytes()).take();
        b.send(ed(json!({ "op": "hit", "id": "bothit", "hit": { "mode": "own", "w": 4, "h": 5.5, "d": 99, "x": 1 } }))).await?;
        look(&mut b, &mut w, 500).await?;
        let hit = mine(&w).context("N) зоны пропали")?.1;
        if hit["mode"] != "own" || hit["w"] != 4.0 || hit["h"] != 5.5 || hit["d"] != 24.0 || hit["x"] != 1.0 {
            bail!("N) из редактора: {hit}");
        }
        b.send(Buf::packet(0x01).string("/npc hitbox bothit 2 3").take()).await?;
        look(&mut b, &mut w, 500).await?;
        let hit = mine(&w).context("N) зоны пропали")?.1;
        if hit["w"] != 2.0 || hit["h"] != 3.0 || hit["d"] != 2.0 || hit["x"] != 0.0 {
            bail!("N) командой: {hit}");
        }
        b.send(Buf::packet(0x01).string("/npc action bothit add msg:клик дошёл").take()).await?;
        look(&mut b, &mut w, 500).await?;
        let eid = *w.eids.get(&h).with_context(|| format!("N) НПС {h} не показан: {:?}", w.eids))?;
        w.chat.clear();
        b.send(Buf::packet(0x02).varint(eid).varint(0).take()).await?;
        look(&mut b, &mut w, 500).await?;
        if !w.chat.contains("клик дошёл") {
            bail!("N) клик по НПС не сработал");
        }
        // поворот: тело ставит клиент — угол и «смотрит на игрока» должны прийти ему сразу после правки
        let turn = |w: &W| w.boxes.last().map(|b| { let n = &b["npcs"][h.to_string()]; (n["yaw"].as_f64(), n["look"].as_bool()) });
        for c in ["/npc look bothit off", "/npc rotate bothit 135"] {
            b.send(Buf::packet(0x01).string(c).take()).await?;
            look(&mut b, &mut w, 500).await?;
        }
        if turn(&w) != Some((Some(135.0), Some(false))) {
            bail!("N) поворот до клиента не дошёл: {:?}", turn(&w));
        }
        b.send(ed(json!({ "op": "turn", "id": "bothit", "dyaw": -180 }))).await?;
        look(&mut b, &mut w, 500).await?;
        if turn(&w) != Some((Some(315.0), Some(false))) {
            bail!("N) поворот из редактора: {:?}", turn(&w));
        }
        println!("N) зоны: при входе, по запросу, из редактора и командой; клик дошёл; поворот доходит до клиента");
        Ok(())
    }
    .await;
    b.send(Buf::packet(0x01).string("/npc delete bothit").take()).await?;
    look(&mut b, &mut w, 500).await?;
    if mine(&w).is_some() {
        bail!("N) НПС не удалился");
    }
    res
}

/// Роли: BotS — оператор, BotT — обычный игрок. Группа с приставкой и правами, запреты, срок, меню (MC189|Roles), вид в чате, Tab и над головой.
async fn roles_step(addr: &str) -> Result<()> {
    use serde_json::{json, Value};
    #[derive(Default)]
    struct W {
        chat: String,
        part: Vec<u8>,
        menu: Vec<Value>,
        /// имя в Tab: ник → как показан; пусто — обычный
        tab: std::collections::HashMap<[u8; 16], String>,
        names: std::collections::HashMap<String, [u8; 16]>,
        /// команда → (до ника, после); ник → команда
        teams: std::collections::HashMap<String, (String, String)>,
        of: std::collections::HashMap<String, String>,
    }
    async fn look(b: &mut Bot, w: &mut W, ms: u64) -> Result<()> {
        let t0 = tokio::time::Instant::now();
        while let Some(left) = Duration::from_millis(ms).checked_sub(t0.elapsed()) {
            b.send(Buf::packet(0x03).u8(1).take()).await?;
            let Ok(p) = tokio::time::timeout(left.min(Duration::from_millis(50)), b.rd.packet(b.comp.is_some())).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x00 => {
                    let k = r.varint()?;
                    b.send(Buf::packet(0x00).varint(k).take()).await?;
                }
                0x02 => {
                    let v: Value = serde_json::from_str(&r.string(32767)?)?;
                    w.chat += v["text"].as_str().unwrap_or("");
                    w.chat += "\n";
                }
                0x08 => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                }
                0x38 => {
                    let act = r.varint()?;
                    for _ in 0..r.varint()? {
                        let mut u = [0u8; 16];
                        for x in &mut u {
                            *x = r.u8()?;
                        }
                        match act {
                            0 => {
                                let n = r.string(16)?;
                                for _ in 0..r.varint()? {
                                    r.string(32767)?;
                                    r.string(32767)?;
                                    if r.bool()? {
                                        r.string(32767)?;
                                    }
                                }
                                r.varint()?;
                                r.varint()?;
                                w.names.insert(n, u);
                                let t = if r.bool()? { r.string(32767)? } else { String::new() };
                                w.tab.insert(u, t);
                            }
                            1 | 2 => {
                                r.varint()?;
                            }
                            3 => {
                                let t = if r.bool()? { r.string(32767)? } else { String::new() };
                                w.tab.insert(u, t);
                            }
                            _ => {}
                        }
                    }
                }
                0x3E => {
                    // строго как читает клиент: длиннее 16 — он бы отключился
                    let (t, mode) = (r.string(16)?, r.u8()?);
                    if mode == 1 {
                        w.teams.remove(&t);
                        w.of.retain(|_, x| *x != t);
                    }
                    if mode == 0 || mode == 2 {
                        r.string(32)?;
                        let (a, b) = (r.string(16)?, r.string(16)?);
                        if a.encode_utf16().count() > 16 || b.encode_utf16().count() > 16 {
                            bail!("R) приставка длиннее 16 знаков: {a}|{b}");
                        }
                        r.u8()?;
                        r.string(32)?;
                        r.u8()?;
                        w.teams.insert(t.clone(), (a, b));
                    }
                    if mode == 0 || mode == 3 || mode == 4 {
                        for _ in 0..r.varint()? {
                            let n = r.string(40)?;
                            if mode == 4 { w.of.remove(&n); } else { w.of.insert(n, t.clone()); }
                        }
                    }
                }
                0x3F if r.string(64)? == "MC189|Roles" => {
                    let (i, n) = (r.u8()?, r.u8()?);
                    if i == 0 {
                        w.part.clear();
                    }
                    w.part.extend_from_slice(r.rest());
                    if i + 1 == n {
                        w.menu.push(serde_json::from_slice(&w.part)?);
                    }
                }
                _ => {}
            }
        }
        Ok(())
    }
    async fn say(b: &mut Bot, t: &str) -> Result<()> {
        b.send(Buf::packet(0x01).string(t).take()).await
    }
    fn shown(w: &W, n: &str) -> (String, String) {
        let tab = w.names.get(n).and_then(|u| w.tab.get(u)).and_then(|t| serde_json::from_str::<Value>(t).ok()).and_then(|v| v["text"].as_str().map(str::to_string)).unwrap_or_default();
        (tab, w.of.get(n).and_then(|t| w.teams.get(t)).map(|t| t.0.clone()).unwrap_or_default())
    }
    let mut s = Bot::login(addr, "BotS").await?;
    let mut t = Bot::login(addr, "BotT").await?;
    let (mut ws, mut wt) = (W::default(), W::default());
    look(&mut t, &mut wt, 900).await?;
    look(&mut s, &mut ws, 900).await?;
    let res: Result<()> = async {
        // обычный игрок: в меню не пускают, /say нельзя
        say(&mut t, "/lp").await?;
        say(&mut t, "/say взлом").await?;
        look(&mut t, &mut wt, 500).await?;
        if !wt.menu.is_empty() || wt.chat.matches("Нет прав").count() < 2 {
            bail!("R) обычный игрок: {}", wt.chat);
        }
        for c in ["/lp creategroup bottest 40 Проверка", "/lp group bottest meta setprefix &d[Тест]", "/lp group bottest meta setcolor &e", "/lp group bottest permission set say", "/lp group bottest permission set command.list false", "/lp user BotT parent addtemp bottest 4s"] {
            say(&mut s, c).await?;
            look(&mut s, &mut ws, 250).await?;
        }
        look(&mut t, &mut wt, 400).await?;
        let (tab, over) = shown(&wt, "BotT");
        if tab != "§d[Тест] §eBotT§r" || over != "§d[Тест] §e" || shown(&ws, "BotT").0 != tab {
            bail!("R) вид: Tab «{tab}», над головой «{over}», чат {}", ws.chat);
        }
        wt.chat.clear();
        say(&mut t, "привет &cцвет").await?;
        say(&mut t, "/say можно").await?;
        say(&mut t, "/list").await?;
        look(&mut t, &mut wt, 500).await?;
        if !wt.chat.contains("§d[Тест] §eBotT§r §8» §fпривет &cцвет") || !wt.chat.contains("] можно") || !wt.chat.contains("недоступна") {
            bail!("R) чат и права: {}", wt.chat);
        }
        println!("R) приставка в чате, Tab и над головой; право выдано, команда запрещена");
        // срок вышел — всё как было
        look(&mut t, &mut wt, 4800).await?;
        wt.chat.clear();
        say(&mut t, "/say ещё").await?;
        look(&mut t, &mut wt, 400).await?;
        if shown(&wt, "BotT").0.contains("Тест") || !wt.chat.contains("Нет прав") {
            bail!("R) срок не закончился: {:?} {}", shown(&wt, "BotT"), wt.chat);
        }
        println!("R) временная группа закончилась сама");
        // меню
        let msg = |v: Value| Buf::packet(0x17).string("MC189|Roles").bytes(v.to_string().as_bytes()).take();
        ws.menu.clear();
        say(&mut s, "/lp").await?;
        look(&mut s, &mut ws, 500).await?;
        let open = ws.menu.iter().find(|m| m["op"] == "open").context("R) меню не открылось")?;
        let cat = ws.menu.iter().find(|m| m["op"] == "catalog").context("R) нет списка прав")?["list"].as_array().map_or(0, Vec::len);
        if open["me"]["root"] != true || open["groups"]["bottest"]["weight"] != 40 || cat < 40 {
            bail!("R) меню: прав {cat}, {open}");
        }
        ws.menu.clear();
        s.send(msg(json!({ "op": "sel", "kind": "group", "id": "bottest" }))).await?;
        s.send(msg(json!({ "op": "do", "cmd": "group bottest permission set edit.* false" }))).await?;
        look(&mut s, &mut ws, 600).await?;
        let sel = ws.menu.iter().rev().find(|m| m["op"] == "state").context("R) меню не обновилось")?["sel"].clone();
        if !sel["perms"].as_array().is_some_and(|p| p.iter().any(|p| p[0] == "edit.*" && p[1] == false)) || ws.menu.last().is_none_or(|m| m["ok"] != true) {
            bail!("R) правка из меню: {sel}");
        }
        // обычный игрок через канал меню ничего не может
        t.send(msg(json!({ "op": "do", "cmd": "user BotT parent add owner" }))).await?;
        look(&mut t, &mut wt, 400).await?;
        if wt.menu.last().is_none_or(|m| m["ok"] != false) {
            bail!("R) чужая правка прошла");
        }
        // образец для снимков меню (modules189/roles/test.txt)
        if let Ok(f) = std::env::var("MC189_BOT_DUMP") {
            for c in ["user Sedoy parent add moder", "user Vika parent addtemp premium 30d", "user Vika permission set ban false", "user Vika meta setprefix &d[Вика]"] {
                say(&mut s, &format!("/lp {c}")).await?;
            }
            s.send(msg(json!({ "op": "open" }))).await?;
            s.send(msg(json!({ "op": "sel", "kind": "group", "id": "moder" }))).await?;
            s.send(msg(json!({ "op": "sel", "kind": "user", "id": "Vika" }))).await?;
            s.send(msg(json!({ "op": "log" }))).await?;
            ws.menu.clear();
            look(&mut s, &mut ws, 900).await?;
            std::fs::write(f, ws.menu.iter().map(Value::to_string).collect::<Vec<_>>().join("\n"))?;
        }
        println!("R) меню: список прав {cat}, правка прошла, чужому отказано");
        Ok(())
    }
    .await;
    say(&mut s, "/lp user BotT clear").await?;
    say(&mut s, "/lp deletegroup bottest").await?;
    ws.chat.clear();
    look(&mut s, &mut ws, 500).await?;
    if !ws.chat.contains("удалена") {
        bail!("R) группа не убралась: {}", ws.chat);
    }
    res
}

/// Регионы: BotS — оператор, BotT — обычный игрок в выживании. Площадка 13×13 далеко от всех (x, z = 3000…3012, y = 100), половина — регион.
async fn regions_step(addr: &str) -> Result<()> {
    use serde_json::{json, Value};
    #[derive(Default)]
    struct W {
        chat: String,
        bar: String,
        part: Vec<u8>,
        menu: Vec<Value>,
        /// (x, y, z) → последний присланный блок
        blocks: std::collections::HashMap<(i32, i32, i32), i32>,
        /// куда последний раз перенёс сервер (y — клиентский)
        at: Option<(f64, f64, f64)>,
        day: i64,
        speed: f64,
        abil: u8,
        mode: i32,
        health: f32,
        title: String,
        effects: Vec<u8>,
        window: bool,
        /// ячейка хотбара с автоматом и патронов в нём
        gun: Option<(i16, i16)>,
    }
    async fn look(b: &mut Bot, w: &mut W, ms: u64) -> Result<()> {
        let t0 = tokio::time::Instant::now();
        while let Some(left) = Duration::from_millis(ms).checked_sub(t0.elapsed()) {
            b.send(Buf::packet(0x03).u8(1).take()).await?;
            let Ok(p) = tokio::time::timeout(left.min(Duration::from_millis(50)), b.rd.packet(b.comp.is_some())).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x00 => {
                    let k = r.varint()?;
                    b.send(Buf::packet(0x00).varint(k).take()).await?;
                }
                0x02 => {
                    let v: Value = serde_json::from_str(&r.string(32767)?)?;
                    let bar = r.u8()? == 2;
                    let t = if bar { &mut w.bar } else { &mut w.chat };
                    *t += v["text"].as_str().unwrap_or("");
                    t.push('\n');
                }
                0x03 => {
                    r.i64()?;
                    w.day = r.i64()?;
                }
                0x06 => w.health = r.f32()?,
                0x08 => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    w.at = Some((x, y, z));
                    b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                }
                0x1D => {
                    r.varint()?;
                    w.effects.push(r.u8()?);
                }
                0x1E => {
                    r.varint()?;
                    let e = r.u8()?;
                    w.effects.retain(|x| *x != e);
                }
                0x20 => {
                    r.varint()?;
                    for _ in 0..r.i32()? {
                        let n = r.string(64)?;
                        let v = r.f64()?;
                        for _ in 0..r.varint()? {
                            for _ in 0..25 {
                                r.u8()?;
                            }
                        }
                        if n == "generic.movementSpeed" {
                            w.speed = v;
                        }
                    }
                }
                0x23 => {
                    let (x, y, z) = r.position()?;
                    w.blocks.insert((x, y, z), r.varint()?);
                }
                0x2B => {
                    let (k, v) = (r.u8()?, r.f32()?);
                    if k == 3 {
                        w.mode = v as i32;
                    }
                }
                0x2D => w.window = true,
                0x2F => {
                    let (win, slot, id) = (r.u8()?, r.i16()?, r.i16()?);
                    if win == 0 && slot >= 36 && id == 5200 {
                        r.u8()?;
                        w.gun = Some((slot - 36, r.i16()?));
                    }
                }
                0x39 => w.abil = r.u8()?,
                0x45 => {
                    if r.varint()? == 0 {
                        w.title = r.string(32767)?;
                    }
                }
                0x3F if r.string(64)? == "MC189|Regions" => {
                    let (i, n) = (r.u8()?, r.u8()?);
                    if i == 0 {
                        w.part.clear();
                    }
                    w.part.extend_from_slice(r.rest());
                    if i + 1 == n {
                        w.menu.push(serde_json::from_slice(&w.part)?);
                    }
                }
                _ => {}
            }
        }
        Ok(())
    }
    async fn say(b: &mut Bot, w: &mut W, t: &str) -> Result<()> {
        b.send(Buf::packet(0x01).string(t).take()).await?;
        look(b, w, 250).await
    }
    /// Шаг: y — высота над площадкой.
    async fn step(b: &mut Bot, w: &mut W, floor: f64, x: f64, up: f64, z: f64, ground: bool) -> Result<()> {
        b.send(Buf::packet(0x04).f64(x).f64(floor + up).f64(z).bool(ground).take()).await?;
        look(b, w, 250).await
    }
    async fn dig(b: &mut Bot, w: &mut W, x: i32, y: i32, z: i32) -> Result<()> {
        w.blocks.clear();
        w.bar.clear();
        b.send(Buf::packet(0x07).i8(0).position(x, y, z).i8(1).take()).await?;
        look(b, w, 900).await?;
        b.send(Buf::packet(0x07).i8(2).position(x, y, z).i8(1).take()).await?;
        look(b, w, 350).await
    }
    async fn click(b: &mut Bot, w: &mut W, x: i32, y: i32, z: i32) -> Result<()> {
        w.blocks.clear();
        w.bar.clear();
        w.window = false;
        b.send(Buf::packet(0x08).position(x, y, z).u8(1).i16(-1).u8(8).u8(8).u8(8).take()).await?;
        look(b, w, 350).await
    }
    let mut s = Bot::login(addr, "BotS").await?;
    let mut t = Bot::login(addr, "BotT").await?;
    let (mut ws, mut wt) = (W::default(), W::default());
    look(&mut t, &mut wt, 900).await?;
    look(&mut s, &mut ws, 900).await?;
    let mut edits = 0;
    let res: Result<()> = async {
        // чужому ничего нельзя
        for c in ["/rg define взлом", "/rg reload", "/rg"] {
            say(&mut t, &mut wt, c).await?;
        }
        if wt.chat.matches("Нет прав").count() < 2 || !wt.chat.contains("Регионов у тебя нет") {
            bail!("G) обычный игрок: {}", wt.chat);
        }
        // площадка из камня, люк и сундук на ней, регион на половине
        async fn area(s: &mut Bot, ws: &mut W, a: (i32, i32, i32), b: (i32, i32, i32)) -> Result<()> {
            for (n, p) in [(1, a), (2, b)] {
                say(s, ws, &format!("/tp {} {} {}", p.0 as f64 + 0.5, p.1, p.2 as f64 + 0.5)).await?;
                say(s, ws, &format!("/rg pos{n}")).await?;
            }
            Ok(())
        }
        say(&mut s, &mut ws, "/gm 1").await?;
        for (a, b, what) in [((3000, 100, 3000), (3012, 100, 3012), "//set 1"), ((3003, 101, 3003), (3003, 101, 3003), "//set 96"), ((3004, 101, 3005), (3004, 101, 3005), "//set 58")] {
            area(&mut s, &mut ws, a, b).await?;
            ws.chat.clear();
            say(&mut s, &mut ws, what).await?;
            if !ws.chat.contains("изменено блоков") {
                bail!("G) площадка: {}", ws.chat);
            }
            edits += 1;
        }
        area(&mut s, &mut ws, (3000, 90, 3000), (3006, 130, 3012)).await?;
        ws.chat.clear();
        say(&mut s, &mut ws, "/rg define botzone").await?;
        if !ws.chat.contains("создан: 7×13") {
            bail!("G) создание: {}", ws.chat);
        }
        say(&mut s, &mut ws, "/gm 0 BotT").await?;
        // на боевом роль «Игрок» может запрещать ломать — боту это право на время проверки
        say(&mut s, &mut ws, "/lp user BotT permission settemp world.break true 3m").await?;
        say(&mut s, &mut ws, "/lp user BotT permission settemp world.place false 3m").await?; // и без стройки двери должны открываться
        say(&mut s, &mut ws, "/tp BotT 3009.5 101 3009.5").await?;
        look(&mut t, &mut wt, 1500).await?;
        let (_, floor, _) = wt.at.context("G) BotT не перенесён")?;
        let fy = floor as i32 - 1;
        // ломать: снаружи можно, внутри нет
        dig(&mut t, &mut wt, 3010, fy, 3009).await?;
        look(&mut s, &mut ws, 200).await?;
        if wt.bar.contains("нельзя") {
            bail!("G) снаружи: {}", wt.bar);
        }
        // режим сам никому не даёт ломать («Хамелеон»): блок вернулся молча — стройку тут не проверить
        let locked = wt.blocks.get(&(3010, fy, 3009)) == Some(&16);
        step(&mut t, &mut wt, floor, 3008.3, 0.0, 3009.5, true).await?;
        dig(&mut t, &mut wt, 3006, fy, 3009).await?;
        if wt.blocks.get(&(3006, fy, 3009)) != Some(&16) || !(locked || wt.bar.contains("ломать блоки")) {
            bail!("G) внутри сломал: {:?} «{}»", wt.blocks, wt.bar);
        }
        println!("{}", if locked { "G) ломать: режим запрещает всем — пропуск" } else { "G) ломать: снаружи можно, в чужом регионе нет" });
        // не войти: сервер возвращает на место
        say(&mut s, &mut ws, "/rg flag botzone entry deny").await?;
        step(&mut t, &mut wt, floor, 3007.2, 0.0, 3009.5, true).await?;
        wt.at = None;
        wt.bar.clear();
        step(&mut t, &mut wt, floor, 3006.6, 0.0, 3009.5, true).await?;
        if wt.at.is_none_or(|p| (p.0 - 3007.2).abs() > 0.01) || !wt.bar.contains("Сюда нельзя") {
            bail!("G) вход: {:?} «{}»", wt.at, wt.bar);
        }
        // вошёл: приветствия, время, скорость, полёт, режим, эффект
        for f in ["entry", "greeting &aЗдравствуй, %player%", "greeting-title Зона", "farewell Пока", "time-lock midnight", "walk-speed 2", "fly allow", "game-mode adventure", "give-effects jump:2"] {
            say(&mut s, &mut ws, &format!("/rg flag botzone {f}")).await?;
        }
        wt.chat.clear();
        step(&mut t, &mut wt, floor, 3006.6, 0.0, 3009.5, true).await?;
        look(&mut t, &mut wt, 700).await?;
        if !wt.chat.contains("§aЗдравствуй, BotT") || !wt.title.contains("Зона") || wt.day != -18000 || (wt.speed - 0.2).abs() > 1e-6 || wt.abil & 4 == 0 || wt.mode != 2 || wt.effects != [8] {
            bail!("G) внутри: «{}» «{}» время {} скорость {} полёт {} режим {} эффекты {:?}", wt.chat, wt.title, wt.day, wt.speed, wt.abil, wt.mode, wt.effects);
        }
        step(&mut t, &mut wt, floor, 3007.4, 0.0, 3009.5, true).await?;
        look(&mut t, &mut wt, 1200).await?;
        if !wt.chat.contains("Пока") || wt.day == -18000 || (wt.speed - 0.1).abs() > 1e-6 || wt.abil & 4 != 0 || wt.mode != 0 || !wt.effects.is_empty() {
            bail!("G) снаружи осталось: «{}» время {} скорость {} полёт {} режим {} эффекты {:?}", wt.chat, wt.day, wt.speed, wt.abil, wt.mode, wt.effects);
        }
        println!("G) вход закрывается; внутри свои приветствие, время, скорость, полёт, режим и эффект — на выходе всё прежнее");
        for f in ["fly", "game-mode", "walk-speed", "time-lock", "give-effects"] {
            say(&mut s, &mut ws, &format!("/rg flag botzone {f}")).await?;
        }
        // пустая рука: в первых ячейках могут лежать предметы лобби — они забирают правую кнопку себе
        t.send(Buf::packet(0x09).i16(5).take()).await?;
        // люк: нельзя → разрешили → можно; верстак — можно всем
        step(&mut t, &mut wt, floor, 3005.5, 0.0, 3004.5, true).await?;
        click(&mut t, &mut wt, 3003, fy + 1, 3003).await?;
        if wt.blocks.get(&(3003, fy + 1, 3003)).is_none_or(|b| b >> 4 != 96 || b & 4 != 0) || !wt.bar.contains("нажимать") {
            bail!("G) люк открылся: {:?} «{}»", wt.blocks, wt.bar);
        }
        click(&mut t, &mut wt, 3004, fy + 1, 3005).await?;
        if !wt.window {
            bail!("G) верстак не открылся: «{}»", wt.bar);
        }
        t.send(Buf::packet(0x0D).u8(1).take()).await?;
        say(&mut s, &mut ws, "/rg flag botzone use allow").await?;
        ws.blocks.clear();
        click(&mut t, &mut wt, 3003, fy + 1, 3003).await?;
        look(&mut s, &mut ws, 300).await?;
        if !ws.blocks.iter().any(|(p, b)| (p.0, p.2) == (3003, 3003) && b & 4 != 0) || wt.bar.contains("нельзя") {
            bail!("G) люк не открылся: {:?} «{}»", ws.blocks, wt.bar);
        }
        println!("G) люк: запрещён, потом разрешён флагом; верстак доступен");
        // чат и команды
        say(&mut s, &mut ws, "/rg flag botzone send-chat deny").await?;
        say(&mut s, &mut ws, "/rg flag botzone blocked-cmds /list").await?;
        (wt.chat, wt.bar) = Default::default();
        say(&mut t, &mut wt, "слышно?").await?;
        say(&mut t, &mut wt, "/list").await?;
        if !wt.chat.is_empty() || !wt.bar.contains("писать в чат") || !wt.bar.contains("эту команду") {
            bail!("G) чат: «{}» «{}»", wt.chat, wt.bar);
        }
        // падение: с флагом — без урона, без него — урон
        say(&mut s, &mut ws, "/rg flag botzone fall-damage deny").await?;
        look(&mut t, &mut wt, 600).await?;
        wt.health = -1.0;
        for up in [9.0, 4.0] {
            // подряд: look между пакетами сообщал бы «стою на земле»
            t.send(Buf::packet(0x04).f64(3005.5).f64(floor + up).f64(3004.5).bool(false).take()).await?;
        }
        step(&mut t, &mut wt, floor, 3005.5, 0.0, 3004.5, true).await?;
        if wt.health != -1.0 {
            bail!("G) упал и ударился: {}", wt.health);
        }
        say(&mut s, &mut ws, "/rg flag botzone fall-damage").await?;
        look(&mut t, &mut wt, 600).await?;
        for up in [9.0, 4.0] {
            // подряд: look между пакетами сообщал бы «стою на земле»
            t.send(Buf::packet(0x04).f64(3005.5).f64(floor + up).f64(3004.5).bool(false).take()).await?;
        }
        step(&mut t, &mut wt, floor, 3005.5, 0.0, 3004.5, true).await?;
        ws.chat.clear();
        say(&mut s, &mut ws, "/falldamage").await?;
        if !ws.chat.contains("нет") && !(1.0..20.0).contains(&wt.health) { // режим мог выключить падения совсем
            bail!("G) падение без урона: {}", wt.health);
        }
        println!("G) чат, команды и урон от падения слушаются флагов");
        // оружие: внутри ранит, с pvp deny — нет, с shoot deny — не стреляет (обход защиты у оператора выключен)
        say(&mut s, &mut ws, "/gun give ak47").await?;
        look(&mut s, &mut ws, 400).await?;
        if let Some((slot, _)) = ws.gun {
            async fn fire(s: &mut Bot, ws: &mut W, t: &mut Bot, wt: &mut W) -> Result<(f32, i16)> {
                say(s, ws, "/heal BotT").await?;
                look(t, wt, 300).await?;
                ws.bar.clear();
                wt.health = 20.0;
                let was = ws.gun.map_or(0, |g| g.1);
                s.send(Buf::packet(0x08).position(-1, -1, -1).u8(255).i16(-1).u8(0).u8(0).u8(0).take()).await?;
                look(s, ws, 300).await?;
                look(t, wt, 300).await?;
                Ok((wt.health, was - ws.gun.map_or(0, |g| g.1)))
            }
            say(&mut s, &mut ws, "/tp BotS 3005.5 101 3001.5").await?;
            look(&mut s, &mut ws, 900).await?;
            let (sx, sy, sz) = ws.at.context("G) BotS не перенесён")?;
            say(&mut s, &mut ws, "/gm 0").await?; // в творческом сервер верит предмету из пакета, а бот шлёт пустую руку
            s.send(Buf::packet(0x09).i16(slot).take()).await?;
            s.send(Buf::packet(0x06).f64(sx).f64(sy).f64(sz).f32(0.0).f32(12.0).bool(true).take()).await?;
            look(&mut s, &mut ws, 600).await?;
            say(&mut s, &mut ws, "/gun mode").await?; // одиночный: очередь убила бы цель
            let open = fire(&mut s, &mut ws, &mut t, &mut wt).await?;
            say(&mut s, &mut ws, "/rg flag botzone pvp deny").await?;
            let peace = fire(&mut s, &mut ws, &mut t, &mut wt).await?;
            let told = ws.bar.contains("нельзя ранить");
            say(&mut s, &mut ws, "/rg flag botzone shoot deny").await?;
            say(&mut s, &mut ws, "/rg bypass off").await?;
            look(&mut s, &mut ws, 200).await?;
            let quiet = fire(&mut s, &mut ws, &mut t, &mut wt).await?;
            let safe = ws.bar.contains("нельзя стрелять");
            say(&mut s, &mut ws, "/rg bypass on").await?;
            if open.0 >= 20.0 && open.1 > 0 {
                println!("G) бой: попадания разбирает режим — урон не проверить");
            } else if open.0 >= 20.0 || peace != (20.0, open.1) || !told || quiet != (20.0, 0) || !safe {
                bail!("G) бой: открыто {open:?}, мирно {peace:?} {told}, без стрельбы {quiet:?} {safe}; «{}»", ws.bar);
            } else {
                println!("G) бой: пуля ранит ({}), с pvp deny — нет, с shoot deny — не стреляет", open.0);
            }
            say(&mut s, &mut ws, "/gm 1").await?;
            for f in ["pvp", "shoot"] {
                say(&mut s, &mut ws, &format!("/rg flag botzone {f}")).await?;
            }
        } else {
            println!("G) бой: оружия на сервере нет — пропуск");
        }
        // житель: строит сам, но флаги не его
        say(&mut s, &mut ws, "/rg addmember botzone BotT").await?;
        dig(&mut t, &mut wt, 3006, fy, 3005).await?;
        if wt.bar.contains("нельзя") || (!locked && wt.blocks.get(&(3006, fy, 3005)) == Some(&16)) {
            bail!("G) житель не сломал: {}", wt.bar);
        }
        let msg = |v: Value| Buf::packet(0x17).string("MC189|Regions").bytes(v.to_string().as_bytes()).take();
        wt.menu.clear();
        t.send(msg(json!({ "op": "open" }))).await?;
        t.send(msg(json!({ "op": "do", "cmd": "flag botzone pvp deny" }))).await?;
        look(&mut t, &mut wt, 400).await?;
        let st = wt.menu.iter().find(|m| m["op"] == "open").context("G) меню жителя не открылось")?;
        if st["list"].as_array().map(Vec::len) != Some(1) || wt.menu.last().is_none_or(|m| m["ok"] != false) {
            bail!("G) меню жителя: {st}");
        }
        // оператор: меню и граница в мире
        ws.menu.clear();
        say(&mut s, &mut ws, "/rg show on").await?;
        s.send(msg(json!({ "op": "open", "id": "botzone" }))).await?;
        s.send(msg(json!({ "op": "do", "cmd": "flag botzone pvp deny" }))).await?;
        look(&mut s, &mut ws, 600).await?;
        let of = |op: &str| ws.menu.iter().rev().find(|m| m["op"] == op).cloned().unwrap_or(Value::Null);
        let n = of("defs")["flags"].as_array().map_or(0, Vec::len);
        if n < 110 || of("state")["sel"]["r"]["flags"]["pvp"]["v"] != false || !of("map")["list"].as_array().is_some_and(|l| l.iter().any(|r| r[0] == "botzone")) || of("msg")["ok"] != true {
            bail!("G) меню: флагов {n}, {}", of("state"));
        }
        // образец для снимков меню (modules189/regions/test.txt)
        if let Ok(f) = std::env::var("MC189_BOT_DUMP") {
            for c in ["define Лобби Sedoy g:moder -r 30 -v", "preset Лобби spawn", "flag Лобби greeting &aДобро пожаловать, %player%!", "flag Лобби entry -g all allow", "setpriority Лобби 5", "define Тир -r 6", "setparent Тир Лобби", "preset Тир arena", "addmember Тир Vika", "define Дом_Вики Vika -r 9", "flag __global__ exp-drops deny"] {
                say(&mut s, &mut ws, &format!("/rg {c}")).await?;
            }
            ws.menu.clear();
            for v in [json!({ "op": "open", "id": "лобби" }), json!({ "op": "sel", "id": "тир" }), json!({ "op": "map" })] {
                s.send(msg(v)).await?;
            }
            look(&mut s, &mut ws, 900).await?;
            std::fs::write(f, ws.menu.iter().map(Value::to_string).collect::<Vec<_>>().join("\n"))?;
            for c in ["лобби", "тир", "дом_вики", "__global__"] {
                say(&mut s, &mut ws, &format!("/rg remove {c}")).await?;
            }
        }
        println!("G) житель строит, флаги не его; меню (флагов {n}) и границы у оператора");
        Ok(())
    }
    .await;
    ws.chat.clear();
    say(&mut s, &mut ws, "/rg show off").await?;
    say(&mut s, &mut ws, "/lp user BotT clear").await?;
    say(&mut s, &mut ws, "/rg remove botzone").await?;
    // сломанное ботом вернёт //set воздухом: площадка висела в пустоте
    for c in ["/tp 3000.5 100 3000.5", "/rg pos1", "/tp 3012.5 102 3012.5", "/rg pos2", "//set 0"] {
        say(&mut s, &mut ws, c).await?;
    }
    say(&mut s, &mut ws, "/tp BotT 3009.5 130 3009.5").await?;
    say(&mut t, &mut wt, "/spawn").await?;
    say(&mut s, &mut ws, "/spawn").await?;
    if edits > 0 && res.is_ok() && !ws.chat.contains("«botzone» удалён") {
        bail!("G) регион не убрался: {}", ws.chat);
    }
    res
}

async fn stands_step(addr: &str) -> Result<()> {
    use serde_json::{json, Value};
    use sha2::Digest;
    #[derive(Default)]
    struct W {
        mods: Option<String>,
        file: Vec<u8>,
        ed: Vec<Value>,
        /// тип 30: (eid, метаданные и прочее целиком)
        spawn: Vec<(i32, Vec<u8>)>,
        meta: Vec<(i32, Vec<u8>)>,
        equip: Vec<(i32, i16, Vec<u8>)>,
        gone: Vec<i32>,
        heads: Option<Value>,
        tp: Vec<i32>,
    }
    async fn look(b: &mut Bot, w: &mut W, ms: u64) -> Result<()> {
        let t0 = tokio::time::Instant::now();
        while let Some(left) = Duration::from_millis(ms).checked_sub(t0.elapsed()) {
            b.send(Buf::packet(0x03).u8(1).take()).await?;
            let Ok(p) = tokio::time::timeout(left.min(Duration::from_millis(50)), b.rd.packet(b.comp.is_some())).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x00 => {
                    let k = r.varint()?;
                    b.send(Buf::packet(0x00).varint(k).take()).await?;
                }
                0x08 => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                }
                0x0F => {
                    let id = r.varint()?;
                    if r.u8()? == 30 {
                        w.spawn.push((id, r.rest().to_vec()));
                    }
                }
                0x1C => w.meta.push((r.varint()?, r.rest().to_vec())),
                0x04 => w.equip.push((r.varint()?, r.i16()?, r.rest().to_vec())),
                0x13 => {
                    for _ in 0..r.varint()? {
                        w.gone.push(r.varint()?);
                    }
                }
                0x18 => w.tp.push(r.varint()?),
                0x3F => match r.string(64)?.as_str() {
                    "MC189|Mods" => w.mods = Some(String::from_utf8(r.rest().to_vec())?),
                    "MC189|HeadL" => w.heads = Some(serde_json::from_slice(r.rest())?),
                    "MC189|StandEd" => w.ed.push(serde_json::from_slice(r.rest())?),
                    "MC189|Asset" => {
                        r.u8()?;
                        let sha = r.string(64)?;
                        let (off, all) = (r.i32()?, r.i32()?);
                        if off as usize == w.file.len() {
                            w.file.extend_from_slice(r.rest());
                            if (w.file.len() as i32) < all {
                                b.send(Buf::packet(0x17).string("MC189|AssetC").u8(1).string(&sha).i32(w.file.len() as i32).take()).await?;
                            }
                        }
                    }
                    _ => {}
                },
                _ => {}
            }
        }
        Ok(())
    }
    fn msg(v: Value) -> Vec<u8> {
        Buf::packet(0x17).string("MC189|StandEd").bytes(v.to_string().as_bytes()).take()
    }
    fn has(d: &[u8], part: &[u8]) -> bool {
        d.windows(part.len()).any(|x| x == part)
    }
    let mut b = Bot::login(addr, "BotS").await?;
    let mut w = W::default();
    look(&mut b, &mut w, 1200).await?;
    // модули клиента
    b.send(Buf::packet(0x17).string("MC189|ModsC").u8(1).take()).await?;
    look(&mut b, &mut w, 600).await?;
    let mods: Value = serde_json::from_str(w.mods.as_deref().context("St) сервер не прислал список модулей")?)?;
    let m = mods.as_array().and_then(|a| a.iter().find(|m| m["id"] == "stands")).context("St) в списке нет stands")?;
    let sha = m["sha"].as_str().unwrap_or("").to_string();
    b.send(Buf::packet(0x17).string("MC189|AssetC").u8(1).string(&sha).i32(0).take()).await?;
    look(&mut b, &mut w, 800).await?;
    let got: String = sha2::Sha256::digest(&w.file).iter().map(|x| format!("{x:02x}")).collect();
    if got != sha || w.file.len() as u64 != m["size"].as_u64().unwrap_or(0) {
        bail!("St) файл модуля: {} байт, хэш не тот", w.file.len());
    }
    println!("St) модуль клиента stands {} скачан: {} байт", m["version"], w.file.len());
    // новая стойка
    b.send(Buf::packet(0x01).string("/stand new").take()).await?;
    look(&mut b, &mut w, 700).await?;
    let o = w.ed.last().cloned().context("St) редактор не открылся")?;
    let id = o["id"].as_u64().context("St) нет номера стойки")?;
    if o["op"] != "open" || o["stand"]["gravity"] != false || o["stand"]["arms"] != true || o["undo"] != true {
        bail!("St) новая стойка: {o}");
    }
    let (eid, body) = w.spawn.last().cloned().context("St) стойка не появилась")?;
    // метаданные 10: руки есть, подставка есть, тяжести у клиента нет
    if !has(&body, &[10, 0x02 | 0x04]) {
        bail!("St) не те признаки стойки");
    }
    println!("St) стойка №{id} стоит, тяжесть выключена, редактор открыт");
    w = W::default();
    // поза, имя, крашеная броня, предметы в обеих руках
    b.send(msg(json!({ "op": "set", "id": id, "g": 5, "stand": { "pose": { "rarm": [-90, 15, 0] }, "name": "&cБот", "show_name": true,
        "wear": { "chest": { "id": 299, "color": 0x12AB34 }, "hand": { "id": 276, "glint": true }, "off": { "id": 267, "fit": [0.5, 0, 0, 0, 90, 0, 2] },
            "helmet": { "id": 397, "damage": 3, "head": "ab".repeat(32), "label": "Бот" } } } }))).await?;
    look(&mut b, &mut w, 500).await?;
    let me = w.meta.iter().find(|x| x.0 == eid).context("St) правка не дошла (0x1C)")?.1.clone();
    let mut arm = vec![(7 << 5) | 14u8];
    for v in [-90f32, 15.0, 0.0] {
        arm.extend_from_slice(&v.to_be_bytes());
    }
    if !has(&me, &arm) || !has(&me, "§cБот".as_bytes()) || !has(&me, &[3, 1]) {
        bail!("St) поза или имя не те");
    }
    let chest = &w.equip.iter().find(|x| x.0 == eid && x.1 == 3).context("St) нагрудник не надет")?.2;
    if chest[..2] != 299i16.to_be_bytes() || !has(chest, &[b'c', b'o', b'l', b'o', b'r', 0, 0x12, 0xAB, 0x34]) {
        bail!("St) цвет кожаной брони не дошёл");
    }
    let (off, _) = w.spawn.last().cloned().context("St) предмет левой руки никто не держит")?;
    if off == eid || !w.equip.iter().any(|x| x.0 == off && x.1 == 0 && x.2[..2] == 267i16.to_be_bytes()) || w.gone.contains(&eid) {
        bail!("St) левая рука: помощник {off}, стойка {eid}, убрано {:?}", w.gone);
    }
    if !w.equip.iter().any(|x| x.0 == off && has(&x.2, b"0.5 0 0 0 90 0 2")) {
        bail!("St) положение предмета в руке не дошло");
    }
    if !w.equip.iter().any(|x| x.0 == eid && x.1 == 4 && has(&x.2, b"SkullOwner") && has(&x.2, b"textures")) {
        bail!("St) голова с картинкой не надета");
    }
    println!("St) голова с картинкой и своё положение предмета");
    println!("St) поза, имя, цвет брони и обе руки — на месте, без мигания");
    // выбор головы в окне: список с сервера
    b.send(Buf::packet(0x17).string("MC189|HeadQ").bytes(json!({ "r": "x1", "q": "melon", "page": 0, "n": 24 }).to_string().as_bytes()).take()).await?;
    look(&mut b, &mut w, 600).await?;
    let l = w.heads.take().context("St) список голов не пришёл")?;
    let hash = l["heads"][0][0].as_str().with_context(|| format!("St) список голов: {l}"))?.to_string();
    if l["r"] != "x1" || l["total"].as_u64().unwrap_or(0) == 0 || !l["heads"][0][1].as_str().unwrap_or("").to_lowercase().contains("melon") {
        bail!("St) список голов: {l}");
    }
    // голова из своей руки — с картинкой, положение в руке остаётся
    b.send(Buf::packet(0x01).string("/gm 1").take()).await?;
    look(&mut b, &mut w, 500).await?;
    b.send(Buf::packet(0x09).i16(0).take()).await?;
    let url = format!(r#"{{"textures":{{"SKIN":{{"url":"http://textures.minecraft.net/texture/{hash}"}}}}}}"#);
    let abc = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut val = Vec::new();
    for c in url.as_bytes().chunks(3) {
        let n = (c[0] as u32) << 16 | (*c.get(1).unwrap_or(&0) as u32) << 8 | *c.get(2).unwrap_or(&0) as u32;
        val.extend((0..4).map(|i| if i <= c.len() { abc[(n >> (18 - 6 * i) & 63) as usize] } else { b'=' }));
    }
    let mut cs = Buf::default();
    cs.i16(397).u8(1).i16(3).u8(10).u16(0).u8(10).u16(10).bytes(b"SkullOwner").u8(8).u16(4).bytes(b"Name").u16(4).bytes(b"Head");
    cs.u8(10).u16(10).bytes(b"Properties").u8(9).u16(8).bytes(b"textures").u8(10).i32(1);
    cs.u8(8).u16(5).bytes(b"Value").u16(val.len() as u16).bytes(&val).u8(0).u8(0).u8(0).u8(0);
    b.send(Buf::packet(0x10).i16(36).bytes(&cs.0).take()).await?;
    look(&mut b, &mut w, 400).await?;
    w.ed.clear();
    b.send(msg(json!({ "op": "hand", "id": id, "slot": "off" }))).await?;
    look(&mut b, &mut w, 400).await?;
    let h = w.ed.last().map(|a| a["stand"]["wear"]["off"].clone()).unwrap_or_default();
    if h["head"] != hash.as_str() || h["fit"][0] != 0.5 {
        bail!("St) голова из руки: {h}");
    }
    b.send(Buf::packet(0x10).i16(36).i16(-1).take()).await?;
    b.send(Buf::packet(0x01).string("/gm 0").take()).await?;
    b.send(msg(json!({ "op": "undo", "id": id }))).await?;
    look(&mut b, &mut w, 400).await?;
    println!("St) выбор головы ({} арбузных) и голова из своей руки", l["total"]);
    // одно движение мыши — одна отмена
    w = W::default();
    for i in 0..5 {
        b.send(msg(json!({ "op": "set", "id": id, "g": 6, "stand": { "yaw": i * 10 } }))).await?;
    }
    look(&mut b, &mut w, 300).await?;
    if w.tp.iter().filter(|x| **x == eid).count() == 0 {
        bail!("St) поворот не дошёл");
    }
    for bad in [json!({ "pose": { "tail": [0, 0, 0] } }), json!({ "wear": { "hand": { "id": 99999 } } }), json!({ "x": 100000 })] {
        b.send(msg(json!({ "op": "set", "id": id, "g": 0, "stand": bad }))).await?;
    }
    w.ed.clear();
    look(&mut b, &mut w, 300).await?;
    if w.ed.iter().filter(|v| !v["msg"].as_str().unwrap_or("").is_empty()).count() != 3 {
        bail!("St) неверные правки приняты: {:?}", w.ed);
    }
    w.ed.clear();
    b.send(msg(json!({ "op": "undo", "id": id }))).await?;
    look(&mut b, &mut w, 300).await?;
    let a = w.ed.last().cloned().context("St) «Отменить» молчит")?;
    if a["stand"]["wear"]["chest"]["color"] != 0x12AB34 || a["redo"] != true || a["stand"]["yaw"] == 40.0 {
        bail!("St) отмена поворота: {a}");
    }
    b.send(msg(json!({ "op": "undo", "id": id }))).await?;
    look(&mut b, &mut w, 300).await?;
    if w.ed.last().is_none_or(|a| a["stand"]["name"] != "" || a["stand"]["wear"].as_object().is_none_or(|o| !o.is_empty())) {
        bail!("St) вторая отмена: {:?}", w.ed.last());
    }
    println!("St) отмена и защита от неверных правок");
    // тяжесть: поднять и уронить
    b.send(msg(json!({ "op": "ground", "id": id }))).await?;
    look(&mut b, &mut w, 300).await?;
    let y = w.ed.last().and_then(|a| a["stand"]["y"].as_f64()).context("St) высота")?;
    b.send(msg(json!({ "op": "set", "id": id, "g": 9, "stand": { "y": y + 3.0, "gravity": true } }))).await?;
    look(&mut b, &mut w, 1500).await?;
    b.send(msg(json!({ "op": "pick", "id": id }))).await?;
    look(&mut b, &mut w, 300).await?;
    let now = w.ed.last().and_then(|a| a["stand"]["y"].as_f64()).unwrap_or(-1.0);
    if (now - y).abs() > 0.01 {
        bail!("St) с тяжестью не упала: {y} → {now}");
    }
    println!("St) включили тяжесть — упала на землю");
    // чужой без права
    {
        let mut c = Bot::login(addr, "BotV").await?;
        let mut q = W::default();
        look(&mut c, &mut q, 1500).await?;
        if !q.spawn.iter().any(|x| x.0 == eid) {
            bail!("St) другой игрок стойку не видит");
        }
        c.send(msg(json!({ "op": "delete", "id": id }))).await?;
        c.send(Buf::packet(0x01).string("/stand").take()).await?;
        c.send(Buf::packet(0x02).varint(eid).varint(0).take()).await?;
        look(&mut c, &mut q, 600).await?;
        if !q.ed.is_empty() || q.gone.contains(&eid) {
            bail!("St) игрок без права правит стойки");
        }
    }
    println!("St) другой игрок видит, но править не может");
    // щелчок по стойке открывает редактор
    w = W::default();
    b.send(Buf::packet(0x02).varint(eid).varint(0).take()).await?;
    look(&mut b, &mut w, 300).await?;
    if w.ed.last().is_none_or(|a| a["op"] != "open" || a["id"] != id) {
        bail!("St) щелчок по стойке не открыл редактор");
    }
    w = W::default();
    b.send(msg(json!({ "op": "delete", "id": id }))).await?;
    look(&mut b, &mut w, 500).await?;
    if !w.gone.contains(&eid) {
        bail!("St) удалённая стойка осталась");
    }
    println!("St) щелчок открывает, удаление убирает");
    Ok(())
}

/// Редактор построек (docs/EDITOR.md): привет, правка, отмена, возврат, библиотека, чужой регион, без прав. За собой всё отменяет.
async fn editor_step(addr: &str) -> Result<()> {
    use serde_json::Value;
    const ED: &str = "MC189|Ed";
    const AT: (i32, i32, i32) = (3008, 112, 3008);
    #[derive(Default)]
    struct W {
        chat: String,
        got: Vec<Vec<u8>>,
    }
    async fn look(b: &mut Bot, w: &mut W, ms: u64) -> Result<()> {
        let t0 = tokio::time::Instant::now();
        while let Some(left) = Duration::from_millis(ms).checked_sub(t0.elapsed()) {
            b.send(Buf::packet(0x03).u8(1).take()).await?;
            let Ok(p) = tokio::time::timeout(left.min(Duration::from_millis(50)), b.rd.packet(b.comp.is_some())).await else { continue };
            let p = p?;
            let mut r = Reader::new(&p);
            match r.varint()? {
                0x00 => {
                    let k = r.varint()?;
                    b.send(Buf::packet(0x00).varint(k).take()).await?;
                }
                0x02 => {
                    let v: Value = serde_json::from_str(&r.string(32767)?)?;
                    w.chat += v["text"].as_str().unwrap_or("");
                    w.chat.push('\n');
                }
                0x08 => {
                    let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                    b.send(Buf::packet(0x06).f64(x).f64(y).f64(z).f32(0.0).f32(0.0).bool(true).take()).await?;
                }
                0x3F => {
                    if r.string(64)? == ED {
                        w.got.push(r.rest().to_vec());
                    }
                }
                _ => {}
            }
        }
        Ok(())
    }
    async fn say(b: &mut Bot, w: &mut W, m: &str) -> Result<()> {
        w.chat.clear();
        b.send(Buf::packet(0x01).string(m).take()).await?;
        look(b, w, 350).await
    }
    async fn send(b: &mut Bot, d: &[u8]) -> Result<()> {
        b.send(Buf::packet(0x17).string(ED).bytes(d).take()).await
    }
    /// Ответ вида op, не дольше 8 с.
    async fn wait(b: &mut Bot, w: &mut W, op: u8) -> Result<Vec<u8>> {
        for _ in 0..80 {
            if let Some(i) = w.got.iter().position(|d| d[0] == op) {
                return Ok(w.got.remove(i));
            }
            look(b, w, 100).await?;
        }
        bail!("редактор: нет ответа {op}; чат: {}", w.chat)
    }
    /// Куб 16³ целиком из блока v на месте (cx, cy, cz)
    fn cubes(name: &str, group: i32, list: &[(i32, i32, i32)], v: u16) -> Result<Vec<u8>> {
        use std::io::Write;
        let mut b = Buf::default();
        b.string(name).i32(group).i32(list.len() as i32);
        for c in list {
            b.i32(c.0).i32(c.1).i32(c.2).u16(u16::MAX);
            for _ in 0..4096 {
                b.u16(v);
            }
        }
        let mut z = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::fast());
        z.write_all(&b.0)?;
        Ok(z.finish()?)
    }
    /// Отправить правку кусками и дождаться ответа: сколько изменилось и почему отказали.
    async fn edit(b: &mut Bot, w: &mut W, id: i32, data: &[u8]) -> Result<(u32, String)> {
        w.got.retain(|d| d[0] != 1);
        let n = data.len().div_ceil(20).min(3).max(1);
        let size = data.len().div_ceil(n);
        for (i, c) in data.chunks(size).enumerate() {
            send(b, Buf::default().u8(1).i32(id).u16(i as u16).u16(data.chunks(size).count() as u16).bytes(c).0.as_slice()).await?;
        }
        let a = wait(b, w, 1).await?;
        let mut r = Reader::new(&a[1..]);
        if r.i32()? != id {
            bail!("редактор: ответ не на ту правку");
        }
        let n = r.i32()? as u32;
        Ok((n, String::from_utf8_lossy(r.rest()).into_owned()))
    }
    let mut s = Bot::login(addr, "BotS").await?;
    let mut t = Bot::login(addr, "BotT").await?;
    let (mut ws, mut wt) = (W::default(), W::default());
    look(&mut t, &mut wt, 900).await?;
    look(&mut s, &mut ws, 900).await?;
    let mut steps = 0;
    let res: Result<()> = async {
        send(&mut s, &[0]).await?;
        let h: Value = serde_json::from_slice(&wait(&mut s, &mut ws, 0).await?[1..])?;
        if h["can"] != true || h["schem"] != true {
            bail!("редактор: у оператора нет прав: {h}");
        }
        let turns = wait(&mut s, &mut ws, 3).await?;
        println!("E) привет: права есть, таблица поворотов {} байт", turns.len());
        send(&mut t, &[0]).await?;
        let h: Value = serde_json::from_slice(&wait(&mut t, &mut wt, 0).await?[1..])?;
        let one = cubes("проверка", 0, &[(AT.0 >> 4, AT.1 >> 4, AT.2 >> 4)], 16)?;
        send(&mut t, Buf::default().u8(1).i32(1).u16(0).u16(1).bytes(&one).0.as_slice()).await?;
        let no = wait(&mut t, &mut wt, 6).await?;
        if h["can"] != false || no[1] != 0 {
            bail!("редактор: обычный игрок может строить: {h}");
        }
        println!("E) без права edit — отказ");
        say(&mut s, &mut ws, "/gm 1").await?;
        say(&mut s, &mut ws, &format!("/tp {} {} {}", AT.0, AT.1 + 20, AT.2)).await?;
        // место могло быть занято: сначала очистить (и это потом отменить)
        let clear = edit(&mut s, &mut ws, 2, &cubes("очистить", 0, &[(AT.0 >> 4, AT.1 >> 4, AT.2 >> 4)], 0)?).await?;
        steps += (clear.0 > 0) as u8;
        let a = edit(&mut s, &mut ws, 3, &one).await?;
        steps += (a.0 > 0) as u8;
        let b = edit(&mut s, &mut ws, 4, &one).await?;
        if a != (4096, String::new()) || b != (0, String::new()) {
            bail!("редактор: правка {a:?}, повтор {b:?}");
        }
        ws.got.clear();
        send(&mut s, &[2, 1]).await?;
        let h: Value = serde_json::from_slice(&wait(&mut s, &mut ws, 2).await?[1..])?;
        steps -= 1;
        if h["redo"][0][0] != "проверка" || h["redo"][0][1] != 4096 {
            bail!("редактор: история после отмены {h}");
        }
        send(&mut s, &[3, 1]).await?;
        wait(&mut s, &mut ws, 2).await?;
        steps += 1;
        let c = edit(&mut s, &mut ws, 5, &one).await?;
        if c.0 != 0 {
            bail!("редактор: вернулось не всё: {c:?}");
        }
        println!("E) правка 4096 блоков, отмена, возврат — верно");
        // мазок из двух частей — один шаг
        let top = AT.1 / 16 + 1;
        for (i, x) in [0, 1].into_iter().enumerate() {
            edit(&mut s, &mut ws, 6 + i as i32, &cubes("мазок", 77, &[((AT.0 >> 4) + x, top, AT.2 >> 4)], 80)?).await?;
        }
        steps += 1;
        ws.got.clear();
        send(&mut s, &[2, 1]).await?;
        steps -= 1;
        let h: Value = serde_json::from_slice(&wait(&mut s, &mut ws, 2).await?[1..])?;
        if h["redo"][0][1] != 8192 {
            bail!("редактор: мазок отменился по частям: {h}");
        }
        println!("E) мазок из двух частей отменяется разом");
        // чужой регион
        for (n, p) in [(1, AT), (2, (AT.0 + 4, AT.1 + 4, AT.2 + 4))] {
            say(&mut s, &mut ws, &format!("/tp {} {} {}", p.0 as f64 + 0.5, p.1, p.2 as f64 + 0.5)).await?;
            say(&mut s, &mut ws, &format!("/rg pos{n}")).await?;
        }
        // команды // и окно делят одну историю
        say(&mut s, &mut ws, "//set 5").await?;
        let set = ws.chat.contains("125");
        for (c, want) in [("//copy", "Скопировано 5×5×5"), ("//rotate", ""), ("//paste", "paste: изменено"), ("//undo", "undo"), ("//undo", "undo: блоков 125")] {
            say(&mut s, &mut ws, c).await?;
            if !set || !ws.chat.contains(want) {
                bail!("редактор: {c}: {}", ws.chat);
            }
        }
        println!("E) //set, //copy, //rotate, //paste, //undo — верно");
        say(&mut s, &mut ws, "/rg define boteditor").await?;
        let made = ws.chat.contains("создан");
        say(&mut s, &mut ws, "/lp user BotT permission settemp edit true 3m").await?;
        say(&mut s, &mut ws, "/gm 1 BotT").await?;
        look(&mut t, &mut wt, 500).await?;
        let d = edit(&mut t, &mut wt, 8, &cubes("чужое", 0, &[(AT.0 >> 4, AT.1 >> 4, AT.2 >> 4)], 32)?).await?;
        if made && !d.1.contains("регион") {
            bail!("редактор: правит чужой регион: {d:?}");
        }
        println!("{}", if made { "E) в чужом регионе — отказ" } else { "E) регионов на сервере нет — пропуск" });
        // библиотека: сохранить, список, забрать, удалить
        let f = {
            use std::io::Write;
            let mut b = Vec::new();
            for v in [2u16, 1, 1] {
                b.extend(v.to_be_bytes());
            }
            b.extend([0u8; 12]);
            for v in [16u16, 32] {
                b.extend(v.to_le_bytes());
            }
            let mut z = flate2::write::ZlibEncoder::new(b"MC189SC1".to_vec(), flate2::Compression::fast());
            z.write_all(&b)?;
            z.finish()?
        };
        // то, что собрал сам модуль клиента (modules189/editor/test Dump)
        let dump = std::env::var("MC189_BOT_DIR").ok();
        let f = dump.as_ref().and_then(|d| std::fs::read(format!("{d}/clip.mcs")).ok()).unwrap_or(f);
        if let Some(e) = dump.and_then(|d| std::fs::read(format!("{d}/edit.bin")).ok()) {
            let r = edit(&mut s, &mut ws, 12, &e).await?;
            steps += (r.0 > 0) as u8;
            println!("E) правка, собранная клиентом: {r:?}");
            if r.0 != 4096 + 3 || !r.1.is_empty() {
                bail!("редактор: сервер и клиент понимают правку по-разному");
            }
        }
        send(&mut s, Buf::default().u8(6).i32(9).u16(0).u16(1).string("Проверка бота").bytes(&f).0.as_slice()).await?;
        let m = wait(&mut s, &mut ws, 6).await?;
        if m[1] == 1 {
            send(&mut s, Buf::default().u8(5).string("Проверка бота").0.as_slice()).await?;
            let p = wait(&mut s, &mut ws, 5).await?;
            if !p.ends_with(&f) {
                bail!("редактор: постройка вернулась другой");
            }
            send(&mut s, Buf::default().u8(7).string("Проверка бота").0.as_slice()).await?;
            wait(&mut s, &mut ws, 6).await?;
            println!("E) библиотека: сохранил, забрал, удалил");
        } else {
            bail!("редактор: постройка не сохранилась: {}", String::from_utf8_lossy(&m[2..]));
        }
        // битая посылка не роняет сервер
        let bad = edit(&mut s, &mut ws, 10, &[1, 2, 3]).await?;
        if bad.1.is_empty() {
            bail!("редактор: мусор принят");
        }
        // большая: 64 куба — 262 144 блока
        let list: Vec<_> = (0..64).map(|i| ((AT.0 >> 4) + i % 4, top + 1 + i / 16, (AT.2 >> 4) + i / 4 % 4)).collect();
        let t0 = std::time::Instant::now();
        let big = edit(&mut s, &mut ws, 11, &cubes("большая", 0, &list, 16)?).await?;
        steps += 1;
        if big.0 != 262_144 {
            bail!("редактор: большая правка {big:?}");
        }
        println!("E) 262 144 блока за {} мс", t0.elapsed().as_millis());
        Ok(())
    }
    .await;
    if steps > 0 {
        send(&mut s, &[2, steps]).await?;
        look(&mut s, &mut ws, 1500).await?;
    }
    for c in ["/rg remove boteditor", "/lp user BotT permission unsettemp edit", "/gm 0 BotT"] {
        say(&mut s, &mut ws, c).await?;
    }
    println!("E) убрал за собой");
    res
}
