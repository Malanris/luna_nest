# Luna Nest server preview / свой сервер

Один и тот же протокол для собственного сервера и будущего Luna Cloud. Здесь нет биллинга, платёжных интеграций и серверных ключей шифрования дел. **Это предварительная версия для тестовой семьи:** поддерживаются семейные дела, карты лояльности, покупки и события. При первом подключении семейных разделов Android предлагает перенести поддерживаемые записи целиком. Фото, напоминания, заметки и данные локального режима не загружаются.

## Запуск

1. Установите Docker Engine с Compose. Создайте DNS-запись для своего домена и откройте входящие TCP-порты 80/443 для Caddy. База и Auth не имеют портов на хосте. Android задаёт адрес вида `https://nest.example.net`, без `/v1`.
2. Выполните `cp .env.example .env && chmod 600 .env`. Впишите домен, SMTP-настройки и **четыре разных** случайных секрета, каждый из отдельного запуска `openssl rand -hex 32`. SMTP должен принимать почту от указанного отправителя; не указывайте настоящий пароль любого личного ящика вместо отдельной SMTP-учётки. OTP приходит в письме. Семейное приглашение показывается QR-кодом в приложении.
3. Выполните `docker compose up -d --build` в этом каталоге. Убедитесь, что `curl --fail https://ВАШ-ДОМЕН/healthz` возвращает `{"ok":true}`, а код приходит двум тестовым пользователям. Если используется собственный обратный прокси, не выставляйте Auth, БД или внутренний API напрямую. Только доверенный TLS-прокси должен иметь доступ к порту API: там настройка Uvicorn доверяет заголовкам прокси. Сетевые настройки по умолчанию это ограничивают.
4. Создайте семью под первым подтверждённым почтовым адресом, покажите второму участнику QR через «Семья → Пригласить по QR». На втором устройстве войдите в свой аккаунт на том же сервере, откройте «Семья → Ввести код приглашения или устройства», отсканируйте QR и подтвердите вход в семью. Затем проверьте назначение, сдачу на проверку и приёмку на двух профилях. Письма OTP отправляются через ваш SMTP. Пакеты приложения, сетевые подсказки и статусы подписки на сервере не загружаются к сторонним сервисам.

Схема и отдельные роли для Auth/relay создаются только при инициализации **пустого** Docker-тома. Ошибочные данные в `.env` после первого запуска не исправляются сбросом хранилища: проверяйте конфигурацию и делайте резервную копию перед изменением существующего тома. Перед выходом за пределы тестовой семьи настройте лимиты и мониторинг писем, объёма базы и отказов, проверьте доставку (SPF/DKIM/DMARC), восстановление из копий и правила хранения данных. Не записывайте тела запросов и токены в журналы прокси. Штатные Auth OTP-лимиты сохранены; частый запрос кодов у большого числа пользователей требует отдельной настройки SMTP и лимитов GoTrue.

## Обновление с 0.2.0-e1/e2

Сделайте резервную копию обеих баз. В действующем каталоге замените исходники
сервера на e3, сохранив **свои** `.env`, Compose project name и тома. Запустите
`docker compose up -d --build api`, затем проверьте `/healthz`. API добавит
таблицу записей при запуске. Не используйте `docker compose down -v`.
Учётные записи, семьи и дела остаются в существующих базах; старые APK могут
продолжать работать с разделом дел.


## Обновление с 0.2.0-e3–e6 для QR-приглашений

Сделайте резервную копию обеих баз. Обновите файлы API из комплекта e7: `api.py` и `records.sql`. Сохраните текущие `.env`, Compose-проект, внешние сети и тома. Запустите `docker compose up -d --build api` с теми же аргументами проекта, env и override-файлами, которыми запускали действующий сервер. Убедитесь, что `/healthz` отвечает `{"ok":true}`. API добавит поддержку QR без пересоздания БД. Настройки SMTP, почтовый вход и маршруты прокси менять не нужно; существующие приглашения с привязкой к почте продолжают работать. QR создаёт APK e7 на обновлённом сервере.

## Что видно серверу

