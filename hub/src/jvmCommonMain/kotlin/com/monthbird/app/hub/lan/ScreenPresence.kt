package com.monthbird.app.hub.lan

/**
 * Which screens have spoken recently.
 *
 * Liveness is observed traffic, not a stored flag. A panel that was unplugged an
 * hour ago still has `online: true` in whatever it last wrote, and a list built
 * from stored flags is a list that lies in exactly the case a household looks at
 * it — "is the hallway screen actually working?".
 *
 * Deliberately in-memory. A hub restart means "I have not seen anyone yet", which
 * is true and therefore correct; persisting recent traffic would mean a restart
 * claims a panel is online when nothing has answered since.
 *
 * Only a *successful* authenticated request counts. An unauthenticated caller is
 * not a screen, and a screen whose requests are being refused is not working no
 * matter how often it asks.
 */
class ScreenPresence {

    private val lastSeen = HashMap<String, Long>()

    /** Records that [id] just completed a request. */
    @Synchronized
    fun touch(id: String, atS: Long = System.currentTimeMillis() / 1000) {
        if (id.isBlank()) return
        lastSeen[id] = atS
    }

    /** True when [id] was seen within [windowS]. */
    @Synchronized
    fun seen(id: String, atS: Long = System.currentTimeMillis() / 1000, windowS: Long = WINDOW_S): Boolean {
        val last = lastSeen[id] ?: return false
        return atS - last <= windowS
    }

    /** The last time [id] was seen, epoch seconds, or 0. */
    @Synchronized
    fun lastSeen(id: String): Long = lastSeen[id] ?: 0L

    @Synchronized
    fun forget(id: String) {
        lastSeen.remove(id)
    }

    companion object {
        /**
         * How long a panel may be quiet and still count as online.
         *
         * A mirror polls the hub's revision every half second and re-registers on
         * every reconnect, so three missed minutes is not a hiccup — it is a
         * screen that is off or unreachable. Generous compared with the poll
         * interval on purpose: a false "offline" sends a person to look at a wall
         * that is fine.
         */
        const val WINDOW_S = 180L
    }
}
