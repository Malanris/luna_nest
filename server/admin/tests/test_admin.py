import base64
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

ADMIN=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ADMIN))
sys.path.insert(1,str(ADMIN.parent))
from auth import AuthStore, accepted_counter, counter_code, new_credentials
from bundle import InvalidBundle, check_compatible, file_digest, inspect
from sign_bundle import build
from web import create_app
from worker import secure_copy, Deployment
from fastapi.testclient import TestClient

class AdminTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.root=Path(self.temp.name)
        self.spool=self.root/"spool";self.spool.mkdir()
        self.state=self.root/"state";self.state.mkdir()
        self.key=self.root/"key.pem";self.pub=self.root/"pub.pem"
        subprocess.run(["openssl","genpkey","-algorithm","ED25519","-out",str(self.key)],check=True,stdout=subprocess.DEVNULL)
        subprocess.run(["openssl","pkey","-in",str(self.key),"-pubout","-out",str(self.pub)],check=True)
        self.current={"version":"0.2.4","sequence":24,"api_sha256":"a"*64,"records_sha256":"b"*64}
        (self.state/"release.json").write_text(json.dumps(self.current))
        self.config={"origin":"https://nest.example","trusted_proxy_ips":["192.168.0.37"],"spool":str(self.spool),
                     "state":str(self.state),"public_key":str(self.pub),"credentials":new_credentials("long-test-password-123")}
        self.headers={"host":"nest.example","x-forwarded-proto":"https","x-real-ip":"203.0.113.1"}
        self.client=TestClient(create_app(self.config),base_url="https://nest.example",client=("192.168.0.37",1234),headers=self.headers)
        self.release=self.root/"release.zip"
        build(ADMIN.parent,None,"retain","0.2.7",27,[("a"*64,"b"*64)],self.key,self.pub,self.release)
    def tearDown(self):
        self.client.close();self.temp.cleanup()
    def csrf(self,res):
        return re.search(r'name="csrf" value="([^"]+)"',res.text).group(1)
    def code(self,offset=0):
        return counter_code(self.config["credentials"]["totp_secret"],int(time.time())//30+offset)
    def login(self):
        code=self.code()
        login_page=self.client.get("/admin/login")
        self.assertEqual(login_page.headers["referrer-policy"],"same-origin")
        csrf=self.csrf(login_page)
        response=self.client.post("/admin/login",data={"csrf":csrf,"password":"long-test-password-123","code":code},
                                  headers={"origin":"https://nest.example"},follow_redirects=False)
        self.assertEqual(response.status_code,303,response.text)
        self.assertIn("HttpOnly",response.headers["set-cookie"])
        self.assertIn("Secure",response.headers["set-cookie"])
        return self.csrf(self.client.get("/admin/"))
    def test_rfc_totp_vector_and_replay(self):
        secret=base64.b32encode(b"12345678901234567890").decode()
        self.assertEqual(counter_code(secret,1,8),"94287082")
        self.assertEqual(accepted_counter(secret,"287082",59),1)
        self.assertIsNone(accepted_counter(secret,"287082",59,1))
    def test_password_totp_and_rate_limit(self):
        store=AuthStore(self.spool/"auth-test.sqlite",self.config["credentials"])
        for _ in range(5):self.assertFalse(store.check_credentials("wrong",self.code(),"x"))
        self.assertFalse(store.check_credentials("long-test-password-123",self.code(),"x"))
        self.assertTrue(store.check_credentials("long-test-password-123",self.code(),"y"))
        self.assertFalse(store.check_credentials("long-test-password-123",self.code(),"z"))
    def test_session_idle_and_expiration(self):
        now=[1000]
        store=AuthStore(self.spool/"ttl.sqlite",self.config["credentials"],clock=lambda:now[0])
        token=store.issue();self.assertIsNotNone(store.session(token))
        now[0]+=301;self.assertIsNone(store.session(token))
        token=store.issue()
        for _ in range(4):now[0]+=240;session=store.session(token)
        self.assertIsNone(session)
    def test_untrusted_proxy_host_origin_and_unauthenticated(self):
        res=self.client.get("/admin/",follow_redirects=False);self.assertEqual(res.status_code,303)
        self.assertEqual(res.headers["location"],"/admin/login")
        self.assertEqual(self.client.get("/admin/login",headers={"host":"other.example"}).status_code,404)
        self.assertEqual(self.client.get("/admin/login",headers={"x-forwarded-proto":"http"}).status_code,404)
        other=TestClient(create_app(self.config),base_url="https://nest.example",client=("192.168.0.99",1),headers=self.headers)
        self.assertEqual(other.get("/admin/login").status_code,404)
        self.assertEqual(self.client.post("/admin/login",data={"csrf":"x"},headers={"origin":"https://evil.example"}).status_code,403)
        self.assertEqual(self.client.post("/admin/login",data={"csrf":"x"},headers={"origin":"null"}).status_code,403)
        self.assertEqual(self.client.post("/admin/login",data={"csrf":"x"},headers={"origin":"https://nest.example"}).status_code,403)
        self.assertFalse((self.spool/"request.json").exists())
    def test_web_upload_preview_reauth_apply_queue_and_logout(self):
        csrf=self.login()
        response=self.client.post("/admin/upload",data={"csrf":csrf},files={"package":("release.zip",self.release.read_bytes(),"application/zip")},headers={"origin":"https://nest.example"},follow_redirects=False)
        self.assertEqual(response.status_code,303,response.text)
        page=self.client.get("/admin/");self.assertIn("0.2.7",page.text)
        self.assertFalse((self.spool/"request.json").exists())
        data={"csrf":csrf,"digest":file_digest(self.release),"password":"long-test-password-123","code":self.code()}
        res=self.client.post("/admin/apply",data=data,headers={"origin":"https://nest.example"},follow_redirects=False)
        self.assertEqual(res.status_code,401)
        self.assertFalse((self.spool/"request.json").exists())
        # Fresh code in the allowed adjacent 30 second window.
        data["code"]=self.code(1)
        res=self.client.post("/admin/apply",data=data,headers={"origin":"https://nest.example"},follow_redirects=False)
        self.assertEqual(res.status_code,303,res.text)
        self.assertEqual(json.loads((self.spool/"request.json").read_text()),{"sha256":file_digest(self.release)})
        self.assertEqual(self.client.post("/admin/apply",data=data,headers={"origin":"https://nest.example"},follow_redirects=False).status_code,409)
        self.assertEqual(self.client.post("/admin/logout",data={"csrf":csrf},headers={"origin":"https://nest.example"},follow_redirects=False).status_code,303)
        self.assertEqual(self.client.get("/admin/",follow_redirects=False).headers["location"],"/admin/login")
    def test_tampered_upload_preserves_verified_archive(self):
        csrf=self.login()
        good=self.client.post("/admin/upload",data={"csrf":csrf},files={"package":("good.zip",self.release.read_bytes())},headers={"origin":"https://nest.example"},follow_redirects=False)
        self.assertEqual(good.status_code,303)
        bad=self.client.post("/admin/upload",data={"csrf":csrf},files={"package":("evil.zip",b"not a zip")},headers={"origin":"https://nest.example"},follow_redirects=False)
        self.assertEqual(bad.status_code,400)
        self.assertEqual(file_digest(self.spool/"upload.zip"),file_digest(self.release))
    def test_signature_tamper_zip_path_and_downgrade(self):
        manifest=inspect(self.release,self.pub);check_compatible(manifest,self.current)
        for target in ("app/api.py","manifest.sig","manifest.json"):
            evil=self.root/(target.replace("/","_")+".zip")
            with zipfile.ZipFile(self.release) as old,zipfile.ZipFile(evil,"w") as new:
                for i in old.infolist():
                    raw=old.read(i)
                    if i.filename==target:raw=bytes([raw[0]^1])+raw[1:]
                    new.writestr(i.filename,raw)
            with self.assertRaises(InvalidBundle):inspect(evil,self.pub)
        evil=self.root/"traversal.zip"
        with zipfile.ZipFile(self.release) as old,zipfile.ZipFile(evil,"w") as new:
            for i in old.infolist():new.writestr(i.filename,old.read(i))
            new.writestr("../escape","malicious")
        with self.assertRaises(InvalidBundle):inspect(evil,self.pub)
        with self.assertRaises(InvalidBundle):check_compatible(manifest,{**self.current,"sequence":27})
        with self.assertRaises(InvalidBundle):check_compatible(manifest,{**self.current,"api_sha256":"c"*64})
    def test_wrong_signer_and_no_execute_upload(self):
        wrong=self.root/"wrong.pem"
        subprocess.run(["openssl","genpkey","-algorithm","ED25519","-out",str(wrong)],check=True)
        wrong_pub=self.root/"wrong.pub";subprocess.run(["openssl","pkey","-in",str(wrong),"-pubout","-out",str(wrong_pub)],check=True)
        with self.assertRaises(InvalidBundle):inspect(self.release,wrong_pub)
        dest=self.root/"extract";dest.mkdir()
        m=inspect(self.release,self.pub,dest)
        self.assertTrue((dest/"app"/"api.py").is_file())
        self.assertFalse((dest/"Dockerfile").exists())
    def test_secure_snapshot_rejects_link_and_large_file(self):
        p=self.root/"real";p.write_bytes(b"123")
        link=self.root/"link";link.symlink_to(p)
        with self.assertRaises(OSError):secure_copy(link,self.root/"out",10)
        with self.assertRaises(InvalidBundle):secure_copy(p,self.root/"out",2)
        secure_copy(p,self.root/"ok",3)
        self.assertEqual((self.root/"ok").read_bytes(),b"123")
    def test_worker_build_context_isolated_from_live_secrets(self):
        live=self.root/"live";live.mkdir();(live/"compose.yml").touch();(live/".env").write_text("SECRET=not-for-image")
        payload=self.root/"payload";payload.mkdir()
        manifest=inspect(self.release,self.pub,payload)
        cfg={**self.config,"project":"test","live":str(live),"env":str(live/".env"),"compose_files":["compose.yml"]}
        worker=Deployment(cfg)
        context=self.root/"context";worker.build_context(payload,context,manifest)
        self.assertFalse((context/".env").exists())
        self.assertTrue((context/"Dockerfile").is_file())
        self.assertIn("USER 65532:65532",(context/"Dockerfile").read_text())
        self.assertEqual(file_digest(context/"api.py"),manifest["files"]["app/api.py"]["sha256"])
    def test_worker_candidate_failure_leaves_live_api_unchanged(self):
        live=self.root/"live";live.mkdir();(live/"compose.yml").touch()
        (live/"api.py").write_text("old code");(live/"records.sql").write_text("old schema")
        current={"version":"0.2.4","sequence":24,"api_sha256":file_digest(live/"api.py"),"records_sha256":file_digest(live/"records.sql")}
        cfg={**self.config,"project":"test","live":str(live),"env":str(live/".env"),"compose_files":["compose.yml"]}
        payload=self.root/"payload";payload.mkdir();manifest=inspect(self.release,self.pub,payload)
        backup=self.root/"job";backup.mkdir()
        class Fake(Deployment):
            def service(self,name):return name
            def container_hashes(self,container):return self.disk_hashes()
            def health(self,container):pass
            def dc(self,*args,**kw):return "1024"
            def backup(self,folder,api_before):pass
            def run(self,*args,**kw):pass
            def smoke(self,*args):raise RuntimeError("candidate failed")
        worker=Fake(cfg)
        # Disk reserve is checked before job; avoid dependency on test machine capacity.
        with patch("worker.shutil.disk_usage",return_value=type("Disk",(),{"free":8*1024**3})()):
            with self.assertRaises(RuntimeError):worker.execute(manifest,payload,backup,current)
        self.assertEqual((live/"api.py").read_text(),"old code")
        self.assertEqual((live/"records.sql").read_text(),"old schema")
    def test_worker_switches_only_api_after_candidate(self):
        live=self.root/"live";live.mkdir();(live/"compose.yml").touch()
        for name,value in (("api.py","old api"),("records.sql","old schema"),("Dockerfile","old Dockerfile"),("otp.html","old otp"),("requirements.txt","old requirements")):
            (live/name).write_text(value)
        current={"version":"0.2.4","sequence":24,"api_sha256":file_digest(live/"api.py"),"records_sha256":file_digest(live/"records.sql")}
        cfg={**self.config,"project":"test","live":str(live),"env":str(live/".env"),"compose_files":["compose.yml"],"public_origin":"https://nest.example"}
        payload=self.root/"payload";payload.mkdir();manifest=inspect(self.release,self.pub,payload)
        backup=self.root/"job";backup.mkdir();(backup/"source").mkdir()
        class Fake(Deployment):
            deployed=False
            candidate_checked=False
            calls=[]
            def service(self,name):return name+("-new" if name=="api" and self.deployed else "")
            def container_hashes(self,container):return self.disk_hashes()
            def health(self,container):pass
            def backup(self,folder,api_before):
                for f in live.iterdir():
                    if f.is_file():(folder/"source"/f.name).write_bytes(f.read_bytes())
                self.calls.append("backup")
            def dc(self,*args,**kw):
                if args[:2]==("exec","-T"):return "1024"
                assert self.candidate_checked and args==("up","-d","--no-deps","--force-recreate","--no-build","--pull","never","api")
                self.calls.append("api-only");self.deployed=True
            def run(self,args,**kw):
                if args[:3]==["/usr/bin/docker","inspect","--format"]:return "test-api"
                if args[0]=="/usr/bin/curl":
                    return '{"ok":true}' if args[-1].endswith("/healthz") else '{"schema":1,"packs":[]}'
                self.calls.append(args[1])
            def smoke(self,*args):
                self.candidate_checked=True;self.calls.append("smoke")
        worker=Fake(cfg)
        with patch("worker.shutil.disk_usage",return_value=type("Disk",(),{"free":8*1024**3})()):
            worker.execute(manifest,payload,backup,current)
        self.assertEqual(worker.calls,["backup","build","smoke","tag","api-only"])
        self.assertEqual(json.loads((self.state/"release.json").read_text())["version"],"0.2.7")
        self.assertEqual(json.loads((self.state/"status.json").read_text())["phase"],"complete")
if __name__=="__main__":unittest.main()

