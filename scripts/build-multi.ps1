# Builds the multi-model edition: 9 tinyasr packs bundled, model picker in the app.
# Output: <project>\output\tinyasr-subtitles-<version>-multi.apk
#
# Options are forwarded to build-apk.ps1 (-OutputDir, -JavaHome, -Proxy, -ModelsDir).
param(
    [string]$OutputDir = "",
    [string]$JavaHome = "",
    [string]$Proxy = "",
    [string]$ModelsDir = ""
)
& (Join-Path $PSScriptRoot "build-apk.ps1") -Variant multi -OutputDir $OutputDir -JavaHome $JavaHome -Proxy $Proxy -ModelsDir $ModelsDir
exit $LASTEXITCODE
