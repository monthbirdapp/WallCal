package com.monthbird.app.hub.settings

/**
 * Every wall setting, described once.
 *
 * This table exists because adding a setting used to mean ten hand-written edits
 * across three modules — key, Flow, setter, store override, interface member,
 * headless store, proto field, route branch, status projection, controller
 * field — and the two stores had already drifted: Android persisted
 * `ss_interval_s` / `ss_idle_min` while the headless hub used `ss_interval` /
 * `ss_idle`, so a setting written through one host read back as its default on
 * the other. Nothing caught it, because nothing compared them.
 *
 * With this table a setting is: one row here, one field in the proto, one
 * control in the UI. Validation lives in the row, so the Android wall and a
 * headless JVM hub reject exactly the same values — which is what lets a
 * controller trust its own writes.
 *
 * Values are stored as strings in every backend. That looks primitive and is
 * deliberate: Android's DataStore already stores primitives natively and the
 * headless hub stores JSON, so a single string encoding is the one shape both
 * can round-trip without a converter per type per backend. Typed accessors are
 * generated from [type] at the call site, not stored separately.
 */
object SettingsCatalog {

    /** How a value is decoded, and therefore which parser validates it. */
    enum class Type { BOOL, INT, STRING, ENUM }

    /** Which request message carries the write. */
    enum class Scope {
        /** `DesiredSettings` — wall behaviour. */
        SETTINGS,

        /** `DesiredDisplay` — how the calendar is drawn and formatted. */
        DISPLAY,
    }

    /**
     * One setting.
     *
     * @param id      the stable storage key, identical on every backend. Also
     *                the name a controller uses in /status.
     * @param type    how consumers decode [default]
     * @param default the value before anyone writes one. Must parse under [type]
     *                and must pass this row's own validation — asserted by test,
     *                because a default that its own validator rejects makes the
     *                setting unwritable and only shows up as a confusing 400.
     * @param range   inclusive bounds for [Type.INT]. Null means unrestricted.
     * @param allowed the closed set for [Type.ENUM] and for whitelisted strings.
     *                Empty means any string.
     * @param reported whether the wall reports it in `/status`. False for values
     *                that are host-private (a cached month is not a setting a
     *                controller may write, but it is still persisted through the
     *                same path).
     * @param writable whether a controller may set it. Persistence and
     *                control are different questions: state memory is written by
     *                the wall alone, yet still needs a key, a default and a
     *                backend.
     * @param check   an extra predicate for values that are not expressible as a
     *                range or a set (a timezone id, a ratio, a packed record).
     *                Returns true when the value is acceptable.
     */
    /**
     * Who a setting belongs to (PERSONAL_HOME §3.1): the settings page's
     * top-level sections are generated from this, not from hand-written
     * grouping code. HUB = a fact about the household, SCREEN = per-panel,
     * DEVICE = private to this machine (never travels the protocol),
     * ACCOUNT = follows the person (arrives with the account batch).
     */
    enum class Attribution { HUB, SCREEN, DEVICE, ACCOUNT }

    data class Def(
        val id: String,
        val type: Type,
        val default: String,
        val scope: Scope = Scope.SETTINGS,
        /** Which experimental feature owns this setting, if any (§3.1.1). */
        val feature: String? = null,
        val attribution: Attribution = Attribution.HUB,
        val range: IntRange? = null,
        val allowed: Set<String> = emptySet(),
        val reported: Boolean = true,
        val writable: Boolean = true,
        val check: ((String) -> Boolean)? = null,
    ) {
        /** True when [raw] may be stored. One rule, used by every backend. */
        fun accepts(raw: String): Boolean = when (type) {
            Type.BOOL -> raw == "true" || raw == "false"
            Type.INT -> raw.toIntOrNull()?.let { range?.contains(it) ?: true } ?: false
            Type.ENUM, Type.STRING ->
                (allowed.isEmpty() || raw in allowed) && (check?.invoke(raw) ?: true)
        }

        /**
         * Why [raw] was refused, phrased for a controller's log.
         *
         * Says what the rule was rather than "invalid", because the caller is a
         * phone developer reading a 400 body, not an end user.
         */
        fun explain(raw: String): String = when (type) {
            Type.BOOL -> "$id must be \"true\" or \"false\""
            Type.INT -> "$id must be an integer in ${range?.toString() ?: "any range"}"
            Type.ENUM ->
                if (allowed.isNotEmpty()) "$id must be one of ${allowed.sorted()}"
                else "$id is not an acceptable value"
            Type.STRING -> "$id is not an acceptable value"
        }
    }

