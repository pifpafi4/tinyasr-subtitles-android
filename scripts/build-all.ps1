# Builds the full edition: all 38 tinyasr packs bundled (~1.3 GB APK), model picker in the app.
# Output: <project>\output\tinyasr-subtitles-<version>-all.apk
#
# Options are forwarded to build-apk.ps1 (-OutputDir, -JavaHome, -Proxy, -ModelsDir).
param(
    [string]$OutputDir = "",
    [string]$JavaHome = "",
    [string]$Proxy = "",
    [string]$ModelsDir = ""
)
& (Join-Path $PSScriptRoot "build-apk.ps1") -Variant all -OutputDir $OutputDir -JavaHome $JavaHome -Proxy $Proxy -ModelsDir $ModelsDir
exit $LASTEXITCODE
