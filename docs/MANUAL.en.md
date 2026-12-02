# Monthbird User Manual
> Generated from `docs/features.json` — do not edit by hand. Change the catalog and run `python tools/gen_manual.py`.
## Wall calendar (tablet)
### Month wall calendar  
`Free`
The whole month fills the screen; up to three feed-colour dots per day tell subscriptions apart. Today and the selected day are highlighted.
### Week view  
`Free`
Seven columns show the week's events with per-feed colour dots. Tap an event to open details.
### Month/week toggle  
`Free`
Switch between month and week from the status bar; a stale-check refresh runs on switch. The phone controller can switch remotely.
### Swipe and paging  
`Free`
Swipe the month grid or drag the week columns; the arrows beside the title and Today jump around too.
### Custom status bar  
`Free`
Always on top: date and live time (timezone and 12/24h aware), weather temperature, refresh, month/week toggle and Settings. Nothing else clutters the calendar.
### Calendar subscriptions (ICS)  
`Free`
Paste a read-only ICS subscription link in Settings. Multiple calendars are supported; each feed keeps a stable colour and removing one leaves the others intact.
### Automatic and manual refresh  
`Free`
Feeds sync every six hours in the background; the status-bar button, Settings and the controller force a refresh anytime. Switching views, leaving the screensaver and returning to the wall also re-check stale feeds.
### Sync problem hints  
`Free`
If a feed fails (expired link, not an ICS file, network down) the reason appears under that feed in Settings and a banner says cached events are being shown.
### Event details  
`Free`
Tapping an event opens a sheet with time range (timezone and 12/24h aware), location, notes and reminder settings.
### Reminders and notifications  
`Free`
Multiple VALARM remembrances per event (1 minute to 7 days ahead) fire high-priority notifications that open the app; the feature can be toggled in Settings or from the controller.
### Skins and light/dark  
`Free`
Classic and Mono skins follow the system light/dark mode and restyle the calendar grid along with every screen.
### Display and language  
`Free`
One place for font size (4 steps), UI language, 12/24-hour clock, week start, temperature unit and timezone — applied consistently across the calendar, status bar and screensaver.
### Display size  
`Free`
Pick a UI resolution the way an OS does: only modes matching the panel's aspect ratio are offered, and the whole layout scales together. Font size stays a separate setting.
### Privacy policy  
`Free`
The full policy ships in the app: local-first with no account or ads, explaining item by item what leaves the device (feeds, weather, LAN control, photos, reminders, crash reports, feedback mail).
### Feedback  
`Free`
Email feedback opens a draft with diagnostics (version, device, role, feed count, last sync, display settings) and no calendar content; without a mail app it copies the diagnostics instead.
### About and help  
`Free`
Settings includes four help answers (adding a calendar, missing events, connecting a phone, using it as a wall display), the app version and open-source licenses.
### Photo screensaver  
`Free`
After the idle timeout (1/3/5/10/15 min) photos take over with a large clock, date, weather and the latest note. Photos, interval (30s–30min) and order (sequence/shuffle) are configured while the screensaver is on and reused when re-enabled. Tap to exit or open Settings.
### Weather  
`Free`
Pick a city in Settings and the status bar plus screensaver show current weather and today's range (Open-Meteo, free, no key), refreshed every 30 minutes.
### Message board  
`Free`
The phone controller sends a short note to the wall (or write it directly in wall Settings). The newest note shows on the screensaver; the wall keeps the latest 20.
### QR pairing  
`Free`
Wall Settings shows the local IP and a pairing QR code; the phone binds by scanning it — no IP typing.
### Keep awake and brightness  
`Free`
Keep the screen awake and set app brightness from 10% to 100% without touching system brightness; both are remotely adjustable.
### First-run wizard  
`Free`
First wall launch walks through adding the first feed (skippable) and requests notification permission so reminders work immediately.
### Two-role switch  
`Free`
One app serves as wall calendar or phone controller; choose on first launch and switch anytime from either side.
### Chinese / English  
`Free`
Fully bilingual UI (112+ strings) following the system or a per-app choice; dates and weekday names follow the language.
### Local crash log  
`Free`
Unexpected exits are logged locally (last 5 kept); Settings shows the latest summary with copy and dismiss. Nothing is uploaded.
## Phone controller
### Privacy policy  
`Free`
The full policy ships in the app: local-first with no account or ads, explaining item by item what leaves the device (feeds, weather, LAN control, photos, reminders, crash reports, feedback mail).
### Feedback  
`Free`
Email feedback opens a draft with diagnostics (version, device, role, feed count, last sync, display settings) and no calendar content; without a mail app it copies the diagnostics instead.
### About and help  
`Free`
Settings includes four help answers (adding a calendar, missing events, connecting a phone, using it as a wall display), the app version and open-source licenses.
### Discovery and binding  
`Free`
Auto-discovers wall units on the LAN; bind via QR scan or manual IP. Bound devices persist and can be switched or removed.
### Remote settings  
`Free`
From the phone adjust keep-awake, brightness, reminders, view mode, screensaver (toggle/idle/interval/order) and display settings (font, language, clock, week start, unit, timezone); changes apply immediately and read back.
### Remote feeds and refresh  
`Free`
See the wall's feeds, add or remove subscription links, and force a refresh.
### Connection state and offline guard  
`Free`
The header shows Connected/Offline; while offline any change fails fast with a clear prompt instead of a doomed request, plus a one-tap reconnect.
## Planned and Pro
### Mirror sync (child displays)  
`Pro · Planned`
Extra wall panels join as child displays of one calendar group, synced from the primary unit (planned for Pro; not in the current version).
## Appendix: features and code
| Feature | Tier | Code | Protocol |
|---|---|---|---|
| Month wall calendar | Free | `ui/MonthGridView.kt`, `ui/CalendarScreen.kt` | — |
| Week view | Free | `ui/WeekView.kt` | `view_mode` |
| Month/week toggle | Free | `ui/WallStatusBar.kt`, `ui/MonthbirdViewModel.kt` | `view_mode` |
| Swipe and paging | Free | `ui/MonthGridView.kt`, `ui/WeekView.kt`, `ui/CalendarScreen.kt` | — |
| Custom status bar | Free | `ui/WallStatusBar.kt`, `ui/InfoWidgets.kt` | — |
| Calendar subscriptions (ICS) | Free | `data/IcsRepository.kt`, `ui/FeedsScreen.kt` | `feeds` |
| Automatic and manual refresh | Free | `data/RefreshWorker.kt`, `ui/MonthbirdViewModel.kt`, `lan/ControlServer.kt` | `refresh` |
| Sync problem hints | Free | `data/IcsRepository.kt`, `ui/FeedsScreen.kt` | — |
| Event details | Free | `ui/CalendarScreen.kt` | — |
| Reminders and notifications | Free | `data/ReminderScheduler.kt` | `reminders_enabled` |
| Skins and light/dark | Free | `ui/theme/DesignSystem.kt`, `ui/theme/Theme.kt` | `skin` |
| Display and language | Free | `data/Localization.kt`, `ui/DisplaySettings.kt` | `display` |
| Display size | Free | `data/DisplayScale.kt`, `ui/DisplaySettings.kt`, `ui/theme/Theme.kt` | `ui_scale` |
| Privacy policy | Free | `ui/AboutSettings.kt`, `res/raw/privacy.txt`, `res/raw-zh/privacy.txt` | — |
| Feedback | Free | `ui/AboutSettings.kt` | — |
| About and help | Free | `ui/AboutSettings.kt`, `res/drawable/ic_launcher_foreground.xml` | — |
| Photo screensaver | Free | `ui/ScreensaverScreen.kt`, `data/SettingsStore.kt` | `screensaver`, `screensaver_interval_s`, `screensaver_idle_min`, `screensaver_mode`, `screensaver_photos` |
| Weather | Free | `data/WeatherStore.kt`, `ui/ExtrasSettings.kt` | — |
| Message board | Free | `data/SettingsStore.kt`, `ui/ExtrasSettings.kt`, `lan/ControlServer.kt` | `message` |
| QR pairing | Free | `control/Pairing.kt`, `MainActivity.kt` | — |
| Keep awake and brightness | Free | `MainActivity.kt`, `ui/FeedsScreen.kt` | `keep_screen_on`, `brightness` |
| First-run wizard | Free | `MainActivity.kt` | — |
| Two-role switch | Free | `MonthbirdApp.kt`, `MainActivity.kt`, `control/ControlScreen.kt` | — |
| Chinese / English | Free | `res/values/strings.xml`, `res/values-zh/strings.xml` | `language` |
| Local crash log | Free | `data/CrashReporter.kt`, `ui/DisplaySettings.kt` | — |
| Discovery and binding | Free | `control/ControlViewModel.kt`, `control/ControlScreen.kt` | `status` |
| Remote settings | Free | `control/ControlScreen.kt`, `lan/ControlServer.kt` | `settings`, `display`, `screensaver` |
| Remote feeds and refresh | Free | `control/ControlScreen.kt`, `control/ControlViewModel.kt` | `feeds`, `refresh` |
| Connection state and offline guard | Free | `control/ControlViewModel.kt`, `control/ControlScreen.kt` | — |
| Mirror sync (child displays) | Pro | — | — |
