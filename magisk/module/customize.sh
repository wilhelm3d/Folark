ui_print "- Folark as Recents"
ui_print "  Folark becomes a system app and Android's Recents."
ui_print "  If it doesn't connect, 3-button navigation is switched on."
ui_print "  Rescue: create /sdcard/folark-recents-off and reboot."
set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/service.sh" 0 0 0755
