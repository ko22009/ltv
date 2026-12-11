# Review input check: the executor runs it before asking for a review and attaches the output.
# The hygiene checks are read-only and print a short report; they exit 1 only on real findings.
# When app code changed it also runs testDebugUnitTest, so a broken heuristic fails before the review;
# a docs-only change stays fast. The tests write only the ignored build output, not the reviewed tree.
#
# Why: a real device address once reached docs/workflow.md, and a review of a tree where
# code is committed but docs are not sees only half of the change. The documented example address
# 192.168.1.10 is allowed on purpose: it is a UI hint in Settings.kt and TorrentsActivity.kt, not a device.
# Messages are ASCII, so the file needs no BOM on Windows PowerShell 5.1.

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$script:failures = 0
$script:warnings = 0

# git prints UTF-8; the OEM console codepage would mangle Cyrillic paths and matched lines.
try { [Console]::OutputEncoding = [Text.Encoding]::UTF8 } catch { }

$ipPattern = '(?<![\d.])(?:192\.168\.\d{1,3}\.\d{1,3}|10\.\d{1,3}\.\d{1,3}\.\d{1,3}|172\.(?:1[6-9]|2\d|3[01])\.\d{1,3}\.\d{1,3})(?![\d.])'
# ERE for git grep: no lookbehind there, the strict pattern above filters the lines afterwards.
$ipGrepPattern = '192\.168\.[0-9]+\.[0-9]+|10\.[0-9]+\.[0-9]+\.[0-9]+|172\.(1[6-9]|2[0-9]|3[01])\.[0-9]+\.[0-9]+'
$exampleIps = @('192.168.1.10')

function Invoke-Git {
    param([string[]]$GitArgs)
    $old = $ErrorActionPreference
    # Native stderr arrives as error records; do not let Stop abort the run on a git warning.
    $ErrorActionPreference = 'Continue'
    try {
        $output = & git -C $root @GitArgs 2>&1
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $old
    }
    $lines = @($output | ForEach-Object { "$_" } | Where-Object { $_ -ne "" })
    return [pscustomobject]@{ Code = $code; Lines = $lines }
}

function Invoke-Gradle {
    param([string[]]$GradleArgs)
    $old = $ErrorActionPreference
    # Gradle prints progress and test output to stderr: do not let Stop abort the run on it.
    $ErrorActionPreference = 'Continue'
    $code = -1
    $output = @()
    try {
        Push-Location -LiteralPath $root
        try {
            $output = & '.\gradlew.bat' @GradleArgs 2>&1
            $code = $LASTEXITCODE
        } catch {
            $output = @("gradlew.bat could not be started: " + $_.Exception.Message)
            $code = -1
        } finally {
            Pop-Location -ErrorAction SilentlyContinue
        }
    } finally {
        $ErrorActionPreference = $old
    }
    $lines = @($output | ForEach-Object { "$_" } | Where-Object { $_ -ne "" })
    return [pscustomobject]@{ Code = $code; Lines = $lines }
}

function Add-Finding {
    param([string]$Text)
    $script:failures++
    Write-Output ("[fail] " + $Text)
}

function Add-Warning {
    param([string]$Text)
    $script:warnings++
    Write-Output ("[warn] " + $Text)
}

function Write-Ok {
    param([string]$Text)
    Write-Output ("[ok]   " + $Text)
}

# "path:line:content" -> "path:line", enough to locate a hit without quoting the whole line.
function Get-ShortLocation {
    param([string]$Line)
    $parts = $Line -split ':', 3
    if ($parts.Count -ge 2) { return ($parts[0] + ":" + $parts[1]) }
    return $Line
}

$head = Invoke-Git -GitArgs @('rev-parse', '--abbrev-ref', 'HEAD')
if ($head.Code -ne 0) {
    Write-Output ("not a git repository: " + $root)
    exit 2
}
Write-Output ("review input check: " + $root)
Write-Output ("branch " + $head.Lines[0] + " head " + (Invoke-Git -GitArgs @('rev-parse', '--short', 'HEAD')).Lines[0])

$hasBase = (Invoke-Git -GitArgs @('rev-parse', '--verify', '--quiet', 'origin/main')).Code -eq 0
$log = $null
$commits = @()
if ($hasBase) {
    $log = Invoke-Git -GitArgs @('log', '--format=COMMIT %h%n%B', 'origin/main..HEAD')
    $commits = @($log.Lines | Where-Object { $_ -like 'COMMIT *' })
    Write-Output ("range origin/main..HEAD: " + $commits.Count + " commit(s)")
} else {
    Add-Warning "origin/main is unknown, range checks skipped (git fetch?)"
}

