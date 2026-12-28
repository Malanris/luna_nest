#!/usr/bin/env python3
"""Root-owned, fixed-function host updater. Never executes an uploaded script on the host."""
from __future__ import annotations
import argparse
import datetime
import fcntl
import json
import os
import re
import shutil
import stat
import subprocess
import tempfile
from pathlib import Path
from bundle import MAX_ARCHIVE, SHA, InvalidBundle, check_compatible, file_digest, inspect

# A fixed trusted recipe: uploaded source executes only inside the restricted API container.
DOCKERFILE="""FROM python:3.12-slim-bookworm
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY *.py otp.html records.sql /app/
COPY nearby-data/ /app/nearby-data/
USER 65532:65532
EXPOSE 8000
CMD ["uvicorn", "api:app", "--host", "0.0.0.0", "--port", "8000", "--proxy-headers", "--forwarded-allow-ips", "*", "--no-access-log"]
"""
KNOWN = {
 ("7f912ebdfa6a60312feb5a0fdb57606b0451bc4d0b4d34b0bf0366d3fd66f661","e3643c93335876afff57cc6378a75d6e6fcfe2855fd5040cfa6f82d72f2f4820"):("0.2.3",23),
 ("95cf0b844d10548a2ec9a7d4d88785cb6dfe7f2b808c55c180f4b064b84132a8","713e62be85845362f59a67a6d313293c37bcb54f69bfd1c8a6889af4444d379f"):("0.2.4",24),
}
def utc():
    return datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds")
def atomic_json(path,data,mode=0o644):
    path=Path(path); fd,name=tempfile.mkstemp(prefix=".state-",dir=path.parent)
    try:
        with os.fdopen(fd,"w") as f:
            os.fchmod(f.fileno(),mode)
            json.dump(data,f,ensure_ascii=False);f.flush();os.fsync(f.fileno())
        os.replace(name,path)
    finally:
        Path(name).unlink(missing_ok=True)
def secure_copy(path,target,maximum):
    """Snapshot hostile spool content by fd: regular file only, bounded even if modified."""
    fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
    try:
        info=os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or info.st_nlink!=1 or not 0<info.st_size<=maximum:
            raise InvalidBundle("Unexpected spool file")
        count=0
        with os.fdopen(fd,"rb",closefd=False) as src,Path(target).open("xb") as dst:
            while chunk:=src.read(65536):
                count+=len(chunk)
                if count>maximum:raise InvalidBundle("Spool limit exceeded")
                dst.write(chunk)
            dst.flush();os.fsync(dst.fileno())
        if count!=info.st_size:
            raise InvalidBundle("Spool file changed")
    finally:os.close(fd)

