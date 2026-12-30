#!/usr/bin/env python3
"""Build the deterministic source-only finite numeric kit; no server code."""
import hashlib
import io
import sys
import tarfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PATHS = sorted([
    "src/main/groovy/org/ferrite/query/AggregationType.groovy",
    "src/main/groovy/org/ferrite/query/FiniteDyadicSum.groovy",
    "src/main/groovy/org/ferrite/query/WindowSummary.groovy",
    "study/finite-stats/FiniteStatsCli.groovy",
    "study/finite-stats/run.sh",
    "study/finite-stats/package.py",
    "study/finite-stats/verify.py",
    "study/finite-stats/README.md",
])
def add(archive, name, data, mode=0o644):
    info = tarfile.TarInfo(name)
    info.size = len(data)
    info.mode = mode
    info.uid = info.gid = info.mtime = 0
    archive.addfile(info, io.BytesIO(data))

def package(out):
    out.parent.mkdir(parents=True, exist_ok=True)
    entries = [(name, (ROOT / name).read_bytes()) for name in PATHS]
    manifest = "".join(f"{hashlib.sha256(data).hexdigest()}  {name}\n" for name, data in entries).encode()
    with tarfile.open(out, "w", format=tarfile.USTAR_FORMAT) as archive:
        for name,data in entries:
            add(archive,name,data,0o755 if name.endswith("run.sh") else 0o644)
        add(archive,"SHA256SUMS",manifest)

if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("usage: package.py OUTPUT.tar")
    package(Path(sys.argv[1]))
