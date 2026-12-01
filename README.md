# Frame

https://github.com/user-attachments/assets/82d0e186-049e-41bd-8577-e88ce52ab366

[![Download](https://img.shields.io/github/v/release/baris-onvural/frame?label=download&color=185FA5)](https://github.com/baris-onvural/frame/releases/latest) [![Sponsor](https://img.shields.io/badge/sponsor-GitHub%20Sponsors-db61a2?logo=githubsponsors&logoColor=white)](https://github.com/sponsors/baris-onvural)

A calm, cinematic launcher and system screensaver for Android TV / Google TV.

Frame replaces the crowded tile grid with a single full-screen frame at a time: black-and-white stills develop into color when you pause on them, your apps' **Continue watching** and channels live on one reel, and idle time turns the screen into a burn-in-safe cinema mode.

---

## Features

- **Now & App Channels:** Merges device **Watch Next** records, per-app Android TV channels, regional streaming availability (TMDB / JustWatch), and optional **Trakt** watch history/watchlist.
- **Dock & App Drawer:** Optical-weight-balanced platform logos in the dock, instant app drawer (including sideloaded non-Leanback apps), long-press to reorder, move between dock and drawer, or hide apps (`System › Frame › Hidden apps` to restore).
- **Search & Cast/Crew:** Instant search across your selected platforms (and beyond), voice search support, cast/director filmographies, and inline trailers.
- **Cinema Mode & System Screensaver:** After 30 seconds idle (or as the Android `DreamService` system screensaver), Frame enters full-screen cinema mode with invisible ±32 px burn-in drift at every cut and a 60-minute rest cycle.
- **Wake Intro:** When the TV wakes from standby, Frame comes to the front with its 24 fps opening reel (unless a Cast/HDMI handoff is active).
- **Languages:** English (`en`) and Turkish (`tr`) interface; independent settings for interface, title, logo, and summary languages (`System › Frame › Languages`).
- **Regions supported in 1.0:** Türkiye (`TR`), United States (`US`), United Kingdom (`GB`), and Germany (`DE`). The region follows the TV's system locale.

---

## Installation

Frame is distributed as a signed APK + optional ADB setup script (no Play Store, no payments). Prebuilt release APKs carry a bundled TMDB API key so you can use Frame immediately without registering your own key, and share crash, performance, and platform/feature usage telemetry via Firebase after you accept the Data notice ([privacy notice](PRIVACY.md)).

> **Quick try (no PC, ~2 minutes):** Download `frame-1.0.0.apk` from [Releases](https://github.com/baris-onvural/frame/releases/latest) onto your TV (e.g. with **Downloader** or **Send Files to TV**), open Frame, and enable **System › Frame › Home button** ([Option B](#option-b--home-button-without-adb-accessibility-service)). If you decide to keep it, run [Option A](#option-a--full-setup-with-adb-recommended) once to unlock Watch Next channels, wake intro, and the system screensaver.

### Option A — Full setup with ADB (recommended)

ADB is needed once so Frame can read Android TV channels (`READ_TV_LISTINGS`), take over the **Home** button cleanly from the stock Google TV launcher, enable seamless wake detection (`PACKAGE_USAGE_STATS`), and register as the system screensaver.

#### 1. Enable ADB on your TV
1. Open **Settings › System › About** and click **Android TV OS build** 7 times to enable Developer options.
2. Open **Settings › System › Developer options** and enable **USB debugging** / **Network debugging**.
3. Note your TV's IP address (**Settings › Network & Internet**).

#### 2. Run the setup script

Download `frame-1.0.0.apk` (or build from source) and run the setup script from this repository:

**Windows (PowerShell):**
```powershell
.\scripts\setup-tv.ps1 -Target <TV_IP> -ApkPath path\to\frame-1.0.0.apk
```

**macOS / Linux (Bash):**
```bash
./scripts/setup-tv.sh <TV_IP> path/to/frame-1.0.0.apk
```

What the script does:
1. Installs the APK (`adb install -r`).
2. Grants `android.permission.READ_TV_LISTINGS` (Watch Next & app channels) and `PACKAGE_USAGE_STATS` / `SYSTEM_ALERT_WINDOW` (TV wake detection & seamless wake cover).
3. Disables the stock Google TV launcher (`com.google.android.apps.tv.launcherx`) and setup interceptor (`com.google.android.tungsten.setupwraith`) for user `0` so the **Home** button opens Frame.
4. Sets Frame (`app.frame.launcher/.ui.screensaver.FrameDreamService`) as the system screensaver while preserving your previous screensaver settings.
5. Optionally offers reversible package cleanup from `scripts/tv-cleanup.txt` (`-Yes` / `--yes` accepts defaults; `-SkipCleanup` / `--skip-cleanup` skips this prompt).

> **Note:** If you uninstall and reinstall Frame, Android clears the ADB-granted permissions (`READ_TV_LISTINGS`, `PACKAGE_USAGE_STATS`, `SYSTEM_ALERT_WINDOW`). Re-run `setup-tv` after reinstalling.

#### Restoring the stock launcher

Nothing is deleted. To re-enable the stock Google TV home screen, restore your previous screensaver, and re-enable any disabled packages (recommended before a factory reset or major system update):

**Windows:**
```powershell
.\scripts\setup-tv.ps1 -Target <TV_IP> -Restore
```

**macOS / Linux:**
```bash
./scripts/setup-tv.sh --restore <TV_IP>
```

#### Per-vendor Home button notes
- **TCL Google TV (e.g. TCL 65C635):** Disabling `launcherx` alone is not enough because `com.google.android.tungsten.setupwraith` intercepts the Home button. The setup script disables both; Google Assistant / voice button continues to work. System OTA updates may re-enable them—simply re-run the setup script if that happens.
- **Other Google TV / Android TV devices (Sony, Chromecast with Google TV, Nvidia Shield, Xiaomi, etc.):** Standard `launcherx` (or `com.google.android.tvlauncher` on Android TV Home devices) handles the Home button. If your device uses `com.google.android.tvlauncher`, disable it with:
  ```bash
  adb shell pm disable-user --user 0 com.google.android.tvlauncher
  ```

### Option B — Home button without ADB (Accessibility Service)

If you cannot or prefer not to use ADB to disable the stock launcher, sideload `frame-1.0.0.apk` directly on your TV, open Frame, and enable the built-in Accessibility Service:

1. In Frame, go to **System › Frame › Home button** (this row appears automatically whenever Frame is neither the default launcher nor enabled in Accessibility) — or open **Android Settings › System › Accessibility**.
2. Enable **Frame (Home button)**.

Pressing **Home** on your remote will now return to Frame without disabling the stock launcher. *(Note: without ADB, `READ_TV_LISTINGS` for Watch Next / app channels, `PACKAGE_USAGE_STATS` for wake intro, and setting Frame as the system screensaver are not granted automatically.)*

---

## Building from Source

Requirements: **JDK 17** and **Android SDK** (API 37 compileSdk, minSdk 30).

1. Clone the repository and create `local.properties` in the project root:
   ```properties
   sdk.dir=/path/to/Android/Sdk
   # Used for debug builds
   TMDB_API_KEY=your_tmdb_v3_api_key
   # Required for release builds (separate from debug key)
   RELEASE_TMDB_API_KEY=your_release_tmdb_v3_api_key
   # Optional: Trakt device-code login (no client secret needed; release builds never include one)
   TRAKT_CLIENT_ID=your_trakt_client_id
   ```
   - You can obtain a free TMDB API key at [themoviedb.org/settings/api](https://www.themoviedb.org/settings/api).
   - For debug builds, if `TMDB_API_KEY` is omitted, Frame still builds and runs using only local Android TV data (Watch Next + installed app channels).
   - Published release APKs built by the maintainer carry a bundled TMDB API key (`RELEASE_TMDB_API_KEY`).
2. Build and run unit tests:
   ```bash
   ./gradlew testDebugUnitTest assembleDebug
   ```
3. Release builds (`./gradlew assembleRelease`) require both `RELEASE_TMDB_API_KEY` in `local.properties` and a release signing keystore configured in `~/.android/frame-signing/keystore.properties` (or `RELEASE_STORE_FILE` / `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD` in `local.properties`). Release builds refuse to fall back to debug signing.

---

## What Was Tested for 1.0

### Confirmed devices

| Device | OS | Region | Setup | Notes |
|---|---|---|---|---|
| **TCL 65C635** | Android 11 (Google TV, 2 GB RAM, 32-bit `armeabi-v7a`) | `TR` | ADB (`setup-tv`) | Daily driver, full verification (1920 × 1080 @ 60 Hz) |

*Tested Frame on another TV or streaming box? Open a [Device compatibility report](https://github.com/baris-onvural/frame/issues/new?template=device-report.yml) to get your device added here.*

- **Regions:** Provider catalogs, package mappings, and bundled logos verified on real hardware for **Türkiye (`TR`)**, and supported from TMDB + Android TV manifest data for **United States (`US`)**, **United Kingdom (`GB`)**, and **Germany (`DE`)**.
- **Unconfirmed Android TV package names (`tvBuildUnconfirmed`):** The 23 regional apps below in `app/src/main/assets/provider_map.json` could not be installed and verified on a physical TV outside Türkiye. If any of these apps is installed on your TV in `US`, `GB`, or `DE` and Frame does not match its package name, please open an issue with the output of `adb shell pm list packages`:
  - **US:** Paramount+ (`com.cbs.ott`), Peacock (`com.peacocktv.peacockandroid`), Crunchyroll (`com.crunchyroll.crunchyroid`), fuboTV (`com.fubo.firetv.screen`), Philo (`com.philo.philo.google`), AMC+ (`com.amcplus.amcfullepisodes`), The CW (`com.cw.fullepisodes.android`), Kanopy (`com.kanopy`), Hoopla (`com.hoopladigital.android`), Criterion Channel (`com.criterionchannel`), PBS (`com.pbs.video`), CuriosityStream (`com.curiosity.curiositystream`), Tubi (`com.tubitv`).
  - **GB:** Channel 4 (`com.channel4.ondemand`), Sky Go (`com.bskyb.skygo`), BBC iPlayer (`bbc.iplayer.android`), ITVX (`air.ITVMobilePlayer`), U (`uk.co.uktv.dave`), Hayu (`com.upst.hayu`), 5 (`com.channel5.my5`).
  - **DE:** Sky Go (`de.sky.bw`), Joyn (`de.prosiebensat1digital.seventv`), WOW (`de.sky.online`), RTL+ (`de.rtli.tvnow`).
- **Automated unit test suite:** 70+ JVM unit test classes (360+ tests) covering catalog assembly, region/provider rules, language fallbacks, optical logo balancing, burn-in drift, wake/screensaver state machines, Home override rules, and update checks.

---

## Support

Frame is free and always will be. If it made your TV nicer to come home to, you can support its development through [GitHub Sponsors](https://github.com/sponsors/baris-onvural). A star on this repository helps too.

[![Sponsor](https://img.shields.io/badge/sponsor-GitHub%20Sponsors-db61a2?logo=githubsponsors&logoColor=white)](https://github.com/sponsors/baris-onvural)

---

## Attribution & License

- **Content metadata & artwork:** This product uses the TMDB API but is not endorsed or certified by TMDB.
- **Streaming availability data:** Provided by **JustWatch** via TMDB.
- **Platform logos:** Bundled streaming platform logos in `app/src/main/assets/platform_logos/` are trademarks of their respective owners, excluded from the GPL-3.0 license, and listed in [NOTICE](NOTICE) (nominative use only).
- **Fonts:** [Archivo](licenses/OFL-Archivo.txt), [Instrument Sans](licenses/OFL-Instrument-Sans.txt), and [IBM Plex Mono](licenses/OFL-IBM-Plex-Mono.txt) under the SIL Open Font License 1.1.
- **Code:** Licensed under the [GNU General Public License v3.0](LICENSE) (GPL-3.0). The **Frame** name and brand mark remain with the author.
