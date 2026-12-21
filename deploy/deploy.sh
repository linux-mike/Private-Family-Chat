#!/usr/bin/env bash
# Builds the server, copies it to your machine and (re)starts only the Family Chat containers there.
# Usage: deploy/deploy.sh      Setting up the web address, nginx and the certificate is a separate, one-time step (see README).
#
# Where to deploy is read from deploy/deploy.env (not in the repository) or from the environment:
#   FC_SSH_HOST   the machine, as you would give it to ssh (a name from ~/.ssh/config, or user@host)
#   FC_DOMAIN     the web address of the chat server, e.g. chat.example.com (only needed for the very first deploy)
set -euo pipefail
cd "$(dirname "$0")/.."
. ./dev-env.sh
[ -f deploy/deploy.env ] && . deploy/deploy.env
HOST="${FC_SSH_HOST:?set FC_SSH_HOST in deploy/deploy.env (see the top of this script)}"
SSH="ssh -o BatchMode=yes -o ClearAllForwardings=yes $HOST"

./gradlew :server:shadowJar :tools:peer:shadowJar --console=plain -q
$SSH 'mkdir -p /opt/familychat/app && chmod 750 /opt/familychat'
rsync -a -e "ssh -o BatchMode=yes -o ClearAllForwardings=yes" \
  deploy/Dockerfile deploy/docker-compose.yml deploy/check-relay.sh \
  server/build/libs/familychat-server.jar tools/peer/build/libs/familychat-peer.jar \
  "$HOST:/opt/familychat/"
$SSH "FC_DOMAIN=$(printf %q "${FC_DOMAIN:-}")"'; set -e; cd /opt/familychat
  # First deploy: the names and secrets are made up here, on the machine, and never leave it.
  if [ ! -f .env ]; then
    [ -n "$FC_DOMAIN" ] || { echo "first deploy: set FC_DOMAIN (the web address of your chat server) in deploy/deploy.env"; exit 1; }
    rnd() { head -c 96 /dev/urandom | base64 | tr -dc "$1" | head -c "$2"; }
    ( umask 077; printf "FC_DB_NAME=fc_%s\nFC_DB_USER=fc_%s\nFC_DB_PASSWORD=%s\nFC_HOST_PORT=3920\nFC_PUBLIC_URL=https://%s\n" \
        "$(rnd a-z0-9 10)" "$(rnd a-z0-9 10)" "$(rnd A-Za-z0-9 40)" "$FC_DOMAIN" > .env )
  fi
  # The call relay: a secret it shares with the server, and the public IPv4 address phones reach it at.
  if ! grep -q "^FC_TURN_SECRET=" .env; then
    ( umask 077; printf "FC_TURN_SECRET=%s\n" "$(head -c 48 /dev/urandom | base64 | tr -dc A-Za-z0-9 | head -c 48)" >> .env )
  fi
  if ! grep -q "^FC_TURN_HOST=" .env; then
    host=$(sed -n "s|^FC_PUBLIC_URL=https\{0,1\}://\([^/:]*\).*|\1|p" .env)
    addr=$(getent ahostsv4 "$host" | awk "NR==1{print \$1}")
    ip -4 -o addr show | grep -q " $addr/" || { echo "the address of $host ($addr) is not on this machine"; exit 1; }
    printf "FC_TURN_HOST=%s\n" "$addr" >> .env
  fi
  docker compose build -q server
  docker compose up -d postgres server relay
  for i in $(seq 1 40); do
    [ "$(docker inspect -f "{{.State.Health.Status}}" familychat-server-1 2>/dev/null)" = healthy ] && break; sleep 3
  done
  # The Echo test contact runs from the same image: restart it on the new one, but only if it is in use.
  if [ -n "$(docker compose --profile echo ps -aq echo)" ]; then docker compose --profile echo up -d echo; fi
  docker compose --profile echo ps --format "{{.Name}} {{.Status}}"
  sleep 3; [ "$(docker inspect -f "{{.State.Running}} {{.RestartCount}}" familychat-relay-1 2>/dev/null)" = "true 0" ] && echo "relay running" || echo "RELAY NOT RUNNING STEADILY"
  curl -fsS http://127.0.0.1:$(grep FC_HOST_PORT .env | cut -d= -f2)/v1/health; echo'
