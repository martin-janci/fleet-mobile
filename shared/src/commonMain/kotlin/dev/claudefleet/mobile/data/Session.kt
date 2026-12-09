package dev.claudefleet.mobile.data

import dev.claudefleet.mobile.net.HubClient
import dev.claudefleet.mobile.net.HubError
import dev.claudefleet.mobile.net.HubEvent
import dev.claudefleet.mobile.net.HubEventStream
import dev.claudefleet.mobile.store.Prefs
import dev.claudefleet.mobile.notify.seenHubMoved
import dev.claudefleet.mobile.store.Credentials
import dev.claudefleet.mobile.store.Secrets
import dev.claudefleet.mobile.store.SecretsUnavailable
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What a 401 means, for whoever is showing it: the Pair screen once
 * [AppSession.revoke] has run, or [FleetRepository]'s own connection banner in
 * the moment before it does. Defined once, here, since `AppSession` is the
 * class this file's own KDoc calls "the one place a credential is created or
 * destroyed."
 */
internal const val REVOKED_CREDENTIAL_REASON =
    "the hub no longer accepts this device's credential. Pair again to carry on."

/**
 * Why the Pair screen is up after Settings' *Forget this hub* (redesign 14.11):
 * the person's own act, said back to them with the one fact that matters when
 * a phone is lost. Shown in the info tone, not as an error.
 */
internal const val FORGOTTEN_CREDENTIAL_REASON =
    "you forgot this hub on this phone. Its token stays good on the hub until the operator cancels it there."

/**
 * The hub issued a credential and this device could not keep it.
 *
 * A [SecretsUnavailable], so `explain()` shows its message and so it keeps that
 * type's promise: what it repeats is the store's own app-authored sentence and
 * never the credential. The token it failed to save is **not** mentioned, and
 * cannot be — that is the one value in this app worth a rule of its own.
 *
 * It exists because the two halves of this failure mean different things to the
 * person holding the phone. "The credential could not be written" describes the
 * store. It does not say that a pairing code was spent to get here, that the
 * hub now holds a client row nothing can use, or that trying the same code
 * again — the obvious next move, and the one the screen invites by keeping the
 * code in the field — will fail with a different error that reads like a typo.
 */
class CredentialNotKept(reason: String?) : SecretsUnavailable(
    buildString {
        append("the hub issued this device's credential, but it could not be saved")
        if (!reason.isNullOrBlank()) append(": ").append(reason)
        append(". That pairing code is spent — run `fleet-hub pair` again for a new one.")
    },
)

/**
 * Settings' Hub address refused the new address, and nothing was changed
 * (review w18-9). Its message is one of the constants below, written for a
 * person: it never repeats the address or anything the hub answered.
 */
class HubMoveRefused(message: String) : Exception(message) {
    companion object {
        const val NOT_PAIRED: String = "this phone is not paired with a hub."
        const val NOT_AN_ADDRESS: String =
            "that is not a hub address. It starts http:// or https://, with no user@ in it. Nothing was changed."
        const val TOKEN_REFUSED: String =
            "the hub at that address does not accept this phone's token, so it is not the hub this phone is paired with. Nothing was changed."
        const val ANOTHER_FLEET: String =
            "that address answers for another fleet, not the one this phone is paired with. Nothing was changed."
    }
}

/** Whether this device holds a credential for a hub. */
sealed class AuthState {
    /** The store has not been read yet — the state at a cold start. */
    data object Unknown : AuthState()

    /** No credential: the app shows Pair. */
    data object Unpaired : AuthState()

    data class Paired(val credentials: Credentials) : AuthState()
}

