param(
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]] $GradleArgs
)


$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$cache = Join-Path $root ".build-cache"
$gradleHome = Join-Path $cache "gradle"
$androidHome = Join-Path $cache "android"
$tmp = Join-Path $root ".build-tmp"

New-Item -ItemType Directory -Force -Path $gradleHome, $androidHome, $tmp | Out-Null

$env:GRADLE_USER_HOME = $gradleHome
$env:ANDROID_USER_HOME = $androidHome
$env:TMP = $tmp
$env:TEMP = $tmp
$env:TMPDIR = $tmp

# 为临时目录加引号，确保 JVM 将含空格的路径作为一个参数读取。
$javaTmpOption = '-Djava.io.tmpdir="' + $tmp + '"'
if ([string]::IsNullOrEmpty($env:JAVA_TOOL_OPTIONS)) {
    $env:JAVA_TOOL_OPTIONS = $javaTmpOption
} else {
    $env:JAVA_TOOL_OPTIONS = $env:JAVA_TOOL_OPTIONS + ' ' + $javaTmpOption
}

# 仅脚本构建启用严格路径校验。
$env:AO3READER_STRICT_WORKSPACE = "1"

Write-Host "GRADLE_USER_HOME=$env:GRADLE_USER_HOME"
Write-Host "ANDROID_USER_HOME=$env:ANDROID_USER_HOME"
Write-Host "TMP=$env:TMP"
Write-Host "JAVA_TOOL_OPTIONS=$env:JAVA_TOOL_OPTIONS"

& (Join-Path $root "gradlew.bat") @GradleArgs
if ($LASTEXITCODE) { exit $LASTEXITCODE }
