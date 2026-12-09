package dev.claudefleet.mobile.store

/** The [Prefs] key that says this install has already looked at the secure store once. */
internal const val INSTALL_SEEN_PREF: String = "secrets.install_seen"

/**
 * Preferences an earlier build wrote only while it was paired. Builds before
 * the [INSTALL_SEEN_PREF] marker never wrote it, so finding one of these
 * with no marker is an update, not a new install: the preferences go with a
 * deleted app, so they cannot be a leftover (review 12-08 w05-1).
 */
internal val EARLIER_INSTALL_PREFS: List<String> = listOf(
    "hub.fleet_id",
    "quick_reply_hub",
    "composer_drafts_hub",
    "review_note_drafts_hub",
    "control_escalations_hub",
    "plan_ready_settled_hub",
)

/**
 * A secure store that outlives the app ([KeychainSecrets]: Keychain items stay
 * when the app is deleted, the plain preferences go) is emptied on the first
 * read of a new install. Otherwise deleting the app to take the fleet off a
 * phone left the token behind, and a reinstall was paired at once, without
 * the phone's lock, whose switch went with the preferences (review w38-2).
 *
 * "First" is the marker missing from [prefs] and no [EARLIER_INSTALL_PREFS]
 * there either. Before the phone's first unlock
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
        if (EARLIER_INSTALL_PREFS.any { prefs.getStringList(it).isNotEmpty() }) {
            // Updated from a build before the marker: its pairing is this install's.
            mark()
            return
        }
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
