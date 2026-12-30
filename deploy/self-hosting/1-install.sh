#!/bin/bash
# Step 1 (with sudo): the official zrok2 package, the right for the sandbox, and the start program of the portal.
# Changes nothing that runs. Can be repeated.   sudo ./1-install.sh
set -euo pipefail
[ "$(id -u)" = 0 ] || { echo "Start it with sudo."; exit 1; }
cd "$(dirname "$0")"
if ! dpkg -s zrok2-agent >/dev/null 2>&1; then
  T=$(mktemp -d); curl -sSLf https://get.openziti.io/install.bash -o "$T/install.bash"   # the official installer: adds the signed OpenZiti source to apt
  NEEDRESTART_MODE=l DEBIAN_FRONTEND=noninteractive bash "$T/install.bash" zrok2-agent > "$T/log" 2>&1 || { tail -5 "$T/log"; exit 1; }
fi
dpkg-query -W -f='${Package} ${Version}\n' zrok2 zrok2-agent
install -D -o root -g root -m 755 start-portal /usr/local/lib/rgukt/start-portal
install -o root -g root -m 644 apparmor-rgukt-portal /etc/apparmor.d/rgukt-portal
apparmor_parser -r /etc/apparmor.d/rgukt-portal
echo "Step 1 is done."
