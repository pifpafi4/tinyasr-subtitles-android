# Shared helpers for the TinyASR Subtitles build scripts.
# Works in Windows PowerShell 5.1 and PowerShell 7+.
# Dot-source from a script in this folder:  . (Join-Path $PSScriptRoot "lib.ps1")

$script:TinyAsrProjectRoot = Split-Path -Parent $PSScriptRoot
$script:TinyAsrDefaultBaseUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models"
$script:TinyAsrDefaultManifestUrl = "https://huggingface.co/TelegramMessenger/TinyASR/raw/main/checkpoints/manifest.json"

function Get-TinyAsrProjectRoot {
    return $script:TinyAsrProjectRoot
}

function Get-TinyAsrModelIds {
    param([Parameter(Mandatory = $true)][string]$Variant)
    $catalogPath = Join-Path $script:TinyAsrProjectRoot "scripts\models.json"
    if (-not (Test-Path $catalogPath)) { throw "Model catalog not found: $catalogPath" }
    $catalog = Get-Content -Raw -Encoding UTF8 $catalogPath | ConvertFrom-Json
    $prop = $catalog.variants.PSObject.Properties[$Variant]
    if (-not $prop) {
        $names = ($catalog.variants.PSObject.Properties | ForEach-Object { $_.Name }) -join ", "
        throw "Unknown model variant '$Variant'. Available: $names"
    }
    return @($prop.Value | ForEach-Object { [string]$_ })
}

function Test-TcpPort {
    param(
        [Parameter(Mandatory = $true)][string]$ComputerName,
        [Parameter(Mandatory = $true)][int]$Port,
        [int]$TimeoutMs = 400
    )
    $client = $null
    try {
        $client = New-Object System.Net.Sockets.TcpClient
        $iar = $client.BeginConnect($ComputerName, $Port, $null, $null)
        if (-not $iar.AsyncWaitHandle.WaitOne($TimeoutMs, $false)) { return $false }
        $client.EndConnect($iar)
        return $true
    } catch {
        return $false
    } finally {
        if ($client) { $client.Close() }
    }
}

# Returns a curl proxy URL ("" when a direct connection should be used).
# Order: explicit -Proxy, HTTPS_PROXY/ALL_PROXY/HTTP_PROXY env vars, then the
# Windows system proxy (HKCU Internet Settings) when its port is listening.
function Resolve-TinyAsrProxy {
    param([string]$Explicit = "")
    if ($Explicit) { return $Explicit }
    foreach ($name in @("HTTPS_PROXY", "https_proxy", "ALL_PROXY", "all_proxy", "HTTP_PROXY", "http_proxy")) {
        $value = [Environment]::GetEnvironmentVariable($name)
        if ($value) { return $value }
    }
    try {
        $ie = Get-ItemProperty "HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings" -ErrorAction SilentlyContinue
        if ($ie -and $ie.ProxyServer) {
            $server = [string]$ie.ProxyServer
            $pick = $null
            if ($server -match "=") {
                foreach ($part in $server.Split(";")) {
                    $kv = $part.Split("=", 2)
                    if ($kv.Length -eq 2) {
                        $scheme = $kv[0].Trim().ToLowerInvariant()
                        if ($scheme -eq "https") { $pick = $kv[1].Trim() }
                        elseif (-not $pick -and ($scheme -eq "http" -or $scheme -eq "socks")) { $pick = $kv[1].Trim() }
                    }
                }
            } else {
                $pick = $server.Trim()
            }
            if ($pick) {
                if ($pick -notmatch "^[a-zA-Z]+://") { $pick = "http://$pick" }
                $uri = $null
                if ([Uri]::TryCreate($pick, [UriKind]::Absolute, [ref]$uri) -and (Test-TcpPort -ComputerName $uri.Host -Port $uri.Port)) {
                    return $pick
                }
            }
        }
    } catch {
        # Ignore unreadable settings and use a direct connection.
    }
    return ""
}

function Invoke-TinyAsrCurl {
    param(
        [Parameter(Mandatory = $true)][string[]]$Arguments,
        [string]$Proxy = ""
    )
    if (-not (Get-Command "curl.exe" -ErrorAction SilentlyContinue)) {
        throw "curl.exe was not found. It ships with Windows 10 1803+ (or use curl from Git Bash)."
    }
    $all = @()
    if ($Proxy) { $all += @("-x", $Proxy) }
    $all += $Arguments
    & curl.exe @all
    return $LASTEXITCODE
}

