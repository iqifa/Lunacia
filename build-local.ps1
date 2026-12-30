# Windows standalone build. Uses only the JDK and the Android SDK.
param(
  [string] $Jdk = $env:JAVA_HOME,
  [string] $Platform = "$env:ANDROID_HOME\platforms\android-35",
  [string] $Tools = "$env:ANDROID_HOME\build-tools\35.0.0",
  [string] $Destination = "$PSScriptRoot\build-local",
  [switch] $Preview
)
$ErrorActionPreference = 'Stop'
function Invoke-QingyanTool {
    param([string]$File, [string[]]$Arguments)
    & $File @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$File exited with code $LASTEXITCODE" }
}
# Use the locally unpacked tools when no SDK/JDK has been configured.
$localTools = "$PSScriptRoot\build-local\tools"
if (!$Jdk) {
    $Jdk = Get-ChildItem -Directory -LiteralPath "$localTools\jdk17" -Filter 'jdk-17*' |
        Where-Object { Test-Path -LiteralPath "$($_.FullName)\bin\javac.exe" } |
        Select-Object -First 1 -ExpandProperty FullName
}
if (!$env:ANDROID_HOME) {
    if (!$PSBoundParameters.ContainsKey('Platform')) { $Platform = "$localTools\platform-35_r02\android-35" }
    if (!$PSBoundParameters.ContainsKey('Tools')) { $Tools = "$localTools\build-tools_r35_windows\android-15" }
}
$Jdk = (Resolve-Path -LiteralPath $Jdk).Path
$Platform = (Resolve-Path -LiteralPath $Platform).Path
$Tools = (Resolve-Path -LiteralPath $Tools).Path
$Destination = (New-Item -ItemType Directory -Force -Path $Destination).FullName
$build = (New-Item -ItemType Directory -Path (Join-Path $Destination ([Guid]::NewGuid().ToString('N')))).FullName
$main = "$PSScriptRoot\app\src\main"
$android = "$Platform\android.jar"
$bin = "$Jdk\bin"
$package = 'cn.qingyan.chat'
$definition = [IO.File]::ReadAllText("$main\AndroidManifest.xml").Replace('<manifest ', "<manifest package=""$package"" ")
if ($Preview) {
    $mainLabel = [string]::new([char[]]@(0x8F7B,0x8A00))
    $previewLabel = [string]::new([char[]]@(0x8F7B,0x8A00,0x4F53,0x9A8C,0x7248))
    $definition = $definition.Replace('package="cn.qingyan.chat"','package="cn.qingyan.chat.preview"').Replace('android:name=".','android:name="cn.qingyan.chat.').Replace("android:label=""$mainLabel""","android:label=""$previewLabel""")
}
[IO.File]::WriteAllText("$build\AndroidManifest.xml",$definition,[Text.UTF8Encoding]::new($false))
Invoke-QingyanTool "$Tools\aapt2.exe" @('compile','--dir',"$main\res",'-o',"$build\res.zip")
Invoke-QingyanTool "$Tools\aapt2.exe" @('link','-I',$android,'--min-sdk-version','26','--target-sdk-version','35','--version-code','4','--version-name','3.0.0','--manifest',"$build\AndroidManifest.xml",'-A',"$main\assets",'-o',"$build\raw.apk","$build\res.zip")
$sources=(Get-ChildItem -Recurse -LiteralPath "$main\java" -Filter '*.java').FullName
$null=New-Item -ItemType Directory -Path "$build\classes","$build\dex"
Invoke-QingyanTool "$bin\javac.exe" (@('-J-Duser.language=en','-encoding','UTF-8','-g:none','-source','8','-target','8','-bootclasspath',"$android;$Tools\core-lambda-stubs.jar",'-d',"$build\classes") + $sources)
Invoke-QingyanTool "$bin\jar.exe" @('cf',"$build\classes.jar",'-C',"$build\classes",'.')
Invoke-QingyanTool "$bin\java.exe" @('-cp',"$Tools\lib\d8.jar",'com.android.tools.r8.D8','--release','--min-api','26','--lib',$android,'--output',"$build\dex","$build\classes.jar")
Invoke-QingyanTool "$bin\jar.exe" @('uf',"$build\raw.apk",'-C',"$build\dex",'classes.dex')
Invoke-QingyanTool "$Tools\zipalign.exe" @('-p','4',"$build\raw.apk","$build\aligned.apk")
$keyFile="$Destination\local.p12"
$passFile="$Destination\local.pass"
# Preserve this directory privately for future updates. Never distribute the signing material.
if (!(Test-Path -LiteralPath $keyFile)) {
    $bytes=New-Object byte[] 32
    $rng=[System.Security.Cryptography.RandomNumberGenerator]::Create()
    $rng.GetBytes($bytes)
    $rng.Dispose()
    [IO.File]::WriteAllText($passFile,[Convert]::ToBase64String($bytes),[Text.Encoding]::ASCII)
    Invoke-QingyanTool "$bin\keytool.exe" @('-genkeypair','-noprompt','-keystore',$keyFile,'-storetype','PKCS12','-storepass:file',$passFile,'-keypass:file',$passFile,'-alias','qingyan','-keyalg','RSA','-keysize','3072','-validity','10000','-dname','CN=Qingyan Personal Build')
}
$apk=if ($Preview) { "$Destination\Qingyan-3.0-preview.apk" } else { "$Destination\Qingyan-3.0.apk" }
Invoke-QingyanTool "$bin\java.exe" @('-jar',"$Tools\lib\apksigner.jar",'sign','--ks',$keyFile,'--ks-key-alias','qingyan','--ks-pass',"file:$passFile",'--v4-signing-enabled','false','--out',$apk,"$build\aligned.apk")
Invoke-QingyanTool "$bin\java.exe" @('-jar',"$Tools\lib\apksigner.jar",'verify','--verbose','--print-certs',$apk)
Invoke-QingyanTool "$Tools\zipalign.exe" @('-c','-p','4',$apk)
Invoke-QingyanTool "$Tools\aapt2.exe" @('dump','badging',$apk)
Get-FileHash -LiteralPath $apk -Algorithm SHA256
