# Пилот (docs/PILOT.md): dist\pilot.jar; -Kit — ещё и папка для ноутбука со своей Java (dist\Pilot-Windows.zip). Нужен JDK 17+.
param([switch]$Kit)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$out = "$PSScriptRoot\build"
Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$out\classes", "$root\dist" | Out-Null
$src = @(Get-ChildItem -Recurse "$PSScriptRoot\src" -Filter *.java | ForEach-Object FullName)
javac -nowarn -encoding UTF-8 --release 17 -d "$out\classes" @src
if ($LASTEXITCODE) { throw 'javac pilot' }
jar --create --file "$root\dist\pilot.jar" --main-class mc189.pilot.Main -C "$out\classes" .
if ($LASTEXITCODE) { throw 'jar pilot' }
if ($Kit) {
    $k = "$out\Pilot"
    New-Item -ItemType Directory -Force $k | Out-Null
    # своя маленькая Java: на ноутбуке ничего ставить не нужно
    jlink --vm server --add-modules 'java.desktop,java.sql,java.management,java.naming,jdk.management,jdk.unsupported,jdk.crypto.ec,jdk.crypto.mscapi' --strip-debug --no-header-files --no-man-pages --output "$k\java"
    if ($LASTEXITCODE) { throw 'jlink' }
    Copy-Item "$root\dist\pilot.jar" "$k\pilot.jar"
    Copy-Item "$root\dist\MC189-Launcher.jar" "$k\Cadance.jar"
    [IO.File]::WriteAllText("$k\PILOT.bat", "@echo off`r`ncd /d `"%~dp0`"`r`nstart `"`" `"java\bin\javaw.exe`" -Dsun.java2d.uiScale=1 -jar pilot.jar`r`n")
    # от администратора: Windows спросит разрешение у того, кто за ноутбуком
    [IO.File]::WriteAllText("$k\PILOT-ADMIN.bat", "@echo off`r`npowershell -NoProfile -Command `"Start-Process -Verb RunAs -WorkingDirectory '%~dp0.' -FilePath '%~dp0java\bin\javaw.exe' -ArgumentList '-Dsun.java2d.uiScale=1','-jar','pilot.jar'`"`r`n")
    Remove-Item "$root\dist\Pilot-Windows.zip" -ErrorAction SilentlyContinue
    jar --create --no-manifest --file "$root\dist\Pilot-Windows.zip" -C $out Pilot # архив меньше, чем у Compress-Archive
}
