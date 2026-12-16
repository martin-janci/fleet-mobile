package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.log.FleetLog
import dev.claudefleet.mobile.log.LogLevel
import dev.claudefleet.mobile.net.HubError
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.contentOrNull
import dev.claudefleet.mobile.model.leftPct

/** What a banner shows: a title, a sentence, and the raw hub text behind a Details expander. */
data class Friendly(
    val title: String,
    val body: String,
    val isError: Boolean,
    val details: String? = null,
    /**
     * A transport failure from before the request left the phone
     * ([HubError.Transport.neverSent]): nothing ran, so once the hub answers
     * again the banner is no longer true (review w98-6).
     */
    val neverSent: Boolean = false,
) {
    /**
     * Both halves on one line, for a notice with no Details expander (review
     * w34-5): "$title. $body", or "$title: $details" where the body only
     * points at a Details that one line does not have.
     */
    fun line(): String {
        val pointsAtDetails = "under Details" in body
        val d = details?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            pointsAtDetails && d != null -> "$title: $d"
            pointsAtDetails -> "$title."
            else -> "$title. ${body.trim()}".trimEnd()
        }
    }
}

const val NO_TRANSCRIPT = "E_NO_TRANSCRIPT"

/**
 * Plain language in front, the hub's own words behind "Details". Built on
 * [explain], which already decides what may be repeated at all, so the token
 * rule holds here by construction — and `details` is [explain]'s output and
 * nothing else, in every branch, which is what keeps that true.
 */
fun friendly(t: Throwable): Friendly = friendlyWords(t).also {
    // The app's log (`log/LogRing.kt`): every failure a screen shows comes
    // through here, in the same token-safe words the Details expander holds.
    FleetLog.ring.add(if (it.isError) LogLevel.Warn else LogLevel.Info, "ui", "${it.title}: ${it.details ?: it.body}")
}

/**
 * The codes that mean a write went out and its outcome is unknown — the hub's
 * `codes::may_have_run` (`E_SSH_TIMEOUT`, `E_TIMEOUT`, `E_AGENT_PROTOCOL`: the
 * paste may have landed) and `E_IN_FLIGHT`, the hub still running an earlier
 * send under the same `client_msg_id`.
 */
private val MAY_HAVE_RUN_CODES = setOf("E_SSH_TIMEOUT", "E_TIMEOUT", "E_AGENT_PROTOCOL", "E_IN_FLIGHT")

/**
 * Whether a write that failed with [t] may have gone through anyway (review
 * phone-systemic-2, the desktop's `MAY_HAVE_RUN`, w16-8). For writes only: a
 * read has nothing to go through, and Retry is its next step.
 */
fun mayHaveRun(t: Throwable): Boolean = when (t) {
    is HubError.Tool -> t.code in MAY_HAVE_RUN_CODES
    is HubError.Transport -> !t.neverSent
    else -> false
}

/** [friendlyWrite]'s next step for a prompt: the conversation shows whether it landed. */
const val MAY_HAVE_RUN_PROMPT = "It may have reached the session anyway. Check the conversation before you send it again."

/** [friendlyWrite]'s next step for a Switch account restart whose answer was lost (review w46-5). */
fun mayHaveRestarted(login: String): String = "It may have restarted under $login. Wait for the row to update before switching again."

/**
 * [friendly] for a write: one that [mayHaveRun] says so, rather than
 * "refused" or "cannot reach the hub", so the person checks before sending it
 * a second time. The hub's own words stay under Details. [body] is the next
 * step for what was written: a prompt's by default; a restart or an approval
 * passes its own (review w46-5).
 */
fun friendlyWrite(t: Throwable, body: String = MAY_HAVE_RUN_PROMPT): Friendly {
    val words = friendly(t)
    return if (mayHaveRun(t)) {
        words.copy(title = "May have gone through", body = body)
    } else {
        words
    }
}

