<#
.SYNOPSIS
Dump the Android view hierarchy with pixel bounds, optionally compare two dumps.

.DESCRIPTION
Runs `uiautomator dump`, pulls the XML, parses bounds="[l,t][r,b]" into px and
prints "resource-id | text | left/top/right/bottom | width/height".
With -Compare it diffs the fresh dump against an earlier XML, keyed by
resource-id plus occurrence.
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$Device,

    [string]$OutDir = "",

    [string]$Compare = ""
)

$ErrorActionPreference = "Stop"

function Get-AdbPath {
    # Prefer adb from PATH, fall back to the SDK location; never hardcode a machine path.
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $workDir = $env:ANDROID_HOME
    if (-not $workDir) { $workDir = $env:ANDROID_SDK_ROOT }
    if ($workDir) {
        $candidate = Join-Path $workDir "platform-tools\adb.exe"
        if (Test-Path -LiteralPath $candidate) { return $candidate }
    }
    throw "adb not found in PATH or ANDROID_HOME/ANDROID_SDK_ROOT"
}

function Read-Dump {
    param([string]$Path)
    [xml]$doc = Get-Content -LiteralPath $Path -Encoding UTF8
    $items = @()
    $counters = @{}
    foreach ($node in $doc.SelectNodes("//node")) {
        $id = $node.GetAttribute("resource-id")
        $text = $node.GetAttribute("text")
        $bounds = $node.GetAttribute("bounds")
        if ($bounds -notmatch '\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]') { continue }
        $l = [int]$Matches[1]; $t = [int]$Matches[2]
        $r = [int]$Matches[3]; $b = [int]$Matches[4]
        $idx = 0
        if ($counters.ContainsKey($id)) { $idx = $counters[$id] + 1 }
        $counters[$id] = $idx
        $items += [pscustomobject]@{
            Key  = "$id#$idx"
            Id   = $id
            Text = $text
            L    = $l; T = $t; R = $r; B = $b
            W    = $r - $l; H = $b - $t
        }
    }
    return $items
}

function Format-Item {
    param($Item)
    "{0} | {1} | {2}/{3}/{4}/{5} | {6}/{7}" -f $Item.Id, $Item.Text, $Item.L, $Item.T, $Item.R, $Item.B, $Item.W, $Item.H
}

$Adb = Get-AdbPath
if (-not $OutDir) {
    $OutDir = Join-Path (Split-Path -Parent $PSScriptRoot) "build\ui-dump"
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$localPath = Join-Path $OutDir ($Device.Replace(":", "_") + ".xml")

& $Adb -s $Device shell uiautomator dump /sdcard/window.xml | Out-Null
if ($LASTEXITCODE -ne 0) { throw "uiautomator dump failed ($LASTEXITCODE)" }
& $Adb -s $Device pull /sdcard/window.xml $localPath | Out-Null
if ($LASTEXITCODE -ne 0) { throw "adb pull failed ($LASTEXITCODE)" }

$current = Read-Dump -Path $localPath

if (-not $Compare) {
    $current | ForEach-Object { Format-Item $_ }
    Write-Output ""
    Write-Output ("dump: {0}" -f $localPath)
    return
}

$baseline = Read-Dump -Path $Compare
$baseMap = @{}
foreach ($item in $baseline) { $baseMap[$item.Key] = $item }
$currentMap = @{}
foreach ($item in $current) { $currentMap[$item.Key] = $item }

foreach ($item in $current) {
    if (-not $baseMap.ContainsKey($item.Key)) {
        "ADD  {0}" -f (Format-Item $item)
        continue
    }
    $old = $baseMap[$item.Key]
    if ($old.L -ne $item.L -or $old.T -ne $item.T -or $old.R -ne $item.R -or $old.B -ne $item.B) {
        "MOVE {0} {1}/{2}/{3}/{4} -> {5}/{6}/{7}/{8}" -f $item.Id, $old.L, $old.T, $old.R, $old.B, $item.L, $item.T, $item.R, $item.B
    }
    if ($old.Text -ne $item.Text) {
        "TEXT {0} '{1}' -> '{2}'" -f $item.Id, $old.Text, $item.Text
    }
}
foreach ($item in $baseline) {
    if (-not $currentMap.ContainsKey($item.Key)) {
        "DEL  {0}" -f (Format-Item $item)
    }
}