class Deployment:
    def __init__(self,config,log=None):
        self.config=config
        self.live=Path(config["live"]).resolve(strict=True)
        self.state=Path(config["state"])
        self.spool=Path(config["spool"])
        self.key=Path(config["public_key"])
        self.project=config["project"]
        self.env=Path(config["env"])
        self.compose=["/usr/bin/docker","compose","--project-name",self.project,"--env-file",str(self.env)]
        for f in config["compose_files"]:
            if Path(f).name!=f or not (self.live/f).is_file() or (self.live/f).is_symlink():
                raise ValueError("Unexpected Compose layout")
            self.compose+=["-f",str(self.live/f)]
        self.log=log
    def run(self,args,*,capture=False,out=None,timeout=600,input=None):
        # No shell, no uploaded argv, no environment from HTTP worker.
        environment={"PATH":"/usr/sbin:/usr/bin:/sbin:/bin","HOME":"/root","LANG":"C.UTF-8"}
        r=subprocess.run(args,cwd=self.live,env=environment,stdout=subprocess.PIPE if capture else (out or self.log or subprocess.DEVNULL),
                         stderr=self.log or subprocess.DEVNULL,timeout=timeout,check=True,input=input)
        return r.stdout.decode().strip() if capture else None
    def dc(self,*args,**kw):
        return self.run(self.compose+list(args),**kw)
    def service(self,name):
        container=self.dc("ps","-q",name,capture=True)
        if not re.fullmatch(r"[a-f0-9]{12,64}",container):
            raise RuntimeError("Service is not running")
        fmt='{{.State.Running}} {{index .Config.Labels "com.docker.compose.project"}} {{index .Config.Labels "com.docker.compose.service"}}'
        found=self.run(["/usr/bin/docker","inspect","--format",fmt,container],capture=True)
        if found!=f"true {self.project} {name}":
            raise RuntimeError("Wrong service")
        return container
    def disk_hashes(self):
        for f in ("api.py","records.sql"):
            if not (self.live/f).is_file() or (self.live/f).is_symlink():
                raise RuntimeError("Unexpected live files")
        return tuple(file_digest(self.live/f) for f in ("api.py","records.sql"))
    def container_hashes(self,container):
        result=self.run(["/usr/bin/docker","exec",container,"python","-c",
                         'import hashlib,pathlib;print(":".join(hashlib.sha256(pathlib.Path("/app",x).read_bytes()).hexdigest() for x in ("api.py","records.sql")))'],capture=True)
        pair=tuple(result.split(":"))
        if len(pair)!=2 or not all(SHA.fullmatch(x) for x in pair):
            raise RuntimeError("Bad API fingerprint")
        return pair
    def health(self,container):
        self.run(["/usr/bin/docker","exec",container,"python","-c",
                  'import urllib.request,json;assert json.load(urllib.request.urlopen("http://127.0.0.1:8000/healthz",timeout=8)) == {"ok":True}'],timeout=20)
    def initialize(self):
        pair=self.disk_hashes(); api=self.service("api")
        if pair!=self.container_hashes(api):raise RuntimeError("Live source mismatch")
        if (self.state/"release.json").exists():
            cur=json.loads((self.state/"release.json").read_text())
            if pair!=(cur["api_sha256"],cur["records_sha256"]):
                raise RuntimeError("Existing updater state disagrees with live source")
            return cur
        known=KNOWN.get(pair)
        # 0.2.7 fingerprint is installed from the trusted bootstrap config; no user-controlled web value.
        if list(pair)==self.config.get("initial_027"):
            known=("0.2.7",27)
        if known is None:raise RuntimeError("Unknown installed API; manual preflight required")
        cur={"version":known[0],"sequence":known[1],"api_sha256":pair[0],"records_sha256":pair[1]}
        atomic_json(self.state/"release.json",cur)
        return cur
    def set_status(self,phase,message):
        atomic_json(self.state/"status.json",{"phase":phase,"message":message,"time":utc()})
    def backup(self,folder,api_before):
        for f in ("api.py","records.sql","Dockerfile","otp.html","requirements.txt"):
            source=self.live/f
            if source.is_symlink() or not source.is_file():raise RuntimeError("Unexpected live source")
        # Save current files and public catalogue; no env/credentials in output served by web.
        source=folder/"source";source.mkdir(mode=0o700)
        for f in self.live.glob("*.py"):
            if f.is_file() and not f.is_symlink():shutil.copy2(f,source/f.name)
        for f in ("api.py","records.sql","Dockerfile","otp.html","requirements.txt"):
            shutil.copy2(self.live/f,source/f)
        if (self.live/"nearby-data").exists():
            old=self.live/"nearby-data"
            if old.is_symlink():raise RuntimeError("Unexpected data link")
            from nearby_data import load_catalog
            packs=load_catalog(old)
            saved=source/"nearby-data";saved.mkdir()
            for pack in packs:
                shutil.copyfile(pack.raw,saved/pack.raw.name)
                shutil.copyfile(pack.index,saved/pack.index.name)
            if (old/"catalog.json").is_file():shutil.copyfile(old/"catalog.json",saved/"catalog.json")
        old_image=self.run(["/usr/bin/docker","inspect","--format","{{.Image}}",api_before],capture=True)
        if not re.fullmatch(r"sha256:[a-f0-9]{64}",old_image):raise RuntimeError("Cannot identify previous image")
        self.run(["/usr/bin/docker","tag",old_image,f"luna-nest-api:backup-{folder.name}"])
        (folder/"previous-image.txt").write_text(old_image+"\n")
        for db in ("nest","nest_auth"):
            target=folder/(db+".dump")
            with target.open("xb") as f:
                self.dc("exec","-T","db","pg_dump","-U","postgres","-Fc","--dbname="+db,out=f,timeout=1200)
            if not target.stat().st_size:raise RuntimeError("Database backup empty")
            with target.open("rb") as f:
                subprocess.run(self.compose+["exec","-T","db","pg_restore","--list"],cwd=self.live,
                               stdin=f,stdout=subprocess.DEVNULL,stderr=self.log,check=True,timeout=120)
    def build_context(self,payload,ctx,manifest):
        ctx.mkdir(mode=0o755)
        for p in (payload/"app").iterdir():
            shutil.copyfile(p,ctx/p.name);(ctx/p.name).chmod(0o644)
        (ctx/"Dockerfile").write_text(DOCKERFILE)
        data=ctx/"nearby-data"
        if manifest["packs"]=="replace":
            # Use only the builder installed by bootstrap; uploaded Python is not run by the host.
            from nearby_prepare import prepare_catalog
            prepare_catalog(payload/"packs",data)
        else:
            old=self.live/"nearby-data"
            if old.is_symlink():raise RuntimeError("Unexpected data link")
            if old.exists():
                from nearby_data import load_catalog
                checked=load_catalog(old)
                data.mkdir(mode=0o755)
                for p in checked:
                    shutil.copyfile(p.raw,data/p.raw.name)
                    shutil.copyfile(p.index,data/p.index.name)
                if (old/"catalog.json").is_file():shutil.copyfile(old/"catalog.json",data/"catalog.json")
            else:data.mkdir(mode=0o755)
        data.chmod(0o755)
        for p in data.iterdir():p.chmod(0o644)
    def smoke(self,image,override,new,expected_packs):
        # The candidate runs using existing Compose restrictions; no public listening port.
        code="""import asyncio,hashlib,httpx
from pathlib import Path
from api import app
async def check():
 async with app.router.lifespan_context(app):
  async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app),base_url='http://api-test') as c:
   r=await c.get('/healthz');assert r.status_code==200 and r.json()=={'ok':True}
   r=await c.get('/v1/nearby/catalog');assert r.status_code==200
   data=r.json();assert data['schema']==1 and len(data['packs'])==EXPECTED
   for p in data['packs']:
    r=await c.get('/v1/nearby/packs/'+p['id'])
    assert r.status_code==200 and len(r.content)==p['size_bytes'] and hashlib.sha256(r.content).hexdigest()==p['sha256']
   if any(p.get('city')=='Новосибирск' for p in data['packs']):
    r=await c.post('/v1/nearby/search',json={'lat':55.03,'lon':82.92,'radius_m':1800})
    assert r.status_code==200 and r.json()['covered'] and r.json()['places']
   fake='00000000-0000-0000-0000-000000000000'
   assert (await c.get('/v1/families/'+fake+'/records')).status_code==401
   assert hashlib.sha256(Path('/app/api.py').read_bytes()).hexdigest()=='APIHASH'
   assert hashlib.sha256(Path('/app/records.sql').read_bytes()).hexdigest()=='SQLHASH'
asyncio.run(check())
""".replace("EXPECTED",str(expected_packs)).replace("APIHASH",new["api_sha256"]).replace("SQLHASH",new["records_sha256"])
        self.run(self.compose+["-f",str(override),"run","--no-deps","--rm","-T","--pull","never","api","python","-c",code],timeout=600)
    def execute(self,manifest,payload,backup,current):
        api_before=self.service("api")
        unchanged={x:self.service(x) for x in ("db","auth","proxy")}
        if self.disk_hashes()!=self.container_hashes(api_before) or self.disk_hashes()!=(current["api_sha256"],current["records_sha256"]):
            raise RuntimeError("Live API changed")
        self.health(api_before)
        # Leave reserve for images, two database dumps and temporary catalogue.
        size=self.dc("exec","-T","db","psql","-X","-qAt","-v","ON_ERROR_STOP=1","-U","postgres","-d","postgres",
                      "-c","SELECT coalesce(sum(pg_database_size(datname)),0)::bigint FROM pg_database WHERE datname IN ('nest','nest_auth')",capture=True,timeout=30)
        if not size.isdecimal() or shutil.disk_usage(backup).free < max(1024**3,2*int(size)+512*1024**2):
            raise RuntimeError("Insufficient free disk for protected backup and update")
        self.set_status("backup","Создаю резервные копии обеих баз и старого образа.")
        self.backup(backup,api_before)
        ctx=backup/"context"
        self.set_status("building","Готовлю проверенные данные и собираю новый контейнер API.")
        self.build_context(payload,ctx,manifest)
        candidate=f"luna-nest-api:candidate-{backup.name}"
        self.run(["/usr/bin/docker","build","--tag",candidate,str(ctx)],timeout=1200)
        override=backup/"candidate.json"
        # Compose supports JSON mapping syntax.
        atomic_json(override,{"services":{"api":{"image":candidate,"pull_policy":"never"}}},0o600)
        new={"version":manifest["version"],"sequence":manifest["sequence"],
             "api_sha256":file_digest(ctx/"api.py"),"records_sha256":file_digest(ctx/"records.sql")}
        cat=ctx/"nearby-data"/"catalog.json"
        count=len(json.loads(cat.read_text())["packs"]) if cat.is_file() else 0
        self.set_status("testing","Проверяю новый API до переключения рабочего сервера.")
        self.smoke(candidate,override,new,count)
        # Verify the exact production tag before touching any live source.
        image=self.run(["/usr/bin/docker","inspect","--format","{{.Config.Image}}",api_before],capture=True)
        if image not in (self.project+"-api",self.project+"-api:latest"):
            raise RuntimeError("Unexpected production image tag")
        # Stage only known source files. Live Compose and ENV are untouched.
        self.set_status("deploying","Переключаю только контейнер API.")
        # Never roll DB contents back automatically. Root-private backup and logs are retained.
        installed=[]; data_moved=False; data_installed=False
        try:
            for f in ctx.iterdir():
                if f.is_file():
                    dest=self.live/f.name
                    if dest.is_symlink():raise RuntimeError("Unexpected live file link")
                    tmp=self.live/("."+f.name+".nest-staged")
                    if tmp.exists() or tmp.is_symlink():raise RuntimeError("Staging path already exists")
                    shutil.copyfile(f,tmp);tmp.chmod(0o644);os.replace(tmp,dest);installed.append(f.name)
            if (self.live/"nearby-data").exists():
                os.rename(self.live/"nearby-data",backup/"previous-data");data_moved=True
            data_installed=True
            shutil.copytree(ctx/"nearby-data",self.live/"nearby-data")
            self.run(["/usr/bin/docker","tag",candidate,image])
        except Exception:
            # No public replacement has started. Restore only source/data, never database contents.
            for name in installed:
                original=backup/"source"/name
                if original.is_file():shutil.copy2(original,self.live/name)
                else:(self.live/name).unlink(missing_ok=True)
            if data_installed and (self.live/"nearby-data").is_dir():
                shutil.rmtree(self.live/"nearby-data")
            if data_moved:os.rename(backup/"previous-data",self.live/"nearby-data")
            raise
        self.dc("up","-d","--no-deps","--force-recreate","--no-build","--pull","never","api",timeout=180)
        import time
        for _ in range(20):
            try:
                new_api=self.service("api"); self.health(new_api)
                if self.container_hashes(new_api)==(new["api_sha256"],new["records_sha256"]):break
            except (RuntimeError,subprocess.SubprocessError):pass
            time.sleep(2)
        else:raise RuntimeError("New production API failed health check")
        if any(self.service(k)!=v for k,v in unchanged.items()):raise RuntimeError("Other services changed")
        atomic_json(self.state/"release.json",new)
        # Public route verification is separate; an external proxy failure does not invalidate
        # an already deployed API or justify overwriting a database after client writes.
        try:
            origin=self.config["public_origin"]
            def external(path):
                return json.loads(self.run(["/usr/bin/curl","-fsS","--noproxy","*","--proto","=https",
                    "--max-time","15",origin+path],capture=True,timeout=20))
            assert external("/healthz")=={"ok":True}
            public_catalog=external("/v1/nearby/catalog")
            assert public_catalog["schema"]==1 and len(public_catalog["packs"])==count
            message=f"Версия {new['version']} установлена. Внутренний API и публичный HTTPS проверены; БД, Auth и proxy не пересоздавались."
        except (RuntimeError,subprocess.SubprocessError,ValueError,KeyError,AssertionError):
            message=f"Версия {new['version']} установлена, внутренний API проверен; публичный HTTPS не подтвердился. Проверь маршрут."
        self.set_status("complete",message+" Резервная копия сохранена.")