Сервер принимает зашифрованные полезные данные и не хранит ключи семейных дел: заголовок, заметку и дату нельзя прочесть из его записей. Ему всё же видны email для входа/приглашений, имена семей и отображаемые псевдонимы, принадлежность к семье, идентификаторы владельца/исполнителя, статус и последовательность изменений. Имена семьи не стоит использовать для хранения приватных данных. QR-приглашение не привязано к почте: принять его может первый новый участник с подтверждённым аккаунтом на этом сервере. Код действует пять минут, а новый код отменяет предыдущий неиспользованный. Старые клиенты могут выдавать приглашения с привязкой к **проверенной** почте на 24 часа. Сырой токен не хранится на сервере (только хэш). В приглашении, которое пользователь передаёт вручную, может содержаться ключ: делитесь только с выбранным получателем по доверенному каналу, не публикуйте его и не вставляйте в публичные онлайн-генераторы QR. Настройки шифрования на устройстве описаны отдельно в документации клиента.

На сервере проверяются участники семьи и состояние задачи. Пример: исполнитель не может принять собственную работу, организатор не может сдать поручение за исполнителя. Конфликты версий получают HTTP 409, не перезаписывают прежние данные; одинаковый повтор запроса не создаёт дубликат. Удалённая задача остаётся в журнале как удалённая и не оживает от запоздавшего обновления.

Не используйте preview как готовую защиту от злонамеренного администратора сервера. Журнал и маршрутизация — не контроль доставки: сервер видит метаданные и может скрыть или задержать изменения. Криптографический отзыв ключей, публичные облачные тарифы, проверенное восстановление и перенос между серверами — отдельный этап. Перед реальным запуском нужны резервное копирование **обеих** баз и отдельная проверка восстановления, в том числе пользовательских ключей: бэкап сервера не расшифрует задачи без них. Не запускайте резервное копирование, которое включает открытый `.env`.

## API v1

| Метод | Путь | Поведение |
|---|---|---|
| GET | `/healthz` | Доступность БД и схемы; потребность в логине не проверяется. |
| POST | `/auth/v1/otp`, `/auth/v1/verify` | Отправка OTP и получение сессии по коду. |
| POST | `/auth/v1/token?grant_type=refresh_token`, `/auth/v1/logout?scope=local` | Обновление токена, выход с текущего устройства. |
| GET | `/v1/me`, `/v1/billing` | Подтверждённая учётная запись, заглушка оплаты. Семейные `/v1/` требуют токен; публичный геокаталог (см. ниже) — без токена. |
| GET/POST | `/v1/families` | Список доступных семей / создание по UUID клиента. |
| GET | `/v1/families/{id}/members` | Участники, роли и имена; подтверждённые адреса аккаунтов только создателю семьи (0.2.4). |
| POST | `/v1/families/{id}/invites` | Администратор выдаёт токен на 5 минут с `{"mode":"qr"}`; прежний запрос `{"email":"..."}` поддерживается для старых APK. |
| POST | `/v1/join` | Участник принимает токен. Идемпотентный повтор для той же учётной записи. |
| GET | `/v1/families/{id}/changes?after=0&limit=25` | Изменения после курсора; для следующей страницы передать возвращённый `cursor`. |
| POST | `/v1/families/{id}/changes` | Операция с уникальным `op_id`, версией `base_version`, зашифрованным `ciphertext` (base64url без `=`). |
| GET | `/v1/families/{id}/records?cursor=0&limit=25` | Отдельный журнал зашифрованных карт, покупок и событий. |
| POST | `/v1/families/{id}/records` | Версионная запись: `op_id, record_id, kind, deleted, ciphertext, base_version`. Ответ включает `actor_id`, `version` и `sequence`. |

Для новых записей сервер видит тип, владельца сессии, версию, удаление и размеры шифротекста, а не поля карты, товара или события. Роли и принадлежность к семье проверяются на каждом запросе.

Структура каждой операции: `op_id, task_id, owner_id, assignee_id, status, deleted, ciphertext, base_version`. `assignee_id` равен `null`, если исполнитель отдельно не назначен. `base_version=0` создаёт запись. Ответ заменяет `base_version` на итоговую `version` и добавляет порядковый `seq`. `GET` возвращает `{changes,cursor,has_more}`. Курсор задаётся отдельно для каждой семьи и конкретного сервера. Ошибки: 401 нет сессии/не подтверждена почта, 403 роль не допускает действие, 404 семья/приглашение недоступны, 409 конфликт версии или действия.

## Проверки

