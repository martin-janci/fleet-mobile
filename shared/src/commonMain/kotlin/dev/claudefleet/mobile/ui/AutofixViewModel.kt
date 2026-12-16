package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.AutofixActions
import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.model.AutofixFinding
import dev.claudefleet.mobile.model.AutofixFindings
import dev.claudefleet.mobile.net.HubError
import dev.claudefleet.mobile.utcOffsetSeconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AutofixUiState(
    /** The hub serves `autofix` to this token. */
    val available: Boolean = false,
    /** Fix and Later may be pressed here: the hub says so, and this token writes. */
    val canApply: Boolean = false,
    val open: Boolean = false,
    val loading: Boolean = false,
    /** Read at least once: the More row's line waits for it. */
    val loaded: Boolean = false,
    /** Live findings, oldest first: open, verifying, apply_failed and dismissed. */
    val findings: List<AutofixFinding> = emptyList(),
    /** Cleared in the last day after a fix ran, newest first. */
    val fixed: List<AutofixFinding> = emptyList(),
    /** What is on the wire: `scan`, or `<id>:apply` / `<id>:dismiss`. */
    val busy: String? = null,
    val notice: String? = null,
    val error: Friendly? = null,
) {
    /** What a person is asked about: everything live but the hidden. */
    val problems: List<AutofixFinding> get() = findings.filterNot { it.dismissed }

    /** Hidden with Later, until the hub shows them again. */
    val hidden: List<AutofixFinding> get() = findings.filter { it.dismissed }
}

/**
 * Problems & fixes on the phone (claude-fleet `autofix`): what the hub found
 * broken in the fleet, each with a plain-language explanation, what fleet
 * saw, and its fix; the fixes run in the last day; and, where the hub lets
 * this device decide, Fix and Later. The desktop's Control panel shows the
 * same list.
 */
