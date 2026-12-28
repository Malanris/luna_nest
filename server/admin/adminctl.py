#!/usr/bin/env python3
"""Root-only, interactive admin reset. Credentials are never accepted as command-line options."""
import argparse
import getpass
import json
import os
import grp
import urllib.parse
from pathlib import Path
from auth import new_credentials

def reset(path):
    if os.geteuid()!=0:
        raise SystemExit("Run with sudo on the server")
    path=Path(path)
    config=json.loads(path.read_text())
    first=getpass.getpass("Administrator password (14+ chars): ")
    second=getpass.getpass("Repeat password: ")
    if first!=second:
        raise SystemExit("Passwords do not match")
    config["credentials"]=new_credentials(first)
    del first,second
    tmp=path.with_name(path.name+".new")
    fd=os.open(tmp,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o640)
    try:
        with os.fdopen(fd,"w") as f:
            os.fchown(f.fileno(),0,grp.getgrnam("luna-nest-admin").gr_gid)
            # Installer runs with umask 077; explicitly permit the dedicated service group.
            os.fchmod(f.fileno(),0o640)
            json.dump(config,f)
            f.flush(); os.fsync(f.fileno())
        os.replace(tmp,path)
    finally:
        if tmp.exists():
            tmp.unlink()
    secret=config["credentials"]["totp_secret"]
    print("Add a time-based 6-digit account (30 seconds, SHA1) to your authenticator.")
    print("Account: Luna Nest Admin")
    print("Secret (keep private):",secret)
    print("Restart luna-nest-admin after reset to invalidate all old sessions.")
if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("command",choices=["reset"])
    p.add_argument("--config",default="/etc/luna-nest-admin/web.json")
    a=p.parse_args()
    reset(a.config)
