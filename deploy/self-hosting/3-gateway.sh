#!/bin/bash
# Step 3 (with sudo): the NGINX gateway on 127.0.0.1:8081. The site on port 80 stays. Its Google sign-in only learns the name of
# the old tunnel, so that localhost and every tunnel can sign in.   sudo ./3-gateway.sh PUBLIC_HOST OLD_PUBLIC_HOST BACKUP_FOLDER
set -euo pipefail
[ "$(id -u)" = 0 ] || { echo "Start it with sudo."; exit 1; }
HOST=$1; OLD=$2; BACKUP=$3; cd "$(dirname "$0")"; ok='^[a-z0-9.-]+$'; [[ "$HOST" =~ $ok && "$OLD" =~ $ok ]] || { echo "This is no host name."; exit 1; }
mkdir -p "$BACKUP"; [ -d "$BACKUP/nginx" ] || cp -a /etc/nginx "$BACKUP/nginx"
back() { echo "NGINX refused the files. The old ones are back."; rm -f /etc/nginx/conf.d/rgukt-visitor.conf /etc/nginx/sites-enabled/rgukt-gateway /etc/nginx/sites-available/rgukt-gateway; cp -a "$BACKUP/nginx/sites-available/authportal" /etc/nginx/sites-available/authportal; nginx -t; exit 1; }
install -m 644 rgukt-visitor.conf /etc/nginx/conf.d/rgukt-visitor.conf
sed "s/__PUBLIC_HOST__/$HOST/g" rgukt-gateway.conf > /etc/nginx/sites-available/rgukt-gateway; ln -sfn ../sites-available/rgukt-gateway /etc/nginx/sites-enabled/rgukt-gateway
python3 -I - "$OLD" <<'PY' || back
import sys
p = '/etc/nginx/sites-available/authportal'; s = open(p).read(); name = sys.argv[1]
start = 'map $http_x_forwarded_host $sign_in_host {\n    default $http_host;\n'  # from deploy/nginx/authportal.conf
if start not in s: sys.exit('Install deploy/nginx/authportal.conf first.')
if f'    {name} {name};' not in s: s = s.replace(start, start + f'    {name} {name};\n')
open(p, 'w').write(s)
PY
nginx -t 2>&1 | tail -1 | grep -q successful || back
systemctl reload nginx; echo "The gateway answers on 127.0.0.1:8081."
