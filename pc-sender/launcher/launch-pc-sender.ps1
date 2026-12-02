$ErrorActionPreference = "Stop"

$Port = 18424
$Url = "http://127.0.0.1:$Port"
$RepoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$DataDir = Join-Path $RepoRoot "pc-sender\data"
$LibDir = Join-Path $RepoRoot "pc-sender\build\install\pc-sender\lib"

function Show-ErrorBox([string]$Message) {
    Add-Type -AssemblyName System.Windows.Forms | Out-Null
    [System.Windows.Forms.MessageBox]::Show(
        $Message,
        "GemGemGen PC 송신기",
        [System.Windows.Forms.MessageBoxButtons]::OK,
        [System.Windows.Forms.MessageBoxIcon]::Error
    ) | Out-Null
}

function Test-ServerHealthy {
    try {
        $resp = Invoke-WebRequest -Uri "$Url/api/health" -UseBasicParsing -TimeoutSec 1
        return $resp.StatusCode -eq 200
    } catch {
        return $false
    }
}

if (Test-ServerHealthy) {
    Start-Process $Url
    exit 0
}

if (-not (Test-Path $LibDir) -or ((Get-ChildItem -Path $LibDir -Filter "*.jar" -ErrorAction SilentlyContinue | Measure-Object).Count -eq 0)) {
    Push-Location $RepoRoot
    try {
        & "$RepoRoot\gradlew.bat" :pc-sender:installDist --no-daemon | Out-Null
        if ($LASTEXITCODE -ne 0) {
            Show-ErrorBox "PC 송신기 빌드에 실패했습니다. Android Studio 또는 터미널에서 gradlew :pc-sender:installDist 를 확인해주세요."
            exit 1
        }
    } finally {
        Pop-Location
    }
}

$Candidates = New-Object System.Collections.Generic.List[string]
$Candidates.Add("C:\Program Files\Android\Android Studio\jbr\bin\javaw.exe")
if ($env:JAVA_HOME) {
    $Candidates.Add((Join-Path $env:JAVA_HOME "bin\javaw.exe"))
}
$FromPath = Get-Command "javaw.exe" -ErrorAction SilentlyContinue
if ($FromPath) {
    $Candidates.Add($FromPath.Source)
}

$Javaw = $Candidates | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $Javaw) {
    Show-ErrorBox "Java 실행 파일(javaw.exe)을 찾지 못했습니다. Android Studio JBR 또는 JDK 17 이상이 필요합니다."
    exit 1
}

New-Item -ItemType Directory -Force -Path $DataDir | Out-Null
$Classpath = Join-Path $LibDir "*"
$ArgList = @(
    "-Dfile.encoding=UTF-8",
    "-cp", "`"$Classpath`"",
    "com.example.gemgemgen.pcsender.MainKt",
    "--port", "$Port",
    "--data-dir", "`"$DataDir`""
)

Start-Process -FilePath $Javaw -ArgumentList $ArgList -WorkingDirectory $RepoRoot -WindowStyle Hidden | Out-Null

$Deadline = (Get-Date).AddSeconds(12)
while ((Get-Date) -lt $Deadline) {
    if (Test-ServerHealthy) {
        Start-Process $Url
        exit 0
    }
    Start-Sleep -Milliseconds 250
}

$LogPath = Join-Path $DataDir "pc-sender.log"
Show-ErrorBox "PC 송신기 서버가 응답하지 않습니다.`n로그 파일을 확인해주세요: $LogPath"
exit 1
