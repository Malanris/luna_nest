# Luna Nest Server Admin — v1.2 (test build)

An independent, browser-based API updater for the existing Roro self-host
deployment. It deliberately does not install arbitrary archives or run uploaded
shell scripts on the host. A normal family account grants no administration
access. The administrator signs in with a separate passphrase (minimum 14
characters) and a 6-digit time-based authenticator code. Changing the password
or losing the authenticator requires resetting the local admin on the VM.

## One-time bootstrap for the existing VM

Use the separately supplied **Luna-Nest-Admin-Bootstrap-v1.2.zip**, which contains
the matching **public** release-signing key and all trusted installation files.
No private key or credentials are included. The command needs sudo once; it
checks on-disk and running API fingerprints for 0.2.3/0.2.4/0.2.7 before
installing any services. It will refuse unknown or mixed source versions.

On the PC, download the bootstrap archive. If using the existing direct LAN route:

```powershell
scp "$env:USERPROFILE\Downloads\Luna-Nest-Admin-Bootstrap-v1.2.zip" roro@192.168.0.12:/home/roro/
ssh roro@192.168.0.12
```

On the Luna Nest VM:

```bash
python3 -m zipfile -e ~/Luna-Nest-Admin-Bootstrap-v1.2.zip ~/luna-admin-bootstrap
cd ~/luna-admin-bootstrap/luna-nest-admin-v1
sha256sum -c SHA256SUMS
sudo bash install.sh
```

Enter your new admin password twice locally (not in chat). The installer
prints a TOTP secret once; add it as a time-based 6-digit, 30-second SHA1
account to your authenticator. Keep the authenticator and backup separate.
It installs a dedicated unprivileged user and web service on 192.168.0.12:18083,
a root-owned fixed-function worker timer, and a private TLS certificate.
The existing API, Compose, Auth, SMTP and DB containers are not restarted.

If Python venv is unavailable, install Ubuntu's python3-venv package then
retry. If installation was interrupted after creating directories but before
starting services, leave all existing data and credentials in place and inspect
systemd status/files; the bootstrap refuses to overwrite a partial installation.

### One-time reverse proxy on the separate Nginx VM

The public site already terminates HTTPS; the admin upstream also uses TLS
and the proxy pins its private certificate to prevent LAN snooping.
As a regular user on Nginx, fetch **only the public certificate** (not key):

```bash
scp roro@192.168.0.12:/var/lib/luna-nest-update/internal-tls.crt /tmp/luna-nest-admin-internal.crt
openssl x509 -in /tmp/luna-nest-admin-internal.crt -noout -fingerprint -sha256
sudo install -m 0644 /tmp/luna-nest-admin-internal.crt /etc/nginx/ssl/luna-nest-admin-internal.crt
```

Compare the displayed fingerprint with the one printed by the bootstrap.
Add the contents of `nginx-nest-admin.conf.example` **inside the existing HTTPS
server block** for nest.malanris.ru, not replacing the existing location.
Validate with `sudo nginx -t`, and only on success `sudo systemctl reload nginx`.
The admin service binds the VM's private address, checks that the actual TCP
peer is the configured proxy IP (not a forwarded header), and checks exact
Host, HTTPS and Origin. Prefer restricting port 18083 on the existing LAN
firewall to only the proxy IP, without modifying other network rules.
The private TLS certificate is valid 5 years; rotate and re-pin before expiry.
For a same-host reverse proxy, use the bootstrap's NEST_ADMIN_LISTEN_IP and
NEST_ADMIN_PROXY_IP both set to 127.0.0.1 and adjust the example proxy target.
The shipped VM bootstrap expects the current Compose files; for a different
self-hosted layout install with equivalent root-owned config and trusted proxy.

Open **https://nest.malanris.ru/admin/**. Sign in; upload the separately
supplied **Luna-Nest-Server-0.2.7-signed.zip** if the installed API is 0.2.3
or 0.2.4. If 0.2.7 is already installed, the updater rejects it as a replay.
The UI shows the verified target version and checksum. Confirm installation
with password and a fresh authenticator code (a code already used to log in
cannot be reused; wait until the next code). The job runs independently of the
page. Reload the page to see status. Old unsigned update ZIPs are rejected.
Do not upload the bootstrap ZIP as an update.

