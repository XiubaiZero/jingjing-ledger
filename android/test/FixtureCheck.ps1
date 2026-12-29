param([string]$Jdk='C:\Program Files\Java\jdk-24')
$ErrorActionPreference='Stop'
$base=(Resolve-Path "$PSScriptRoot\..\..").Path
$python="$base\..\jingjing-build\venv-astrbot-4e\Scripts\python.exe"
$folder=& $python -B "$base\tests\make_fixtures.py"
if($LASTEXITCODE){throw 'Generator failed'}
foreach($name in 'bill.xlsx','utf-8-sig.csv','gb18030.csv','bill.zip'){
    if(!(Test-Path -LiteralPath (Join-Path $folder $name) -PathType Leaf)){throw "Missing $name"}
}
$src="$base\android\src"
& "$Jdk\bin\javac.exe" --release 11 -encoding UTF-8 -d $folder "$src\Book.java" "$src\SyncLogic.java" "$src\WechatImport.java" "$PSScriptRoot\BillXml.java" "$PSScriptRoot\FixtureCheck.java"
if($LASTEXITCODE){throw 'Compilation failed'}
& "$Jdk\bin\java.exe" -cp $folder cn.jingjing.ledger.FixtureCheck $folder
if($LASTEXITCODE){throw 'Fixture check failed'}
"QA files: $folder"
