#!/bin/sh
# The job runs in a separate cron invocation every minute. No SSH connection needed.
set -eu
umask 077
PATH=/bin:/sbin:/usr/bin:/usr/sbin
export PATH
home=/jffs/power-watch
name=PowerWatchEcoFlow
job="* * * * * /bin/sh $home/tick.sh >/dev/null 2>&1"
case "$1" in
    start)
        [ -x "$home/reader" ] && [ -x "$home/upload" ] && [ -s "$home/relay.header" ] && [ -s "$home/tick.sh" ] || exit 2
        [ -f "$home/enabled" ] || exit 0
        if ! cru l | grep -Fq "$job #$name#"; then cru a "$name" "$job"; fi
        cru l | grep -Fq "$job #$name#"
        ;;
    stop)
        if cru l | grep -Fq "$job #$name#"; then cru d "$name"; fi
        ;;
    status)
        if cru l | grep -Fq "$job #$name#"; then echo scheduled; else echo unscheduled; fi
        for f in status last-ack rejected live-status; do
            if [ -f "/tmp/power-watch-usb/$f" ]; then cat "/tmp/power-watch-usb/$f"; fi
        done
        ;;
    *) exit 2 ;;
esac
