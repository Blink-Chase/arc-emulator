param(
    [string]$NdkRoot = "$env:LOCALAPPDATA/Android/Sdk/ndk/28.2.13676358",
    [string]$LlvmRoot = "C:/Program Files/LLVM"
)
$ErrorActionPreference = 'Stop'
# Standalone C diagnostic tool only. Does not alter Arc's Gradle/CMake toolchain.
$projectRoot = Split-Path -Parent $PSScriptRoot
$probeOutput = Join-Path $projectRoot 'build-tests'
New-Item -ItemType Directory -Path $probeOutput -Force | Out-Null
$sysroot = Join-Path $NdkRoot 'toolchains/llvm/prebuilt/windows-x86_64/sysroot'
$runtimeRoot = Join-Path $NdkRoot 'toolchains/llvm/prebuilt/windows-x86_64/lib/clang/19/lib/linux'
$clang = Join-Path $LlvmRoot 'bin/clang.exe'
$linker = Join-Path $LlvmRoot 'bin/ld.lld.exe'
$object = Join-Path $probeOutput 'melonds_probe.o'
$binary = Join-Path $probeOutput 'arc-melonds-probe'
& $clang --target=aarch64-none-linux-android24 "--sysroot=$sysroot" -O2 -fPIE -c (Join-Path $PSScriptRoot 'melonds_probe.c') -o $object
if ($LASTEXITCODE -ne 0) { throw 'Probe compilation failed' }
& $linker "--sysroot=$sysroot" -pie --dynamic-linker=/system/bin/linker64 -z max-page-size=16384 "-L$sysroot/usr/lib/aarch64-linux-android/24" "-L$sysroot/usr/lib/aarch64-linux-android" "$sysroot/usr/lib/aarch64-linux-android/24/crtbegin_dynamic.o" $object -ldl -lm -lc "$runtimeRoot/libclang_rt.builtins-aarch64-android.a" "$sysroot/usr/lib/aarch64-linux-android/24/crtend_android.o" -o $binary
if ($LASTEXITCODE -ne 0) { throw 'Probe link failed' }
Write-Output $binary
