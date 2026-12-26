# Starts the review database. The first time, it is built and filled, which takes a few minutes.
Set-Location $PSScriptRoot
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    Write-Host 'Docker was not found. Install Docker Desktop, start it, and run this again.'; exit 1
}
docker compose up -d --build --wait
if ($LASTEXITCODE -ne 0) { Write-Host 'The database did not start. Is Docker Desktop running?'; exit 1 }
Get-Content setup.sql | docker exec -i -e PGOPTIONS=--client_min_messages=error qd-reviewer psql -q -U qd_bench -d qd_eval
if ($LASTEXITCODE -ne 0) { Write-Host 'The indexes could not be created. Please tell the author.'; exit 1 }
Write-Host 'Ready. Look at the first statement with:  .\show.cmd S01'
