#!/bin/bash
# Step 5 (without sudo): makes the gateway public under the reserved name. The agent keeps it after a restart of the computer.
#   ./5-share.sh NAME
set -euo pipefail
NAME=$1; cd "$(dirname "$0")"; [[ "$NAME" =~ ^[a-z0-9]{4,32}$ ]] || exit 1
D=$HOME/.config/systemd/user/zrok2-agent.service.d; mkdir -p "$D"; sed "s/__NAME__/$NAME/" zrok2-agent-rgukt.conf > "$D/rgukt.conf"
systemctl --user daemon-reload; systemctl --user enable -q --now zrok2-agent.service; for i in $(seq 20); do zrok2 agent status >/dev/null 2>&1 && break; sleep 1; done
zrok2 agent status 2>&1 | grep -q "$NAME" || zrok2 share public http://127.0.0.1:8081 -n "public:$NAME" --force-agent
sleep 3; zrok2 agent status
