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
