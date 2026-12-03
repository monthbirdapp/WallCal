package com.monthbird.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Keystore-backed wrapping of the long-lived identity keysets. */
@RunWith(AndroidJUnit4::class)
class IdentityVaultTest {

    private val vault = IdentityVault()

    @Test
    fun roundTripAndRandomIv() {
        assumeTrue("no Android Keystore", IdentityVault.available())
        val keyset = "CRS3A2h0dHBzOi8vZXhhbXBsZS5jb20va2V5c2V0LzE="

        val first = vault.wrap(keyset)
        val second = vault.wrap(keyset)
        assertNotEquals("same plaintext must not produce one blob", first, second)
        assertEquals(keyset, vault.unwrap(first))
        assertEquals(keyset, vault.unwrap(second))
    }

    @Test
    fun tamperedBlobDoesNotOpen() {
        assumeTrue("no Android Keystore", IdentityVault.available())
        val blob = vault.wrap("secret")
        // Flip a middle character: the trailing one may encode padding bits
        // that decode to the same bytes, making the test lie.
        val mid = blob.length / 2
        val replacement = if (blob[mid] == 'A') 'B' else 'A'
        val flipped = blob.substring(0, mid) + replacement + blob.substring(mid + 1)
        assertNull(vault.unwrap(flipped))
        assertNull(vault.unwrap("not-base64!!"))
        assertTrue(blob.isNotBlank())
    }
}
