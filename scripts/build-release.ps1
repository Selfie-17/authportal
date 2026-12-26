<#
.SYNOPSIS
  Builds the backend JAR and the frontend from the current files into a new, empty release folder.
.DESCRIPTION
  Never reuses authportal/target or frontend/dist, which may hold older code. Writes release.txt with
  the commit, whether there were uncommitted changes, the newest database migration and checksums.
  This script does not run tests or deploy. Run scripts/test-backend.ps1 first.
  With -ApiUrl no .env file is read and the pages use that address. Without it Vite reads frontend\.env* as usual.
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\build-release.ps1 -Output C:\releases\2026-12-26
#>
param([Parameter(Mandatory)][string]$Output, [string]$ApiUrl = "")
$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
if ((Test-Path $Output) -and (Get-ChildItem $Output -Force)) { throw "$Output is not empty. Choose a new folder." }
$Output = (New-Item -ItemType Directory -Force $Output).FullName
$work = Join-Path $Output "build"

& mvn -B -ntp -q -f (Join-Path $root "authportal\pom.xml") "-Dauthportal.build.directory=$work" "-Dmaven.test.skip=true" package
if ($LASTEXITCODE -ne 0) { throw "The backend build failed." }
Move-Item (Join-Path $work "authportal-0.0.1-SNAPSHOT.jar") (Join-Path $Output "authportal.jar")
Remove-Item $work -Recurse -Force

Push-Location (Join-Path $root "frontend")
$before = @($env:PORTAL_ENV_DIR, $env:VITE_API_BASE_URL)
try {
    if ($ApiUrl) {
        $env:PORTAL_ENV_DIR = (New-Item -ItemType Directory -Force (Join-Path $Output "no-env")).FullName
        $env:VITE_API_BASE_URL = $ApiUrl
    }
    & npm.cmd run build -- --outDir (Join-Path $Output "frontend") --emptyOutDir
    if ($LASTEXITCODE -ne 0) { throw "The frontend build failed." }
} finally {
    $env:PORTAL_ENV_DIR, $env:VITE_API_BASE_URL = $before
    Pop-Location
    if (Test-Path (Join-Path $Output "no-env")) { Remove-Item (Join-Path $Output "no-env") }
}

Add-Type -AssemblyName System.IO.Compression.FileSystem
$jar = [IO.Compression.ZipFile]::OpenRead((Join-Path $Output "authportal.jar"))
try { $inJar = @($jar.Entries | Where-Object { $_.FullName -match "db/migration/V\d+__.*\.sql$" } | ForEach-Object { $_.Name } | Sort-Object) }
finally { $jar.Dispose() }
$inSource = @(Get-ChildItem (Join-Path $root "authportal\src\main\resources\db\migration\V*.sql") | ForEach-Object { $_.Name } | Sort-Object)
if (Compare-Object $inJar $inSource) { throw "The JAR's migrations do not match the source files." }
$latest = $inJar | Sort-Object { [int]($_ -replace "^V(\d+)__.*", '$1') } | Select-Object -Last 1

$changes = @(& git -C $root status --porcelain).Count
@(
    "Commit: $(& git -C $root rev-parse HEAD)",
    "Uncommitted changes: $changes",
    "Newest migration: $latest",
    "JAR SHA-256: $((Get-FileHash (Join-Path $Output 'authportal.jar')).Hash)",
    "Built: $(Get-Date -Format o)"
) | Set-Content -Encoding utf8 (Join-Path $Output "release.txt")
Get-Content (Join-Path $Output "release.txt")
if ($changes) { Write-Warning "Built from uncommitted changes. Do not deploy this folder." }
