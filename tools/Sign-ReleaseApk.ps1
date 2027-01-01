param(
    [Parameter(Mandatory)] [string] $UnsignedApk,
    [Parameter(Mandatory)] [string] $OutputPath,
    [Parameter(Mandatory)] [string] $Keystore,
    [Parameter(Mandatory)] [string] $ProtectedPasswordFile,
    [string] $KeyAlias = 'cortex-release',
    [string] $SdkPath = $env:ANDROID_HOME
)

$ErrorActionPreference = 'Stop'
if (-not $SdkPath) {
    throw 'Set ANDROID_HOME or pass -SdkPath.'
}
$tools = Join-Path $SdkPath 'build-tools/35.0.0'
$zipalign = Join-Path $tools 'zipalign.exe'
$signer = Join-Path $tools 'apksigner.bat'
$unsigned = (Get-Item -LiteralPath $UnsignedApk).FullName
$key = (Get-Item -LiteralPath $Keystore).FullName
$destination = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputPath)
$folder = [System.IO.Path]::GetDirectoryName($destination)
if (Test-Path -LiteralPath $destination) {
    throw 'The signed output already exists. Choose a new output path.'
}

$password = Get-Content -LiteralPath $ProtectedPasswordFile -Raw | ForEach-Object {
    ConvertTo-SecureString -String $_.Trim()
}
$temporary = Join-Path $folder ('.cortex-signing-' + [guid]::NewGuid().ToString('N'))
$aligned = $temporary + '.aligned.apk'
$signed = $temporary + '.signed.apk'
New-Item -ItemType Directory -Force -Path $folder | Out-Null
try {
    & $zipalign -P 16 4 $unsigned $aligned
    if ($LASTEXITCODE -ne 0) { throw 'Could not align the release APK.' }

    $env:CORTEX_RELEASE_STORE_PASSWORD = [System.Net.NetworkCredential]::new('', $password).Password
    & $signer sign --ks $key --ks-key-alias $KeyAlias --ks-pass env:CORTEX_RELEASE_STORE_PASSWORD `
        --key-pass env:CORTEX_RELEASE_STORE_PASSWORD --v4-signing-enabled false --out $signed $aligned
    if ($LASTEXITCODE -ne 0) { throw 'Could not sign the release APK.' }

    & $signer verify $signed
    if ($LASTEXITCODE -ne 0) { throw 'The signed APK did not pass verification.' }
    [System.IO.File]::Move($signed, $destination)
    Write-Output $destination
} finally {
    Remove-Item Env:CORTEX_RELEASE_STORE_PASSWORD -ErrorAction SilentlyContinue
    $password.Dispose()
    foreach ($file in @($aligned, $signed)) {
        if ([System.IO.File]::Exists($file)) { [System.IO.File]::Delete($file) }
    }
}
