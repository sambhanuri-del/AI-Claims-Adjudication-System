param([switch]$NoBrowser)

$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
$dashboard = 'http://127.0.0.1:8080'
$jar = Join-Path $PSScriptRoot 'target\claims-audit-1.0.0-app.jar'
$server = $null

function Test-Dashboard {
    try {
        $page = Invoke-WebRequest -UseBasicParsing -Uri "$dashboard/login.html" -TimeoutSec 2
        return $page.StatusCode -eq 200 -and $page.Content.Contains('<title>ClaimCheck | Log in</title>')
    } catch {
        return $false
    }
}

try {
    if (-not (Test-Dashboard)) {
        if (-not (Test-Path -LiteralPath $jar)) {
            Write-Host 'Building the application for the first time...'
            $maven = Get-Command mvn.cmd -ErrorAction SilentlyContinue
            if (-not $maven) {
                throw 'The application JAR is missing. Install Maven and run mvn package, then double-click the launcher again.'
            }
            & $maven.Source '-DskipTests' package
            if ($LASTEXITCODE -ne 0) { throw 'The Maven build failed. See the messages above.' }
        }

        $java = Join-Path $env:ProgramFiles 'Java\jdk-24\bin\java.exe'
        if (-not (Test-Path -LiteralPath $java)) {
            $java = $null
            if ($env:JAVA_HOME) {
                $java = Join-Path $env:JAVA_HOME 'bin\java.exe'
            }
            if (-not $java -or -not (Test-Path -LiteralPath $java)) {
                $java = (Get-Command java.exe -ErrorAction SilentlyContinue).Source
            }
        }
        if (-not $java) { throw 'Install Java 21 or later, then double-click the launcher again.' }

        $null = New-Item -Path 'data' -ItemType Directory -Force
        $outputLog = Join-Path $PSScriptRoot 'data\launcher.log'
        $errorLog = Join-Path $PSScriptRoot 'data\launcher-error.log'
        Write-Host 'Starting Claims Audit...'
        $server = Start-Process -FilePath $java -ArgumentList @('-jar', ('"' + $jar + '"'), '--spring.profiles.active=default') -WindowStyle Hidden -PassThru -RedirectStandardOutput $outputLog -RedirectStandardError $errorLog
        $deadline = (Get-Date).AddSeconds(75)
        while (-not (Test-Dashboard)) {
            if ($server.HasExited -or (Get-Date) -ge $deadline) {
                Get-Content -Path $outputLog, $errorLog -Tail 12
                throw "Claims Audit could not start. Logs are in $PSScriptRoot\data."
            }
            Start-Sleep -Seconds 1
        }
    }
} catch {
    if ($server -and -not $server.HasExited) { Stop-Process -InputObject $server }
    Write-Host $_.Exception.Message -ForegroundColor Red
    exit 1
}

Write-Host "Claims Audit is running at $dashboard"
if (-not $NoBrowser) {
    try {
        Start-Process $dashboard
    } catch {
        Write-Host "Open $dashboard in your browser."
    }
}
