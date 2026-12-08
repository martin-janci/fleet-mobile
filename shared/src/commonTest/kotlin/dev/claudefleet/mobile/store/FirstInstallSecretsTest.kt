package dev.claudefleet.mobile.store

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Review w38-2: a credential left by a deleted app is not a new install's pairing. */
class FirstInstallSecretsTest {
    private val credential = Credentials(hub = "https://fleet.example.com", token = "t", name = "phone", mode = Credentials.FULL)

    private class Store(var stored: Credentials?) : Secrets {
        var refuse = false
        override suspend fun read(): Credentials? = stored
        override suspend fun write(credentials: Credentials) { stored = credentials }
        override suspend fun clear() {
            if (refuse) throw SecretsUnavailable("refused")
            stored = null
        }
    }

    @Test
    fun a_new_install_forgets_the_leftover_and_only_once() = runTest {
        val store = Store(credential)
        val prefs = FakePrefs()
        val secrets = FirstInstallSecrets(store, prefs) { true }
        assertNull(secrets.read())
        secrets.write(credential)
        assertEquals(credential, secrets.read(), "the pairing made on this install stays")
    }

    @Test
    fun an_install_that_has_looked_before_keeps_its_credential() = runTest {
        val prefs = FakePrefs().apply { putStringList(INSTALL_SEEN_PREF, listOf("1")) }
        assertEquals(credential, FirstInstallSecrets(Store(credential), prefs) { true }.read())
    }

    @Test
    fun nothing_is_decided_before_protected_data_can_be_read() = runTest {
        val store = Store(credential)
        val prefs = FakePrefs()
        var ready = false
        val secrets = FirstInstallSecrets(store, prefs) { ready }
        assertEquals(credential, secrets.read(), "before the first unlock the empty preferences prove nothing")
        store.refuse = true
        ready = true
        assertEquals(credential, secrets.read(), "a refused clear is tried again, not marked done")
        store.refuse = false
        assertNull(secrets.read())
    }

    @Test
    fun an_update_from_a_build_before_the_marker_keeps_its_pairing() = runTest {
        // Review 12-08 w05-1: earlier builds never wrote the marker.
        val prefs = FakePrefs().apply { putStringList("hub.fleet_id", listOf("https://fleet.example.com", "f1")) }
        val store = Store(credential)
        val secrets = FirstInstallSecrets(store, prefs) { true }
        assertEquals(credential, secrets.read())
        assertEquals(listOf("1"), prefs.getStringList(INSTALL_SEEN_PREF), "marked, so a later Forget and re-pair is not mistaken either")
        assertEquals(credential, store.stored)
    }
}
