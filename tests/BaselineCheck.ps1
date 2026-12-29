$ErrorActionPreference='Stop'
$root=(Resolve-Path "$PSScriptRoot\..\..").Path
$dirs=@(Get-ChildItem -LiteralPath $root -Directory -Filter 'jingjing-ledger*' | Where-Object { $_.Name -match '^jingjing-ledger(-0\.(1\..*|2\.(0.*|1)))?$' })
if($dirs.Count -ne 15){throw "Expected 15 historical directories"}
$lines=$dirs | ForEach-Object {
  Get-ChildItem -LiteralPath $_.FullName -Recurse -File -Force | ForEach-Object {
    (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash+'  '+$_.FullName.Substring($root.Length+1)
  }
} | Sort-Object

$utf8=New-Object System.Text.UTF8Encoding($true)
$bytes=$utf8.GetPreamble()+$utf8.GetBytes(($lines -join "`r`n")+"`r`n")
$sha=[System.Security.Cryptography.SHA256]::Create()
try {$digest=[BitConverter]::ToString($sha.ComputeHash([byte[]]$bytes)).Replace('-','')}finally{$sha.Dispose()}
if($lines.Count -ne 654 -or $digest -ne '722B93E0ABBC6F1F588E7A68A889438BC43AF602EAF2F6ACF93808A10DE6FF1A'){
    throw "Baseline changed or unavailable: $($lines.Count) files, $digest"
}
"PASS 15 directories, $($lines.Count) historical files: $digest"