    // ---- the table ---------------------------------------------------------
    //
    // Order is documentation order, not meaning: group by what the value does.

    private val BOOL = Type.BOOL
    private val INT = Type.INT
    private val STR = Type.STRING
    private val ENUM = Type.ENUM

    /** Skins a wall can paint. `paper` is the facsimile skin. */
    val SKINS = setOf("clay", "classic", "mono", "paper")
    val FONT_SCALES = setOf("0.85", "1.0", "1.15", "1.3")
    val MOTION = setOf("", "speed", "balanced", "comfort")
    val WEEK_START = setOf("", "monday", "sunday")
    val LANGUAGES = setOf("", "en", "zh-CN")
    val ROTATIONS = setOf("auto", "0", "90", "180", "270")

    /** Frame occlusion limits in dp. See [com.monthbird.app.hub.lan.HubProtocol]. */
    const val MAX_EDGE_DP = 96

    val ALL: List<Def> = listOf(
        // ---- wall behaviour -------------------------------------------------
        Def("keep_screen_on", BOOL, "true", attribution = Attribution.SCREEN),
        Def("brightness", INT, "100", attribution = Attribution.SCREEN, range = 1..100),
        Def("view_mode", ENUM, "month", attribution = Attribution.SCREEN, allowed = setOf("month", "week", "timeline", "table")),
        // The home screen as a widget board: which widgets, where, and how big.
        // Stored in grid cells (12x8), not pixels, so an arrangement survives a
        // panel-resolution change. Blank means "use the default for this panel",
        // and an unreadable value falls back to the default rather than blanking
        // the wall — see WidgetGrid.parse.
        Def("home_layout", STR, "", attribution = Attribution.SCREEN),
        // Where a mirror panel gets its calendar data.
        //
        // Empty means "this device owns its own calendar", which is the wall
        // role. A host or host:port here means "show the hub's calendar", which is
        // the mirror role — a panel with no calendar of its own. The value is
        // ordinary configuration so a phone can point one panel at a hub without
        // walking to it, and it is stored as text because a mirror may be behind
        // a tunnel where the address is not a LAN IP.
        Def("mirror_hub", STR, "", attribution = Attribution.SCREEN),
        // Whether this panel draws locally from data (the normal mirror) or only
        // shows the hub's rendered frame.
        //
        // A capability, not a preference, is what decides it — but which one this
        // panel chose has to be *visible*, because "the picture is a bit soft" and
        // "this screen is on the fallback path" are otherwise indistinguishable.
        Def("mirror_tier", ENUM, "data", attribution = Attribution.SCREEN, allowed = setOf("data", "frame")),
        // Where a FRAME-tier panel gets its pixels.
        //
        // Render is a node, not a feature of the hub: it can run on a NAS while
        // the hub is a router, the two can be one box, or either can be absent.
        // So the address is its own hub-level setting rather than implied by
        // mirror_hub. Empty means "ask the hub at mirror_hub", which is the
        // single-box case.
        //
        // A render node authenticates through the same protocol as every other
        // client — /render is a resource on a hub, whichever process serves it —
        // so moving the renderer to another machine is a setting, not a rebuild.
        Def("render_node", STR, "", attribution = Attribution.HUB, check = { raw ->
            raw.isBlank() || (raw.length <= 253 && raw.none { it.isWhitespace() })
        }),
        Def("skin", ENUM, "clay", attribution = Attribution.SCREEN, allowed = SKINS),
        Def("reminders", BOOL, "true", attribution = Attribution.HUB),
        // Full-screen alert when a reminder fires. On for a wall: the panel is in
        // a room and nobody is looking at the notification shade, so a shade-only
        // reminder is not a reminder. Off on a phone that happens to run the app.
        Def("alarm_fullscreen", BOOL, "true", attribution = Attribution.HUB),
        // How often an unacknowledged alert rings again. 0 means once, which is
        // a legitimate choice for a bedroom wall — repeating at 06:00 in a room
        // someone is asleep in is a complaint, not a feature.
        Def("alarm_repeat_min", INT, "5", attribution = Attribution.HUB, range = 0..60),
        // The snooze button's interval, fixed rather than a picker: one number a
        // person can learn, and a dialog at 06:00 for the snooze duration is a
        // worse interaction than the one it replaces.
        Def("alarm_snooze_min", INT, "10", attribution = Attribution.HUB, range = 1..120),
        // Spoken morning briefing. Three settings, because the three questions
        // are genuinely separate: whether it speaks at all, at what hour, and
        // whether it also reads the day's tasks or only calendar events. A
        // single "voice on" would force one answer to all three.
        Def("voice_briefing", BOOL, "false", attribution = Attribution.HUB),
        Def("voice_hour", INT, "7", attribution = Attribution.HUB, range = 0..23),
        Def("voice_include_tasks", BOOL, "true", attribution = Attribution.HUB),
        // Which engine speaks. "device" uses whatever the panel ships and costs
        // nothing; "remote" uses a configured HTTPS endpoint. Neither is a
        // build-time constant: the panel may have no engine, and a product must
        // not compile a subscription key into itself.
        Def("voice_provider", ENUM, "device", attribution = Attribution.HUB, allowed = setOf("device", "remote")),
        // The two halves of a remote provider. Both blank by default, and both
        // required before "remote" can be chosen — an empty key is "not
        // configured" rather than a silent failure at 7 a.m.
        Def("voice_remote_endpoint", STR, "", attribution = Attribution.HUB, check = { raw ->
            raw.isBlank() || raw.startsWith("https://") || raw.startsWith("http://")
        }),
        // A credential, so it is not reported in `/status`: a phone does not need
        // it back, and echoing a key is how it ends up in a log.
        Def("voice_remote_key", STR, "", attribution = Attribution.HUB, reported = false),
        // ---- assistant (experimental) ------------------------------------
        // An OpenAI-compatible chat endpoint. Endpoint, model and key are all
        // configuration; none is compiled in, and the key is write-only. With any
        // of them blank the assistant is "not set up", which the UI says plainly
        // rather than failing at the first question.
        Def("assistant_endpoint", STR, "", feature = "assistant", attribution = Attribution.HUB, check = { raw ->
            raw.isBlank() || raw.startsWith("https://") || raw.startsWith("http://")
        }),
        Def("assistant_model", STR, "", feature = "assistant", attribution = Attribution.HUB),
        Def("assistant_key", STR, "", feature = "assistant", attribution = Attribution.HUB, reported = false),
        // Free text appended to the system prompt: house rules, preferred names,
        // anything the household wants the assistant to know. No default, because
        // a shipped example would read as guidance we endorse.
        Def("assistant_skill", STR, "", feature = "assistant", attribution = Attribution.HUB),
        // ASSISTANT_IDENTITY §7: whether the status bar shows the assistant
        // orb at all. A per-panel chrome fact, written by the wall alone
        // (long-press menu) — never travels the protocol, so no proto field.
        // Hiding only removes the entry; the assistant itself stays usable.
        Def("assistant_entry", BOOL, "true", attribution = Attribution.DEVICE, reported = false, writable = false),
        // ---- voice input (experimental) -----------------------------------
        // Wake word, then speech recognition, then the text goes to the
        // assistant. Off by default and **foreground only**: the listener exists
        // while the month screen is visible and is destroyed when it is not, so
        // the wall is not a listening device in an empty room. That limit is not
        // a setting — it is what makes the feature offerable at all.
        Def("voice_wake", BOOL, "false", feature = "voice_wake", attribution = Attribution.SCREEN),
        // Extra wake phrases, comma-separated, on top of the language defaults.
        // Stored as text rather than a list because the catalog is one flat table
        // of strings and a household's phrase may contain anything; splitting is
        // the matcher's job.
        Def("voice_wake_phrases", STR, "", feature = "voice_wake", attribution = Attribution.SCREEN),
        // ---- screensaver, sleep and video ----------------------------------
        // These sat under the voice-input heading for a while because the
        // heading was added for the wake word and everything after it drifted
        // into it. A section comment that is wrong is worse than none: it is
        // how a reader concludes the catalog has a grouping and stops looking.
        Def("screensaver", BOOL, "false", attribution = Attribution.SCREEN),
        Def("ss_interval_s", INT, "300", attribution = Attribution.SCREEN, range = 15..3600),
        Def("ss_idle_min", INT, "5", attribution = Attribution.SCREEN, range = 1..60),
        // PHOTO_SCREENSAVER §4 (v1.0): the clock block position as RELATIVE
        // fractions "leftF,bottomF" of the screen (0-1) — never absolute px,
        // so a rotation or another panel keeps the same corner. Default
        // bottom-left (design x=96, bottom=96 → 0.05/0.91). Global, not
        // per-photo; dragged in place, saved on release, no snapping.
        Def(
            "ss_clock_pos", STR, "0.05,0.91", attribution = Attribution.SCREEN,
            check = { it.length <= 20 },
        ),
        Def("ss_mode", ENUM, "sequence", attribution = Attribution.SCREEN, allowed = setOf("sequence", "shuffle")),
        // Whether the screensaver also plays the video clips in the wall's media
        // folder. Off by default: a panel with no hardware H.264 decoder cannot
        // play them at all, and even one that can should not start decoding
        // video because a default was convenient. The settings UI disables the
        // switch when the decoder is missing rather than hiding it.
        Def("ss_video", BOOL, "false", attribution = Attribution.SCREEN),
        // Where to get frames when this panel has a JPEG decoder but no H.264.
        //
        // A host name or address, not a device id: the transcoding device is
        // whichever machine on the LAN happens to be awake and capable, and
        // binding to a pairing fingerprint would break when it is re-paired.
        // Empty means "play locally or not at all", which is the right default —
        // sending video across a household's network must be opted into, not
        // discovered. Experimental: see the settings page's own wording.
        Def("ss_video_transcode_from", STR, "", attribution = Attribution.SCREEN, check = { raw ->
            // Host[:port], or empty. Deliberately loose: a hostname may contain
            // almost anything, and a bad one fails at connect with a message
            // that is more useful than a rejection here.
            raw.isBlank() || (raw.length <= 253 && raw.none { it.isWhitespace() })
        }),
        // Sleep is not the screensaver: the screensaver shows photos, sleep goes
        // dark. Both are idle-triggered, with separate thresholds, because a
        // household may want photos after 5 minutes and darkness after 40.
        Def("sleep_enabled", BOOL, "false", attribution = Attribution.SCREEN),
        Def("sleep_after_min", INT, "30", attribution = Attribution.SCREEN, range = 1..240),
        Def("sleep_brightness", INT, "0", attribution = Attribution.SCREEN, range = 0..10),

        // ---- display and localisation ---------------------------------------
        Def("font_scale", ENUM, "1.0", attribution = Attribution.SCREEN, scope = Scope.DISPLAY, allowed = FONT_SCALES),
        Def("ui_scale", STR, "1.0", attribution = Attribution.SCREEN, scope = Scope.DISPLAY,
            check = { it.toFloatOrNull()?.let { f -> f in 1.0f..4.0f } == true },
        ),
        Def("language", ENUM, "", attribution = Attribution.SCREEN, scope = Scope.DISPLAY, allowed = LANGUAGES),
        Def("timezone", STR, "", attribution = Attribution.SCREEN, scope = Scope.DISPLAY,
            // "" means "follow the device"; anything else must be a real id.
            check = { it.isBlank() || runCatching { java.time.ZoneId.of(it) }.isSuccess },
        ),
        Def("clock_24", BOOL, "true", attribution = Attribution.SCREEN, scope = Scope.DISPLAY),
        Def("week_start", ENUM, "", attribution = Attribution.SCREEN, scope = Scope.DISPLAY, allowed = WEEK_START),
        Def("temp_unit", ENUM, "C", attribution = Attribution.SCREEN, scope = Scope.DISPLAY, allowed = setOf("C", "F")),
        Def("motion", ENUM, "", attribution = Attribution.SCREEN, scope = Scope.DISPLAY, allowed = MOTION),
        // Which table the wall shows when view_mode is "table". A blank id is
        // not an error: it means "the first table in menu order", so switching
        // the mode alone always shows something. The character set matches what
        // the table routes accept, because the id becomes a filename on the
        // headless host.
        Def("table_id", STR, "", attribution = Attribution.SCREEN, scope = Scope.DISPLAY,
            check = { raw ->
                raw.isEmpty() || (raw.length <= 64 &&
                    raw.all { it.isLetterOrDigit() || it == '_' || it == '-' })
            },
        ),
        // Same id rules as table_id: it becomes a filename on a headless host and
        // a path segment on the wire.
        Def("checklist_id", STR, "", attribution = Attribution.SCREEN, scope = Scope.DISPLAY,
            check = { raw ->
                raw.isEmpty() || (raw.length <= 64 &&
                    raw.all { it.isLetterOrDigit() || it == '_' || it == '-' })
            },
        ),
        // Four values in one record ("l,t,r,b"): they describe one rectangle and
        // a half-applied set would move content twice. Packed records are the
        // reason [check] exists.
        Def("edge_insets", STR, "", attribution = Attribution.SCREEN, scope = Scope.DISPLAY,
            check = { raw ->
                if (raw.isBlank()) return@Def true
                val parts = raw.split(',').mapNotNull { it.trim().toIntOrNull() }
                parts.size == 4 && parts.all { it in 0..MAX_EDGE_DP }
            },
        ),

        // ---- forced orientation ---------------------------------------------
        // `auto` follows the panel; a number pins the surface. For panels with
        // no accelerometer, or one mounted sideways, `auto` is wrong.
        Def("rotation", ENUM, "auto", attribution = Attribution.SCREEN, allowed = ROTATIONS),

        // ---- shell navigation bar (SHELL_NAV §1.1) ---------------------------
        // The household's chosen chrome height, in dp. The range starts at the
        // a11y floor; the *physical* floor (7mm of finger, which on a dense
        // panel is more than 48dp) is enforced where the bar draws, because the
        // catalog stores what a controller wrote and the panel knows its own
        // density.
        // BAR_HEIGHT_MODES §1: three discrete tiers in design px (72/88/112).
        // The range admits in-between writes from old controllers; every
        // consumer snaps to the nearest tier via [BarTiers].
        Def("nav_height", INT, "88", attribution = Attribution.SCREEN, range = 72..112),
        // The status bar's own tier (56/72/96), independent of nav_height —
        // "thin top + thick bottom" is a legitimate household preference;
        // the settings UI links them by default.
        Def("status_bar_height", INT, "72", attribution = Attribution.SCREEN, range = 56..96),
        // The centre group's slot gap in design px (NAVBAR_CONTENT §3.2).
        // A plain range, not tiers: spacing is continuous preference, the
        // default 20 is the design's 正常档 value.
        Def("nav_gap", INT, "20", attribution = Attribution.SCREEN, range = 8..48),
        // Which movable cell (0-3, positions 2-5) AppList sits in
        // (NAVBAR_CONTENT §2.2: draggable, never deletable).
        Def("nav_applist_slot", INT, "0", attribution = Attribution.SCREEN, range = 0..3),
        // NAVBAR_CONTENT §14.6 (v1.8): what the nextup control is bound to —
        // the next timed schedule, the next birthday/anniversary, or which-
        // ever is nearer. The source is the USER's choice (设计: 设计不替用户
        // 决定绑哪种), reported back so a controller can render the same
        // control state.
        Def(
            "nav_nextup_source", ENUM, "event", attribution = Attribution.SCREEN,
            // §15 (v1.9): countdown joins — a user-created one-off target
            // date in the important-days collection.
            allowed = setOf("event", "birthday", "countdown", "any"),
        ),
        // §15.5 (v1.9): WHICH entry the nextup control watches (a LocalEvent
        // id; empty = auto — the nearest of the chosen source; for birthday
        // the range pick 全部/某人 also lands here: "" or a person's event id).
        Def(
            "nav_nextup_item", STR, "", attribution = Attribution.SCREEN,
            check = { it.length <= 64 },
        ),
        // Who is acting on this wall right now (a UserNode id, empty = none).
        // Not access control — the wall is a shared device and this picks the
        // default author and task completer — so any controller may set it,
        // but it must still travel the protocol so every client sees the same
        // "who".
        Def("current_user", STR, "", attribution = Attribution.HUB, check = { it.length <= 64 }),
        // Which view the Home screen fixes on (产品决定 2026-12-06): month /
        // week / timeline / board. Home decouples from the app list's
        // calendar pages — they share the event set and selected date, not
        // the view choice.
    Def("home_mode", ENUM, "month", attribution = Attribution.SCREEN, allowed = setOf("month", "week", "timeline", "board", "year")),
        // WEEK_VIEW_DESIGN §2.1 (v1.0): the week page's presentation —
        // GLOBAL by ruling: "I read a week as a list" is a stable personal
        // preference, the same at every entrance. Default list (§2.1: the
        // 1-3 m viewing distance reads 17 sp, not 12-15 sp).
        Def(
            "week_mode", ENUM, "list", attribution = Attribution.ACCOUNT,
            allowed = setOf("list", "timeline"),
        ),
        // The month view's right-hand agenda card (反馈 2026-12-06): a layout
        // memory, not a behaviour switch — collapsed shows the expand icon by
        // the 今天 pill until the household expands it again.
        Def("agenda_collapsed", BOOL, "false", attribution = Attribution.SCREEN),
        // The month grid's swipe animation (反馈 2026-12-06): a ViewPager-like
        // glide when swiping between months. Off = the old instant flip.
        Def("month_swipe_anim", BOOL, "true", attribution = Attribution.SCREEN),

        // ---- automatic location ---------------------------------------------
        // Two switches, not one, because they answer different questions and a
        // household may want one without the other: "set my clock from the
        // network" and "find my weather city from the network".
        //
        // Neither grants a location permission: the fix comes from the public IP
        // address, which needs no grant and is a city, not a position. That
        // precision is exactly right for a time zone and honest about what a
        // wall should know.
        //
        // Both off by default. A wall that silently rewrites its clock because
        // its owner carried it to another country is a surprise; the panel opts
        // in, and a manually chosen zone or city always wins over the network.
        Def("auto_timezone", BOOL, "false", attribution = Attribution.SCREEN),
        Def("auto_location", BOOL, "false", attribution = Attribution.HUB),

        // ---- the household's weather place -----------------------------------
        // These sat outside the catalog for a while — Android-only keys, absent
        // from the protocol — and the gap showed immediately once it was looked
        // for: a joined wall (sub-hub) could not receive the household's city,
        // a controller could neither read nor set it, and the HUB_LEVEL comment
        // below already claimed "one weather city" is a household fact. Promoted
        // so the wire carries what the comment promised.
        //
        // All three strings: coordinates round-trip through their text form,
        // which is how the Android side has always stored them, and one storage
        // shape across backends is the reason this table stores strings at all.
        // Empty city means weather is off; the coordinates are meaningless then.
        Def("weather_city", STR, "", attribution = Attribution.HUB, check = { it.length <= 64 }),
        Def("weather_lat", STR, "", attribution = Attribution.HUB, check = { it.isBlank() || it.toDoubleOrNull() != null }),
        Def("weather_lon", STR, "", attribution = Attribution.HUB, check = { it.isBlank() || it.toDoubleOrNull() != null }),

        // ---- touch feedback --------------------------------------------------
        // A wall is read from across a room: a touch whose effect is a small,
        // distant change reads as "it didn't register". Sound and a short
        // vibration answer that without requiring the user to look.
        //
        // Off by default. These turn on a speaker in a shared space, and no
        // product should start making noise in someone's living room because a
        // default was convenient — the panel opts in.
        //
        // Whether the hardware *can* do it, and whether the system is currently
        // muted, are two other questions that must not be folded in here: see
        // Capabilities (exists at all) and the settings UI (user's choice).
        Def("tap_sound", BOOL, "false", attribution = Attribution.SCREEN),
        Def("tap_volume", INT, "60", attribution = Attribution.SCREEN, range = 0..100),
        Def("tap_haptic", BOOL, "false", attribution = Attribution.SCREEN),

        // ---- remembered state ------------------------------------------------
        // Written by the wall, never by a controller: these are "where I was",
        // not "how to behave". They ride the same path so a restart restores
        // them from one store instead of a second, half-migrated one.
        Def("last_month", STR, "", attribution = Attribution.DEVICE, reported = false, writable = false, check = { raw ->
            raw.isBlank() || runCatching { java.time.YearMonth.parse(raw) }.isSuccess
        }),
        Def("last_selected", STR, "", attribution = Attribution.DEVICE, reported = false, writable = false, check = { raw ->
            raw.isBlank() || runCatching { java.time.LocalDate.parse(raw) }.isSuccess
        }),

        // ---- relay (sub-hub) -------------------------------------------------
        // Who this hub mirrors, when it is a router rather than the owner of the
        // family calendar. Never reported and never writable by a controller:
        // this is the box's own upstream wiring, and a phone that could change it
        // could point a house's wall at a hub of its choosing.
        //
        // Empty means "this hub owns its data", which is the normal state; the
        // relay branch does not exist at all then.
        Def("relay_parent", STR, "", attribution = Attribution.DEVICE, reported = false, writable = false),
        Def("relay_parent_sign", STR, "", attribution = Attribution.DEVICE, reported = false, writable = false),
        Def("relay_parent_seal", STR, "", attribution = Attribution.DEVICE, reported = false, writable = false),
    )

