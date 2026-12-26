<#
.SYNOPSIS
  Runs the backend tests against a disposable MySQL server that this script creates and removes.
.DESCRIPTION
  Never reads .env and never uses an installed MySQL service. Build output, the database and
  test files all go to one temporary folder, so authportal/target is not touched.
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\test-backend.ps1
  powershell -ExecutionPolicy Bypass -File scripts\test-backend.ps1 -Test "AdminServiceTest,AuthServiceTest"
#>
param(
    [string]$Test = "",
    [string]$MySqlBin = "C:\Program Files\MySQL\MySQL Server 8.0\bin"
)
$ErrorActionPreference = "Stop"
$backend = Join-Path (Split-Path $PSScriptRoot -Parent) "authportal"
$mysqld = Join-Path $MySqlBin "mysqld.exe"
if (-not (Test-Path $mysqld)) { throw "mysqld.exe was not found. Pass -MySqlBin <folder>." }

$work = Join-Path ([IO.Path]::GetTempPath()) ("authportal-test-" + [Guid]::NewGuid().ToString("N").Substring(0, 8))
New-Item -ItemType Directory $work | Out-Null
$data = Join-Path $work "mysql"

# Settings that could point at a real service must not reach the tests.
$blocked = "^(DATABASE_|SPRING_|JWT_|GOOGLE_|GMAIL_|MAIL_|B2_|STORAGE_|GEMINI_|TUTOR_|OLLAMA_|RGUKT_|TEACHER_|FRONTEND_|DB_|APP_|JAVA_TOOL_OPTIONS$|MAVEN_OPTS$|MAVEN_ARGS$)"
Get-ChildItem Env: | Where-Object { $_.Name -match $blocked } | ForEach-Object { Remove-Item "Env:$($_.Name)" }

$listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
$listener.Start(); $port = $listener.LocalEndpoint.Port; $listener.Stop()

$server = $null
$exit = 1
try {
    $init = Start-Process $mysqld -PassThru -Wait -WindowStyle Hidden -ArgumentList @(
        "--no-defaults", "--initialize-insecure", "--datadir=`"$data`"", "--log-error=`"$work\init.log`"")
    if ($init.ExitCode -ne 0) { throw "The temporary database could not be created. See $work\init.log" }
    # Without --no-monitor MySQL starts a second process that would go on running after the tests.
    $server = Start-Process $mysqld -PassThru -WindowStyle Hidden -ArgumentList @(
        "--no-defaults", "--no-monitor", "--datadir=`"$data`"", "--port=$port", "--bind-address=127.0.0.1", "--mysqlx=OFF",
        "--skip-log-bin", "--innodb-flush-log-at-trx-commit=0", "--log-error=`"$work\mysqld.log`"")
    $ready = $false
    for ($i = 0; $i -lt 60 -and -not $ready; $i++) {
        if ($server.HasExited) { throw "The temporary database stopped. See $work\mysqld.log" }
        $client = New-Object Net.Sockets.TcpClient
        try { $client.Connect("127.0.0.1", $port); $ready = $true } catch { Start-Sleep -Milliseconds 500 }
        finally { $client.Close() }
    }
    if (-not $ready) { throw "The temporary database did not start in time." }

    $env:AUTHPORTAL_TEST_DB_URL = "jdbc:mysql://127.0.0.1:$port/authportal_test?createDatabaseIfNotExist=true&useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true"
    $env:AUTHPORTAL_TEST_FILES = $work.Replace("\", "/")
    $mvnArgs = @("-B", "-ntp", "-f", (Join-Path $backend "pom.xml"), "-Dauthportal.build.directory=$work\build", "test")
    if ($Test) { $mvnArgs += @("-Dtest=$Test", "-Dsurefire.failIfNoSpecifiedTests=false") }
    & mvn @mvnArgs
    $exit = $LASTEXITCODE
}
finally {
    if ($server -and -not $server.HasExited) { Stop-Process -Id $server.Id -Force; $server.WaitForExit() }
    if ($exit -eq 0) {
        # Windows may hold the database files for a moment after the server has stopped.
        for ($i = 0; $i -lt 20 -and (Test-Path $work); $i++) {
            try { Remove-Item $work -Recurse -Force -ErrorAction Stop } catch { Start-Sleep -Milliseconds 500 }
        }
        if (Test-Path $work) { Write-Warning "Please delete $work" }
    }
    else { Write-Host "Reports kept in $work" }
}
exit $exit
