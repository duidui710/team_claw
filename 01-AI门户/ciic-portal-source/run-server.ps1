# MateClaw Server launcher.
# Keep this file ASCII-only for Windows PowerShell 5.1 compatibility.

$mavenBin = "C:\Maven\apache-maven-3.9.16\bin"
if (Test-Path -LiteralPath $mavenBin) {
    $env:Path = "$mavenBin;$env:Path"
}

$tesseractBin = "C:\Program Files\Tesseract-OCR"
if (Test-Path -LiteralPath "$tesseractBin\tesseract.exe") {
    $env:Path = "$tesseractBin;$env:Path"
}

$mateClawTessdata = "$env:LOCALAPPDATA\MateClaw\tessdata"
if (Test-Path -LiteralPath $mateClawTessdata) {
    $env:TESSDATA_PREFIX = $mateClawTessdata
}

$popplerBin = "$env:LOCALAPPDATA\MateClaw\poppler\Library\bin"
if (Test-Path -LiteralPath "$popplerBin\pdftoppm.exe") {
    $env:Path = "$popplerBin;$env:Path"
}

Write-Host "========================================" -ForegroundColor Cyan
Write-Host "Starting MateClaw Server" -ForegroundColor Cyan
Write-Host "========================================" -ForegroundColor Cyan
Write-Host ""

# The launcher must be run from the repository root. Both the desktop launcher
# and run-server.bat set that working directory before Maven starts.
$serverPom = "mateclaw-server/pom.xml"
if (-not (Test-Path -LiteralPath $serverPom)) {
    Write-Error "Backend POM not found: $serverPom (cwd: $(Get-Location))"
    exit 1
}

Write-Host "Starting Spring Boot..." -ForegroundColor Green
$mavenFileArgument = "--file=$serverPom"
& mvn $mavenFileArgument spring-boot:run
exit $LASTEXITCODE
