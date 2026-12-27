#requires -Version 7.4
[CmdletBinding()]
param(
    [string] $Cache = (Join-Path ([System.IO.Path]::GetTempPath()) 'tachimanga-mf-build'),
    [ValidateSet('all', 'mangafireweb', 'mangadistrictweb', 'mangadistrictmergeweb', 'comixweb', 'toongodweb')]
    [string[]] $Source = @('all'),
    [ValidateRange(0, 100000)]
    [int] $LoadCycles = 0,
    [string] $UpgradeFrom = '',
    [switch] $WebKit
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
Set-StrictMode -Version Latest
$Cache = [System.IO.Path]::GetFullPath($Cache)
$runtimeOptions = @('-Dfile.encoding=UTF-8', '-Xverify:all')
if ($WebKit) {
    $interpreter = (Get-Command python.exe -CommandType Application | Select-Object -First 1).Source
    & $interpreter -X utf8 -c 'from playwright.sync_api import sync_playwright'
    $runtimeOptions += "-Dtest.webkit=$interpreter"
    Write-Host "Using offline WebKit pages for the OkHttp 5 integration and upgrade tests."
}

# Prefer the published package. An unlisted development version may only
# have local build outputs until the store indexes are generated.
function Get-ExtensionPackagePath([string] $Name) {
    $kind = [System.IO.Path]::GetExtension($Name).TrimStart('.')
    $file = Join-Path $PSScriptRoot "$kind\$Name"
    if (Test-Path -LiteralPath $file -PathType Leaf) { return $file }
    return Join-Path $PSScriptRoot "dist\$Name"
}

Push-Location -LiteralPath $PSScriptRoot
try {
    $catalog = Get-Content -Raw 'sources\catalog.json' | ConvertFrom-Json -AsHashtable
    $original = $Source -contains 'all' -or $Source -contains 'mangafireweb'
    $sites = @($catalog.Keys | Where-Object { $Source -contains 'all' -or $Source -contains $_ })
    [xml] $manifest = Get-Content -Raw 'AndroidManifest.xml'
    $version = $manifest.manifest.GetAttribute('versionName', 'http://schemas.android.com/apk/res/android')
    $jar = Get-ExtensionPackagePath "tachiyomi-all.mangafireweb-v$version.jar"
    $metadata = Join-Path $PSScriptRoot "build\test-metadata\$version"
    if ($original -and -not (Test-Path -LiteralPath $jar)) {
        & "$PSScriptRoot\build.ps1" -Cache $Cache
    } elseif (-not (Test-Path -LiteralPath "$Cache\kotlinc") -or
              ($original -and -not (Test-Path -LiteralPath "$metadata\META-INF\main.kotlin_module")) -or
              ($sites.Count -and -not (Test-Path -LiteralPath "$Cache\jsoup-1.17.2.jar"))) {
        # A fresh checkout contains signed packages. Never replace them with
        # a local build just to obtain compiler metadata for the tests.
        $bootstrap = if ($original) { 'mangafireweb' } else { $sites[0] }
        & "$PSScriptRoot\build.ps1" -Cache $Cache -Source $bootstrap -MetadataOnly
    }
    $java = Join-Path $Cache 'jdk\bin\java.exe'
    $kotlin = Join-Path $Cache 'kotlinc'
    $run = Join-Path $PSScriptRoot 'build\tests'
    $hostDir = Join-Path $Cache 'host'
    New-Item -ItemType Directory -Force -Path $run, $hostDir | Out-Null
    $baselineName = 'tachiyomi-all.mangafireweb-v1.6.8.jar'
    $files = foreach ($record in (Get-Content 'tools\host-tests.json' -Raw | ConvertFrom-Json)) {
        if ($record.name -eq $baselineName -and -not $original) { continue }
        $target = Join-Path $hostDir $record.name
        if (-not (Test-Path -LiteralPath $target)) {
            curl.exe --fail --location --silent --show-error --retry 2 --max-time 60 --output $target $record.url
        }
        if ((Get-FileHash -LiteralPath $target).Hash -ne $record.sha256) {
            throw "Unexpected host source checksum for $target."
        }
        $target
    }
    $deps = @(
        'json.jar', 'android\android.jar', 'okhttp.jar', 'okio.jar', 'coroutines.jar', 'serialization.jar',
        'serialization-core.jar', 'injekt-api.jar', 'injekt-core.jar', 'rxjava.jar'
    ) | ForEach-Object { Join-Path $Cache $_ }
    $hostJava = @($files | Where-Object { $_.EndsWith('.java') })
    $hostKotlin = @($files | Where-Object { $_.EndsWith('.kt') })
    $prefClasses = Join-Path $run 'preferences'
    New-Item -ItemType Directory -Force -Path $prefClasses | Out-Null
    & "$Cache\jdk\bin\javac.exe" -encoding UTF-8 -cp "$Cache\android\android.jar" -d $prefClasses tests\JsonIgnore.java @hostJava
    $cp = (@($prefClasses) + $deps) -join ';'
    $common = @('-cp', "$kotlin\lib\*", 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-kotlin-home', $kotlin, '-jvm-target', '1.8')
    $packages = @()
    if ($original) {
        Write-Host "Checking the JavaScript embedded in $jar"
        & $java '-Dfile.encoding=UTF-8' -cp "$jar;$kotlin\lib\kotlin-stdlib.jar;$Cache\json.jar" tests\ExportProbe.java
        $baseline = Join-Path $hostDir $baselineName
        & $java '-Dfile.encoding=UTF-8' -cp "$baseline;$kotlin\lib\kotlin-stdlib.jar;$Cache\json.jar" tests\ExportProbe.java baseline-1.6.8
        $packages += $jar
        $packages += Get-ExtensionPackagePath "tachiyomi-all.mangafireweb-v$version.apk"
    }
    foreach ($slug in $sites) {
        $base = "tachiyomi-en.$slug-v$($catalog[$slug].version)"
        $packages += Get-ExtensionPackagePath "$base.jar"
        $packages += Get-ExtensionPackagePath "$base.apk"
    }
    & $java '-Dfile.encoding=UTF-8' -cp "$Cache\apk-parser.jar" tests\CheckPackage.java @packages
    $dom = Get-Content -Raw 'tools\dom-test.json' | ConvertFrom-Json
    $archive = Join-Path $Cache $dom.name
    if (-not (Test-Path -LiteralPath $archive)) {
        curl.exe --fail --location --silent --show-error --retry 2 --max-time 60 --output $archive $dom.url
    }
    if ((Get-FileHash -LiteralPath $archive).Hash -ne $dom.sha256) {
        throw 'Unexpected LinkeDOM archive checksum.'
    }
    tar.exe -xf $archive -C $run --strip-components 1 package/worker.js package/LICENSE
    Copy-Item -LiteralPath "$run\worker.js" -Destination "$run\worker.mjs" -Force
    if ($original) { node.exe tests\dom.mjs "$run\worker.mjs" }
    Write-Host "Compiling Tachimanga's host API and running the source integration tests."
    & $java @common -nowarn -classpath $cp -d "$run\host.jar" @hostKotlin tests\host
    $hostcp = "$run\host.jar;$cp;$kotlin\lib\kotlin-stdlib.jar;$kotlin\lib\kotlin-reflect.jar"
    # Extensions compile against OkHttp 4, while recent Tachimanga server
    # builds resolve their requests against the newer JVM runtime.
    $runtime = $hostcp.Replace("$Cache\okhttp.jar", "$hostDir\okhttp-5.0.0-alpha.14.jar").
        Replace("$Cache\okio.jar", "$hostDir\okio-jvm-3.9.0.jar")
    if ($original) {
        $testcp = "$hostcp;$jar"
        & $java @common "-Xfriend-paths=$jar" -classpath "$testcp;$metadata" -d "$run\checks.jar" tests\HostTest.kt tests\MangaFireBrowserTest.kt tests\sites\TestBrowser.kt
        & $java '-Dfile.encoding=UTF-8' '-Xverify:all' -cp "$run\checks.jar;$testcp" test.mangafireweb.HostTestKt $jar
        Write-Host "Checking MangaFire with Tachimanga's OkHttp 5 runtime."
        & $java @runtimeOptions -cp "$run\checks.jar;$runtime;$jar" test.mangafireweb.HostTestKt $jar
    }
    if ($sites.Count) {
        # Source factories are loaded from their real signed packages in isolation.
        $sitecp = "$hostcp;$Cache\jsoup-1.17.2.jar"
        & $java @common -classpath $sitecp -d "$run\sites.jar" tests\sites
        & $java '-Dfile.encoding=UTF-8' '-Xverify:all' -cp "$run\sites.jar;$sitecp" test.sites.SiteTestKt @sites
        Write-Host "Checking the English sources with Tachimanga's OkHttp 5 runtime."
        & $java @runtimeOptions -cp "$run\sites.jar;$runtime;$Cache\jsoup-1.17.2.jar" test.sites.SiteTestKt @sites
        foreach ($slug in $sites) { node.exe "tests\sites\$slug.mjs" }
    }
    if ($LoadCycles -gt 0) {
        Write-Host "Checking repeated library updates on a 96 MiB heap using offline responses."
        & $java @common -classpath $hostcp -d "$run\load.jar" tests\load
        $loadRuntimes = "$run\load.jar;$runtime;$Cache\jsoup-1.17.2.jar"
        if ($original) {
            & $java -Xmx96m '-Dfile.encoding=UTF-8' -cp "$loadRuntimes;$jar" test.load.WorkloadKt mangafireweb $LoadCycles
        }
        foreach ($slug in $sites) {
            $release = Get-ExtensionPackagePath "tachiyomi-en.$slug-v$($catalog[$slug].version).jar"
            & $java -Xmx96m '-Dfile.encoding=UTF-8' -cp "$loadRuntimes;$release" test.load.WorkloadKt $slug $LoadCycles
        }
    }
    if ($UpgradeFrom) {
        # Use the old commit's exact packages. Refuse an edited or unrelated
        # local JAR before executing it in the compatibility test.
        $previous = git rev-parse --verify --end-of-options "$UpgradeFrom^{commit}"
        $archiveDir = Join-Path $run 'previous'
        New-Item -ItemType Directory -Force -Path $archiveDir | Out-Null
        $oldIndex = Join-Path $archiveDir 'index.min.json'
        $oldPaths = git ls-tree -r --name-only $previous -- jar dist
        git show "${previous}:index.min.json" | Set-Content -LiteralPath $oldIndex -Encoding utf8
        foreach ($entry in (Get-Content -Raw -LiteralPath $oldIndex | ConvertFrom-Json)) {
            if ($entry.apk -cnotmatch '^tachiyomi-(all|en)\.[a-z]+-v1\.6\.\d+\.apk$') {
                throw 'Unrecognized package name in the previous index.'
            }
            $name = [System.IO.Path]::ChangeExtension($entry.apk, 'jar')
            $path = if ($oldPaths -ccontains "jar/$name") { "jar/$name" } else { "dist/$name" }
            $stored = git rev-parse --verify "${previous}:$path"
            $local = Join-Path $archiveDir $name
            # PowerShell 7.4+ preserves native binary output on redirection.
            git cat-file blob $stored > $local
            if ((git hash-object --no-filters -- $local) -ne $stored) {
                throw "The archived JAR at $path differs from the previous release."
            }
        }
        Write-Host "Replaying signed upgrades from $previous using saved preferences and chapter URLs."
        & $java @common -classpath $hostcp -d "$run\upgrades.jar" tests\upgrades tests\MangaFireBrowserTest.kt tests\sites\TestBrowser.kt
        & $java -Xmx96m @runtimeOptions -cp "$run\upgrades.jar;$runtime;$Cache\jsoup-1.17.2.jar" test.upgrades.UpgradeTestKt $oldIndex @Source
    }
} finally {
    Pop-Location
}
