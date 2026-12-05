# Сборка загрузчика модов (loader/) и примера мода (mods/example). Нужен JDK 17+ в PATH (javac, jar).
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$lib = "$root\loader\lib"
$out = "$root\loader\build"
Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$out\classes", "$out\example" | Out-Null

$lwjgl = "$lib\lwjgl-2.9.4-nightly-20150209.jar"
if (-not (Test-Path $lwjgl)) {
    Invoke-WebRequest 'https://libraries.minecraft.net/org/lwjgl/lwjgl/lwjgl/2.9.4-nightly-20150209/lwjgl-2.9.4-nightly-20150209.jar' -OutFile $lwjgl
}
# игра 1.8.9 и guava — только для сборки своих блоков (loader/src-mc, подклассы классов игры); в git не кладутся
$mcjar = "$lib\minecraft-1.8.9.jar"
if (-not (Test-Path $mcjar)) {
    Invoke-WebRequest 'https://launcher.mojang.com/v1/objects/3870888a6c3d349d3771a3e9d16c9bf5e076b908/client.jar' -OutFile $mcjar
}
$guava = "$lib\guava-17.0.jar"
if (-not (Test-Path $guava)) {
    Invoke-WebRequest 'https://libraries.minecraft.net/com/google/guava/guava/17.0/guava-17.0.jar' -OutFile $guava
}
$cp = @("$lib\asm-9.8.jar", "$lib\asm-tree-9.8.jar", "$lib\gson-2.2.4.jar", "$lib\log4j-api-2.0-beta9.jar", $lwjgl) -join ';'
$src = @(Get-ChildItem -Recurse "$root\loader\src" -Filter *.java | ForEach-Object FullName)
# --release 8: загрузчик работает и на Java 8, и на 25
javac -nowarn -encoding UTF-8 --release 8 -cp $cp -d "$out\classes" @src
if ($LASTEXITCODE) { throw 'javac loader' }
# классы на именах игры (без пакета, loader/src-mc) — после загрузчика: свой рендерер Mc189Render видит mc189.render
$msrc = @(Get-ChildItem "$root\loader\src-mc" -Filter *.java | ForEach-Object FullName)
javac -nowarn -encoding UTF-8 --release 8 -cp "$mcjar;$guava;$out\classes;$lwjgl" -d "$out\classes" @msrc
if ($LASTEXITCODE) { throw 'javac src-mc' }
# модуль mc189-render (LGPL-3.0): тексты лицензий, NOTICE и исходники - в jar рядом с классами
Copy-Item "$root\loader\src\mc189\render\*.txt", "$root\loader\src\mc189\render\NOTICE.md", "$root\loader\src\mc189\render\*.java" "$out\classes\mc189\render\"
# текстуры, модели и список своих блоков — в тот же jar (игра берёт assets/minecraft/* с classpath)
Copy-Item -Recurse -Force "$root\loader\res\*" "$out\classes"
jar --create --file "$root\launcher\assets\mc189-loader.jar" -C "$out\classes" .
if ($LASTEXITCODE) { throw 'jar loader' }

# пример мода (его можно собирать под любую Java, тут под 8 для совместимости)
$esrc = @(Get-ChildItem -Recurse "$root\mods\example\src" -Filter *.java | ForEach-Object FullName)
javac -nowarn -encoding UTF-8 --release 8 -cp "$root\launcher\assets\mc189-loader.jar;$lwjgl" -d "$out\example" @esrc
if ($LASTEXITCODE) { throw 'javac example' }
Copy-Item "$root\mods\example\mod.json" "$out\example\mod.json"
jar --create --file "$root\mods\example\example-mod.jar" -C "$out\example" .
Write-Host 'loader: launcher\assets\mc189-loader.jar, пример: mods\example\example-mod.jar'