```sh
python -m venv .venv
. .venv/bin/activate
pip install -r requirements-dev.txt
NEST_TEST_DATABASE_URL='postgresql://test:test@127.0.0.1:5432/luna_nest_test' python -m pytest -q
```

Первая группа использует реальный PostgreSQL и синтетический Auth. Используйте отдельную пустую базу с именем, оканчивающимся на `_test`: тесты очищают в ней таблицы Luna Nest. Чтобы запустить сценарий с настоящими двумя сессиями GoTrue, положите официальный [бинарник Auth v2.199.0 с миграциями](https://github.com/supabase/auth/releases/tag/v2.199.0) вне репозитория и дополнительно задайте `NEST_TEST_GOTRUE_BINARY=/путь/к/auth`. Тест принимает письма на локальном SMTP и не отправляет их в сеть.

Официальные справочники: [Auth OTP](https://supabase.com/docs/guides/auth/auth-email-passwordless), [развёртывание Auth](https://supabase.com/docs/guides/self-hosting/auth/config), [шаблоны писем на своём сервере](https://supabase.com/docs/guides/self-hosting/custom-email-templates).

### Синхронизация домашних запасов

- Обычный `GET /v1/families/{id}/records` по-прежнему возвращает только карты, покупки и события. Старые приложения могут продолжать синхронизацию после обновления сервера.
- `GET /v1/families/{id}/records?record_group=pantry&cursor=0&limit=25` возвращает только `pantry_item` и `pantry_movement` и добавляет поле `"record_group":"pantry"`. Клиент хранит отдельный курсор запасов, начиная с нуля, и проверяет это поле до обработки ответа или отправки изменений: старый сервер может проигнорировать незнакомый параметр запроса.
- Отправка через прежний `POST /v1/families/{id}/records`. Для движения новый идентификатор записи, `base_version=0`, `deleted=false`; при повторной отправке тот же идентификатор операции и то же содержимое. После принятия движение нельзя изменить или удалить. Исправление — новое движение.
- Название, единица, ссылка на позицию и изменение количества находятся только в шифротексте. Сервер не проверяет связь с позицией по этой причине; приложение сопоставляет движения с позицией в пределах той же семьи. Семейный курсор и права доступа не меняются.

## Управление семьёй (0.2.3)

- Обновление с 0.2.0: после резервной копии обеих баз замените `api.py` и `records.sql`. Пересоберите только сервис `api` с привычными Compose project name, env и override-файлами. Данные и конфигурация Auth/SMTP/прокси не меняются; API добавляет к существующей таблице семьи поле лимита без удаления записей.
- Новая и существующая семья получает лимит 5 мест, включая создателя. На своём сервере создатель меняет его в приложении. Уменьшить лимит ниже текущего количества участников нельзя. Если до обновления участников было больше пяти, они не исключаются; новых можно добавить после увеличения лимита или освобождения места.
- Режим развёртывания задаёт оператор сервера: `NEST_DEPLOYMENT_MODE=self_hosted` (по умолчанию) разрешает изменение лимита создателем; `NEST_DEPLOYMENT_MODE=hosted` жёстко ограничивает каждую семью пятью местами, даже если в БД было сохранено другое значение. Приложение не может менять режим. Для будущего Luna Cloud необходимо закрепить `hosted` в конфигурации сервера, а не только скрывать кнопку в APK. Биллинг всё ещё не включён.
- Неиспользованные приглашения не резервируют места; сервер проверяет вместимость атомарно при вступлении. При заполненной семье ответ — 409 `family_full`.
- `GET /v1/families/{id}/members` по-прежнему возвращает `members`, а также `capacity: {used,limit,remaining,can_manage,can_change_limit}`. Старые APK могут игнорировать новые поля.
- `PUT /v1/families/{id}/member-limit`, тело `{"limit": 10}`: только создатель на self-hosted сервере. Ответ — обновлённый список и вместимость. В hosted режиме 403 `family_limit_fixed`, ниже текущего числа участников 409 `family_limit_below_occupancy`.
- `DELETE /v1/families/{id}/members/{memberId}`: только создатель (единственный admin в текущем API). Он не может исключить себя или другого admin, если такой был добавлен вручную. Успех возвращает актуальный список и вместимость. Повтор безопасен, если участник уже отсутствует. Удаление освобождает место, блокирует чтение/запись/повтор старого принятого приглашения для исключённого аккаунта и отменяет оставшиеся неиспользованные приглашения. Данные семьи и аккаунт не удаляются; вступление снова возможно только по новому приглашению.
- Важно: это отзыв серверного доступа, а не криптографическое стирание. Старые копии и общий ключ могут оставаться у исключённого участника; ротация ключей и защищённая передача новых ключей ещё не реализованы. Не заявляйте, что удаление обеспечивает защиту от злонамеренного сервера или от уже сохранённых копий. Задачи с прежним владельцем остаются в истории; перед исключением передайте нужные дела другим участникам вручную.


## Имена и аккаунты (0.2.4)

Обновление с 0.2.3 требует заменить `api.py` и `records.sql` и пересобрать
только API с текущими Compose-параметрами и резервной копией обеих баз.
Новая таблица `nest_account_profile` и nullable поле `name_override`
добавляются без удаления существующих данных.

- `GET /v1/me` возвращает дополнительное `display_name` и `can_edit_name`;
  `PUT /v1/me/profile`, тело `{"display_name":"Имя"}`, позволяет менять только
  своё имя. Проверенный email приходит исключительно из GoTrue, не из тела запроса.
- Создатель семьи может задать своё отображаемое имя участника через
  `PUT /v1/families/{id}/members/{memberId}/name`. Переименование меняет
  только псевдоним внутри выбранной семьи, а не UUID, email, пароль или роли.
  Обычные участники и посторонние не могут использовать этот маршрут.
- В `GET /v1/families/{id}/members` поле `account_email` возвращается только
  создателю и только для действующих участников; обычные участники адреса
  других не получают. Для старого участника без профиля оно null до первого
  подтверждённого запроса после обновления. Ни письма из приглашений, ни
  поданные клиентом адреса не используются для заполнения профиля.
- Приложение предлагает указать имя при первом входе и позволяет изменить
  его в своём аккаунте. Если создатель задал псевдоним, он имеет приоритет
  внутри этой семьи. Старые APK продолжают синхронизироваться.

## Публичный каталог магазинов (0.2.7)

API 0.2.7 может обслуживать поиск ближайших торговых точек по региональным
базам Geofabrik и Overture Maps, а также скачивание базы города в приложение.
Регистрация для поиска/скачивания не требуется; обычный локальный режим
приложения продолжает работать. База не содержит номеров карт, QR, email,
семейных записей или данных о перемещениях. Приложение отправляет только
приблизительный центр ячейки (широта/долгота округлены до 0,01°) в теле
POST-запроса, без авторизации; точное сопоставление карты с ближайшей точкой
делает устройство. Сервер не сохраняет запросы или геопозиции. Не включайте
логирование тел POST-запросов на внешнем прокси или сбор истории геопоиска.
Администратор доверенного сервера всё равно может видеть запросы.

### Загрузка городов на сервер

1. Получите региональные исходные файлы `*.jsonl.gz` из открытых данных.
   Инструкции, лицензионные условия и генератор находятся в
   [tools/nearby](../tools/nearby/README.md). Храните отдельно данные Geofabrik
   (ODbL), Overture CDLA и Overture CC0, вместе с исходными атрибуциями.
2. Скопируйте нужные файлы, в том числе из подпапок отдельных городов,
   в отдельный каталог, например `/srv/luna-nest-geo/source`. Для новой
   установки с пустым `nearby-data/` каталог необязателен; без баз API
   возвращает пустой список и поиск продолжает работать на телефоне через
   имеющиеся источники.
3. Из каталога `server/` создайте новый набор файлов. Скрипт использует
   только стандартную библиотеку Python 3, не обращается к PostgreSQL,
   не требует токенов и не меняет ничего в существующих каталогах:

   ```sh
   python3 nearby_prepare.py --input /srv/luna-nest-geo/source --output nearby-data.next
   ```

   Для каждого исходного файла создаётся отдельный индекс SQLite; архив
   оригинальных данных и каталог содержат SHA-256, лицензию, атрибуцию,
   дату, регион и название города. Дубли одного источника/региона/лицензии,
   некорректные данные и слишком большие файлы отклоняются. Не объединяйте
   производные базы разных лицензий. Ограничения на файл — 250 тыс. точек,
   32 МиБ сжатых и 128 МиБ распакованных данных; до 128 файлов на сервере.
4. После защиты предыдущей версии переместите новый набор на его место
   (сохраняйте единственную резервную копию с уникальным именем):

   ```sh
   mv nearby-data "nearby-data.backup.$(date -u +%Y%m%dT%H%M%SZ)"
   mv nearby-data.next nearby-data
   ```

   Новый сервер с отсутствующим каталогом: достаточно второго `mv`.
   Рабочий образ не меняется до следующей сборки. Обновляя существующий
   сервер, используйте 0.2.7 файлы `api.py`, `nearby.py`,
   `nearby_data.py`, `nearby_prepare.py`, `Dockerfile`, `records.sql`
   с привычными аргументами проекта, env и override-файлами. Для обновления
   данных и API после резервного копирования обеих баз:

   ```sh
   docker compose up -d --build --no-deps api
   curl --fail https://ВАШ-ДОМЕН/healthz
   curl --fail https://ВАШ-ДОМЕН/v1/nearby/catalog
   ```

   Обновление не требует менять Compose, Auth, SMTP, маршруты прокси или
   PostgreSQL. `nearby-data/` копируется в новый read-only образ API;
   исходные архивы вне него не копируются. Если используются другой путь
   или защищённая read-only привязка файлов, задайте
   `NEST_NEARBY_DATA_DIR` внутри контейнера; перезапустите API при обновлении.
   Не изменяйте файлы работающего каталога по одному. Возврат старого набора
   и пересборка возвращают предыдущий геокаталог. Если повреждённый каталог
   не проходит проверку, API отвечает 503 только на геомаршрутах; семейная
   синхронизация не отключается.
5. Дополнительная проверка онлайн-поиска на открытых координатах центра
   Новосибирска при наличии базы этого города:

   ```sh
   curl --fail -H 'Content-Type: application/json' \
     -d '{"lat":55.03,"lon":82.92,"radius_m":3500}' \
     https://ВАШ-ДОМЕН/v1/nearby/search
   ```

API не скачивает внешние базы автоматически. Состав и дата магазинов
ограничены выбранными наборами публичных данных. При отсутствии сети
скачанные на устройство базы работают без сервера; в остальных городах
приложение может использовать существующие онлайн-провайдеры.

### Протокол каталога, без токена

| Метод | Путь | Результат |
|---|---|---|
| GET | `/v1/nearby/catalog` | `{"schema":1,"packs":[...]}`. Поля каждой записи: `id,city,region,source,license,attribution,bounds,generated_at,source_release,source_url,sha256,size_bytes,count`. |
| GET | `/v1/nearby/packs/{id}` | Исходный gzip с заголовком лицензии (проверить размер и SHA-256 до установки). |
| POST | `/v1/nearby/search` | Тело `{"lat":55.03,"lon":82.92,"radius_m":3500}`; ответ `{"schema":1,"covered":true,"places":[{"lat":55.031,"lon":82.921,"names":["Пример"]}],"attributions":[...],"truncated":false}`. |

`covered` показывает, покрывает ли прямоугольник хотя бы одной базы центр
поисковой ячейки; это не подтверждает полноту базы и не исключает поиск в
соседних прямоугольниках. Радиус ограничен 5000 м; сервер отдаёт не более
5000 ближайших различных записей и ограничивает размер ответа и число
одновременных поисков. `truncated` означает, что возможны дополнительные
результаты. Индекс для каждого источника раздельный, ответ содержит
атрибуции участвующих источников. Идентификатор записи — SHA-256 от
`source + NUL + region + NUL + license`, идентичный локальному ID пакета;
`sha256` — SHA-256 **содержимого файла**, меняется при обновлении.
Приватные поля в теле поиска не принимаются.

Рекомендуется настроить лимиты запросов/скачиваний на внешнем HTTPS-прокси
перед публичным запуском, чтобы открытый ресурс нельзя было использовать
для истощения полосы и ресурсов семейного сервера. Для тестовой установки
поиск ограничен в самом API четырьмя одновременными запросами.

Автотесты геокаталога (не требуют реальной БД/GoTrue):

```sh
python -m pytest -q tests/test_nearby.py
```

## Опциональная защищённая веб-админка обновлений

Документация: [Server Admin v1](admin/README.md). Отдельная учётная запись,
TOTP, подписанные пакеты и изолированный установщик API. Не подключается
к обычной семейной авторизации. Включается вручную на хосте.


## Reviewed merchant logo catalogue (0.2.8)

Public, account-independent endpoints:

| Request | Response |
|---|---|
| `GET /v1/logos/catalog` | `{"schema":1,"logos":[...]}` |
| `GET /v1/logos/bundle` | Same metadata plus a `data_base64` PNG for each entry (all logos in one bounded request) |
| `GET /v1/logos/images/{id}` | Raw `image/png`; unknown IDs return 404 |

Each entry has a stable ASCII `id`, `brand`, reviewed exact `aliases`,
`sha256`, `size_bytes`, `mime`, `kind`, `license`, `attribution`
and `source_url`. The client downloads the public bundle without a family
session and matches card names locally; the server does not receive card
names, identifiers, codes, photos or private account data. The per-image
endpoint is available for interoperability, but a full-bundle download does
not reveal which merchants a client matched. Nothing is fetched dynamically by the API. Since 0.2.9, a separate explicit
artwork proposal can be submitted only while authenticated to a server with
moderation enabled; normal automatic matching is still entirely on-device.

The initial corpus contains reviewed Wikimedia Commons merchant marks
(`kind: merchant_mark`) and, where no appropriately licensed mark was
available, an original non-official generic icon (`kind: generic`). Generic
icons are clearly labeled, not imitations or official branding. The source
and license of each asset are included in every catalogue response. The
merchant marks identify merchants only; their inclusion does not imply
affiliation, endorsement, or a trademark-license grant. The images retain
their individual copyright licenses separately from the GPL application.

### Curate and prepare the catalogue offline

The source corpus is a directory with `manifest.json` and an `images/`
subdirectory. The manifest contains schema 1 and entries with exactly the
same metadata as the served catalogue, plus a safe PNG basename
(`filename`). Older manifest entries without `kind` are treated as merchant
marks. Record the exact reviewed Commons file page, named reusable license,
attribution and modifications for each mark. The generator does not look up
permissions or acquire new assets. Only explicitly reviewed Commons file
pages are accepted for merchant marks; original generic icons require
CC0-1.0, Luna Nest's repository as source and explicit non-official
attribution. A signed server-specific catalogue may also carry an image
supplied by its operator (`kind: operator_provided`). Such an entry must
have `license: User-provided (not verified)`, an empty `source_url`, and
the attribution `Image provided by server owner; copyright license not verified; trademark identification only`.
This status does not establish a right to redistribute a logo. Keep
unverified assets out of the public distribution; only deploy them where
the operator is authorized to serve them. The 0.2.9 public moderation path
accepts only reviewed reusable merchant marks (or original generic icons
entered by the administrator), not unverified operator assets.

Prepare PNGs offline: normalize to 8-bit RGB/RGBA, non-interlaced, at most
256x256 pixels, no metadata/ancillary chunks and at most 48 KiB. Then, from
the server directory with the project's pinned Python dependencies installed:

```bash
python3 brand_logo_prepare.py --input /path/to/reviewed-logo-assets
python3 -m pytest -q tests/test_brand_logo_catalog.py
```

This deterministically builds `brand_logo_catalog_data.py`; image lengths,
SHA-256, CRCs, dimensions and bounded decompression are validated in the
generator and at API startup. Invalid/unknown/oversized data preserves the
previous generated file when packaging and serves an empty safe catalogue
if installed accidentally. The optional module is entirely immutable
runtime defaults. Since 0.2.9, additive PostgreSQL catalogue overrides
are applied over these defaults; the signed root updater code is unchanged.
The existing signed API updater accepts this module as an `app/*.py`
file; retain the existing geographic dataset when updating. The logotypes
and their source files are separately attributable assets, not user data.

After deployment verify health, the logo catalogue and full bundle without
credentials:

```bash
curl -fsS https://nest.example.org/healthz
curl -fsS https://nest.example.org/v1/logos/catalog
curl -fsS https://nest.example.org/v1/logos/bundle -o /tmp/luna-logos.json
```

The catalogue remains independent of family membership and nearby places.
The 0.2.9 durable overrides live in PostgreSQL; if that connection is
unavailable the API returns 503 so clients can retain their prior cache.

Public catalogue asset inputs: `logo-assets/` (12 reviewed icons). See
[asset notices and regeneration](logo-assets/README.md). A self-host operator's
own supplied icon can be included in their signed update as
`operator_provided`, with explicit unverified copyright attribution and no
fabricated source URL. Such an image is served by that operator's public
catalogue and is not included in the public repository assets. Only the
generated immutable module is included in the signed API package. This type
does not provide an upload endpoint or remove signature checks.


### 0.2.9: durable catalog editing and moderated proposals

The signed release adds three **separate public-artwork-only** PostgreSQL
tables (`nest_logo_override`, `nest_logo_pending`, `nest_logo_proposal_rate`)
without touching the encrypted family records. Baked defaults remain in the
signed source; catalog changes are validated, transactional overrides/tombstones,
so API restarts and later signed updates do not erase them. Normal root updater
backups already cover the DB. The existing 100-logo, 1 MB total-image, 48 KiB
per-image, and 256px dimension limits still apply. The updater still cannot be
used to run arbitrary host code. See [optional setup](admin/README.md#029-logo-catalog-administration).

| Request | Response |
|---|---|
| `GET /v1/logos/suggestions/capabilities` | `enabled`, `max_image_bytes`, `max_image_dimension`, `licenses` |
| `POST /v1/logos/suggestions` | Verified normal account only; `202 {"status":"pending","suggestion_id":"…"}` |

The explicit proposal body is JSON with `brand`, `aliases` (1–16), `license`,
`attribution`, a precise HTTPS Commons `source_url`, `image_base64` (a
metadata-free, noninterlaced RGB/RGBA PNG), and optional stable ASCII `id`.
No card payload, account profile, family ID, card number, barcode, QR or
personal photo is accepted as an API field. The app must never derive a
proposal from a card without an explicit user action. The contributor should
submit public store branding only; the operator manually checks image contents
and provenance before publication. Accepting a proposal is **not** automatic
publication. Source/license assertions require operator review; a trademark
notice or reusable copyright tag is not permission for unrelated use.

The queue is capped at 100 pending entries, five accepted submissions per
verified account and 50 global submissions per rolling day, with atomic
rate checks. Pending proposals expire after 30 days; old rate rows and
expired queue entries are pruned on the next proposal/moderator access.
No submitter account ID, email or family relation is displayed or published.
A token-keyed pseudonymous identifier is used only for the throttling window.
The moderator secret is separate from the Auth and update-signing credentials;
ordinary family administrators cannot modify the catalog.

Approval/replacement checks revision, alias uniqueness, asset limits and
license structure again inside the same transaction. Conflicting updates
leave the pending proposal untouched; rejection deletes it. A future signed
release must avoid alias conflicts with operator overrides; if the merged
catalog becomes invalid, clients get a 503 rather than silently losing logos.
New admin UI installation is optional; if disabled, the catalog remains
readable and previous overrides remain active, but suggestions are disabled.

### Public POI corrections (0.2.13 server)

The optional existing server administrator (not a family account) can browse the
coordinate catalogue at `/admin/nearby`, select a city, search by store/network
name, and see the names that match cards in the Android client. In app Settings →
Nearby cards → Store/network names, any matching name can be entered independently
of a card's visible title. Exact normalized matching is used (not arbitrary
substring matching on-device); the nearest store still has to be within the
application's configured radius.

Admin mutations require an authenticated session, CSRF protection and fresh
password + TOTP. They store a bounded, revision-checked correction in
`nest_nearby_override` (PostgreSQL); the licensed source packs and their immutable
indexes/downloads remain unchanged. Source pack identity is source/region/license,
and individual points use a content fingerprint independent of source row order.
A new upstream coordinate/name record is a new identity: existing corrections are
retained and may coexist; review stale/duplicate entries in the admin finder.
Identical branches from different source packs are separate records and can require
separate corrections. Deleted source rows can be restored; deleting an operator's
new point removes that point. Source attribution remains attached to corrected
points, with an additional server-operator notice. Only public shop names and
locations may be entered, not personal addresses, account details or card data.

**Online only:** this changes results from `POST /v1/nearby/search`. The original
`/v1/nearby/catalog` and downloadable offline pack files are unchanged. A downloaded
offline pack can take priority in Luna Nest today, even when network is available.
No new APK is required to receive online corrections; a device using an offline
pack must choose online search/remove that pack to see server corrections.
