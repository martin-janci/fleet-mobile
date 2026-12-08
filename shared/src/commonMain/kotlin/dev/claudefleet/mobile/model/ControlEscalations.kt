package dev.claudefleet.mobile.model

import dev.claudefleet.mobile.log.civilFromDays

/*
 * What in the fleet needs the person, as amber cards in Control's chat (the
 * desktop's `src/lib/control_escalations.ts`, claude-fleet #921): a session
 * asking a question or for a permission, stuck, failed, out of its
 * account's limit, without a login, or on a host that is down. The rows and
 * the triage are the Inbox's own ([triageBucket]), so a card and Needs you
 * never disagree.
 *
 * Two departures from the desktop, both from the Control review
 * (2026-10-17, F7 and F18): Control's own row is a card when its account is
 * at its limit or signed out (the one place the person would otherwise not
 * learn that Control itself stalled), and Later is kept on this phone across
 * restarts ([EscalationLater]) rather than per window.
 */

/** The buckets that escalate, worst first, and how a card says each. */
private val WHY: List<Pair<TriageBucket, String>> = listOf(
    TriageBucket.WAITING to "is waiting for your answer",
    TriageBucket.HOST_DOWN to "is on a host that is down",
    TriageBucket.STUCK to "is stuck",
    TriageBucket.STOP_FAILED to "stopped with an error",
    TriageBucket.FAILED to "failed",
    TriageBucket.ACCOUNT_LIMIT to "hit its account limit",
    TriageBucket.NO_CREDENTIALS to "needs a login",
)

/** What Control's own row is a card for: what stalls it without its chat saying so. */
private val OWN_BUCKETS: Set<TriageBucket> = setOf(TriageBucket.ACCOUNT_LIMIT, TriageBucket.NO_CREDENTIALS)

private fun why(bucket: TriageBucket): String? = WHY.firstOrNull { it.first == bucket }?.second

private fun rank(bucket: TriageBucket): Int = WHY.indexOfFirst { it.first == bucket }

data class Escalation(
    /**
     * The card's identity: the session, why, and its turn, so a card put off
     * comes back when the same session needs the person again later. A down
     * host is one card keyed by the host.
     */
    val key: String,
    /** The session Open shows; null for a card about a host's login, which no session needs to be on. */
    val sessionId: Long?,
    val bucket: TriageBucket,
    /** "fed-v2 is waiting for your answer". */
    val line: String,
    /** The question or the command a permission asks for, when the pane shows one. */
    val detail: String? = null,
    /** A login card's login, for Sign in again (reviews w02-8 / w12-6); null on every other card. */
    val login: LoginTarget? = null,
)

/** How many cards the chat draws; the rest are "N more in Needs you". */
const val ESCALATIONS_SHOWN = 3

/**
 * A card's key for Later. A waiting card is also keyed by what it asks, as
 * the desktop's is: one turn can ask twice, and Later on "may I git fetch"
 * must not hide "may I git push --force" (review 12-08 w54-3).
 */
fun escalationKey(row: SessionRow, bucket: TriageBucket): String {
    val key = "${row.id}:${bucket.name.lowercase()}:${row.turnSeq}"
    if (bucket != TriageBucket.WAITING) return key
    val asked = row.pendingForm?.formId ?: shortHash(row.pendingInput?.let { it.detail ?: it.question }.orEmpty())
    return if (asked.isNotEmpty()) "$key:$asked" else key
}

/** The desktop's `shortHash`: FNV-1a over UTF-16 code units, base 36; "" for nothing. */
internal fun shortHash(text: String): String {
    if (text.isEmpty()) return ""
    var h = 0x811c9dc5.toInt()
    for (c in text) {
        h = h xor c.code
        h *= 0x01000193
    }
    return (h.toLong() and 0xffffffffL).toString(36)
}

/** Whether the hub still follows a thread: no mark (an older hub, a thread it does not name) counts as followed. */
fun stillFollowed(mark: FollowMark?): Boolean = mark == null || (!mark.muted && mark.state == "following")

/**
 * The sessions that are Control's threads (the desktop's `controlSessionIds`,
 * review w21-10): those its agent started (`origin = operator`), those a
 * session or task receipt names, those the hub's [follows] name, and the
 * workers of a mission a receipt or a follow names. A thread muted or no
 * longer followed is left out, and so are the workers of such a mission.
 */
