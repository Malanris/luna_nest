#!/usr/bin/env bash
# One-time bootstrap. No family data or existing API configuration is changed.
set -euo pipefail
umask 077
export PATH=/usr/sbin:/usr/bin:/sbin:/bin
[[ $EUID -eq 0 ]] || { echo "Run using sudo on the Luna Nest VM."; exit 1; }
HERE="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
KEY=${1:-"$HERE/release.pub"}
LIVE=${NEST_LIVE_DIR:-/home/roro/luna-nest-e3/server}
ENV=${NEST_ENV_FILE:-/home/roro/.config/luna-nest-mailout/live.env}
PROJECT=${NEST_PROJECT:-luna-nest-live}
ORIGIN=${NEST_ADMIN_ORIGIN:-https://nest.malanris.ru}
LISTEN=${NEST_ADMIN_LISTEN_IP:-192.168.0.12}
PROXY=${NEST_ADMIN_PROXY_IP:-192.168.0.37}
# For this existing VM; generic self-hosted owners can edit explicit root config after installation.
[[ -d $LIVE && -f $ENV ]] || { echo "Live Nest deployment not found."; exit 1; }
[[ -f $KEY && ! -L $KEY ]] || { echo "Trusted Ed25519 public release key missing."; exit 1; }
[[ $(openssl pkey -pubin -in "$KEY" -text -noout | head -1) == "ED25519 Public-Key:" ]] || { echo "Expected Ed25519 public key."; exit 1; }
[[ ! -e /etc/luna-nest-admin && ! -e /opt/luna-nest-admin && ! -e /var/lib/luna-nest-admin && ! -e /var/lib/luna-nest-update ]] || {
    echo 'Existing administration installation detected. Refusing to replace credentials or update state.'; exit 1;
}
for f in compose.yml compose.relay.yml compose.selfsmtp.yml; do [[ -f "$LIVE/$f" ]] || { echo "Expected Compose file missing: $f"; exit 1; }; done
for c in docker python3 systemctl openssl curl; do command -v "$c" >/dev/null || { echo "Missing command: $c"; exit 1; }; done
# Preflight verifies existing known source and running container before installing services.
python3 - "$LIVE" "$ENV" "$PROJECT" "$ORIGIN" "$LISTEN" "$PROXY" <<'PY'
import hashlib,ipaddress,pathlib,re,subprocess,sys,urllib.parse
live,env,project,origin,listen,proxy=sys.argv[1:]
if not re.fullmatch(r"[a-z0-9][a-z0-9_-]*",project):raise SystemExit("Invalid project")
u=urllib.parse.urlsplit(origin)
if u.scheme!="https" or not u.hostname or u.path or u.query or u.fragment or u.username:raise SystemExit("Invalid HTTPS origin")
if not all(isinstance(ipaddress.ip_address(x),ipaddress.IPv4Address) for x in (listen,proxy)):raise SystemExit("Expected IPv4 bind/proxy")
dc=["docker","compose","--project-name",project,"--env-file",env]
for x in ("compose.yml","compose.relay.yml","compose.selfsmtp.yml"):dc+=["-f",str(pathlib.Path(live,x))]
id=subprocess.check_output(dc+["ps","-q","api"],text=True).strip()
if not re.fullmatch("[a-f0-9]{12,64}",id):raise SystemExit("No unique live API")
paths=[pathlib.Path(live,x) for x in ("api.py","records.sql")]
if any(p.is_symlink() or not p.is_file() for p in paths):raise SystemExit("Unexpected live files")
actual=":".join(hashlib.sha256(p.read_bytes()).hexdigest() for p in paths)
expected={
"7f912ebdfa6a60312feb5a0fdb57606b0451bc4d0b4d34b0bf0366d3fd66f661:e3643c93335876afff57cc6378a75d6e6fcfe2855fd5040cfa6f82d72f2f4820",
"95cf0b844d10548a2ec9a7d4d88785cb6dfe7f2b808c55c180f4b064b84132a8:713e62be85845362f59a67a6d313293c37bcb54f69bfd1c8a6889af4444d379f",
"443344d5e66298b08ead6b9f00db00b4351ee1475ff1f2ce97fbdce48ca62611:713e62be85845362f59a67a6d313293c37bcb54f69bfd1c8a6889af4444d379f"}
running=subprocess.check_output(["docker","exec",id,"python","-c",'import hashlib,pathlib;print(":".join(hashlib.sha256(pathlib.Path("/app",x).read_bytes()).hexdigest() for x in ("api.py","records.sql")))'],text=True).strip()
if actual not in expected or actual!=running:raise SystemExit("Unknown or mismatched API source; no changes made")
print("Existing API verified.")
PY
# Prepare Python dependencies in a temporary location before writing configuration.
STAGING="$(mktemp -d /opt/luna-admin-bootstrap.XXXXXXXX)"
trap 'rm -rf -- "$STAGING"' EXIT
python3 -m venv "$STAGING/venv" || { echo "Install python3-venv first, then retry."; exit 1; }
"$STAGING/venv/bin/pip" install --disable-pip-version-check --no-cache-dir -r "$HERE/requirements.txt"
# venv entrypoints carry absolute paths; we invoke the interpreter only, never relocated pip scripts.
if ! getent passwd luna-nest-admin >/dev/null; then
    useradd --system --user-group --home-dir /var/lib/luna-nest-admin --shell /usr/sbin/nologin luna-nest-admin
else
    echo "Dedicated admin user already exists; inspect before proceeding."; exit 1
fi
install -d -o root -g root -m 0755 /opt/luna-nest-admin
mv "$STAGING/venv" /opt/luna-nest-admin/venv
chmod -R a+rX /opt/luna-nest-admin/venv
for f in web.py logos_ui.py nearby_ui.py auth.py bundle.py worker.py adminctl.py nearby_data.py nearby_prepare.py; do
    source="$HERE/$f"
    case "$f" in nearby_data.py|nearby_prepare.py) [[ -f $source ]] || source="$HERE/../$f";; esac
    install -o root -g root -m 0644 "$source" "/opt/luna-nest-admin/$f"
