<#
.SYNOPSIS
    Packages the DevOps Control Center (DCC) Backend for Windows distribution.

.DESCRIPTION
    1. Runs tests (unless -SkipTests is provided) and builds the executable Spring Boot fat JAR.
    2. Copies the runnable JAR and launcher script into dist\.
    3. Optionally builds a self-contained Windows app-image using jpackage when -BuildAppImage
       is passed and jpackage is available in the active JDK.

.EXAMPLE
    .\scripts\package-windows.ps1
    .\scripts\package-windows.ps1 -BuildAppImage
#>
[CmdletBinding()]
param(
    [switch]$SkipTests,
    [switch]$BuildAppImage,
    [switch]$BundleFrontend
)

$ErrorActionPreference = "Stop"

$ProjectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $ProjectRoot

$StaticDir = Join-Path $ProjectRoot "src\main\resources\static"
$BundledStatic = $false

try {
    if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) {
        throw "Maven (mvn) was not found on PATH. Install Maven 3.9+ and try again."
    }

    if ($BundleFrontend) {
        $FrontendDir = Join-Path (Split-Path -Parent $ProjectRoot) "dcc-frontend"
        $FrontendDist = Join-Path $FrontendDir "dist"
        if (-not (Test-Path $FrontendDist)) {
            Write-Host "[DCC] Building frontend bundle in $FrontendDir..." -ForegroundColor Cyan
            Push-Location $FrontendDir
            try {
                & npm.cmd run build
                if ($LASTEXITCODE -ne 0) { throw "Frontend build failed" }
            } finally {
                Pop-Location
            }
        }
        if (Test-Path $StaticDir) { Remove-Item -Recurse -Force $StaticDir }
        New-Item -ItemType Directory -Path $StaticDir | Out-Null
        Copy-Item -Path (Join-Path $FrontendDist "*") -Destination $StaticDir -Recurse -Force
        $BundledStatic = $true
        Write-Host "[DCC] Bundled frontend dist into static resources for 1-click JAR." -ForegroundColor Cyan
    }

    $MvnArgs = @("-B", "clean", "package")
    if ($SkipTests) {
        $MvnArgs += "-DskipTests"
    }

    Write-Host "[DCC] Running Maven package ($($MvnArgs -join ' '))..." -ForegroundColor Cyan
    & mvn @MvnArgs
    if ($LASTEXITCODE -ne 0) {
        throw "Maven packaging failed with exit code $LASTEXITCODE"
    }

    $JarName = "dcc-backend-0.1.0.jar"
    $JarSource = Join-Path $ProjectRoot "target\$JarName"
    if (-not (Test-Path $JarSource)) {
        throw "Built JAR not found at $JarSource"
    }

    $DistDir = Join-Path $ProjectRoot "dist"
    if (Test-Path $DistDir) {
        Remove-Item -Recurse -Force $DistDir
    }
    New-Item -ItemType Directory -Path $DistDir | Out-Null

    Copy-Item -Path $JarSource -Destination (Join-Path $DistDir $JarName)

    $StartCmd = @"
@echo off
setlocal
cd /d "%~dp0"
if "%DCC_PORT%"=="" set DCC_PORT=8080
if "%DCC_DB_PATH%"=="" set DCC_DB_PATH=.\data\dcc.db
java -jar "%~dp0$JarName" %*
"@
    Set-Content -Path (Join-Path $DistDir "start-dcc-backend.cmd") -Value $StartCmd -Encoding ASCII

    Write-Host "[DCC] Fat JAR packaged to: $(Join-Path $DistDir $JarName)" -ForegroundColor Green

    if ($BuildAppImage) {
        $Jpackage = Get-Command jpackage -ErrorAction SilentlyContinue
        if (-not $Jpackage) {
            Write-Warning "[DCC] jpackage was not found on PATH. Skipping app-image creation (fat JAR is ready in dist\)."
        }
        else {
            $InputDir = Join-Path $ProjectRoot "target\jpackage-input"
            $ImageOut = Join-Path $DistDir "app-image"
            if (Test-Path $InputDir) { Remove-Item -Recurse -Force $InputDir }
            New-Item -ItemType Directory -Path $InputDir | Out-Null
            Copy-Item -Path $JarSource -Destination (Join-Path $InputDir $JarName)

            Write-Host "[DCC] Building Windows app-image with jpackage..." -ForegroundColor Cyan
            & jpackage `
                --type app-image `
                --name "dcc-backend" `
                --app-version "0.1.0" `
                --input $InputDir `
                --main-jar $JarName `
                --dest $ImageOut `
                --win-console

            if ($LASTEXITCODE -ne 0) {
                throw "jpackage failed with exit code $LASTEXITCODE"
            }
            Write-Host "[DCC] Windows app-image created at: $ImageOut\dcc-backend" -ForegroundColor Green
        }
    }
}
finally {
    if ($BundledStatic -and (Test-Path $StaticDir)) {
        Remove-Item -Recurse -Force $StaticDir
    }
    Pop-Location
}
