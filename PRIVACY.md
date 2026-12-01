# Privacy Notice — Frame

Frame uses **Firebase** (Crashlytics, Performance Monitoring, and Analytics) to find crashes, out-of-memory kills, and slow frames across Android TV devices.

## What is collected

- **Crashes & ANRs:** Crash stack traces, ANR reports, and previous process exit reasons (`ApplicationExitInfo`: reason, timestamp, PSS/RSS).
- **Performance:** App start, slow/frozen frames per screen, wake/home/trailer/prep-queue timings, and memory trim levels.
- **Usage:** Screen views (`home`, `dock`, `channel`, `search`, `drawer`, `settings`, `cinema`, `screensaver`), feature usage (trailer opened, cast panel, search, voice search, app launched by platform id only), setup choices (selected platform ids, interface language, Trakt connected yes/no), and device facts (model, Android version, RAM class, region).

## What is never collected

Frame **never** collects:
- Titles, TMDB ids, or anything about what you watch or search for
- Watch Next or Android TV channel records
- Trakt watch history, watchlist items, or usernames
- Search text or voice search transcripts
- Account ids, Advertising ID (`ADID`), ad personalisation signals, or IP-derived precise location

## Consent & Opt-out

- Telemetry is **off** until you tap **Accept** on the **Data** step during setup (or on first launch after updating).
- Using Frame requires accepting this notice. If you tap **Decline**, Frame lets you uninstall Frame directly if another home screen is available, or points you to the restore guide if the setup script disabled the stock launcher.
- Builds compiled without `app/google-services.json` (such as contributor debug builds) do not initialize Firebase and send nothing.
