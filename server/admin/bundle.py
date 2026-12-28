"""Authenticated, bounded release bundle. No executable archive entry is run on the host."""
from __future__ import annotations

import hashlib
import json
import os
import re
import stat
import subprocess
import tempfile
import zipfile
from pathlib import Path

MAX_ARCHIVE = 64 * 1024 * 1024
MAX_EXPANDED = 128 * 1024 * 1024
MAX_FILES = 180
MAX_MANIFEST = 128 * 1024
SHA = re.compile(r"[a-f0-9]{64}\Z")
VERSION = re.compile(r"[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}\Z")
CODE = re.compile(r"app/[a-z][a-z0-9_]{0,80}\.py\Z")
PACK = re.compile(r"packs/[A-Za-z0-9][A-Za-z0-9_.-]{0,150}\.jsonl\.gz\Z")
REQUIRED = {"app/api.py", "app/records.sql", "app/otp.html", "app/requirements.txt",
            "app/nearby.py", "app/nearby_data.py"}
FIXED = REQUIRED | {"app/nearby_prepare.py"}
KEY_TOOL = "/usr/bin/openssl"

class InvalidBundle(ValueError):
    pass

def digest(data):
    return hashlib.sha256(data).hexdigest()

def file_digest(path):
    h = hashlib.sha256()
    with Path(path).open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()

def allowed(name):
    return name in FIXED or CODE.fullmatch(name) is not None or PACK.fullmatch(name) is not None

def exact_json(raw):
    def pairs(items):
        result = {}
        for k, v in items:
            if k in result:
                raise InvalidBundle("Duplicate manifest key")
            result[k] = v
        return result
    return json.loads(raw.decode("utf-8"), object_pairs_hook=pairs)

def manifest_check(m):
    if not isinstance(m, dict) or set(m) != {"schema", "product", "version", "sequence", "from",
                                             "migration", "packs", "files"}:
        raise InvalidBundle("Unknown manifest structure")
    if type(m["schema"]) is not int or m["schema"] != 1 or m["product"] != "luna-nest-server":
        raise InvalidBundle("Wrong product or schema")
    if not isinstance(m["version"], str) or not VERSION.fullmatch(m["version"]):
        raise InvalidBundle("Bad version")
    if type(m["sequence"]) is not int or not 1 <= m["sequence"] <= 2**31 - 1:
        raise InvalidBundle("Bad release sequence")
    if m["migration"] != "additive" or m["packs"] not in ("replace", "retain"):
        raise InvalidBundle("Unsupported migration or data mode")
    prev = m["from"]
    if not isinstance(prev, list) or not 1 <= len(prev) <= 16:
        raise InvalidBundle("No compatible source versions")
    for p in prev:
        if not isinstance(p, dict) or set(p) != {"api_sha256", "records_sha256"} or not all(
            isinstance(v, str) and SHA.fullmatch(v) for v in p.values()):
            raise InvalidBundle("Invalid previous source fingerprint")
    files = m["files"]
    if not isinstance(files, dict) or not REQUIRED <= set(files) or len(files) > MAX_FILES:
        raise InvalidBundle("Required API payload missing")
    total = 0
    count_packs = 0
    for name, info in files.items():
        if not isinstance(name, str) or not allowed(name) or not isinstance(info, dict) or set(info) != {"sha256", "size"}:
            raise InvalidBundle("Unexpected payload entry")
        size = info["size"]
        if not isinstance(info["sha256"], str) or not SHA.fullmatch(info["sha256"]) or type(size) is not int or not 1 <= size <= 32*1024*1024:
            raise InvalidBundle("Invalid payload digest/size")
        if name.startswith("app/") and size > 2 * 1024 * 1024:
            raise InvalidBundle("API file too large")
        count_packs += name.startswith("packs/")
        total += size
    if total > MAX_EXPANDED or count_packs > 128 or (m["packs"] == "retain" and count_packs) or (m["packs"] == "replace" and not count_packs):
        raise InvalidBundle("Invalid data set size/mode")
    return m