private fun friendlyWords(t: Throwable): Friendly {
    val raw = explain(t)
    return when (t) {
        is HubError.Tool -> when (t.code) {
            // Not only sessions: routines, hosts, tasks, people, trackers and
            // runs are E_NOTFOUND too, so the generic words name none of
            // them; the session screen says "gone" itself ([friendlySession],
            // review w15-2).
            "E_NOTFOUND" -> Friendly("Not found", "It may have been removed on another device. Refresh and try again.", isError = true, details = raw)
            "E_FORBIDDEN" -> trustHint(t.message)?.let { command ->
                Friendly("Trust this phone on the hub first", "On the hub, run: $command", isError = true, details = raw)
            } ?: Friendly("The hub refused that", t.message, isError = true, details = raw)
            // Review w15-1: the hub replays an approved call for its operator
            // alone, and this screen does not resend with the confirm nonce,
            // so approving the request does not run it from here; say who
            // can, as the desktop's `hubNextStep` does. (Trackers and project
            // tools resend with the nonce and never show this.)
            "E_CONFIRM_REQUIRED" -> Friendly(
                "Needs a yes on the hub",
                "The hub asks for a yes before this, and approving the request won't run it from this phone. " +
                    "Ask the hub's operator to do it, or to turn off confirming destructive actions on the hub.",
                isError = true,
                details = raw,
            )
            "E_BG_SESSION" -> Friendly("Runs outside tmux", "This session has no terminal to type into.", isError = true, details = raw)
            "E_PINNED" -> Friendly("This session is pinned", "Unpin it first: ⋮ › Unpin, or on the desktop.", isError = true, details = raw)
            // The hub's text is written for agents ("pass over_limit_ok"); the
            // person gets what is spent and where to go (review w12-1).
            "E_ACCOUNT_LIMIT" -> accountLimitWords(t.details, raw)
            // Add host over SSH that failed: nothing refused it, the hub could
            // not reach the host. ssh's own reason picks the step (review 12-08 w33-4).
            "E_PROBE" -> probeWords(t.details, raw)
            // The agent's connection dropped or was replaced mid-request
            // (`registry::lost_mid_request`): `E_AGENT_PROTOCOL` so that it
            // counts as may-have-run, but no version skew, and "update the
            // agent" is the wrong advice (review w48-6, the desktop's CONNECTION_LOST).
            "E_AGENT_PROTOCOL" -> if (connectionLost(t.details)) {
                Friendly("The connection to the host's agent dropped", "It may have gone through; check before trying again.", isError = true, details = raw)
            } else {
                PLAIN.getValue(t.code).let { (title, body) -> Friendly(title, body, isError = true, details = raw) }
            }
            // Transport and internal failures carry log text, and nothing
            // refused anything: a plain sentence, the text under Details
            // (review w15-3, the desktop's `PLAIN`).
            in PLAIN -> PLAIN.getValue(t.code).let { (title, body) -> Friendly(title, body, isError = true, details = raw) }
            // "Refused" only where the hub said no. Any other code is something
            // that failed (a shell, git, an upload, a file), and its own
            // sentence says what; a verdict in front sent people looking for
            // a permission (review w18-5).
            in REFUSALS -> Friendly("The hub refused that", t.message, isError = true, details = raw)
            else -> Friendly("That didn't work", t.message, isError = true, details = raw)
        }
        // Every branch carries `details`, and these four used to carry none —
        // so the four failures a person can do least about were the four with
        // nothing behind the Details button to take to an operator, while a
        // tool refusal (the one kind that explains itself in its own message)
        // had it. The body is now the short thing to DO and `raw` is the
        // evidence, which is also what stops `explain`'s longer sentences
        // (`HubError.Http` carries up to a thousand characters of a proxy's
        // error page) from being the banner's own summary line.
        is HubError.Unauthorized -> Friendly(
            "This device was signed out",
            "Pair this device again to reach the hub.",
            isError = true,
            details = raw,
        )
        is HubError.Transport -> if (t.unreadable) {
            Friendly(
                "The hub's answer couldn't be read",
                "The hub and this app may be on different versions; update the older one.",
                isError = true,
                details = raw,
            )
        } else Friendly(
            "Cannot reach the hub",
            "Check the network and the hub address.",
            isError = true,
            details = raw,
            neverSent = t.neverSent,
        )
        is HubError -> Friendly(
            "The hub answered oddly",
            "The hub's reply is under Details.",
            isError = true,
            details = raw,
        )
        // `raw` for an unexpected throwable is `explain`'s fallback plus the
        // class name and never its message, so Details stays inside the token
        // rule here exactly as it does above.
        else -> Friendly(
            "Something went wrong",
            "The failure is under Details.",
            isError = true,
            details = raw,
        )
    }
}

