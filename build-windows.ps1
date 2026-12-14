$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$FrontendDir = Join-Path $RootDir "frontend"
$BackendDir = Join-Path $RootDir "backend\backend"
$StaticDir = Join-Path $BackendDir "src\main\resources\static"
$IconPath = Join-Path $RootDir "gitpad.ico"
$OutputDir = Join-Path $RootDir "dist-windows"
$BundleDir = Join-Path $OutputDir "GitPad"
$ZipPath = Join-Path $OutputDir "GitPad-Windows-x64.zip"

Write-Host "=== [1/5] Building React Frontend ===" -ForegroundColor Cyan
Push-Location $FrontendDir
try {
    npm install
    if ($LASTEXITCODE -ne 0) { throw "npm install failed with exit code $LASTEXITCODE" }

    npm run build
    if ($LASTEXITCODE -ne 0) { throw "npm run build failed with exit code $LASTEXITCODE" }
} finally {
    Pop-Location
}

Write-Host "=== [2/5] Bundling Frontend into Spring Boot static/ ===" -ForegroundColor Cyan
if (Test-Path $StaticDir) {
    Remove-Item -Path $StaticDir -Recurse -Force
}
New-Item -ItemType Directory -Path $StaticDir -Force | Out-Null
Copy-Item -Path (Join-Path $FrontendDir "dist\*") -Destination $StaticDir -Recurse -Force

Write-Host "=== [3/5] Packaging Spring Boot Fat JAR ===" -ForegroundColor Cyan
Push-Location $BackendDir
try {
    & .\mvnw.cmd clean package -DskipTests
    if ($LASTEXITCODE -ne 0) { throw "Maven package failed with exit code $LASTEXITCODE" }
} finally {
    Pop-Location
}

$TargetDir = Join-Path $BackendDir "target"
$FatJar = Get-ChildItem -Path $TargetDir -Filter "*.jar" |
    Where-Object { $_.Name -notlike "*.jar.original" -and $_.Name -notlike "*-plain.jar" } |
    Select-Object -First 1

if (-not $FatJar) {
    throw "Could not find Spring Boot fat JAR in $TargetDir"
}

Write-Host "=== [4/5] Building Self-Contained Signed JRE via jlink ===" -ForegroundColor Cyan
$JLinkExe = $null
if ($env:JAVA_HOME) {
    $Candidate = Join-Path $env:JAVA_HOME "bin\jlink.exe"
    if (Test-Path $Candidate) {
        $JLinkExe = $Candidate
    }
}
if (-not $JLinkExe) {
    $Cmd = Get-Command jlink -ErrorAction SilentlyContinue
    if ($Cmd) { $JLinkExe = $Cmd.Source }
}
if (-not $JLinkExe) {
    throw "jlink.exe not found. Ensure JDK 21+ is installed and JAVA_HOME is set."
}

if (Test-Path $BundleDir) {
    Remove-Item -Path $BundleDir -Recurse -Force
}
$AppDir = Join-Path $BundleDir "app"
$RuntimeDir = Join-Path $BundleDir "runtime"
New-Item -ItemType Directory -Path $AppDir -Force | Out-Null

Copy-Item -Path $FatJar.FullName -Destination (Join-Path $AppDir "gitpad.jar") -Force
if (Test-Path $IconPath) {
    Copy-Item -Path $IconPath -Destination (Join-Path $BundleDir "gitpad.ico") -Force
}

$Modules = @(
    "java.base",
    "java.desktop",
    "java.instrument",
    "java.logging",
    "java.management",
    "java.naming",
    "java.net.http",
    "java.security.jgss",
    "java.sql",
    "java.xml",
    "jdk.crypto.ec",
    "jdk.unsupported",
    "jdk.zipfs"
) -join ","

& $JLinkExe `
    --add-modules $Modules `
    --strip-debug `
    --no-man-pages `
    --no-header-files `
    --compress=zip-6 `
    --output $RuntimeDir
if ($LASTEXITCODE -ne 0) { throw "jlink failed with exit code $LASTEXITCODE" }

# Create zero-console launcher using official signed javaw.exe (never quarantined by Defender)
$StartBat = @'
@echo off
cd /d "%~dp0"
start "" "%~dp0runtime\bin\javaw.exe" -jar "%~dp0app\gitpad.jar"
'@
Set-Content -Path (Join-Path $BundleDir "Start-GitPad.bat") -Value $StartBat -Encoding ASCII

# Create Desktop shortcut generator with GitPad transparent icon
$ShortcutBat = @'
@echo off
set "GP_TARGET=%~dp0runtime\bin\javaw.exe"
set "GP_JAR=%~dp0app\gitpad.jar"
set "GP_ICON=%~dp0gitpad.ico"
set "GP_WORKDIR=%~dp0"
powershell -NoProfile -Command "$ws = New-Object -ComObject WScript.Shell; $s = $ws.CreateShortcut([Environment]::GetFolderPath('Desktop') + '\GitPad.lnk'); $s.TargetPath = $env:GP_TARGET; $s.Arguments = '-jar \"' + $env:GP_JAR + '\"'; $s.WorkingDirectory = $env:GP_WORKDIR; if (Test-Path $env:GP_ICON) { $s.IconLocation = $env:GP_ICON }; $s.Save()"
echo Desktop shortcut created: GitPad.lnk
pause
'@
Set-Content -Path (Join-Path $BundleDir "Create-Desktop-Shortcut.bat") -Value $ShortcutBat -Encoding ASCII

Write-Host "=== [5/5] Creating Portable Release Archive ===" -ForegroundColor Cyan
if (Test-Path $ZipPath) {
    Remove-Item -Path $ZipPath -Force
}
Compress-Archive -Path $BundleDir -DestinationPath $ZipPath -CompressionLevel Optimal

Write-Host ""
Write-Host "BUILD COMPLETE!" -ForegroundColor Green
Write-Host "Portable folder : $BundleDir" -ForegroundColor Green
Write-Host "Launcher        : $(Join-Path $BundleDir 'Start-GitPad.bat')" -ForegroundColor Green
Write-Host "GitHub Release  : $ZipPath" -ForegroundColor Green
