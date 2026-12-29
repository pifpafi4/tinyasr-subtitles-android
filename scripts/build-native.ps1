# Builds tinyasr for Android (arm64-v8a + x86_64) and links the JNI shim.
#
# Prerequisites:
#   - Rust with targets: rustup target add aarch64-linux-android x86_64-linux-android
#   - Android NDK 27.2.12479018 (set -NdkDir to override)
#   - JDK 17+ (for jni.h; set -JavaHome to override)
#
# Output:
#   app/src/main/jniLibs/<abi>/libtinyasr_android.so
param(
    [string]$NdkDir = "$env:LOCALAPPDATA\Android\Sdk\ndk\27.2.12479018",
    [string]$JavaHome = "",
    [string[]]$Abis = @("arm64-v8a", "x86_64")
)

$ErrorActionPreference = "Stop"
# Native tools write warnings to stderr; Windows PowerShell 5.1 would treat
# those as terminating errors when ErrorActionPreference is Stop.
$ErrorActionPreference = "Continue"
$root = Split-Path -Parent $PSScriptRoot
$crate = Join-Path $root "native\tinyasr"
$jni = Join-Path $root "native\jni\tinyasr_jni.cpp"
$jniLibs = Join-Path $root "app\src\main\jniLibs"
$hostTag = "windows-x86_64"
$bin = Join-Path $NdkDir "toolchains\llvm\prebuilt\$hostTag\bin"
$clang = Join-Path $bin "clang.exe"
$clangxx = Join-Path $bin "clang++.exe"
$llvmAr = Join-Path $bin "llvm-ar.exe"

if (-not (Test-Path $clangxx)) { throw "NDK clang++ not found at $clangxx" }

if (-not $JavaHome) {
    foreach ($candidate in @(
        "$env:JAVA_HOME",
        "C:\Program Files\Java\jdk-23",
        "C:\Program Files\Java\jdk-21",
        "C:\Program Files\Java\jdk-17",
        "C:\Program Files\Android\Android Studio\jbr",
        "C:\Program Files\Android\Android Studio1\jbr"
    )) {
        if ($candidate -and (Test-Path (Join-Path $candidate "include\jni.h"))) { $JavaHome = $candidate; break }
    }
}
if (-not $JavaHome -or -not (Test-Path (Join-Path $JavaHome "include\jni.h"))) {
    throw "jni.h not found. Pass -JavaHome <jdk>."
}

$targets = @{
    "arm64-v8a" = @{ Rust = "aarch64-linux-android"; Triple = "aarch64-linux-android29" }
    "x86_64"    = @{ Rust = "x86_64-linux-android";  Triple = "x86_64-linux-android29" }
}

Push-Location $crate
try {
    foreach ($abi in $Abis) {
        if (-not $targets.ContainsKey($abi)) { throw "Unsupported ABI: $abi" }
        $t = $targets[$abi]
        $rustTarget = $t.Rust
        Write-Host "==> cargo build tinyasr ($abi / $rustTarget)"
        $env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = $clang
        $env:CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER = $clang
        $env:AR_AARCH64_LINUX_ANDROID = $llvmAr
        $env:AR_X86_64_LINUX_ANDROID = $llvmAr
        $env:RUSTFLAGS = "-C link-arg=--target=$($t.Triple) -C link-arg=-fuse-ld=lld"
        Remove-Item Env:CARGO_PROFILE_RELEASE_TRIM_PATHS -ErrorAction SilentlyContinue
        # Run via cmd so cargo's stderr does not become a PowerShell error record.
        & cmd /c "cargo build --release --features c-api --target $rustTarget 2>&1"
        if ($LASTEXITCODE -ne 0) { throw "cargo build failed for $abi (exit $LASTEXITCODE)" }

        $staticLib = Join-Path $crate "target\$rustTarget\release\libtinyasr.a"
        $outDir = Join-Path $jniLibs $abi
        New-Item -ItemType Directory -Force -Path $outDir | Out-Null
        $outSo = Join-Path $outDir "libtinyasr_android.so"
        Write-Host "==> link $outSo"
        # native\jni\include ships a POSIX/Android jni_md.h so the Windows JDK's
        # jni.h does not pull in the unsupported win32 __stdcall/__declspec macros.
        # -static-libstdc++ links libc++ statically: the APK ships a single .so with
        # no external libc++_shared.so dependency.
        & $clangxx --target=$($t.Triple) -shared -fPIC -O2 -fvisibility=hidden -static-libstdc++ `
            "-I$(Join-Path $root 'native\jni\include')" `
            "-I$(Join-Path $crate 'include')" `
            "-I$(Join-Path $JavaHome 'include')" `
            $jni $staticLib "-Wl,--no-undefined" "-Wl,-z,max-page-size=16384" -llog -ldl -lm -o $outSo
        if ($LASTEXITCODE -ne 0) { throw "link failed for $abi" }
    }
} finally {
    Pop-Location
}
Write-Host "Native libraries built:"
Get-ChildItem $jniLibs -Recurse -Filter *.so | ForEach-Object { Write-Host ("  {0}  {1:N0} bytes" -f $_.FullName, $_.Length) }