### Auth, privileges and safety

- Single separate admin identity, no registration or SMTP dependency. Scrypt
  password verifier with random salt, RFC 6238 TOTP with persistent replay
  guard, temporary login-CSRF cookie and CSRF tokens, exact Origin validation,
  secure HttpOnly SameSite=Strict session cookies. Login attempts rate-limited
  by proxy-attested client IP plus a global cap. Sessions expire after 5 minutes
  idle or 15 minutes total. A new login invalidates old sessions. Installation
  requires fresh password + unused TOTP in addition to the session.
- The web process has no sudo, no Docker socket or docker group; it only writes
  an unprivileged spool. A separately installed root systemd worker snapshots
  regular spool files without following links and verifies the Ed25519
  signature and all hashes again. No HTTP-supplied shell command or path, no
  unsigned entries, ZIP symlinks, duplicate names, traversal, encrypted
  payloads or unknown formats. Strict archive/expanded/file counts; the
  manifest must target this product, increment both version/sequence and
  match the exact prior API+SQL SHA-256 fingerprint.
- The worker builds in an isolated context of verified API source files,
  not the live directory or environment files. A fixed Dockerfile is part of
  trusted installed worker; it does not execute uploaded scripts as root.
  Public POI indexes are produced by the separately installed trusted converter.
  The candidate container uses the existing restricted Compose API settings.
  Updates support additive database migrations only. Signer must verify this;
  a signature alone does not establish migration safety.
- Backs up both databases using pg_dump, verifies the dumps are readable using
  pg_restore --list, saves old image and source/catalogue to root-private jobs.
  Checks free disk space, current service identities and source fingerprints;
  tests candidate health, catalog downloads and auth separation; only then
  switches the API container and verifies service identities and HTTPS.
  Does not restore DB dumps over live writes, and does not automatically
  remove backups or images. Review backup storage periodically on the VM.
  A partial failure after exposure stops and preserves evidence; recover
  deliberately using root-private logs/backups, not unsigned arbitrary scripts.
- Public status is available only within the authenticated web UI. The
  protected logs and backups are under /var/lib/luna-nest-update/jobs (root
  only); no database rows, password, TOTP secret or raw log are served by web.
- Do not share the private signing key. Keep it offline/protected, independent
  of APK signing, never on the running VM. Replacing the trust key requires
  a deliberate root-only local administrative change. Routine signed packages
  do not update admin worker, proxy, SMTP, Compose definition, PostgreSQL
  version, or OS; those are separate maintenance operations.

## Producing future signed updates

From a trusted checkout on the signing computer:

```bash
python3 server/admin/sign_bundle.py --source server --pack-mode retain \
  --version 0.2.8 --sequence 28 \
  --from PREVIOUS_API_SHA256 PREVIOUS_RECORDS_SHA256 \
  --key /secure/server-release-key.pem --public-key /secure/release.pub \
  --output Luna-Nest-Server-0.2.8-signed.zip
```

For updated offline databases use `--pack-mode replace --packs /path/to/packs`.
The original GZIP files remain separate and retain their license/attribution.
The package format is documented in bundle.py. It supports a complete API
payload with top-level Python modules, SQL migration, OTP template, pinned
requirements, and optional regional data only. The admin worker and platform
are not replaced through it. An alternative self-hosting operator can generate
a separate Ed25519 key pair and use their public key for bootstrap. Never
sign an unreviewed archive simply because it is called an update.

To reset credentials on the VM (invalidates previous authenticator and session):

```bash
sudo python3 /opt/luna-nest-admin/adminctl.py reset
sudo systemctl restart luna-nest-admin.service
```

Observability: `sudo systemctl status luna-nest-admin luna-nest-update.timer`
and `sudo journalctl -u luna-nest-update.service -n 40`; detailed job logs are
root-private. Do not copy secrets or raw database backups into chat.