    private val byId: Map<String, Def> = ALL.associateBy { it.id }

    fun get(id: String): Def? = byId[id]

    /**
     * Ids that describe the *hub*, not a screen, and therefore may not be given
     * a per-screen value.
     *
     * A household has one calendar tree, one set of subscriptions, one weather
     * city and one assistant — a second panel must not be able to hold a
     * different copy, because then "which one is right" has no answer and the two
     * panels drift apart in a way nobody can see. Everything *not* listed here is
     * a screen's own: brightness, skin, font scale, rotation, the wake switch.
     *
     * Kept as a list of exceptions rather than a flag on every row: the set of
     * hub-wide things is short and changes rarely, while screen-local display
     * settings are most of the table and are the case that should be the default.
     */
    private val HUB_LEVEL = setOf(
        // Content and identity: one family, one hub.
        "voice_briefing", "voice_hour", "voice_include_tasks",
        "voice_provider", "voice_remote_endpoint", "voice_remote_key",
        "assistant_endpoint", "assistant_model", "assistant_key", "assistant_skill",
        // Where the household is: one weather place, not one per panel.
        "weather_city", "weather_lat", "weather_lon",
        // Remembered position is the wall's own, but it is not something a
        // controller sends per screen: a mirror fetching "/status" does not need
        // the hub's last selected day at all.
        "last_month", "last_selected",
        // Where the mirror points is the *panel's* wiring, not a setting the hub
        // pushes down — a screen inside the hub already is the hub.
        "mirror_hub", "mirror_tier",
        // Which host renders frames is the household's topology (hub on the
        // router, renderer on the NAS), not a per-panel preference: two panels
        // pointing at two renderers would drift in how the same month looks.
        "render_node",
    )

