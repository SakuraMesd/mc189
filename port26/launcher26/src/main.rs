#![cfg_attr(all(not(debug_assertions), not(test)), windows_subsystem = "windows")]
//! Cadance26 — лаунчер клиента 26.4.1, окно как у Cadance 1.8.9 (src/ui). Ключи без окна:
//! `--prepare-only` (установка и команда запуска), `--self-update-only` (проверка самообновления),
//! `--shot <png> [auth|register|home|trouble|profile|settings|advanced|remembered|change]` (снимок страницы).
#[allow(dead_code)]
mod accounts;
#[allow(dead_code)]
mod auth;
#[allow(dead_code)]
mod home;
#[allow(dead_code)]
mod hero;
#[allow(dead_code)]
mod install;
#[allow(dead_code)]
mod modes;
mod net;
#[allow(dead_code)]
mod remember;
#[allow(dead_code)]
mod report;
#[allow(dead_code)]
mod settings;
#[allow(dead_code)] // skin::Choice — прежнее окно
mod skin;
#[allow(dead_code)]
mod trouble;
mod ui;

use install::{Paths, Res};
use std::path::Path;

/// `--prepare-only`: всё скачать и напечатать команду запуска (без ключа и без аккаунтов).
fn prepare_only(paths: &Paths) -> Res<()> {
    let s = settings::Settings::load(paths);
    let nick = if auth::valid_nick(&s.nick) { s.nick.clone() } else { "TestPlayer".into() };
    let inst = install::install(&Default::default(), paths, None)?;
    let c = install::command(paths, &inst, &s.launch_opts(&paths.root, &nick));
    println!(
        "{}",
        std::iter::once(c.get_program())
            .chain(c.get_args())
            .map(|a| format!("\"{}\"", a.to_string_lossy()))
            .collect::<Vec<_>>()
            .join(" ")
    );
    Ok(())
}

/// `--self-update-only`: то же, что фоновое самообновление, с ответом в вывод (docs/CLIENT-UPDATES26.md).
fn self_update_only(paths: &Paths) -> Res<()> {
    let u = upd26::Upd::new(&paths.root);
    match upd26::app_dir() {
        Some(base) => match u.self_update(upd26::build(), &base)? {
            Some(n) => println!("самообновление: скачан выпуск {n} (включится при следующем запуске)"),
            None => println!("самообновление: свой выпуск {} — обновлять нечего", upd26::build()),
        },
        None => {
            let m = u.fetch()?;
            println!("самообновление: запущен не из Cadance26.exe; выпуск на хосте {}, лаунчер {:?}", m.seq, m.app_build());
        }
    }
    Ok(())
}

fn main() -> Res<()> {
    // запустились: выпуск рабочий (Cadance26.exe не сочтёт его сломанным — отметка ok-N)
    upd26::started(upd26::build());
    let args: Vec<String> = std::env::args().collect();
    if let Some(i) = args.iter().position(|a| a == "--shot") {
        let out = args.get(i + 1).ok_or("--shot <файл.png> [страница]")?;
        return ui::shot_png(Path::new(out), args.get(i + 2).map_or("home", String::as_str));
    }
    let paths = Paths::new()?;
    if args.iter().any(|a| a == "--prepare-only") {
        return prepare_only(&paths);
    }
    if args.iter().any(|a| a == "--self-update-only") {
        return self_update_only(&paths);
    }
    ui::window(paths)
}

#[cfg(test)]
mod tests {
    #[test]
    fn offline_id() {
        assert_eq!(crate::install::offline_uuid("Steve"), "5627dd98e6be3c21b8a8e92344183641");
    }
}
