#!/usr/bin/env python3
"""Offline packager. Private Ed25519 key never goes to the server or repository."""
import argparse
import json
import subprocess
import tempfile
import zipfile
from pathlib import Path
from bundle import file_digest, manifest_check, inspect, KEY_TOOL

def build(source, packs, mode, version, sequence, previous, key, public_key, output, passphrase_file=None):
    source, output = Path(source), Path(output)
    payload = {}
    for p in sorted(source.glob("*.py")):
        if p.name not in ("db-init.py",):
            payload["app/"+p.name] = p
    for name in ("records.sql","otp.html","requirements.txt"):
        payload["app/"+name] = source/name
    if mode == "replace":
        for p in sorted(Path(packs).rglob("*.jsonl.gz")):
            name = "packs/"+p.name
            if name in payload:
                raise ValueError("Duplicate pack name")
            payload[name] = p
    if any(p.is_symlink() or not p.is_file() for p in payload.values()):
        raise ValueError("Payload must contain regular files")
    m = manifest_check({"schema":1,"product":"luna-nest-server","version":version,"sequence":sequence,
                        "from":[{"api_sha256":x[0],"records_sha256":x[1]} for x in previous],
                        "migration":"additive","packs":mode,"files":{name:{"sha256":file_digest(p),"size":p.stat().st_size}
                                                                    for name,p in payload.items()}})
    raw = json.dumps(m,sort_keys=True,separators=(",",":"),ensure_ascii=True).encode()
    if output.exists():
        raise FileExistsError(output)
    with tempfile.TemporaryDirectory(prefix="luna-pack-") as tmp:
        tmp=Path(tmp); (tmp/"manifest").write_bytes(raw)
        args=[KEY_TOOL,"pkeyutl","-sign","-inkey",str(key),"-rawin","-in",str(tmp/"manifest"),"-out",str(tmp/"signature")]
        if passphrase_file is not None:
            args += ["-passin","file:"+str(passphrase_file)]
        subprocess.run(args,check=True)
        candidate=tmp/"verified.zip"
        with zipfile.ZipFile(candidate,"x",compression=zipfile.ZIP_DEFLATED) as z:
            z.writestr("manifest.json",raw)
            z.write(tmp/"signature","manifest.sig")
            for name,p in payload.items():
                z.write(p,name)
        inspect(candidate,public_key)
        with output.open("xb") as target, candidate.open("rb") as inp:
            while chunk := inp.read(65536):
                target.write(chunk)
    return m

if __name__ == "__main__":
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--source",type=Path,required=True); p.add_argument("--packs",type=Path)
    p.add_argument("--pack-mode",choices=("replace","retain"),default="retain")
    p.add_argument("--version",required=True); p.add_argument("--sequence",type=int,required=True)
    p.add_argument("--from",dest="previous",action="append",nargs=2,required=True,metavar=("API_SHA","SQL_SHA"))
    p.add_argument("--key",type=Path,required=True); p.add_argument("--public-key",type=Path,required=True)
    p.add_argument("--output",type=Path,required=True)
    p.add_argument("--passphrase-file",type=Path)
    a=p.parse_args()
    if a.pack_mode=="replace" and a.packs is None:
        p.error("--packs required for replace")
    m=build(a.source,a.packs,a.pack_mode,a.version,a.sequence,a.previous,a.key,a.public_key,a.output,a.passphrase_file)
    print(f"Signed {m['version']}, {len(m['files'])} verified files.")
