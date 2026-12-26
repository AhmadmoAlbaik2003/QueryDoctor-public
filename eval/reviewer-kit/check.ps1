# Checks a finished sheet and writes the file to hand in. Excel may save it with ; instead of commas.
param([string] $Sheet = 'my-labels.csv', [string] $Initials)
Set-Location $PSScriptRoot
if (-not (Test-Path $Sheet)) { Write-Host "$Sheet was not found."; exit 1 }
while ($Initials -notmatch '^[A-Za-z]{1,5}$') { $Initials = Read-Host 'Your initials' }
$delimiter = if ((Get-Content $Sheet -TotalCount 1) -like '*;*') { ';' } else { ',' }
$rows = @(Import-Csv $Sheet -Delimiter $delimiter)
$columns = (Get-Content labels-template.csv -TotalCount 1) -split ','
$ids = 1..44 | ForEach-Object { 'S{0:00}' -f $_ }
$problems = @()
foreach ($id in $ids) {
    $row = @($rows | Where-Object { "$($_.id)".Trim() -eq $id })
    if ($row.Count -ne 1) { $problems += "$id must be there once, but is there $($row.Count) times."; continue }
    foreach ($column in $columns | Where-Object { $_ -notin 'id', 'notes' }) {
        if ("$($row[0].$column)".Trim() -notin '0', '1') { $problems += "$id, $column must be 0 or 1." }
    }
}
if ($problems) {
    $problems | Select-Object -First 15 | ForEach-Object { Write-Host $_ }
    Write-Host "`n$($problems.Count) to correct. Nothing was written."
    exit 1
}
$out = "reviewer-$($Initials.ToLower()).csv"
$rows | Where-Object { "$($_.id)".Trim() -in $ids } | Select-Object $columns | Export-Csv $out -NoTypeInformation -Encoding UTF8
Write-Host "Complete. Please send the file $out to the author."
