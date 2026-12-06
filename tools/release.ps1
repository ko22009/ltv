param(
    [string]$Version = "1.0.0"
)

# Builds the release APK and puts it into dist under its release name with a checksum.
# The version also stands in app/build.gradle.kts (versionName, versionCode): bump it there first.
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot

# The APK file and the version inside it come from different places: a mismatch would publish a wrongly
# named build, so -Version has to match versionName before the long build starts
$buildFile = Join-Path $root "app\build.gradle.kts"
$gradleText = [IO.File]::ReadAllText($buildFile, [Text.Encoding]::UTF8)
if ($gradleText -notmatch '(?m)^\s*versionName\s*=\s*"([^"]+)"') { throw "versionName not found in $buildFile" }
$gradleVersion = $Matches[1]
if ($Version -ne $gradleVersion) { throw "-Version $Version does not match versionName $gradleVersion in app\build.gradle.kts" }

if (-not $env:JAVA_HOME) { throw "set JAVA_HOME to a JDK 17 folder (docs/workflow.md)" }
if (-not (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME "bin\java.exe"))) { throw "JAVA_HOME does not look like a JDK: $env:JAVA_HOME" }

# Gradle writes warnings to stderr; with Stop that would abort the script, so the build runs with Continue
$ErrorActionPreference = "Continue"
& "$root\gradlew.bat" -p $root assembleRelease
$code = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($code -ne 0) { throw "gradle failed: $code" }

$dist = Join-Path $root "dist"
New-Item -ItemType Directory -Force -Path $dist | Out-Null
$from = Join-Path $root "app\build\outputs\apk\release\app-release.apk"
if (-not (Test-Path -LiteralPath $from)) { throw "missing $from" }
$to = Join-Path $dist "LazyTV-$Version.apk"
Copy-Item -LiteralPath $from -Destination $to -Force
$sum = "{0}  {1}" -f (Get-FileHash -LiteralPath $to -Algorithm SHA256).Hash.ToLower(), (Split-Path -Leaf $to)
Set-Content -LiteralPath (Join-Path $dist "SHA256SUMS.txt") -Value $sum -Encoding ASCII

$size = [math]::Round((Get-Item -LiteralPath $to).Length / 1MB, 2)
Write-Output "$to ($size MB)"
Write-Output $sum
Write-Output "next: edit dist\release-notes.md, commit and push, then .\tools\publish-release.ps1 -Version $Version"
