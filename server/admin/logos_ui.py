"""Independent, unprivileged logo administration through a fixed local API endpoint."""
from __future__ import annotations

import asyncio
import base64
import json
from pathlib import Path
import re
from urllib.error import HTTPError, URLError
from urllib.request import build_opener, HTTPRedirectHandler, ProxyHandler, Request as UrlRequest
from uuid import UUID

from fastapi import Request
from fastapi.responses import PlainTextResponse, Response
from starlette.datastructures import UploadFile

ID = re.compile(r"[a-z0-9](?:[a-z0-9-]{0,62}[a-z0-9])?\Z")
REV = re.compile(r"[a-f0-9]{64}\Z")
API = "http://127.0.0.1:18084"  # never user supplied, never redirected or sent to external proxies
MAX_IMAGE = 48 * 1024
MAX_REPLY = 1024 * 1024


class ApiFault(Exception):
    def __init__(self, status):
        self.status = status


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


class LogoClient:
    def __init__(self, token_file):
        p = Path(token_file)
        if p.stat().st_size > 65:
            raise ValueError("Invalid logo moderator secret")
        self.token = p.read_text(encoding="ascii").strip()
        if not REV.fullmatch(self.token):
            raise ValueError("Invalid logo moderator secret")
        self.opener = build_opener(ProxyHandler({}), NoRedirect())

    def call(self, endpoint, payload=None, image=False):
        if not endpoint.startswith(("/_internal/logos-admin/", "/v1/logos/images/")):
            raise ValueError("Unsupported catalog operation")
        raw = None if payload is None else json.dumps(payload, ensure_ascii=False).encode()
        request = UrlRequest(API+endpoint, data=raw,
                             headers={"Authorization":"Bearer "+self.token, "Accept":"image/png" if image else "application/json",
                                      "Content-Type":"application/json"})
        try:
            with self.opener.open(request, timeout=8) as r:
                output = r.read((MAX_IMAGE if image else MAX_REPLY) + 1)
                if image:
                    if len(output) > MAX_IMAGE or r.headers.get_content_type() != "image/png" or not output.startswith(b"\x89PNG\r\n\x1a\n"):
                        raise ApiFault(502)
                    return output
                if len(output) > MAX_REPLY:
                    raise ApiFault(502)
                return json.loads(output.decode("utf-8"))
        except HTTPError as exc:
            raise ApiFault(exc.code) from None
        except (URLError, OSError, ValueError):
            raise ApiFault(503) from None


