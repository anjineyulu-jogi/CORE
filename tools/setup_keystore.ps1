$keytool = if (Test-Path "C:\Program Files\Android\Android Studio1\jbr\bin\keytool.exe") {
    "C:\Program Files\Android\Android Studio1\jbr\bin\keytool.exe"
} elseif (Test-Path "C:\Program Files\Java\jdk-21\bin\keytool.exe") {
    "C:\Program Files\Java\jdk-21\bin\keytool.exe"
} else {
    "keytool"
}

$root = Split-Path -Parent $PSScriptRoot
$keystorePath = Join-Path $root "release-key.jks"
$propsPath = Join-Path $root "keystore.properties"

if (-not (Test-Path $keystorePath)) {
    Write-Host "Generating release keystore at $keystorePath..."
    & $keytool -genkeypair `
        -v `
        -alias "core_release_key" `
        -keyalg RSA `
        -keysize 2048 `
        -validity 10000 `
        -keystore $keystorePath `
        -storepass "CoreDocReader2026!" `
        -keypass "CoreDocReader2026!" `
        -dname "CN=CORE App, OU=Engineering, O=CORE, L=Hyderabad, ST=Telangana, C=IN"
    Write-Host "Keystore generated successfully."
} else {
    Write-Host "Keystore already exists at $keystorePath."
}

if (-not (Test-Path $propsPath)) {
    Write-Host "Writing keystore.properties..."
    $content = @"
storeFile=../release-key.jks
storePassword=CoreDocReader2026!
keyAlias=core_release_key
keyPassword=CoreDocReader2026!
"@
    Set-Content -Path $propsPath -Value $content
    Write-Host "keystore.properties created."
}
