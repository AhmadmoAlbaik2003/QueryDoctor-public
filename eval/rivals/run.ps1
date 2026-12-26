# Asks the rivals for advice on each set of statements, then compares it with QueryDoctor's. Run from the project folder,
# after `mvn package` and `docker build -t querydoctor-rivals eval/rivals`, with the test server running.
# The databases qd_eval and qd_tpch are described in ../README.md and ../tpch/README.md.
param(
    [string]$Out = "eval/results/compare",
    [string[]]$Sets = @("own", "wide", "tpch-templates", "tpch-reduced", "tpch-reduced-large", "tpch-official"),
    [switch]$AdviceOnly,   # only ask the rivals
    [switch]$EstimateOnly  # no real index, so no times
)
$ErrorActionPreference = "Stop"
if (-not $env:QUERYDOCTOR_PASSWORD) { throw "Set QUERYDOCTOR_PASSWORD to the password of qd_bench." }

$all = @{
    "own"                = @("eval/statements", "qd_eval", "eval", 30)
    "wide"               = @("eval/rq2-wide", "qd_eval", "eval", 30)
    "tpch-templates"     = @("eval/tpch/templates", "qd_tpch", "tpch", 30)
    "tpch-reduced"       = @("eval/tpch/reduced", "qd_tpch", "tpch", 10)
    "tpch-reduced-large" = @("eval/tpch/reduced-large", "qd_tpch", "tpch", 0)
    "tpch-official"      = @("eval/tpch/official", "qd_tpch", "tpch", 0)
}
$env:PGPASSWORD = $env:QUERYDOCTOR_PASSWORD   # Passed on by name, so it is in no command line.
foreach ($set in $Sets) {
    $statements, $database, $benchmark, $runs = $all[$set]
    $folder = Join-Path $Out $set
    New-Item -ItemType Directory -Force $folder | Out-Null
    $advice = Join-Path $folder "advice.csv"
    if ($AdviceOnly -or -not (Test-Path $advice)) {
        $lines = docker run --rm --network container:querydoctor-db -e PGPASSWORD -e PGHOST=127.0.0.1 -e PGUSER=qd_bench `
            -e "PGDATABASE=$database" -v "$((Resolve-Path $statements).Path):/statements:ro" querydoctor-rivals
        if ($LASTEXITCODE -ne 0) { throw "The rivals gave no advice for $set." }
        [IO.File]::WriteAllLines((Join-Path (Get-Location) $advice), $lines)
    }
    if ($AdviceOnly) { continue }
    if ($EstimateOnly) { $runs = 0 }
    Write-Output "== $set"
    java -jar eval/target/querydoctor-eval.jar compare --statements $statements --advice $advice --port 5433 `
        --database $database --user qd_bench --benchmark $benchmark --runs $runs --out $folder |
        Tee-Object -FilePath (Join-Path $folder "log.txt")
    if ($LASTEXITCODE -ne 0) { throw "The comparison of $set failed." }
}
