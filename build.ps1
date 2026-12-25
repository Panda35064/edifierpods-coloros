param([switch]$NoBump)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

function Invoke-Checked {
    param([string]$Label, [scriptblock]$Cmd)
    Write-Host "==> $Label"
    & $Cmd
    if ($LASTEXITCODE -ne 0) {
        throw "$Label failed with exit code $LASTEXITCODE"
    }
}

$sdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { 'D:\ProgramData\Android\Sdk' }
$btDir = Join-Path $sdkRoot 'build-tools\35.0.0'
$aapt2 = Join-Path $btDir 'aapt2.exe'
$d8Jar = Join-Path $btDir 'lib\d8.jar'
$zipalign = Join-Path $btDir 'zipalign.exe'
$apksignerJar = Join-Path $btDir 'lib\apksigner.jar'
$androidJar = Join-Path $sdkRoot 'platforms\android-35\android.jar'

$buildDir = Join-Path $PSScriptRoot 'build'
$outDir = Join-Path $PSScriptRoot 'out'
$manifestPath = Join-Path $PSScriptRoot 'app\src\main\AndroidManifest.xml'
$manifestXml = Get-Content $manifestPath -Raw -Encoding UTF8
$verName = if ($manifestXml -match 'android:versionName="([^"]+)"') { $Matches[1] } else { '1.0.0' }
$verCode = if ($manifestXml -match 'android:versionCode="(\d+)"') { [int]$Matches[1] } else { 1000 }
if (-not $NoBump) {
    $verCode = $verCode + 1
    $manifestXml = [regex]::Replace($manifestXml, 'android:versionCode="\d+"', "android:versionCode=`"$verCode`"", 1)
    [System.IO.File]::WriteAllText($manifestPath, $manifestXml, [System.Text.UTF8Encoding]::new($false))
    Write-Host "==> Auto-bumped versionCode to $verCode (versionName=$verName)"
}
$finalApk = Join-Path $outDir "EdifierPods-ColorOS-$verName-b$verCode.apk"

# Signing config (release keystore via keystore.properties / env, else auto-generated debug.keystore)
$ksProps = @{}
$ksPropsPath = Join-Path $PSScriptRoot 'keystore.properties'
if (Test-Path $ksPropsPath) {
    foreach ($rawLine in Get-Content $ksPropsPath) {
        $line = $rawLine.Trim()
        if (-not $line -or $line.StartsWith('#')) { continue }
        $parts = $line.Split('=', 2)
        if ($parts.Count -eq 2) {
            $ksProps[$parts[0].Trim()] = $parts[1].Trim()
        }
    }
}
$ksFileRaw = if ($env:KS_FILE) { $env:KS_FILE } elseif ($ksProps['storeFile']) { $ksProps['storeFile'] } else { 'release.jks' }
$ksFile = if ([System.IO.Path]::IsPathRooted($ksFileRaw)) { $ksFileRaw } else { Join-Path $PSScriptRoot $ksFileRaw }
$ksAlias = if ($env:KS_ALIAS) { $env:KS_ALIAS } else { $ksProps['keyAlias'] }
$ksPass = if ($env:KS_PASS) { $env:KS_PASS } else { $ksProps['storePassword'] }
$ksKeyPass = if ($env:KS_KEY_PASS) { $env:KS_KEY_PASS } elseif ($ksProps['keyPassword']) { $ksProps['keyPassword'] } else { $ksPass }
$useReleaseSign = (Test-Path $ksFile) -and $ksAlias -and $ksPass

if (Test-Path $buildDir) {
    Remove-Item -Recurse -Force $buildDir
}
New-Item -ItemType Directory -Force -Path `
    (Join-Path $buildDir 'stubs'), `
    (Join-Path $buildDir 'gen'), `
    (Join-Path $buildDir 'classes'), `
    (Join-Path $buildDir 'dex'), `
    (Join-Path $buildDir 'signed'), `
    $outDir | Out-Null

# 1. Compile compile-only Xposed stubs
$stubSources = @(Get-ChildItem -Path (Join-Path $PSScriptRoot 'compile-stubs') -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
Invoke-Checked 'Compile Xposed stubs' {
    & javac -encoding UTF-8 -source 11 -target 11 -Xlint:-options -cp $androidJar -d (Join-Path $buildDir 'stubs') $stubSources
}

# 2. Compile Android resources with AAPT2
$resZip = Join-Path $buildDir 'res.zip'
Invoke-Checked 'AAPT2 compile resources' {
    & $aapt2 compile --dir (Join-Path $PSScriptRoot 'app\src\main\res') -o $resZip
}

# 3. Link resources, manifest, and generate R.java
$unsignedApk = Join-Path $buildDir 'unsigned.apk'
Invoke-Checked 'AAPT2 link' {
    & $aapt2 link `
        -I $androidJar `
        --manifest (Join-Path $PSScriptRoot 'app\src\main\AndroidManifest.xml') `
        --java (Join-Path $buildDir 'gen') `
        --auto-add-overlay `
        -o $unsignedApk `
        $resZip
}

# 4. Compile app Java sources + R.java (via response file to avoid long command lines)
$appSources = @()
$appSources += @(Get-ChildItem -Path (Join-Path $PSScriptRoot 'app\src\main\java') -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
$appSources += @(Get-ChildItem -Path (Join-Path $buildDir 'gen') -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
$srcArgFile = Join-Path $buildDir 'sources.txt'
$appSources | ForEach-Object { '"' + ($_.Replace('\', '\\')) + '"' } | Set-Content -Path $srcArgFile -Encoding ASCII
$cp = "$androidJar;" + (Join-Path $buildDir 'stubs')
Invoke-Checked 'Compile Java sources' {
    & javac -encoding UTF-8 -source 11 -target 11 -Xlint:-options -cp $cp -d (Join-Path $buildDir 'classes') "@$srcArgFile"
}

# 5. Convert ONLY build\classes to DEX using D8 (pack into JAR to avoid Windows 32KB cmdline limit)
$classesDir = Join-Path $buildDir 'classes'
$classesJar = Join-Path $buildDir 'app-classes.jar'
$stubsDir = Join-Path $buildDir 'stubs'
Invoke-Checked 'Pack compiled classes' {
    & jar cf $classesJar -C $classesDir .
}
Invoke-Checked 'D8 dex compilation' {
    & java -cp $d8Jar com.android.tools.r8.D8 `
        --release `
        --min-api 26 `
        --lib $androidJar `
        --classpath $stubsDir `
        --output (Join-Path $buildDir 'dex') `
        $classesJar
}

# 6. Insert classes.dex, catalogs, oss_assets/*.webp & META-INF/xposed/*
$dexFile = Join-Path $buildDir 'dex\classes.dex'
$resRootDir = Join-Path $PSScriptRoot 'app\src\main\resources'
Invoke-Checked 'Package DEX, catalogs, OSS WebPs and API 102 metadata' {
    @"
import zipfile, os

apk_in = r'$unsignedApk'
apk_tmp = apk_in + '.tmp'
dex_path = r'$dexFile'
res_root = r'$resRootDir'

with zipfile.ZipFile(apk_in, 'r') as zin, zipfile.ZipFile(apk_tmp, 'w') as zout:
    for info in zin.infolist():
        if (info.filename in ('classes.dex', 'assets/xposed_init', 'edifier_official_catalog.json', 'edifier_series_catalog.json')
                or info.filename.startswith('META-INF/xposed/')
                or info.filename.startswith('oss_assets/')):
            continue
        data = zin.read(info.filename)
        ct = zipfile.ZIP_STORED if info.filename == 'resources.arsc' else info.compress_type
        zinfo = zipfile.ZipInfo(info.filename)
        zinfo.compress_type = ct
        zout.writestr(zinfo, data, compress_type=ct)

    with open(dex_path, 'rb') as df:
        zout.writestr('classes.dex', df.read(), compress_type=zipfile.ZIP_STORED)

    for json_name in ('edifier_official_catalog.json', 'edifier_series_catalog.json'):
        jp = os.path.join(res_root, json_name)
        if os.path.isfile(jp):
            with open(jp, 'rb') as jf:
                zout.writestr(json_name, jf.read(), compress_type=zipfile.ZIP_DEFLATED)

    oss_dir = os.path.join(res_root, 'oss_assets')
    if os.path.isdir(oss_dir):
        for fn in sorted(os.listdir(oss_dir)):
            fp = os.path.join(oss_dir, fn)
            if os.path.isfile(fp):
                with open(fp, 'rb') as of:
                    zout.writestr('oss_assets/' + fn, of.read(), compress_type=zipfile.ZIP_STORED)

    xposed_dir = os.path.join(res_root, 'META-INF', 'xposed')
    if os.path.isdir(xposed_dir):
        for fn in sorted(os.listdir(xposed_dir)):
            fp = os.path.join(xposed_dir, fn)
            if os.path.isfile(fp):
                with open(fp, 'rb') as xf:
                    zout.writestr('META-INF/xposed/' + fn, xf.read(), compress_type=zipfile.ZIP_DEFLATED)

os.replace(apk_tmp, apk_in)
"@ | & python -
}

# 7. Zipalign (4-byte alignment)
$alignedApk = Join-Path $buildDir 'aligned.apk'
Invoke-Checked 'Zipalign APK' {
    & $zipalign -f -p 4 $unsignedApk $alignedApk
}

# 8. Sign with apksigner (release keystore if present, else local debug.keystore)
if (-not $useReleaseSign) {
    $debugKs = Join-Path $PSScriptRoot 'debug.keystore'
    if (-not (Test-Path $debugKs)) {
        Write-Warning 'No release keystore found; generating local debug.keystore for test build.'
        Invoke-Checked 'Generate debug keystore' {
            & keytool -genkeypair -v -keystore $debugKs -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=EdifierPods Debug,OU=Dev,O=Panda35064,L=CN,S=CN,C=CN'
        }
    }
    $ksFile = $debugKs
    $ksAlias = 'androiddebugkey'
    $ksPass = 'android'
    $ksKeyPass = 'android'
}

Invoke-Checked 'Sign APK (apksigner)' {
    & java -jar $apksignerJar sign `
        --ks $ksFile `
        --ks-key-alias $ksAlias `
        --ks-pass "pass:$ksPass" `
        --key-pass "pass:$ksKeyPass" `
        --v1-signing-enabled true `
        --v2-signing-enabled true `
        --v3-signing-enabled true `
        --out $finalApk `
        $alignedApk
}

Invoke-Checked 'Verify APK signature' {
    & java -jar $apksignerJar verify --print-certs $finalApk
}

Write-Host "Build succeeded: $finalApk (v$verName, versionCode=$verCode)"