fun controlSessionIds(rows: List<SessionRow>, handoffs: List<ControlHandoff>, follows: Map<String, FollowMark>? = null): Set<Long> {
    fun followed(key: String) = stillFollowed(follows?.get(key))
    val ids = HashSet<Long>()
    val missions = HashSet<Long>()
    for (h in handoffs) {
        val sid = h.sessionId
        if (sid != null && (h.kind == "session" || h.kind == "task")) ids += sid
        val mid = h.missionId
        if (mid != null && followed("m:$mid")) missions += mid
    }
    for ((key, mark) in follows.orEmpty()) {
        val id = key.drop(2).toLongOrNull() ?: continue
        if (!stillFollowed(mark)) continue
        if (key.startsWith("s:")) ids += id else if (key.startsWith("m:")) missions += id
    }
    for (s in rows) {
        if (s.origin == "operator") ids += s.id
        else if (s.origin == "mission" && s.originRef?.toLongOrNull()?.let { it in missions } == true) ids += s.id
    }
    ids.removeAll { !followed("s:$it") }
    return ids
}

/**
 * What needs the person, worst first (then by id, so the list does not
 * reshuffle on every frame), leaving out the cards put off ([later]).
 * [scope], when given, keeps only those sessions ([controlSessionIds]) and
 * Control's own row; null is the whole fleet.
 * [controlId] is Control's own session: a card only for [OWN_BUCKETS].
 * With [formsShown] (Control's chat draws other sessions' forms, with
 * Answer here), a session waiting on a form is that card and not this one
 * too (review w21-8).
 */
fun escalations(
    rows: List<SessionRow>,
    controlId: Long?,
    later: Set<String>,
    formsShown: Boolean = false,
    scope: Set<Long>? = null,
): List<Escalation> {
    val out = mutableListOf<Escalation>()
    // A host that is down is one card, not one per session on it; insertion order is kept.
    val down = LinkedHashMap<String, MutableList<SessionRow>>()
    for (row in rows) {
        if (scope != null && row.id !in scope && row.id != controlId) continue
        val bucket = row.triageBucket()
        val words = why(bucket) ?: continue
        val own = row.id == controlId
        if (own && bucket !in OWN_BUCKETS) continue
        if (formsShown && bucket == TriageBucket.WAITING && row.pendingForm != null) continue
        if (bucket == TriageBucket.HOST_DOWN) {
            if ("host:${row.hostAlias}" in later) continue
            down.getOrPut(row.hostAlias) { mutableListOf() }.add(row)
            continue
        }
        val key = escalationKey(row, bucket)
        if (key in later) continue
        val p = row.pendingInput
        val detail = if (bucket == TriageBucket.WAITING && p != null) (p.detail ?: p.question)?.takeIf { it.isNotBlank() } else null
        val name = if (own) "Control" else row.displayName
        out += Escalation(key, row.id, bucket, "$name $words", detail)
    }
    for ((host, on) in down) {
        val first = on.first()
        val line = if (on.size == 1) "$host is down: ${first.displayName} waits on it" else "$host is down: ${on.size} sessions wait on it"
        out += Escalation("host:$host", first.id, TriageBucket.HOST_DOWN, line)
    }
    return out.sortedWith(compareBy<Escalation> { rank(it.bucket) }.thenBy { it.sessionId })
}

/**
 * The month and day of [at] (unix seconds) at [offsetSeconds] from UTC: the
 * person's own day, not the hub's (the desktop's `dayLabel` is UTC; review D18).
 */