def verify_signature(raw, signature, key):
    if len(signature) != 64:
        raise InvalidBundle("Invalid signature")
    with tempfile.TemporaryDirectory(prefix="nest-signature-") as directory:
        path = Path(directory)
        (path/"manifest").write_bytes(raw)
        (path/"signature").write_bytes(signature)
        p = subprocess.run([KEY_TOOL, "pkeyutl", "-verify", "-pubin", "-inkey", str(key),
                            "-rawin", "-in", str(path/"manifest"), "-sigfile", str(path/"signature")],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5)
        if p.returncode:
            raise InvalidBundle("Release signature not trusted")

def inspect(archive, public_key, extract_to=None):
    """Verify exact signed manifest and every byte, optionally extract to a fresh trusted directory.
    Caller must supply a private, immutable copy, never a mutable upload path to privileged code.
    """
    archive = Path(archive)
    if not 0 < archive.stat().st_size <= MAX_ARCHIVE:
        raise InvalidBundle("Archive too large or empty")
    dest = Path(extract_to) if extract_to else None
    if dest is not None and (not dest.is_dir() or any(dest.iterdir())):
        raise InvalidBundle("Extraction requires an empty directory")
    try:
        with zipfile.ZipFile(archive) as z:
            infos = z.infolist()
            if len(infos) > MAX_FILES+2 or len({i.filename for i in infos}) != len(infos):
                raise InvalidBundle("Excess or duplicate entries")
            by_name = {i.filename:i for i in infos}
            if set(("manifest.json", "manifest.sig")) - set(by_name):
                raise InvalidBundle("Signature and manifest required")
            expanded = 0
            for i in infos:
                mode = i.external_attr >> 16
                if i.is_dir() or stat.S_ISLNK(mode) or (stat.S_IFMT(mode) not in (0,stat.S_IFREG)) or i.flag_bits & 1:
                    raise InvalidBundle("Nonregular, encrypted or directory entry")
                if i.filename not in ("manifest.json", "manifest.sig") and not allowed(i.filename):
                    raise InvalidBundle("Unexpected archive path")
                if i.compress_type not in (zipfile.ZIP_STORED,zipfile.ZIP_DEFLATED):
                    raise InvalidBundle("Unsupported compression")
                expanded += i.file_size
            if expanded > MAX_EXPANDED+MAX_MANIFEST+64 or by_name["manifest.json"].file_size > MAX_MANIFEST or by_name["manifest.sig"].file_size != 64:
                raise InvalidBundle("Expanded archive too large")
            raw = z.read("manifest.json")
            verify_signature(raw, z.read("manifest.sig"), public_key)
            manifest = manifest_check(exact_json(raw))
            if set(by_name) != set(manifest["files"]) | {"manifest.json","manifest.sig"}:
                raise InvalidBundle("Archive entries differ from signed manifest")
            for name, metadata in manifest["files"].items():
                if by_name[name].file_size != metadata["size"]:
                    raise InvalidBundle("Payload size mismatch")
                hasher=hashlib.sha256()
                count=0
                output = None
                if dest is not None:
                    target = dest/name
                    target.parent.mkdir(mode=0o700,parents=True,exist_ok=True)
                    output = target.open("xb")
                try:
                    with z.open(name) as stream:
                        while chunk := stream.read(65536):
                            count += len(chunk)
                            if count > metadata["size"]:
                                raise InvalidBundle("Expanded payload exceeds declared size")
                            hasher.update(chunk)
                            if output:
                                output.write(chunk)
                finally:
                    if output:
                        output.close()
                if count != metadata["size"] or hasher.hexdigest() != metadata["sha256"]:
                    raise InvalidBundle("Payload checksum mismatch")
            return manifest
    except (OSError, zipfile.BadZipFile, RuntimeError, TypeError, KeyError, UnicodeError, json.JSONDecodeError,
            subprocess.SubprocessError) as exc:
        raise InvalidBundle("Cannot verify package") from exc

def check_compatible(manifest, current):
    if manifest["sequence"] <= current["sequence"]:
        raise InvalidBundle("Release is not newer than the installed release")
    if tuple(map(int,manifest["version"].split("."))) <= tuple(map(int,current["version"].split("."))):
        raise InvalidBundle("Release version must increase")
    fingerprint = {k:current[k] for k in ("api_sha256","records_sha256")}
    if fingerprint not in manifest["from"]:
        raise InvalidBundle("Package does not support installed API source")
