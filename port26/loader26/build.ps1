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
    javac --release 25 -encoding UTF-8 -cp "dist/lib/*" -d dist/classes Agent.java Check.java
    if ($LASTEXITCODE) {throw "javac failed"}
    @("Premain-Class: honoka.loader26.Agent","Class-Path: lib/asm-9.8.jar lib/asm-tree-9.8.jar","") | Set-Content dist/manifest.txt -Encoding ascii
    jar cfm dist/loader26.jar dist/manifest.txt -C dist/classes .
    if ($LASTEXITCODE) {throw "jar failed"}
    java -cp "dist/loader26.jar;dist/lib/*" honoka.loader26.Check $Client
    if ($LASTEXITCODE) {throw "Check failed"}
    java "-Dhoka26.off=title" -cp "dist/loader26.jar;dist/lib/*" honoka.loader26.Check $Client
    if ($LASTEXITCODE) {throw "disabled check failed"}
} finally { Pop-Location }
