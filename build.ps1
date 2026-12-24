$ErrorActionPreference = "Stop"

$Root = $PSScriptRoot

function Resolve-JdkHome {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin\javac.exe"))) {
        return $env:JAVA_HOME
    }
    $userJavaHome = [Environment]::GetEnvironmentVariable("JAVA_HOME", "User")
    if ($userJavaHome -and (Test-Path (Join-Path $userJavaHome "bin\javac.exe"))) {
        return $userJavaHome
    }
    $javacCmd = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($javacCmd) {
        return Split-Path (Split-Path $javacCmd.Source)
    }
    $searchRoots = @(
        "C:\Program Files\Microsoft",
        "C:\Program Files\Eclipse Adoptium",
        "C:\Program Files\Java",
        "C:\Program Files\Android\Android Studio\jbr"
    )
    foreach ($base in $searchRoots) {
        if (-not (Test-Path $base)) { continue }
        if (Test-Path (Join-Path $base "bin\javac.exe")) { return $base }
        $jdk = Get-ChildItem -Path $base -Directory -Filter "jdk*" -ErrorAction SilentlyContinue |
            Sort-Object Name -Descending |
            Where-Object { Test-Path (Join-Path $_.FullName "bin\javac.exe") } |
            Select-Object -First 1
        if ($jdk) { return $jdk.FullName }
    }
    throw "JDK 11+ not found. Please set JAVA_HOME or add javac.exe to PATH."
}

function Resolve-AndroidSdk {
    $candidates = @(
        $env:ANDROID_HOME,
        $env:ANDROID_SDK_ROOT,
        (Join-Path $env:LOCALAPPDATA "Android\Sdk")
    ) | Where-Object { $_ -and (Test-Path $_) }
    foreach ($sdk in $candidates) {
        if ((Test-Path (Join-Path $sdk "build-tools")) -and (Test-Path (Join-Path $sdk "platforms"))) {
            return $sdk
        }
    }
    throw "Android SDK not found. Please set ANDROID_HOME or ANDROID_SDK_ROOT."
}

$JdkHome = Resolve-JdkHome
$JdkBin = Join-Path $JdkHome "bin"
$AndroidSdk = Resolve-AndroidSdk

$BuildToolsDir = Get-ChildItem -Path (Join-Path $AndroidSdk "build-tools") -Directory |
    Sort-Object { [version]($_.Name -replace '[^0-9.].*$', '') } -Descending |
    Where-Object { Test-Path (Join-Path $_.FullName "aapt2.exe") } |
    Select-Object -First 1
if (-not $BuildToolsDir) { throw "No valid Android SDK build-tools found under $AndroidSdk" }
$BuildTools = $BuildToolsDir.FullName

$PlatformDir = Get-ChildItem -Path (Join-Path $AndroidSdk "platforms") -Directory -Filter "android-*" |
    Where-Object { $_.Name -match '^android-(\d+)$' -and (Test-Path (Join-Path $_.FullName "android.jar")) } |
    Sort-Object { [int]($_.Name -replace '^android-', '') } -Descending |
    Select-Object -First 1
if (-not $PlatformDir) { throw "No valid Android SDK platform android.jar found under $AndroidSdk" }
$AndroidJar = Join-Path $PlatformDir.FullName "android.jar"

$Out = Join-Path $Root "build"
$StubClasses = Join-Path $Out "stub_classes"
$AppClasses = Join-Path $Out "app_classes"
$ResFlat = Join-Path $Out "res_flat"
$DexDir = Join-Path $Out "dex"
$KeystoreDir = Join-Path $Root "keystore"

$Keystore = if ($env:HYPER_KEYSTORE) { $env:HYPER_KEYSTORE } else { Join-Path $KeystoreDir "hyperiosnavbar.jks" }
$StorePass = if ($env:HYPER_STORE_PASS) { $env:HYPER_STORE_PASS } else { "android" }
$KeyPass = if ($env:HYPER_KEY_PASS) { $env:HYPER_KEY_PASS } else { "android" }
$KeyAlias = if ($env:HYPER_KEY_ALIAS) { $env:HYPER_KEY_ALIAS } else { "hyperiosnavbar" }

$UnsignedApk = Join-Path $Out "HyperIosNavBar-unsigned.apk"
$AlignedApk = Join-Path $Out "HyperIosNavBar-aligned.apk"
$FinalApk = Join-Path $Out "HyperIosNavBar.apk"