def process(config):
    if os.geteuid()!=0:raise SystemExit("Worker must be run by systemd as root")
    os.umask(0o077)
    deploy=Deployment(config)
    lock=Path(config["lock"])
    with lock.open("a") as guard:
        fcntl.flock(guard,fcntl.LOCK_EX|fcntl.LOCK_NB)
        pending=deploy.spool/"request.json"
        if not pending.exists() and not pending.is_symlink():
            try:
                status=json.loads((deploy.state/"status.json").read_text())
                if status.get("phase") in ("working","backup","building","testing","deploying"):
                    deploy.set_status("failed","Предыдущий процесс обновления был прерван. Проверь действующую версию и защищённый журнал.")
            except (OSError,ValueError):pass
            return
        deploy.set_status("working","Проверяю подпись и совместимость архива.")
        snapshot=Path(tempfile.mkdtemp(prefix="update-",dir=deploy.state/"jobs"))
        # Keep job log private; never return environment or command output to website.
        with (snapshot/"worker.log").open("x") as log:
            deploy.log=log
            try:
                secure_copy(pending,snapshot/"request.json",1024)
                pending.unlink()
                request=json.loads((snapshot/"request.json").read_text())
                if set(request)!={"sha256"} or not isinstance(request["sha256"],str) or not SHA.fullmatch(request["sha256"]):
                    raise InvalidBundle("Invalid request")
                archive=snapshot/"upload.zip"
                secure_copy(deploy.spool/"upload.zip",archive,MAX_ARCHIVE)
                if file_digest(archive)!=request["sha256"]:raise InvalidBundle("Uploaded archive changed")
                payload=snapshot/"payload";payload.mkdir()
                manifest=inspect(archive,deploy.key,payload)
                current=deploy.initialize();check_compatible(manifest,current)
                deploy.execute(manifest,payload,snapshot,current)
            except Exception as exc:
                # The logs are root-only; status intentionally contains no secret or arbitrary output.
                log.write("Stopped: "+type(exc).__name__+"\n")
                pending.unlink(missing_ok=True)
                deploy.set_status("failed",f"Обновление остановлено. Не восстанавливай БД вручную; проверь защищённый журнал на сервере ({snapshot.name}).")
                raise
if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--config",default="/etc/luna-nest-admin/worker.json")
    p.add_argument("--initialize",action="store_true")
    a=p.parse_args()
    cfg=json.loads(Path(a.config).read_text())
    if a.initialize:
        if os.geteuid()!=0:raise SystemExit("Must be root")
        d=Deployment(cfg);d.initialize();d.set_status("idle","Готов к обновлению")
    else:
        process(cfg)
