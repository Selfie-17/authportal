#!/bin/bash
# Back to the state before self-hosting. No data, no file and no database is touched.   ./rollback.sh BACKUP_FOLDER
set -uo pipefail
BACKUP=$1; A=/home/cse/Documents/authportal/authportal; [ -f "$BACKUP/portal.env" ] && [ -d "$BACKUP/nginx" ] || { echo "This is no backup of the self-hosting."; exit 1; }
systemctl --user disable --now zrok2-agent.service 2>/dev/null; echo "1 The public address is off."
systemctl --user disable --now rgukt-portal.service 2>/dev/null
rm -f "$HOME/.config/systemd/user/rgukt-portal.service" "$HOME/.config/systemd/user/zrok2-agent.service.d/rgukt.conf"; systemctl --user daemon-reload
install -m 600 "$BACKUP/portal.env" $A/.env; echo "2 The old settings are back."
sudo sh -c "rm -f /etc/nginx/sites-enabled/rgukt-gateway /etc/nginx/conf.d/rgukt-visitor.conf && cp -a '$BACKUP/nginx/sites-available/authportal' /etc/nginx/sites-available/authportal && nginx -t && systemctl reload nginx" && echo "3 The old NGINX rules are back."
echo "4 Start the portal in a terminal inside the IDE: cd $A && bash $BACKUP/start-portal.sh"
