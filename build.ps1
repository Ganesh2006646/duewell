param(
    [string]$DuewellUrl = "https://duewell-api.onrender.com",
    [string]$Keystore = "",
    [string]$KeyAlias = "duewell-demo",
    [string]$StorePass = "duewell-demo-pass",
    [string]$KeyPass = "",
    [int]$VersionCode = 8,
    [string]$VersionName = "0.8.0",
    [switch]$ShareBuild
)
$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $Root

$SdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "$env:LOCALAPPDATA\Android\Sdk" }
$AndroidJar = "$SdkRoot\platforms\android-35\android.jar"
$Tools = "$SdkRoot\build-tools\35.0.0"
$JavaBin = if ($env:JAVA_HOME) { "$env:JAVA_HOME\bin" } else { "" }
$Javac = if ($JavaBin -and (Test-Path "$JavaBin\javac.exe")) { "$JavaBin\javac.exe" } else { "javac" }
$Jar = if ($JavaBin -and (Test-Path "$JavaBin\jar.exe")) { "$JavaBin\jar.exe" } else { "jar" }
$Keytool = if ($JavaBin -and (Test-Path "$JavaBin\keytool.exe")) { "$JavaBin\keytool.exe" } else { "keytool" }

if ($DuewellUrl) {
    $u = [Uri]$DuewellUrl.TrimEnd('/')
    if ($u.Scheme -ne "https" -or -not $u.Host) {
        throw "DUEWELL_URL must use HTTPS."
    }
    $DuewellUrl = $DuewellUrl.TrimEnd('/')
}

$Out = "$Root\build"
$Classes = "$Out\classes"
$Dex = "$Out\dex"
$Gen = "$Out\generated\app\duewell\ledger"

foreach ($d in @($Classes, $Dex)) {
    if (Test-Path $d) { Remove-Item -Recurse -Force $d }
}
New-Item -ItemType Directory -Force -Path $Classes, $Dex, $Gen | Out-Null
foreach ($f in @("resources.zip", "base.apk", "unaligned.apk", "aligned.apk", "classes.jar", "Duewell.apk")) {
    $fp = Join-Path $Out $f
    if (Test-Path $fp) { Remove-Item -Force $fp }
}

if (-not $Keystore) {
    $Keystore = "$Out\demo-build.jks"
    if (-not (Test-Path $Keystore)) {
        & $Keytool -genkeypair -v -keystore $Keystore -alias $KeyAlias -keyalg RSA -keysize 2048 -validity 3650 `
            -storepass $StorePass -keypass $StorePass -dname "CN=Duewell Demo Build,O=Duewell,C=IN" | Out-Null
    }
}
if (-not $KeyPass) { $KeyPass = $StorePass }

# Generate Config.java safely using JSON escaping (UTF-8 without BOM for javac)
$escapedUrl = ($DuewellUrl | ConvertTo-Json -Compress)
$listenerFlag = if ($ShareBuild) { "false" } else { "true" }
$manifestPath = if ($ShareBuild) { "android\AndroidManifest.share.xml" } else { "android\AndroidManifest.xml" }
$outApkName = if ($ShareBuild) { "Duewell-Share.apk" } else { "Duewell.apk" }
[System.IO.File]::WriteAllText("$Gen\Config.java", "package app.duewell.ledger; final class Config { static final String URL = $escapedUrl; static final boolean LISTENER_ENABLED = $listenerFlag; }", [System.Text.UTF8Encoding]::new($false))

# 1. Compile and link Android resources
& "$Tools\aapt2.exe" compile --dir android\res -o "$Out\resources.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

& "$Tools\aapt2.exe" link -I $AndroidJar --manifest $manifestPath `
    --java "$Out\generated" `
    --version-code $VersionCode --version-name $VersionName `
    -o "$Out\base.apk" "$Out\resources.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

# 2. Compile Java sources (target Java 8 bytecode compatible with D8 / minSdk 26)
$sources = Get-ChildItem -Path "android\src" -Filter "*.java" | Select-Object -ExpandProperty FullName
$genSources = Get-ChildItem -Path "$Out\generated" -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName
$sources += $genSources
& $Javac -Xlint:-options -source 1.8 -target 1.8 -encoding UTF-8 -classpath $AndroidJar -d $Classes $sources
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

# 3. Package classes.jar
& $Jar cf "$Out\classes.jar" -C $Classes .
if ($LASTEXITCODE -ne 0) { throw "jar failed" }

# 4. Dex with D8
& "$Tools\d8.bat" --lib $AndroidJar --min-api 26 --output $Dex "$Out\classes.jar"
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

# 5. Add classes.dex into APK
Copy-Item "$Out\base.apk" "$Out\unaligned.apk"
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$Out\unaligned.apk", [System.IO.Compression.ZipArchiveMode]::Update)
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$Dex\classes.dex", "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
$zip.Dispose()

# 6. Align and sign
& "$Tools\zipalign.exe" -p -f 4 "$Out\unaligned.apk" "$Out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

& "$Tools\apksigner.bat" sign --ks $Keystore --ks-key-alias $KeyAlias `
    --ks-pass "pass:$StorePass" --key-pass "pass:$KeyPass" `
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true `
    --min-sdk-version 26 `
    --out "$Out\$outApkName" "$Out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

& "$Tools\apksigner.bat" verify --verbose --print-certs "$Out\$outApkName"
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

$hash = (Get-FileHash "$Out\$outApkName" -Algorithm SHA256).Hash.ToLowerInvariant()
$size = (Get-Item "$Out\$outApkName").Length
Write-Output "Built: $Out\$outApkName ($size bytes) SHA-256: $hash"
