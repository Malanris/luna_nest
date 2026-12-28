#!/usr/bin/env python3
"""One-time trusted logo admin host maintenance after signed API 0.2.13 activation.

Does not alter existing auth/admin credentials, updater code, signing trust, DB,
SMTP or reverse proxy. Optional moderator token only, isolated loopback gateway.
"""
from __future__ import annotations

import fcntl
import grp
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
import time
from urllib.error import HTTPError
from urllib.request import build_opener, ProxyHandler, Request

BASE=Path("/etc/luna-nest-admin")
INSTALL=Path("/opt/luna-nest-admin")
STATE=Path("/var/lib/luna-nest-update")
WORK=BASE/"worker.json"
WEB=BASE/"web.json"
SECRETS=STATE/"logo-secrets"
TOKEN_API=SECRETS/"moderator.token"
TOKEN_WEB=BASE/"logo-ui.token"
NAME="compose.logos.yml"
GATEWAY_FILE="Caddyfile.logo-gateway"
GATEWAY_SERVICE="logo_gateway"
GATEWAY_NETWORK="logo_admin_edge"
# Neither API-only private network is externally routable. Only this fixed relay
# is on an ordinary bridge; the API keeps its original internal-only networks.
GATEWAY_CADDYFILE=b"""{
    admin off
    auto_https off
    persist_config off
}
http://:8080 {
    @moderator path /healthz /_internal/logos-admin/*
    handle @moderator {
        reverse_proxy api:8000
    }
    @active_logo {
        method GET HEAD
        path /v1/logos/images/*
    }
    handle @active_logo {
        reverse_proxy api:8000 {
            header_up -Authorization
        }
    }
    handle {
        respond 404
    }
}
"""


def compose_override(token_api, gateway_path, image):
    return {"services":{
        "api":{"environment":{"NEST_LOGO_ADMIN_TOKEN_FILE":"/run/secrets/luna-logo-moderator"},
               "volumes":[{"type":"bind","source":str(token_api),"target":"/run/secrets/luna-logo-moderator","read_only":True}]},
        GATEWAY_SERVICE:{"image":image,"command":["caddy","run","--config","/etc/caddy/Caddyfile","--adapter","caddyfile"],
                         "ports":["127.0.0.1:18084:8080"],"networks":["ingress",GATEWAY_NETWORK],
                         "volumes":[{"type":"bind","source":str(gateway_path),"target":"/etc/caddy/Caddyfile","read_only":True}],
                         "read_only":True,"tmpfs":["/config","/data","/tmp"],
                         "cap_drop":["ALL"],"cap_add":["NET_BIND_SERVICE"],
                         "security_opt":["no-new-privileges:true"],"restart":"unless-stopped"}},
        "networks":{GATEWAY_NETWORK:{"driver":"bridge","internal":False}}}


def gateway_port_ok(ports):
    bindings=[(key,mapping) for key,mappings in ports.items() for mapping in (mappings or [])]
    return bindings==[("8080/tcp",{"HostIp":"127.0.0.1","HostPort":"18084"})]


def diagnostic(exc):
    # Do not print argv, environment, token, URLs with credentials or API bodies.
    if isinstance(exc,subprocess.CalledProcessError):return f"command exit {exc.returncode}"
    if isinstance(exc,HTTPError):return f"HTTP {exc.code}"
    if isinstance(exc,subprocess.TimeoutExpired):return "command timed out"
    return type(exc).__name__

LOCK=Path("/run/lock/luna-nest-update.lock")
ENV={"PATH":"/usr/sbin:/usr/bin:/sbin:/bin","HOME":"/root","LANG":"C.UTF-8"}


def run(args, cwd=None, capture=False, timeout=100):
    p=subprocess.run(args,cwd=cwd,env=ENV,stdout=subprocess.PIPE if capture else subprocess.DEVNULL,
                     stderr=subprocess.DEVNULL,check=True,timeout=timeout,text=True)
    return p.stdout.strip() if capture else None


def atomic(path,data,mode,uid=0,gid=0):
    fd,tmp=tempfile.mkstemp(prefix=".logo-admin-",dir=path.parent)
    tmp=Path(tmp)
    try:
        with os.fdopen(fd,"wb") as f:
            os.fchown(f.fileno(),uid,gid);os.fchmod(f.fileno(),mode)
            f.write(data);f.flush();os.fsync(f.fileno())
        os.replace(tmp,path)
    finally:tmp.unlink(missing_ok=True)


def json_file(path):
    if path.is_symlink() or not path.is_file() or path.stat().st_size>64*1024:
        raise RuntimeError("Unexpected admin configuration")
    return json.loads(path.read_text())


