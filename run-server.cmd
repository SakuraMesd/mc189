@echo off
rem Сервер 1.8.9 на Rust. Порт/мир можно поменять: set MC189_ADDR=0.0.0.0:25565 / set MC189_WORLD=world
cd /d "%~dp0"
target\release\mc189-server.exe
pause
