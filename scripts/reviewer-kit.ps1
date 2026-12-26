<#
.SYNOPSIS
Packs dist/reviewer-kit.zip, all a reviewer needs for RQ1 without any results, and dist/tryout-kit.zip for NFR-06.
#>
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$dist = Join-Path $root 'dist'
$kit = Join-Path $dist 'reviewer-kit'
if (Test-Path $kit) { Remove-Item $kit -Recurse -Force }
New-Item -ItemType Directory -Force "$kit\db", "$kit\statements" | Out-Null
Copy-Item "$root\eval\reviewer-kit\*" $kit
Copy-Item "$root\eval\LABELING.md", "$root\eval\setup.sql", "$root\eval\labels\labels-template.csv" $kit
Copy-Item "$root\eval\labels\labels-template.csv" "$kit\my-labels.csv"
Copy-Item "$root\eval\statements\*.sql" "$kit\statements"
foreach ($name in 'Dockerfile', 'schema.sql', 'seed.sql', 'create-benchmark.sh', 'init') { Copy-Item "$root\db\$name" "$kit\db" -Recurse }
# The container runs these on Linux, whatever line ends this checkout has.
foreach ($script in Get-ChildItem "$kit\db" -Recurse -Filter *.sh) {
    [IO.File]::WriteAllText($script.FullName, [IO.File]::ReadAllText($script.FullName).Replace("`r`n", "`n"))
}
Compress-Archive "$kit\*" "$dist\reviewer-kit.zip" -Force
Write-Host "$dist\reviewer-kit.zip"

# For after the labels: QueryDoctor itself. Never send both at once.
$vsix = Join-Path $root 'extension\querydoctor-win32-x64.vsix'
if (Test-Path $vsix) {
    $files = "$root\eval\tryout-kit\TRYOUT.md", $vsix
    $query = Join-Path $dist 'query.sql'
    Copy-Item "$root\db\running-query.sql" $query
    Compress-Archive ($files + $query) "$dist\tryout-kit.zip" -Force
    Remove-Item $query
    Write-Host "$dist\tryout-kit.zip"
} else {
    Write-Host 'No tryout-kit.zip, because the extension is not packaged yet (npm run package:win).'
}
