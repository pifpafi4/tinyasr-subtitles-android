# Builds the Russian edition: one model (en-ru-uk: Russian, English, Ukrainian).
# Output: <project>\output\tinyasr-subtitles-<version>-ru.apk
#
# Options are forwarded to build-apk.ps1 (-OutputDir, -JavaHome, -Proxy, -ModelsDir).
param(
    [string]$OutputDir = "",
    [string]$JavaHome = "",
    [string]$Proxy = "",
    [string]$ModelsDir = ""
)
& (Join-Path $PSScriptRoot "build-apk.ps1") -Variant ru -OutputDir $OutputDir -JavaHome $JavaHome -Proxy $Proxy -ModelsDir $ModelsDir
exit $LASTEXITCODE
