# Offline Java 8 checks. org.json is supplied by Android in the APK.
param(
    [string] $Jdk = $env:JAVA_HOME,
    [string] $Json = "$PSScriptRoot\json.jar"
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if (!$Jdk) {
    $Jdk = Get-ChildItem -Directory -LiteralPath "$root\build-local\tools\jdk17" -Filter 'jdk-17*' |
        Where-Object { Test-Path -LiteralPath "$($_.FullName)\bin\javac.exe" } |
        Select-Object -First 1 -ExpandProperty FullName
}
if (!$PSBoundParameters.ContainsKey('Json') -and !(Test-Path -LiteralPath $Json)) {
    $Json = "$root\build-local\tools\json.jar"
}
$Json = (Resolve-Path -LiteralPath $Json).Path
$classes = (New-Item -ItemType Directory -Force -Path "$PSScriptRoot\bin").FullName
$tests = Get-ChildItem -File -LiteralPath $PSScriptRoot -Filter '*Test.java'
& "$Jdk\bin\javac.exe" --release 8 -encoding UTF-8 -cp $Json -sourcepath "$root\app\src\main\java" -d $classes $tests.FullName
if ($LASTEXITCODE -ne 0) { throw "JVM test compilation failed" }
foreach ($test in $tests) {
    & "$Jdk\bin\java.exe" -cp "$Json;$classes" "cn.qingyan.chat.$($test.BaseName)"
    if ($LASTEXITCODE -ne 0) { throw "$($test.BaseName) failed" }
}
