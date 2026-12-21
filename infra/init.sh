#!/bin/sh
set -eu
for service in catalog inventory checkout payment notification; do
    export SERVICE="$service"
    key=$(echo "$service" | tr '[:lower:]' '[:upper:]')
    export PASSWORD="$(printenv "${key}_PASSWORD")"
    psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres <<'SQL'
\getenv service SERVICE
\getenv password PASSWORD
CREATE ROLE :"service" LOGIN PASSWORD :'password';
CREATE DATABASE :"service" OWNER :"service";
REVOKE CONNECT ON DATABASE :"service" FROM PUBLIC;
SQL
done