class AutofixViewModel(
    private val fleet: FleetState,
    private val actions: AutofixActions,
    private val scope: CoroutineScope,
    private val canWrite: Boolean,
) {
    private data class Local(
        val open: Boolean = false,
        val loading: Boolean = false,
        val loaded: Boolean = false,
        val list: AutofixFindings = AutofixFindings(),
        val busy: String? = null,
        val notice: String? = null,
        val error: Friendly? = null,
    )

    private val local = MutableStateFlow(Local())

    val state: StateFlow<AutofixUiState> = combine(local, fleet.capabilities) { l, caps ->
        AutofixUiState(
            available = caps.autofix,
            canApply = caps.autofix && canWrite && l.list.canApply,
            open = l.open,
            loading = l.loading,
            loaded = l.loaded,
            findings = l.list.findings,
            fixed = l.list.fixed,
            busy = l.busy,
            notice = l.notice,
            error = l.error,
        )
    }.stateIn(scope, SharingStarted.Eagerly, AutofixUiState())

    /** Re-reads the list while the sheet is up, as the desktop polls (review r17-7). */
    private var poll: Job? = null

    fun open(): Job = scope.launch {
        local.update { it.copy(open = true, notice = null, error = null) }
        poll?.cancel()
        poll = scope.launch {
            while (true) {
                delay(POLL_MS)
                if (local.value.open && local.value.busy == null) read()
            }
        }
        read()
    }

    fun close() {
        poll?.cancel()
        poll = null
        local.update { it.copy(open = false, notice = null) }
    }

    /** The More row's line wants the list without the sheet open. */
    fun refresh(): Job = scope.launch { read() }

    fun dismissError() {
        local.update { it.copy(error = null) }
    }

    /** Check the fleet now; the answer is the list as it then stands. */
    fun scan(): Job = act(SCAN, state.value.available) {
        val list = actions.scan()
        local.update { it.copy(busy = null, loaded = true, list = list, notice = scanNotice(list.findings)) }
    }

    /**
     * Fix: the hub runs the fix and re-checks; the row takes its answer. A
     * failed or still-checking row says so itself, so the notice does not say
     * it again (review r17-11). Anything but cleared is read again at once: the
     * answer may be a new episode of the problem (r17-3), and the hub's next
     * pass may already have moved it on (r17-7).
     */
    fun apply(finding: AutofixFinding): Job = act("${finding.id}:apply", state.value.canApply && finding.fix != null) {
        val row = actions.apply(finding.id)
        val name = findingTitle(finding)
        keep(
            row,
            when {
                row.cleared -> "Fixed: $name."
                row.retired -> "No longer checked: $name. Its host or session is gone, or the check is off."
                else -> null
            },
            asked = finding.id,
        )
        if (!row.cleared) read()
    }

    /** Later: hidden for a day. */
    fun later(finding: AutofixFinding): Job = act("${finding.id}:dismiss", state.value.canApply && !finding.dismissed) {
        keep(actions.dismiss(finding.id), "Hidden until tomorrow: ${findingTitle(finding)}.")
    }

    /** One press while nothing else is on the wire; [call] clears `busy` with its answer. */
    private fun act(busy: String, allowed: Boolean, call: suspend () -> Unit): Job = scope.launch {
        if (!allowed || local.value.busy != null) return@launch
        local.update { it.copy(busy = busy, error = null, notice = null) }
        try {
            call()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            local.update { it.copy(busy = null, error = friendly(t)) }
            // Refused (r17-1: nothing ran, the row stays as it was) or the row
            // moved on meanwhile (r17-8): the list is read again.
            if (t is HubError.Tool && (t.code == "E_INVALID" || t.code == "E_NOTFOUND")) read()
        }
    }

    /**
     * The row as the hub answered it for [asked]: still live, moved to the
     * fixed list, or gone. The answer may be another row (a new episode of
     * the same problem, whose old row the hub retired), so both ids go
     * (review r17-3). Only a cleared row a fix ran on is fixed; a retired one
     * was not (r17-10).
     */
    private fun keep(row: AutofixFinding, notice: String?, asked: Long = row.id) {
        local.update { l ->
            val other = { f: AutofixFinding -> f.id != row.id && f.id != asked }
            val rest = l.list.findings.filter(other)
            val findings = if (row.live) (rest + row).sortedWith(compareBy({ it.firstSeenAt }, { it.id })) else rest
            val fixed = if (row.cleared && row.attempts > 0) listOf(row) + l.list.fixed.filter(other) else l.list.fixed
            l.copy(busy = null, list = l.list.copy(findings = findings, fixed = fixed), notice = notice)
        }
    }

    private suspend fun read() {
        if (!state.value.available) return
        local.update { it.copy(loading = true) }
        try {
            val list = actions.list()
            local.update { it.copy(loading = false, loaded = true, list = list) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            local.update { it.copy(loading = false, error = friendly(t)) }
        }
    }

    private companion object {
        const val SCAN = "scan"

        /** The hub's own pass is once a minute: polling faster shows nothing new. */
        const val POLL_MS = 60_000L
    }
}

private const val APPLY_FAILED = "apply_failed"

/**
 * The More row: "2 problems · 1 fixed in the last day", "No problems found".
 * Findings hidden with Later still exist and come back, so a list holding
 * only those reads "No open problems · 2 hidden", not "No problems found".
 */
fun autofixLine(state: AutofixUiState): String {
    if (!state.loaded) return "What fleet found broken, and its fixes"
    val n = state.problems.size
    val fixed = state.fixed.size
    val hidden = state.hidden.size
    val problems = when {
        n > 0 -> "$n problem${if (n == 1) "" else "s"}"
        hidden > 0 -> "No open problems · $hidden hidden"
        else -> "No problems found"
    }
    return if (fixed == 0) problems else "$problems · $fixed fixed in the last day"
}

/** The sheet's line when nothing is open: it names the rows hidden with Later, if any. */
fun noOpenProblemsLine(state: AutofixUiState): String {
    val hidden = state.hidden.size
    return if (hidden == 0) "Nothing is broken that fleet knows of." else "No open problems · $hidden hidden until later."
}

/** What Check now says when it found nothing open; null while something is. */
internal fun scanNotice(findings: List<AutofixFinding>): String? {
    if (findings.any { !it.dismissed }) return null
    val hidden = findings.size
    return if (hidden == 0) "No problems found." else "No open problems · $hidden hidden until later."
}

/**
 * What a chat `fix` card says to do with its finding: the phone's own
 * More › Problems & fixes where the hub serves `autofix` here, and the
 * desktop only where it does not. [canApply] is the hub's answer
 * ([AutofixUiState.canApply]: a trusted, full-access device), not merely a
 * write token: an untrusted phone finds no Fix button there.
 */
fun fixCardNote(autofix: Boolean, canApply: Boolean): String = when {
    autofix && canApply -> "Review and apply its fix in More › Problems & fixes."
    autofix -> "Review it in More › Problems & fixes; the desktop or a trusted device applies its fix."
    else -> "Review and apply its fix in fleet on the desktop."
}

/** The finding's title, or its kind when the hub could not read the body. */
fun findingTitle(f: AutofixFinding): String = f.title?.takeIf { it.isNotBlank() } ?: f.kind

/** What the subject names, in words: "host mercury", "session #12". */
/**
 * The login a sign-in finding (`action: login`) is about (review w87-2): the
 * subject session's profile when the session is listed, else the host's own
 * login. Null for any other finding or a host this phone does not list.
 */
fun autofixLogin(
    f: AutofixFinding,
    sessions: List<dev.claudefleet.mobile.model.SessionRow>,
    hosts: List<dev.claudefleet.mobile.model.HostRow>,
): dev.claudefleet.mobile.model.LoginTarget? {
    val alias = f.action?.host?.takeIf { f.action.action == "login" } ?: return null
    val host = hosts.firstOrNull { it.alias == alias } ?: return null
    val sessionId = f.subject.takeIf { it.startsWith("session:") }?.substringAfter(':')?.toLongOrNull()
    val profile = sessionId?.let { id -> sessions.firstOrNull { it.id == id && it.hostAlias == alias } }?.claudeProfile
    return dev.claudefleet.mobile.model.loginTarget(host, profile)
}

fun subjectWords(subject: String): String {
    val k = subject.substringBefore(':', "")
    val v = subject.substringAfter(':', "")
    return when (k) {
        "host" -> "host $v"
        "session" -> "session #$v"
        "token" -> "token $v"
        else -> subject
    }
}

/** How long the hub re-checks a fix before it calls it failed: claude-fleet's `AUTOFIX_VERIFY_SECS`. */
const val AUTOFIX_VERIFY_SECS = 600L

private const val COULD_NOT_CHECK = "could not check: "

/**
 * The state of a finding in a few words, for the row's status line; null
 * while it is simply open. A verifying row past its first minute already had
 * its own re-check, so it says fleet still sees the problem and until when it
 * looks (review r17-6). An open row with a note is not a fresh finding: a
 * fix ran and nobody could check it, or the last try did not run (r17-2).
 */
fun findingStateWords(
    f: AutofixFinding,
    nowSeconds: Long,
    utcOffset: (Long) -> Int = ::utcOffsetSeconds,
): String? {
    val err = f.lastError?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        f.verifying -> {
            val at = f.lastAttemptAt
            when {
                at == null -> "Fix applied — checking that it worked…"
                nowSeconds - at < FIX_RUNNING_SECS -> "Fix running — checking that it worked…"
                else -> {
                    val until = at + AUTOFIX_VERIFY_SECS
                    "The fix ran, but fleet still sees the problem. It checks again until ${clockLabel(until, utcOffset(until))}."
                }
            }
        }
        f.failed -> err?.let { "The fix did not work: $it" } ?: "The fix did not work."
        f.state == "open" && err != null -> when {
            err.startsWith(COULD_NOT_CHECK) -> "A fix ran, but fleet could not check that it worked: ${err.removePrefix(COULD_NOT_CHECK)}"
            f.attempts > 0 -> "A fix ran, but fleet could not confirm it: $err"
            else -> "The last try did not run: $err"
        }
        f.dismissed -> "Hidden until later."
        f.cleared -> "Resolved."
        f.retired -> "No longer checked."
        else -> null
    }
}

