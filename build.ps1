#requires -Version 7.4
[CmdletBinding()]
param(
    [string] $Cache = (Join-Path ([System.IO.Path]::GetTempPath()) 'tachimanga-mf-build'),
    [switch] $JarOnly
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
Set-StrictMode -Version Latest
$Cache = [System.IO.Path]::GetFullPath($Cache)
$root = $PSScriptRoot

function Get-VerifiedToolArchive($Record) {
    $target = Join-Path $Cache $Record.name
    if (-not (Test-Path -LiteralPath $target -PathType Leaf)) {
        Write-Host "Downloading $($Record.name)"
        $staging = "$target.partial"
        curl.exe --fail --location --silent --show-error --retry 2 --max-time 600 --output $staging $Record.url
        if ((Get-FileHash -LiteralPath $staging -Algorithm SHA256).Hash -ne $Record.sha256) {
            throw "Unexpected SHA-256 for $($Record.name)"
        }
        Move-Item -LiteralPath $staging -Destination $target
    }
    if ((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -ne $Record.sha256) {
        throw "Cached file $target does not match the pinned SHA-256."
    }
}

function Expand-BuildTool([string] $Archive, [string] $Directory, [string] $Check) {
    $folder = Join-Path $Cache $Directory
    if (-not (Test-Path -LiteralPath (Join-Path $folder $Check))) {
        New-Item -ItemType Directory -Force -Path $folder | Out-Null
        tar.exe -xf (Join-Path $Cache $Archive) -C $folder --strip-components 1
    }
}

Push-Location -LiteralPath $root
try {
    New-Item -ItemType Directory -Force -Path $Cache, 'build', 'dist', '.signing' | Out-Null
    $work = Join-Path $root ("build\run-" + [guid]::NewGuid().ToString('N'))
    $classes = Join-Path $work 'classes'
    $dex = Join-Path $work 'dex'
    New-Item -ItemType Directory -Path $work, $classes, $dex -Force | Out-Null
    Get-VerifiedToolArchive (Get-Content -Raw 'tools\jdk.json' | ConvertFrom-Json)
    foreach ($record in (Get-Content -Raw 'tools\downloads.json' | ConvertFrom-Json)) {
        Get-VerifiedToolArchive $record
    }
    Expand-BuildTool 'jdk.zip' 'jdk' 'bin\javac.exe'
    Expand-BuildTool 'platform-35_r02.zip' 'android' 'android.jar'
    Expand-BuildTool 'build-tools_r35_windows.zip' 'tools' 'aapt2.exe'
    Expand-BuildTool 'kotlin-compiler.zip' 'kotlinc' 'lib\kotlin-compiler.jar'
    tar.exe -xf "$Cache\ext-160.aar" -C $work classes.jar

    $jdk = Join-Path $Cache 'jdk\bin'
    $java = Join-Path $jdk 'java.exe'
    $tools = Join-Path $Cache 'tools'
    $android = Join-Path $Cache 'android\android.jar'
    $libraries = @(
        "$work\classes.jar", "$Cache\okhttp.jar", "$Cache\okio.jar",
        "$Cache\serialization.jar", "$Cache\serialization-core.jar", "$Cache\coroutines.jar",
        "$Cache\injekt-api.jar", "$Cache\injekt-core.jar", "$Cache\rxjava.jar",
        "$Cache\kotlinc\lib\kotlin-stdlib.jar"
    )
    $namespace = 'eu.kanade.tachiyomi.extension.all.mangafireweb'
    [xml] $manifest = Get-Content -Raw -LiteralPath 'AndroidManifest.xml'
    $version = $manifest.manifest.GetAttribute('versionName', 'http://schemas.android.com/apk/res/android')
    $parser = Get-Content -Raw -Encoding utf8 -LiteralPath 'web\MangaFire.js'
    $quoted = (ConvertTo-Json -Compress -InputObject $parser).Replace('$', '\$')
    Set-Content -LiteralPath "$work\Embedded.kt" -Encoding utf8 -Value @(
        "package $namespace"
        "internal const val BUILD_VERSION = `"$version`""
        "internal const val MANGA_FIRE_SCRIPT = $quoted"
    )
    Write-Host 'Compiling Kotlin against the extension API'
    & $java -cp "$Cache\kotlinc\lib\*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -kotlin-home "$Cache\kotlinc" -jvm-target 1.8 -Xlambdas=class -Xsam-conversions=class -classpath (($libraries + $android) -join ';') -d $classes src "$work\Embedded.kt"
    & $java '-Dfile.encoding=UTF-8' -cp "$classes;$Cache\kotlinc\lib\kotlin-stdlib.jar;$Cache\json.jar" tests\ExportProbe.java

    Write-Host 'Packaging icons and extension manifest'
    & $java '-Djava.awt.headless=true' art\DrawIcon.java "$work\res"
    & "$tools\aapt2.exe" compile --dir "$work\res" -o "$work\res.zip"
    # Preserve the literal extensionLib value (1.6) for the host APK parser.
    & "$tools\aapt2.exe" link -I $android --keep-raw-values --manifest "$root\AndroidManifest.xml" -o "$work\resources.ap_" "$work\res.zip"
    & "$jdk\jar.exe" --create --file "$work\code.jar" -C $classes .
    Copy-Item -LiteralPath "$work\resources.ap_" -Destination "$work\unsigned.jar"
    # Repository JARs carry a text manifest for the XML reader. The APK
    # separately retains the binary manifest from aapt2.
    & "$jdk\jar.exe" --update --file "$work\unsigned.jar" -C $root AndroidManifest.xml -C $classes .

    # Keep one local signing identity for subsequent upgrades. Do not copy it to dist.
    $key = Join-Path $root '.signing\mangafire.p12'
    $password = Join-Path $root '.signing\password.txt'
    if (-not (Test-Path -LiteralPath $key)) {
        if (-not (Test-Path -LiteralPath $password)) {
            $secret = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
            Set-Content -LiteralPath $password -Encoding ascii -Value $secret
        }
        & "$jdk\keytool.exe" -genkeypair -alias mangafire -keyalg RSA -keysize 3072 -validity 10000 -storetype PKCS12 -keystore $key -storepass:file $password -dname 'CN=MangaFire Web local build'
    }
    $baseName = "tachiyomi-all.mangafireweb-v$version"
    $jar = "$work\$baseName.jar"
    & "$jdk\jarsigner.exe" -keystore $key -storepass:file $password -sigfile CERT -digestalg SHA-256 -sigalg SHA256withRSA -signedjar $jar "$work\unsigned.jar" mangafire
    & "$jdk\jarsigner.exe" -verify $jar
    $artifacts = @($jar)

    if (-not $JarOnly) {
        Write-Host 'Building the alternate APK package'
        $classpathArgs = foreach ($library in $libraries) { '--classpath'; $library }
        & $java -cp "$Cache\r8.jar" com.android.tools.r8.D8 --min-api 21 --lib $android @classpathArgs --output $dex "$work\code.jar"
        Copy-Item -LiteralPath "$work\resources.ap_" -Destination "$work\unsigned.apk"
        & "$jdk\jar.exe" --update --file "$work\unsigned.apk" -C $dex classes.dex
        & "$tools\zipalign.exe" -f 4 "$work\unsigned.apk" "$work\aligned.apk"
        $apk = "$work\$baseName.apk"
        & $java -jar "$tools\lib\apksigner.jar" sign --ks $key --ks-key-alias mangafire --ks-pass "file:$password" --v4-signing-enabled false --out $apk "$work\aligned.apk"
        & $java -jar "$tools\lib\apksigner.jar" verify --verbose $apk
        $artifacts += $apk
    }
    & $java '-Dfile.encoding=UTF-8' -cp "$Cache\apk-parser.jar" tests\CheckPackage.java @artifacts
    $hashes = foreach ($file in $artifacts) {
        $name = Split-Path -Leaf $file
        Copy-Item -LiteralPath $file -Destination "dist\$name" -Force
        Write-Host "Ready: dist\$name"
        (Get-FileHash -LiteralPath $file).Hash.ToLowerInvariant() + '  ' + $name
    }
    Set-Content -Encoding ascii -LiteralPath 'dist\SHA256SUMS.txt' -Value $hashes
} finally {
    Pop-Location
}
