param([string]$Client="D:/HOKARIA-Project/port26-ext/mc/client-26.4.1.jar")
$ErrorActionPreference="Stop"
Push-Location $PSScriptRoot
try {
    New-Item -ItemType Directory -Force dist/lib,dist/classes | Out-Null
    foreach($a in "asm","asm-tree","asm-util","asm-analysis") {
        $file="$a-9.8.jar"
        if (!(Test-Path "dist/lib/$file")) {
            Invoke-WebRequest "https://repo.maven.apache.org/maven2/org/ow2/asm/$a/9.8/$file" -OutFile "dist/lib/$file" -UseBasicParsing
        }
    }
    python resources.py
    if ($LASTEXITCODE) {throw "resource generation failed"}
    $libs=(Get-ChildItem (Join-Path (Split-Path $Client) "gen/libraries") -Filter *.jar -Recurse).FullName -join ";"
    # окна администрирования 1.8.9 (kit — рисование, mods — окна регионов, ролей, стоек, НПС, голограмм)
    $editors=(Get-ChildItem -Recurse kit,mods -Filter *.java).FullName
    javac --release 25 -encoding UTF-8 -cp "dist/lib/*;$Client;$libs" -d dist/classes $editors Agent.java PerfFlags.java Bench.java BenchCheck.java PatchesBench.java Overlay.java Quality.java Edge.java Check.java Own.java ModelCheck.java BootstrapCheck.java ClientBootCheck.java Auth.java AuthCheck.java Panels.java PanelData.java PanelCheck.java HoloTextCheck.java Skins.java SkinCheck.java Channels.java Admin.java RegionMap.java RegionCheck.java ModuleScreen.java ChannelCheck.java CanvasImages.java Nbt.java Schem.java Clip.java EditWire.java Editor.java EditView.java EditorScreen.java EditorCheck.java Log.java Expr.java HudCanvas.java Gfx.java Mono.java Ui.java Win.java CanvasView.java ModesView.java UiModel.java ListView.java Toasts.java Look.java Rig.java NpcModels.java NpcTurner.java NpcBox.java Fonts.java Splash.java PatchesLook.java LookCheck.java PatchesNet.java Transfer.java Fade.java Join.java ChamWorld.java Arena.java Move.java Scale.java Pose.java PatchesCham.java ChamCheck.java ChamUi.java PatchesChamUi.java PatchesBlocks.java Placing.java Paint.java PaintCam.java PoseWheel.java ChamUiCheck.java Hot.java ClientMods.java PatchesMods.java ModsCheck.java Items.java LiveItems.java ItemRigs.java PatchesItems.java ItemsCheck.java Stands.java PatchesStands.java StandsCheck.java InputCheck.java Studio.java StudioCheck.java
    if ($LASTEXITCODE) {throw "javac failed"}
    # «Хамелеон»: затенение игрока как блоков (Arena.include) — в jar как /cham/*
    Copy-Item -Recurse -Force res26/cham dist/resources/
    @("Premain-Class: honoka.loader26.Agent","Can-Retransform-Classes: true","Class-Path: lib/asm-9.8.jar lib/asm-tree-9.8.jar","") | Set-Content dist/manifest.txt -Encoding ascii
    jar cfm dist/loader26-new.jar dist/manifest.txt -C dist/classes . -C dist/resources .
    if ($LASTEXITCODE) {throw "jar failed"}
    java -cp "dist/loader26-new.jar;dist/lib/*" honoka.loader26.Check $Client
    if ($LASTEXITCODE) {throw "Check failed"}
    java "-Dhoka26.off=title,benchMesh,benchGpu" -cp "dist/loader26-new.jar;dist/lib/*" honoka.loader26.Check $Client
    if ($LASTEXITCODE) {throw "disabled check failed"}
    java "-Djava.awt.headless=true" "-Dhoka26.log=dist/check-panels.log" -cp "dist/loader26-new.jar;$libs" honoka.loader26.PanelCheck
    if ($LASTEXITCODE) {throw "panel checks failed"}
    # голограммы как 1.8.9 (теги, TTF, видео, слои холста, докачка) — рисунок без окна, снимки в port26-ext/holo-shots
    java "-Djava.awt.headless=true" "-Dhoka26.log=dist/check-holo.log" -cp "dist/loader26-new.jar;$Client;$libs" honoka.loader26.HoloTextCheck "D:/HOKARIA-Project/port26-ext/holo-shots" "../launcher26/assets/ui/fonts/Monocraft.ttf"
    if ($LASTEXITCODE) {throw "holo checks failed"}
    # плащ (W2-cape): тело для сервера со скином и плащом и без, разбор ответа сервера обеих версий, PlayerSkin
    java "-Djava.awt.headless=true" "-Dhoka26.log=dist/check-skins.log" -cp "dist/loader26-new.jar;$Client;$libs" honoka.loader26.SkinCheck
    if ($LASTEXITCODE) {throw "skin checks failed"}
    # границы регионов (W2-regions): сетка и куски стен для образца регионов сервера, снимок кадра — dist/regions-shot.png
    java "-Djava.awt.headless=true" -cp "dist/loader26-new.jar;$Client;$libs" honoka.loader26.RegionCheck "D:/HOKARIA-Project/port26-ext/sao-test/module/regions/regions.json" dist/regions-shot.png
    if ($LASTEXITCODE) {throw "region checks failed"}
    # вид как 1.8.9 (W2-look): шрифт Monocraft против mc189_font.txt и FontSet игры, хотбар, кадр экрана загрузки — dist/splash-shot.png
    java "-Djava.awt.headless=true" "-Dhoka26.log=dist/check-look.log" -cp "dist/loader26-new.jar;$Client;$libs" honoka.loader26.LookCheck "../../loader/res" dist/splash-shot.png
    if ($LASTEXITCODE) {throw "look checks failed"}
    # «Хамелеон» (W2-cham-world): правки PatchesCham, таблицы поз против 1.8.9, движение на модели, затенение, рост
    java "-Djava.awt.headless=true" "-Dhoka26.log=dist/check-cham.log" -cp "dist/loader26-new.jar;dist/lib/*;$Client;$libs" honoka.loader26.ChamCheck $Client "../../loader/src/mc189/loader/Pose.java"
    if ($LASTEXITCODE) {throw "cham checks failed"}
    # окна «Хамелеона» (W2-cham-ui): правки PatchesChamUi, пачки PaintC, инструменты, модель и луч, тосты, раунд; снимки — dist/cham-ui
    java "-Djava.awt.headless=true" "-Dhoka26.log=dist/check-cham-ui.log" -cp "dist/loader26-new.jar;dist/lib/*;$Client;$libs" honoka.loader26.ChamUiCheck $Client dist/cham-ui
    if ($LASTEXITCODE) {throw "cham-ui checks failed"}
    # ввод окон (баг «из меню режимов нельзя выйти»): 26.4.1 — SDL3, Esc и кнопки «закрыть» холста (меню режимов студии), ModesView, ListView, Paint
    java "-Djava.awt.headless=true" "-Dhoka26.log=dist/check-input.log" -cp "dist/loader26-new.jar;dist/lib/*;$Client;$libs" honoka.loader26.InputCheck "D:/HOKARIA-Project/port26-ext/sao-test/module/canvas/menus/modes.json"
    if ($LASTEXITCODE) {throw "input checks failed"}
    # студия GPT (W3-studio): вход op 3, studio.json, только 127.0.0.1 и верный ключ, черновики меню и HUD, картинки, запросы частями, снимок op 7, буфер op 10
    java "-Djava.awt.headless=true" "-Dhoka26.log=dist/check-studio.log" -cp "dist/loader26-new.jar;dist/lib/*;$Client;$libs" honoka.loader26.StudioCheck
    if ($LASTEXITCODE) {throw "studio checks failed"}
    # модели НПС лобби SAO против 1.8.9 (оснастки: MC26_RIG_OUT=<папка> cargo test -p server26 lobby_models_convert), снимки — dist/npc-shots
    java "-Djava.awt.headless=true" "-Dhoka26.log=dist/check-npc.log" -cp "dist/loader26-new.jar;$Client;$libs" honoka.loader26.ModelCheck npcs "D:/HOKARIA-Project/port26-ext/rig-out" npc-expected-189.txt dist/npc-shots
    if ($LASTEXITCODE) {throw "npc model checks failed"}
    # модули клиента 26 (W2-mods): modules26c/<id> на ModKit → dist/mods26c/<id>.jar (с client.json), без подписи — её ставит tools/module26c.py
    New-Item -ItemType Directory -Force dist/mods26c | Out-Null
    foreach($m in "check","hello","menu") {
        $out="dist/mods26c/$m"
        if (Test-Path $out) { Remove-Item -Recurse -Force $out }
        New-Item -ItemType Directory -Force $out | Out-Null
        $src=(Get-ChildItem -Recurse "../modules26c/$m/client" -Filter *.java).FullName
        javac --release 25 -encoding UTF-8 -proc:none -cp "dist/classes;$Client;$libs" -d $out $src
        if ($LASTEXITCODE) {throw "module ${m}: javac failed"}
        $meta=Get-Content "../modules26c/$m/module.json" -Raw -Encoding UTF8 | ConvertFrom-Json
        '{"id":"'+$meta.id+'","version":"'+$meta.version+'","main":"'+$meta.client+'"}' | Set-Content "$out/client.json" -Encoding ascii -NoNewline
        jar cf "dist/mods26c/$m.jar" -C $out .
        if ($LASTEXITCODE) {throw "module ${m}: jar failed"}
    }
    Push-Location dist
    try {
        # модули с сервера и правки на ходу (W2-mods): временный ключ проверки, check/hello/menu, Hot на Minecraft без окна, отказ неверной подписи
        java "-javaagent:loader26-new.jar" "-Djava.awt.headless=true" "-Dhoka26.log=check-mods.log" -cp "loader26-new.jar;$Client;$libs" honoka.loader26.ModsCheck mods26c/check.jar mods26c/hello.jar mods26c/menu.jar
        if ($LASTEXITCODE) {throw "mods checks failed"}
        # свои предметы (W3-items-hands): пакет сервера (MC26_ITEMS_OUT=… cargo test -p server26 real_bundle), кэш, модели, на ходу, анимация (rig НПС), правки; значки — items-shots
        java "-javaagent:loader26-new.jar" "-Djava.awt.headless=true" "-Dhoka26.log=check-items.log" -cp "loader26-new.jar;$Client;$libs" honoka.loader26.ItemsCheck "D:/HOKARIA-Project/port26-ext/items-out/bundle.z" "D:/HOKARIA-Project/port26-ext/rig-out/lika.rig.json" items-shots
        if ($LASTEXITCODE) {throw "items checks failed"}
        # стойки (W3-stands-fit): fit как HokaStand 1.8.9 — разбор, точка хвата, place, настоящие слои руки и головы под правками; снимок — stands-shot.png
        java "-javaagent:loader26-new.jar" "-Djava.awt.headless=true" "-Dhoka26.log=check-stands.log" -cp "loader26-new.jar;$Client;$libs" honoka.loader26.StandsCheck stands-shot.png
        if ($LASTEXITCODE) {throw "stands checks failed"}
        java "-javaagent:loader26-new.jar" "-Dhoka26.log=check-loader.log" -cp "loader26-new.jar;$Client;$libs" honoka.loader26.BootstrapCheck "../../tools/blocks26/own_shapes26.json" --generate
        if ($LASTEXITCODE) {throw "bootstrap failed"}
        # полный старт без окна (как Cadance26 --prepare-only --verify): нужны lwjgl/stb игры — их нет в gen/libraries,
        # берём библиотеки установленного Cadance26 (только чтение); нет установки — пропуск
        $gameLibs="$env:LOCALAPPDATA\Cadance26\system\libraries"
        if (!(Test-Path $gameLibs)) { $gameLibs="$env:LOCALAPPDATA\Cadance26\libraries" } # прежняя раскладка без system\
        if (Test-Path $gameLibs) {
            $boot=(Get-ChildItem $gameLibs -Filter *.jar -Recurse | Where-Object { $_.Name -notmatch 'natives' }).FullName -join ";"
            java "-javaagent:loader26-new.jar" "-Djava.awt.headless=true" "-Dhoka26.log=check-boot.log" -cp "loader26-new.jar;$Client;$boot" honoka.loader26.ClientBootCheck
            if ($LASTEXITCODE) {throw "client boot check failed"}
        } else { Write-Host "ClientBootCheck пропущен: нет $gameLibs" }
        # agent log (honoka-loader.log): start line and patches applied at startup, written by the agent itself
        foreach($line in "loader26 ","ownblocks ","creativeTab ","modelBounds ","resources ","lookFont ","splash ","chamMove ","perfFrame ","perfDraws ","perfSections ","perfOverlay ","edgeFog ","modsTick ") {
            if (!(Select-String -Path check-loader.log -Pattern $line -SimpleMatch -Quiet -Encoding UTF8)) {throw "honoka-loader.log: missing $line"}
        }
        Write-Host "Log: honoka-loader.log OK (start, ownblocks, creativeTab, modelBounds, resources, lookFont, splash, chamMove, perf*, edgeFog, modsTick)"
    } finally { Pop-Location }
} finally { Pop-Location }