/** `details.connection_lost`, which the hub sets on an agent connection lost mid-request. */
private fun connectionLost(details: JsonElement?): Boolean =
    ((details as? JsonObject)?.get("connection_lost") as? JsonPrimitive)?.booleanOrNull == true

/**
 * The codes whose message is written for logs ("ssh: connect to host … timed
 * out", "database is locked"), in words: the desktop's `PLAIN`
 * (src/lib/error_copy.ts), each with a short next step.
 */
private val PLAIN: Map<String, Pair<String, String>> = mapOf(
    "E_SSH" to ("Couldn't reach the host over SSH" to "Check that the host is up and reachable from the hub, then try again."),
    // A blown wall clock, or a connection that dropped mid-run (review w42-2).
    "E_SSH_TIMEOUT" to ("The SSH connection to the host timed out or dropped" to "Try again in a moment."),
    "E_HOST_OFFLINE" to ("The host is offline" to "It answers again once it is back."),
    "E_AGENT_OFFLINE" to ("The host's agent is offline" to "It answers again once the agent reconnects."),
    "E_AGENT_PROTOCOL" to ("The host's agent answered in a way this version doesn't understand" to "Update the agent or the hub."),
    "E_TIMEOUT" to ("That took too long to answer" to "Try again in a moment."),
    "E_TMUX" to ("tmux on the host failed" to "Try again; the hub's log has the details."),
    "E_SQLITE" to ("The hub's database couldn't do that" to "Try again; the hub's log has the details."),
    "E_SERIALIZE" to ("Something went wrong reading the answer" to "Try again."),
    "E_PARSE" to ("Something went wrong reading the answer" to "Try again."),
    "E_INTERNAL" to ("Something went wrong on the hub" to "Try again; the hub's log has the details."),
    "E_LOCK" to ("The hub hit an internal error" to "It has to be restarted before it works again."),
    "E_RATE_LIMITED" to ("Too many requests" to "Try again in a moment."),
)

/**
 * The codes with which the hub says no to a call it understood: a rule, a
 * state or a limit stands against it. A code not here is a failure.
 */
private val REFUSALS = setOf(
    "E_INVALID", "E_VALIDATE", "E_INVALID_STATE", "E_CONFLICT", "E_EXISTS", "E_LOCAL_ONLY", "E_SELF_TARGET",
    "E_ACCOUNT_FORBIDDEN", "E_UNAUTHORIZED", "E_AMBIGUOUS", "E_LIMIT", "E_BUSY", "E_CI_FAILING", "E_TASK_TERMINAL",
    "E_WORKTREE_BUSY", "E_BRANCH_CHECKED_OUT", "E_WORKSPACE_LOCKED", "E_REPAIR_REQUIRED", "E_DIRTY", "E_NOT_ALIVE",
    "E_NOT_RUNNING", "E_PARTICIPANT_UNKNOWN", "E_PARTICIPANT_RETIRED", "E_SAFE_KILL_IN_PROGRESS", "E_UNSUPPORTED",
    "E_PANE_UNPROVEN", "E_NOT_A_SESSION", "E_MOVE_DIRTY", "E_MOVE_UNPUSHED", "E_MOVE_TOO_LARGE", "E_MOVE_MIDOP",
    "E_MOVE_TARGET_DIRTY", "E_SYNC_PLAN_STALE",
)

/**
 * [friendly] for the session screen, where a missing thing is the session:
 * `E_NOTFOUND` reads "This session is gone" here and nowhere else (review
 * w15-2). `E_NO_TRANSCRIPT` likewise: to a conversation read it means nothing
 * has been said yet; anywhere else (a Move whose source transcript is
 * missing) it is the failure the hub's sentence says (review w18-6).
 */
fun friendlySession(t: Throwable): Friendly = when {
    t is HubError.Tool && t.code == "E_NOTFOUND" ->
        friendly(t).copy(title = "This session is gone", body = "It was killed or the fleet no longer lists it.")
    t is HubError.Tool && t.code == NO_TRANSCRIPT ->
        Friendly("Nothing has been said yet", "Send a prompt to start.", isError = false, details = explain(t)).also {
            FleetLog.ring.add(LogLevel.Info, "ui", "${it.title}: ${it.details}")
        }
    else -> friendly(t)
}