done
install -d -o root -g luna-nest-admin -m 0750 /etc/luna-nest-admin
install -o root -g root -m 0644 "$KEY" /etc/luna-nest-admin/release.pub
install -d -o luna-nest-admin -g luna-nest-admin -m 0700 /var/lib/luna-nest-admin
install -d -o root -g root -m 0755 /var/lib/luna-nest-update
install -d -o root -g root -m 0700 /var/lib/luna-nest-update/jobs
# Pin a private certificate on the reverse proxy; no plaintext password/OTP across the LAN.
openssl req -x509 -newkey rsa:3072 -sha256 -nodes -days 1825 \
  -subj /CN=luna-nest-admin-internal \
  -addext "subjectAltName=DNS:luna-nest-admin-internal,IP:$LISTEN" \
  -keyout /etc/luna-nest-admin/internal-tls.key -out /etc/luna-nest-admin/internal-tls.crt
chown root:luna-nest-admin /etc/luna-nest-admin/internal-tls.key
chmod 0640 /etc/luna-nest-admin/internal-tls.key
chmod 0644 /etc/luna-nest-admin/internal-tls.crt
install -m 0644 /etc/luna-nest-admin/internal-tls.crt /var/lib/luna-nest-update/internal-tls.crt
openssl x509 -in /etc/luna-nest-admin/internal-tls.crt -noout -fingerprint -sha256
python3 - "$LIVE" "$ENV" "$PROJECT" "$ORIGIN" "$LISTEN" "$PROXY" <<'PY'
import json,sys,pathlib,os,grp
live,env,proj,origin,listen,proxy=sys.argv[1:]
base=pathlib.Path("/etc/luna-nest-admin")
common={"spool":"/var/lib/luna-nest-admin","state":"/var/lib/luna-nest-update","public_key":str(base/"release.pub")}
worker={**common,"live":live,"env":env,"project":proj,"compose_files":["compose.yml","compose.relay.yml","compose.selfsmtp.yml"],"lock":"/run/lock/luna-nest-update.lock","public_origin":origin,
"initial_027":["443344d5e66298b08ead6b9f00db00b4351ee1475ff1f2ce97fbdce48ca62611","713e62be85845362f59a67a6d313293c37bcb54f69bfd1c8a6889af4444d379f"]}
(base/"worker.json").write_text(json.dumps(worker))
web={**common,"origin":origin,"trusted_proxy_ips":[proxy]}
(base/"web.json").write_text(json.dumps(web))
os.chown(base/"web.json",0,grp.getgrnam("luna-nest-admin").gr_gid);os.chmod(base/"web.json",0o640)
(base/"listen.env").write_text("LISTEN_IP="+listen+"\n")
PY
python3 /opt/luna-nest-admin/worker.py --initialize
until python3 /opt/luna-nest-admin/adminctl.py reset; do
    echo "Credential setup failed; try again or press Ctrl+C to stop before starting services."
done
for f in luna-nest-admin.service luna-nest-update.service luna-nest-update.timer; do
    install -o root -g root -m 0644 "$HERE/$f" "/etc/systemd/system/$f"
done
systemctl daemon-reload
systemctl enable --now luna-nest-admin.service luna-nest-update.timer
systemctl is-active luna-nest-admin.service
systemctl is-active luna-nest-update.timer
echo "Admin ready on $LISTEN:18083 for trusted proxy $PROXY."
echo "Configure HTTPS /admin/ on Nginx (example provided). No API was restarted."
