# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Packages :desktop-sync JARs into a standalone zheguang-sync.exe app-image via JDK 21 jpackage.

[CmdletBinding()]
param(
    [string]$InputDir = "",
    [string]$DestDir = "",
    [string]$StagingDir = "",
    [string]$JPackageExe = "",
    [switch]$StageOnly
)

$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent $ScriptDir

if ([string]::IsNullOrWhiteSpace($InputDir)) {
    $InputDir = Join-Path $RepoRoot "desktop-sync\build\install\zheguang-sync\lib"
}
if ([string]::IsNullOrWhiteSpace($DestDir)) {
    $DestDir = Join-Path $RepoRoot "windows\build-x64"
}
if ([string]::IsNullOrWhiteSpace($StagingDir)) {
    $StagingDir = Join-Path $env:TEMP ("zg_sync_pkg_" + $PID)
}

if ([string]::IsNullOrWhiteSpace($JPackageExe)) {
    $candidates = @("C:\tools\jdk-21\bin\jpackage.exe")
    if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
        $candidates += (Join-Path $env:JAVA_HOME "bin\jpackage.exe")
    }
    foreach ($c in $candidates) {
        if (Test-Path -LiteralPath $c) {
            $JPackageExe = $c
            break
        }
    }
    if ([string]::IsNullOrWhiteSpace($JPackageExe)) {
        $cmd = Get-Command "jpackage.exe" -ErrorAction SilentlyContinue
        if ($cmd) { $JPackageExe = $cmd.Source }
    }
}

if ([string]::IsNullOrWhiteSpace($JPackageExe) -or -not (Test-Path -LiteralPath $JPackageExe)) {
    throw "jpackage.exe not found (checked C:\tools\jdk-21\bin\jpackage.exe, JAVA_HOME, PATH)"
}
if (-not (Test-Path -LiteralPath $InputDir)) {
    throw "Input JAR directory not found: $InputDir (run ./gradlew :desktop-sync:installDist first)"
}

$MainJar = Get-ChildItem -LiteralPath $InputDir -Filter "desktop-sync*.jar" |
    Sort-Object { $_.Name.Length } |
    Select-Object -First 1
if (-not $MainJar) {
    throw "No desktop-sync*.jar found in $InputDir"
}

$AppImageDir = Join-Path $StagingDir "zheguang-sync"
if (Test-Path -LiteralPath $AppImageDir) {
    Remove-Item -LiteralPath $AppImageDir -Recurse -Force
}
New-Item -ItemType Directory -Path $StagingDir -Force | Out-Null

Write-Host "Packaging $($MainJar.Name) from $InputDir using $JPackageExe ..."
& $JPackageExe `
    --type app-image `
    --name zheguang-sync `
    --input $InputDir `
    --main-jar $MainJar.Name `
    --main-class dev.yunluo.zheguang.desktop.MainKt `
    --add-modules "java.base,java.desktop,java.logging,java.net.http,java.xml,jdk.crypto.ec" `
    --win-console `
    --java-options "-Dfile.encoding=UTF-8" `
    --java-options "-Dstdout.encoding=UTF-8" `
    --java-options "-Dstderr.encoding=UTF-8" `
    --dest $StagingDir

if ($LASTEXITCODE -ne 0) {
    throw "jpackage failed with exit code $LASTEXITCODE"
}

$BuiltExe = Join-Path $AppImageDir "zheguang-sync.exe"
if (-not (Test-Path -LiteralPath $BuiltExe)) {
    throw "Expected output not found: $BuiltExe"
}

if (-not $StageOnly) {
    New-Item -ItemType Directory -Path $DestDir -Force | Out-Null
    foreach ($sub in @("app", "runtime")) {
        $dstSub = Join-Path $DestDir $sub
        if (Test-Path -LiteralPath $dstSub) {
            Remove-Item -LiteralPath $dstSub -Recurse -Force
        }
        Copy-Item -LiteralPath (Join-Path $AppImageDir $sub) -Destination $dstSub -Recurse -Force
    }
    Copy-Item -LiteralPath $BuiltExe -Destination (Join-Path $DestDir "zheguang-sync.exe") -Force
    Write-Host "Deployed zheguang-sync.exe (+ app/, runtime/) to $DestDir"
} else {
    Write-Host "Staged zheguang-sync app-image at $AppImageDir"
}
