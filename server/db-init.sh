#!/usr/bin/env bash
# The official Postgres entrypoint runs this once against a fresh data volume.
set -euo pipefail

for secret in POSTGRES_PASSWORD NEST_DB_PASSWORD NEST_AUTH_DB_PASSWORD; do
    value="${!secret}"
    if [[ ! "$value" =~ ^[[:xdigit:]]{64}$ ]]; then
        printf '%s must contain 64 hex characters; use openssl rand -hex 32.\n' "$secret" >&2
        exit 1
    fi
done

# Passwords passed through environment variables, not process arguments.
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres <<'SQL'
\getenv app_password NEST_DB_PASSWORD
\getenv auth_password NEST_AUTH_DB_PASSWORD
CREATE ROLE nest_api LOGIN PASSWORD :'app_password';
CREATE ROLE nest_auth LOGIN PASSWORD :'auth_password';
CREATE DATABASE nest OWNER nest_api;
CREATE DATABASE nest_auth OWNER nest_auth;
REVOKE CONNECT ON DATABASE nest FROM PUBLIC;
REVOKE CONNECT ON DATABASE nest_auth FROM PUBLIC;
\connect nest_auth
CREATE SCHEMA auth AUTHORIZATION nest_auth;
\connect nest
SET ROLE nest_api;
\ir /docker-entrypoint-initdb.d/nest-schema.txt
SQL
