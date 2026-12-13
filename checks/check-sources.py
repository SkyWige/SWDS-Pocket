"""Catch partial ZIP overlays before invoking Gradle."""
from pathlib import Path
import sys
import re
root=Path(__file__).resolve().parents[1]
src=root/"app/src/main/java/ru/skywige/swds"
required={
    "Api.kt":["fun open(ctx: Context, base: String", "ConnectionManager.withServer(", "ServerTrust.configure("],
    "ConnectionManager.kt":["Api.open(ctx, base,", "ReplicaScope.accepts("],
    "ServerTrust.kt":["fun configure(", "fun keyOf(", "fun matches("],
    "Prefs.kt":["fun serverPin(", "fun setServerPin(", "fun fileRoot("],
    "Discovery.kt":["Api.open(ctx,url,"],
    "Pages.kt":["Api.pair(act,u,", "p.setServerPin("],
    "MainActivity.kt":["ServerTrust.matches("],
    "WidgetPhoto.kt":["object WidgetPhoto"],
}
bad=[]
for file,markers in required.items():
    f=src/file
    content=f.read_text(encoding="utf-8") if f.exists() else ""
    if not all(x in content for x in markers):
        bad.append(file)
for path in src.rglob("*.kt"):
    if re.search(r"\b(?:clearServerPin|serverPins)\s*\(",path.read_text(encoding="utf-8")):
        bad.append(path.name)
if bad:
    sys.exit("Смешаны версии Pocket. Замените файлы из полного архива в app/src/main/java/ru/skywige/swds/ — "+", ".join(sorted(set(bad))))
if not (root/"app/ci-fallback.jks").is_file():sys.exit("Отсутствует app/ci-fallback.jks")
print("Pocket source set OK")
