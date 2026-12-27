# ksar

**ksar** (from Arabic *qṣar*, a fortified desert village): the home screen for [Erg](https://github.com/mkyloa/erg).

A small, fast Android TV launcher with live Home Assistant tiles and Omarchy's colour themes.

![ksar on a TV](docs/screenshot.png)

![Home Assistant tiles, continue watching and recently added (demo data)](docs/rows.png)

- **Light:** plain Java on framework views only. No AndroidX, Kotlin, Compose or Leanback, and no libraries at all. The APK is ~200 KB, most of it the font.
- **Measured on a TCL C7K (Android 14, 2.4 GB RAM):**
  - **RAM:** 30–40 MB when idle on the home screen (PSS). About 15 MB of that is ksar's own; the rest is system libraries, and the figure depends on how many other running apps share them.
  - **Start time:** 0.5 s from cold, 70 ms when it's already running.
  - **Compared with:** the stock Google TV launcher was ~54 MB and Projectivy 41–53 MB plus swap, on the same TV or emulator.
- **Rows:**
  - **Now playing:** shown while something plays, with its cover, a progress bar and the time left.
  - **Home Assistant tiles:** lights, switches, scenes, scripts, a vacuum, thermostats, blinds, speakers, locks and door, window or motion sensors, updated live over the websocket API. A light that is on shows its own colour: in its bar, its name and a tint over the tile, so what is on stands out from across the room. And "turn all off" can be undone for 10 s.
  - **Continue watching:** half-watched films and episodes from Jellyfin, then the next episodes, with how much is left. OK opens the item in Erg.
  - **Recently added:** the newest unwatched films and shows on Jellyfin (a show's new episodes as one tile).
  - **Favourites**, then **recent** (the other apps you used last), then **your own rows** (streaming, games, tools…), then **all other apps** shown by their TV banners.
  - **HDMI inputs**, using the names you gave them on the TV.
- **Top bar:** Waybar-style row markers (the remote's number keys jump to them), a clock, Home Assistant sensors (e.g. `inside 21.5°   out -0.4° cloudy`), how many lights are on, and the network (`eth`, `wifi ▂▄▆`, or `offline` in red). Sensors that don't fit before the clock move to after it, whole.
- **Sleep timer:** ⚙ › sleep timer puts the TV to sleep in 15 min to 2 h, after running your own list in Home Assistant (lights off, a night scene…). A countdown sits by the clock, and a note shows a minute before.
- **Themes:** all of [Omarchy](https://github.com/basecamp/omarchy)'s colour themes, with a live preview, and JetBrains Mono for the text.
- **Wallpapers:** find new ones from the couch on [Wallhaven](https://wallhaven.cc) and in the [dharmx/walls](https://github.com/dharmx/walls) collection, try one on the real home screen before keeping it, and build a collection that can change on its own every day or each time the TV wakes.
- **Tiles your way:** three app sizes (5, 6 or 7 per row), and three tile styles: TV banners, icons with names, or names only. Installed icon packs (the ADW / Nova format, including Projectivy's banner packs) show up as extra styles.
- **Phone apps too:** sideloaded apps that have no TV launcher entry can be shown with ⚙ › phone apps.
- **Your own names and banners:** rename any app or give it your own banner image from the config file.
- **At power-on:** open a chosen app or HDMI input when the TV boots or wakes on the home screen.
- **Configured from the couch:** reorder, hide and favourite apps, pick which rows the home screen shows, and change size, tiles and theme with the remote. The Home Assistant tiles come from one JSON file that Home Assistant serves.

Status: in daily use on one TV (a TCL on Google TV 14); see [releases](https://github.com/mkyloa/ksar/releases) for the current version. Android TV 14 (API 34) or newer only.

## Install

Take `ksar.apk` from the [latest release](https://github.com/mkyloa/ksar/releases/latest) (or build it, see below), then:

```sh
adb connect <tv-ip>:5555
adb -s <tv-ip>:5555 install -r ksar.apk
```

It shows up as an app called **ksar**, so you can try it before making it your home screen.

### Updates

ksar looks for a newer release on GitHub once a day while the home screen is up; an `↑ 1.2.0` in the top bar means there is one. ⚙ › update shows what's in it and installs it: ksar checks that the download is ksar, signed with the same key and newer, then hands it to Android, which asks you to confirm. The first time, Android also asks you to let ksar install apps. Config `"updates": false` turns the daily check off.

Releases are signed with the project's release key. A copy you built yourself is signed with your own key, so the first release can't install over it: ⚙ › backup › save, uninstall ksar, install the release, then ⚙ › backup › restore. After an update, ksar shows once what the new version brought.

If ksar ever crashes, ⚙ › about shows when and where (the first lines of the stack trace); it's also in `Android/data/io.github.mkyloa.ksar/files/crash.txt`.

### Connect Home Assistant (optional)

1. **Create a token.** In Home Assistant, go to your profile › Security › Long-lived access tokens › Create token, and name it `ksar`. Select the token and copy it: the copy button only works when Home Assistant is served over https.
2. **Push it to the TV.** The script reads the token from your clipboard, checks it against Home Assistant, and pushes it to the TV. The app moves it into private storage straight away:
   ```sh
   ./tools/push-token.sh <tv-ip>:5555 http://<home-assistant>:8123
   ```
3. **Publish the config.** Copy `config.example.json` to `config.json` and edit it (see below). Put it in Home Assistant's `www` folder as `www/ksar/config.json`, using the Samba, SSH or File editor add-on. Home Assistant then serves it at `/local/ksar/config.json`. ksar reads it again whenever it comes to the front, and with ⚙ › reload config.

### Now playing (optional, one-time grant)

Android only shares the list of playing media sessions with an app that's allowed to listen to notifications. ksar's listener is empty and ignores every notification. To allow it:

```sh
adb -s <tv-ip>:5555 shell cmd notification allow_listener io.github.mkyloa.ksar/.MediaListener
# undo: … cmd notification disallow_listener io.github.mkyloa.ksar/.MediaListener
```

### Continue watching (optional)

1. Add your Jellyfin server to the config: `"jellyfin": "http://<server>:8096"`.
2. On the TV, ⚙ › jellyfin › sign in with quick connect. It shows a code: approve it in Jellyfin (web, or Erg's settings) under your profile › Quick Connect. ksar only reads what you're watching. "sign out" ends the sign-in on the server too.

OK on a tile opens the item's page in Erg, where Resume is the first button. Without Erg it uses the official Jellyfin app, or whatever `jellyfin_app` names. If Quick Connect is turned off on your server, push `{"jellyfin_token": "…", "jellyfin_user_id": "…"}` as `setup.json` instead, the same way `push-token.sh` does.

### Recent apps (optional, one-time grant)

Without a grant the recent row lists the apps you opened from ksar. To include apps opened any other way (the remote's app buttons, casting…), let ksar read Android's usage stats:

```sh
adb -s <tv-ip>:5555 shell appops set io.github.mkyloa.ksar GET_USAGE_STATS allow
```

### Sleep timer (optional, one-time grant)

Android only lets an app put the TV to sleep as a "device admin". ksar's asks for one power only, "lock the screen": it can't wipe, read or change anything.

```sh
adb -s <tv-ip>:5555 shell dpm set-active-admin io.github.mkyloa.ksar/.SleepAdmin
```

Android won't uninstall an app that holds a device admin, and `adb` can't take one away again. To undo it, use ⚙ › sleep timer › give back the tv-sleep permission, before you uninstall ksar.

Without it the timer still runs the config's `sleep` list, for example a script that turns the TV off through Home Assistant. The alarms are inexact (exact ones need yet another permission), so the TV may sleep a minute or two after the time.

### Make it the home screen

```sh
adb -s <tv-ip>:5555 shell cmd role add-role-holder android.app.role.HOME io.github.mkyloa.ksar
```

To undo it, give the role back to your previous launcher. `cmd role get-role-holders android.app.role.HOME` shows which one holds it before you switch:

```sh
adb -s <tv-ip>:5555 shell cmd role add-role-holder android.app.role.HOME <previous.launcher.package>
```

On Google TV the remote's Home button keeps opening Google TV's own home even after this. ksar can take it over with an opt-in accessibility service, as other launchers do: it's told only when Google TV's own home screen comes to the front (nothing about other apps), then opens ksar instead. It reads nothing on screen, and long-pressing Home works as before. It's the one part of ksar that keeps running in the background. Switch it on in Android's settings › accessibility › ksar · Home button (⚙ › home button goes there), or over adb:

```sh
adb -s <tv-ip>:5555 shell settings put secure enabled_accessibility_services io.github.mkyloa.ksar/.HomeButton
adb -s <tv-ip>:5555 shell settings put secure accessibility_enabled 1
# careful: the first line replaces any other accessibility services you've switched on; the settings screen doesn't
```

The blunt alternative is disabling Google TV's home, which also loses what depends on it, such as the remote's app buttons:

```sh
adb -s <tv-ip>:5555 shell pm disable-user --user 0 com.google.android.apps.tv.launcherx
# undo: … pm enable com.google.android.apps.tv.launcherx
```

On TCL TVs, sideloaded apps may not be allowed to start at boot. If Home misbehaves after a reboot, run `cmd appops set io.github.mkyloa.ksar AUTO_START allow`.

## Remote

| Where | OK | Long-press OK (or Menu key) |
|---|---|---|
| now playing | back to the playing app | play / pause |
| light / switch | toggle | lights: brightness mode (`◀ 60% ▶`), then left/right moves it in 5% steps, with an extra stop at 1% before off. Up and Down walk through the light's tones, shown as a row of small blocks under the bar: its whites from warm to cool (`◀ 60% · 3000k ▶`), then twelve colours (`◀ 60% · blue ▶`), whichever of the two it can do. On a plain dimmer Up or Down ends it, like OK and Back. A light that only goes on and off has nothing to set, so long-press goes straight to moving it. Hold OK once more to **move** the tile with left/right. |
| thermostat | off / back on | left/right sets the target in the device's steps (`◀ 21.5° ▶`). The tile reads `20.3° → 21.5°`: the room now, then the target. |
| blind / cover | open / close | left/right sets the position in 10% steps |
| speaker (media player) | play / pause, or wake it | left/right sets the volume in 2% steps |
| continue watching / recently added | the item's page in Erg | open, refresh the list, hide the row |
| turn all off | every light and switch off; for 10 s after, OK turns them back on as they were (`undo all off`) | |
| lock | locks it. Unlocking is never one press: OK on a locked door only says "hold ok to unlock" | a menu with **move tile** first, then unlock (or lock) |
| door / window / motion sensor | nothing: it only shows `open`/`closed`, `detected`/`clear`, `wet`/`dry` | move the tile with left/right |
| scene / script / button | run (stops a running script) | move the tile with left/right |
| vacuum | start, or send it back to the dock while it's cleaning | move the tile with left/right |
| input | switch the TV to it | |
| favourite, or app in your own row | open | menu: move, remove, add to favourites, put in row, hide, app info. In **move** mode, left/right shifts the tile. |
| app | open | menu: add to favourites, put in row, hide, app info |
| ⚙ (top right) | settings in three sections: look (theme, wallpaper, app size, tiles, tile background, tile borders), home screen (favourites, alignment, rows, hidden apps, phone apps, at power-on) and system. Each line shows its current value; Back in a sub-menu returns to settings. | |

Back never leaves the home screen. Pressing Home while you're on it jumps back to the first favourite. The number keys jump to rows: 1–9 match the markers in the top bar, 0 goes to ⚙. Up and Down return to the tile you were last on in a row, not just the nearest one.

While a tile is being adjusted or moved, a line at the bottom of the screen says which keys do what. Menus wrap round: Up on the first line goes to the last, and a long menu fades out where there is more.

The page scrolls by sections: it stops with a heading at the top edge, never with a slice of a row under the top bar. In menus that pick one of several (theme, sizes, tiles), a dot marks the choice in use.

**New apps:** an app installed in the last three days wears a small `new` mark until you first open it from ksar.

**Your own rows:** "put in row" offers the rows you already have, then names for a new one: streaming, music, games, tools, kids, tv, plus any names listed under `categories` in the config. A row appears with its first app and disappears when its last app leaves. An app lives in one place: favourites, one row, or the apps grid.

**At power-on:** ⚙ › at power-on picks an app or HDMI input to open when the TV boots, or wakes with the home screen in front. It only works once ksar is the home screen, because Android doesn't let a background app open things.

**Icon packs:** sideload an icon-pack app (one made for Projectivy, or for phone launchers) and it appears under ⚙ › tiles. Wide art fills the tile like a banner; square icons sit above the app's name. Packs list apps by their phone names, so ksar also tries each TV app's phone twin (for example YouTube for YouTube TV). Apps the pack doesn't cover keep their own banner. Art with a see-through background keeps it, so the tile's own colour shows behind the logo.

**Your own icons:** long-press OK on an app or an input › change icon. Pick any picture from an installed icon pack (the ones named like the app come first), or an image file through a file manager on the TV. "back to default" undoes it. The picker lists every picture in the pack, including ones no app is mapped to (consoles, for example).

**Apps at the bottom:** ⚙ › apps on a short page › at the bottom. When the whole home screen fits without scrolling, the lights and now-playing rows stay at the top and the app rows (favourites, your rows, apps, inputs) sit at the bottom edge; the spare room goes between them. A page longer than the screen is unaffected.

**All apps:** ⚙ › all apps lists everything that can be opened on the TV, phone apps and hidden ones included. OK on an app: open, add to or remove from favourites, hide or show, app info, uninstall (Android asks to confirm). A phone app added to favourites stays visible even with "phone apps" off.

**Row order:** ⚙ › row order lists the sections of the home screen. OK picks one up, Up/Down carries it, OK puts it down.

**Lights row:** it is headed `lights` while it holds only lights, switches, scenes and scripts, and `devices` once a thermostat, blind, speaker, lock or sensor joins them (⚙ and the row lists use the same name). Before Home Assistant is connected, OK on the row's note shows the steps and this TV's address. ⚙ › lights lists the lights, switches, fans, scenes, scripts, buttons, vacuums, thermostats, covers, media players, locks and door, window, motion, leak and smoke sensors Home Assistant has, with their rooms; tick the ones you want. Once you pick on the TV, that list replaces the config's `rooms` ("back to the config's list" undoes it). Entities named in the config's `never` are not offered. Long-press moves a tile.

**Wallpaper:** ⚙ › wallpaper keeps a collection of pictures on the TV.

- **Find new…** lists two places to look. *Wallhaven*: top this month, newest, random, pictures close to your theme's accent colour, and topics (nature, space, minimal, pixel art… plus your own from the config's `wallpaper_topics`). *walls*: the folders of the dharmx/walls collection on GitHub (gruvbox, nord, minimal…); a folder named like your theme comes first. Only landscape pictures at least as large as the screen are listed (full HD is enough on a 4K one), and from Wallhaven only those it marks safe for work.
- **OK on a picture tries it on:** it is fetched, then shown as the wallpaper behind the real home screen, with a small sheet in the corner: *use it*, *add to the collection* (keep it for later) or *back to the pictures*. Back, or leaving the home screen, puts the old wallpaper back.
- **Collection** shows what you have, newest first, with `●` on the one in use. OK on a picture: use it, or delete it. The line in ⚙ › wallpaper says how many there are and how much room they take: the files are kept as they were downloaded, a few MB each.
- **Add a file from the tv…** copies an image into the collection through a file manager on the TV.
- **Change** picks another picture from the collection on its own: never, every day, or when the TV wakes.
- **Dim**, **the one from the config** and **no wallpaper** work as before: a theme-coloured veil, the config's `wallpaper`, or the plain theme colour.

While you look for pictures the TV talks to wallhaven.cc, or to raw.githubusercontent.com and images.weserv.nl (the image proxy that makes thumbnails for the walls collection, as its own gallery site uses), and to none of them otherwise. The pictures belong to their authors, not to ksar: it only fetches the ones you choose, for your own screen.

**Favourites per row:** ⚙ › favourites sets after how many favourites the row wraps onto a new line. By default it is one row that scrolls sideways.

**Tile background:** ⚙ › tile background sets how solid the app tiles are, from 100% down to none. Lower values let the wallpaper show through; at "none" a tile has no fill and no border until focused, so only the icon sits on the wallpaper.

A tile turns red with **failed** if Home Assistant rejects a command. It shows **no response** if the device hasn't changed within 6 s, which usually means the device is offline even though Home Assistant still shows its last state.

## Config

The keys, with comments (`config.example.json` is a plain starting point):

```jsonc
{
  "theme": "gruvbox",                     // default theme (as in Erg); the ⚙ picker on the TV overrides it
  "app_size": "medium",                   // small, medium or large (7, 6 or 5 per row); ⚙ › app size overrides it
  "favourites_per_row": 0,                // favourites wrap onto a new line after this many; 0 = one row that scrolls sideways
  "never": [],                            // entities ⚙ › lights must never offer, e.g. a script that shuts things down
  "tile_borders": "always",               // or "focused": only the selected tile has a border
  "text_size": "normal",                  // small, normal, large or extra large; ⚙ › text size overrides it
  "markers": true,                        // false hides the logo and the row numbers in the top-left corner
  "pin_apps": false,                      // true: when everything fits on one screen, the app rows sit at the bottom of it
  "align": "left",                        // or "centre": rows and their headings sit in the middle of the screen
  "tile_background": 100,                 // how solid the app tiles' own background is, 0–100; 0 = no fill or border, just the icon
  "tiles": "banners",                     // banners, icons, text or pack:<icon pack package>; ⚙ › tiles overrides it
  "phone_apps": false,                    // also list apps without a TV launcher entry; ⚙ › phone apps overrides it
  "categories": ["anime", "work"],        // extra names offered by "put in row"
  "apps": {                               // per app: your own name and/or banner (a Home Assistant path or a URL)
    "org.jellyfin.androidtv": { "name": "films", "banner": "/local/ksar/films.png" } },
  "favorites": ["org.jellyfin.androidtv"], // only seeds the first run; reorder on the TV afterwards
  "rooms": [                              // Home Assistant tiles: light, switch, fan, input_boolean, scene, script,
    { "name": "living room", "lights": [  // button, vacuum, climate, cover, media_player, lock,
                                          // binary_sensor and sensor entities
      { "id": "light.living_room_ceiling", "name": "ceiling" } ] } ],
  "status": [                             // top bar: a sensor (value + unit) or weather (temperature + state)
    { "id": "sensor.living_room_temperature", "name": "inside" },
    { "id": "weather.forecast_home", "name": "out" } ],
  "jellyfin": "http://jellyfin.local:8096", // continue watching; sign in on the TV with ⚙ › jellyfin
  "jellyfin_app": "",                     // what its tiles open: Erg by default, then the official Jellyfin app
  "sleep": ["script.goodnight"],          // the sleep timer: scenes/scripts run, buttons press, covers close, locks lock, speakers pause, the rest turns off
  "network": true,                        // false hides the network mark in the top bar
  "updates": true,                        // false: no daily look for a new release (⚙ › update can still check)
  "inputs": true,                         // HDMI row
  "now_playing": true,                    // needs the one-time grant above
  "wallpaper": "",                        // e.g. "/local/ksar/wall.jpg" (on Home Assistant) or any URL
  "wallpaper_dim": 0.78,                  // theme-coloured veil over the wallpaper, 0..1
  "wallpaper_topics": ["studio ghibli"]   // your own topics for ⚙ › wallpaper › find new › topics, listed first
}
```

Banners are fetched once and kept. After replacing an image under the same name, use ⚙ › reload config to fetch it again. A 16:9 image fits best, such as 320×180.

Leave anything destructive out of `rooms`, such as a "shut everything down" script. One press of OK runs it.

## Back up your settings

Favourites, rows, hidden apps and the look live on the TV. ⚙ › backup saves them to the TV's Downloads folder, where they outlive uninstalling ksar, and restores a backup through a file picker. Many TVs ship without one: install a file manager such as Material Files first.

ksar also keeps a copy in a file that follows every change, and `tools/settings.sh` saves it to your computer or puts it back over adb:

```sh
./tools/settings.sh <tv-ip>:5555 save            # -> ksar-settings.json
./tools/settings.sh <tv-ip>:5555 restore
```

The Home Assistant token is never in that file. Push it again with `push-token.sh`.

Wallpapers are in the backup as a list of where they came from, not as pictures: after a restore ksar fetches them again, which takes a moment. A picture added from a file on the TV has no address to fetch it from, so it isn't restored.

## Build

You need JDK 17 and the Android SDK. `build.sh` expects build-tools 36.0.0 and the android-37 platform; for other versions, change the two paths at the top of the script. There's no Gradle.

```sh
ANDROID_SDK_ROOT=… JAVA_HOME=… ./build.sh      # -> build/ksar.apk
```

`build.sh` runs `aapt2`, `javac`, `d8`, `zipalign` and `apksigner` directly. If you don't have a key, it creates a local one with a throwaway password, which is fine for your own TV. For APKs you hand to other people, sign with your own key: `KEYSTORE=… KEYSTORE_PASS=… ./build.sh`.

`python3 tools/themes.py` regenerates `assets/themes.json` from Omarchy's repository. It needs the `gh` CLI.

### Code

| File | What |
|---|---|
| `HomeActivity.java` | the whole UI: rows, tiles, keys, sheets, now playing, inputs, wallpaper |
| `Ha.java` | a ~400-line Home Assistant websocket client: auth, `subscribe_entities`, `call_service`, ping |
| `Jellyfin.java` | continue watching, next up and recently added, read-only, plus Quick Connect sign-in |
| `Updater.java` | updates: the latest GitHub release, checked (same package, key, newer) and handed to Android's installer |
| `SleepReceiver.java`, `SleepAdmin.java` | the sleep timer's two alarms, and the one-policy device admin that lets it put the TV to sleep |
| `Apps.java` | the app list, banners and icons cached as raw pixels and drawn as hardware bitmaps, icon packs |
| `Theme.java` | the Omarchy palettes |
| `Walls.java` | wallpapers: Wallhaven's search, the walls collection's list, the collection on the TV, and when it changes |
| `MediaListener.java` | the empty notification listener behind "now playing" |

## Checks

`./tools/test.sh` runs the plain-JVM checks of the pure logic (no device). `./tools/smoke.sh [adb serial]` installs `build/ksar.apk` on a device or emulator, presses through ⚙, the rows, the number keys and an app's menu, and fails if ksar crashes; it leaves `build/smoke.png`. CI runs both on every push and pull request, the smoke test on a Google TV 14 emulator (Android TV 14, as on a TCL C7K).

`tools/mock_ha.py` is a fake Home Assistant and Jellyfin, with made-up lights, a thermostat, blinds, a lock, a door sensor and films, for trying everything in an emulator without touching real devices. It also stands in for the wallpaper sources, with generated pictures. Its first lines say how to point ksar at it.

## Releases

Every push to `main` runs `.github/workflows/release.yml`: [semantic-release](https://semantic-release.gitbook.io) reads the commit messages since the last release and, if any count, builds, signs and publishes a release with `ksar.apk`. Write commit messages as [conventional commits](https://www.conventionalcommits.org): `feat: …` makes a minor release, `fix: …` a patch, a `BREAKING CHANGE:` footer a major one, and `docs:`, `ci:`, `chore:` and the like make none.

The workflow needs two repository secrets: `KEYSTORE_BASE64` (the release keystore, base64-encoded, key alias `ksar`) and `KEYSTORE_PASS` (its password). Keep a copy of both: without that exact key, releases can't update installed copies.

## Licence

MIT, see [LICENSE](LICENSE). The theme colours come from Omarchy (MIT) and the font is JetBrains Mono (SIL OFL 1.1). See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). ksar is not affiliated with Omarchy, Wallhaven or dharmx/walls, and ships none of their pictures.