/** Whether the row's status line is a warning: a failed fix, or an open row with a note. */
fun findingStateWarns(f: AutofixFinding): Boolean = f.failed || (f.state == "open" && !f.lastError.isNullOrBlank())

/** The AI's answer words in stuck.ai's evidence (review r17-12), as a person reads them. */
private val AI_STEP_WORDS = mapOf(
    "enter" to "press Enter",
    "recreate" to "restart Claude Code",
    "wait" to "wait, it is recovering",
    "needs_person" to "a person has to answer",
)
private val AI_STEP = Regex("^(the AI's suggested step[^:]*: )([a-z_]+)$")

/** One "What fleet saw" line, with any raw AI answer word put in words; other lines pass through. */
fun evidenceWords(line: String): String {
    val m = AI_STEP.matchEntire(line) ?: return line
    val words = AI_STEP_WORDS[m.groupValues[2]] ?: return line
    return m.groupValues[1] + words
}

/** The listed session a `session:<id>` finding is about, for its Open session button; null otherwise. */
fun autofixSession(f: AutofixFinding, sessions: List<dev.claudefleet.mobile.model.SessionRow>): Long? {
    val id = f.subject.takeIf { it.startsWith("session:") }?.substringAfter(':')?.toLongOrNull() ?: return null
    return id.takeIf { sessions.any { s -> s.id == id } }
}

