#!/bin/bash
# Step 3 (with sudo): the NGINX gateway on 127.0.0.1:8081. The site on port 80 stays. Only its Google sign-in gets a fixed address,
# so that both addresses can sign in.   sudo ./3-gateway.sh PUBLIC_HOST OLD_PUBLIC_HOST BACKUP_FOLDER
set -euo pipefail
[ "$(id -u)" = 0 ] || { echo "Start it with sudo."; exit 1; }
HOST=$1; OLD=$2; BACKUP=$3; cd "$(dirname "$0")"; ok='^[a-z0-9.-]+$'; [[ "$HOST" =~ $ok && "$OLD" =~ $ok ]] || { echo "This is no host name."; exit 1; }
mkdir -p "$BACKUP"; [ -d "$BACKUP/nginx" ] || cp -a /etc/nginx "$BACKUP/nginx"
back() { echo "NGINX refused the files. The old ones are back."; rm -f /etc/nginx/conf.d/rgukt-visitor.conf /etc/nginx/sites-enabled/rgukt-gateway /etc/nginx/sites-available/rgukt-gateway; cp -a "$BACKUP/nginx/sites-available/authportal" /etc/nginx/sites-available/authportal; nginx -t; exit 1; }
install -m 644 rgukt-visitor.conf /etc/nginx/conf.d/rgukt-visitor.conf
sed "s/__PUBLIC_HOST__/$HOST/g" rgukt-gateway.conf > /etc/nginx/sites-available/rgukt-gateway; ln -sfn ../sites-available/rgukt-gateway /etc/nginx/sites-enabled/rgukt-gateway
python3 -I - "$OLD" <<'PY' || back
import re, sys
p = '/etc/nginx/sites-available/authportal'; s = open(p).read()
for place in ('/oauth2/authorization/', '/login/oauth2/'):
    a = s.index('location ' + place + ' {'); b = s.index('}', a); part = s[a:b]
    new = re.sub(r'(proxy_set_header Host ).*;', r'\g<1>%s;' % sys.argv[1], part); new = re.sub(r'(proxy_set_header X-Forwarded-Host ).*;', r'\g<1>%s;' % sys.argv[1], new)
    new = re.sub(r'(proxy_set_header X-Forwarded-Proto ).*;', r'\g<1>https;', new); s = s[:a] + new + s[b:]
open(p, 'w').write(s)
PY
nginx -t 2>&1 | tail -1 | grep -q successful || back
systemctl reload nginx; echo "The gateway answers on 127.0.0.1:8081."
