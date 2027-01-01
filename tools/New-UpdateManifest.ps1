param(
    [Parameter(Mandatory)] [string] $Apk,
    [Parameter(Mandatory)] [uri] $ApkUrl,
    [string] $PreviousApk,
    [string] $Notes = '',
    [string] $OutputPath = 'cortex-update.json',
    [string] $SdkPath = $env:ANDROID_HOME
)

$ErrorActionPreference = 'Stop'

if ($ApkUrl.Scheme -ne 'https' -or -not $ApkUrl.Host -or $ApkUrl.UserInfo -or $ApkUrl.Fragment) {
    throw 'Provide an absolute HTTPS APK URL without credentials or a fragment.'
}
if ($Notes.Length -gt 8000) {
    throw 'Release notes must be 8,000 characters or fewer.'
}
if (-not $SdkPath) {
    throw 'Set ANDROID_HOME or pass -SdkPath.'
}

$apkFile = Get-Item -LiteralPath $Apk
if ($apkFile.PSIsContainer -or $apkFile.Length -lt 1 -or $apkFile.Length -gt 512MB) {
    throw 'Provide an APK file no larger than 512 MiB.'
}

$tools = Join-Path $SdkPath 'build-tools/35.0.0'
$onWindows = [Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT
$signer = Join-Path $tools $(if ($onWindows) { 'apksigner.bat' } else { 'apksigner' })
$aapt = Join-Path $tools $(if ($onWindows) { 'aapt2.exe' } else { 'aapt2' })
if (-not (Test-Path -LiteralPath $signer) -or -not (Test-Path -LiteralPath $aapt)) {
    throw 'Android SDK Build Tools 35.0.0 are required.'
}

function Read-SignedApk([string] $Path) {
    $signing = & $signer verify --print-certs $Path
    if ($LASTEXITCODE -ne 0) {
        throw 'APK signature verification failed.'
    }
    $certificates = @($signing | Select-String -Pattern '^Signer #\d+ certificate SHA-256 digest:\s*([a-f0-9]{64})$' |
        ForEach-Object { $_.Matches[0].Groups[1].Value.ToLowerInvariant() } | Sort-Object -Unique)
    $badging = & $aapt dump badging $Path
    if ($LASTEXITCODE -ne 0) {
        throw 'The APK metadata could not be read.'
    }
    $application = $badging | Select-String -Pattern "^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'" | Select-Object -First 1
    $sdk = $badging | Select-String -Pattern "^(?:minSdk|sdk)Version:'(\d+)'" | Select-Object -First 1
    if (-not $application -or -not $sdk -or $certificates.Count -eq 0) {
        throw 'The APK is missing a package name, version, minimum SDK, or signing certificate.'
    }
    $fields = $application.Matches[0].Groups
    [pscustomobject]@{
        ApplicationId = $fields[1].Value
        VersionCode = [long] $fields[2].Value
        VersionName = $fields[3].Value
        MinSdk = [int] $sdk.Matches[0].Groups[1].Value
        SigningIdentity = $certificates -join ','
    }
}

$current = Read-SignedApk $apkFile.FullName
if ($current.VersionName.Length -gt 64) {
    throw 'The APK version name exceeds 64 characters.'
}
if ($PreviousApk) {
    $priorFile = Get-Item -LiteralPath $PreviousApk
    $prior = Read-SignedApk $priorFile.FullName
    if ($prior.ApplicationId -cne $current.ApplicationId -or $prior.SigningIdentity -cne $current.SigningIdentity) {
        throw 'The application ID or signing certificate differs from the previous APK.'
    }
    if ($current.VersionCode -le $prior.VersionCode) {
        throw 'The update versionCode must be higher than the previous APK versionCode.'
    }
}

$manifest = [ordered]@{
    schemaVersion = 1
    applicationId = $current.ApplicationId
    versionCode = $current.VersionCode
    versionName = $current.VersionName
    minSdk = $current.MinSdk
    apkUrl = $ApkUrl.AbsoluteUri
    sizeBytes = $apkFile.Length
    sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $apkFile.FullName).Hash.ToLowerInvariant()
    notes = $Notes
}
$json = $manifest | ConvertTo-Json
$destination = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputPath)
if ($destination -ieq $apkFile.FullName -or ($PreviousApk -and $destination -ieq $priorFile.FullName)) {
    throw 'The output path must differ from the input APK paths.'
}
$temporary = Join-Path ([System.IO.Path]::GetDirectoryName($destination)) ('.cortex-update-' + [guid]::NewGuid().ToString('N') + '.tmp')
$backup = $temporary + '.bak'
try {
    [System.IO.File]::WriteAllText($temporary, $json + [Environment]::NewLine, [System.Text.UTF8Encoding]::new($false))
    if ([System.IO.File]::Exists($destination)) {
        [System.IO.File]::Replace($temporary, $destination, $backup)
    } else {
        [System.IO.File]::Move($temporary, $destination)
    }
} finally {
    if ([System.IO.File]::Exists($temporary)) {
        [System.IO.File]::Delete($temporary)
    }
    if ([System.IO.File]::Exists($backup)) {
        [System.IO.File]::Delete($backup)
    }
}
Write-Output $destination