function Expand-TinyAsrGzip {
    param(
        [Parameter(Mandatory = $true)][string]$Source,
        [Parameter(Mandatory = $true)][string]$Target
    )
    Add-Type -AssemblyName System.IO.Compression -ErrorAction SilentlyContinue
    $inputStream = [System.IO.File]::OpenRead($Source)
    try {
        $gzip = New-Object System.IO.Compression.GZipStream($inputStream, [System.IO.Compression.CompressionMode]::Decompress)
        try {
            $outputStream = [System.IO.File]::Create($Target)
            try {
                $gzip.CopyTo($outputStream, 1048576)
            } finally {
                $outputStream.Dispose()
            }
        } finally {
            $gzip.Dispose()
        }
    } finally {
        $inputStream.Dispose()
    }
}

# Downloads the upstream manifest and returns a hashtable: model id -> runtime_sha256.
# Returns an empty hashtable when the manifest cannot be fetched (checksum check is skipped).
function Get-TinyAsrModelHashes {
    param(
        [Parameter(Mandatory = $true)][string]$ModelsDir,
        [string]$Proxy = "",
        [string]$ManifestUrl = ""
    )
    if (-not $ManifestUrl) { $ManifestUrl = $script:TinyAsrDefaultManifestUrl }
    $cache = Join-Path $ModelsDir ".manifest.json"
    if (-not (Test-Path $cache)) {
        New-Item -ItemType Directory -Force -Path $ModelsDir | Out-Null
        $tmp = "$cache.part"
        $ec = Invoke-TinyAsrCurl -Arguments @("-fL", "--connect-timeout", "20", "--max-time", "90", "-A", "tinyasr-subtitles-build", "-sS", "-o", $tmp, $ManifestUrl) -Proxy $Proxy
        if ($ec -eq 0 -and (Test-Path $tmp)) {
            Move-Item -Force $tmp $cache
        } else {
            Remove-Item $tmp -Force -ErrorAction SilentlyContinue
        }
    }
    $hashes = @{}
    if (Test-Path $cache) {
        try {
            $entries = Get-Content -Raw -Encoding UTF8 $cache | ConvertFrom-Json
            foreach ($entry in $entries) {
                if ($entry.model -and $entry.runtime_sha256) {
                    $id = ([string]$entry.model) -replace "\.tzf\.gz$", ""
                    $hashes[$id] = ([string]$entry.runtime_sha256).ToLowerInvariant()
                }
            }
        } catch {
            Write-Host "Warning: could not parse model manifest, checksum verification disabled."
            $hashes = @{}
        }
    } else {
        Write-Host "Warning: could not download model manifest, checksum verification disabled."
    }
    return $hashes
}

