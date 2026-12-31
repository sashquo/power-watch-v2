#!/bin/sh
# Run once a minute via cru. No daemon and no writes to flash on each sample.
set -eu
umask 077
PATH=/bin:/sbin:/usr/bin:/usr/sbin
export PATH
LC_ALL=C
export LC_ALL
home=/jffs/power-watch
ram=/tmp/power-watch-usb
[ -f "$home/enabled" ] || exit 0
if ! mkdir "$ram" 2>/dev/null; then
    [ ! -L "$ram" ] && [ "$(ls -ldn "$ram" | awk '{print $1,$3}')" = "drwx------ 0" ] || exit 4
fi
cd "$ram"
if [ "${1:-}" = read-live ]; then
    [ -f "$home/live.enabled" ] || exit 1
    exec 8>usb.lock
    flock -n 8 || exit 1
    exec "$home/reader"
fi
exec 9>run.lock
flock -n 9 || exit 0
[ -f "$home/enabled" ] || exit 0
mkdir -p pending
now=$(date -u +%s)
case "$now" in ''|*[!0-9]*) exit 5;; esac
[ "$now" -gt 1767225600 ] && [ "$(nvram get ntp_ready)" = 1 ] || exit 0
status() {
    printf '%s %s queue=%s\n' "$now" "$1" "$(ls -1 pending | wc -l)" > .status
    mv .status status
}
# Drop the oldest entries if offline for >24h. No flash wear while WAN is down.
trim() {
    set -- pending/*.json
    while [ "$#" -gt 1440 ]; do rm -f "$1"; shift; done
    for file do
        [ -f "$file" ] || break
        epoch=${file##*/}
        epoch=${epoch%.json}
        case "$epoch" in ''|*[!0-9]*) exit 6;; esac
        if [ "$epoch" -lt "$((now - 86400))" ] || [ "$epoch" -gt "$((now + 60))" ]; then
            rm -f "$file"
        fi
    done
}
# Never label loss of USB communications as loss of utility power.
observed=$now
# A scheduled sample takes priority over ephemeral samples. Keep this lock
# only for the USB read, never while waiting for the remote Worker.
read_minute() (
    exec 8>usb.lock
    flock 8 || exit 1
    exec "$home/reader"
)
if data=$(read_minute) && [ -n "$data" ]; then
    outcome=sample
    rm -f misses
    # A valid HID-only report still confirms AC. Retry one full observation
    # for a missed CDC read, never combine fields from two USB snapshots.
    case "$data" in
        *'"hid_ok":true,"cdc_ok":false'*)
            sleep 1
            retry_at=$(date -u +%s)
            # The reader has a ten-second alarm. Stay inside the same minute
            # and keep the original partial reading if the clock jumped.
            if [ "$retry_at" -gt "$now" ] && [ "$retry_at" -le "$((now+12))" ] &&
               [ "$((retry_at/60))" -eq "$((now/60))" ] && [ "$((retry_at%60))" -lt 50 ] &&
               [ -f "$home/enabled" ] && second=$(read_minute); then
                case "$second" in
                    *'"hid_ok":true,"cdc_ok":true'*)
                        data=$second
                        observed=$retry_at
                        ;;
                esac
            fi
            ;;
    esac
else
    n=$(cat misses 2>/dev/null || echo 0)
    n=$((n + 1))
    echo "$n" > misses
    outcome=usb-missed
    data=
    # After two failed reads report loss of USB telemetry, then once per hour.
    if [ $((n % 60)) -eq 2 ]; then
        data='{"metrics":{},"extra":{"usb":{"version":1,"hid_ok":false,"cdc_ok":false}},"online":false}'
        outcome=usb-offline
    fi
fi
if [ -n "$data" ] && [ ! -e "pending/$now.json" ]; then
    stamp=$(date -u -d "@$observed" +%FT%TZ)
    printf '{"id":"pw-usb-%s","observed_at":"%s",%s\n' "$now" "$stamp" "${data#\{}" > .sample
    mv .sample "pending/$now.json"
fi
trim
# Retry without changing the sample ID, observation time or content. The latest
# sample is always sent first so a WAN outage cannot starve the live display.
if [ -f resume ] && [ "$(cat resume)" -gt "$now" ]; then
    status "$outcome-backoff"
    exit 0
fi
send() {
    count=$#
    {
        printf '{"source_id":"home-ups","samples":['
        sep=
        for file do
            printf '%s' "$sep"
            cat "$file"
            sep=,
        done
        printf ']}'
    } > request
    rc=0
    code=$("$home/upload" <request) || rc=$?
    if [ "$rc" -eq 0 ] && [ "$code" = 200 ] &&
         grep -Eq "^\\{\"accepted\":$count,\"inserted\":[0-9]+\\}$" response; then
        printf '%s %s\n' "$now" "$(cat response)" > .ack
        mv .ack last-ack
        rm -f "$@" resume
        return 0
    fi
    case "$code" in
        401|403|404) echo $((now + 1800)) > resume ;;
        429) echo $((now + 300)) > resume ;;
        400|413)
            # A bad record must not discard its neighbours. Isolate on retry.
            if [ "$count" -gt 1 ]; then
                touch split
            else
                printf '%s %s %s\n' "$now" "$code" "$1" > rejected
                rm -f "$1"
            fi
            ;;
    esac
    status "$outcome-http-$code-client-$rc"
    return 1
}
if [ -f "pending/$now.json" ]; then
    send "pending/$now.json" || exit 1
    # BusyBox crond can still consider a job which exits at :57 busy when
    # matching jobs at :00. Return as soon as the ordinary queue work ends.
    # The live process has its own lock, closed cron I/O and minute deadline.
    if [ "$outcome" = sample ] && [ -f "$home/live.enabled" ]; then
        (
            trap '' HUP
            exec 9>&-
            exec 8>live.lock
            flock -n 8 || exit 0
            export PW_MINUTE_START="$now"
            exec "$home/upload" live
        ) </dev/null >/dev/null 2>&1 &
    fi
fi
set --
for file in pending/*.json; do
    [ -f "$file" ] || break
    set -- "$@" "$file"
    [ "$#" -lt 4 ] || break
done
if [ -f split ]; then
    for file do send "$file" || exit 1; done
    rm -f split
elif [ "$#" -gt 0 ]; then
    send "$@" || exit 1
fi
status "$outcome-complete"
