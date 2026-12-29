# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later
# Build static /MT dependencies for ZheGuang Windows (zlib, glog, yaml-cpp, snappy, leveldb, marisa, opencc, librime + librime-octagram).

param(
    [string]$Prefix = "C:/deps",
    [string]$WorkDir = "",
    [string]$LibrimeVersion = "1.17.0",
    [string]$BoostVersion = "1.92.0",
    [string]$SnappyVersion = "1.2.2",
    [string]$ZlibVersion = "1.3.1",
    [string]$OrtVersion = "1.28.2",
    [string]$SherpaOnnxVersion = "1.13.8",
    [switch]$BuildSherpaFromSource,
    [switch]$EnableSherpaPluginEp,
    [string]$SherpaStageDir = ""
)

$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"

$KnownOrtMtArchiveSha256 = @{
    "1.28.2" = "CD7F757F7A38CE14238BC9198BEE197A9430B42EC3ECADEA3408DD2E832EB02E"
}

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$WantSherpaSource = $BuildSherpaFromSource -or $EnableSherpaPluginEp
$SherpaTargetPrefix = if ($SherpaStageDir) { $SherpaStageDir } else { $Prefix }

function Invoke-Checked {
    param([scriptblock]$Cmd)
    & $Cmd
    if ($LASTEXITCODE -ne 0) {
        throw "Command failed with exit code $LASTEXITCODE"
    }
}

function Get-OrtHeaderApiVersion {
    param([string]$HeaderPath)
    if (-not (Test-Path -LiteralPath $HeaderPath)) {
        return 0
    }
    $headerText = Get-Content -LiteralPath $HeaderPath -TotalCount 80 -ErrorAction SilentlyContinue | Out-String
    if ($headerText -match "#define\s+ORT_API_VERSION\s+(\d+)") {
        return [int]$Matches[1]
    }
    return 0
}

function Get-OrtDllMinorApiVersion {
    param([string]$DllPath)
    if (-not (Test-Path -LiteralPath $DllPath)) {
        return 0
    }
    try {
        $vi = (Get-Item -LiteralPath $DllPath).VersionInfo
        if ($vi.FileMajorPart -eq 1 -and $vi.FileMinorPart -gt 0) {
            return [int]$vi.FileMinorPart
        }
        if ($vi.ProductMajorPart -eq 1 -and $vi.ProductMinorPart -gt 0) {
            return [int]$vi.ProductMinorPart
        }
        if ($vi.FileVersion -match "^1\.(\d+)\.") {
            return [int]$Matches[1]
        }
        if ($vi.ProductVersion -match "^1\.(\d+)\.") {
            return [int]$Matches[1]
        }
    } catch {
        return 0
    }
    return 0
}

function Assert-OrtHeaderAndDllConsistent {
    param(
        [string]$HeaderPath,
        [string]$DllPath,
        [string]$ExpectedVersion
    )
    $headerApi = Get-OrtHeaderApiVersion -HeaderPath $HeaderPath
    $dllApi = Get-OrtDllMinorApiVersion -DllPath $DllPath
    if ($headerApi -le 0) {
        throw "Failed to parse ORT_API_VERSION from header: $HeaderPath"
    }
    if ($dllApi -le 0) {
        throw "Failed to read ONNX Runtime version from DLL: $DllPath"
    }
    if ($headerApi -ne $dllApi) {
        throw "ONNX Runtime header/DLL API version mismatch: header $HeaderPath has ORT_API_VERSION=$headerApi, but DLL $DllPath reports API minor=$dllApi."
    }
    if ($ExpectedVersion -match "^1\.(\d+)\.") {
        $expectedApi = [int]$Matches[1]
        if ($headerApi -ne $expectedApi) {
            throw "ONNX Runtime version mismatch: expected 1.$expectedApi.x ($ExpectedVersion), but found API version $headerApi."
        }
    }
}

function Assert-OrtArchiveSha256 {
    param(
        [string]$ArchivePath,
        [string]$Version
    )
    if (-not (Test-Path -LiteralPath $ArchivePath)) {
        throw "ONNX Runtime archive missing: $ArchivePath"
    }
    if ($KnownOrtMtArchiveSha256.ContainsKey($Version)) {
        $expected = $KnownOrtMtArchiveSha256[$Version].ToUpperInvariant()
        $actual = (Get-FileHash -LiteralPath $ArchivePath -Algorithm SHA256).Hash.ToUpperInvariant()
        if ($actual -ne $expected) {
            Remove-Item -Force -ErrorAction SilentlyContinue -LiteralPath $ArchivePath
            throw "SHA-256 mismatch for $ArchivePath (expected $expected, got $actual). Corrupt archive removed."
        }
    }
}