function Save-TinyAsrModel {
    param(
        [Parameter(Mandatory = $true)][string]$Id,
        [Parameter(Mandatory = $true)][string]$ModelsDir,
        [string]$BaseUrl = "",
        [hashtable]$Hashes = @{},
        [string]$Proxy = ""
    )
    if (-not $BaseUrl) { $BaseUrl = $script:TinyAsrDefaultBaseUrl }
    $target = Join-Path $ModelsDir "$Id.tzf"
    if ((Test-Path $target) -and ((Get-Item $target).Length -gt 0)) {
        Write-Host "  [ok] $Id.tzf (cached)"
        return
    }
    $gz = Join-Path $ModelsDir "$Id.tzf.gz"
    $part = "$gz.part"
    if ((Test-Path $gz) -and $Hashes.ContainsKey($Id)) {
        $existingHash = (Get-FileHash -Algorithm SHA256 $gz).Hash.ToLowerInvariant()
        if ($existingHash -ne $Hashes[$Id]) { Remove-Item $gz -Force }
    }
    $url = "$($BaseUrl.TrimEnd("/"))/$Id.tzf.gz"
    if (-not (Test-Path $gz)) {
        Write-Host "  downloading $Id.tzf.gz ..."
        $attempt = 0
        while ($true) {
            $attempt++
            $curlArgs = @("-fL", "--connect-timeout", "30", "--speed-time", "60", "--speed-limit", "1024", "-A", "tinyasr-subtitles-build", "-sS")
            if (Test-Path $part) { $curlArgs += @("-C", "-") }
            $curlArgs += @("-o", $part, $url)
            $ec = Invoke-TinyAsrCurl -Arguments $curlArgs -Proxy $Proxy
            if ($ec -eq 0) { break }
            if ($attempt -ge 8) {
                throw "Download failed after $attempt attempts: $url (curl exit $ec)"
            }
            Write-Host "  attempt $attempt failed (curl exit $ec), retrying..."
            Start-Sleep -Seconds ([Math]::Min(10, 2 * $attempt))
            if ($ec -eq 33) { Remove-Item $part -Force -ErrorAction SilentlyContinue }
        }
        Move-Item -Force $part $gz
    }
    if ($Hashes.ContainsKey($Id)) {
        $hash = (Get-FileHash -Algorithm SHA256 $gz).Hash.ToLowerInvariant()
        if ($hash -ne $Hashes[$Id]) {
            Remove-Item $gz -Force -ErrorAction SilentlyContinue
            throw "Checksum mismatch for $Id.tzf.gz (expected $($Hashes[$Id]), got $hash)"
        }
    }
    Write-Host "  unpacking $Id.tzf ..."
    $tmp = "$target.tmp"
    Expand-TinyAsrGzip -Source $gz -Target $tmp
    Move-Item -Force $tmp $target
    Remove-Item $gz -Force -ErrorAction SilentlyContinue
    $mb = [Math]::Round((Get-Item $target).Length / 1MB, 1)
    Write-Host "  [ok] $Id.tzf ($mb MB)"
}

function Sync-TinyAsrModels {
    param(
        [Parameter(Mandatory = $true)][string]$Variant,
        [Parameter(Mandatory = $true)][string]$ModelsDir,
        [string]$BaseUrl = "",
        [string]$ManifestUrl = "",
        [string]$Proxy = ""
    )
    if (-not $BaseUrl) { $BaseUrl = $script:TinyAsrDefaultBaseUrl }
    $ids = @(Get-TinyAsrModelIds -Variant $Variant)
    New-Item -ItemType Directory -Force -Path $ModelsDir | Out-Null
    $missing = @()
    foreach ($id in $ids) {
        $file = Join-Path $ModelsDir "$id.tzf"
        if (-not ((Test-Path $file) -and ((Get-Item $file).Length -gt 0))) { $missing += $id }
    }
    if ($missing.Count -eq 0) {
        Write-Host "Models for '$Variant' are already in $ModelsDir ($($ids.Count) pack(s))."
        return
    }
    Write-Host "Fetching $($missing.Count) model pack(s) for '$Variant' into $ModelsDir"
    $hashes = @{}
    try {
        $hashes = Get-TinyAsrModelHashes -ModelsDir $ModelsDir -Proxy $Proxy -ManifestUrl $ManifestUrl
    } catch {
        Write-Host "Warning: $($_.Exception.Message)"
    }
    foreach ($id in $missing) {
        Save-TinyAsrModel -Id $id -ModelsDir $ModelsDir -BaseUrl $BaseUrl -Hashes $hashes -Proxy $Proxy
    }
}

function Resolve-TinyAsrJavaHome {
    param([string]$Explicit = "")
    $candidates = @()
    if ($Explicit) { $candidates += $Explicit }
    if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
    $javaCmd = Get-Command "java.exe" -ErrorAction SilentlyContinue
    if ($javaCmd) {
        $candidates += (Split-Path -Parent (Split-Path -Parent $javaCmd.Source))
    }
    $candidates += @(
        "C:\Program Files\Java\jdk-23",
        "C:\Program Files\Java\jdk-21",
        "C:\Program Files\Java\jdk-17",
        "C:\Program Files\Android\Android Studio\jbr",
        "C:\Program Files\Android\Android Studio1\jbr"
    )
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path (Join-Path $candidate "bin\java.exe"))) {
            return $candidate
        }
    }
    throw "JDK 17+ not found. Install a JDK or pass -JavaHome <path>."
}

function Resolve-TinyAsrAndroidSdk {
    $candidates = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA "Android\Sdk"))
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path (Join-Path $candidate "platforms"))) {
            return $candidate
        }
    }
    return ""
}
