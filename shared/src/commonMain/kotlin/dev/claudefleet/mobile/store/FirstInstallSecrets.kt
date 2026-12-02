package dev.claudefleet.mobile.store

/** The [Prefs] key that says this install has already looked at the secure store once. */
internal const val INSTALL_SEEN_PREF: String = "secrets.install_seen"

/**
 * A secure store that outlives the app ([KeychainSecrets]: Keychain items stay
 * when the app is deleted, the plain preferences go) is emptied on the first
 * read of a new install. Otherwise deleting the app to take the fleet off a
 * phone left the token behind, and a reinstall was paired at once, without
 * the phone's lock, whose switch went with the preferences (review w38-2).
 *
 * "First" is the marker missing from [prefs]. Before the phone's first unlock
 * the preferences read empty too, so nothing is decided until [ready] says
 * protected data can be read; a read then goes to the store as it is.
 */
class FirstInstallSecrets(
    private val secrets: Secrets,
    private val prefs: Prefs,
    private val ready: () -> Boolean,
) : Secrets {
    override suspend fun read(): Credentials? {
        forgetLeftoverOnce()
        return secrets.read()
    }

    override suspend fun write(credentials: Credentials) {
        // A pairing made before the first read must not be purged by it later.
        forgetLeftoverOnce()
        secrets.write(credentials)
        mark()
    }

    override suspend fun clear() = secrets.clear()

    private suspend fun forgetLeftoverOnce() {
        if (prefs.getStringList(INSTALL_SEEN_PREF).isNotEmpty() || !ready()) return
        try {
            secrets.clear()
        } catch (_: SecretsUnavailable) {
            // Tried again on the next read; the marker is written only once it worked.
            return
        }
        mark()
    }

    private fun mark() = prefs.putStringList(INSTALL_SEEN_PREF, listOf("1"))
}
