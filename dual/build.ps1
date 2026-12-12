# Прототип «одно окно» (docs/ONE-WINDOW.md): dist\Cadance-OneWindow.jar — лаунчер, Windows и Mac. Нужен JDK 21+.
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$out = "$PSScriptRoot\build"
Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$out\lw2", "$out\lw3", "$PSScriptRoot\lib" | Out-Null
& "$root\build-loader.ps1"
# LWJGL 3 — только для сборки (в git не кладётся); у игрока его качает лаунчер с серверов Mojang
foreach ($m in 'lwjgl', 'lwjgl-glfw', 'lwjgl-opengl') {
    $f = "$PSScriptRoot\lib\$m-3.3.3.jar"
    if (-not (Test-Path $f)) { Invoke-WebRequest "https://libraries.minecraft.net/org/lwjgl/$m/3.3.3/$m-3.3.3.jar" -OutFile $f }
}
$lib = "$root\loader\lib"
$s2 = @(Get-ChildItem -Recurse "$PSScriptRoot\api", "$PSScriptRoot\lw2" -Filter *.java | ForEach-Object FullName)
javac -nowarn -encoding UTF-8 --release 8 -cp "$lib\lwjgl-2.9.4-nightly-20150209.jar" -d "$out\lw2" @s2
if ($LASTEXITCODE) { throw 'javac lw2' }
$s3 = @(Get-ChildItem -Recurse "$PSScriptRoot\lw3" -Filter *.java | ForEach-Object FullName)
javac -nowarn -encoding UTF-8 --release 21 -cp "$PSScriptRoot\lib\lwjgl-3.3.3.jar;$PSScriptRoot\lib\lwjgl-glfw-3.3.3.jar;$PSScriptRoot\lib\lwjgl-opengl-3.3.3.jar;$lib\asm-9.8.jar;$out\lw2" -d "$out\lw3" @s3
if ($LASTEXITCODE) { throw 'javac lw3' }
& "$root\build-launcher-jar.ps1"
$cls = "$root\launcher-jar\build\classes"
jar --create --file "$cls\onewindow-lw2.jar" -C "$out\lw2" .
jar --create --file "$cls\onewindow-lw3.jar" -C "$out\lw3" .
jar --create --file "$root\dist\Cadance-OneWindow.jar" --main-class mc189.launcher.Main -C $cls .
if ($LASTEXITCODE) { throw 'jar' }
Remove-Item "$root\dist\MC189-Launcher.jar" # обычный лаунчер из этой ветки не нужен
Write-Host "dist\Cadance-OneWindow.jar"
