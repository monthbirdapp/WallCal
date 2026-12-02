package io.github.monthbirdapp.monthbird.data

/**
 * Extension point for a future Pro unlock (Play Billing). v1 ships free with
 * everything enabled; adding Pro later means swapping the implementation,
 * not touching call sites.
 */
interface LicenseRepository {
    val isPro: Boolean
}

class FreeLicenseRepository : LicenseRepository {
    /** Free-first: behave as fully unlocked until Pro exists. */
    override val isPro: Boolean = true
}
