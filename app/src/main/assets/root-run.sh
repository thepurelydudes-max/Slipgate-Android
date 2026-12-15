#!/system/bin/sh
# Android NFQUEUE adapter for original Slipgate strategies.
# Opt-in only. Does not flush or replace any existing Android firewall table.
set -eu
SRC=$1
PROFILE=$2
APP_PID=$3
[ "$(id -u)" = 0 ] || { echo "ERROR: ROOT required"; exit 1; }
case "$PROFILE" in ''|*[!0-9]*) exit 2;; esac
case "$APP_PID" in ''|*[!0-9]*) exit 2;; esac
[ -r "$SRC/profiles/$PROFILE.args" ] || exit 3
WORK=$(mktemp -d /data/local/tmp/slipgate-port.XXXXXX)
OUT=SGPO_$$
IN=SGPI_$$
QUEUE=40261
child=
out_created=0
in_created=0
out_linked=0
in_linked=0
ipt(){ iptables -w 2 -t mangle "$@"; }
cleanup(){
  set +e
  [ "$out_linked" = 0 ] || ipt -D OUTPUT -j "$OUT"
  [ "$in_linked" = 0 ] || ipt -D INPUT -j "$IN"
  [ "$out_created" = 0 ] || { ipt -F "$OUT"; ipt -X "$OUT"; }
  [ "$in_created" = 0 ] || { ipt -F "$IN"; ipt -X "$IN"; }
  if [ -n "$child" ]; then kill "$child" 2>/dev/null; wait "$child" 2>/dev/null; fi
  rm -rf "$WORK"
  echo STOPPED
}
trap cleanup EXIT
trap 'exit 143' HUP INT TERM
chmod 755 "$WORK"
cp -R "$SRC/." "$WORK/"
chmod -R a+rX "$WORK"
chmod 755 "$WORK/nfqws"
cd "$WORK"
set -- "--qnum=$QUEUE" "--uid=1:3003" "--dpi-desync-fwmark=0x40000000"
while IFS= read -r arg; do
  [ -z "$arg" ] || set -- "$@" "$arg"
done < "profiles/$PROFILE.args"
# Validate all the original profile options before touching networking.
./nfqws --dry-run "$@"
./nfqws "$@" &
child=$!
sleep 1
kill -0 "$child"
ipt -N "$OUT"; out_created=1
ipt -N "$IN"; in_created=1
ipt -A "$OUT" -o lo -j RETURN
ipt -A "$IN" -i lo -j RETURN
for proto in tcp udp; do
  while IFS= read -r port; do
    [ -n "$port" ] || continue
    port=$(printf '%s' "$port" | tr '-' ':')
    # Keep firewall fail-open if the native queue listener exits.
    ipt -A "$OUT" -p "$proto" --dport "$port" -m mark ! --mark 0x40000000/0x40000000 -j NFQUEUE --queue-num "$QUEUE" --queue-bypass
    ipt -A "$IN" -p "$proto" --sport "$port" -m mark ! --mark 0x40000000/0x40000000 -j NFQUEUE --queue-num "$QUEUE" --queue-bypass
  done < "profiles/$PROFILE.$proto"
done
ipt -I OUTPUT 1 -j "$OUT"; out_linked=1
ipt -I INPUT 1 -j "$IN"; in_linked=1
echo SLIPGATE_READY
while kill -0 "$child" 2>/dev/null && kill -0 "$APP_PID" 2>/dev/null && [ ! -f "$SRC/stop" ]; do
  sleep 1
done
