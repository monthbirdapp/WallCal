package com.monthbird.app.ui.shell

/**
 * The entry registry (SHELL_NAV §2) — the common layer the nav slots, the
 * app-list panel, the pinned-slot editor and widget taps all consume.
 *
 * An entry is one of two things and never both:
 *  - [EntryKind.PAGE]: a singleton feature page. Opening it twice is one page.
 *  - [EntryKind.ACTION]: a click that runs something. Its admission standard is
 *    *repeatable without harm* (§2.1), because actions land in recents and a
 *    mis-tap must cost nothing — which is why nothing destructive is one.
 *
 * Tiers come from the feature catalog: core entries reach the home directly,
 * advanced ones live in the app-list panel, experimental ones sit in the same
 * fixed sort with a badge (never a separate drawer — §2.3) and never appear in
 * the pinned-slot recommendations.
 */
enum class EntryKind { PAGE, ACTION }

enum class EntryTier { CORE, ADVANCED, EXPERIMENTAL }

/**
 * One entry. [id] is stable storage identity (it goes into the recents and
 * pinned lists); ids of the dynamic kind carry their payload after a colon,
 * e.g. `page.table:meal_plan` — so a deleted table's entry simply stops
 * resolving and falls out of both lists without any cleanup step.
 */
data class Entry(
    val id: String,
    val kind: EntryKind,
    val tier: EntryTier,
    /** features.json id this entry belongs to, when it is one feature. */
    val feature: String? = null,
    /** Capability gate: visible but disabled with [reasonRes] when false (§2.2). */
    val available: Boolean = true,
    val reasonRes: Int? = null,
)

/**
 * Slot arithmetic for the shell (SHELL_NAV §1.2/§1.3), kept pure so the rules
 * can be tested without a screen: rule A, the pinned cap, and which entries
 * the editor may still offer.
 */
object ShellLogic {

    /** Pinned slots on a wall: few enough to long-press-edit (§1.3). */
    const val PINNED_MAX = 3

    /**
     * Rule A: the recent slot shows the most recently opened entry that is
     * *not currently pinned*. Opening a pinned entry skips it; pinning the
     * slot's occupant falls back to the next unpinned one; no candidate means
     * the slot stays empty — empty is more honest than a guess (§1.2).
     */
    fun recentSlot(pinned: List<String>, recents: List<String>): String? =
        recents.firstOrNull { it !in pinned }

    /** Pinning past the cap is refused, not auto-replaced (§1.3). */
    fun canPin(pinned: List<String>): Boolean = pinned.size < PINNED_MAX

    /** The status bar's action slots hold immediate triggers, at most four. */
    const val ACTION_MAX = 4

    /**
     * What the pinned-slot editor may offer right now: entries already on the
     * bar (pinned, or the current recent-slot occupant) are excluded — the
     * list and the bar are mutually exclusive — and experimental entries are
     * not recommended (§2.3). Recomputed on every add/remove, not cached at
     * panel-open: an entry just deleted from a slot must appear immediately.
     */
    fun pinnable(all: List<Entry>, pinned: List<String>, recents: List<String>): List<Entry> {
        val onBar = pinned.toSet() + setOfNotNull(recentSlot(pinned, recents))
        // Immediate-trigger actions never live on the nav bar (产品决定
        // 2026-12-06): they belong to the status bar's own action slots.
        return all.filter {
            it.id !in onBar && it.tier != EntryTier.EXPERIMENTAL &&
                it.kind != EntryKind.ACTION
        }
    }

    /**
     * The app-list panel's right column: every entry, registry order, no
     * dedup against the left column and no reorder by use (§3). The registry
     * order *is* the fixed sort; dynamic entries (tables ×N) append at the
     * end of their category so the neighbours never move (§2.2).
     */
    fun ordered(all: List<Entry>): List<Entry> = all
}
