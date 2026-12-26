<#
.SYNOPSIS
Runs every test suite and code check of QueryDoctor side by side and prints one table.

.DESCRIPTION
Needs JDK 21 or newer, Maven, Node.js, Docker and db/.env. Each Java part works in its own copy of
the project, including uncommitted changes, and starts its own database. VS Code opens a few times.
Logs and coverage reports are written to target/test-all/. The exit code is 0 only if all parts pass.

.PARAMETER Only
Runs only the parts whose name matches, for example 'Java unit' or 'Engine*'. The merged coverage
report needs all parts, so it is left out.

.EXAMPLE
powershell -ExecutionPolicy Bypass -File scripts/test-all.ps1
#>
param([string] $Only = '*', [double] $TimeoutMinutes = 15)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$results = Join-Path $root 'target\test-all'
$work = Join-Path ([IO.Path]::GetTempPath()) "querydoctor-tests-$PID"
$compose = "docker compose -f `"$root\db\compose.yaml`""
$dockerBin = 'C:\Program Files\Docker\Docker\resources\bin'
if (-not (Get-Command docker -ErrorAction SilentlyContinue) -and (Test-Path $dockerBin)) {
    $env:PATH += ";$dockerBin"
}

function Stop-Tree([int] $id) {
    cmd.exe /c "taskkill /PID $id /T /F >nul 2>&1"
}

function Invoke-Checked([string] $command, [string] $problem) {
    cmd.exe /c "$command >> `"$results\prepare.log`" 2>&1"
    if ($LASTEXITCODE -ne 0) { throw "$problem See $results\prepare.log" }
}

# The names come from the files, so that a new test class is never left out.
function Get-IntegrationTests([string] $module) {
    @(Get-ChildItem (Join-Path $root "$module\src\test") -Recurse -Filter '*IT.java' | ForEach-Object BaseName)
}

if (Test-Path $results) { Remove-Item $results -Recurse -Force }
New-Item -ItemType Directory -Force $results | Out-Null

# Three groups that take about equally long. A new class falls into the last one.
$group1 = @('AnalysisIT')
$group2 = @('BenchmarkIT', 'EngineProcessIT')
$group3 = @(Get-IntegrationTests 'engine' | Where-Object { $_ -notin ($group1 + $group2) })
$groupE = (Get-IntegrationTests 'eval') -join ','
$onlyIT = 'verify -Pintegration -Dcoverage.unchecked=true -Dtest=NoUnitTest -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false'
$parts = @(
    @{ Name = 'Java unit'; Copy = 'unit'; Command = 'mvn -B -ntp test -Dmaven.compiler.failOnWarning=true' }
    @{ Name = 'Java quality'; Copy = 'quality'; NoTests = $true; Command = 'mvn -B -ntp verify -Pquality -DskipTests' }
    @{ Name = 'Engine integration 1'; Copy = 'it-1'; Command = "mvn -B -ntp -pl engine $onlyIT -Dit.test=$($group1 -join ',')" }
    @{ Name = 'Engine integration 2'; Copy = 'it-2'; Command = "mvn -B -ntp -pl engine $onlyIT -Dit.test=$($group2 -join ',')" }
    @{ Name = 'Engine integration 3'; Copy = 'it-3'; Command = "mvn -B -ntp -pl engine $onlyIT -Dit.test=$($group3 -join ',')" }
    @{ Name = 'Evaluation integration'; Copy = 'it-eval'; Command = "mvn -B -ntp -pl eval -am $onlyIT -Dit.test=$groupE" }
    @{ Name = 'Extension build'; NoTests = $true; Command = 'mvn -B -ntp -f engine/pom.xml package -DskipTests && cd extension && npm run check && npm run build' }
    @{ Name = 'Extension unit'; After = 'Extension build'; Command = 'cd extension && npx c8 mocha out/test/unit/*.js' }
    @{ Name = 'Extension in VS Code'; After = 'Extension build'; Command = "$compose up -d --wait && cd extension && node out/runVsCode.js" }
)
$all = $parts.Count
$needed = @($parts | Where-Object { $_.Name -like $Only } | ForEach-Object { $_.After })
$parts = @($parts | Where-Object { $_.Name -like $Only -or $_.Name -in $needed })
if ($parts.Count -eq 0) { throw "No part is named $Only." }

