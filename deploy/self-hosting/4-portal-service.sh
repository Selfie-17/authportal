#!/bin/bash
# Step 4 (without sudo): the portal becomes a service that starts with the computer. It is away for about 15 seconds.
# Never while an evaluation runs.   ./4-portal-service.sh PUBLIC_HOST BACKUP_FOLDER
set -euo pipefail
HOST=$1; BACKUP=$2; A=/home/cse/Documents/authportal/authportal; U=$HOME/.config/systemd/user; cd "$(dirname "$0")"
mkdir -p "$BACKUP" "$U"; [ -f "$BACKUP/portal.env" ] || install -m 600 $A/.env "$BACKUP/portal.env"
[ -e $A/target/portal.jar ] || { echo "Link target/portal.jar to the version that should run."; exit 1; }
python3 -I - "$A/.env" "https://$HOST" <<'PY'
import os, sys
path, new = sys.argv[1:]; lines = open(path).read().splitlines(); value = lambda k: next((l.split('=', 1)[1].strip() for l in reversed(lines) if l.startswith(k + '=')), '')
origins = [new] + [o for o in value('FRONTEND_URL').split(',') if o.strip() and o.strip() != new]; old = value('PUBLIC_BASE_URL')
if old and old not in origins: origins.insert(1, old)
want = {'FRONTEND_URL': ','.join(origins), 'PUBLIC_BASE_URL': '', 'GOOGLE_REDIRECT_URI': '{baseUrl}/login/oauth2/code/{registrationId}', 'RESTART_EMAIL_ENABLED': 'true'}
out = [f"{l.split('=', 1)[0]}={want.pop(l.split('=', 1)[0])}" if l.split('=', 1)[0] in want else l for l in lines] + [f'{k}={v}' for k, v in want.items()]
fd = os.open(path + '.new', os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600); os.write(fd, ('\n'.join(out) + '\n').encode()); os.close(fd); os.replace(path + '.new', path)
PY
install -m 644 rgukt-portal.service "$U/rgukt-portal.service"; systemctl --user daemon-reload
if ! systemctl --user is-active -q rgukt-portal; then P=$(ss -ltnp | grep ':8080 ' | grep -oP 'pid=\K\d+' | head -1 || true); [ -z "$P" ] || kill "$P"; for i in $(seq 40); do ss -ltn | grep -q ':8080 ' || break; sleep .5; done; fi
systemctl --user enable -q rgukt-portal; systemctl --user restart rgukt-portal
for i in $(seq 90); do curl -sf -m2 http://127.0.0.1:8080/health >/dev/null && { echo "The portal is up after $i s."; exit 0; }; sleep 1; done
echo "The portal did not start. See authportal/logs/portal.log, or use rollback.sh."; exit 1
