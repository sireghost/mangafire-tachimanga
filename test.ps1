#requires -Version 7.4
[CmdletBinding()]
param(
    [string] $Cache = (Join-Path ([System.IO.Path]::GetTempPath()) 'tachimanga-mf-build')
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
Set-StrictMode -Version Latest
$Cache = [System.IO.Path]::GetFullPath($Cache)
Push-Location -LiteralPath $PSScriptRoot
try {
    [xml] $manifest = Get-Content -Raw 'AndroidManifest.xml'
    $version = $manifest.manifest.GetAttribute('versionName', 'http://schemas.android.com/apk/res/android')
    $jar = Join-Path $PSScriptRoot "dist\tachiyomi-all.mangafireweb-v$version.jar"
    $metadata = Join-Path $PSScriptRoot "build\test-metadata\$version"
    if (-not (Test-Path -LiteralPath $jar)) {
        & "$PSScriptRoot\build.ps1" -Cache $Cache
    } elseif (-not (Test-Path -LiteralPath "$Cache\kotlinc") -or
              -not (Test-Path -LiteralPath "$metadata\META-INF\main.kotlin_module")) {
        # A fresh checkout contains signed packages. Never replace them with
        # a local build just to obtain compiler metadata for the tests.
        & "$PSScriptRoot\build.ps1" -Cache $Cache -MetadataOnly
    }
    $java = Join-Path $Cache 'jdk\bin\java.exe'
    $kotlin = Join-Path $Cache 'kotlinc'
    $run = Join-Path $PSScriptRoot 'build\tests'
    $hostDir = Join-Path $Cache 'host'
    New-Item -ItemType Directory -Force -Path $run, $hostDir | Out-Null
    $files = foreach ($record in (Get-Content 'tools\host-tests.json' -Raw | ConvertFrom-Json)) {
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
    Write-Host "Checking the JavaScript embedded in $jar"
    & $java '-Dfile.encoding=UTF-8' -cp "$jar;$kotlin\lib\kotlin-stdlib.jar;$Cache\json.jar" tests\ExportProbe.java
    $baseline = Join-Path $PSScriptRoot 'dist\tachiyomi-all.mangafireweb-v1.6.8.jar'
    & $java '-Dfile.encoding=UTF-8' -cp "$baseline;$kotlin\lib\kotlin-stdlib.jar;$Cache\json.jar" tests\ExportProbe.java baseline-1.6.8
    & $java '-Dfile.encoding=UTF-8' -cp "$Cache\apk-parser.jar" tests\CheckPackage.java $jar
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
    node.exe tests\dom.mjs "$run\worker.mjs"
    Write-Host "Compiling Tachimanga's host API and running the source integration tests."
    & $java @common -nowarn -classpath $cp -d "$run\host.jar" @hostKotlin tests\host
    $testcp = "$run\host.jar;$jar;$cp;$kotlin\lib\kotlin-stdlib.jar;$kotlin\lib\kotlin-reflect.jar"
    & $java @common "-Xfriend-paths=$jar" -classpath "$testcp;$metadata" -d "$run\checks.jar" tests\HostTest.kt
    & $java '-Dfile.encoding=UTF-8' -cp "$run\checks.jar;$testcp" test.mangafireweb.HostTestKt $jar
} finally {
    Pop-Location
}