$wasRunning = $true # Nothing to stop at the end.
if ($parts | Where-Object { $_.Name -match 'integration|VS Code' }) {
    if (-not (Test-Path "$root\db\.env")) { throw 'db/.env is missing. Copy db/.env.example first.' }
    Invoke-Checked 'docker info' 'Docker does not answer. Start Docker Desktop first.'
    Invoke-Checked "$compose build" 'The database image could not be built.'
}

$failed = $false
try {
    Push-Location $root
    try {
        $files = @(git ls-files --cached --others --exclude-standard -- pom.xml spotbugs-exclude.xml engine eval db | Where-Object { Test-Path $_ })
    } finally {
        Pop-Location
    }
    foreach ($part in $parts) {
        $folder = $root
        if ($part.Copy) {
            $folder = Join-Path $work $part.Copy
            foreach ($file in $files) {
                $target = Join-Path $folder $file
                [IO.Directory]::CreateDirectory((Split-Path $target)) | Out-Null
                [IO.File]::Copy((Join-Path $root $file), $target)
            }
        }
        $part.Folder = $folder
        $part.Log = Join-Path $results ("$($part.Name).log" -replace ' ', '-').ToLower()
    }

    if ($parts | Where-Object { $_.Name -eq 'Extension in VS Code' }) {
        $wasRunning = [bool] (docker ps --quiet --filter 'name=^querydoctor-db$')
        Invoke-Checked "$compose up -d" 'The test database could not be started.' # Gets ready meanwhile.
    }
    Write-Host "Running $($parts.Count) parts side by side..."
    $clock = [Diagnostics.Stopwatch]::StartNew()
    foreach ($part in $parts) {
        $script = Join-Path $results "$([IO.Path]::GetFileNameWithoutExtension($part.Log)).cmd"
        # "call", because mvn and npm are batch files and would end this one.
        $lines = $part.Command -split ' && ' | ForEach-Object {
            if ($_ -match '^(mvn|npm) ') { "call $_ || exit /b 1" } else { "$_ || exit /b 1" }
        }
        [IO.File]::WriteAllLines($script, @('@echo off') + $lines)
        $part.Script = $script
    }
    while ($true) {
        foreach ($part in $parts) {
            if ($part.Seconds) { continue }
            if ($part.Process) {
                if ($part.Process.HasExited) { $part.Seconds = [Math]::Max(1, [int] $clock.Elapsed.TotalSeconds) }
                continue
            }
            $before = $parts | Where-Object { $_.Name -eq $part.After }
            if ($before -and -not $before.Seconds) { continue }
            if ($before -and $before.Process.ExitCode -ne 0) {
                $part.NotRun = $true
                $part.Seconds = $before.Seconds
                continue
            }
            $part.Process = Start-Process cmd.exe "/c `"`"$($part.Script)`" > `"$($part.Log)`" 2>&1`"" `
                -WorkingDirectory $part.Folder -NoNewWindow -PassThru
            $null = $part.Process.Handle # Otherwise the exit code is not kept.
        }
        $open = @($parts | Where-Object { -not $_.Seconds })
        if ($open.Count -eq 0) { break }
        if ($clock.Elapsed.TotalMinutes -ge $TimeoutMinutes) {
            foreach ($part in $open) {
                if ($part.Process) { Stop-Tree $part.Process.Id }
                $part.TimedOut = $true
                $part.Seconds = [int] $clock.Elapsed.TotalSeconds
            }
            break
        }
        Start-Sleep -Milliseconds 300
    }

    $table = foreach ($part in $parts) {
        $log = [string] (Get-Content $part.Log -Raw -ErrorAction SilentlyContinue)
        # Maven prints one total per module, without the name of a class. Mocha prints "n passing".
        $run = 0; $skipped = 0
        foreach ($m in [regex]::Matches($log, 'Tests run: (\d+), Failures: \d+, Errors: \d+, Skipped: (\d+)\s*(\r?\n|$)')) {
            $run += [int] $m.Groups[1].Value; $skipped += [int] $m.Groups[2].Value
        }
        foreach ($m in [regex]::Matches($log, '(\d+) (passing|failing|pending)')) {
            $run += [int] $m.Groups[1].Value
            if ($m.Groups[2].Value -eq 'pending') { $skipped += [int] $m.Groups[1].Value }
        }
        $result = if ($part.TimedOut) { 'TIMEOUT' }
            elseif ($part.NotRun) { 'NOT RUN' }
            elseif ($part.Process.ExitCode -ne 0) { 'FAIL' }
            elseif ($run -eq 0 -and -not $part.NoTests) { 'NO TESTS' }
            else { 'pass' }
        if ($result -ne 'pass') { $failed = $true }
        [pscustomobject]@{ Part = $part.Name; Result = $result; Tests = $run; Skipped = $skipped; Seconds = $part.Seconds }
    }
    $table | Format-Table -AutoSize | Out-String | Write-Host

    if (-not $failed -and $parts.Count -eq $all) {
        # One coverage report of the engine from the parts that ran in different copies.
        $unit = Join-Path $work 'unit'
        foreach ($copy in 'it-1', 'it-2', 'it-3') {
            Copy-Item "$work\$copy\engine\target\jacoco\it.exec" "$unit\engine\target\jacoco\$copy.exec" -ErrorAction SilentlyContinue
        }
        # The evaluation tests also run engine code, but from its packaged file.
        Copy-Item "$work\it-eval\eval\target\jacoco\it.exec" "$unit\engine\target\jacoco\it-eval.exec"
        Invoke-Checked "mvn -B -ntp -f `"$unit\pom.xml`" -pl engine -Pintegration jacoco:merge@merge-all jacoco:report@all-report" 'The coverage reports could not be merged.'
        Copy-Item "$unit\engine\target\site\jacoco-unit" "$results\coverage-engine-unit" -Recurse
        Copy-Item "$unit\engine\target\site\jacoco-all" "$results\coverage-engine-all" -Recurse
        Copy-Item "$root\extension\out\coverage" "$results\coverage-extension" -Recurse

        $coverage = foreach ($name in 'unit', 'all') {
            $rows = Import-Csv "$results\coverage-engine-$name\jacoco.csv"
            $sum = @{}
            foreach ($column in 'LINE_MISSED', 'LINE_COVERED', 'BRANCH_MISSED', 'BRANCH_COVERED') {
                $sum[$column] = ($rows | Measure-Object $column -Sum).Sum
            }
            [pscustomobject]@{
                Coverage = "Engine, $name tests"
                Lines = '{0:N1}%' -f (100 * $sum.LINE_COVERED / ($sum.LINE_COVERED + $sum.LINE_MISSED))
                Branches = '{0:N1}%' -f (100 * $sum.BRANCH_COVERED / ($sum.BRANCH_COVERED + $sum.BRANCH_MISSED))
            }
        }
        $total = (Get-Content "$results\coverage-extension\coverage-summary.json" -Raw | ConvertFrom-Json).total
        $coverage = @($coverage) + [pscustomobject]@{
            Coverage = 'Extension, unit tests'
            Lines = '{0:N1}%' -f $total.lines.pct
            Branches = '{0:N1}%' -f $total.branches.pct
        }
        $coverage | Format-Table -AutoSize | Out-String | Write-Host
        Invoke-Checked "mvn -B -ntp -f `"$unit\pom.xml`" -pl engine -Pintegration jacoco:check@unit-limit jacoco:check@all-limit" 'The coverage of the engine is below a limit of engine/pom.xml.'
    }
    Write-Host "Logs and reports: $results"
} finally {
    foreach ($part in $parts) {
        if ($part.Process -and -not $part.Process.HasExited) { Stop-Tree $part.Process.Id }
    }
    if (-not $wasRunning) { cmd.exe /c "$compose stop >> `"$results\prepare.log`" 2>&1" }
    # A stopped process may hold its files a moment longer.
    for ($try = 0; $try -lt 20 -and (Test-Path $work); $try++) {
        if ($try) { Start-Sleep -Milliseconds 500 }
        Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue
    }
    if (Test-Path $work) { Write-Warning "Could not delete $work" }
}
if ($failed) { exit 1 }