function Test-PeDllExport {
    param(
        [string]$DllPath,
        [string]$ExportName
    )
    if (-not (Test-Path -LiteralPath $DllPath)) {
        return $false
    }
    try {
        $bytes = [System.IO.File]::ReadAllBytes($DllPath)
        if ($bytes.Length -lt 0x40) { return $false }
        if ($bytes[0] -ne 0x4D -or $bytes[1] -ne 0x5A) { return $false }
        $peOff = [System.BitConverter]::ToInt32($bytes, 0x3C)
        if ($peOff -lt 0 -or ($peOff + 24) -gt $bytes.Length) { return $false }
        if ($bytes[$peOff] -ne 0x50 -or $bytes[$peOff + 1] -ne 0x45 -or $bytes[$peOff + 2] -ne 0 -or $bytes[$peOff + 3] -ne 0) {
            return $false
        }
        $numSections = [System.BitConverter]::ToUInt16($bytes, $peOff + 6)
        $optSize = [System.BitConverter]::ToUInt16($bytes, $peOff + 20)
        $optOff = $peOff + 24
        if (($optOff + $optSize) -gt $bytes.Length -or $optSize -lt 120) { return $false }
        $magic = [System.BitConverter]::ToUInt16($bytes, $optOff)
        $exportDirEntryOff = if ($magic -eq 0x20B) { $optOff + 112 } elseif ($magic -eq 0x10B) { $optOff + 96 } else { return $false }
        if (($exportDirEntryOff + 8) -gt $bytes.Length) { return $false }
        $exportRva = [System.BitConverter]::ToUInt32($bytes, $exportDirEntryOff)
        $exportSize = [System.BitConverter]::ToUInt32($bytes, $exportDirEntryOff + 4)
        if ($exportRva -eq 0 -or $exportSize -eq 0) { return $false }

        $secTableOff = $optOff + $optSize
        $sections = @()
        for ($s = 0; $s -lt $numSections; $s++) {
            $so = $secTableOff + ($s * 40)
            if (($so + 40) -gt $bytes.Length) { break }
            $vsize = [System.BitConverter]::ToUInt32($bytes, $so + 8)
            $va = [System.BitConverter]::ToUInt32($bytes, $so + 12)
            $rsize = [System.BitConverter]::ToUInt32($bytes, $so + 16)
            $rptr = [System.BitConverter]::ToUInt32($bytes, $so + 20)
            $span = if ($vsize -gt $rsize) { $vsize } else { $rsize }
            $sections += [pscustomobject]@{ VA = $va; Span = $span; RawPtr = $rptr; RawSize = $rsize }
        }

        $rvaToOff = {
            param([uint32]$rva)
            foreach ($sec in $sections) {
                if ($rva -ge $sec.VA -and $rva -lt ($sec.VA + $sec.Span)) {
                    $delta = $rva - $sec.VA
                    if ($delta -lt $sec.RawSize) {
                        return [int64]($sec.RawPtr + $delta)
                    }
                }
            }
            return -1
        }

        $expOff = & $rvaToOff $exportRva
        if ($expOff -lt 0 -or ($expOff + 40) -gt $bytes.Length) { return $false }
        $numNames = [System.BitConverter]::ToUInt32($bytes, $expOff + 24)
        $namesRva = [System.BitConverter]::ToUInt32($bytes, $expOff + 32)
        $namesOff = & $rvaToOff $namesRva
        if ($namesOff -lt 0 -or ($namesOff + ($numNames * 4)) -gt $bytes.Length) { return $false }

        for ($i = 0; $i -lt $numNames; $i++) {
            $nameRva = [System.BitConverter]::ToUInt32($bytes, $namesOff + ($i * 4))
            $nameOff = & $rvaToOff $nameRva
            if ($nameOff -lt 0 -or $nameOff -ge $bytes.Length) { continue }
            $end = $nameOff
            while ($end -lt $bytes.Length -and $bytes[$end] -ne 0) { $end++ }
            $name = [System.Text.Encoding]::ASCII.GetString($bytes, $nameOff, $end - $nameOff)
            if ($name -ceq $ExportName) {
                return $true
            }
        }
    } catch {
        return $false
    }
    return $false
}

function Get-SherpaPatchFiles {
    $patchDir = Join-Path $RepoRoot "engine-native\patches\sherpa-onnx"
    if (-not (Test-Path -LiteralPath $patchDir)) {
        return @()
    }
    return @(Get-ChildItem -LiteralPath $patchDir -Filter "*.patch" | Sort-Object Name)
}

function Get-SherpaPatchSetSha256 {
    param([object[]]$PatchFiles)
    if (-not $PatchFiles -or $PatchFiles.Count -eq 0) {
        return "none"
    }
    $sb = New-Object System.Text.StringBuilder
    foreach ($pf in $PatchFiles) {
        $h = (Get-FileHash -LiteralPath $pf.FullName -Algorithm SHA256).Hash.ToUpperInvariant()
        [void]$sb.Append($pf.Name).Append("=").Append($h).Append("`n")
    }
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $hashBytes = $sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($sb.ToString()))
        return ([System.BitConverter]::ToString($hashBytes) -replace "-", "").ToUpperInvariant()
    } finally {
        $sha.Dispose()
    }
}

function Get-ExpectedSherpaStamp {
    param(
        [string]$Version,
        [string]$OrtVer,
        [bool]$PluginEp,
        [string]$PatchSha256
    )
    $pluginFlag = if ($PluginEp) { "1" } else { "0" }
    return "version=$Version`nort_version=$OrtVer`nplugin_ep=$pluginFlag`npatch_sha256=$PatchSha256`n"
}