def fingerprints(live):
    paths=[live/x for x in ("api.py","records.sql")]
    if any(p.is_symlink() or not p.is_file() for p in paths):raise RuntimeError("Unexpected live API files")
    return tuple(hashlib.sha256(p.read_bytes()).hexdigest() for p in paths)


def configure(source):
    if os.geteuid()!=0:raise RuntimeError("Run with sudo")
    for p in (WORK, WEB, INSTALL/"web.py"):
        if p.is_symlink() or not p.is_file() or p.stat().st_uid!=0:raise RuntimeError("Existing trusted administration installation required")
    # Never use an uploaded path to locate credentials or issue shell commands.
    work=json_file(WORK); web=json_file(WEB); release=json_file(STATE/"release.json")
    if release.get("version")!="0.2.13" or release.get("sequence")!=30:
        raise RuntimeError("Install and verify signed API 0.2.13 first")
    if work.get("lock")!=str(LOCK) or work.get("state")!=str(STATE):raise RuntimeError("Unexpected worker configuration")
    live=Path(work["live"]).resolve(strict=True); env=Path(work["env"])
    project=work["project"]; names=work["compose_files"]
    if not re.fullmatch(r"[a-z0-9][a-z0-9_-]*",project) or not isinstance(names,list) or not names or not env.is_file():raise RuntimeError("Invalid compose configuration")
    if any(Path(n).name!=n or (live/n).is_symlink() or not (live/n).is_file() for n in names):raise RuntimeError("Unexpected Compose files")
    new_override=live/NAME
    gateway_path=live/GATEWAY_FILE
    if any(p.exists() or p.is_symlink() for p in (TOKEN_API,TOKEN_WEB,new_override,gateway_path,SECRETS)) or NAME in names or "logo_admin_token_file" in web:
        raise RuntimeError("Logo administration enabled or partially configured; no files replaced")
    if not web.get("credentials"):raise RuntimeError("Existing admin credentials required")
    if fingerprints(live)!=(release["api_sha256"],release["records_sha256"]):raise RuntimeError("Unexpected API source")
    dc=["/usr/bin/docker","compose","--project-name",project,"--env-file",str(env)]
    for n in names:dc += ["-f",str(live/n)]
    dc_new=dc+["-f",str(new_override)]
    def service(name,cmd=dc):
        container=run(cmd+["ps","-q",name],cwd=live,capture=True)
        if not re.fullmatch(r"[a-f0-9]{12,64}",container):raise RuntimeError("Missing or ambiguous running container")
        value=run(["/usr/bin/docker","inspect","--format",'{{.State.Running}} {{index .Config.Labels "com.docker.compose.project"}} {{index .Config.Labels "com.docker.compose.service"}}',container],capture=True)
        if value!=f"true {project} {name}":raise RuntimeError("Container identity mismatch")
        return container
    before={n:service(n) for n in ("api","db","auth","proxy")}
    # Use the already-running trusted Caddy image, never download a new tag.
    gateway_image=run(["/usr/bin/docker","inspect","--format","{{.Config.Image}}",before["proxy"]],capture=True)
    if not re.fullmatch(r"(?:docker\.io/library/|library/)?caddy:[A-Za-z0-9_.-]+",gateway_image):
        raise RuntimeError("Expected existing trusted Caddy proxy image")
    if run(["/usr/bin/docker","image","inspect","--format","{{.Id}}",gateway_image],capture=True)!=run(["/usr/bin/docker","inspect","--format","{{.Image}}",before["proxy"]],capture=True):
        raise RuntimeError("Caddy image tag differs from running proxy")
    live_networks=run(["/usr/bin/docker","inspect","--format","{{json .NetworkSettings.Networks}}",before["api"]],capture=True)
    original_api_networks=set(json.loads(live_networks))
    network_name=f"{project}_{GATEWAY_NETWORK}"
    network_names=run(["/usr/bin/docker","network","ls","--format","{{.Name}}"],capture=True).splitlines()
    existing_gateway=run(["/usr/bin/docker","ps","-a","-q","--filter",f"label=com.docker.compose.project={project}","--filter",f"label=com.docker.compose.service={GATEWAY_SERVICE}"],capture=True)
    if existing_gateway or network_name in network_names:raise RuntimeError("Logo gateway already exists; inspect previous partial setup")
    running=run(["/usr/bin/docker","exec",before["api"],"python","-c",'import hashlib,pathlib;print(":".join(hashlib.sha256(pathlib.Path("/app",x).read_bytes()).hexdigest() for x in ("api.py","records.sql")))'],capture=True)
    if tuple(running.split(":"))!=fingerprints(live):raise RuntimeError("On-disk and running APIs differ")
    if (Path(web["spool"])/"request.json").exists():raise RuntimeError("Update already queued")
    # Dedicated loopback port must be free. Bind only for the check; Docker will own it.
    import socket
    with socket.socket() as sock:
        sock.bind(("127.0.0.1",18084))
    admin_gid=grp.getgrnam("luna-nest-admin").gr_gid
    changed=[WORK,WEB,INSTALL/"web.py",INSTALL/"logos_ui.py",INSTALL/"nearby_ui.py"]
    for file in changed:
        if file.is_symlink():raise RuntimeError("Unexpected admin file symlink")
    for filename in ("web.py","logos_ui.py","nearby_ui.py"):
        p=source/filename
        if p.is_symlink() or not p.is_file():raise RuntimeError("Missing trusted admin source")
        compile(p.read_bytes(),p.name,"exec")
    backup=Path(tempfile.mkdtemp(prefix="luna-logo-admin-backup-",dir="/root"));backup.chmod(0o700)
    saved={}
    for file in changed:
        if file.exists():
            target=backup/file.name;shutil.copy2(file,target);target.chmod(0o600)
            saved[file]=(target,file.stat().st_mode & 0o777,file.stat().st_uid,file.stat().st_gid)
    touched_api=False
    touched_gateway=False
    stopped_admin=False
    stage="stop admin UI"
    try:
        run(["systemctl","stop","luna-nest-admin.service"]);stopped_admin=True
        if (Path(web["spool"])/"request.json").exists():raise RuntimeError("Update queued while preparing; try again after it completes")
        stage="create separate moderator secret"
        secret=secrets.token_hex(32)
        SECRETS.mkdir(mode=0o700)
        atomic(TOKEN_API,(secret+"\n").encode("ascii"),0o440,gid=65532)
        atomic(TOKEN_WEB,(secret+"\n").encode("ascii"),0o640,gid=admin_gid)
        stage="validate isolated gateway configuration"
        atomic(gateway_path,GATEWAY_CADDYFILE,0o644)
        override=compose_override(TOKEN_API,gateway_path,gateway_image)
        atomic(new_override,json.dumps(override,indent=2).encode(),0o644)
        run(dc_new+["config","--quiet"],cwd=live)
        stage="install admin UI configuration"
        work["compose_files"]=names+[NAME];web["logo_admin_token_file"]=str(TOKEN_WEB)
        atomic(WORK,json.dumps(work).encode(),0o600)
        atomic(WEB,json.dumps(web).encode(),0o640,gid=admin_gid)
        for filename in ("web.py","logos_ui.py","nearby_ui.py"):
            atomic(INSTALL/filename,(source/filename).read_bytes(),0o644)
        stage="start moderator-enabled API and private gateway"
        touched_api=True;touched_gateway=True
        run(dc_new+["up","-d","--no-deps","--force-recreate","--no-build","--pull","never","api",GATEWAY_SERVICE],cwd=live,timeout=180)
        stage="check gateway binding and API isolation"
        api_id=service("api",dc_new);gateway_id=service(GATEWAY_SERVICE,dc_new)
        current_networks=json.loads(run(["/usr/bin/docker","inspect","--format","{{json .NetworkSettings.Networks}}",api_id],capture=True))
        api_ports=json.loads(run(["/usr/bin/docker","inspect","--format","{{json .NetworkSettings.Ports}}",api_id],capture=True))
        gateway_ports=json.loads(run(["/usr/bin/docker","inspect","--format","{{json .NetworkSettings.Ports}}",gateway_id],capture=True))
        if set(current_networks)!=original_api_networks or any((api_ports or {}).values()):
            raise RuntimeError("API has unexpected network or host port")
        if not gateway_port_ok(gateway_ports or {}):raise RuntimeError("Gateway is not bound exclusively to 127.0.0.1:18084")
        stage="check loopback gateway and authenticated moderator API"
        opener=build_opener(ProxyHandler({}));last="no response"
        for _ in range(30):
            try:
                with opener.open("http://127.0.0.1:18084/healthz",timeout=3) as r:
                    if json.load(r)!={"ok":True}:raise ValueError("health response")
                with opener.open(Request("http://127.0.0.1:18084/_internal/logos-admin/list",headers={"Authorization":"Bearer "+secret}),timeout=3) as r:
                    result=json.load(r)
                    if not isinstance(result.get("logos"),list) or not isinstance(result.get("pending"),list):raise ValueError("moderator response")
                with opener.open(Request("http://127.0.0.1:18084/_internal/logos-admin/nearby/list",headers={"Authorization":"Bearer "+secret}),timeout=4) as r:
                    geo=json.load(r)
                    if not isinstance(geo.get("cities"),list) or not isinstance(geo.get("points"),list):raise ValueError("geo moderation response")
                for entry in result["logos"]:
                    id_=entry.get("id","")
                    if not re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,62}[a-z0-9])?",id_):raise ValueError("invalid image ID")
                    with opener.open("http://127.0.0.1:18084/v1/logos/images/"+id_,timeout=3) as r:
                        png=r.read(48*1024+1)
                        if r.headers.get_content_type()!="image/png" or len(png)>48*1024 or not png.startswith(b"\x89PNG\r\n\x1a\n") or hashlib.sha256(png).hexdigest()!=entry.get("sha256"):
                            raise ValueError("active image integrity")
                break
            except Exception as exc:last=diagnostic(exc);time.sleep(2)
        else:raise RuntimeError(f"Local moderator API failed readiness check ({last})")
        stage="verify unrelated containers and deny unauthenticated gateway requests"
        for name in ("db","auth","proxy"):
            if service(name,dc_new)!=before[name]:raise RuntimeError("Unrelated service identity changed")
        for endpoint,status in (("/_internal/logos-admin/list",401),("/_internal/logos-admin/nearby/list",401),("/v1/logos/catalog",404)):
            try:
                with opener.open("http://127.0.0.1:18084"+endpoint,timeout=3):pass
            except HTTPError as e:
                if e.code==status:continue
            raise RuntimeError("Gateway access restriction check failed")
        stage="restart and verify admin UI"
        run(["systemctl","start","luna-nest-admin.service"])
        run(["systemctl","is-active","luna-nest-admin.service"])
    except Exception as exc:
        print(f"Failed step: {stage} ({diagnostic(exc)})",file=sys.stderr)
        # Known, fixed RuntimeError messages are safe and aid troubleshooting.
        if isinstance(exc,RuntimeError):print(str(exc),file=sys.stderr)
        try:
            for file in changed:
                if file in saved:
                    target,mode,uid,gid=saved[file];atomic(file,target.read_bytes(),mode,uid,gid)
                elif file.exists():file.unlink()
            cleanup_error=False
            if touched_gateway:
                try:
                    run(dc_new+["rm","--stop","--force",GATEWAY_SERVICE],cwd=live,timeout=90)
                    # Remove only the network created by this installer, never existing bridges.
                    if network_name in run(["/usr/bin/docker","network","ls","--format","{{.Name}}"],capture=True).splitlines():
                        owner=run(["/usr/bin/docker","network","inspect","--format",'{{index .Labels "com.docker.compose.project"}} {{index .Labels "com.docker.compose.network"}}',network_name],capture=True)
                        if owner!=f"{project} {GATEWAY_NETWORK}":raise RuntimeError("Unexpected gateway network ownership")
                        run(["/usr/bin/docker","network","rm",network_name])
                except Exception as cleanup:
                    cleanup_error=True
                    print(f"Gateway cleanup needs review ({diagnostic(cleanup)}); restoring API anyway.",file=sys.stderr)
            if touched_api:run(dc+["up","-d","--no-deps","--force-recreate","--no-build","--pull","never","api"],cwd=live,timeout=180)
            for p in (new_override,gateway_path,TOKEN_API,TOKEN_WEB):p.unlink(missing_ok=True)
            if SECRETS.exists():SECRETS.rmdir()
            if stopped_admin:run(["systemctl","start","luna-nest-admin.service"])
            print("Logo administration was not enabled; restored prior configuration. Root-only backup:",backup)
            if cleanup_error:print("The local gateway may still need manual cleanup.",file=sys.stderr)
        except Exception:
            print("Automatic configuration rollback failed. Keep the root-only backup:",backup)
        raise RuntimeError("Logo admin enable step failed; no database restore attempted") from None
    print("Logo administration enabled; only API and admin UI restarted; isolated loopback gateway added. Existing DB, Auth and proxy containers unchanged.")
    print("Root-only configuration backup:",backup)


if __name__=="__main__":
    try:
        if len(sys.argv)!=2 or os.geteuid()!=0:raise RuntimeError("Run trusted enable_logo_admin.sh using sudo")
        # Same lock as the signed updater; refuse to change its Compose inputs during deployment.
        fd=os.open(LOCK,os.O_RDWR|os.O_CREAT|os.O_NOFOLLOW,0o600)
        with os.fdopen(fd,"r+") as lock:
            fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
            configure(Path(sys.argv[1]))
    except (OSError,ValueError,RuntimeError,subprocess.SubprocessError,KeyError) as exc:
        # Avoid dumping config, DSNs or environment on a failed preflight.
        print(str(exc) if isinstance(exc,RuntimeError) else "Logo administration preflight failed. No credentials were printed.",file=sys.stderr)
        raise SystemExit(1)
