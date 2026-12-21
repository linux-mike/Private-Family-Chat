#!/usr/bin/env bash
# Run on the server, in /opt/familychat: checks the call relay with its own test client.
#  1. a member's pass works, and two relayed ends reach each other through it
#  2. a pass that has run out is refused
#  3. a made-up pass is refused
#  4. the relay refuses to pass anything on to this machine's private side
# Prints one line per check; never prints the secret.
set -uo pipefail
cd "$(dirname "$0")"
secret=$(sed -n 's/^FC_TURN_SECRET=//p' .env); host=$(sed -n 's/^FC_TURN_HOST=//p' .env)
img=$(docker inspect -f '{{.Config.Image}}' familychat-relay-1)
pass() { printf %s "$1" | openssl dgst -sha1 -hmac "$secret" -binary | base64; }
client() { docker run --rm --network host --entrypoint turnutils_uclient "$img" "$@" 2>&1; }
# A new name for every check: the relay limits how much one name may have open at a time.
name() { echo "$(( $(date +%s) + $1 )):check$(head -c 6 /dev/urandom | od -An -tx1 | tr -d " \n")"; }
fail=0
say() { if [ "$1" = ok ]; then echo "ok    $2"; else echo "FAIL  $2"; fail=1; fi; }

good=$(name 600); out=$(client -y -n 20 -m 1 -p 3479 -u "$good" -w "$(pass "$good")" "$host")
echo "$out" | grep -q "Total lost packets 0 " && echo "$out" | grep -Eq "tot_send_msgs=[1-9]" && say ok "a valid pass works; two relayed ends reach each other" || { say no "valid pass / relay to relay"; echo "$out" | tail -5; }

old=$(name -600); out=$(client -y -n 5 -m 1 -p 3479 -u "$old" -w "$(pass "$old")" "$host")
echo "$out" | grep -Eq "tot_send_msgs=[1-9]" && say no "a pass that ran out was accepted" || say ok "a pass that ran out is refused"

good=$(name 600); out=$(client -y -n 5 -m 1 -p 3479 -u "$good" -w "bm90LXRoZS1yaWdodC1wYXNz" "$host")
echo "$out" | grep -Eq "tot_send_msgs=[1-9]" && say no "a made-up pass was accepted" || say ok "a made-up pass is refused"

for peer in 127.0.0.1 172.27.79.1 172.24.0.1 172.17.0.1 172.31.0.1 10.0.0.1 192.168.1.1 169.254.169.254 100.64.0.1; do
  good=$(name 600); out=$(client -n 3 -m 1 -p 3479 -u "$good" -w "$(pass "$good")" -e "$peer" -r 3920 "$host")
  echo "$out" | grep -qi "forbidden\|403" && say ok "refuses to reach $peer" || { say no "did not refuse $peer"; echo "$out" | tail -4; }
done
exit $fail
