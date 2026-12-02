# Monthbird behavior spec
> Generated from `docs/features.json` — do not edit by hand. Acceptance criteria are written for both humans and agents; change the catalog and rerun `python tools/gen_manual.py`.
Platforms list the minimum API and input model per surface. A criterion is met only when it holds on every listed platform.
## month_view — Month wall calendar
Surface: wall · Tier: free · Status: live · Platforms: wall: API 23+ (touch)
Code: `ui/MonthGridView.kt`, `ui/CalendarScreen.kt`
Protocol: —

### Acceptance

- [ ] Renders exactly 7 columns; a 5-week month is vertically centred, a 6-week month fills the grid.
- [ ] Each day shows up to 3 feed-colour dots; additional sources collapse into a +N badge.
- [ ] Today is drawn with an accent ring; the selected day uses a soft filled circle, never a full-cell block.
- [ ] Tapping a cell selects that date and updates the day agenda; the grid exposes one TalkBack button per day with the localized full date and event count.
- [ ] Swiping horizontally moves one month and keeps the same day-of-month, clamped to the target month length (never jumps to the 1st).
- [ ] A month change while the stored selection is outside the visible month leaves no selected cell (selectedDayOfMonth = -1).

### Test anchors

- `manual: 2560x1600 and 1080x1920 - 5/6-row months, dot overflow, tap selection, swipe keeps day-of-month, TalkBack day buttons`

## feeds — Calendar subscriptions (ICS)
Surface: wall · Tier: free · Status: live · Platforms: wall: API 23+ (touch); controller: API 23+ (touch)
Code: `data/IcsRepository.kt`, `ui/FeedsScreen.kt`
Protocol: `feeds`

### Acceptance

- [ ] Adding a trimmed ICS URL appends one subscription and survives process restart; adding the same URL again is a no-op.
- [ ] Every subscription keeps a stable colour index; deleting one feed leaves other feeds' colours and events unchanged.
- [ ] A fetch failure shows a per-feed error line and keeps the last cached events visible.
- [ ] The feed list is reported by GET /status and POST /feeds replaces it through the same SettingsStore path used by the UI.
- [ ] Subscriptions can be added and removed from both the wall settings and the phone controller.

### Test anchors

- `core/src/test/kotlin/io/github/monthbirdapp/monthbird/IcsParserTest.kt`
- `core/src/test/kotlin/io/github/monthbirdapp/monthbird/VectorTest.kt`
- `manual: add/remove over LAN and confirm GET /status + revision bump`

## screensaver — Photo screensaver
Surface: wall · Tier: free · Status: live · Platforms: wall: API 23+ (touch)
Code: `ui/ScreensaverScreen.kt`, `data/SettingsStore.kt`
Protocol: `screensaver`, `screensaver_interval_s`, `screensaver_idle_min`, `screensaver_mode`, `screensaver_photos`

### Acceptance

- [ ] The screensaver activates only after the configured idle minutes (1/3/5/10/15); any touch resets the idle timer.
- [ ] With photos, the slideshow advances every configured interval (30s-30min) in sequence or shuffle order with a crossfade.
- [ ] With no photos, an empty-state hint is shown instead of a blank screen.
- [ ] Tapping exits the screensaver and returns to the calendar; the feature stays enabled for the next idle period.
- [ ] Clock, date, weather (only when a city is set) and the latest note are shown over a scrim.
- [ ] Photos, interval, order and idle timeout persist while the feature is off and are reused when it is re-enabled.

### Test anchors

- `manual: idle -> enter -> tap -> exit -> re-enter; config survives disable/enable; no-photo hint`

## Not yet specified

27 features still need acceptance criteria. Add `acceptance`, `platforms` and `tests` to the catalog.

`week_view`, `view_switch`, `swipe_nav`, `status_bar`, `auto_refresh`, `sync_errors`, `event_detail`, `reminders`, `skins`, `display_language`, `display_size`, `privacy_policy`, `feedback`, `about_help`, `weather`, `message_board`, `pairing`, `brightness_keepscreen`, `wizard`, `role_switch`, `i18n`, `crash_log`, `controller_discovery`, `controller_remote_settings`, `controller_feeds`, `controller_connection`, `mirror_sync`
