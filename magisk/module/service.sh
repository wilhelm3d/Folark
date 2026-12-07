#!/system/bin/sh
# Folark as Recents: watchdog.
# If System UI doesn't connect to Folark's gesture service after the unlock (or loses it for
# good), switch to 3-button navigation: the Home key always works, whatever Folark does.
# Rescue by hand: create /sdcard/folark-recents-off, reboot -> module disabled + 3 buttons.
MODDIR=${0%/*}
LOG=$MODDIR/watchdog.log

THREE=com.android.internal.systemui.navbar.threebutton

log() { echo "$(date '+%m-%d %H:%M:%S') $*" >> "$LOG"; }
bound() { dumpsys activity service com.android.systemui/.SystemUIService LauncherProxyService 2>/dev/null | grep -q "isConnected=true"; }
gestures_on() { [ "$(settings get secure navigation_mode)" = 2 ]; }
fallback() {
    log "fallback: $1 -> 3-button navigation"
    cmd overlay enable-exclusive --category "$THREE" >/dev/null 2>&1
}

[ -f "$LOG" ] && tail -n 200 "$LOG" > "$LOG.old"
: > "$LOG"
log "boot"
until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 2; done
until [ "$(getprop sys.user.0.ce_available)" = true ]; do sleep 3; done
log "unlocked"

if [ -f /sdcard/folark-recents-off ]; then
    touch "$MODDIR/disable"
    fallback "rescue file found, module disabled for next boot"
    exit 0
fi

# First connection: up to 90 s after the unlock.
n=0
until bound; do
    n=$((n + 3))
    if [ $n -ge 90 ]; then
        gestures_on && fallback "System UI never connected"
        break
    fi
    sleep 3
done
bound && log "connected after ${n}s"

# Afterwards: lost for 3 checks in a row (about 3 min) -> fallback once.
misses=0
while true; do
    sleep 60
    if bound; then
        misses=0
    else
        misses=$((misses + 1))
        log "not connected ($misses)"
        if [ $misses -ge 3 ] && gestures_on; then
            fallback "connection lost"
            misses=0
        fi
    fi
done
