"""Private administration UI. Runs as an unprivileged user; cannot reach Docker or sudo."""
from __future__ import annotations
import asyncio
import fcntl
import hmac
import html
import ipaddress
import json
import os
import secrets
import tempfile
from pathlib import Path
from urllib.parse import urlsplit

from fastapi import FastAPI, Request
from fastapi.responses import HTMLResponse, RedirectResponse, PlainTextResponse
from starlette.datastructures import UploadFile

from auth import AuthStore
from logos_ui import register_logo_pages
from nearby_ui import register_nearby_pages
from bundle import MAX_ARCHIVE, InvalidBundle, check_compatible, file_digest, inspect

SESSION="__Secure-nest-admin"
PREAUTH="__Secure-nest-admin-csrf"
STYLE="""body{font:16px system-ui;background:#14121c;color:#eee8f7;margin:0;padding:24px}
main{max-width:760px;margin:auto}h1{color:#dfceff}section{background:#25222f;border:1px solid #393342;border-radius:16px;padding:20px;margin:16px 0}
input,button{box-sizing:border-box;font:inherit;border:1px solid #595164;border-radius:10px;padding:12px;margin:6px 0}
input:not([type=file]){display:block;width:100%;background:#14121c;color:#eee8f7}
button{background:#6746a0;color:white;cursor:pointer}label{display:block;color:#c5a1ff}p{line-height:1.55}.muted{color:#aaa2b7}.error{color:#ffb1b1}pre{white-space:pre-wrap;overflow-wrap:anywhere}a{color:#c5a1ff}select{display:block;width:100%;font:inherit;padding:12px;background:#14121c;color:#eee8f7;border:1px solid #595164;border-radius:10px}article{padding:14px 0;border-bottom:1px solid #393342;min-height:84px}.logo-preview{width:72px;height:72px;object-fit:contain;float:left;margin:0 12px 12px 0;background:#fff;border-radius:12px}section:after{content:"";display:block;clear:both}input[type=checkbox]{display:inline;width:auto;margin-right:8px}"""
def esc(x):
    return html.escape(str(x),quote=True)
def page(title,body,status=200):
    return HTMLResponse(f'<!doctype html><html lang="ru"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>{esc(title)}</title><style>{STYLE}</style></head><body><main><h1>Luna Nest · Администрирование</h1>{body}</main></body></html>',status)
def hidden(csrf):
    return f'<input type="hidden" name="csrf" value="{esc(csrf)}">'
def redirect(path):
    return RedirectResponse(path,status_code=303)
def read_json(path, fallback):
    try:
        if path.stat().st_size>64*1024:
            return fallback
        return json.loads(path.read_text())
    except (OSError,ValueError):
        return fallback
def atomic_file(path,data):
    temp=path.with_name("."+path.name+"."+secrets.token_hex(8))
    with temp.open("xb") as f:
        f.write(data); f.flush(); os.fsync(f.fileno())
    os.replace(temp,path)