## Tests

```bash
cd server/admin
python3 -m unittest discover -s tests -v
```

The mock/local tests exercise authentication, TOTP replay, session timeout,
proxy/CSRF gates, upload/check/confirm/queue, corrupt archive signatures,
downgrade, traversal, symlinks, and isolated build context. Full Docker deployment,
Nginx upstream and actual server installation must still be verified on the VM.
CLI option reference: https://docs.docker.com/reference/cli/docker/compose/run/
and https://docs.docker.com/reference/cli/docker/compose/up/.


## 0.2.9 logo catalog administration

An optional **data-only** editor for the public store-logo catalog. It runs in
the same unprivileged browser admin and authenticates users with the existing
separate administrator password/TOTP, CSRF, secure session and trusted reverse
proxy. Every add/replace/delete/approve/reject requires the password and a fresh
unused TOTP. It does not update the API, execute uploaded code, change family
records or grant an update-signing key to the web process.

### Existing VM upgrade (one manual host operation)

1. Install the normal signed **Luna-Nest-Server-0.2.13-signed.zip** through the
   existing `/admin/` updater (from a supported 0.2.9 installation), selecting the owner-specific package if you
   already maintain your own default logo. Preserve the existing geo packs.
   Verify the installed version is 0.2.13 and API health is OK.
2. Download/extract the **separate trusted logo-admin upgrade archive** and
   verify its SHA-256 checksums against the release. It contains only the
   `web.py`, `logos_ui.py`, `nearby_ui.py`, `enable_logo_admin.sh` and `enable_logo_admin.py`
   trusted host-maintenance files. **Do not upload this archive to the signed
   updater.** From its extracted directory on the VM run:

   ```bash
   sha256sum -c SHA256SUMS
   sudo bash enable_logo_admin.sh
   ```

   The script refuses an unknown/mixed or not-yet-updated release. It takes the
   same host update lock, checks existing on-disk/container API hashes, creates
   a protected root-only configuration backup, generates a separate 256-bit
   moderator secret, and adds a fixed root-owned `compose.logos.yml` override to
   the existing worker configuration. Installer revision 2 adds a separate,
   capability-limited Caddy gateway using the existing local Caddy image. It
   connects to the existing ingress network and a dedicated bridge, exposes only
   **127.0.0.1:18084**, and proxies `/healthz`, `/_internal/logos-admin/*` and
   only GET/HEAD on the public `/v1/logos/images/*` to the API. For an
   already installed revision 2 gateway, use [the preview repair](LOGO-PREVIEW-REPAIR.md)
   instead of rerunning the installer. The API keeps its original internal networks and has no host ports;
   publishing a port directly from an internal-only container is unreliable.
   The moderator token is mounted read-only into the API only. The web service
   reads a group-protected copy; it does not get the signing key, Docker socket,
   new privileged worker or access to other API routes through the gateway.
   The secret is not printed, supplied in a command-line argument, or stored in
   the public repo. It checks the local API and verifies the DB, Auth and proxy
   container identities did not change. Only the API container and admin UI
   restart; the isolated local gateway is added. Existing browser password, TOTP, reverse proxy, TLS, geographic
   indexes, database and SMTP settings remain intact. If an enable step fails,
   it attempts to restore only prior configuration and API settings (never
   restores the database over live data); consult the root-only backup if needed.
   Revision 2 reports the failed step and a sanitized error category, without
   exposing credentials. If revision 1 rolled back cleanly, use the revision 2
   archive directly; no new APK or signed API package is needed.
3. Sign in again at the existing `https://…/admin/` and open **Управление
   каталогом логотипов**. There is no new Nginx public location or public port.
   The existing Caddy allowlist excludes `/_internal/logos-admin/`; retain that
   exclusion even if your own reverse proxy differs. The moderator API also
   requires the separate bearer secret; ordinary Auth/family admin tokens do
   not work.

