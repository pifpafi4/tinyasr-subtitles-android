# Shared APK build driver (use build-ru.ps1 / build-multi.ps1 / build-all.ps1).
#
# Usage:
#   .\scripts\build-apk.ps1 -Variant ru
#   .\scripts\build-apk.ps1 -Variant multi
#   .\scripts\build-apk.ps1 -Variant all
#
# The finished APK is copied to <project>\output\tinyasr-subtitles-<version>-<variant>.apk.
#
# Options:
#   -OutputDir <dir>    Where to copy the APK (default: <project>\output)
#   -JavaHome <dir>     JDK 17+ (default: JAVA_HOME / auto-detect)
#   -ModelsDir <dir>    Model cache folder (default: <project>\models)
#   -Proxy <url>        HTTP proxy for curl (default: env proxy / Windows system proxy)
#   -BaseUrl <url>      Model download base URL (default: Hugging Face)
#   -ManifestUrl <url>  Manifest with runtime_sha256 checksums
#   -SkipModels         Do not download missing models (fail later if absent)
param(
    [ValidateSet("ru", "multi", "all")][string]$Variant = "ru",
    [string]$OutputDir = "",
    [string]$JavaHome = "",
    [string]$ModelsDir = "",
    [string]$Proxy = "",
    [string]$BaseUrl = "",
    [string]$ManifestUrl = "",
    [switch]$SkipModels
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "lib.ps1")

try {
    $root = Get-TinyAsrProjectRoot
    if (-not $OutputDir) { $OutputDir = Join-Path $root "output" }
    if (-not $ModelsDir) { $ModelsDir = Join-Path $root "models" }

    $java = Resolve-TinyAsrJavaHome -Explicit $JavaHome
    $env:JAVA_HOME = $java
    Write-Host "JAVA_HOME = $java"

    $sdk = Resolve-TinyAsrAndroidSdk
    if ($sdk) {
        if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = $sdk }
        if (-not $env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT = $sdk }
    }

    foreach ($abi in @("arm64-v8a", "x86_64")) {
        $so = Join-Path $root "app\src\main\jniLibs\$abi\libtinyasr_android.so"
        if (-not (Test-Path $so)) {
            throw "Native library not found: $so`nBuild it first with .\scripts\build-native.ps1 (requires Rust and Android NDK)."
        }
    }

    if (-not $SkipModels) {
        $proxyUrl = Resolve-TinyAsrProxy -Explicit $Proxy
        Sync-TinyAsrModels -Variant $Variant -ModelsDir $ModelsDir -BaseUrl $BaseUrl -ManifestUrl $ManifestUrl -Proxy $proxyUrl
    }

    Push-Location $root
    try {
        Write-Host "Building '$Variant' edition..."
        & (Join-Path $root "gradlew.bat") "assembleRelease" "-PmodelSet=$Variant" "--console=plain"
        if ($LASTEXITCODE -ne 0) { throw "Gradle build failed (exit $LASTEXITCODE)." }
    } finally {
        Pop-Location
    }

    $apk = Join-Path $root "app\build\outputs\apk\release\app-release.apk"
    if (-not (Test-Path $apk)) { throw "Gradle finished but APK was not found: $apk" }

    $version = "0.0.0"
    $gradleText = Get-Content -Raw -Encoding UTF8 (Join-Path $root "app\build.gradle.kts")
    if ($gradleText -match 'versionName\s*=\s*"([^"]+)"') { $version = $Matches[1] }

    New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
    $dest = Join-Path $OutputDir "tinyasr-subtitles-$version-$Variant.apk"
    Copy-Item -Force $apk $dest
    $mb = [Math]::Round((Get-Item $dest).Length / 1MB, 1)
    Write-Host ""
    Write-Host "APK ready: $dest ($mb MB)"
} catch {
    Write-Host "ERROR: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
