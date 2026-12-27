#requires -Version 7.4
[CmdletBinding()]
param(
    [string] $Cache = (Join-Path ([System.IO.Path]::GetTempPath()) 'tachimanga-mf-build'),
    [ValidateSet('mangafireweb', 'mangadistrictweb', 'mangadistrictmergeweb', 'toongodweb', 'comixweb')]
    [string] $Source = 'mangafireweb',
    [switch] $JarOnly,
    [switch] $MetadataOnly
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
    $original = $Source -eq 'mangafireweb'
    $parser = (Get-Content -Raw -Encoding utf8 -LiteralPath 'web\ResponsiveImages.js') + "`n"
    if ($original) {
        $namespace = 'eu.kanade.tachiyomi.extension.all.mangafireweb'
        [xml] $manifest = Get-Content -Raw -LiteralPath 'AndroidManifest.xml'
        $version = $manifest.manifest.GetAttribute('versionName', 'http://schemas.android.com/apk/res/android')
        $parser += (Get-Content -Raw -Encoding utf8 -LiteralPath 'web\PageWindow.js') + "`n" +
            (Get-Content -Raw -Encoding utf8 -LiteralPath 'web\MangaFire.js')
        $quoted = (ConvertTo-Json -Compress -InputObject $parser).Replace('$', '\$')
        Set-Content -LiteralPath "$work\Embedded.kt" -Encoding utf8 -Value @(
            "package $namespace"
            "internal const val BUILD_VERSION = `"$version`""
            "internal const val MANGA_FIRE_SCRIPT = $quoted"
        )
        # Compile shared utilities inside each package's own namespace.
        $kotlinSources = @('src', "$work\Embedded.kt")
        foreach ($shared in @('ChapterDates.kt', 'HistoryOverlap.kt', 'InFlightRequests.kt', 'CatalogFilters.kt', 'PathChecks.kt', 'TitleLabels.kt')) {
            $content = (Get-Content -LiteralPath "sources\common\$shared" -Raw).
                Replace('package eu.kanade.tachiyomi.extension.en.websource', "package $namespace")
            Set-Content -LiteralPath "$work\$shared" -Value $content -Encoding utf8 -NoNewline
            $kotlinSources += "$work\$shared"
        }
        $manifestDir = $root
        $metadataName = $version
        $baseName = "tachiyomi-all.mangafireweb-v$version"
        $checksums = 'dist\SHA256SUMS.txt'
    } else {
        $site = (Get-Content 'sources\catalog.json' -Raw | ConvertFrom-Json -AsHashtable)[$Source]
        $version = $site.version
        if ($version -notmatch '^1\.6\.(\d{1,3})$') { throw 'Expected an extension library 1.6 version' }
        $code = 106000 + [int]$Matches[1]
        $namespace = "eu.kanade.tachiyomi.extension.en.$Source"
        $manifestDir = $work
        $xml = (Get-Content -Raw -LiteralPath 'sources\AndroidManifest.xml.in').Replace('__PACKAGE__', $namespace).
            Replace('__VERSION__', $version).Replace('__CODE__', "$code").Replace('__NAME__', $site.name)
        Set-Content -NoNewline -Encoding utf8 -LiteralPath "$work\AndroidManifest.xml" -Value $xml
        $parser += (Get-Content -Raw -LiteralPath 'web\ReaderCore.js') + "`n"
        if ($site.parser -eq 'Comix') {
            $parser += (Get-Content -Raw -LiteralPath 'web\PageWindow.js') + "`n"
        }
        $parser += Get-Content -Raw -LiteralPath "web\$($site.parser).js"
        $quoted = (ConvertTo-Json -Compress -InputObject $parser).Replace('$', '\$')
        $origins = (@($site.home) + $site.mirrors | ForEach-Object { ConvertTo-Json -Compress $_ }) -join ', '
        $sourceDir = Join-Path $work 'source'
        New-Item -ItemType Directory -Force -Path $sourceDir | Out-Null
        $directories = @('sources\common')
        $transport = 'internal fun transport(source: WebSource, options: Options): Browser = SiteBrowser'
        if ($Source -in @('mangadistrictweb', 'mangadistrictmergeweb')) {
            $libraries += "$Cache\jsoup-1.17.2.jar"
            $directories += 'sources\mangadistrictweb'
            $transport = '' # This source also supports direct HTML parsing.
        }
        # Give each APK/JAR its own namespace even if all are loaded at once.
        foreach ($file in (Get-ChildItem -LiteralPath $directories -Filter '*.kt')) {
            $content = (Get-Content $file.FullName -Raw).Replace('package eu.kanade.tachiyomi.extension.en.websource', "package $namespace")
            Set-Content -LiteralPath "$sourceDir\$($file.Name)" -Value $content -Encoding utf8 -NoNewline
        }
        Set-Content -LiteralPath "$sourceDir\Embedded.kt" -Encoding utf8 -Value @(
            "package $namespace"
            "internal const val BUILD_VERSION = `"$version`""
            "internal const val DISPLAY = `"$($site.name)`""
            "internal const val SOURCE_KEY = `"$Source`""
            "internal const val SERIES = `"$($site.series)`""
            "internal const val ARCHIVE = `"$($site.archive)`""
            "internal const val IS_COMIX = $(($site.parser -eq 'Comix').ToString().ToLowerInvariant())"
            "internal const val MERGE_TITLES = $(($site.ContainsKey('mergeTitles') -and [bool]$site.mergeTitles).ToString().ToLowerInvariant())"
            "internal val ORIGINS = listOf($origins)"
            "internal const val PARSER = $quoted"
            $transport
        )
        $kotlinSources = @($sourceDir)
        $metadataName = "$Source\$version"
        $baseName = "tachiyomi-en.$Source-v$version"
        $checksums = "dist\$Source-SHA256SUMS.txt"
    }
    Write-Host "Compiling $Source $version against the extension API"
    & $java -cp "$Cache\kotlinc\lib\*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -kotlin-home "$Cache\kotlinc" -jvm-target 1.8 -Xlambdas=class -Xsam-conversions=class -classpath (($libraries + $android) -join ';') -d $classes @kotlinSources
    if ($original) {
        & $java '-Dfile.encoding=UTF-8' -cp "$classes;$Cache\kotlinc\lib\kotlin-stdlib.jar;$Cache\json.jar" tests\ExportProbe.java
    }

    # Only the Kotlin test compiler needs the module map. Keep it out of
    # META-INF in the release, where Android v1 verification ignores it.
    $metadata = Join-Path $root "build\test-metadata\$metadataName\META-INF"
    New-Item -ItemType Directory -Force -Path $metadata | Out-Null
    Copy-Item -LiteralPath "$classes\META-INF\main.kotlin_module" -Destination $metadata -Force
    if ($MetadataOnly) { return }

    Write-Host 'Packaging icons and extension manifest'
    & $java '-Djava.awt.headless=true' art\DrawIcon.java "$work\res" $Source
    & "$tools\aapt2.exe" compile --dir "$work\res" -o "$work\res.zip"
    # Preserve the literal extensionLib value (1.6) for the host APK parser.
    & "$tools\aapt2.exe" link -I $android --keep-raw-values --manifest "$manifestDir\AndroidManifest.xml" -o "$work\resources.ap_" "$work\res.zip"
    & "$jdk\jar.exe" --create --file "$work\code.jar" -C $classes .
    # Put text XML first in the repository JAR, as in Keiyoushi's releases.
    # Copy only the compiled resources from aapt2. Its manifest is binary.
    $jarResources = Join-Path $work 'jar-resources'
    New-Item -ItemType Directory -Path $jarResources | Out-Null
    tar.exe -xf "$work\resources.ap_" -C $jarResources res resources.arsc
    & "$jdk\jar.exe" --create --no-manifest --file "$work\unsigned.jar" -C $manifestDir AndroidManifest.xml -C $classes eu -C $jarResources res -C $jarResources resources.arsc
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
    $jar = "$work\$baseName.jar"
    $signer = "$tools\lib\apksigner.jar"
    $signingArgs = @('--ks', $key, '--ks-key-alias', 'mangafire', '--ks-pass', "file:$password", '--v4-signing-enabled', 'false')
    # A JVM archive needs the Android v1 / JAR signature only. Specify the
    # SDK explicitly so the signer never tries to decode text as binary XML.
    & $java -jar $signer sign @signingArgs --min-sdk-version 21 --v1-signer-name CERT --v1-signing-enabled true --v2-signing-enabled false --v3-signing-enabled false --out $jar "$work\unsigned.jar"
    & $java -jar $signer verify --min-sdk-version 21 --verbose $jar
    $artifacts = @($jar)

    if (-not $JarOnly) {
        Write-Host 'Building the alternate APK package'
        $classpathArgs = foreach ($library in $libraries) { '--classpath'; $library }
        & $java -cp "$Cache\r8.jar" com.android.tools.r8.D8 --min-api 21 --lib $android @classpathArgs --output $dex "$work\code.jar"
        Copy-Item -LiteralPath "$work\resources.ap_" -Destination "$work\unsigned.apk"
        & "$jdk\jar.exe" --update --file "$work\unsigned.apk" -C $dex classes.dex
        & "$tools\zipalign.exe" -f 4 "$work\unsigned.apk" "$work\aligned.apk"
        $apk = "$work\$baseName.apk"
        & $java -jar $signer sign @signingArgs --out $apk "$work\aligned.apk"
        & $java -jar $signer verify --verbose $apk
        $artifacts += $apk
    }
    & $java '-Dfile.encoding=UTF-8' -cp "$Cache\apk-parser.jar" tests\CheckPackage.java @artifacts
    $hashes = foreach ($file in $artifacts) {
        $name = Split-Path -Leaf $file
        Copy-Item -LiteralPath $file -Destination "dist\$name" -Force
        Write-Host "Ready: dist\$name"
        (Get-FileHash -LiteralPath $file).Hash.ToLowerInvariant() + '  ' + $name
    }
    Set-Content -Encoding ascii -NoNewline -LiteralPath $checksums -Value (($hashes -join "`n") + "`n")
} finally {
    Pop-Location
}
