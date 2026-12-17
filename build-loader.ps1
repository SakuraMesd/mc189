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
# классы-наследники игры (loader/src-mc) — после загрузчика: видят mc189.loader.* (оружие: Guns, GunModel, gun.*)
$msrc = @(Get-ChildItem "$root\loader\src-mc" -Filter *.java | ForEach-Object FullName)
javac -nowarn -encoding UTF-8 --release 8 -cp "$mcjar;$guava;$out\classes;$lwjgl;$lib\gson-2.2.4.jar" -d "$out\classes" @msrc
if ($LASTEXITCODE) { throw 'javac src-mc' }
# текстуры, модели и список своих блоков — в тот же jar (игра берёт assets/minecraft/* с classpath)
Copy-Item -Recurse -Force "$root\loader\res\*" "$out\classes"
# метка выпуска загрузчика (docs/CLIENT-UPDATES.md): коммит (+ правки) и время сборки — сервер сверяет с client_build.txt
$rev = (git -C "$root" rev-parse --short=10 HEAD).Trim()
if (git -C "$root" status --porcelain -- loader) { $rev = "$rev+" }
$tag = "$rev-" + [DateTime]::UtcNow.ToString('yyyyMMddHHmm')
# проверочная сборка новее выпуска: метка выпуска (client_build.txt сервера) — чтобы сервер не звал «перезапустить лаунчер»
if ($env:MC189_LAUNCHER_TEST -and $env:MC189_BUILD_TAG) { $tag = $env:MC189_BUILD_TAG }
[IO.File]::WriteAllText("$out\classes\mc189_build.txt", $tag)
# «одно окно» и режимы на 26.3 (docs/DUAL.md): окно на SDL, 26.3 через Fabric с нашим модом — три jar внутри загрузчика,
# лаунчер достаёт их при установке (обновляются вместе с загрузчиком). Библиотеки ниже — только для сборки, в git не кладутся.
New-Item -ItemType Directory -Force "$out\dual2", "$out\dual3", "$out\dualmod", "$out\classes\mc189\dual", "$root\dual\lib" | Out-Null
$dl = "$root\dual\lib"
$get = @{
    'lwjgl-3.4.3.jar' = 'https://libraries.minecraft.net/org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3.jar'
    'lwjgl-sdl-3.4.3.jar' = 'https://libraries.minecraft.net/org/lwjgl/lwjgl-sdl/3.4.3/lwjgl-sdl-3.4.3.jar'
    'lwjgl-opengl-3.4.3.jar' = 'https://libraries.minecraft.net/org/lwjgl/lwjgl-opengl/3.4.3/lwjgl-opengl-3.4.3.jar'
    'fabric-loader-0.20.1.jar' = 'https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar'
    'fabric-api-0.168.0.jar' = 'https://cdn.modrinth.com/data/P7dR8mSH/versions/MkVuWdxf/fabric-api-0.168.0%2B26.3.jar'
    'netty-buffer-4.2.16.jar' = 'https://libraries.minecraft.net/io/netty/netty-buffer/4.2.16.Final/netty-buffer-4.2.16.Final.jar'
    'netty-common-4.2.16.jar' = 'https://libraries.minecraft.net/io/netty/netty-common/4.2.16.Final/netty-common-4.2.16.Final.jar'
    'minecraft-26.3.jar' = 'https://piston-data.mojang.com/v1/objects/e877b6a07acd633fb3bb475002175cec036e7b87/client.jar'
    'sponge-mixin-0.17.5+mixin.0.8.7.jar' = 'https://maven.fabricmc.net/net/fabricmc/sponge-mixin/0.17.5+mixin.0.8.7/sponge-mixin-0.17.5+mixin.0.8.7.jar'
}
foreach ($k in $get.Keys) { if (-not (Test-Path "$dl\$k")) { Invoke-WebRequest $get[$k] -OutFile "$dl\$k" } }
$s2 = @(Get-ChildItem -Recurse "$root\dual\api", "$root\dual\lw2" -Filter *.java | ForEach-Object FullName)
javac -nowarn -encoding UTF-8 --release 8 -cp $lwjgl -d "$out\dual2" @s2
if ($LASTEXITCODE) { throw 'javac dual lw2' }
Copy-Item -Recurse -Force "$root\dual\res\*" "$out\dual2"
Copy-Item -Force "$root\launcher-jar\res\fonts\Monocraft*" "$out\dual2\mc189\dual" # шрифт заставки и его лицензия
$l3 = "$dl\lwjgl-3.4.3.jar;$dl\lwjgl-sdl-3.4.3.jar;$dl\lwjgl-opengl-3.4.3.jar"
$s3 = @(Get-ChildItem -Recurse "$root\dual\lw3" -Filter *.java | ForEach-Object FullName)
javac -nowarn -encoding UTF-8 --release 21 -cp "$l3;$out\dual2" -d "$out\dual3" @s3
if ($LASTEXITCODE) { throw 'javac dual lw3' }
# Fabric API — набор jar внутри jar: для javac достать вложенные (модули режима на 26.3, docs/MODULES26.md)
if (-not (Test-Path "$dl\fapi\META-INF\jars")) { New-Item -ItemType Directory -Force "$dl\fapi" | Out-Null; Push-Location "$dl\fapi"; jar xf ..\fabric-api-0.168.0.jar META-INF/jars; Pop-Location }
$fa = "$dl\fapi\META-INF\jars\*;$dl\fabric-loader-0.20.1.jar;$dl\netty-buffer-4.2.16.jar;$dl\netty-common-4.2.16.jar;$lib\gson-2.2.4.jar"
$sm = @(Get-ChildItem -Recurse "$root\dual\mod\src" -Filter *.java | ForEach-Object FullName)
javac -nowarn -encoding UTF-8 --release 25 -proc:none -cp "$dl\minecraft-26.3.jar;$dl\sponge-mixin-0.17.5+mixin.0.8.7.jar;$l3;$out\dual3;$fa" -d "$out\dualmod" @sm
if ($LASTEXITCODE) { throw 'javac dual mod' }
Copy-Item -Recurse -Force "$root\dual\mod\res\*" "$out\dualmod"
Copy-Item -Force "$root\dual\mods.json" "$out\classes\mc189\dual\mods.json" # моды Fabric (tools/dual_mods.py или dual_pack.py)
if (Test-Path "$root\dual\config.zip") { Copy-Item -Force "$root\dual\config.zip" "$out\classes\mc189\dual\config.zip" } # их настройки
jar --create --file "$out\classes\mc189\dual\lw2.jar" -C "$out\dual2" .
jar --create --file "$out\classes\mc189\dual\lw3.jar" -C "$out\dual3" .
jar --create --file "$out\classes\mc189\dual\honoka-dual.jar" -C "$out\dualmod" .
if ($LASTEXITCODE) { throw 'jar dual' }
# Premain-Class: лаунчер запускает игру с -javaagent — модули правят методы на ходу (docs/CLIENT-MODULES.md)
jar --create --file "$root\launcher\assets\mc189-loader.jar" --manifest "$root\loader\manifest.txt" -C "$out\classes" .
if ($LASTEXITCODE) { throw 'jar loader' }

# пример мода (его можно собирать под любую Java, тут под 8 для совместимости)
$esrc = @(Get-ChildItem -Recurse "$root\mods\example\src" -Filter *.java | ForEach-Object FullName)
javac -nowarn -encoding UTF-8 --release 8 -cp "$root\launcher\assets\mc189-loader.jar;$lwjgl" -d "$out\example" @esrc
if ($LASTEXITCODE) { throw 'javac example' }
Copy-Item "$root\mods\example\mod.json" "$out\example\mod.json"
jar --create --file "$root\mods\example\example-mod.jar" -C "$out\example" .
Write-Host 'loader: launcher\assets\mc189-loader.jar, пример: mods\example\example-mod.jar'
