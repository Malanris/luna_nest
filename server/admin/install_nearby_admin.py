#!/usr/bin/env python3
"""One-time host UI update for existing logo-admin installation.

Run only from a trusted release archive after the signed API supporting geo
moderation is installed. No changes to Docker, DB, TLS, token or credentials.
"""
from __future__ import annotations

import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

ROOT=Path("/etc/luna-nest-admin")
INSTALL=Path("/opt/luna-nest-admin")
STATE=Path("/var/lib/luna-nest-update")
LOCK=Path("/run/lock/luna-nest-update.lock")
SERVICE="luna-nest-admin.service"
FILES=("web.py","nearby_ui.py")
EXPECTED_OLD_WEB="82eb3bf6d457bb9addaacec3a7ae0ed881cb9d71f292285b1ee04459c2b41a7c"
EXPECTED={
    "web.py":"06fb0aa0eaaedf7e23081bc6cf15c31b15844a9e65d91fd153b02117c2873a03",
    "nearby_ui.py":"4b58459abfb39425383e4757d6109e1012e86c226d62ddc35b12350abcfe38f8",
}
ENV={"PATH":"/usr/sbin:/usr/bin:/sbin:/bin","HOME":"/root","LANG":"C.UTF-8"}

class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs):return None

def digest(data):return hashlib.sha256(data).hexdigest()

def secure_read(path, limit, *, root=False):
    fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW)
    with os.fdopen(fd,"rb") as f:
        info=os.fstat(f.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_size>limit or (root and (info.st_uid!=0 or info.st_mode & 0o022)):
            raise RuntimeError("Unexpected installation file")
        data=f.read(limit+1)
        if len(data)>limit:raise RuntimeError("Installation file too large")
        return data

def atomic(path,data,mode,uid=0,gid=0):
    fd,name=tempfile.mkstemp(prefix=".nearby-admin-",dir=path.parent)
    pending=Path(name)
    try:
        with os.fdopen(fd,"wb") as f:
            os.fchown(f.fileno(),uid,gid);os.fchmod(f.fileno(),mode)
            f.write(data);f.flush();os.fsync(f.fileno())
        os.replace(pending,path)
    finally:pending.unlink(missing_ok=True)

def run(*args):
    subprocess.run(args,check=True,env=ENV,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=60)

def check_api(web):
    if web.get("logo_admin_token_file")!=str(ROOT/"logo-ui.token"):
        raise RuntimeError("The existing logo moderator must already be enabled")
    token=secure_read(ROOT/"logo-ui.token",65,root=True).decode("ascii").strip()
    if not re.fullmatch(r"[a-f0-9]{64}",token):
        raise RuntimeError("Moderator secret invalid")
    opener=build_opener(ProxyHandler({}),NoRedirect())
    path="http://127.0.0.1:18084/_internal/logos-admin/nearby/list"
    try:
        with opener.open(path,timeout=8):pass
    except HTTPError as exc:
        if exc.code!=401:raise RuntimeError("Private geo API not ready") from None
    else:raise RuntimeError("Private geo API allows unauthenticated access")
    try:
        with opener.open(Request(path,headers={"Authorization":"Bearer "+token}),timeout=10) as r:
            raw=r.read(256*1024+1)
            if len(raw)>256*1024:raise ValueError()
            result=json.loads(raw)
            if not isinstance(result.get("cities"),list) or "points" not in result:
                raise ValueError()
    except Exception:raise RuntimeError("Install the signed geo API update first") from None

def install(source):
    if os.geteuid()!=0:raise RuntimeError("Run with sudo")
    files={}
    for filename in FILES:
        data=secure_read(source/filename,128*1024)
        if digest(data)!=EXPECTED[filename]:raise RuntimeError("Trusted admin file checksum differs")
        compile(data,filename,"exec");files[filename]=data
    web=json.loads(secure_read(ROOT/"web.json",64*1024,root=True))
    current=secure_read(INSTALL/"web.py",128*1024,root=True)
    if digest(current) not in (EXPECTED_OLD_WEB,EXPECTED["web.py"]):
        raise RuntimeError("Installed admin UI has independent changes; no overwrite")
    check_api(web)
    if not (Path(web["spool"]).is_dir() and Path(web["state"])==STATE):
        raise RuntimeError("Unexpected admin spool or state")
    if (Path(web["spool"])/"request.json").exists():
        raise RuntimeError("An update is queued")
    existing={}
    for filename in FILES:
        f=INSTALL/filename
        if f.exists() or f.is_symlink():
            data=secure_read(f,128*1024,root=True)
            if filename!="web.py" and digest(data)!=EXPECTED[filename]:
                raise RuntimeError("An independent geo admin module is already installed")
            info=f.stat();existing[filename]=(data,info.st_mode&0o777,info.st_uid,info.st_gid)
    if all(name in existing and existing[name][0]==files[name] for name in FILES):
        print("Geo admin UI already installed.");return
    backup=Path(tempfile.mkdtemp(prefix="luna-nearby-admin-backup-",dir="/root"));backup.chmod(0o700)
    for name,(data,_,_,_) in existing.items():
        atomic(backup/name,data,0o600)
    stopped=False
    try:
        run("systemctl","stop",SERVICE);stopped=True
        if (Path(web["spool"])/"request.json").exists():
            raise RuntimeError("An update was queued while preparing")
        # Install the dependency before replacing the importer.
        for name in reversed(FILES):atomic(INSTALL/name,files[name],0o644)
        run("systemctl","start",SERVICE)
        run("systemctl","is-active",SERVICE)
    except Exception:
        if stopped:
            try:
                run("systemctl","stop",SERVICE)
                for name in FILES:
                    if name in existing:atomic(INSTALL/name,*existing[name])
                    else:(INSTALL/name).unlink(missing_ok=True)
                run("systemctl","start",SERVICE)
            except Exception:
                print("Automatic UI rollback needs review; protected backup:",backup,file=sys.stderr)
        raise RuntimeError("Geo UI update failed; API and database were not changed") from None
    print("Geo admin UI installed. Only admin UI was restarted. Protected backup:",backup)

def main():
    if len(sys.argv)!=2:raise RuntimeError("Usage: sudo python3 install_nearby_admin.py <trusted-release-folder>")
    with LOCK.open("a") as lock:
        try:fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        except BlockingIOError:raise RuntimeError("Another update is running") from None
        install(Path(sys.argv[1]).resolve(strict=True))

if __name__=="__main__":
    try:main()
    except (RuntimeError,OSError,ValueError,KeyError) as exc:
        # Never print arbitrary HTTP bodies or configuration/credential details.
        print(str(exc) if isinstance(exc,RuntimeError) else "Geo UI installation failed; check trusted configuration.",file=sys.stderr)
        sys.exit(1)
