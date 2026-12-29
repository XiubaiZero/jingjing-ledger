param([string]$Jdk='C:\Program Files\Java\jdk-24')
$ErrorActionPreference='Stop'
$source=Get-Content -Raw -Encoding UTF8 "$PSScriptRoot\..\src\Books.java"
$ddl=([regex]::Matches($source,'db\.execSQL\("(CREATE [^"]+)"\)') | ForEach-Object {$_.Groups[1].Value+';'}) -join [Environment]::NewLine
$migration=([regex]::Match($ddl,'CREATE TABLE IF NOT EXISTS balance_anchor[^;]+;')).Value
if(!$migration -or $source -match 'ALTER\s+TABLE' -or $source -notmatch 'if\(from<2\)migrate' -or $source -notmatch 'null,3\)'){throw 'Unsafe schema'}
$ddl=($ddl.Replace($migration,'') -split '[\r\n]+' | Where-Object {$_}) -join [Environment]::NewLine
$old=Join-Path $PSScriptRoot '..\..\..\jingjing-ledger-0.2.0-4G.1\android\src\Books.java'
if(Test-Path -LiteralPath $old){
    $v2=([regex]::Matches((Get-Content -Raw -Encoding UTF8 -LiteralPath $old),'db\.execSQL\("(CREATE [^"]+)"\)') | ForEach-Object {$_.Groups[1].Value+';'}) -join [Environment]::NewLine
    if($v2.Trim() -ne $ddl.Trim()){throw 'Unexpected v2 schema changes'}
    $ddl=$v2
}
$sql=@"
.bail on
$ddl
CREATE TABLE verify(val INTEGER NOT NULL CHECK(val=1));
INSERT INTO identity VALUES(0,'actual'),(1,'testing');
INSERT INTO entries VALUES(0,'a',1,0,0,0,0,1850,1,'','','','');
INSERT INTO entries VALUES(0,'b',1,0,0,0,2,2000,1,'','','','');
INSERT INTO entries VALUES(0,'c',1,0,0,1,1,1600,1,'','','','');
INSERT INTO entries VALUES(0,'d',1,0,1,0,0,10000,1,'','','','');
INSERT INTO entries VALUES(0,'e',1,0,2,0,0,500,1,'','','a','');
INSERT INTO entries VALUES(0,'f',1,1,0,0,1,999,1,'','','','');
INSERT INTO entries VALUES(0,'g',1,2,0,0,1,999,1,'','','','');
INSERT INTO entries VALUES(0,'h',1,0,3,0,0,999,1,'','','','');
INSERT INTO entries VALUES(1,'a',1,0,0,0,0,1850,1,'','','','');
PRAGMA user_version=2;
INSERT INTO queue(book,id,rev,event,body) VALUES('actual','a',1,'evt','synthetic');
INSERT INTO mirror VALUES('actual','a',1,'upsert','line','synthetic');
CREATE TEMP TABLE before AS SELECT * FROM entries;
INSERT INTO verify SELECT user_version=2 FROM pragma_user_version;
INSERT INTO verify SELECT count(*)=0 FROM sqlite_master WHERE name='balance_anchor';
BEGIN;
$migration
PRAGMA user_version=3;
COMMIT;
$migration
INSERT INTO verify SELECT user_version=3 FROM pragma_user_version;
INSERT INTO verify SELECT count(*)=9 FROM entries;
INSERT INTO verify SELECT count(*)=0 FROM (SELECT * FROM before EXCEPT SELECT * FROM entries);
INSERT INTO verify SELECT count(*)=1 FROM queue WHERE book='actual' AND id='a' AND rev=1 AND event='evt' AND body='synthetic';
INSERT INTO verify SELECT count(*)=1 FROM mirror WHERE book='actual' AND id='a' AND rev=1 AND op='upsert' AND line='line' AND body='synthetic';
INSERT INTO balance_anchor VALUES(0,-50000,1,5050,999);
INSERT INTO verify SELECT count(*)=1 FROM balance_anchor WHERE scope=0 AND anchor_fen=-50000 AND anchor_day=1 AND anchor_day_net_fen=5050 AND updated_at=999;
INSERT OR IGNORE INTO balance_anchor VALUES(1,0,0,0,1);
INSERT INTO verify SELECT changes()=0;
INSERT OR REPLACE INTO balance_anchor VALUES(0,0,1,0,1000);
INSERT INTO verify SELECT count(*)=1 FROM balance_anchor WHERE anchor_fen=0;
BEGIN;
INSERT INTO entries VALUES(0,'import',1,0,0,0,0,1,1,'','','','');
INSERT OR IGNORE INTO entries SELECT * FROM entries WHERE id='import';
ROLLBACK;
INSERT INTO verify SELECT count(*)=9 FROM entries;
INSERT INTO verify SELECT count(*)=1 FROM queue;
CREATE VIEW counts AS SELECT count(*) AS n,sum(CASE WHEN kind=0 THEN -fen ELSE fen END) AS net FROM entries WHERE scope=0 AND state=0 AND kind<>3;
INSERT INTO verify SELECT n=5 AND net=5050 FROM counts;
BEGIN;
UPDATE entries SET fen=1805,rev=2 WHERE scope=0 AND id='a' AND rev=1;
INSERT INTO changes VALUES(0,'a',2,'edit',1);
ROLLBACK;
INSERT INTO verify SELECT n=5 AND net=5050 FROM counts;
INSERT INTO verify SELECT count(*)=0 FROM changes;
UPDATE entries SET fen=1805,rev=2 WHERE scope=0 AND id='a' AND rev=1;
INSERT INTO verify SELECT n=5 AND net=5095 FROM counts;
UPDATE entries SET fen=1 WHERE scope=0 AND id='a' AND rev=1;
INSERT INTO verify SELECT changes()=0;
UPDATE entries SET state=3,rev=2 WHERE scope=0 AND id='c';
INSERT INTO verify SELECT n=4 AND net=6695 FROM counts;
INSERT INTO verify SELECT fen=1850 FROM entries WHERE scope=1 AND id='a';
DELETE FROM entries WHERE scope=1;
INSERT INTO verify SELECT n=4 AND net=6695 FROM counts;
INSERT OR IGNORE INTO entries SELECT * FROM entries WHERE scope=0;
INSERT INTO verify SELECT changes()=0;
SELECT 'PASS '||count(*)||' SQLite checks' FROM verify;
PRAGMA integrity_check;
"@
$res=$sql | & sqlite3 -batch ':memory:'
if($LASTEXITCODE -ne 0 -or $res -notcontains 'ok' -or $res -notcontains 'PASS 21 SQLite checks'){throw 'SQLite checks failed'}
$res

$base=(Resolve-Path "$PSScriptRoot\..\..").Path
$python="$base\..\jingjing-build\venv-astrbot-4e\Scripts\python.exe"
$jar=$env:WHALE_JSON_TEST_JAR
if(!$jar){$jar="$env:USERPROFILE\.m2\repository\com\vaadin\external\google\android-json\0.0.20131108.vaadin1\android-json-0.0.20131108.vaadin1.jar"}
$work=Join-Path "$base\.work" ('sqlite-'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $work | Out-Null
& $python -B "$PSScriptRoot\sqlite_range.py" $Jdk $work $jar
if($LASTEXITCODE){throw 'SQLite range regression failed'}