fun dayLabel(at: Long, offsetSeconds: Int): String {
    val date = civilFromDays((at + offsetSeconds).floorDiv(86_400L))
    return "${MONTHS[(date.month - 1).toInt()]} ${date.day}"
}

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** A string as one shell word: bare when it is safe, else single-quoted (claude-fleet's `shell::quote`). */
private fun shq(s: String): String =
    if (s.isNotEmpty() && s.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_.@%+=:,/-" }) s else "'" + s.replace("'", "'\\''") + "'"

/**
 * The sign-in command a person can paste into a terminal: `ssh -t htz
 * 'CLAUDE_CONFIG_DIR=~/.claude-profiles/work claude /login'`, or the bare
 * line for the hub's own `local` host (the desktop's `loginShellCommand`).
 * For a setup-token profile ([token], [HostRow.isSetupToken]) it is
 * `claude setup-token`, whose token then goes into the desktop's + Add
 * account: fleet exports the token over any `/login` (review w12-3).
 */
fun loginShellCommand(host: String, profile: String?, token: Boolean = false): String {
    val inner = when {
        token -> "claude setup-token"
        profile != null -> "CLAUDE_CONFIG_DIR=~/.claude-profiles/$profile claude /login"
        else -> "claude /login"
    }
    return if (host == "local") inner else "ssh -t ${shq(host)} ${shq(inner)}"
}

/** What renews a setup-token profile, in words: the hub's `login_health::relogin_command` for one. */
fun setupTokenRenewal(host: String, profile: String): String =
    "make a new token with `claude setup-token`, then add it on the desktop (Accounts › + Add account → Setup token on $host, profile $profile)"

/**
 * One card per signed-out login on a visible host, minus those put off (the
 * desktop's `loginEscalations`, review M3): a login can be signed out before
 * any session lands on it, and nothing else on the phone would say so. The
 * key carries `since`, so a Later ends when the login signs out again.
 */
fun loginEscalations(hosts: List<HostRow>, later: Set<String>, offsetSeconds: (Long) -> Int): List<Escalation> {
    val out = mutableListOf<Escalation>()
    for (h in hosts) {
        if (h.hidden) continue
        for (l in h.signedOutLogins) {
            val key = "login:${h.alias}:${l.profile.orEmpty()}:${l.since}"
            if (key in later) continue
            val whose = l.profile?.let { "${h.alias} ($it)" } ?: h.alias
            val since = if (l.since > 0) " since ${dayLabel(l.since, offsetSeconds(l.since))}" else ""
            val token = h.isSetupToken(l.profile)
            val line = if (token && l.profile != null) {
                "Claude setup token on $whose expired$since · ${setupTokenRenewal(h.alias, l.profile)}"
            } else {
                "Claude login on $whose is signed out$since"
            }
            val login = LoginTarget(h.alias, l.profile, token)
            out += Escalation(key, null, TriageBucket.NO_CREDENTIALS, line, login.command, login)
        }
    }
    return out
}

/** The most Later keys kept; the oldest go first (a key carries a turn, so old ones never match again). */
const val LATER_KEPT = 200

/** A Later older than this lapses, as on the desktop (`LATER_MAX_AGE_SECS`): a week. */
const val LATER_MAX_AGE_SECS = 7 * 86_400L

/** One card put off with Later and when (unix seconds). */
data class LaterEntry(val key: String, val at: Long)

/** The entries still worth keeping at [now]: younger than [LATER_MAX_AGE_SECS], the newest [LATER_KEPT]. */
fun pruneLater(entries: List<LaterEntry>, now: Long): List<LaterEntry> =
    entries.filter { now - it.at < LATER_MAX_AGE_SECS }.takeLast(LATER_KEPT)

/**
 * [entries] without the host-down cards of hosts that are up again (the
 * desktop's `dropRecoveredHosts`, review w21-1). A host-down key names the
 * host, not the outage, so a Later on one outage must end when the host
 * recovers, or it would hide the next outage too.
 */
fun dropRecoveredHosts(entries: List<LaterEntry>, hosts: List<HostRow>): List<LaterEntry> {
    val up = hosts.filter { it.reachable }.mapTo(HashSet()) { "host:${it.alias}" }
    return entries.filterNot { it.key in up }
}

/** How a [LaterEntry] is kept in prefs: `key<TAB>at`. */
fun laterEntryText(e: LaterEntry): String = "${e.key}\t${e.at}"

/** A kept entry read back; one kept before entries carried a time (a bare key) counts from [now]. */
fun parseLaterEntry(text: String, now: Long): LaterEntry {
    val at = text.substringAfterLast('\t', "").toLongOrNull()
    return if (at == null) LaterEntry(text, now) else LaterEntry(text.substringBeforeLast('\t'), at)
}