if (Test-Path $Out) { Remove-Item -Recurse -Force $Out }
New-Item -ItemType Directory -Force -Path $StubClasses, $AppClasses, $ResFlat, $DexDir, $KeystoreDir | Out-Null

# 1. Compile compile-only libxposed API 102 stubs
$stubFiles = Get-ChildItem -Path (Join-Path $Root "stubs") -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& "$JdkBin\javac.exe" -encoding UTF-8 --release 11 -cp $AndroidJar -d $StubClasses $stubFiles
if ($LASTEXITCODE -ne 0) { throw "Stub javac failed" }

# 2. Compile module sources against android.jar + stubs
$srcFiles = Get-ChildItem -Path (Join-Path $Root "src") -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& "$JdkBin\javac.exe" -encoding UTF-8 --release 11 -cp "$AndroidJar;$StubClasses" -d $AppClasses $srcFiles
if ($LASTEXITCODE -ne 0) { throw "App javac failed" }

# 3. Convert only app classes to classes.dex via d8 (stubs excluded)
$classFiles = Get-ChildItem -Path $AppClasses -Recurse -Filter *.class | ForEach-Object { $_.FullName }
$env:JAVA_HOME = $JdkHome
& "$BuildTools\d8.bat" --min-api 34 --lib $AndroidJar --output $DexDir $classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

# 4. Compile resources and link base APK with aapt2
& "$BuildTools\aapt2.exe" compile --dir (Join-Path $Root "res") -o (Join-Path $ResFlat "res.zip")
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

& "$BuildTools\aapt2.exe" link `
    -I $AndroidJar `
    --manifest (Join-Path $Root "AndroidManifest.xml") `
    -o $UnsignedApk `
    (Join-Path $ResFlat "res.zip")
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

# 5. Package classes.dex + META-INF/xposed/* into APK using .NET Zip API (clean LF entries)
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$zip = [System.IO.Compression.ZipFile]::Open($UnsignedApk, [System.IO.Compression.ZipArchiveMode]::Update)
try {
    function Add-ZipFile([string]$entryName, [string]$filePath, [bool]$normalizeLf) {
        $existing = $zip.GetEntry($entryName)
        if ($existing) { $existing.Delete() }
        $entry = $zip.CreateEntry($entryName, [System.IO.Compression.CompressionLevel]::Optimal)
        $stream = $entry.Open()
        try {
            if ($normalizeLf) {
                $text = [System.IO.File]::ReadAllText($filePath, [System.Text.Encoding]::UTF8) -replace "`r`n", "`n"
                $bytes = ([System.Text.UTF8Encoding]::new($false)).GetBytes($text)
            } else {
                $bytes = [System.IO.File]::ReadAllBytes($filePath)
            }
            $stream.Write($bytes, 0, $bytes.Length)
        } finally {
            $stream.Dispose()
        }
    }

    Add-ZipFile "classes.dex" (Join-Path $DexDir "classes.dex") $false
    Add-ZipFile "META-INF/xposed/module.prop" (Join-Path $Root "xposed_meta\module.prop") $true
    Add-ZipFile "META-INF/xposed/scope.list" (Join-Path $Root "xposed_meta\scope.list") $true
    Add-ZipFile "META-INF/xposed/java_init.list" (Join-Path $Root "xposed_meta\java_init.list") $true
} finally {
    $zip.Dispose()
}

# 6. Zipalign + generate local signing key if missing + sign (v2/v3)
& "$BuildTools\zipalign.exe" -f 4 $UnsignedApk $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

if (-not (Test-Path $Keystore)) {
    & "$JdkBin\keytool.exe" -genkeypair -v `
        -keystore $Keystore -storepass $StorePass -keypass $KeyPass `
        -alias $KeyAlias -keyalg RSA -keysize 2048 -validity 10000 `
        -dname "CN=Bo, OU=Dev, O=HyperIosNavBar, L=CN, S=CN, C=CN" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

& "$BuildTools\apksigner.bat" sign `
    --ks $Keystore --ks-pass "pass:$StorePass" --key-pass "pass:$KeyPass" `
    --ks-key-alias $KeyAlias `
    --out $FinalApk $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

& "$BuildTools\apksigner.bat" verify --verbose $FinalApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

Write-Host "BUILD SUCCESS: $FinalApk"
