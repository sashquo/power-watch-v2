#!/bin/sh
# Exercise a private copy only, with no router, token or network.
set -eu
cd "$(dirname "$0")"
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
export d
export T=1800000000
export CLOCK_OK=1
# Stub the access, clock and lock checks. Real router permissions, locking and
# NTP are prerequisites of the separate hardware test.
sed -e 's|^home=.*|home=$d|' -e 's|^ram=.*|ram=$d/ram|' \
    -e 's|^now=.*|now=$T|' -e 's|^[ ]*flock .*|:|' -e 's|^if ! mkdir .*|if ! mkdir -p "$ram"; then|' \
    -e 's/^            sleep 1$/:/' -e 's/^            retry_at=.*/retry_at=$((T+1))/' \
    -e 's/$(nvram get ntp_ready)/$CLOCK_OK/g' tick.sh > "$d/tick"
! grep -q '/jffs/\|/tmp/power-watch-usb' "$d/tick" || exit 1
cat > "$d/reader" <<'READER'
#!/bin/sh
[ ! -f ../offline ] || exit 1
if [ -f ../partial ]; then
    echo read >> attempts
    if [ "$(wc -l < attempts)" -gt 1 ]; then
        case "$(cat ../partial)" in
            recover) echo '{"metrics":{"battery_soc_pct":49,"output_total_w":44},"extra":{"usb":{"version":1,"hid_ok":true,"cdc_ok":true,"ac_present":true}},"online":true}'; exit 0;;
            fail) exit 1;;
            no-hid) echo '{"metrics":{"output_total_w":44},"extra":{"usb":{"version":1,"hid_ok":false,"cdc_ok":true}},"online":true}'; exit 0;;
        esac
    fi
    echo '{"metrics":{"battery_soc_pct":50},"extra":{"usb":{"version":1,"hid_ok":true,"cdc_ok":false,"ac_present":true}},"online":true}'
    exit 0
fi
echo '{"metrics":{"battery_soc_pct":50},"online":true}'
READER
cat > "$d/upload" <<'UPLOAD'
#!/bin/sh
set -eu
if [ "${1:-}" = live ]; then
    test -f last-ack && test "$PW_MINUTE_START" = "$T" || exit 2
    echo "$PW_MINUTE_START" > live-called
    # Keep live running until the cron parent has exited. Bound the wait so
    # the previous EXIT trap fails the test without leaving a child behind.
    deadline=$(($(date -u +%s)+8))
    while [ ! -f cron-returned ]; do
        if [ "$(date -u +%s)" -ge "$deadline" ]; then touch live-blocked; exit 2; fi
        if command -v sleep >/dev/null 2>&1; then sleep 1; fi
    done
    touch live-finished
    exit 1
fi
cat > captured
n=$(grep -c '"observed_at"' captured)
case "$(cat ../case)" in
    timeout) echo 000; exit 1;;
    bad-ack) echo '{}' > response;;
    rate) echo 429; exit 0;;
    auth) echo 401; exit 0;;
    batch) if [ "$n" -gt 1 ]; then echo 400; exit 0; fi;;
    ok) ;;
    *) exit 2;;
esac
if [ "$(cat ../case)" != bad-ack ]; then
    printf '{"accepted":%s,"inserted":0}\n' "$n" > response
fi
echo 200
UPLOAD
if command -v chmod >/dev/null; then chmod 700 "$d/reader" "$d/upload"; fi
test -x "$d/reader" && test -x "$d/upload" || exit 2
src=$PWD
cd "$d"
tick() { echo "$1" > case; sh tick; }
fail_tick() { if tick "$1"; then echo "expected $1 to fail"; exit 1; fi; }
count() { test "$(ls -1 ram/pending | wc -l)" -eq "$1"; }
tick ok
test ! -d ram
touch enabled
CLOCK_OK=0 tick ok
test ! -e ram/status
fail_tick timeout
count 1
cp ram/captured original
T=$((T+60))
tick ok
count 0
cmp original ram/captured
T=$((T+60))
fail_tick rate
T=$((T+60))
tick ok
grep -q 'backoff' ram/status
count 2
T=$((T+240))
fail_tick batch
test -e ram/split
count 2
T=$((T+60))
tick ok
test ! -e ram/split
count 0
T=$((T+60))
fail_tick bad-ack
count 1
T=$((T+60))
fail_tick auth
T=$((T+60))
tick ok
count 3
T=$((T+1800))
tick ok
count 0
touch offline
T=$((T+60))
tick ok
grep -q 'usb-missed' ram/status
T=$((T+60))
tick ok
grep -q '"online":false' ram/captured
if grep -q 'grid_present' ram/captured; then exit 1; fi
rm offline
T=$((T+60))
tick ok
grep -q '"online":true' ram/captured
test ! -e ram/misses
test ! -e ram/live-called
# A missed CDC read gets one chance to recover. Never discard the known HID
# state for an incomplete retry or report a recovery at the first timestamp.
for result in recover fail no-hid twice; do
    echo "$result" > partial
    : > ram/attempts
    T=$((T+60))
    tick ok
    test "$(wc -l < ram/attempts)" -eq 2
    count 0
    grep -q '"ac_present":true' ram/captured
    if [ "$result" = recover ]; then
        grep -q '"battery_soc_pct":49,"output_total_w":44' ram/captured
        grep -q "$(date -u -d "@$((T+1))" +%FT%TZ)" ram/captured
    else
        grep -q '"battery_soc_pct":50' ram/captured
        grep -q '"cdc_ok":false' ram/captured
        ! grep -q 'output_total_w' ram/captured || exit 1
        grep -q "$(date -u -d "@$T" +%FT%TZ)" ram/captured
    fi
done
: > ram/attempts
T=$((T+59))
tick ok
test "$(wc -l < ram/attempts)" -eq 1
T=$((T+1))
rm partial
touch live.enabled
T=$((T+60))
fail_tick timeout
test ! -e ram/live-called
T=$((T+60))
tick ok
touch ram/cron-returned
deadline=$(($(date -u +%s)+8))
while [ ! -f ram/live-finished ]; do
    test ! -e ram/live-blocked && test "$(date -u +%s)" -lt "$deadline" || exit 1
    if command -v sleep >/dev/null 2>&1; then sleep 1; fi
done
test "$(cat ram/live-called)" = "$T"
count 0
sh tick read-live | grep -q 'battery_soc_pct'
rm live.enabled
if sh tick read-live; then exit 1; fi
touch "ram/pending/$((T-86401)).json" "ram/pending/$((T+65)).json"
tick ok
count 0
echo 'tick checks passed'
# Simulated boot loses the crontab. Calling start again must install exactly one job.
sed -e 's|^home=.*|home=$d|' -e 's|/tmp/power-watch-usb|$d/ram|g' \
    -e 's|^PATH=.*|PATH=$d:/bin:/usr/bin|' "$src/service.sh" > service
cat > cru <<'CRU'
#!/bin/sh
case "$1" in
    l) cat jobs;;
    a) echo "$3 #$2#" >> jobs;;
    d) : > jobs;;
esac
CRU
if command -v chmod >/dev/null; then chmod 700 cru; fi
test -x cru
touch jobs
echo 'test' > relay.header
cp tick tick.sh
sh service start
sh service start
test "$(wc -l <jobs)" -eq 1
sh service status | grep -q '^scheduled$'
: > jobs
sh service status | grep -q '^unscheduled$'
sh service start
test "$(wc -l <jobs)" -eq 1
sh service stop
test ! -s jobs
echo 'service checks passed'
