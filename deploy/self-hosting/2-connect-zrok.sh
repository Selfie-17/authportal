#!/bin/bash
# Step 2 (without sudo): connects this computer with your zrok account and reserves the public name.
# It asks for the account token. The token is not shown, not logged and not written into any file of this project.
# zrok2 takes it only as an argument, so programs on this computer could see it for about a second.
#   ./2-connect-zrok.sh NAME        NAME: small letters and digits, for example mylabportal
set -euo pipefail
NAME=${1:-}; [[ "$NAME" =~ ^[a-z0-9]{4,32}$ ]] || { echo "Give a name with 4 to 32 small letters or digits."; exit 1; }
if [ ! -s "$HOME/.zrok2/environment.json" ]; then
  read -rsp "zrok account token (stays hidden): " TOKEN; echo
  OUT=$(zrok2 enable --headless -d workstation "$TOKEN" 2>&1) && OK=1 || OK=0
  [ $OK = 1 ] || { echo "zrok refused the token:"; echo "${OUT//$TOKEN/(hidden)}" | tail -3; exit 1; }
  unset TOKEN OUT
  chmod 700 "$HOME/.zrok2"; echo "This computer is connected."
fi
zrok2 list names | grep -qw "$NAME" || zrok2 create name -n public "$NAME" 2>&1 | tail -2
zrok2 list names