# Device addresses in the reviewed tree: every tracked and untracked file, the script included.
$tree = Invoke-Git -GitArgs @('grep', '-n', '-I', '--untracked', '-E', $ipGrepPattern)
if ($tree.Code -gt 1) {
    Add-Warning ("git grep failed (exit " + $tree.Code + "): " + ($tree.Lines -join ' | '))
} elseif ($tree.Code -eq 1) {
    Write-Ok "no device addresses in the tree"
} else {
    $found = 0
    $examples = 0
    foreach ($line in $tree.Lines) {
        $ips = @([regex]::Matches($line, $ipPattern) | ForEach-Object { $_.Value } | Select-Object -Unique)
        $bad = @($ips | Where-Object { $exampleIps -notcontains $_ })
        if ($bad.Count -eq 0) {
            $examples++
        } else {
            Add-Finding ("device address in " + (Get-ShortLocation $line) + ": " + ($bad -join ', '))
            $found++
        }
    }
    if ($found -eq 0) {
        Write-Ok ("no device addresses in the tree (" + $examples + " documented example line(s) allowed)")
    } elseif ($examples -gt 0) {
        Write-Output ("[note] " + $examples + " documented example line(s) with 192.168.1.10 allowed")
    }
}

# Device addresses in commit messages of the range: a body is quoted in reviews as well.
if ($hasBase -and $commits.Count -gt 0) {
    $found = 0
    $current = ""
    foreach ($line in $log.Lines) {
        if ($line -like 'COMMIT *') {
            $current = ($line -split ' ', 2)[1]
            continue
        }
        $badIps = @([regex]::Matches($line, $ipPattern) | ForEach-Object { $_.Value } | Select-Object -Unique | Where-Object { $exampleIps -notcontains $_ })
        if ($badIps.Count -gt 0) {
            $text = $line.Trim()
            if ($text.Length -gt 100) { $text = $text.Substring(0, 100) + "..." }
            Add-Finding ("commit " + $current + " message: " + ($badIps -join ', ') + " in """ + $text + """")
            $found++
        }
    }
    if ($found -eq 0) { Write-Ok "no device addresses in commit messages" }
}

# Leftovers of a resolved or interrupted merge/rebase.
$markers = Invoke-Git -GitArgs @('grep', '-n', '-I', '--untracked', '-E', '^(<<<<<<< |=======$|>>>>>>> )', '--', '.')
if ($markers.Code -gt 1) {
    Add-Warning ("conflict marker grep failed (exit " + $markers.Code + "): " + ($markers.Lines -join ' | '))
} elseif ($markers.Code -eq 1) {
    Write-Ok "no conflict markers"
} else {
    foreach ($line in $markers.Lines) {
        Add-Finding ("conflict marker in " + (Get-ShortLocation $line) + " (" + (($line -split ':', 3)[2]).Trim() + ")")
    }
}

# Uncommitted changes: normal before the commit, but they must not split docs from code.
$status = Invoke-Git -GitArgs @('status', '--porcelain')
$dirty = @()
foreach ($line in $status.Lines) {
    if ($line.Length -lt 4) { continue }
    $path = $line.Substring(3)
    if ($path -match ' -> ') { $path = ($path -split ' -> ')[-1] }
    $dirty += $path.Trim('"')
}
if ($dirty.Count -eq 0) {
    Write-Ok "working tree is clean"
} else {
    Write-Output ("[note] uncommitted changes (expected before the commit): " + $dirty.Count + " file(s)")
    foreach ($path in $dirty) { Write-Output ("         " + $path) }

    $rangeFiles = @()
    if ($hasBase) { $rangeFiles = @((Invoke-Git -GitArgs @('diff', '--name-only', 'origin/main..HEAD')).Lines) }
    $committedCode = @($rangeFiles | Where-Object { $_ -like 'app/*' }).Count -gt 0
    $committedDocs = @($rangeFiles | Where-Object { ($_ -like 'docs/*') -or ($_ -like '*.md') }).Count -gt 0
    $dirtyCode = @($dirty | Where-Object { $_ -like 'app/*' }).Count -gt 0
    $dirtyDocs = @($dirty | Where-Object { ($_ -like 'docs/*') -or ($_ -like '*.md') }).Count -gt 0
    # A real split is one half dirty while the other half is absent from the change.
    # When both halves are dirty they land in one commit, so the review sees them together.
    if (($committedCode -and $dirtyDocs -and -not $dirtyCode) -or ($committedDocs -and $dirtyCode -and -not $dirtyDocs)) {
        Add-Finding "docs and code are committed separately: the review sees only one half of the change"
    }
}

# Patch leftovers and backups never belong in a review.
$files = @((Invoke-Git -GitArgs @('ls-files', '--cached', '--others', '--exclude-standard')).Lines)
$junk = @($files | Where-Object { $_ -match '\.(patch|rej|orig|bak)$' })
if ($junk.Count -eq 0) {
    Write-Ok "no .patch/.rej/.orig/.bak files"
} else {
    foreach ($file in $junk) { Add-Finding ("junk file: " + $file) }
}

# An unfinished operation or a stale lock makes the reviewed tree not the committed one.
$gitDir = (Invoke-Git -GitArgs @('rev-parse', '--git-dir')).Lines[0]
if (-not [IO.Path]::IsPathRooted($gitDir)) { $gitDir = Join-Path $root $gitDir }
$stateFound = $false
foreach ($name in @('CHERRY_PICK_HEAD', 'MERGE_HEAD', 'index.lock')) {
    if (Test-Path -LiteralPath (Join-Path $gitDir $name)) {
        Add-Finding (".git/" + $name + " exists: a git operation is unfinished or the index is locked")
        $stateFound = $true
    }
}
if (-not $stateFound) { Write-Ok ".git has no CHERRY_PICK_HEAD/MERGE_HEAD/index.lock" }

# Whitespace errors in the working tree, the index and the committed range.
$checks = @(
    @{ Name = 'working tree'; GitArgs = @('diff', '--check') },
    @{ Name = 'staged'; GitArgs = @('diff', '--cached', '--check') }
)
if ($hasBase) { $checks += @{ Name = 'origin/main..HEAD'; GitArgs = @('diff', '--check', 'origin/main..HEAD') } }
$wsFound = 0
foreach ($check in $checks) {
    $result = Invoke-Git -GitArgs $check.GitArgs
    if ($result.Code -gt 2) {
        Add-Warning ("git diff --check failed for " + $check.Name + " (exit " + $result.Code + ")")
        continue
    }
    # Newer git also echoes the offending line with a +/- prefix; the diagnostic line is enough.
    $diagnostics = @($result.Lines | Where-Object { $_ -notmatch '^[+\-]' })
    foreach ($line in $diagnostics) {
        Add-Finding ("whitespace (" + $check.Name + "): " + $line)
        $wsFound++
    }
}
if ($wsFound -eq 0) { Write-Ok "git diff --check is clean" }

# App code changes must pass the desk tests before the review; a docs-only change does not pay for them.
# Build files are included: a changed test setup must be proved by the tests it sets up.
$rangeFiles = @()
if ($hasBase) { $rangeFiles = @((Invoke-Git -GitArgs @('diff', '--name-only', 'origin/main..HEAD')).Lines) }
$changed = @(@($rangeFiles) + @($dirty) | Where-Object { $_ -ne "" } | Select-Object -Unique)
$appPattern = '^(app/|build\.gradle\.kts$|settings\.gradle\.kts$|gradle\.properties$|gradlew\.bat$|gradle/)'
$appChanges = @($changed | Where-Object { $_ -match $appPattern })
if ($appChanges.Count -eq 0) {
    Write-Ok "no app code changes, unit tests skipped"
} else {
    Write-Output ("[note] app code changed (" + $appChanges.Count + " file(s)): running testDebugUnitTest")
    if (-not $env:JAVA_HOME -and -not (Get-Command java -ErrorAction SilentlyContinue)) {
        Add-Warning "JAVA_HOME is not set and java is not on PATH: set JAVA_HOME to a JDK 17 (AGENTS.md, Build)"
    }
    # --no-daemon: a long-lived daemon can inherit the console handles and keep the caller's pipeline open
    $gradle = Invoke-Gradle -GradleArgs @('testDebugUnitTest', '--console=plain', '--no-daemon')
    if ($gradle.Code -eq 0) {
        Write-Ok "testDebugUnitTest passed"
    } else {
        foreach ($line in @($gradle.Lines | Select-Object -Last 40)) { Write-Output ("       " + $line) }
        Add-Finding ("testDebugUnitTest failed (exit " + $gradle.Code + ")")
    }
}

Write-Output ""
if ($script:failures -gt 0) {
    Write-Output ("result: FAIL, " + $script:failures + " finding(s), " + $script:warnings + " warning(s)")
    exit 1
}
if ($script:warnings -gt 0) {
    Write-Output ("result: OK with " + $script:warnings + " warning(s)")
} else {
    Write-Output "result: OK"
}
exit 0
