param([string]$Jdk='C:\Program Files\Java\jdk-24')
$ErrorActionPreference='Stop'
$base=(Resolve-Path "$PSScriptRoot\..\..").Path
$old=(Resolve-Path "$base\..\jingjing-ledger-0.2.0-4G.1").Path
$work=Join-Path "$base\.work" ('legacy-'+[guid]::NewGuid().ToString('N'))
foreach($version in 'write','read'){
    $source=if($version -eq 'write'){"$old\android\src"}else{"$base\android\src"}
    $classes=Join-Path $work $version
    New-Item -ItemType Directory -Path $classes | Out-Null
    & "$Jdk\bin\javac.exe" --release 11 -encoding UTF-8 -d $classes "$source\Book.java" "$source\Archive.java" "$source\ExportPlan.java" "$PSScriptRoot\LegacyCheck.java"
    if($LASTEXITCODE){throw 'Compilation failed'}
    & "$Jdk\bin\java.exe" -cp $classes cn.jingjing.ledger.LegacyCheck $version $work
    if($LASTEXITCODE){throw "Legacy check failed: $version"}
}

$previous=(Resolve-Path "$base\..\jingjing-ledger-0.2.1").Path
foreach($direction in 'forward','backward'){
    $folder=Join-Path $work $direction
    foreach($action in 'write','read'){
        $source=if(($direction -eq 'forward') -eq ($action -eq 'write')){"$previous\android\src"}else{"$base\android\src"}
        $classes=Join-Path $folder $action
        New-Item -ItemType Directory -Path $classes | Out-Null
        & "$Jdk\bin\javac.exe" --release 11 -encoding UTF-8 -d $classes "$source\Book.java" "$source\Archive.java" "$source\ExportPlan.java" "$PSScriptRoot\AnchorArchiveCheck.java"
        if($LASTEXITCODE){throw 'Archive compilation failed'}
        & "$Jdk\bin\java.exe" -cp $classes cn.jingjing.ledger.AnchorArchiveCheck $action $folder $direction
        if($LASTEXITCODE){throw "Anchor archive check failed: $direction $action"}
    }
}
