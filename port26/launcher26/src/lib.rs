//! Ядро Cadance26: вся логика лаунчера без окна — вход и аккаунты, настройки, режимы, установка и запуск игры, карточки
//! ошибок и отчёт, обновления. Окна поверх него два: egui для Windows (`ui`, функция `window`, бинарник Cadance26) и
//! приложение на Swift для Mac (port26/mac-app), которое зовёт ядро через C API (`capi`, заголовок
//! port26/mac-app/core/cadance_core.h). Логика одна на оба окна — ничего не повторяется в Swift.
pub mod accounts;
pub mod aot;
#[allow(dead_code)]
pub mod auth;
pub mod capi;
pub mod cli;
pub mod effects;
#[allow(dead_code)]
pub mod hero;
#[allow(dead_code)]
pub mod home;
#[allow(dead_code)]
pub mod install;
pub mod macupd;
#[allow(dead_code)]
pub mod modes;
pub mod net;
pub mod news;
pub mod play;
#[allow(dead_code)]
pub mod remember;
#[allow(dead_code)]
pub mod report;
#[allow(dead_code)]
pub mod settings;
#[allow(dead_code)]
pub mod skin;
pub mod splash;
#[allow(dead_code)]
pub mod trouble;
#[cfg(feature = "window")]
pub mod ui;
