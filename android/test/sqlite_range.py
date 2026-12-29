"""Compile the Android transaction methods against a host adapter and execute their SQL."""
import json
import sqlite3
import subprocess
import sys
from pathlib import Path

test = Path(__file__).resolve().parent
src = test.parent / "src"
jdk, work, jar = map(Path, sys.argv[1:])
books = (src / "Books.java").read_text("utf-8")
sync = (src / "Sync.java").read_text("utf-8")


def block(text, start, end):
    pos = text.index(start)
    return text[pos:text.index(end, pos)]


methods = block(books, "public void onCreate", "    void save(") + books[books.index("int deleteRange("):books.rindex("}")]
assert methods.count("validate(proposed)") == 1
queue = block(sync, "static String scalar(", "    static String status(") + block(sync, "static String hash(", "    static class Stop")
template = (test / "SQLiteRange.java.template").read_text("utf-8")
java = work / "SQLiteRange.java"
java.write_text(template.replace("/* BOOKS */", methods).replace("/* SYNC */", queue), "utf-8")
subprocess.run([jdk / "bin/javac.exe", "--release", "11", "-encoding", "UTF-8", "-cp", jar,
                "-d", work, src / "Book.java", src / "SyncLogic.java", java], check=True)
db = sqlite3.connect(":memory:", isolation_level=None)
with subprocess.Popen([jdk / "bin/java.exe", "-Dfile.encoding=UTF-8", "-cp", f"{work};{jar}",
                       "cn.jingjing.ledger.SQLiteRange"], stdin=subprocess.PIPE,
                      stdout=subprocess.PIPE, text=True, encoding="utf-8") as proc:
    for line in proc.stdout:
        sql, args = json.loads(line)
        try:
            cursor = db.execute(sql, args)
            reply = json.dumps(cursor.fetchall() if cursor.description else [cursor.rowcount])
        except sqlite3.Error as error:
            reply = "ERROR " + str(error)
        print(reply, file=proc.stdin, flush=True)
    sys.exit(proc.wait())