/**
 * The app's own answer to "am I paired?", and the one place a credential is
 * created or destroyed.
 *
 * Two rules live here rather than in the screens:
 *
 *  1. **Pairing** goes to the base the code named, and stores what comes back.
 *  2. **A 401 clears the credential.** The hub answers 401 when a token is
 *     unknown or has been revoked, and only the operator can issue another, so
 *     the honest thing is to forget it and return to Pair rather than retry
 *     against a door that will not open. Every authenticated call goes through
 *     [withClient] so that no screen can forget to do this.
 *
 * Forgetting is not revoking. A token this app drops stays valid on the hub
 * until the operator revokes it from the terminal, which the app cannot do and
 * deliberately does not offer.
 */
class AppSession(
    private val secrets: Secrets,
    private val http: HttpClient,
    /** Where the fleet id the hub last named is kept ([fleetSeen]); null keeps none. */
    private val prefs: Prefs? = null,
    /** How long [moveHub] waits for the new address's `ready` frame. */
    private val readyTimeout: Duration = 10.seconds,
    /**
     * Run once [forget] or [revoke] dropped the credential: the container
     * clears what was typed under it (prompt history, drafts, note drafts),
     * so the next pairing with the same hub, maybe by someone else, does not
     * get them (review 12-08 w11-3).
     */
    private val onUnpaired: () -> Unit = {},
) : AuthActions {
    private val _state = MutableStateFlow<AuthState>(AuthState.Unknown)
    override val state: StateFlow<AuthState> = _state.asStateFlow()

    private val _unpairReason = MutableStateFlow<String?>(null)
    override val unpairReason: StateFlow<String?> = _unpairReason.asStateFlow()

    /**
     * The hub's own address when the last pairing could not reach it and kept
     * the typed one instead; null otherwise.
     */
    val unreachedEcho: String? get() = _unreachedEcho
    private var _unreachedEcho: String? = null

    /**
     * What the pair that just happened bought, until the Paired screen's
     * Continue ([pairedSeen]), a forget or a revoke. Set before [state] turns
     * Paired, so whoever sees Paired finds it here: the screen that asked for
     * the pair has left the composition by then and cannot report it (review
     * w41-1). Null on a cold start with a stored credential.
     */
    val justPaired: StateFlow<Credentials?> get() = _justPaired
    private val _justPaired = MutableStateFlow<Credentials?>(null)

    /** The Paired screen was read: on to the fleet. */
    fun pairedSeen() {
        _justPaired.value = null
    }

    private var _lastHub: String? = null
    override val lastHub: String? get() = _lastHub

    override fun clearUnpairReason() {
        _unpairReason.value = null
    }

    /** The credential in hand, or null. */
    fun credentials(): Credentials? = (_state.value as? AuthState.Paired)?.credentials

    /**
     * This device's bearer token for [url] when it is on the paired hub — the
     * update mirror (`/update/artifact/…`) asks for it — and null for any
     * other host, so a token never leaves for GitHub.
     */
    fun bearerFor(url: String): String? {
        val c = credentials() ?: return null
        return c.token.takeIf { url.startsWith(c.hub.trimEnd('/') + "/") }
    }

    /**
     * Read the store at start-up and publish what it held. A store that
     * refused to answer (the iOS Keychain before the first unlock) publishes
     * nothing: the state stays [AuthState.Unknown] (the splash) and the app
     * reads again when it comes to the front, instead of showing Pair over an
     * intact credential (review w38-3).
     */
    suspend fun restore(): AuthState {
        val stored = try {
            secrets.read()
        } catch (_: SecretsUnavailable) {
            return _state.value
        }
        val next = if (stored == null) AuthState.Unpaired else AuthState.Paired(stored)
        _state.value = next
        return next
    }

    /**
     * Redeem a scanned or typed pairing code and keep what it buys.
     *
     * [scanned] is a full pair URL or a bare code; [base] supplies the hub for
     * the bare-code case, where nothing in the input names one. Nothing is
     * stored unless the hub answers with a token, so a refused code leaves the
     * device exactly as it was.
     */
    override suspend fun pair(scanned: String, base: String?): Credentials {
        val target = PairTarget.require(scanned)
        // The typed address goes through the same check as a scanned one
        // (`hubBase`), rather than through `trim()` alone: it is the field an
        // operator dictates over the phone and a person pastes into, so it is
        // the easier of the two to get something wrong into, not the harder.
        val reached = target.base
            ?: base?.let { hubBase(it) }
            ?: throw NotAPairingCode(if (base != null && refusesCleartext(base)) CLEARTEXT_REFUSED else NotAPairingCode.NO_HUB)

        val result = HubClient(http, reached).pair(target.code)
        // The hub's echo is its configured public address, which this phone
        // may not be able to reach from where it is (a tailnet name, typed
        // over the LAN). Asked once before it replaces the address that just
        // worked; storing one that does not answer loses the hub, and pairing
        // again only repeats it (review w18-8).
        val echoed = preferredBase(echoed = result.hub, reached = reached)
        // Twice, so one slow answer does not decide it for good.
        val answers = echoed == reached || HubClient(http, echoed).let { it.reachable() || it.reachable() }
        val kept = if (answers) echoed else reached
        // Said on the Paired screen: the address kept works only where this
        // one does (review r5-08-5).
        _unreachedEcho = echoed.takeIf { !answers }
        val credentials = Credentials(
            hub = kept,
            token = result.token,
            name = result.name,
            mode = result.mode,
        )
        // Everything from here on happens *after* the code has been spent, and
        // the message has to say so. `POST /pair` calls
        // `PairingRegistry::consume` before it mints anything, and the hub's own
        // comment on the failure branch is "the code is spent either way — mint
        // a new one". So a store that will not write leaves the person holding
        // a code that can never work again, and the honest thing is to tell
        // them that rather than to report only the write.
        //
        // Reachable, and on the worst day for it: `AndroidSecrets.prefs` is
        // null when the Keystore master key is gone but the preferences file
        // survived — the state a phone is in after being restored from a
        // backup, which is exactly when somebody is setting the app up and
        // pairing for the first time. Without this they read "the secure store
        // could not be opened", try the same code again, and get "that code
        // was refused" — a second, contradictory error that reads like a typo
        // and costs them another trip to the terminal.
        try {
            secrets.write(credentials)
        } catch (e: SecretsUnavailable) {
            throw CredentialNotKept(e.message)
        }
        _justPaired.value = credentials
        _state.value = AuthState.Paired(credentials)
        return credentials
    }

    /**
     * The hub now lists this device's tools as [mode] would see them: an
     * operator changed it since pairing (`set_device_mode`), and nothing else
     * tells the phone (review w18-2). Kept only while [held], the credential
     * that list was read with, is still the stored one. A store that will not
     * write leaves the old mode in memory too: the two never disagree.
     */
    suspend fun modeListed(mode: String, held: Credentials) {
        val now = credentials() ?: return
        if (now.token != held.token || now.hub != held.hub || now.mode == mode) return
        val next = Credentials(hub = now.hub, token = now.token, name = now.name, mode = mode)
        secrets.write(next)
        if (credentials()?.token == now.token) _state.value = AuthState.Paired(next)
    }

    /**
     * The hub at [hub] named itself [fleetId] (its `ready` frame). Kept only
     * while [hub] is still the paired address, for [moveHub].
     */
    fun fleetSeen(hub: String, fleetId: String) {
        val p = prefs ?: return
        if (credentials()?.hub != hub) return
        if (p.getStringList(FLEET_ID_PREF) != listOf(hub, fleetId)) p.putStringList(FLEET_ID_PREF, listOf(hub, fleetId))
    }

    /** The fleet id the paired address last named, or null when none was seen. */
    private fun knownFleetId(hub: String): String? =
        prefs?.getStringList(FLEET_ID_PREF)?.takeIf { it.size == 2 && it[0] == hub }?.get(1)

    /**
     * Point the credential at the hub's new address (review w18-9): the same
     * token, name and mode, so the hub's device row — its trust, its person,
     * an admin-set mode — carries on. Nothing is stored unless [address] is a
     * hub address, accepts this token (`tools/list`), and, when both are
     * known, names the same fleet id as the address it replaces. The token
     * goes only to an address the person typed, as at pairing. A 401 there
     * refuses the move and never unpairs: the old address may still be good.
     */
    override suspend fun moveHub(address: String): Credentials {
        val now = credentials() ?: throw HubMoveRefused(HubMoveRefused.NOT_PAIRED)
        val base = hubBase(address)
            ?: throw HubMoveRefused(if (refusesCleartext(address)) "$CLEARTEXT_REFUSED Nothing was changed." else HubMoveRefused.NOT_AN_ADDRESS)
        if (base == now.hub) return now
        try {
            HubClient(http, base, now.token).toolCatalog()
        } catch (_: HubError.Unauthorized) {
            throw HubMoveRefused(HubMoveRefused.TOKEN_REFUSED)
        }
        val there = try {
            withTimeoutOrNull(readyTimeout) {
                HubEventStream(http, base, now.token).connect().filterIsInstance<HubEvent.Ready>().first().fleetId
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val known = knownFleetId(now.hub)
        if (known != null && there != null && known != there) throw HubMoveRefused(HubMoveRefused.ANOTHER_FLEET)
        val next = Credentials(hub = base, token = now.token, name = now.name, mode = now.mode)
        secrets.write(next)
        // Before the new address is published: a look that follows it must
        // find the seen sets already its own (review w05-6).
        prefs?.seenHubMoved(now.hub, base)
        _state.value = AuthState.Paired(next)
        (there ?: known)?.let { fleetSeen(base, it) }
        return next
    }

    /**
     * Drop the credential. Does not cancel it; see the class comment.
     *
     * User-initiated — Settings' *Forget this hub* is the one caller — so any
     * [unpairReason] a 401 left standing is replaced rather than carried: this
     * flip was not the hub's doing, and the Pair screen must not explain itself
     * with the wrong reason. It says [FORGOTTEN_CREDENTIAL_REASON] instead and
     * keeps the hub's address ([lastHub]), so pairing again with the same hub
     * is a scan or a code, not a retyped URL (redesign 14.11). Set only once
     * the store has cleared: a refused clear stays paired and explains nothing.
     */
    override suspend fun forget() {
        val hub = (_state.value as? AuthState.Paired)?.credentials?.hub
        secrets.clear()
        _justPaired.value = null
        _lastHub = hub
        _unpairReason.value = FORGOTTEN_CREDENTIAL_REASON
        _state.value = AuthState.Unpaired
        onUnpaired()
    }

    /**
     * Drop the credential because the hub itself refused it, and record why.
     *
     * The one difference from [forget]: [unpairReason] is set rather than
     * cleared, so the Pair screen can say more than "you are signed out."
     * [withClient]'s own 401 handling and [FleetRepository]'s `onRevoked`
     * (wired up in `AppContainer`) are the only two 401 paths in the app, and
     * both go through here rather than through [forget].
     *
     * [refused] is the credential that got the 401, when the caller knows it
     * (the repository does): a credential this device no longer holds — it
     * re-paired, or forgot, since that stream opened — is not the one to
     * clear, and clearing would delete the new pairing from the store.
     */
    suspend fun revoke(refused: Credentials? = null) {
        // The address too: after a Hub address move the token is the same,
        // and a late 401 from the old address is not this pairing's (w41).
        if (refused != null && credentials()?.let { it.token != refused.token || it.hub != refused.hub } != false) return
        val hub = (_state.value as? AuthState.Paired)?.credentials?.hub
        secrets.clear()
        _justPaired.value = null
        _lastHub = hub
        _unpairReason.value = REVOKED_CREDENTIAL_REASON
        _state.value = AuthState.Unpaired
        onUnpaired()
    }

    /**
     * Run [block] against a client built from the stored credential, dropping
     * that credential if the hub answers 401.
     *
     * Every authenticated call in the app goes through here, so "a 401 returns
     * us to Pair" is one rule in one place rather than a habit each screen has
     * to remember.
     */
    suspend fun <T> withClient(block: suspend (HubClient) -> T): T {
        val credentials = credentials()
            ?: secrets.read()?.also { _state.value = AuthState.Paired(it) }
            ?: throw HubError.Unauthorized("this device is not paired")

        return try {
            block(HubClient(http, credentials.hub, credentials.token))
        } catch (e: HubError.Unauthorized) {
            // `clear()` throws rather than failing quietly, and that must not
            // swallow the 401: the 401 is what routes the app back to Pair, and
            // a store that refused to forget is the lesser problem of the two.
            // The state deliberately stays `Paired` in that case — publishing
            // `Unpaired` while the token is still on disk is exactly the lie
            // that would tell. `revoke()` mirrors that: `unpairReason` is set
            // only after `secrets.clear()` returns, so a store that refuses to
            // forget leaves neither the state nor the reason behind.
            try {
                // The credential this call used, not whatever is stored now:
                // a late 401 on the old token (a long poll, a download) must
                // not clear a pairing made since (review w16-6).
                revoke(refused = credentials)
            } catch (_: Exception) {
                // Nothing to add: the caller is about to be told about the 401.
            }
            throw e
        }
    }

    private companion object {
        /** `[hub, fleet id]`: the fleet the paired address last named. */
        const val FLEET_ID_PREF = "hub.fleet_id"

        /**
         * Which base URL to keep after pairing.
         *
         * The hub echoes its own idea of where to come back to, and normally
         * that is the right one: the name scanned off a QR may be one of
         * several that reach it, and only the hub knows its public address.
         *
         * It is checked exactly as a scanned or typed address is — see
         * [hubBase] — and an echo that would be refused from either of those
         * loses to the address that demonstrably worked.
         *
         * Beyond that, the field is the configured public URL *or*, when none is
         * configured, the hub's own loopback base. `http://127.0.0.1:8899`
         * means "this phone" once it is stored on a phone, and the app would
         * never reach the hub again. So a loopback echo loses to the address
         * that demonstrably just worked.
         */
        fun preferredBase(echoed: String, reached: String): String {
            // This was the THIRD door into `Credentials.hub` and the one the
            // "both now go through one `hubBase`" commit did not touch. A hub
            // that echoes `https://someone:secret@evil.example.com` had it
            // stored verbatim and printed unredacted by `Credentials.toString()`,
            // which is the exact failure the userinfo rule exists to prevent —
            // arriving through the entry point nobody checked.
            //
            // Severity is lower than the typed field, because fleet's own
            // `HubBase::public` refuses all of this before it can be echoed and
            // someone who can rewrite the pair response cannot mint a token
            // anyway. It is defence in depth on a field this app has decided
            // matters, and leaving one of three doors open reads as closed.
            // THE ORDER OF THESE TWO LINES IS LOAD-BEARING. `hubBase` runs
            // FIRST, and the only value this function can return other than
            // `reached` is `hubBase`'s output — never `echoed` itself. That is
            // the whole of what keeps `https://user:pw@evil.example.com` out of
            // `Credentials.hub`, since refusing userinfo is `hubBase`'s job and
            // not `isLoopbackUrl`'s.
            //
            // A rewrite that tested `isLoopbackUrl(echoed)` first and returned
            // the raw `echoed` on the other branch would look equivalent, pass a
            // reading, and store the password. `EchoedBaseTest` fails if it is
            // ever written that way — including the case that names the harm,
            // that `hub` is the one field `Credentials.toString()` prints in the
            // clear.
            val candidate = hubBase(echoed) ?: return reached
            return if (isLoopbackUrl(candidate)) reached else candidate
        }
    }
}
