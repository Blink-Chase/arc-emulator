[CmdletBinding()]
param(
    [string]$GradleExecutable,
    [switch]$Offline,
    [string]$ExpectedSignerSha256 = '60122ea5075fc3d8e87216d95ad1a92ef775f325e7c979c1a738086d81d3fe8c'
)

# Run in an ordinary local terminal, using the existing configured SDK/JDK.
# No cache deletion, security changes, version upgrades or automatic device install.
$ErrorActionPreference = 'Stop'
$projectRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
Push-Location $projectRoot
try {
    if (!$GradleExecutable) { $GradleExecutable = Join-Path $projectRoot 'gradlew.bat' }
    if (!$env:JAVA_HOME -or !(Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin/java.exe'))) {
        throw 'Set JAVA_HOME to the existing JDK 21 installation used by this project.'
    }
    $sdk = $env:ANDROID_SDK_ROOT
    if (!$sdk) { $sdk = $env:ANDROID_HOME }
    if (!$sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
    $buildTools = Get-ChildItem -LiteralPath (Join-Path $sdk 'build-tools') -Directory |
        Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' } |
        Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
    if (!$buildTools) { throw "No existing Android SDK build-tools found under $sdk" }
    $apk = Join-Path $projectRoot 'app/build/outputs/apk/debug/app-debug.apk'
    $started = [DateTime]::UtcNow
    $arguments = @(':app:testDebugUnitTest', ':app:assembleDebug', '--rerun-tasks', '--console=plain', '--stacktrace')
    if ($Offline) { $arguments += '--offline' }
    & $GradleExecutable @arguments
    if ($LASTEXITCODE -ne 0) { throw "Gradle build/tests failed with exit $LASTEXITCODE; no APK is certified by this script." }
    if (!(Test-Path -LiteralPath $apk) -or (Get-Item -LiteralPath $apk).LastWriteTimeUtc -lt $started.AddSeconds(-2)) {
        throw 'APK is missing or predates this forced rebuild.'
    }
    $badging = & (Join-Path $buildTools.FullName 'aapt.exe') dump badging $apk
    if ($LASTEXITCODE -ne 0) { throw 'Could not inspect APK manifest.' }
    $identity = $badging | Where-Object { $_ -like 'package:*' } | Select-Object -First 1
    if ($identity -notmatch "name='com\.blinkchase\.arc'" -or
        $identity -notmatch "versionCode='8'" -or $identity -notmatch "versionName='1\.7\.1'") {
        throw "Unexpected APK identity/version: $identity"
    }
    $signing = & (Join-Path $env:JAVA_HOME 'bin/java.exe') -jar (Join-Path $buildTools.FullName 'lib/apksigner.jar') verify --print-certs $apk
    if ($LASTEXITCODE -ne 0) { throw 'APK cryptographic signature verification failed.' }
    $signerLines = @($signing | Where-Object { $_ -match 'certificate SHA-256 digest:' })
    if ($signerLines.Count -ne 1) { throw 'Expected exactly one APK signer; inspect signing identity manually.' }
    $actualSigner = ($signerLines[0] -split 'digest:')[1].Trim()
    if ($actualSigner -ne $ExpectedSignerSha256) {
        throw "Signing mismatch with the connected-phone baseline. Expected $ExpectedSignerSha256; got $actualSigner. Do not uninstall or clear user data."
    }
    $audit = Join-Path $projectRoot 'diagnostic-review/fresh-apk-native-audit.json'
    & python (Join-Path $projectRoot 'tools/audit_native_libraries.py') $apk --output $audit
    if ($LASTEXITCODE -ne 0) { throw 'Native library inspection failed.' }
    $native = Get-Content -LiteralPath $audit -Raw | ConvertFrom-Json
    $frontend = @($native | Where-Object { $_.file -eq 'lib/arm64-v8a/libarc_native.so' })
    if ($frontend.Count -ne 1 -or $frontend[0].abi -ne 'ARM64') { throw 'ARM64 frontend missing or has an invalid ABI.' }
    Write-Output $identity
    Write-Output "Verified signer SHA-256: $actualSigner"
    Write-Output "APK SHA-256: $((Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant())"
    Write-Output "Fresh APK: $apk"
    Write-Output "Native audit: $audit (ELF alignment is not a runtime compatibility test)"
    Write-Output 'No device installation, data reset or release publication was performed.'
} finally { Pop-Location }
