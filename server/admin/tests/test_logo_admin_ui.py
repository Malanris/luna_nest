"""Exercise the browser admin URL, existing CSRF/session/TOTP and moderation delegation."""
import json
from pathlib import Path
import re
import sys
import tempfile
import time
import unittest
from unittest.mock import patch
from uuid import uuid4

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from auth import counter_code, new_credentials
from web import create_app
from fastapi.testclient import TestClient


class FakeClient:
    def __init__(self):
        self.operations=[];self.pending=str(uuid4());self.preview=b"\x89PNG\r\n\x1a\nsynthetic"
        base={"id":"brand-x","brand":"<script>no</script>","aliases":["Alias"],"license":"CC0-1.0","source_url":"https://commons.wikimedia.org/wiki/File:Logo.svg","attribution":"Synthetic","kind":"merchant_mark"}
        self.catalog={"logos":[dict(base,revision="b"*64)],"pending":[dict(base,suggestion_id=self.pending)],"licenses":["CC0-1.0"]}
    def call(self,path,payload=None,image=False):
        if payload is not None:self.operations.append((path,payload));return {"ok":True}
        if image:return self.preview
        assert path=="/_internal/logos-admin/list"
        return self.catalog


class LogoAdminUiTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();root=Path(self.temp.name)
        spool=root/"spool";spool.mkdir();state=root/"state";state.mkdir()
        self.fake=FakeClient();self.credentials=new_credentials("synthetic-password-123")
        self.config={"origin":"https://nest.example","trusted_proxy_ips":["192.0.2.1"],"spool":str(spool),"state":str(state),"public_key":str(root/"unused"),"credentials":self.credentials,"logo_admin_token_file":str(root/"test-only")}
        with patch("logos_ui.LogoClient",return_value=self.fake): app=create_app(self.config)
        self.c=TestClient(app,base_url="https://nest.example",client=("192.0.2.1",1),headers={"host":"nest.example","x-forwarded-proto":"https","x-real-ip":"192.0.2.2"})
        self.origin={"origin":"https://nest.example"}
    def tearDown(self):self.c.close();self.temp.cleanup()
    def code(self,offset=0):return counter_code(self.credentials["totp_secret"],int(time.time())//30+offset)
    def login(self):
        page=self.c.get("/admin/login")
        csrf=re.search(r'name="csrf" value="([^"]+)"',page.text).group(1)
        r=self.c.post("/admin/login",data={"csrf":csrf,"password":"synthetic-password-123","code":self.code()},headers=self.origin,follow_redirects=False)
        self.assertEqual(r.status_code,303,r.text)
        page=self.c.get("/admin/");self.assertIn("/admin/logos",page.text)
        return re.search(r'name="csrf" value="([^"]+)"',page.text).group(1)
    def fields(self,csrf):
        return {"csrf":csrf,"password":"synthetic-password-123","code":self.code(1),"reviewed":"yes","id":"brand-x","brand":"Synthetic", "aliases":"One, Two","license":"CC0-1.0","attribution":"Original", "source_url":"https://commons.wikimedia.org/wiki/File:Logo.svg"}
    def test_preview_access_escape_and_add(self):
        self.assertEqual(self.c.get("/admin/logos",follow_redirects=False).status_code,303)
        self.assertEqual(self.c.get("/admin/logos/image/pending/"+self.fake.pending).status_code,404)
        csrf=self.login()
        index=self.c.get("/admin/logos")
        self.assertIn("&lt;script&gt;no&lt;/script&gt;",index.text)
        self.assertNotIn("<script>",index.text)
        self.assertIn("img-src 'self'",index.headers["content-security-policy"])
        self.assertEqual(self.c.get("/admin/logos/image/pending/"+self.fake.pending).content,self.fake.preview)
        self.assertEqual(self.c.get("/admin/logos/image/pending/../../elsewhere").status_code,404)
        self.assertIn("Опубликовать",self.c.get("/admin/logos/new").text)
        fields=self.fields(csrf)|{"expected":"","kind":"merchant_mark"}
        files={"image":("synthetic.png",self.fake.preview,"image/png")}
        self.assertEqual(self.c.post("/admin/logos/save",data=fields,files=files,headers={"origin":"https://evil.example"}).status_code,403)
        self.assertEqual(self.c.post("/admin/logos/save",data=fields|{"csrf":"bad"},files=files,headers=self.origin).status_code,403)
        self.assertEqual(self.c.post("/admin/logos/save",data=fields|{"code":self.code()},files=files,headers=self.origin).status_code,401)
        self.assertFalse(self.fake.operations)
        result=self.c.post("/admin/logos/save",data=fields,files=files,headers=self.origin,follow_redirects=False)
        self.assertEqual(result.status_code,303,result.text)
        self.assertEqual(self.fake.operations[0][0],"/_internal/logos-admin/upsert")
        self.assertEqual(self.fake.operations[0][1]["aliases"],["One","Two"])
        self.assertIsNone(self.fake.operations[0][1]["expected"])
        self.assertNotIn("password",self.fake.operations[0][1])
    def test_approve_replacement_with_review_and_fresh_totp(self):
        csrf=self.login(); path="/admin/logos/review/"+self.fake.pending
        self.assertIn("Одобрить и опубликовать",self.c.get(path).text)
        fields=self.fields(csrf)|{"action":"approve","replacement":"brand-x|"+"b"*64}
        without=dict(fields);without.pop("reviewed")
        self.assertEqual(self.c.post(path,data=without,headers=self.origin).status_code,400)
        self.assertFalse(self.fake.operations)
        response=self.c.post(path,data=fields,headers=self.origin,follow_redirects=False)
        self.assertEqual(response.status_code,303,response.text)
        target,payload=self.fake.operations[0]
        self.assertTrue(target.endswith(self.fake.pending))
        self.assertEqual(payload["expected"],"b"*64)
        self.assertEqual(payload["action"],"approve")
        self.assertEqual(payload["id"],"brand-x")
    def test_delete_uses_revision_and_reauth(self):
        csrf=self.login()
        self.assertIn("Удалить из публичного каталога",self.c.get("/admin/logos/edit/brand-x").text)
        data=dict(csrf=csrf,password="synthetic-password-123",code=self.code(1),id="brand-x",expected="b"*64)
        self.assertEqual(self.c.post("/admin/logos/delete",data=data,headers=self.origin,follow_redirects=False).status_code,303)
        self.assertEqual(self.fake.operations,[("/_internal/logos-admin/delete",{"id":"brand-x","expected":"b"*64})])

if __name__=="__main__":unittest.main()
