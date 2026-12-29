# Downloads tinyasr model packs for a build variant into <project>\models.
#
# Usage:
#   .\scripts\get-models.ps1 -Variant ru
#   .\scripts\get-models.ps1 -Variant multi
#   .\scripts\get-models.ps1 -Variant all
#
# Options:
#   -ModelsDir <dir>     Cache folder (default: <project>\models)
#   -Proxy <url>         HTTP proxy for curl (default: env proxy / Windows system proxy)
#   -BaseUrl <url>       Model download base URL (default: Hugging Face)
#   -ManifestUrl <url>   Manifest with runtime_sha256 checksums
param(
    [ValidateSet("ru", "multi", "all")][string]$Variant = "ru",
    [string]$ModelsDir = "",
    [string]$Proxy = "",
    [string]$BaseUrl = "",
    [string]$ManifestUrl = ""
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "lib.ps1")

try {
    $root = Get-TinyAsrProjectRoot
    if (-not $ModelsDir) { $ModelsDir = Join-Path $root "models" }
    $proxyUrl = Resolve-TinyAsrProxy -Explicit $Proxy
    Sync-TinyAsrModels -Variant $Variant -ModelsDir $ModelsDir -BaseUrl $BaseUrl -ManifestUrl $ManifestUrl -Proxy $proxyUrl
    Write-Host "Done."
} catch {
    Write-Host "ERROR: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
