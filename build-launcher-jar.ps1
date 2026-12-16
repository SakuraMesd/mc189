# Лаунчер одним jar-файлом (macOS, Windows, Linux): dist\MC189-Launcher.jar. Нужен JDK 8+ и собранный загрузчик.
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
if (-not (Test-Path "$root\launcher\assets\mc189-loader.jar")) { & "$root\build-loader.ps1" }
$out = "$root\launcher-jar\build"
Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$out\classes", "$root\dist" | Out-Null
$gson = "$root\loader\lib\gson-2.2.4.jar"
$src = @(Get-ChildItem -Recurse "$root\launcher-jar\src" -Filter *.java | ForEach-Object FullName)
javac -nowarn -encoding UTF-8 --release 8 -cp $gson -d "$out\classes" @src
if ($LASTEXITCODE) { throw 'javac launcher-jar' }
Push-Location "$out\classes"
jar xf $gson com
Pop-Location
Copy-Item "$root\launcher\assets\mc189-loader.jar" "$out\classes\mc189-loader.jar"
Copy-Item "$root\launcher\assets\retexture.txt" "$out\classes\retexture.txt"
Copy-Item "$root\launcher\assets\troubles.txt" "$out\classes\troubles.txt"
Copy-Item "$root\launcher\assets\modern_sounds.txt" "$out\classes\modern_sounds.txt"
# оформление (картинки и шрифты Cadance) и номер выпуска для самообновления (publish_client.py ставит MC189_LAUNCHER_SEQ)
Copy-Item -Recurse "$root\launcher-jar\res" "$out\classes\res"
# OptiFine (разрешение автора — у юзера; в git файла нет): CADANCE_OPTIFINE или launcher-tauri\optifine, как у Cadance.exe
$of = if ($env:CADANCE_OPTIFINE) { $env:CADANCE_OPTIFINE } else { "$root\launcher-tauri\optifine\OptiFine_1.8.9_HD_U_M5.jar" }
if (Test-Path $of) {
    if ((Get-FileHash $of -Algorithm SHA1).Hash -ne 'd362d58a28f5373b141b9e426e8e160638bfafcd') { throw "${of}: не тот OptiFine (sha1)" }
    Copy-Item $of "$out\classes\optifine.jar"
} elseif ($env:MC189_LAUNCHER_SEQ) { throw "OptiFine для вшивания не найден: $of" } else { Write-Warning "OptiFine не вшит: нет $of" }
if ($env:MC189_LAUNCHER_SEQ) { [IO.File]::WriteAllText("$out\classes\launcher_seq.txt", $env:MC189_LAUNCHER_SEQ) }
if ($env:MC189_LAUNCHER_TEST) { [IO.File]::WriteAllText("$out\classes\launcher_test.txt", $env:MC189_LAUNCHER_TEST) } # проверочный: без обновлений с хоста
jar --create --file "$root\dist\MC189-Launcher.jar" --main-class mc189.launcher.Main -C "$out\classes" .
if ($LASTEXITCODE) { throw 'jar launcher-jar' }
Write-Host "Лаунчер-jar: $root\dist\MC189-Launcher.jar"
