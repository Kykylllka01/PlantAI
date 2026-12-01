param(
    [switch] $GeneratePilotKey,
    [switch] $Offline
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$local = Join-Path $root '.plantai-local'
$dist = Join-Path $root 'dist'
$android = Join-Path $root 'android'
if (-not $env:JAVA_HOME -and (Test-Path -LiteralPath 'D:/ProgramsGames/androidstudio/jbr/bin/java.exe')) {
    $env:JAVA_HOME = 'D:/ProgramsGames/androidstudio/jbr'
}
if (-not $env:ANDROID_HOME) {
    $env:ANDROID_HOME = Join-Path $env:USERPROFILE 'AppData/Local/Android/Sdk'
}
$signer = Join-Path $env:ANDROID_HOME 'build-tools/35.0.0/apksigner.bat'
if (-not (Test-Path -LiteralPath $signer)) {
    throw 'Установите Android SDK Platform 35 и Build Tools 35.0.0.'
}
New-Item -ItemType Directory -Force -Path $local, $dist | Out-Null
$previousStore = $env:PLANTAI_SIGNING_STORE
$previousPassword = $env:PLANTAI_SIGNING_PASSWORD

try {
    if (-not $env:PLANTAI_SIGNING_STORE) {
        $env:PLANTAI_SIGNING_STORE = Join-Path $local 'plantai.p12'
        $passwordFile = Join-Path $local 'plantai-signing-password.dpapi'
        if (-not (Test-Path -LiteralPath $env:PLANTAI_SIGNING_STORE)) {
            if (-not $GeneratePilotKey) {
                throw 'Для первой сборки запустите с -GeneratePilotKey.'
            }
            $env:PLANTAI_SIGNING_PASSWORD = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
            $keytool = Join-Path $env:JAVA_HOME 'bin/keytool.exe'
            & $keytool -genkeypair -storetype PKCS12 -keystore $env:PLANTAI_SIGNING_STORE -storepass:env PLANTAI_SIGNING_PASSWORD -alias plantai -keyalg RSA -keysize 3072 -validity 3650 -dname 'CN=PlantAI Pilot'
            if ($LASTEXITCODE -ne 0) { throw 'Не удалось создать ключ подписи APK.' }
            $securePassword = ConvertTo-SecureString $env:PLANTAI_SIGNING_PASSWORD -AsPlainText -Force
            Set-Content -LiteralPath $passwordFile -Value (ConvertFrom-SecureString $securePassword) -NoNewline
        } else {
            $securePassword = ConvertTo-SecureString (Get-Content -LiteralPath $passwordFile -Raw).Trim()
            $env:PLANTAI_SIGNING_PASSWORD = [Net.NetworkCredential]::new('', $securePassword).Password
        }
    }
    if (-not $env:PLANTAI_SIGNING_PASSWORD) {
        throw 'Параметр PLANTAI_SIGNING_PASSWORD необходим для указанного хранилища ключей.'
    }

    $gradle = Join-Path $android 'gradlew.bat'
    $cachedGradle = Join-Path $env:USERPROFILE '.gradle/wrapper/dists/gradle-8.9-bin/90cnw93cvbtalezasaz0blq0a/gradle-8.9/bin/gradle.bat'
    if (Test-Path -LiteralPath $cachedGradle) { $gradle = $cachedGradle }
    $options = @('-p', $android, ':app:assembleRelease', '--console=plain')
    if ($Offline) { $options += '--offline' }
    & $gradle @options
    if ($LASTEXITCODE -ne 0) { throw 'Сборка APK завершилась с ошибкой.' }

    $metadata = Get-Content -Raw -LiteralPath (Join-Path $android 'app/build/outputs/apk/release/output-metadata.json') | ConvertFrom-Json
    $apkName = "PlantAI-$($metadata.elements[0].versionName).apk"
    $apk = Join-Path $dist $apkName
    $built = Join-Path $android 'app/build/outputs/apk/release/app-release.apk'
    & $signer verify --verbose --print-certs $built
    if ($LASTEXITCODE -ne 0) { throw 'APK не прошёл проверку подписи.' }
    Copy-Item -LiteralPath $built -Destination $apk -Force
    $hash = Get-FileHash -LiteralPath $apk -Algorithm SHA256
    Set-Content -LiteralPath "$apk.sha256" -Value "$($hash.Hash.ToLowerInvariant())  $apkName" -Encoding ascii
    $hash
} finally {
    $env:PLANTAI_SIGNING_STORE = $previousStore
    $env:PLANTAI_SIGNING_PASSWORD = $previousPassword
}