def register_logo_pages(app, config, *, session, csrf_ok, peer, auth_store, esc, hidden, page, redirect):
    token_path = config.get("logo_admin_token_file")
    if not token_path:
        return False
    client = LogoClient(token_path)

    async def call(path, payload=None, image=False):
        return await asyncio.to_thread(client.call, path, payload, image)

    def fail(value):
        status = value.status if isinstance(value, ApiFault) else 400
        message = {400:"Недопустимый PNG, метаданные или источник. Проверьте поля и размер файла.",
                   401:"Сервис каталога недоступен. Проверьте его локальную конфигурацию.",
                   404:"Эта запись уже отсутствует.", 409:"Каталог изменился, совпали алиасы или достигнут лимит. Откройте страницу заново.",
                   413:"Файл слишком большой.", 429:"Лимит запросов исчерпан."}.get(status,"Сервис каталога недоступен. Повторите позже.")
        return page("Ошибка",f'<p class="error">{esc(message)}</p><a href="/admin/logos">Вернуться в каталог</a>', status if status in {400,404,409,413,429} else 503)

    def safe_id(id_):
        if not isinstance(id_, str) or not ID.fullmatch(id_):
            raise ValueError("Invalid ID")
        return id_

    def safe_uuid(sid):
        return str(UUID(sid))

    async def confirm(request, form, auth):
        if not csrf_ok(form.get("csrf"), auth["csrf"]):
            return PlainTextResponse("Forbidden",403)
        password, code = form.get("password", ""), form.get("code", "")
        if not isinstance(password,str) or not isinstance(code,str) or not await asyncio.to_thread(auth_store.check_credentials,password,code,peer(request)):
            return page("Подтверждение",'<p class="error">Подтвердите пароль и новый одноразовый код. Уже использованный код не подходит.</p><a href="/admin/logos">Назад</a>',401)
        return None

    def reauth():
        return '<label>Пароль<input required name="password" type="password" maxlength="1024" autocomplete="current-password"></label><label>Новый одноразовый код<input name="code" required inputmode="numeric" pattern="[0-9]{6}" maxlength="6" autocomplete="one-time-code"></label>'

    def metadata_form(entry, licenses, *, allow_generic=True, fixed_id=False):
        selected = entry.get("license", "PD-textlogo")
        options = "".join(f'<option value="{esc(v)}"{" selected" if selected==v else ""}>{esc(v)}</option>' for v in licenses)
        aliases = ", ".join(entry.get("aliases", []))
        id_value=esc(entry.get("id",""))
        output = f'<label>ID (a-z, 0-9, дефис)<input name="id" maxlength="64" value="{id_value}" required {"readonly" if fixed_id else ""}></label>'
        output += f'<label>Название магазина<input name="brand" maxlength="100" value="{esc(entry.get("brand",""))}" required></label><label>Алиасы через запятую (до 16)<input name="aliases" maxlength="1616" value="{esc(aliases)}" required></label>'
        if allow_generic:
            kind = entry.get("kind", "merchant_mark")
            output += '<label>Тип изображения<select name="kind"><option value="merchant_mark"'+(' selected' if kind=='merchant_mark' else '')+'>Логотип бренда</option><option value="generic"'+(' selected' if kind=='generic' else '')+'>Оригинальная условная иконка</option></select></label>'
        output += f'<label>Лицензия<select name="license">{options}</select></label><label>Авторство / атрибуция<input name="attribution" maxlength="1200" value="{esc(entry.get("attribution",""))}" required></label><label>Источник (точная страница Commons; условная иконка — GitHub Luna Nest)<input name="source_url" maxlength="1024" value="{esc(entry.get("source_url",""))}" required></label>'
        return output

    def review_notice():
        return '<label><input type="checkbox" name="reviewed" value="yes" required> Проверены изображение, право на публикацию и источник. На изображении нет личных данных, QR, штрихкода, номера карты или фотографии карты.</label>'

    def parse_fields(f, generic=False):
        data = {field:f.get(field) for field in ("id", "brand", "license", "source_url", "attribution", "aliases")}
        if not all(isinstance(value,str) for value in data.values()):
            raise ValueError("Invalid fields")
        data["id"] = safe_id(data["id"])
        data["aliases"] = [a.strip() for a in data["aliases"].split(",") if a.strip()]
        if generic:
            data["kind"] = f.get("kind","merchant_mark")
        return data

    @app.get("/admin/logos")
    async def index(request: Request):
        auth=session(request)
        if not auth: return redirect("/admin/login")
        try:
            content=await call("/_internal/logos-admin/list")
        except ApiFault as exc:
            return fail(exc)
        body = '<p><a href="/admin/">← Обновления сервера</a></p><section><h2>Публичный каталог логотипов</h2><p>Здесь только изображения магазинов, не фотографии карт. Изменения не обновляют API/CD и не требуют новой APK. Предложения пользователей публикуются лишь после проверки.</p><p><a href="/admin/logos/new">＋ Добавить логотип</a></p>'
        for entry in content["logos"]:
            id_ = esc(entry["id"])
            body+= f'<article><img class="logo-preview" src="/admin/logos/image/active/{id_}" alt="" loading="lazy"><strong>{esc(entry["brand"])}</strong> · {esc(entry["license"])}<p class="muted">{esc(", ".join(entry["aliases"]))}</p><a href="/admin/logos/edit/{id_}">Изменить / удалить</a></article>'
        body += '</section><section><h2>Предложения пользователей</h2>'
        for pending in content["pending"]:
            sid=esc(pending["suggestion_id"])
            body+=f'<article><strong>{esc(pending["brand"])}</strong><p><a href="/admin/logos/review/{sid}">Открыть, проверить и решить</a></p></article>'
        if not content["pending"]: body+='<p class="muted">Нет ожидающих предложений.</p>'
        return page("Логотипы", body+'</section>')

    @app.get("/admin/logos/image/{kind}/{key}")
    async def preview(request: Request, kind: str, key: str):
        if not session(request):return PlainTextResponse("Not found",404)
        try:
            target = "/v1/logos/images/"+safe_id(key) if kind=="active" else "/_internal/logos-admin/preview/"+safe_uuid(key) if kind=="pending" else None
            if target is None: raise ValueError("Unknown image type")
            return Response(await call(target,image=True),media_type="image/png")
        except (ValueError, ApiFault): return PlainTextResponse("Not found",404)

    def editor(auth, entry, licenses, existing):
        id_ = esc(entry.get("id", "")); revision = esc(entry.get("revision", ""))
        csrf=hidden(auth["csrf"])
        body='<p><a href="/admin/logos">← Каталог</a></p><section><h2>'+('Изменить логотип' if existing else 'Добавить логотип')+'</h2>'
        if existing: body += f'<img class="logo-preview" src="/admin/logos/image/active/{id_}" alt="Текущий логотип">'
        body+=f'<form method="post" action="/admin/logos/save" enctype="multipart/form-data">{csrf}<input type="hidden" name="expected" value="{revision}">'+metadata_form(entry,licenses,fixed_id=existing)
        body+= f'<p>PNG RGB/RGBA, без метаданных или анимации, до 256×256 и 48 КБ.</p><label>Изображение<input type="file" name="image" accept="image/png" {"" if existing else "required"}></label>'
        if existing: body+='<p class="muted">Если не выбран новый файл, остаётся прежняя картинка.</p>'
        body+=review_notice()+reauth()+'<button>Опубликовать проверенный логотип</button></form></section>'
        if existing:
            body+=f'<section><h2>Удалить из публичного каталога</h2><p>Удаление не изменит личные карты пользователей.</p><form method="post" action="/admin/logos/delete">{csrf}<input type="hidden" name="id" value="{id_}"><input type="hidden" name="expected" value="{revision}">'+reauth()+'<button>Удалить логотип</button></form></section>'
        return page("Редактирование",body)

    @app.get("/admin/logos/new")
    async def create(request: Request):
        auth=session(request)
        if not auth:return redirect("/admin/login")
        try:
            content=await call("/_internal/logos-admin/list")
            return editor(auth,{},content["licenses"],False)
        except ApiFault as exc:return fail(exc)

    @app.get("/admin/logos/edit/{id_}")
    async def edit(request: Request,id_:str):
        auth=session(request)
        if not auth:return redirect("/admin/login")
        try:
            safe_id(id_); content=await call("/_internal/logos-admin/list")
            entry=next((x for x in content["logos"] if x["id"]==id_),None)
            if entry is None:return fail(ApiFault(404))
            return editor(auth,entry,content["licenses"],True)
        except (ApiFault,ValueError) as exc:return fail(exc)

    @app.post("/admin/logos/save")
    async def save(request: Request):
        auth=session(request)
        if not auth:return redirect("/admin/login")
        try:
            async with request.form(max_files=1,max_fields=14,max_part_size=4096) as f:
                if not csrf_ok(f.get("csrf"),auth["csrf"]):return PlainTextResponse("Forbidden",403)
                data=parse_fields(f,generic=True)
                expected=f.get("expected") or None
                if expected is not None and (not isinstance(expected,str) or not REV.fullmatch(expected)):raise ValueError("Bad revision")
                if f.get("reviewed")!="yes":raise ValueError("Review required")
                item=f.get("image")
                if isinstance(item,UploadFile) and item.filename:
                    image=await item.read(MAX_IMAGE+1)
                elif expected:
                    image=await call("/v1/logos/images/"+data["id"],image=True)
                else: raise ValueError("Missing image")
                if not 1<=len(image)<=MAX_IMAGE:raise ValueError("Bad size")
                denial=await confirm(request, f, auth)
                if denial:return denial
                data.update(image_base64=base64.b64encode(image).decode(),reviewed=True,expected=expected)
                await call("/_internal/logos-admin/upsert",data)
            return redirect("/admin/logos")
        except (ApiFault,ValueError,TypeError) as exc:return fail(exc)

    @app.post("/admin/logos/delete")
    async def delete(request: Request):
        auth=session(request)
        if not auth:return redirect("/admin/login")
        try:
            async with request.form(max_files=0,max_fields=5,max_part_size=4096) as f:
                if not csrf_ok(f.get("csrf"),auth["csrf"]):return PlainTextResponse("Forbidden",403)
                id_=safe_id(f.get("id"));expected=f.get("expected")
                if not isinstance(expected,str) or not REV.fullmatch(expected):raise ValueError("Invalid revision")
                denial=await confirm(request,f,auth)
                if denial:return denial
                await call("/_internal/logos-admin/delete",{"id":id_,"expected":expected})
            return redirect("/admin/logos")
        except (ApiFault,ValueError,TypeError) as exc:return fail(exc)

    @app.get("/admin/logos/review/{sid}")
    async def review(request: Request,sid:str):
        auth=session(request)
        if not auth:return redirect("/admin/login")
        try:
            sid=safe_uuid(sid);content=await call("/_internal/logos-admin/list")
            entry=next((x for x in content["pending"] if x["suggestion_id"]==sid),None)
            if entry is None:return fail(ApiFault(404))
            csrf=hidden(auth["csrf"]); sid_html=esc(sid)
            body=f'<p><a href="/admin/logos">← Каталог</a></p><section><h2>Предложение (не опубликовано)</h2><img class="logo-preview" src="/admin/logos/image/pending/{sid_html}" alt="Предложенное изображение"><p>Проверьте изображение, источник и лицензию; отредактируйте значения перед публикацией. Если бренд уже существует, выберите замену в списке ниже.</p>'
            body+=f'<form method="post" action="/admin/logos/review/{sid_html}">{csrf}<input type="hidden" name="action" value="approve">'+metadata_form(entry,content["licenses"],allow_generic=False)
            body+='<label>Заменить существующий логотип<select name="replacement"><option value="">Новый логотип с указанным ID</option>'
            for e in content["logos"]:
                body+=f'<option value="{esc(e["id"]+"|"+e["revision"])}">{esc(e["brand"])} · {esc(e["id"])}</option>'
            body+='</select></label>'+review_notice()+reauth()+'<button>Одобрить и опубликовать</button></form></section>'
            body+=f'<section><h2>Отклонить предложение</h2><form method="post" action="/admin/logos/review/{sid_html}">{csrf}<input type="hidden" name="action" value="reject">'+reauth()+'<button>Отклонить и удалить</button></form></section>'
            return page("Проверка логотипа",body)
        except (ApiFault,ValueError) as exc:return fail(exc)

    @app.post("/admin/logos/review/{sid}")
    async def decide(request: Request,sid:str):
        auth=session(request)
        if not auth:return redirect("/admin/login")
        try:
            sid=safe_uuid(sid)
            async with request.form(max_files=0,max_fields=14,max_part_size=4096) as f:
                if not csrf_ok(f.get("csrf"),auth["csrf"]):return PlainTextResponse("Forbidden",403)
                action=f.get("action")
                if action=="approve":
                    if f.get("reviewed")!="yes":raise ValueError("Review required")
                    data=parse_fields(f); expected=None
                    replacement=f.get("replacement")
                    if replacement:
                        replaced,sep,expected=replacement.partition("|")
                        if not sep or not REV.fullmatch(expected):raise ValueError("Invalid replacement")
                        data["id"]=safe_id(replaced)
                    data.update(action="approve",reviewed=True,expected=expected)
                elif action=="reject":data={"action":"reject"}
                else:raise ValueError("Unknown action")
                denial=await confirm(request,f,auth)
                if denial:return denial
                await call("/_internal/logos-admin/moderate/"+sid,data)
            return redirect("/admin/logos")
        except (ApiFault,ValueError,TypeError,AttributeError) as exc:return fail(exc)

    return True