# Remove legacy temporary sherpa-onnx build/FetchContent folders left inside $Prefix by older runs.
foreach ($staleDir in @("$Prefix\_sb", "$Prefix\_sfc")) {
    if (Test-Path -LiteralPath $staleDir) {
        Write-Host "== Cleaning legacy temp directory $staleDir =="
        Remove-Item -Recurse -Force -ErrorAction SilentlyContinue -LiteralPath $staleDir
    }
}

$SherpaPatchFiles = if ($EnableSherpaPluginEp) { Get-SherpaPatchFiles } else { @() }
if ($EnableSherpaPluginEp -and $SherpaPatchFiles.Count -eq 0) {
    throw "-EnableSherpaPluginEp requested, but no *.patch files exist under engine-native\patches\sherpa-onnx"
}
$SherpaPatchHash = if ($EnableSherpaPluginEp) { Get-SherpaPatchSetSha256 -PatchFiles $SherpaPatchFiles } else { "none" }
$ExpectedSherpaStamp = Get-ExpectedSherpaStamp -Version $SherpaOnnxVersion -OrtVer $OrtVersion -PluginEp ([bool]$EnableSherpaPluginEp) -PatchSha256 $SherpaPatchHash
$SherpaStampPath = Join-Path $SherpaTargetPrefix ".sherpa-plugin-ep.stamp"

$RequiredLibs = @(
    "zlibstatic.lib",
    "glog.lib",
    "yaml-cpp.lib",
    "snappy.lib",
    "leveldb.lib",
    "marisa.lib",
    "opencc.lib"
)
$AllCached = ($RequiredLibs | ForEach-Object { Test-Path "$Prefix\lib\$_" } | Where-Object { -not $_ }).Count -eq 0
$HasRime = (Test-Path "$Prefix\lib\rime.lib") -or (Test-Path "$Prefix\lib\librime.lib")

$OrtHeaderPath = "$Prefix\include\onnxruntime_c_api.h"
$OrtDllPath = "$Prefix\bin\onnxruntime.dll"
$ExpectedOrtApi = 0
if ($OrtVersion -match "^1\.(\d+)\.") {
    $ExpectedOrtApi = [int]$Matches[1]
}
$HeaderOrtApi = Get-OrtHeaderApiVersion -HeaderPath $OrtHeaderPath
$DllOrtApi = Get-OrtDllMinorApiVersion -DllPath $OrtDllPath
$HasOrt = ($HeaderOrtApi -gt 0) -and ($DllOrtApi -eq $HeaderOrtApi) -and (($ExpectedOrtApi -eq 0) -or ($HeaderOrtApi -eq $ExpectedOrtApi))

$SherpaDllPath = "$SherpaTargetPrefix\bin\sherpa-onnx-c-api.dll"
$SherpaOrtDllPath = "$SherpaTargetPrefix\bin\onnxruntime.dll"
$SherpaFilesPresent = (Test-Path "$SherpaTargetPrefix\include\sherpa-onnx\c-api\c-api.h") -and
                      (Test-Path "$SherpaTargetPrefix\lib\sherpa-onnx-c-api.lib") -and
                      (Test-Path $SherpaDllPath) -and
                      (Test-Path $SherpaOrtDllPath)
$SherpaOrtApi = Get-OrtDllMinorApiVersion -DllPath $SherpaOrtDllPath
$SherpaOrtMatches = ($SherpaOrtApi -gt 0) -and (($ExpectedOrtApi -eq 0) -or ($SherpaOrtApi -eq $ExpectedOrtApi)) -and (($HeaderOrtApi -eq 0) -or ($SherpaOrtApi -eq $HeaderOrtApi))

$HasSherpa = $false
if ($SherpaFilesPresent -and $SherpaOrtMatches) {
    if ($EnableSherpaPluginEp) {
        $hasExport = Test-PeDllExport -DllPath $SherpaDllPath -ExportName "SherpaOnnxHasPluginEpV2"
        $stampMatches = $false
        if (Test-Path -LiteralPath $SherpaStampPath) {
            $actualStamp = ([System.IO.File]::ReadAllText($SherpaStampPath)) -replace "`r`n", "`n"
            $stampMatches = ($actualStamp -ceq $ExpectedSherpaStamp)
        }
        $HasSherpa = $hasExport -and $stampMatches
    } elseif ($BuildSherpaFromSource) {
        $hasExport = Test-PeDllExport -DllPath $SherpaDllPath -ExportName "SherpaOnnxHasPluginEpV2"
        $stampMatches = $false
        if (Test-Path -LiteralPath $SherpaStampPath) {
            $actualStamp = ([System.IO.File]::ReadAllText($SherpaStampPath)) -replace "`r`n", "`n"
            $stampMatches = ($actualStamp -ceq $ExpectedSherpaStamp)
        }
        $HasSherpa = (-not $hasExport) -and $stampMatches
    } else {
        $HasSherpa = $true
    }
}

if ($AllCached -and $HasRime -and $HasOrt -and $HasSherpa) {
    $modeLabel = if ($EnableSherpaPluginEp) { " + sherpa-onnx v$SherpaOnnxVersion (Plugin EP v2)" } elseif ($BuildSherpaFromSource) { " + sherpa-onnx v$SherpaOnnxVersion (source unpatched)" } else { " + sherpa-onnx" }
    Write-Host "== Windows static /MT dependencies + ONNX Runtime $OrtVersion$modeLabel already cached at $SherpaTargetPrefix =="
    exit 0
}

