param(
    [Parameter(Mandatory)][string]$Sdk,
    [Parameter(Mandatory)][string]$Jdk,
    [Parameter(Mandatory)][string]$Zig,
    [string]$OutDir = (Join-Path $PSScriptRoot 'build')
)

$ErrorActionPreference = 'Stop'

function Invoke-Tool([string]$Executable, [string[]]$Arguments) {
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$Executable exited with code $LASTEXITCODE"
    }
}

$env:JAVA_HOME = (Resolve-Path -LiteralPath $Jdk).Path
$java = Join-Path $env:JAVA_HOME 'bin'
$tools = Join-Path $Sdk 'build-tools/37.0.0'
$android = Join-Path $Sdk 'platforms/android-37.0/android.jar'
$null = New-Item -ItemType Directory -Force -Path $OutDir
$OutDir = (Resolve-Path -LiteralPath $OutDir).Path
$classes = Join-Path $OutDir 'classes'
$null = New-Item -ItemType Directory -Force -Path $classes

$xposed = Join-Path $OutDir 'libxposed-102.jar'
if (-not (Test-Path -LiteralPath $xposed)) {
    $aar = Join-Path $OutDir 'libxposed-102.aar'
    Invoke-WebRequest -Uri 'https://repo.maven.apache.org/maven2/io/github/libxposed/api/102.0.0/api-102.0.0.aar' -OutFile $aar
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead($aar)
    try { [IO.Compression.ZipFileExtensions]::ExtractToFile($zip.GetEntry('classes.jar'), $xposed) }
    finally { $zip.Dispose() }
}
$src = @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'src') -Recurse -Filter '*.java' |
    Select-Object -ExpandProperty FullName)
Invoke-Tool "$java/javac.exe" (@('--release', '8', '-encoding', 'UTF-8',
    '-classpath', "$android;$xposed", '-d', $classes) + $src)
$compiled = Join-Path $OutDir 'compiled.jar'
Invoke-Tool "$java/jar.exe" @('--create', '--file', $compiled, '-C', $classes, 'io')
Invoke-Tool "$tools/d8.bat" @('--release', '--min-api', '36', '--lib', $android,
    '--classpath', $xposed, '--output', $OutDir, $compiled)

$nativeDir = Join-Path $OutDir 'lib/arm64-v8a'
$null = New-Item -ItemType Directory -Force -Path $nativeDir
$compileNative = @('clang', '--target=aarch64-linux-android36', '-c')
$linkNative = @('ld.lld', '-shared', '-z', 'max-page-size=16384', '--no-undefined')
# Link against public Android symbols. These build-only stubs stay out of the APK.
$systemLibraries = @{
    'libdl.so' = @('dl_iterate_phdr')
    'liblog.so' = @('__android_log_write')
    'libc.so' = @('mlock', 'munlock', 'getpagesize')
}
foreach ($library in $systemLibraries.Keys) {
    $stub = Join-Path $OutDir "$library.S"
    ".text" | Set-Content -LiteralPath $stub -Encoding ascii
    foreach ($symbol in $systemLibraries[$library]) {
        ".global $symbol", ".type $symbol,%function", "${symbol}:", "    ret" |
            Add-Content -LiteralPath $stub -Encoding ascii
    }
    $object = Join-Path $OutDir "$library.o"
    Invoke-Tool $Zig ($compileNative + @('-o', $object, $stub))
    Invoke-Tool $Zig ($linkNative + @('-soname', $library, '-o', (Join-Path $OutDir $library), $object))
}
$launcherObject = Join-Path $OutDir 'launcher.o'
$predicateObject = Join-Path $OutDir 'predicate.o'
$clangHeaders = Join-Path (Split-Path -Parent $Zig) 'lib/include'
Invoke-Tool $Zig ($compileNative + @('-O2', '-fPIC', '-ffreestanding', '-fno-stack-protector',
    '-fvisibility=hidden', '-mgeneral-regs-only', '-mno-outline-atomics', '-isystem', $clangHeaders,
    '-o', $launcherObject, (Join-Path $PSScriptRoot 'native/launcher.c')))
Invoke-Tool $Zig ($compileNative + @('-o', $predicateObject, (Join-Path $PSScriptRoot 'native/predicate.S')))
Invoke-Tool $Zig ($linkNative + @('-soname', 'libnavxiaoai.so', '-o', (Join-Path $nativeDir 'libnavxiaoai.so'),
    $launcherObject, $predicateObject,
    (Join-Path $OutDir 'libdl.so'), (Join-Path $OutDir 'liblog.so'), (Join-Path $OutDir 'libc.so')))

$resources = Join-Path $OutDir 'resources.zip'
$unsigned = Join-Path $OutDir 'unsigned.apk'
$aligned = Join-Path $OutDir 'aligned.apk'
$manifest = Join-Path $PSScriptRoot 'AndroidManifest.xml'
Invoke-Tool "$tools/aapt2.exe" @('compile', '--dir', (Join-Path $PSScriptRoot 'res'), '-o', $resources)
Invoke-Tool "$tools/aapt2.exe" @('link', '-I', $android, '--manifest', $manifest,
    '-o', $unsigned, $resources)
Invoke-Tool "$java/jar.exe" @('--update', '--no-compress', '--file', $unsigned,
    '-C', $OutDir, 'classes.dex', '-C', $OutDir, 'lib', '-C', $PSScriptRoot, 'META-INF/xposed')
Invoke-Tool "$tools/zipalign.exe" @('-P', '16', '-f', '4', $unsigned, $aligned)

$keystore = Join-Path $OutDir 'local-test-signing.p12'
if (-not (Test-Path -LiteralPath $keystore)) {
    Invoke-Tool "$java/keytool.exe" @('-genkeypair', '-storetype', 'PKCS12', '-keystore', $keystore,
        '-storepass', 'android', '-alias', 'navxiaoai', '-keyalg', 'RSA',
        '-keysize', '3072', '-validity', '3650', '-dname', 'CN=Nav XiaoAI Local Build')
}
[xml]$manifestXml = Get-Content -LiteralPath $manifest -Raw
$version = $manifestXml.DocumentElement.GetAttribute('versionName', 'http://schemas.android.com/apk/res/android')
$apk = Join-Path $OutDir "XiaoaiOpt-v$version.apk"
Invoke-Tool "$tools/apksigner.bat" @('sign', '--ks', $keystore, '--ks-key-alias', 'navxiaoai',
    '--ks-pass', 'pass:android', '--out', $apk, $aligned)
Invoke-Tool "$tools/apksigner.bat" @('verify', '--verbose', $apk)
Get-Item -LiteralPath $apk
