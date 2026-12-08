param(
    [Parameter(Mandatory)][string]$Sdk,
    [Parameter(Mandatory)][string]$Jdk,
    [string]$Out = (Join-Path $PSScriptRoot 'build'),
    [string]$Keystore
)
$ErrorActionPreference = 'Stop'
$Out = [IO.Path]::GetFullPath($Out)
$tools = Join-Path $Sdk 'build-tools\35.0.0'
$platform = Join-Path $Sdk 'platforms\android-35\android.jar'
$zxing = Join-Path $PSScriptRoot 'lib\zxing-core-3.5.4.jar'
if (-not (Test-Path -LiteralPath $zxing)) { throw "Dépendance manquante : $zxing" }
$env:JAVA_HOME = $Jdk
$classes = Join-Path $Out 'classes'
$dex = Join-Path $Out 'dex'
New-Item -ItemType Directory -Force $Out,$classes,$dex | Out-Null
if (-not $Keystore) { $Keystore = Join-Path $Out 'debug.jks' }
function Invoke-BuildTool([string]$Path, [string[]]$Arguments) {
    & $Path @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Échec de $Path ($LASTEXITCODE)." }
}
if (-not (Test-Path -LiteralPath $Keystore)) {
    Invoke-BuildTool (Join-Path $Jdk 'bin\keytool.exe') @(
        '-genkeypair','-keystore',$Keystore,'-alias','androiddebugkey','-storepass','android',
        '-keypass','android','-keyalg','RSA','-keysize','2048','-validity','10000',
        '-dname','CN=FTX-1 Roam Development'
    )
}
$resources = Join-Path $Out 'resources.zip'
$unsigned = Join-Path $Out 'unsigned.apk'
$aligned = Join-Path $Out 'aligned.apk'
$apk = Join-Path $Out 'FTX1-Roam-Android.apk'
$sources = @(Get-ChildItem (Join-Path $PSScriptRoot 'src') -Filter '*.java' -Recurse |
    ForEach-Object FullName)
Invoke-BuildTool (Join-Path $Jdk 'bin\javac.exe') (@(
    '--release','8','-encoding','UTF-8','-cp',"$platform;$zxing",'-d',$classes
) + $sources)
$compiled = @(Get-ChildItem $classes -Filter '*.class' -Recurse | ForEach-Object FullName)
Invoke-BuildTool (Join-Path $tools 'd8.bat') (@(
    '--min-api','26','--lib',$platform,'--output',$dex,$zxing
) + $compiled)
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'lib\ZXing-LICENSE.txt') -Destination $dex -Force
Invoke-BuildTool (Join-Path $tools 'aapt2.exe') @(
    'compile','--dir',(Join-Path $PSScriptRoot 'res'),'-o',$resources
)
Invoke-BuildTool (Join-Path $tools 'aapt2.exe') @(
    'link','--manifest',(Join-Path $PSScriptRoot 'AndroidManifest.xml'),
    '-I',$platform,'-o',$unsigned,$resources
)
Push-Location $dex
try {
    Invoke-BuildTool (Join-Path $tools 'aapt.exe') @('add',$unsigned,'classes.dex')
    Invoke-BuildTool (Join-Path $tools 'aapt.exe') @('add',$unsigned,'ZXing-LICENSE.txt')
} finally {
    Pop-Location
}
Invoke-BuildTool (Join-Path $tools 'zipalign.exe') @('-f','4',$unsigned,$aligned)
Invoke-BuildTool (Join-Path $tools 'apksigner.bat') @(
    'sign','--ks',$Keystore,'--ks-pass','pass:android','--out',$apk,$aligned
)
Invoke-BuildTool (Join-Path $tools 'apksigner.bat') @('verify','--verbose',$apk)
