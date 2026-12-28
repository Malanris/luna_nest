"""Unprivileged admin pages for public POIs, via the existing private gateway."""
from __future__ import annotations

import asyncio
import math
import re
from urllib.parse import urlencode

from fastapi import Request
from fastapi.responses import PlainTextResponse

import logos_ui

PREFIX = "/_internal/logos-admin/nearby"
ID = re.compile(r"(?:p-[a-f0-9]{64}-[a-f0-9]{64}|m-[a-f0-9]{32})\Z")


def register_nearby_pages(app, config, *, session, csrf_ok, peer, auth_store, esc, hidden, page, redirect):
    token = config.get("logo_admin_token_file")
    if not token:
        return False
    client = logos_ui.LogoClient(token)

    async def call(path, payload=None):
        return await asyncio.to_thread(client.call, PREFIX + path, payload)

    def fail(exc):
        status = exc.status if isinstance(exc, logos_ui.ApiFault) else 400
        message = {400: "Проверьте названия, координаты и выбранный город.",
                   404: "Точка или георедактор не найдены. Проверьте версию API.",
                   409: "Точка изменена другим запросом или заполнен лимит правок. Откройте её снова.",
                   413: "Слишком большой запрос."}.get(status, "Сервис геокаталога недоступен.")
        return page("Геокаталог", f'<p class="error">{esc(message)}</p><a href="/admin/nearby">Вернуться</a>',
                    status if status in {400,404,409,413} else 503)

    def safe_id(value):
        if not isinstance(value, str) or not ID.fullmatch(value):
            raise ValueError("Invalid ID")
        return value

    def href(city, q="", page_no=0, deleted=False):
        return "/admin/nearby?" + urlencode(dict(city=city, q=q, page=page_no, deleted=str(deleted).lower()))

    def reauth():
        return ('<label>Пароль администратора<input required name="password" type="password" '
                'autocomplete="current-password" maxlength="1024"></label>'
                '<label>Новый одноразовый код<input required name="code" '
                'inputmode="numeric" pattern="[0-9]{6}" maxlength="6" autocomplete="one-time-code"></label>')

    def introduction():
        return ('<p><a href="/admin/">← Администрирование</a></p>'
                '<section><h2>Геокаталог магазинов</h2>'
                '<p>Выберите город и найдите любую торговую сеть по её названию. '
                'Используйте одно из показанных подходящих названий для карты в приложении '
                'или установите его в разделе «Геопоиск карт → Названия торговых сетей». '
                'Данные разных источников могут содержать несколько записей одного магазина.</p>'
                '<p class="muted">Корректировки не меняют исходные лицензированные базы и действуют '
                'только при поиске через этот сервер. Скачанная офлайн-база пока остаётся прежней '
                'и может иметь приоритет на телефоне. Публичные точки доступны другим пользователям; '
                'не указывайте личные адреса, имена или данные карт.</p></section>')

    def fmtpoint(row):
        p = row["payload"] or row["original"]
        names = " · ".join(p["names"])
        labels = ", ".join(row["accepted_names"]) or "Нет подходящего названия для карт"
        status = ("Скрыта" if row["payload"] is None else
                  "Добавлена вручную" if row["pack_id"] is None else
                  "Исправлена" if row["revision"] else "Исходная")
        if row["pack_id"] and not row["source_present"]:
            status += " · исходная запись отсутствует в текущей базе"
        return (f'<article><strong>{esc(names)}</strong> · {esc(status)}'
                f'<p>Названия карты: <strong>{esc(labels)}</strong><br>'
                f'<span class="muted">{esc(p["lat"])}; {esc(p["lon"])} · '
                f'{esc(row["source"])} · {esc(row["license"])}</span></p>'
                f'<a href="/admin/nearby/edit/{esc(safe_id(row["id"]))}">Изменить / удалить</a></article>')

    @app.get("/admin/nearby")
    async def index(request: Request, city: str = "", q: str = "", page_no: int = 0, deleted: bool = False):
        # The URL uses "page" to keep links short; parse it as a bounded integer.
        auth = session(request)
        if not auth:
            return redirect("/admin/login")
        try:
            page_no = int(request.query_params.get("page", page_no))
            if len(city)>120 or len(q)>160 or not 0 <= page_no <= 1_000_000:
                raise ValueError("Invalid query")
            query = urlencode(dict(city=city,q=q,page=page_no,deleted=str(deleted).lower()))
            result = await call("/list?" + query)
            body = introduction() + '<section><form method="get" action="/admin/nearby"><label>Город<select name="city" required>'
            body += '<option value="">Выберите город</option>'
            for name in result["cities"]:
                body += (f'<option value="{esc(name)}"{" selected" if name==city else ""}>{esc(name)}</option>')
            body += (f'</select></label><label>Название магазина или сети<input name="q" '
                     f'value="{esc(q)}" maxlength="160" placeholder="Например, Пятёрочка"></label>'
                     f'<label><input type="checkbox" name="deleted" value="true"{" checked" if deleted else ""}>'
                     'Включить скрытые точки</label><button>Найти</button></form>')
            if city:
                body += f'<p><a href="/admin/nearby/new?{esc(urlencode(dict(city=city)))}">＋ Добавить точку в этот город</a></p>'
                if not result["points"]:
                    body += '<p>Точки не найдены. Попробуйте другое название.</p>'
                body += "".join(fmtpoint(row) for row in result["points"])
                body += f'<p>Страница {page_no+1} '
                if page_no>0:
                    body += f' · <a href="{esc(href(city,q,page_no-1,deleted))}">‹ Назад</a>'
                if result["next"]:
                    body += f' · <a href="{esc(href(city,q,page_no+1,deleted))}">Вперёд ›</a>'
                body += '</p>'
            return page("Геокаталог", body + "</section>")
        except (logos_ui.ApiFault,ValueError,KeyError,TypeError) as exc:
            return fail(exc)

    def fields(city, row, csrf):
        ident = "" if row is None else safe_id(row["id"])
        rev = "" if row is None else str(row["revision"])
        payload = {} if row is None else row["payload"] or row["original"]
        names = "\n".join(payload.get("names",[]))
        return (f'<form method="post" action="/admin/nearby/change">{hidden(csrf)}'
                f'<input type="hidden" name="action" value="save">'
                f'<input type="hidden" name="id" value="{esc(ident)}">'
                f'<input type="hidden" name="revision" value="{esc(rev)}">'
                f'<input type="hidden" name="city" value="{esc(city)}"><p>Город: <strong>{esc(city)}</strong></p>'
                f'<label>Широта<input required type="number" step="any" min="-90" max="90" '
                f'name="lat" value="{esc(payload.get("lat",""))}"></label>'
                f'<label>Долгота<input required type="number" step="any" min="-180" max="180" '
                f'name="lon" value="{esc(payload.get("lon",""))}"></label>'
                f'<label>Названия / варианты имени (до 6, каждое с новой строки)'
                f'<textarea required name="names" maxlength="1000" rows="6" '
                f'style="box-sizing:border-box;width:100%;background:#14121c;color:#eee8f7;font:inherit;padding:12px">{esc(names)}</textarea>'
                '</label><p class="muted">Указывайте только публичные названия торговой точки. '
                'Эти названия будут доступны приложению для точного сопоставления карт.</p>'
                + reauth() + '<button>Сохранить публичную точку</button></form>')

    @app.get("/admin/nearby/new")
    async def create(request: Request, city: str = ""):
        auth = session(request)
        if not auth:
            return redirect("/admin/login")
        try:
            result = await call("/list")
            if city not in result["cities"]:
                raise ValueError("Unknown city")
            body = introduction() + f'<section><h2>Новая точка</h2>{fields(city,None,auth["csrf"])}</section>'
            return page("Новая точка", body)
        except (logos_ui.ApiFault,ValueError,KeyError,TypeError) as exc:
            return fail(exc)

    @app.get("/admin/nearby/edit/{point_id}")
    async def edit(request: Request, point_id: str):
        auth = session(request)
        if not auth:
            return redirect("/admin/login")
        try:
            point_id = safe_id(point_id)
            row = await call("/point/" + point_id)
            csrf = auth["csrf"]
            revision = row["revision"]
            source = row["original"]
            body = f'<p><a href="{esc(href(row["city"]))}">← Назад к городу</a></p>'
            body += f'<section><h2>Правка точки</h2>{fmtpoint(row)}'
            if source:
                body += (f'<p class="muted">Исходная точка: {esc(", ".join(source["names"]))} · '
                         f'{esc(source["lat"])}; {esc(source["lon"])} · {esc(row["attribution"])}</p>')
            body += fields(row["city"],row,csrf) + "</section>"
            for action, title in (("delete","Удалить из серверного поиска"),("restore","Убрать исправление и вернуться к исходной базе")):
                if action=="delete" and row["payload"] is None:
                    continue
                if action=="restore" and (not source or not revision):
                    continue
                body += (f'<section><h2>{esc(title)}</h2><p class="muted">'
                         'Другие источники могут содержать дублирующую точку; исходный офлайн-пак не меняется.</p>'
                         f'<form method="post" action="/admin/nearby/change">{hidden(csrf)}'
                         f'<input type="hidden" name="id" value="{esc(point_id)}">'
                         f'<input type="hidden" name="revision" value="{esc(revision)}">'
                         f'<input type="hidden" name="city" value="{esc(row["city"])}">'
                         f'<input type="hidden" name="action" value="{action}">'
                         + reauth() + f'<button>{esc(title)}</button></form></section>')
            return page("Правка точки",body)
        except (logos_ui.ApiFault,ValueError,KeyError,TypeError) as exc:
            return fail(exc)

    @app.post("/admin/nearby/change")
    async def change(request: Request):
        auth = session(request)
        if not auth:
            return redirect("/admin/login")
        try:
            async with request.form(max_files=0,max_fields=11,max_part_size=4096) as form:
                if not csrf_ok(form.get("csrf"),auth["csrf"]):
                    return PlainTextResponse("Forbidden",403)
                action = form.get("action")
                if action not in {"save","delete","restore"}:
                    raise ValueError("Invalid action")
                record_id = form.get("id","")
                revision = form.get("revision","")
                city = form.get("city","")
                if not isinstance(city,str) or not 1<=len(city)<=120:
                    raise ValueError("Invalid city")
                if record_id:
                    record_id = safe_id(record_id)
                    if not isinstance(revision,str) or not re.fullmatch(r"[0-9]{1,19}",revision):
                        raise ValueError("Invalid revision")
                    revision = int(revision)
                elif action!="save" or revision:
                    raise ValueError("Invalid create")
                else:
                    record_id,revision = None,None
                data = dict(action=action,id=record_id,revision=revision)
                if action=="save":
                    lat,lon=float(form.get("lat")),float(form.get("lon"))
                    names = form.get("names","")
                    if not (math.isfinite(lat) and math.isfinite(lon) and -90<=lat<=90 and -180<=lon<=180
                            and isinstance(names,str) and len(names)<=1000):
                        raise ValueError("Invalid fields")
                    names = [n.strip() for n in names.splitlines() if n.strip()]
                    if not 1<=len(names)<=6 or any(len(n.encode("utf-16-le"))//2>160 for n in names):
                        raise ValueError("Invalid names")
                    data.update(city=city,lat=lat,lon=lon,names=names)
                password,code=form.get("password",""),form.get("code","")
                if not isinstance(password,str) or not isinstance(code,str) or not await asyncio.to_thread(
                        auth_store.check_credentials,password,code,peer(request)):
                    return page("Подтверждение", '<p class="error">Подтвердите пароль и свежий одноразовый код.</p>'
                                '<a href="/admin/nearby">Вернуться</a>',401)
                await call("/change",data)
            return redirect(href(city,deleted=True))
        except (logos_ui.ApiFault,ValueError,TypeError,OverflowError) as exc:
            return fail(exc)

    return True
