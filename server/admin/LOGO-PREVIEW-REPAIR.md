# Active logo previews: repair for the r2 host addon

The r2 loopback gateway allowed the moderator endpoints but not the existing
public active PNG endpoint. The list worked while every active thumbnail was
returned as a broken image (HTTP 404 in the administration UI).

Fresh installs use the corrected narrow route in `enable_logo_admin.py`.
For an existing r2 installation on the Luna Nest VM, run the reviewed
`repair_logo_gateway.py` from this directory with sudo:

    sudo python3 repair_logo_gateway.py

The repair accepts only the exact previous or corrected gateway configuration,
validates the candidate on the existing local Caddy image, backs up the prior
file under /root, recreates only the private logo_gateway container, verifies
each active PNG against its catalog SHA-256 and checks that protected and
unrelated routes are still denied. It restores the prior config on failure.
Only GET/HEAD to the already public image path is added; Authorization is
stripped for that route. No database, API, auth, SMTP, public nginx or
administrator credentials are changed. The public edge remains untouched.
