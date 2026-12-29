param(
    [string]$Jdk='C:\Program Files\Java\jdk-24',
    [string]$Sdk="$PSScriptRoot\..\..\fish-probe-build",
    [string]$Tools="$Sdk\android-16",
    [string]$Platform="$Sdk\android-36\android.jar",
    [string]$OutApk=''
)
$ErrorActionPreference="Stop"
function Run-BuildTool([string]$Command, [string[]]$Arguments) {
    & $Command @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Build failed $Command ($LASTEXITCODE)" }
}
$outDir="$PSScriptRoot\..\..\jingjing-build"
$work=Join-Path "$PSScriptRoot\..\.work" ('out-'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path "$work\classes","$work\test","$work\dex","$work\gen" | Out-Null
$java="$Jdk\bin\java.exe"
$javac="$Jdk\bin\javac.exe"
$aapt="$Tools\aapt2.exe"
$sign="$Tools\lib\apksigner.jar"
$final=if($OutApk){$OutApk}else{Join-Path (Split-Path $PSScriptRoot -Parent) 'Jingjing-0.2.2.apk'}
$finalDir=Split-Path $final -Parent
if($finalDir -and !(Test-Path -LiteralPath $finalDir)){New-Item -ItemType Directory -Path $finalDir -Force | Out-Null}
Run-BuildTool $javac @('--release','11','-encoding','UTF-8','-d',"$work\test","$PSScriptRoot\src\CleanPolicy.java","$PSScriptRoot\test\CleanCheck.java")
Run-BuildTool $java @('-cp',"$work\test",'cn.jingjing.ledger.CleanCheck')
$json=$env:WHALE_JSON_TEST_JAR
if(!$json){$json="$env:USERPROFILE\.m2\repository\com\vaadin\external\google\android-json\0.0.20131108.vaadin1\android-json-0.0.20131108.vaadin1.jar"}
if(!(Test-Path -LiteralPath $json)){throw 'Set WHALE_JSON_TEST_JAR to an Android-compatible org.json jar for host tests.'}
Run-BuildTool $javac @('--release','11','-encoding','UTF-8','-cp',$json,'-d',"$work\test","$PSScriptRoot\src\Book.java","$PSScriptRoot\src\Vision.java","$PSScriptRoot\src\DeepSeek.java","$PSScriptRoot\test\VisionCheck.java")
Run-BuildTool $java @('-cp',"$work\test;$json",'cn.jingjing.ledger.VisionCheck')
Run-BuildTool $javac @('--release','11','-encoding','UTF-8','-cp',"$work\test;$json",'-d',"$work\test","$PSScriptRoot\test\TransportCheck.java")
Run-BuildTool $java @('-cp',"$work\test;$json",'cn.jingjing.ledger.TransportCheck')
Run-BuildTool $javac @('--release','11','-encoding','UTF-8','-cp',"$work\test",'-d',"$work\test","$PSScriptRoot\src\Logic.java","$PSScriptRoot\src\Book.java","$PSScriptRoot\src\Archive.java","$PSScriptRoot\src\ExportPlan.java","$PSScriptRoot\src\SyncLogic.java","$PSScriptRoot\test\BackupCheck.java","$PSScriptRoot\test\BookCheck.java","$PSScriptRoot\test\Check.java","$PSScriptRoot\test\SyncCheck.java")
Run-BuildTool $java @('-cp',"$work\test",'cn.jingjing.ledger.BackupCheck')
Run-BuildTool $java @('-cp',"$work\test",'cn.jingjing.ledger.BookCheck')
Run-BuildTool $java @('-cp',"$work\test",'cn.jingjing.ledger.Check')
Run-BuildTool $java @('-cp',"$work\test",'cn.jingjing.ledger.SyncCheck')
$checks=@('BalanceCheck','PieChartCheck','WechatImportCheck')
$logic=@('PieChart','WechatImport')
$extra=@($logic | ForEach-Object {"$PSScriptRoot\src\$_.java"})+@(($checks+@('BillXml')) | ForEach-Object {"$PSScriptRoot\test\$_.java"})
Run-BuildTool $javac (@('--release','11','-encoding','UTF-8','-cp',"$work\test",'-d',"$work\test")+$extra)
foreach($check in $checks){Run-BuildTool $java @('-cp',"$work\test","cn.jingjing.ledger.$check")}
Run-BuildTool $aapt @('compile','--dir',"$PSScriptRoot\res",'-o',"$work\res.zip")
Run-BuildTool $aapt @('link','-I',$Platform,'--manifest',"$PSScriptRoot\AndroidManifest.xml",'--java',"$work\gen",'-o',"$work\app.apk","$work\res.zip")
$files=@(Get-ChildItem -Recurse -Path "$PSScriptRoot\src","$work\gen" -Filter '*.java' | ForEach-Object {$_.FullName})
Run-BuildTool $javac (@('--release','11','-encoding','UTF-8','-g:none','-classpath',$Platform,'-d',"$work\classes")+$files)
Run-BuildTool "$Jdk\bin\jar.exe" @('cf',"$work\classes.jar",'-C',"$work\classes",'.')
Run-BuildTool $java @('-cp',"$Tools\lib\d8.jar",'com.android.tools.r8.D8','--release','--min-api','33','--lib',$Platform,'--output',"$work\dex","$work\classes.jar")
Run-BuildTool "$Jdk\bin\jar.exe" @('uf',"$work\app.apk",'-C',"$work\dex",'classes.dex')
Run-BuildTool "$Tools\zipalign.exe" @('-f','4',"$work\app.apk","$work\aligned.apk")
$key=Join-Path $outDir 'local-test.p12'
$passfile=Join-Path $outDir 'local-test.pass'
if(!(Test-Path -LiteralPath $key) -or !(Test-Path -LiteralPath $passfile)){throw 'Original local signing credentials required'}
try {
    $env:WHALE_TEST_PASSWORD=[IO.File]::ReadAllText($passfile)
    Run-BuildTool $java @('-jar',$sign,'sign','--ks',$key,'--ks-pass','env:WHALE_TEST_PASSWORD','--v4-signing-enabled','false','--out',$final,"$work\aligned.apk")
} finally {Remove-Item Env:\WHALE_TEST_PASSWORD -ErrorAction SilentlyContinue}
Run-BuildTool $java @('-jar',$sign,'verify','--verbose','--print-certs',$final)
Run-BuildTool "$Tools\zipalign.exe" @('-c','4',$final)
Run-BuildTool $aapt @('dump','permissions',$final)
Get-FileHash -LiteralPath $final -Algorithm SHA256 | Format-List