def create_app(config):
    origin=config["origin"].rstrip("/")
    parsed=urlsplit(origin)
    if parsed.scheme!="https" or parsed.path or parsed.query or parsed.fragment or parsed.username or not parsed.hostname:
        raise ValueError("Admin origin must be a fixed HTTPS origin")
    peers={str(ipaddress.ip_address(x)) for x in config["trusted_proxy_ips"]}
    if not peers:
        raise ValueError("A trusted reverse proxy is required")
    spool=Path(config["spool"])
    state=Path(config["state"])
    key=Path(config["public_key"])
    credentials=config.get("credentials")
    if not credentials:
        raise ValueError("Run interactive administrator initialization first")
    store=AuthStore(spool/"auth.sqlite",credentials)
    app=FastAPI(docs_url=None,redoc_url=None,openapi_url=None)
    package=spool/"upload.zip"
    request_file=spool/"request.json"
    verify_lock=asyncio.Lock()
    def status():
        return read_json(state/"status.json",{"phase":"idle","message":"Готов к обновлению"})
    def installed():
        return read_json(state/"release.json",{})
    def peer(request):
        try:return str(ipaddress.ip_address(request.headers.get("x-real-ip","")))
        except ValueError:return "unknown"
    def csrf_ok(value, expected):
        return isinstance(value,str) and isinstance(expected,str) and len(value)<=100 and hmac.compare_digest(value,expected)
    def session(request):
        return store.session(request.cookies.get(SESSION))
    def busy():
        return request_file.exists() or status().get("phase") in ("queued","working","backup","building","testing","deploying")
    def form(request, **kw):
        return request.form(max_files=1,max_fields=6,max_part_size=8192,**kw)
    logo_pages = register_logo_pages(app,config,session=session,csrf_ok=csrf_ok,peer=peer,auth_store=store,
                                     esc=esc,hidden=hidden,page=page,redirect=redirect)

    nearby_pages = register_nearby_pages(app,config,session=session,csrf_ok=csrf_ok,peer=peer,auth_store=store,
                                       esc=esc,hidden=hidden,page=page,redirect=redirect)

    @app.middleware("http")
    async def security(request, call_next):
        # Uvicorn explicitly uses --no-proxy-headers. Only the known TCP peer can assert HTTPS.
        if (request.client is None or request.client.host not in peers or
            request.headers.get("host")!=parsed.netloc or request.headers.get("x-forwarded-proto")!="https" or
            not request.url.path.startswith("/admin/")):
            return PlainTextResponse("Not found",404)
        if request.method not in ("GET","POST"):
            return PlainTextResponse("Method not allowed",405)
        if request.method=="POST":
            if request.headers.get("origin")!=origin:
                return PlainTextResponse("Forbidden",403)
            try:
                raw=request.headers["content-length"]
                if not raw.isascii() or not raw.isdecimal() or len(raw)>10:
                    raise ValueError()
                size=int(raw)
            except (KeyError,ValueError):
                return PlainTextResponse("Length required",411)
            limit=(MAX_ARCHIVE+64*1024 if request.url.path=="/admin/upload" else
                   64*1024 if request.url.path=="/admin/logos/save" else 16384)
            if size>limit:
                return PlainTextResponse("Request too large",413)
        result=await call_next(request)
        result.headers.update({"Cache-Control":"no-store", "X-Content-Type-Options":"nosniff",
            "X-Frame-Options":"DENY", "Referrer-Policy":"same-origin",
            "Content-Security-Policy":"default-src 'none'; style-src 'unsafe-inline'; img-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'",
            "Permissions-Policy":"camera=(), microphone=(), geolocation=()",
            "Strict-Transport-Security":"max-age=31536000"})
        return result

    @app.get("/admin/login")
    async def login(request:Request):
        nonce=secrets.token_urlsafe(32)
        result=page("Вход",f'<section><h2>Вход администратора</h2><p class="muted">Отдельный пароль и одноразовый код приложения-аутентификатора.</p><form method="post" action="/admin/login">{hidden(nonce)}<label>Пароль<input required name="password" type="password" autocomplete="current-password" maxlength="1024"></label><label>Код из приложения<input required name="code" inputmode="numeric" pattern="[0-9]{{6}}" maxlength="6" autocomplete="one-time-code"></label><button>Войти</button></form></section>')
        result.set_cookie(PREAUTH,nonce,secure=True,httponly=True,samesite="strict",path="/admin/",max_age=300)
        return result
    @app.post("/admin/login")
    async def login_post(request:Request):
        async with form(request) as f:
            if not csrf_ok(f.get("csrf"),request.cookies.get(PREAUTH)):
                return page("Ошибка",'<p class="error">Обнови страницу входа.</p><a href="/admin/login">Вход</a>',403)
            password=f.get("password",""); code=f.get("code","")
            ok=isinstance(password,str) and isinstance(code,str) and await asyncio.to_thread(store.check_credentials,password,code,peer(request))
        if not ok:
            return page("Ошибка",'<section><p class="error">Не удалось войти. Проверь пароль, свежий код и попробуй позже.</p><a href="/admin/login">Вход</a></section>',401)
        token=store.issue(); result=redirect("/admin/")
        result.set_cookie(SESSION,token,secure=True,httponly=True,samesite="strict",path="/admin/",max_age=900)
        result.delete_cookie(PREAUTH,path="/admin/",secure=True,httponly=True,samesite="strict")
        return result

    @app.get("/admin/")
    async def home(request:Request):
        auth=session(request)
        if not auth:return redirect("/admin/login")
        rel=installed(); st=status()
        body=f'<p class="muted">Установленная версия API: {esc(rel.get("version","неизвестна"))}</p>'
        if logo_pages:body+='<p><a href="/admin/logos">Управление каталогом логотипов</a></p>'
        if nearby_pages:body+='<p><a href="/admin/nearby">Управление геокаталогом магазинов</a></p>'
        body+=f'<section><h2>Статус</h2><p>{esc(st.get("message",""))}</p><p class="muted">{esc(st.get("time",""))}</p><a href="/admin/">Обновить статус</a></section>'
        csrf=hidden(auth["csrf"])
        if not busy():
            body+=f'<section><h2>Загрузить обновление</h2><p>Только подписанный ZIP Luna Nest, до 64 МБ.</p><form method="post" action="/admin/upload" enctype="multipart/form-data">{csrf}<input name="package" type="file" accept=".zip,application/zip" required><br><button>Проверить архив</button></form></section>'
            if package.is_file():
                try:
                    m=await asyncio.to_thread(inspect,package,key); check_compatible(m,rel)
                    sha=await asyncio.to_thread(file_digest,package)
                    body+=f'<section><h2>Готово к установке: {esc(m["version"])}</h2><p>Подпись и содержимое проверены. API будет перезапущен, базы сохранены.</p><p class="muted">SHA-256: <code>{sha}</code></p><form method="post" action="/admin/apply">{csrf}<input type="hidden" name="digest" value="{sha}"><label>Подтверди пароль<input required name="password" type="password" autocomplete="current-password" maxlength="1024"></label><label>Новый одноразовый код<input name="code" required inputmode="numeric" pattern="[0-9]{{6}}" maxlength="6" autocomplete="one-time-code"></label><button>Установить {esc(m["version"])}</button></form></section>'
                except (InvalidBundle,OSError,KeyError,ValueError):
                    body+='<p class="error">Архив не относится к текущей версии или подпись неверна.</p>'
        else:
            body+='<section><p>Обновление поставлено в очередь или выполняется. Можно закрыть страницу; статус сохранится.</p></section>'
        body+=f'<form method="post" action="/admin/logout">{csrf}<button>Выйти</button></form>'
        return page("Обновления",body)
    @app.post("/admin/upload")
    async def upload(request:Request):
        auth=session(request)
        if not auth:return redirect("/admin/login")
        async with verify_lock:
            if busy():return page("Обновление",'<p>Уже выполняется обновление.</p><a href="/admin/">Назад</a>',409)
            temp=None
            try:
                async with form(request) as f:
                    if not csrf_ok(f.get("csrf"),auth["csrf"]):
                        return PlainTextResponse("Forbidden",403)
                    item=f.get("package")
                    if not isinstance(item,UploadFile):
                        raise InvalidBundle("Select ZIP")
                    fd,n=tempfile.mkstemp(prefix=".upload-",dir=spool)
                    temp=Path(n); total=0
                    with os.fdopen(fd,"wb") as out:
                        while block:=await item.read(65536):
                            total+=len(block)
                            if total>MAX_ARCHIVE: raise InvalidBundle("Archive too large")
                            out.write(block)
                        out.flush(); os.fsync(out.fileno())
                    m=await asyncio.to_thread(inspect,temp,key)
                    check_compatible(m,installed())
                    os.replace(temp,package)
                return redirect("/admin/")
            except (InvalidBundle,OSError,ValueError,KeyError):
                return page("Ошибка",'<section><p class="error">Архив не прошёл проверку или не совместим с установленной версией. Ничего не изменено.</p><a href="/admin/">Назад</a></section>',400)
            finally:
                if temp is not None:temp.unlink(missing_ok=True)
    @app.post("/admin/apply")
    async def apply(request:Request):
        auth=session(request)
        if not auth:return redirect("/admin/login")
        async with verify_lock:
            if busy():return page("Обновление",'<p>Обновление уже выполняется.</p><a href="/admin/">Назад</a>',409)
            try:
                async with form(request) as f:
                    if not csrf_ok(f.get("csrf"),auth["csrf"]):
                        return PlainTextResponse("Forbidden",403)
                    m=await asyncio.to_thread(inspect,package,key); check_compatible(m,installed())
                    sha=await asyncio.to_thread(file_digest,package)
                    if f.get("digest")!=sha: raise InvalidBundle("Package changed")
                    password=f.get("password",""); code=f.get("code","")
                    ok=isinstance(password,str) and isinstance(code,str) and await asyncio.to_thread(store.check_credentials,password,code,peer(request))
                    if not ok:
                        return page("Ошибка",'<section><p class="error">Подтверди пароль и новый одноразовый код. Повторно использованный код не подходит.</p><a href="/admin/">Назад</a></section>',401)
                atomic_file(request_file,json.dumps({"sha256":sha}).encode())
                return redirect("/admin/")
            except (InvalidBundle,OSError,KeyError,ValueError):
                return page("Ошибка",'<p class="error">Не удалось поставить проверенный архив в очередь.</p><a href="/admin/">Назад</a>',400)
    @app.post("/admin/logout")
    async def logout(request:Request):
        auth=session(request)
        if auth:
            async with form(request) as f:
                if not csrf_ok(f.get("csrf"),auth["csrf"]):return PlainTextResponse("Forbidden",403)
            store.logout(request.cookies[SESSION])
        result=redirect("/admin/login"); result.delete_cookie(SESSION,path="/admin/",secure=True,httponly=True,samesite="strict")
        return result
    return app

def app_factory():
    return create_app(json.loads(Path("/etc/luna-nest-admin/web.json").read_text()))