/**
 * For a safe automatic fix: whether fleet runs it by itself, and when, or
 * that it stopped (as the desktop's `autoWords`). Null for any other fix.
 * [canApply] is whether the sheet draws this row's Fix button: without one,
 * "fix it here" would send the person looking for a button that is not there.
 */
fun autoWords(f: AutofixFinding, nowSeconds: Long, canApply: Boolean = true): String? {
    val fix = f.fix ?: return null
    if (fix.safety != "safe" || !fix.auto) return null
    if (f.state != "open" && f.state != APPLY_FAILED) return null
    val runs = f.autoRuns ?: return "Safe: fleet runs this fix by itself unless automatic fixes are off."
    if (!runs) {
        val where = if (canApply) "fix it here" else "fix it from the desktop"
        if (f.attempts > 0) {
            val times = if (f.attempts == 1) "once" else "${f.attempts} times"
            return "Fleet tried this fix $times and stopped trying by itself; $where."
        }
        return "Fleet will not run this fix by itself (automatic fixes are off or paused); $where."
    }
    val mins = ((f.autoNextAt ?: nowSeconds) - nowSeconds + 59) / 60
    return if (mins <= 1) "Fleet runs this fix by itself on its next check." else "Fleet tries this fix again by itself in ~$mins min."
}

/** What a fixed finding's row says ran: the fix's summary, and how many tries it took. */
fun fixedLine(f: AutofixFinding): String {
    val what = f.fix?.summary?.takeIf { it.isNotBlank() } ?: "Fixed"
    return if (f.attempts > 1) "$what · ${f.attempts} tries" else what
}

/** A fix waiting on a person reads "Fix…"; one that failed reads "Try again…". */
fun fixLabel(f: AutofixFinding): String = if (f.failed) "Try again…" else "Fix…"

/**
 * A fix that ran under a minute ago is still running on the hub: Fix stays
 * off until its re-check, as the hub refuses a second apply that soon.
 */
fun fixRunning(f: AutofixFinding, nowSeconds: Long): Boolean =
    f.verifying && f.lastAttemptAt != null && nowSeconds - f.lastAttemptAt < FIX_RUNNING_SECS

private const val FIX_RUNNING_SECS = 60L
