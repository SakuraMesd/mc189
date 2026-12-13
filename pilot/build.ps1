# Пилот (docs/PILOT.md): dist\pilot.jar; -Kit — ещё и папка для ноутбука со своей Java (dist\Pilot-Windows.zip). Нужен JDK 25.
param([switch]$Kit)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$out = "$PSScriptRoot\build"
Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$out\classes", "$root\dist" | Out-Null
$src = @(Get-ChildItem -Recurse "$PSScriptRoot\src" -Filter *.java | ForEach-Object FullName)
javac -nowarn -encoding UTF-8 --release 8 -d "$out\classes" @src
if ($LASTEXITCODE) { throw 'javac pilot' }
jar --create --file "$root\dist\pilot.jar" --main-class mc189.pilot.Main -C "$out\classes" .
if ($LASTEXITCODE) { throw 'jar pilot' }
if ($Kit) {
    $k = "$out\Pilot"
    New-Item -ItemType Directory -Force $k | Out-Null
    # своя маленькая Java: на ноутбуке ничего ставить не нужно
    jlink --add-modules 'java.se,jdk.management,jdk.unsupported,jdk.crypto.mscapi,jdk.zipfs,jdk.charsets,jdk.localedata' --strip-debug --no-header-files --no-man-pages --output "$k\java"
    if ($LASTEXITCODE) { throw 'jlink' }
    Copy-Item "$root\dist\pilot.jar" "$k\pilot.jar"
    Copy-Item "$root\dist\MC189-Launcher.jar" "$k\Cadance.jar"
    [IO.File]::WriteAllText("$k\PILOT.bat", "@echo off`r`ncd /d `"%~dp0`"`r`nstart `"`" `"java\bin\javaw.exe`" -jar pilot.jar`r`n")
    Remove-Item "$root\dist\Pilot-Windows.zip" -ErrorAction SilentlyContinue
    Compress-Archive -Path $k -DestinationPath "$root\dist\Pilot-Windows.zip"
}
