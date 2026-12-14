# Build Yance Simple Chat 1.21.1 against an installed NeoForge server and a named 1.21.1 client jar.
# Usage: .\build.ps1 [-NeoForgeHome ..\nf-262] [-Jdk ..\tools\jdk\jdk-21.0.12.1+1] [-ClientJar ..\refdata\client-mapped\client-named.jar]
param(
    [string]$NeoForgeHome = (Join-Path $PSScriptRoot '..\nf-262'),
    [string]$Jdk = (Join-Path $PSScriptRoot '..\tools\jdk\jdk-21.0.12.1+1'),
    [string]$ClientJar = (Join-Path $PSScriptRoot '..\refdata\client-mapped\client-named.jar')
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$nf = (Resolve-Path $NeoForgeHome).Path
$jdkPath = (Resolve-Path $Jdk).Path
$client = (Resolve-Path $ClientJar).Path
$javac = Join-Path $jdkPath 'bin\javac.exe'
$jar = Join-Path $jdkPath 'bin\jar.exe'
if (-not (Test-Path $javac)) { throw "javac not found: $javac" }
if (-not (Test-Path $client)) { throw "Named Minecraft client jar not found: $client" }

$mc = Get-ChildItem (Join-Path $nf 'libraries\net\minecraft\server') -Recurse -File -Filter '*-srg.jar' |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $mc) { throw 'Minecraft *-srg.jar not found under libraries\net\minecraft\server' }
$libs = Get-ChildItem (Join-Path $nf 'libraries') -Recurse -File -Filter '*.jar' |
        Where-Object { $_.FullName -ne $mc.FullName } | Select-Object -ExpandProperty FullName
$classpath = (@($client, $mc.FullName) + $libs) -join ';'

$build = Join-Path $root 'build'
$classes = Join-Path $build 'classes'
$libsOut = Join-Path $build 'libs'
if (Test-Path $build) { Remove-Item -LiteralPath $build -Recurse -Force }
New-Item -ItemType Directory -Path $classes, $libsOut -Force | Out-Null

$sources = Get-ChildItem (Join-Path $root 'src\main\java') -Recurse -File -Filter '*.java' |
           Select-Object -ExpandProperty FullName
$sourceList = Join-Path $build 'sources.txt'
Set-Content -LiteralPath $sourceList -Value $sources -Encoding ascii
$argsFile = Join-Path $build 'javac.args'
$argLines = @('-encoding', 'UTF-8', '--release', '21', '-proc:none', '-classpath', $classpath, '-d', $classes) + $sources
$argLines | Set-Content -LiteralPath $argsFile -Encoding ascii

$ErrorActionPreference = 'Continue'
& $javac -nowarn "@$argsFile"
$javacExit = $LASTEXITCODE
$ErrorActionPreference = 'Stop'
if ($javacExit -ne 0) { throw "javac failed with exit $javacExit" }

$resources = Join-Path $root 'src\main\resources'
if (-not (Test-Path (Join-Path $resources 'icon.png'))) { throw 'src\main\resources\icon.png is required for mods.toml' }
$manifest = Join-Path $build 'MANIFEST.MF'
@'
Manifest-Version: 1.0
Implementation-Title: Yance Simple Chat
Implementation-Version: 1.0.0
'@ | Set-Content -LiteralPath $manifest -Encoding ascii
$out = Join-Path $libsOut 'yancesimplechat-neoforge-1.21.1-1.0.0.jar'
& $jar --create --file $out --manifest $manifest -C $classes . -C $resources .
if ($LASTEXITCODE -ne 0) { throw "jar failed with exit $LASTEXITCODE" }

$dist = Join-Path $root 'dist'
New-Item -ItemType Directory -Path $dist -Force | Out-Null
Copy-Item -LiteralPath $out -Destination (Join-Path $dist 'YanceSimpleChat-1.0.0-neoforge-1.21.1.jar') -Force
Write-Output "BUILD OK -> $out"
Get-Item $out | Select-Object Length,LastWriteTime
