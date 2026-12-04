# Полная сборка: загрузчик модов (Java) → он вшивается в лаунчер → сервер, тест-бот, лаунчер (Rust)
$ErrorActionPreference = 'Stop'
& "$PSScriptRoot\build-loader.ps1"
$mingw = "$env:LOCALAPPDATA\Microsoft\WinGet\Packages\BrechtSanders.WinLibs.POSIX.UCRT_Microsoft.Winget.Source_8wekyb3d8bbwe\mingw64\bin"
if (Test-Path $mingw) { $env:PATH = "$mingw;$env:PATH" }
Push-Location $PSScriptRoot
cargo build --release
Pop-Location

# готовые билды лаунчера для раздачи
$dist = "$PSScriptRoot\dist"
New-Item -ItemType Directory -Force $dist | Out-Null
Copy-Item "$PSScriptRoot\target\release\Launcher189.exe" "$dist\Launcher189.exe" -Force
Write-Host "Лаунчер: $dist\Launcher189.exe"
