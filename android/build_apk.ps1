$ErrorActionPreference = "Stop"

$sdk = "$env:LOCALAPPDATA\Android\Sdk"
$bt = "$sdk\build-tools\34.0.0"
$platform = "$sdk\platforms\android-34\android.jar"

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$build = Join-Path $root "build"
if (Test-Path $build) { Remove-Item -Recurse -Force $build }
New-Item -ItemType Directory -Path "$build\gen", "$build\obj", "$build\dex" | Out-Null

# 1. Compile manifest/resources into base APK
& "$bt\aapt2.exe" link `
    --manifest (Join-Path $root "AndroidManifest.xml") `
    -I $platform `
    --java (Join-Path $build "gen") `
    -o (Join-Path $build "unaligned.apk")

# 2. Compile Java sources
$sources = Get-ChildItem -Recurse -Filter *.java (Join-Path $root "src"), (Join-Path $build "gen") | ForEach-Object { $_.FullName }
& javac --release 11 -classpath $platform -d (Join-Path $build "obj") $sources

# 3. Convert .class to classes.dex via d8
$classes = Get-ChildItem -Recurse -Filter *.class (Join-Path $build "obj") | ForEach-Object { $_.FullName }
& "$bt\d8.bat" --min-api 26 --lib $platform --output (Join-Path $build "dex") $classes

# 4. Add classes.dex to APK
Push-Location (Join-Path $build "dex")
& "$bt\aapt.exe" add (Join-Path $build "unaligned.apk") classes.dex | Out-Null
Pop-Location

# 5. Zipalign
$aligned = Join-Path $build "aligned.apk"
& "$bt\zipalign.exe" -f 4 (Join-Path $build "unaligned.apk") $aligned

# 6. Create debug keystore if needed & sign APK
$ks = Join-Path $root "debug.keystore"
if (-not (Test-Path $ks)) {
    $ErrorActionPreference = "Continue"
    & keytool -genkeypair -keystore $ks -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Autorejoinmobile,O=VietPham,C=VN" 2>$null
    $ErrorActionPreference = "Stop"
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
$outApk = Join-Path (Split-Path -Parent $root) "Autorejoinmobile.apk"
& "$bt\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android --out $outApk $aligned
& "$bt\apksigner.bat" verify $outApk
Write-Output "Built APK: $outApk"
