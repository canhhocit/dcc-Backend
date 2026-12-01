<#
.SYNOPSIS
    Runs the DevOps Control Center (DCC) Backend locally on Windows.

.DESCRIPTION
    Builds the fat JAR if not already built (or when -Rebuild is passed) and
    launches the Spring Boot server bound to 127.0.0.1:8080 by default.

.EXAMPLE
    .\scripts\run-windows.ps1
    .\scripts\run-windows.ps1 -Port 8080 -DbPath ".\data\dcc.db" -Rebuild
#>
[CmdletBinding()]
param(
    [int]$Port = 8080,
    [string]$DbPath = ".\data\dcc.db",
    [string]$CorsAllowedOrigins = "http://localhost:5173,http://127.0.0.1:5173",
    [switch]$Rebuild
)

$ErrorActionPreference = "Stop"

$ProjectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $ProjectRoot

try {
    if (-not (Get-Command java -ErrorAction SilentlyContinue)) {
        throw "Java 17+ was not found on PATH. Install Temurin/OpenJDK 17 and try again."
    }

    $JarPath = Join-Path $ProjectRoot "target\dcc-backend-0.1.0.jar"

    if ($Rebuild -or -not (Test-Path $JarPath)) {
        if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) {
            throw "Maven (mvn) was not found on PATH. Install Maven 3.9+ to build the JAR."
        }
        Write-Host "[DCC] Building dcc-backend JAR..." -ForegroundColor Cyan
        & mvn -B package -DskipTests
        if ($LASTEXITCODE -ne 0) {
            throw "Maven build failed with exit code $LASTEXITCODE"
        }
    }

    if (-not (Test-Path $JarPath)) {
        throw "Expected runnable JAR not found at: $JarPath"
    }

    $env:DCC_PORT = "$Port"
    $env:DCC_DB_PATH = $DbPath
    $env:DCC_CORS_ALLOWED_ORIGINS = $CorsAllowedOrigins

    Write-Host "[DCC] Starting DevOps Control Center Backend on http://127.0.0.1:$Port" -ForegroundColor Green
    Write-Host "[DCC] SQLite DB: $DbPath" -ForegroundColor DarkGray
    Write-Host "[DCC] Allowed CORS origins: $CorsAllowedOrigins" -ForegroundColor DarkGray

    & java -jar $JarPath
    exit $LASTEXITCODE
}
finally {
    Pop-Location
}
