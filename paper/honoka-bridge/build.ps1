# Сборка плагина HonokaBridge без Maven (Windows, PowerShell 5.1+). Нужен JDK 21+ в PATH.
#   .\build.ps1            — скачать недостающие jar в lib\, собрать build\HonokaBridge.jar и прогнать самотест
#   .\build.ps1 -NoTest    — без самотеста
param([switch]$NoTest)
$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$root = $PSScriptRoot
$lib = Join-Path $root 'lib'
$build = Join-Path $root 'build'
$repo = 'https://repo.papermc.io/repository/maven-public'
New-Item -ItemType Directory -Force $lib | Out-Null

function Get-Lib([string]$name, [string]$url) {
    $dst = Join-Path $lib $name
    if (Test-Path $dst) { return }
    Write-Host "Качаю $name"
    $tmp = "$dst.part"
    Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $tmp
    Move-Item -Force $tmp $dst
}

# paper-api: последняя сборка 1.21.11-R0.1-SNAPSHOT (точная версия — в lib\paper-api.version)
if (-not (Test-Path (Join-Path $lib 'paper-api.jar'))) {
    $base = "$repo/io/papermc/paper/paper-api/1.21.11-R0.1-SNAPSHOT"
    [xml]$meta = (Invoke-WebRequest -UseBasicParsing -Uri "$base/maven-metadata.xml").Content
    $snap = $meta.metadata.versioning.snapshot
    $ver = "1.21.11-R0.1-$($snap.timestamp)-$($snap.buildNumber)"
    Get-Lib 'paper-api.jar' "$base/paper-api-$ver.jar"
    Set-Content -Encoding ascii (Join-Path $lib 'paper-api.version') $ver
}
# Зависимости paper-api, без которых не проходит javac (версии — из pom paper-api 1.21.11)
Get-Lib 'adventure-api.jar'   "$repo/net/kyori/adventure-api/4.26.1/adventure-api-4.26.1.jar"
Get-Lib 'adventure-key.jar'   "$repo/net/kyori/adventure-key/4.26.1/adventure-key-4.26.1.jar"
Get-Lib 'examination-api.jar' "$repo/net/kyori/examination-api/1.3.0/examination-api-1.3.0.jar"
Get-Lib 'bungeecord-chat.jar' "$repo/net/md-5/bungeecord-chat/1.21-R0.2-deprecated%2Bbuild.21/bungeecord-chat-1.21-R0.2-deprecated%2Bbuild.21.jar"
Get-Lib 'annotations.jar'     "$repo/org/jetbrains/annotations/26.0.2-1/annotations-26.0.2-1.jar"
Get-Lib 'jspecify.jar'        "$repo/org/jspecify/jspecify/1.0.0/jspecify-1.0.0.jar"

$cp = (Get-ChildItem $lib -Filter *.jar | ForEach-Object { $_.FullName }) -join ';'
$classes = Join-Path $build 'classes'
$testClasses = Join-Path $build 'test-classes'
if (Test-Path $classes) { Remove-Item -Recurse -Force $classes }
if (Test-Path $testClasses) { Remove-Item -Recurse -Force $testClasses }
New-Item -ItemType Directory -Force $classes, $testClasses | Out-Null

Write-Host 'Компилирую'
$src = Get-ChildItem (Join-Path $root 'src\main\java') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& javac --release 21 -encoding UTF-8 -Xlint:all -cp $cp -d $classes $src
if ($LASTEXITCODE -ne 0) { throw 'javac: ошибка компиляции' }
Copy-Item -Recurse -Force (Join-Path $root 'src\main\resources\*') $classes

$jar = Join-Path $build 'HonokaBridge.jar'
if (Test-Path $jar) { Remove-Item -Force $jar }
& jar --create --file $jar --manifest (Join-Path $root 'src\manifest.txt') -C $classes .
if ($LASTEXITCODE -ne 0) { throw 'jar: ошибка упаковки' }
Write-Host "Готово: $jar"

if (-not $NoTest) {
    $tsrc = Get-ChildItem (Join-Path $root 'src\test\java') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
    & javac --release 21 -encoding UTF-8 -cp $classes -d $testClasses $tsrc
    if ($LASTEXITCODE -ne 0) { throw 'javac: ошибка компиляции самотеста' }
    & java -cp "$classes;$testClasses" ink.hoka.bridge.TicketSelfTest
    if ($LASTEXITCODE -ne 0) { throw 'самотест не пройден' }
}