    /**
     * True when [id] may differ between screens.
     *
     * The hub pushes these to each panel, and a controller may address one of
     * them to a single screen instead of to every screen. A false answer means
     * "this is the hub's opinion; change it on the hub".
     */
    fun isScreenScoped(id: String): Boolean =
        byId[id]?.let { it.writable && it.scope == Scope.SETTINGS && id !in HUB_LEVEL } == true ||
            (byId[id]?.let { it.writable && it.scope == Scope.DISPLAY } == true)

    /** Every id a screen may hold its own copy of, for validation and docs. */
    val screenScoped: List<Def> = ALL.filter { isScreenScoped(it.id) }

    /** Ids a controller may write, in a stable order. */
    val writable: List<Def> = ALL.filter { it.writable }

    /** Ids that appear in `/status`. */
    val reported: List<Def> = ALL.filter { it.reported }

    fun default(id: String): String = byId[id]?.default ?: ""

    /**
     * Every id mapped to its default.
     *
     * A backend starts from this, so a key added to the table is present in both
     * stores without either being edited — which is the point.
     */
    val defaults: Map<String, String> = ALL.associate { it.id to it.default }

    /**
     * Old key names that must be read once and rewritten under the canonical id.
     *
     * The headless hub shipped `ss_interval` / `ss_idle` / `motion` before the
     * table existed. Renaming it silently would reset a user's screensaver
     * timing to defaults, so the old names are migrated rather than dropped.
     */
    val legacyAliases: Map<String, String> = mapOf(
        "ss_interval" to "ss_interval_s",
        "ss_idle" to "ss_idle_min",
        "motion_mode" to "motion",
    )

    /** Canonical id for a possibly-legacy key. */
    fun canonical(key: String): String = legacyAliases[key] ?: key
}