For a clean server with no trusted updater, install its supported admin
bootstrap first following the existing installation instructions, apply the
signed 0.2.9 API, apply signed 0.2.13, then use the optional host step. The script is intentionally
not an arbitrary Compose-editor; different self-host layouts require manual
review rather than guessing service paths or credentials. The normal signed API
can be used without the optional host-editor step.

### Editing and moderating artwork

- View current active logos and proposed images. Choose **Добавить логотип** or
  edit one item. Keep the stable ASCII ID when replacing a mark; supply the
  merchant name, comma-separated exact aliases, source page, license and credit.
  For a new asset use a metadata-free, non-interlaced RGB/RGBA PNG no larger
  than 256×256 and 48 KiB, matching the catalog's existing validator. If no new
  file is selected on edit, its current validated original is retained.
- For a source with a reusable license, verify its exact Wikimedia Commons File
  page; for original generic icons use CC0 and the Luna Nest repository with
  attribution explicitly labeling them as not official logos. **Do not approve
  an image with a real card number, barcode, QR, person's face or personal
  data**, even if technically valid. Trademark and copyright permissions are
  separate. The UI requires a review checkbox; server-side validation checks
  data shape and image structure but cannot infer whether a picture contains
  private content or whether a license is genuinely applicable.
- Pending community proposals are private to the admin, awaiting review.
  Approve a new mark, replace an existing ID explicitly if appropriate, or
  reject/delete the proposal; review criteria are the same as manual uploads.
  Revision conflicts, duplicate aliases or limits stop publication atomically.
- Published images appear after app catalog refresh (or the next normal cache
  refresh). Deleting a public logo does not delete card records or personal
  image overrides. Settings → Список карт → Обновить каталог логотипов allows
  manual refresh. Existing owner-provided defaults are not replaced by enabling
  the editor. Editing those into a verified merchant mark requires legitimate
  reviewed artwork and provenance.

### Verification

Run `python3 -m unittest discover -s server/admin/tests -v` and `cd server &&
python3 -m pytest -q tests/test_logo_registry.py tests/test_brand_logo_catalog.py`.
Set `NEST_TEST_DATABASE_URL` only to a disposable database name ending in
`_test` for real PostgreSQL checks; never provide production credentials.
The host enable script requires a real Docker/systemd deployment for its final
smoke check; it was not run against production by the test suite.

### Геокаталог магазинов (сервер 0.2.13)

После подписанного обновления API и установки соответствующего хостового
UI в административном меню появится «Управление геокаталогом магазинов».
Выбери город, введи название сети, увидишь точки, координаты, источники и
подходящие для карт названия (включая известные Android-алиасы). Есть добавление,
редактирование, удаление и восстановление исходной точки. Правки записываются
только после повторного подтверждения паролем и новым одноразовым кодом. Любой
записанный адрес/название публичны; не указывай личные данные. Исходные
лицензированные архивы и их контрольные суммы не меняются. Если источник
позднее обновил саму точку, прежняя ручная правка сохраняется отдельно;
проверяй возможные дубли между источниками. Офлайн-архив на телефоне и его
приоритет остаются прежними: для получения исправлений используй онлайн-поиск
через сервер без загруженной офлайн-базы.

Для уже работающего модуля администрирования логотипов: сначала установи через
обычный веб-интерфейс **подписанный обновлённый API**, затем распакуй отдельный
доверенный архив хостового UI, проверь его контрольные суммы и выполни:

```sh
sudo python3 install_nearby_admin.py "$PWD"
```

Скрипт проверяет текущую версию UI, секрет и доступность новой локальной API,
при необходимости создаёт закрытую резервную копию и перезапускает только
сервис `luna-nest-admin.service`. Docker, PostgreSQL, Auth, TLS и учётные данные
в этом шаге не изменяются. Используется прежний изолированный шлюз
`127.0.0.1:18084`, существующий bearer-секрет модератора и закрытый префикс
`/_internal/logos-admin/nearby/*`, который публичный Caddy не разрешает.
Не открывай этот шлюз или внутренний префикс во внешнюю сеть.
