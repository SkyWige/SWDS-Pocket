"""SQLite contract test for the Pocket restore algorithm. Run from Android project root."""
import re, sqlite3, json, gzip
from pathlib import Path
src=Path("app/src/main/java/ru/skywige/swds")
store=(src/"SubServer.kt").read_text()
backup=(src/"ReplicaBackup.kt").read_text()
db=sqlite3.connect(":memory:")
for sql in re.findall(r'CREATE TABLE (?:records|meta|kv) [^"]+',store):
    db.execute(sql)
columns={key:re.findall(r'"([^"]+)"',raw) for key,raw in re.findall(r'"(\w+)" to listOf\(([^)]+)\)',backup)}
def restore(blob):
    with db:
        db.execute("DELETE FROM records WHERE dirty=0")
        for line in gzip.decompress(blob).decode().splitlines():
            table,*row=json.loads(line)
            if table=="records" and (int(row[4]) or db.execute("SELECT dirty FROM records WHERE dataset=? AND uid=?",row[:2]).fetchone()):
                continue
            db.execute(f"INSERT INTO {table} ({','.join(columns[table])}) VALUES ({','.join('?'*len(row))})",row)
def seed(uid,dirty):
    return ["records","wallet",uid,"{}",None,str(dirty),"0","123"]
db.execute("INSERT INTO records VALUES('wallet','a','local',NULL,1,0,456)")
db.execute("INSERT INTO records VALUES('wallet','b','old',NULL,0,0,456)")
db.commit()
raw="\n".join(map(json.dumps,[seed("a",0),seed("c",1),seed("d",0)]))
try:
    restore(gzip.compress((raw+"\n[").encode()))
    raise AssertionError("corrupt backup accepted")
except json.JSONDecodeError:
    assert db.execute("SELECT data FROM records WHERE uid='b'").fetchone()==("old",)
restore(gzip.compress(raw.encode()))
assert db.execute("SELECT uid,data,base,dirty FROM records ORDER BY uid").fetchall()==[("a","local",None,1),("d","{}",None,0)]
print("SQLite restore contract OK")
