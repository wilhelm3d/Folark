#!/system/bin/sh
# Folark as Recents removed: give the system launcher its gesture service back.
pm enable com.motorola.launcher3/com.android.quickstep.TouchInteractionService >/dev/null 2>&1
