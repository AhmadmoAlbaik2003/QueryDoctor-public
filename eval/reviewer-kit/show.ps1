# Shows one statement and how PostgreSQL runs it.
param([string] $Id)
Set-Location $PSScriptRoot
$Id = "$Id".ToUpper()
$file = "statements\$Id.sql"
if ($Id -notmatch '^S\d\d$' -or -not (Test-Path $file)) { Write-Host 'Give a number from S01 to S44, for example:  .\show.cmd S01'; exit 1 }
$sql = Get-Content $file -Raw
Write-Host "`n$Id`n"
Write-Host $sql
"EXPLAIN ANALYZE $sql" | docker exec -i qd-reviewer psql -q -v ON_ERROR_STOP=1 -U qd_reader -d qd_eval
if ($LASTEXITCODE -ne 0) { Write-Host 'That did not work. Start Docker Desktop and run  .\setup.cmd  first.'; exit 1 }
