"""Authenticated browser entrypoint and permission checks for geo administration."""
import re
import sys
import tempfile
import time
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from auth import counter_code, new_credentials
from web import create_app
import install_nearby_admin as installer

PREFIX="/_internal/logos-admin/nearby"
ID="p-"+"a"*64+"-"+"b"*64

class FakeClient:
    def __init__(self):
        self.operations=[]
        point=dict(lat=55.001,lon=83.001,names=["<script>test</script>"])
        self.row=dict(id=ID,city="Город",pack_id="a"*64,source="geofabrik",license="ODbL-1.0",
                      attribution="notice",original=point,payload=point,revision=0,source_present=True,
                      accepted_names=["<script>test</script>","Alias"])
    def call(self,path,payload=None,image=False):
        if payload is not None:self.operations.append((path,payload));return {"ok":True}
        if path.startswith(PREFIX+"/list"):return dict(cities=["Город"],points=[self.row],next=False)
        if path==PREFIX+"/point/"+ID:return self.row
        raise AssertionError(path)


def test_geo_admin_browse_change_and_browser_guards():
    with tempfile.TemporaryDirectory() as directory:
        root=Path(directory);spool=root/"spool";spool.mkdir();state=root/"state";state.mkdir()
        fake=FakeClient();credentials=new_credentials("synthetic-geo-password")
        config=dict(origin="https://nest.example",trusted_proxy_ips=["192.0.2.1"],spool=str(spool),
                    state=str(state),public_key=str(root/"unused"),credentials=credentials,
                    logo_admin_token_file=str(root/"fake-token"))
        with patch("logos_ui.LogoClient",return_value=fake):app=create_app(config)
        origin={"origin":"https://nest.example"}
        c=TestClient(app,base_url="https://nest.example",client=("192.0.2.1",1),
                     headers={"host":"nest.example","x-forwarded-proto":"https","x-real-ip":"192.0.2.2"})
        def otp(offset=0):return counter_code(credentials["totp_secret"],int(time.time())//30+offset)
        assert c.get("/admin/nearby",follow_redirects=False).status_code==303
        pre=c.get("/admin/login")
        csrf=lambda page:re.search(r'name="csrf" value="([^"]+)"',page.text).group(1)
        assert c.post("/admin/login",headers=origin,data={"csrf":csrf(pre),"password":"synthetic-geo-password",
            "code":otp()},follow_redirects=False).status_code==303
        home=c.get("/admin/")
        assert "/admin/nearby" in home.text
        listing=c.get("/admin/nearby",params={"city":"Город","q":"Alias"})
        assert listing.status_code==200 and "Названия карты" in listing.text
        assert "&lt;script&gt;test&lt;/script&gt;" in listing.text
        assert "<script>" not in listing.text
        assert c.get("/admin/nearby/new",params={"city":"Город"}).status_code==200
        edit=c.get("/admin/nearby/edit/"+ID)
        assert "Удалить из серверного поиска" in edit.text
        data=dict(csrf=csrf(home),action="save",id=ID,revision="0",city="Город",lat="55.003",
                  lon="83.003",names="Alias\nИсправленное имя",password="synthetic-geo-password",code=otp(1))
        assert c.post("/admin/nearby/change",data=data,headers={"origin":"https://evil.example"}).status_code==403
        assert c.post("/admin/nearby/change",data={**data,"csrf":"wrong"},headers=origin).status_code==403
        assert c.post("/admin/nearby/change",data={**data,"code":otp()},headers=origin).status_code==401
        assert not fake.operations
        assert c.post("/admin/nearby/change",data=data,headers=origin,follow_redirects=False).status_code==303
        path,payload=fake.operations[0]
        assert path==PREFIX+"/change"
        assert payload==dict(action="save",id=ID,revision=0,city="Город",lat=55.003,lon=83.003,
                             names=["Alias","Исправленное имя"])
        c.close()


def test_installer_pins_exact_new_modules():
    directory=Path(__file__).resolve().parents[1]
    for filename,expected in installer.EXPECTED.items():
        assert installer.digest((directory/filename).read_bytes())==expected