if (-not $WorkDir) {
    $WorkDir = Join-Path $RepoRoot "windows\build\deps-work"
}
$SrcDir = Join-Path $WorkDir "src"
$BuildDir = Join-Path $WorkDir "build"

New-Item -ItemType Directory -Force -Path $SrcDir, $BuildDir, "$Prefix\include", "$Prefix\lib", "$Prefix\bin" | Out-Null

# 1. Fetch sources & build static C++ deps (skipped if already cached)
if (-not ($AllCached -and $HasRime)) {
if (-not (Test-Path "$SrcDir\zlib")) {
    Write-Host "== Cloning zlib $ZlibVersion =="
    Invoke-Checked { git clone --depth 1 --branch "v$ZlibVersion" https://github.com/madler/zlib.git "$SrcDir\zlib" }
}
if (-not (Test-Path "$SrcDir\librime")) {
    Write-Host "== Cloning librime $LibrimeVersion =="
    Invoke-Checked { git clone --depth 1 --branch $LibrimeVersion --recurse-submodules --shallow-submodules https://github.com/rime/librime.git "$SrcDir\librime" }
}
if (-not (Test-Path "$SrcDir\librime\plugins\librime-octagram")) {
    Write-Host "== Cloning librime-octagram =="
    Invoke-Checked { git clone --depth 1 https://github.com/lotem/librime-octagram.git "$SrcDir\librime\plugins\librime-octagram" }
}
if (-not (Test-Path "$SrcDir\snappy")) {
    Write-Host "== Cloning snappy $SnappyVersion =="
    Invoke-Checked { git clone --depth 1 --branch $SnappyVersion https://github.com/google/snappy.git "$SrcDir\snappy" }
}
$BoostSrc = "$SrcDir\boost-$BoostVersion"
if (-not (Test-Path $BoostSrc)) {
    $Archive = "$SrcDir\boost-$BoostVersion-cmake.tar.xz"
    $BoostUrl = "https://github.com/boostorg/boost/releases/download/boost-$BoostVersion/boost-$BoostVersion-cmake.tar.xz"
    if (-not (Test-Path $Archive)) {
        Write-Host "== Downloading Boost $BoostVersion headers =="
        Invoke-Checked { curl.exe -fSL --retry 3 --retry-delay 5 --connect-timeout 30 --max-time 600 -o $Archive $BoostUrl }
    }
    Write-Host "== Extracting Boost $BoostVersion headers =="
    Push-Location $SrcDir
    try {
        Invoke-Checked { cmake -E tar xf $Archive }
    } finally {
        Pop-Location
    }
}

# Apply engine-native librime patches
$PatchDir = Join-Path $RepoRoot "engine-native\patches"
if (Test-Path $PatchDir) {
    Get-ChildItem -Path $PatchDir -Filter "*.patch" | Sort-Object Name | ForEach-Object {
        $patchFile = $_.FullName
        $prevEap = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        git -C "$SrcDir\librime" apply --reverse --check $patchFile 2>$null | Out-Null
        $alreadyApplied = ($LASTEXITCODE -eq 0)
        $ErrorActionPreference = $prevEap
        if (-not $alreadyApplied) {
            $prevEap = $ErrorActionPreference
            $ErrorActionPreference = "Continue"
            git -C "$SrcDir\librime" apply --check $patchFile 2>$null | Out-Null
            $canApply = ($LASTEXITCODE -eq 0)
            $ErrorActionPreference = $prevEap
            if (-not $canApply) {
                throw "librime patch $($_.Name) failed git apply --check"
            }
            Write-Host "== Applying patch $($_.Name) =="
            Invoke-Checked { git -C "$SrcDir\librime" apply $patchFile }
        }
    }
}

# Prepare merged Boost header directory
$BoostInc = Join-Path $WorkDir "boost-include"
if (-not (Test-Path "$BoostInc\.complete")) {
    Write-Host "== Preparing Boost headers =="
    New-Item -ItemType Directory -Force -Path $BoostInc | Out-Null
    Get-ChildItem -Path "$BoostSrc\libs" -Directory | ForEach-Object {
        $inc = Join-Path $_.FullName "include"
        if (Test-Path $inc) {
            Copy-Item -Path "$inc\*" -Destination $BoostInc -Recurse -Force
        }
    }
    New-Item -ItemType File -Force -Path "$BoostInc\.complete" | Out-Null
}

function Build-Dep {
    param(
        [string]$Name,
        [string]$Source,
        [string[]]$ExtraArgs = @()
    )
    $bdir = Join-Path $BuildDir $Name
    Write-Host "== Windows (x64 /MT): $Name =="
    $cmakeArgs = @(
        "-S", $Source,
        "-B", $bdir,
        "-G", "Visual Studio 17 2022",
        "-A", "x64",
        "-DCMAKE_POLICY_DEFAULT_CMP0091=NEW",
        "-DCMAKE_MSVC_RUNTIME_LIBRARY=MultiThreaded",
        "-DCMAKE_INSTALL_PREFIX=$Prefix",
        "-DCMAKE_PREFIX_PATH=$Prefix",
        "-DCMAKE_INCLUDE_PATH=$Prefix/include",
        "-DCMAKE_LIBRARY_PATH=$Prefix/lib",
        "-DCMAKE_CXX_STANDARD_INCLUDE_DIRECTORIES=$Prefix/include",
        "-DCMAKE_C_STANDARD_INCLUDE_DIRECTORIES=$Prefix/include",
        "-DCMAKE_EXE_LINKER_FLAGS_INIT=/LIBPATH:$Prefix/lib",
        "-DCMAKE_SHARED_LINKER_FLAGS_INIT=/LIBPATH:$Prefix/lib"
    ) + $ExtraArgs
    Invoke-Checked { cmake @cmakeArgs }
    Invoke-Checked { cmake --build $bdir --config Release --target install --parallel }
}

if (-not (Test-Path "$Prefix\lib\zlibstatic.lib")) {
    Build-Dep "zlib" "$SrcDir\zlib" @(
        "-DZLIB_BUILD_EXAMPLES=OFF",
        "-DBUILD_SHARED_LIBS=OFF"
    )
    Remove-Item -Force -ErrorAction SilentlyContinue "$Prefix\lib\zlib.lib", "$Prefix\bin\zlib.dll"
}
if (-not (Test-Path "$Prefix\lib\glog.lib")) {
    Build-Dep "glog" "$SrcDir\librime\deps\glog" @(
        "-DBUILD_SHARED_LIBS=OFF",
        "-DBUILD_TESTING=OFF",
        "-DWITH_GFLAGS=OFF",
        "-DWITH_UNWIND=OFF"
    )
}
if (-not (Test-Path "$Prefix\lib\yaml-cpp.lib")) {
    Build-Dep "yaml-cpp" "$SrcDir\librime\deps\yaml-cpp" @(
        "-DBUILD_SHARED_LIBS=OFF",
        "-DMSVC_SHARED_RT=OFF",
        "-DYAML_MSVC_SHARED_RT=OFF",
        "-DYAML_CPP_BUILD_TESTS=OFF",
        "-DYAML_CPP_BUILD_TOOLS=OFF",
        "-DYAML_CPP_BUILD_CONTRIB=OFF",
        "-DYAML_CPP_DISABLE_UNINSTALL=ON"
    )
}
if (-not (Test-Path "$Prefix\lib\snappy.lib")) {
    Build-Dep "snappy" "$SrcDir\snappy" @(
        "-DBUILD_SHARED_LIBS=OFF",
        "-DSNAPPY_BUILD_TESTS=OFF",
        "-DSNAPPY_BUILD_BENCHMARKS=OFF"
    )
}
if (-not (Test-Path "$Prefix\lib\leveldb.lib")) {
    Build-Dep "leveldb" "$SrcDir\librime\deps\leveldb" @(
        "-DBUILD_SHARED_LIBS=OFF",
        "-DLEVELDB_BUILD_TESTS=OFF",
        "-DLEVELDB_BUILD_BENCHMARKS=OFF",
        "-DHAVE_SNAPPY=ON"
    )
}
if (-not (Test-Path "$Prefix\lib\marisa.lib")) {
    Build-Dep "marisa" "$SrcDir\librime\deps\marisa-trie" @(
        "-DBUILD_SHARED_LIBS=OFF",
        "-DBUILD_TESTING=OFF",
        "-DENABLE_TOOLS=OFF"
    )
}
if (-not (Test-Path "$Prefix\lib\opencc.lib")) {
    $pyExe = (Get-Command python -ErrorAction SilentlyContinue).Source
    $openccArgs = @(
        "-DCMAKE_CXX_STANDARD=17",
        "-DCMAKE_CXX_STANDARD_REQUIRED=ON",
        "-DBUILD_SHARED_LIBS=OFF",
        "-DENABLE_GTEST=OFF",
        "-DENABLE_BENCHMARK=OFF",
        "-DUSE_SYSTEM_MARISA=ON",
        "-DLIBMARISA=$Prefix/lib/marisa.lib"
    )
    if ($pyExe) {
        $openccArgs += "-DPYTHON_EXECUTABLE=$pyExe"
    }
    Build-Dep "opencc" "$SrcDir\librime\deps\opencc" $openccArgs
}
if (-not ((Test-Path "$Prefix\lib\rime.lib") -or (Test-Path "$Prefix\lib\librime.lib"))) {
    Build-Dep "librime" "$SrcDir\librime" @(
        "-DBoost_NO_BOOST_CMAKE=ON",
        "-DBoost_NO_SYSTEM_PATHS=ON",
        "-DBOOST_ROOT=$BoostInc",
        "-DBoost_INCLUDE_DIR=$BoostInc",
        "-DBUILD_SHARED_LIBS=OFF",
        "-DBUILD_STATIC=ON",
        "-DBUILD_TEST=OFF",
        "-DBUILD_MERGED_PLUGINS=ON",
        "-DBUILD_TOOLS=OFF",
        "-DENABLE_LOGGING=ON",
        "-DENABLE_THREADING=ON"
    )
}
} # end if (-not ($AllCached -and $HasRime))

$OrtMtArchiveName = "onnxruntime-win-x64-MT-Release-$OrtVersion.tar.bz2"
$OrtMtArchive = "$SrcDir\$OrtMtArchiveName"
if (-not $HasOrt) {
    $OrtMtExtract = "$SrcDir\onnxruntime-win-x64-MT-Release-$OrtVersion"
    $OrtMtUrl = "https://github.com/csukuangfj/onnxruntime-libs/releases/download/v$OrtVersion/$OrtMtArchiveName"
    if (-not (Test-Path $OrtMtArchive)) {
        Write-Host "== Downloading ONNX Runtime $OrtVersion (win-x64 /MT headers + runtime) =="
        Invoke-Checked { curl.exe -fSL --retry 3 --retry-delay 5 --connect-timeout 30 --max-time 600 -o $OrtMtArchive $OrtMtUrl }
    }
    Assert-OrtArchiveSha256 -ArchivePath $OrtMtArchive -Version $OrtVersion
    if (-not (Test-Path "$OrtMtExtract\include\onnxruntime_c_api.h")) {
        Write-Host "== Extracting ONNX Runtime $OrtVersion =="
        Push-Location $SrcDir
        try {
            Invoke-Checked { cmake -E tar xf $OrtMtArchive }
        } finally {
            Pop-Location
        }
    }
    Copy-Item -Path "$OrtMtExtract\include\*.h" -Destination "$Prefix\include\" -Force
    Copy-Item -Path "$OrtMtExtract\lib\onnxruntime.dll" -Destination "$Prefix\bin\onnxruntime.dll" -Force
    if (Test-Path "$OrtMtExtract\lib\onnxruntime.lib") {
        Copy-Item -Path "$OrtMtExtract\lib\onnxruntime.lib" -Destination "$Prefix\lib\onnxruntime.lib" -Force
    }
    Assert-OrtHeaderAndDllConsistent -HeaderPath $OrtHeaderPath -DllPath $OrtDllPath -ExpectedVersion $OrtVersion
}

if ($WantSherpaSource -and -not $HasSherpa) {
    $SherpaSrc = "$SrcDir\sherpa-onnx"
    $ExpectedSherpaTag = "v$SherpaOnnxVersion"
    if (-not (Test-Path "$SherpaSrc\.git")) {
        Write-Host "== Cloning sherpa-onnx $ExpectedSherpaTag =="
        Invoke-Checked { git clone --depth 1 --branch $ExpectedSherpaTag https://github.com/k2-fsa/sherpa-onnx.git $SherpaSrc }
    } else {
        $prevEap = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        $currentTag = (git -C $SherpaSrc describe --tags --exact-match HEAD 2>$null)
        $tagExit = $LASTEXITCODE
        $ErrorActionPreference = $prevEap
        if ($tagExit -ne 0 -or ($currentTag -ne $ExpectedSherpaTag)) {
            Write-Host "== Updating sherpa-onnx checkout to $ExpectedSherpaTag (was: '$currentTag') =="
            Invoke-Checked { git -C $SherpaSrc fetch --depth 1 origin "refs/tags/${ExpectedSherpaTag}:refs/tags/${ExpectedSherpaTag}" }
            Invoke-Checked { git -C $SherpaSrc checkout --force $ExpectedSherpaTag }
            Invoke-Checked { git -C $SherpaSrc clean -fd }
        }
    }

    # Verify sherpa-onnx's pinned win-x64 ORT version matches $OrtVersion to avoid header/DLL ABI drift.
    $sherpaOrtCmake = Join-Path $SherpaSrc "cmake\onnxruntime-win-x64.cmake"
    if (Test-Path -LiteralPath $sherpaOrtCmake) {
        $cmakeText = [System.IO.File]::ReadAllText($sherpaOrtCmake)
        if ($cmakeText -match "onnxruntime-win-x64-\$\{onnxruntime_crt\}-\$\{CMAKE_BUILD_TYPE\}-(\d+\.\d+\.\d+)\.tar\.bz2") {
            $sherpaPinnedOrt = $Matches[1]
            if ($sherpaPinnedOrt -ne $OrtVersion) {
                throw "OrtVersion ($OrtVersion) does not match sherpa-onnx $ExpectedSherpaTag pinned win-x64 ORT version ($sherpaPinnedOrt) in $sherpaOrtCmake."
            }
        }
    }

    if ($EnableSherpaPluginEp) {
        $allAlreadyApplied = $true
        foreach ($pf in $SherpaPatchFiles) {
            $prevEap = $ErrorActionPreference
            $ErrorActionPreference = "Continue"
            git -C $SherpaSrc apply --reverse --check $pf.FullName 2>$null | Out-Null
            $revOk = ($LASTEXITCODE -eq 0)
            $ErrorActionPreference = $prevEap
            if (-not $revOk) {
                $allAlreadyApplied = $false
                break
            }
        }

        if ($allAlreadyApplied) {
            Write-Host "== sherpa-onnx Plugin EP v2 patch set already applied to $ExpectedSherpaTag =="
        } else {
            $dirty = git -C $SherpaSrc status --porcelain
            if ($dirty) {
                Write-Host "== Resetting modified sherpa-onnx working tree to pristine $ExpectedSherpaTag before applying patches =="
                Invoke-Checked { git -C $SherpaSrc reset --hard HEAD }
                Invoke-Checked { git -C $SherpaSrc clean -fd }
            }
            foreach ($pf in $SherpaPatchFiles) {
                $patchFile = $pf.FullName
                $prevEap = $ErrorActionPreference
                $ErrorActionPreference = "Continue"
                git -C $SherpaSrc apply --reverse --check $patchFile 2>$null | Out-Null
                $alreadyApplied = ($LASTEXITCODE -eq 0)
                $ErrorActionPreference = $prevEap
                if ($alreadyApplied) {
                    continue
                }
                $prevEap = $ErrorActionPreference
                $ErrorActionPreference = "Continue"
                git -C $SherpaSrc apply --check $patchFile 2>&1 | Out-Host
                $canApply = ($LASTEXITCODE -eq 0)
                $ErrorActionPreference = $prevEap
                if (-not $canApply) {
                    throw "sherpa-onnx patch $($pf.Name) failed git apply --check against $ExpectedSherpaTag"
                }
                Write-Host "== Applying sherpa-onnx patch $($pf.Name) =="
                Invoke-Checked { git -C $SherpaSrc apply $patchFile }
            }
        }
    } else {
        # Plain -BuildSherpaFromSource (without -EnableSherpaPluginEp) must build cleanly unpatched.
        $dirty = git -C $SherpaSrc status --porcelain
        if ($dirty) {
            Write-Host "== Resetting sherpa-onnx working tree to unpatched $ExpectedSherpaTag =="
            Invoke-Checked { git -C $SherpaSrc reset --hard HEAD }
            Invoke-Checked { git -C $SherpaSrc clean -fd }
        }
    }

    # Keep short build/FetchContent temp directories OUTSIDE $Prefix so $Prefix stays clean
    # while remaining well below Windows MSBuild MAX_PATH (260 chars).
    $TempBase = if ($env:TEMP -and $env:TEMP.Length -le 80) { $env:TEMP } else { "$($env:SystemDrive)\zg-tmp" }
    $SherpaBuildDir = Join-Path $TempBase "zg-sherpa-b"
    $SherpaFcDir = Join-Path $TempBase "zg-sherpa-fc"
    New-Item -ItemType Directory -Force -Path $SherpaBuildDir, $SherpaFcDir, "$SherpaTargetPrefix\include\sherpa-onnx\c-api", "$SherpaTargetPrefix\lib", "$SherpaTargetPrefix\bin" | Out-Null

    # Reuse already-downloaded /MT ORT archive inside build dir so sherpa-onnx CMake picks it up offline.
    if (-not (Test-Path $OrtMtArchive)) {
        $OrtMtUrl = "https://github.com/csukuangfj/onnxruntime-libs/releases/download/v$OrtVersion/$OrtMtArchiveName"
        Write-Host "== Downloading ONNX Runtime $OrtVersion for sherpa-onnx build =="
        Invoke-Checked { curl.exe -fSL --retry 3 --retry-delay 5 --connect-timeout 30 --max-time 600 -o $OrtMtArchive $OrtMtUrl }
    }
    Assert-OrtArchiveSha256 -ArchivePath $OrtMtArchive -Version $OrtVersion
    Copy-Item -Path $OrtMtArchive -Destination (Join-Path $SherpaBuildDir $OrtMtArchiveName) -Force

    $buildLabel = if ($EnableSherpaPluginEp) { "Plugin EP v2" } else { "unpatched" }
    Write-Host "== Building sherpa-onnx $ExpectedSherpaTag (/MT shared C API, $buildLabel) in $SherpaBuildDir =="
    $sherpaCmakeArgs = @(
        "-S", $SherpaSrc,
        "-B", $SherpaBuildDir,
        "-G", "Visual Studio 17 2022",
        "-A", "x64",
        "-DFETCHCONTENT_BASE_DIR=$SherpaFcDir",
        "-DCMAKE_BUILD_TYPE=Release",
        "-DBUILD_SHARED_LIBS=ON",
        "-DSHERPA_ONNX_USE_STATIC_CRT=ON",
        "-DSHERPA_ONNX_ENABLE_C_API=ON",
        "-DSHERPA_ONNX_ENABLE_TTS=OFF",
        "-DSHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION=OFF",
        "-DSHERPA_ONNX_ENABLE_BINARY=OFF",
        "-DSHERPA_ONNX_BUILD_C_API_EXAMPLES=OFF",
        "-DSHERPA_ONNX_ENABLE_PORTAUDIO=OFF",
        "-DSHERPA_ONNX_ENABLE_WEBSOCKET=OFF",
        "-DSHERPA_ONNX_ENABLE_PYTHON=OFF",
        "-DSHERPA_ONNX_ENABLE_TESTS=OFF"
    )
    Invoke-Checked { cmake @sherpaCmakeArgs }
    Invoke-Checked { cmake --build $SherpaBuildDir --config Release --target sherpa-onnx-c-api --parallel }

    # Stage C API artifacts directly (cmake --install also expects optional cxx-api target).
    Copy-Item -Path "$SherpaSrc\sherpa-onnx\c-api\c-api.h" -Destination "$SherpaTargetPrefix\include\sherpa-onnx\c-api\c-api.h" -Force
    Copy-Item -Path "$SherpaBuildDir\lib\Release\sherpa-onnx-c-api.lib" -Destination "$SherpaTargetPrefix\lib\sherpa-onnx-c-api.lib" -Force
    Copy-Item -Path "$SherpaBuildDir\bin\Release\sherpa-onnx-c-api.dll" -Destination "$SherpaTargetPrefix\bin\sherpa-onnx-c-api.dll" -Force
    if (Test-Path "$SherpaBuildDir\bin\Release\onnxruntime.dll") {
        Copy-Item -Path "$SherpaBuildDir\bin\Release\onnxruntime.dll" -Destination "$SherpaTargetPrefix\bin\onnxruntime.dll" -Force
    } elseif (Test-Path "$Prefix\bin\onnxruntime.dll") {
        Copy-Item -Path "$Prefix\bin\onnxruntime.dll" -Destination "$SherpaTargetPrefix\bin\onnxruntime.dll" -Force
    }

    $hasPluginExport = Test-PeDllExport -DllPath "$SherpaTargetPrefix\bin\sherpa-onnx-c-api.dll" -ExportName "SherpaOnnxHasPluginEpV2"
    if ($EnableSherpaPluginEp -and -not $hasPluginExport) {
        throw "Built $SherpaTargetPrefix\bin\sherpa-onnx-c-api.dll does NOT export SherpaOnnxHasPluginEpV2!"
    }
    if ((-not $EnableSherpaPluginEp) -and $hasPluginExport) {
        throw "Unpatched build $SherpaTargetPrefix\bin\sherpa-onnx-c-api.dll unexpectedly exports SherpaOnnxHasPluginEpV2!"
    }
    Assert-OrtHeaderAndDllConsistent -HeaderPath $OrtHeaderPath -DllPath "$SherpaTargetPrefix\bin\onnxruntime.dll" -ExpectedVersion $OrtVersion
    [System.IO.File]::WriteAllText($SherpaStampPath, $ExpectedSherpaStamp, [System.Text.UTF8Encoding]::new($false))
} elseif (-not $HasSherpa) {
    $SherpaArchiveName = "sherpa-onnx-v$SherpaOnnxVersion-win-x64-shared-MT-Release-no-tts-lib.tar.bz2"
    $SherpaArchive = "$SrcDir\$SherpaArchiveName"
    $SherpaExtract = "$SrcDir\sherpa-onnx-v$SherpaOnnxVersion-win-x64-shared-MT-Release-no-tts-lib"
    $SherpaUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$SherpaOnnxVersion/$SherpaArchiveName"
    $SherpaHeaderUrl = "https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/v$SherpaOnnxVersion/sherpa-onnx/c-api/c-api.h"
    $SherpaHeaderCache = "$SrcDir\sherpa-onnx-c-api-v$SherpaOnnxVersion.h"
    if (-not (Test-Path $SherpaArchive)) {
        Write-Host "== Downloading sherpa-onnx $SherpaOnnxVersion (win-x64 /MT shared C API) =="
        Invoke-Checked { curl.exe -fSL --retry 3 --retry-delay 5 --connect-timeout 30 --max-time 600 -o $SherpaArchive $SherpaUrl }
    }
    if (-not (Test-Path $SherpaHeaderCache)) {
        Write-Host "== Downloading sherpa-onnx $SherpaOnnxVersion c-api.h =="
        Invoke-Checked { curl.exe -fSL --retry 3 --retry-delay 5 --connect-timeout 30 --max-time 120 -o $SherpaHeaderCache $SherpaHeaderUrl }
    }
    if (-not (Test-Path "$SherpaExtract\lib\sherpa-onnx-c-api.dll")) {
        Write-Host "== Extracting sherpa-onnx $SherpaOnnxVersion =="
        Push-Location $SrcDir
        try {
            Invoke-Checked { cmake -E tar xf $SherpaArchive }
        } finally {
            Pop-Location
        }
    }
    New-Item -ItemType Directory -Force -Path "$SherpaTargetPrefix\include\sherpa-onnx\c-api", "$SherpaTargetPrefix\lib", "$SherpaTargetPrefix\bin" | Out-Null
    Copy-Item -Path $SherpaHeaderCache -Destination "$SherpaTargetPrefix\include\sherpa-onnx\c-api\c-api.h" -Force
    Copy-Item -Path "$SherpaExtract\lib\sherpa-onnx-c-api.lib" -Destination "$SherpaTargetPrefix\lib\sherpa-onnx-c-api.lib" -Force
    Copy-Item -Path "$SherpaExtract\lib\sherpa-onnx-c-api.dll" -Destination "$SherpaTargetPrefix\bin\sherpa-onnx-c-api.dll" -Force
    # Keep a single unified /MT onnxruntime.dll compatible with ORT API versions 1..28.
    Copy-Item -Path "$SherpaExtract\lib\onnxruntime.dll" -Destination "$SherpaTargetPrefix\bin\onnxruntime.dll" -Force
    Remove-Item -Force -ErrorAction SilentlyContinue -LiteralPath $SherpaStampPath
    Assert-OrtHeaderAndDllConsistent -HeaderPath $OrtHeaderPath -DllPath "$SherpaTargetPrefix\bin\onnxruntime.dll" -ExpectedVersion $OrtVersion
}

Write-Host "== Windows static /MT dependencies + ONNX Runtime $OrtVersion + sherpa-onnx ready at $SherpaTargetPrefix =="
