# Lock-down state of the box (written by scripts/lockdown.sh, read by scripts/unlock.sh)

Last lock-down: 2026-11-11 01:54, box 192.168.1.50:5555, player 0.9-t16.
To undo everything: `scripts/unlock.sh` (add `--reboot` for a graceful reboot afterwards).

| What | Value |
|---|---|
| Launcher before the lock-down | `org.cosinus.launchertv/.Launcher` |
| Apps disabled by the lock-down (`pm disable-user`, not uninstalled) | `com.android.chrome` `com.android.rockchip` `com.android.vending` `com.apkpure.aegon` `com.cyx.setupwizard` `com.droidlogic.mboxlauncher` `com.estrongs.android.pop.pro` `com.google.android.apps.subscriptions.red` `com.google.android.googlequicksearchbox` `com.google.android.youtube.tv` `com.liskovsoft.videomanager` `com.nitobi.nfb` `com.pocaille.mediaplayer.hwtest` `com.rockchips.dlna` `com.rockchips.mediacenter` `com.waxrain.airplaydmr` `cyx.browser` `eu.chainfire.supersu` `org.cosinus.launchertv` `org.videolan.vlc` `tv.tou.android`  |
| Apps already disabled before (left as they are) | `com.mobdro.android` `com.plexapp.android`  |
| Settings before | `global:stay_on_while_plugged_in=7 system:screen_off_timeout=7200000 secure:screensaver_enabled=1 global:window_animation_scale=1.0 global:transition_animation_scale=0.0 global:animator_duration_scale=1.0 ` |
| Accounts | kept on the box (authenticators disabled for the `dpm` call only) |

Do not edit the block below by hand: `unlock.sh` reads it.

```state
locked=yes
home_before=org.cosinus.launchertv/.Launcher
disabled_by_lockdown=com.android.chrome com.android.rockchip com.android.vending com.apkpure.aegon com.cyx.setupwizard com.droidlogic.mboxlauncher com.estrongs.android.pop.pro com.google.android.apps.subscriptions.red com.google.android.googlequicksearchbox com.google.android.youtube.tv com.liskovsoft.videomanager com.nitobi.nfb com.pocaille.mediaplayer.hwtest com.rockchips.dlna com.rockchips.mediacenter com.waxrain.airplaydmr cyx.browser eu.chainfire.supersu org.cosinus.launchertv org.videolan.vlc tv.tou.android 
settings_before=global:stay_on_while_plugged_in=7 system:screen_off_timeout=7200000 secure:screensaver_enabled=1 global:window_animation_scale=1.0 global:transition_animation_scale=0.0 global:animator_duration_scale=1.0 
```