private fun JsonElement?.field(name: String): JsonPrimitive? = ((this as? JsonObject)?.get(name) as? JsonPrimitive)

/**
 * Whether an `E_ACCOUNT_LIMIT` is the usage-window refusal (details carry
 * `used_pct`), the one `over_limit_ok` passes, and so may be started anyway.
 * A spent daily limit (`daily_limit_usd` / `spent_usd`) cannot be: its fix is
 * on the desktop's Accounts page. The desktop's `canStartAnyway`.
 */
fun canStartAnyway(t: Throwable): Boolean {
    if (t !is HubError.Tool || t.code != "E_ACCOUNT_LIMIT") return false
    return t.details.field("used_pct")?.doubleOrNull != null && t.details.field("daily_limit_usd") == null
}

/**
 * An `E_ACCOUNT_LIMIT` in words, by its details: a spent daily limit, a login
 * past its pause line (the desktop's `accountLimitText`: the reading, the
 * pause line, the login with room), or neither named.
 */
private fun probeWords(details: JsonElement?, raw: String): Friendly {
    val kind = (((details as? JsonObject)?.get("ssh_failure") as? JsonObject)?.get("kind") as? JsonPrimitive)?.contentOrNull
    val body = when (kind) {
        "host_key_unknown" -> "The hub doesn't know the host's SSH key yet. Add it to the hub's known_hosts (ssh-keyscan), then try again."
        "host_key_changed" -> "The host's SSH key changed. If the host was reinstalled, replace its key in the hub's known_hosts; otherwise find out why first."
        "auth_denied" -> "The host refused the hub's SSH key. Add the hub's key to the host's authorized_keys, then try again."
        "dns_fail" -> "The host's name doesn't resolve from the hub. Check the address (or the ssh config's HostName)."
        "refused" -> "Nothing answered on the host's SSH port. Check that sshd runs there."
        "timeout" -> "The host didn't answer in time. Check that it is up and reachable from the hub."
        else -> "Check that the host is up and reachable from the hub, then try again."
    }
    return Friendly("Couldn't reach the host over SSH", body, isError = true, details = raw)
}

private fun accountLimitWords(details: JsonElement?, raw: String): Friendly {
    if (details.field("daily_limit_usd") != null) {
        return Friendly(
            "That account spent its daily limit",
            "Raise or clear it on the desktop's Accounts page, or pick a login on another account.",
            isError = true,
            details = raw,
        )
    }
    val used = details.field("used_pct")?.doubleOrNull
        ?: return Friendly("That account is at its limit", "Pick a login on another account.", isError = true, details = raw)
    fun left(pct: Double): Int = leftPct(pct)
    val line = details.field("pause_at_pct")?.doubleOrNull?.let { " (fleet pauses a login at ${left(it)}% left)" }.orEmpty()
    val head = "This login has ${left(used)}% left$line."
    val host = details.field("suggested_host")?.takeIf { it.isString }?.content
    val body = if (host == null) {
        "$head No other login has room right now."
    } else {
        val who = details.field("suggested_email")?.takeIf { it.isString }?.content?.takeIf { '@' in it } ?: "Another login"
        "$head $who on $host has room; start it from New session to choose that login."
    }
    return Friendly("That login is at its limit", body, isError = true, details = raw)
}

/**
 * Wraps a plain-string error for a screen not yet migrated to carry [Friendly]
 * itself — `PairUiState`/`SettingsUiState` still hold `String?`, so this is
 * where their value becomes a [Friendly] only at the point `ErrorBanner` needs
 * one, without pulling those view models into this migration.
 */
internal fun String.asGenericFriendly(): Friendly = Friendly(title = "Something went wrong", body = this, isError = true)

/**
 * The command a refusal names when the hub wants this device trusted first
 * (contract 13's owner's-phone grant: adding a host, installing fleet-agent):
 * `fleet-hub client trust <name>`, to the end of the line because a device's
 * name may have spaces; null for any other refusal.
 */
internal fun trustHint(message: String): String? =
    Regex("""fleet-hub client trust .+""").find(message)?.value?.trim()
