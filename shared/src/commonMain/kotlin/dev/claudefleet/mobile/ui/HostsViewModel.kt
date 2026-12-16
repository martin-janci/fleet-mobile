package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.ConnectionStatus
import dev.claudefleet.mobile.data.HostActions
import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.model.HostLoad
import dev.claudefleet.mobile.model.HostRow
import dev.claudefleet.mobile.model.LoadLimits
import dev.claudefleet.mobile.model.hostLoad
import dev.claudefleet.mobile.model.dayLabel
import dev.claudefleet.mobile.model.isSetupToken
import dev.claudefleet.mobile.model.LoginTarget
import dev.claudefleet.mobile.model.loginShellCommand
import dev.claudefleet.mobile.model.setupTokenRenewal
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.ui.kit.StatusWord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One machine, as the Hosts screen draws it. */
data class HostLine(
    val alias: String,
    val reachable: Boolean,
    /** Null when the host has never been probed. `""` would be a version. */
    val claudeVersion: String?,
    val tmuxVersion: String?,
    /** How many of the fleet's sessions live here. */
    val sessions: Int,
    /** Hidden from the desktop sidebar. Shown here anyway; see the class comment. */
    val hidden: Boolean,
    /** `ssh` | `agent` — how the hub reaches it. */
    val transport: String,
    /** When the hub last reached it: what an unreachable row says it has been gone since. */
    val lastPingedAt: Long? = null,
    /** Of [sessions], how many need a person, and how many are working: the New layout's line. */
    val needsYou: Int = 0,
    val working: Int = 0,
    /** The round trip of the hub's last probe, in ms; null for `local` and from an older hub. */
    val latencyMs: Long? = null,
    /**
     * The hub's row, for its health sample: what [hostLoad] judges against a
     * clock the screen holds. Null in a line built by hand.
     */
    val row: HostRow? = null,
    /** The fleet's `health.*` limits [row] is judged against ([FleetState.loadLimits]). */
    val limits: LoadLimits = LoadLimits(),
)

/** [line]'s CPU, memory and disk now; null when the line carries no row. */
internal fun loadOf(line: HostLine, nowSeconds: Long): HostLoad? = line.row?.let { hostLoad(it, nowSeconds, line.limits) }

data class HostsUiState(
    val hosts: List<HostLine> = emptyList(),
    val status: ConnectionStatus = ConnectionStatus.Offline("not connected yet"),
    val refreshing: Boolean = false,
    val error: Friendly? = null,
    /** Hosts a Try again or Check now is probing right now. */
    val checking: Set<String> = emptySet(),
    /** [error] came from the re-list itself, so its banner offers Try again (14.12). */
    val listFailed: Boolean = false,
) {
    val isEmpty: Boolean get() = hosts.isEmpty()

    /**
     * Nothing listed because nothing has arrived yet, not because the fleet
     * has no hosts: "No hosts" then sent a new user off to add hosts they had.
     */
    val connecting: Boolean
        get() = hosts.isEmpty() && (status is ConnectionStatus.Offline || status is ConnectionStatus.Reconnecting)
}

/**
 * The machines: whether the hub can reach each one, what Claude and tmux it
 * found there, and how many sessions are on it.
 *
 * Read-only, and that is not an omission. Adding, removing and hiding a host
 * are fleet administration, which the hub refuses a client token, so the screen
 * offers none of them — the app never calls a tool it knows would be refused.
 *
 * A **hidden** host is listed rather than dropped. `hidden` is the desktop
 * sidebar's own "do not show me this", the desktop's Hosts view lists hidden
 * hosts too (it is where the toggle lives), and this app cannot unhide one. A
 * hidden host with live sessions would otherwise put those sessions on the
 * fleet list under a machine name with nowhere to look it up.
 */
class HostsViewModel(
    private val fleet: FleetState,
    private val scope: CoroutineScope,
    /** Try again and Check now on a row (New layout); null leaves the screen read-only. */
    private val actions: HostActions? = null,
) {
    private data class Local(
        val refreshing: Boolean = false,
        val error: Friendly? = null,
        val checking: Set<String> = emptySet(),
        val listFailed: Boolean = false,
    )

    private val local = MutableStateFlow(Local())

    val state: StateFlow<HostsUiState> =
        combine(fleet.hosts, fleet.sessions, fleet.status, local, fleet.loadLimits) { hosts, sessions, status, l, limits ->
            assemble(hosts, sessions, status, l, limits)
        }.stateIn(
            scope,
            SharingStarted.Eagerly,
            assemble(fleet.hosts.value, fleet.sessions.value, fleet.status.value, local.value, fleet.loadLimits.value),
        )


    /** Clear the banner. See [SessionsViewModel.dismissError]. */
    fun dismissError() {
        local.update { it.copy(error = null, listFailed = false) }
    }
    /**
     * Re-list. The rows stay put if it fails; the last picture is still the best one.
     *
     * Its three `update {}` calls each construct a fresh `Local(...)` rather
     * than `it.copy(...)`: `refresh()` owns the refreshing flag and the error
     * for the whole span between its first update and its last. Only
     * `checking` is carried over, because [check] runs alongside and owns it.
     * [dismissError] and [check] are read-modify-writes, because they can land
     * in the middle of that span and must not clobber whichever of these
     * three just ran.
     */
    fun refresh(): Job = scope.launch {
        local.update { Local(refreshing = true, checking = it.checking) }
        try {
            fleet.refresh()
            local.update { Local(checking = it.checking) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // Offline, the HubBanner already says so: no second banner (review 12-08 w34-3).
            val offline = fleet.status.value !is ConnectionStatus.Connected
            local.update { Local(error = if (offline) null else friendly(t), checking = it.checking, listFailed = true) }
        }
    }

    /**
     * Probe one host now: Try again on a lost host, Check now on one never
     * checked. A read on the host's side (`probe_host`), so it needs no write
     * token; the row says Checking… until the answer, then the re-list shows
     * what the probe found.
     */
    fun check(alias: String): Job? {
        val probe = actions ?: return null
        if (!fleet.capabilities.value.probeHost || alias in local.value.checking) return null
        return scope.launch {
            local.update { it.copy(checking = it.checking + alias, error = null, listFailed = false) }
            try {
                probe.probe(alias)
                fleet.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                local.update { it.copy(error = friendly(t), listFailed = false) }
            } finally {
                local.update { it.copy(checking = it.checking - alias) }
            }
        }
    }

    private fun assemble(
        hosts: List<HostRow>,
        sessions: List<SessionRow>,
        status: ConnectionStatus,
        l: Local,
        limits: LoadLimits,
    ): HostsUiState {
        val counts = sessions.groupingBy { it.hostAlias }.eachCount()
        val words = sessions.groupBy { it.hostAlias }.mapValues { (_, rows) -> rows.map { phoneWord(it) } }
        return HostsUiState(
            hosts = hosts.sortedWith(BY_ALIAS).map { host ->
                HostLine(
                    alias = host.alias,
                    reachable = host.reachable,
                    claudeVersion = host.claudeVersion?.takeIf { it.isNotBlank() },
                    tmuxVersion = host.tmuxVersion?.takeIf { it.isNotBlank() },
                    sessions = counts[host.alias] ?: 0,
                    hidden = host.hidden,
                    transport = host.transport,
                    lastPingedAt = host.lastPingedAt,
                    needsYou = words[host.alias]?.count { it == StatusWord.NEEDS_YOU } ?: 0,
                    working = words[host.alias]?.count { it == StatusWord.WORKING } ?: 0,
                    latencyMs = host.latencyMs,
                    row = host,
                    limits = limits,
                )
            },
            status = status,
            refreshing = l.refreshing,
            error = l.error,
            checking = l.checking,
            listFailed = l.listFailed,
        )
    }
}

/**
 * The hub's own order — `ORDER BY (alias='local') DESC, alias ASC` in
 * `store/hosts_accounts.rs` — reimposed here rather than inherited.
 *
 * `list_hosts` arrives sorted, but a `host:added` frame *appends* to the
 * snapshot (`FleetSnapshot.upsertHost`), so after one event the hub's order is
 * gone and the list reshuffles under a thumb on the next refetch. Sorting on
 * this side costs one pass and makes the order a property of the screen.
 * The New session form offers its hosts in the same order.
 */
internal val BY_ALIAS: Comparator<HostRow> =
    compareBy<HostRow>({ it.alias != LOCAL }, { it.alias })

/** The machine the hub itself runs on. */
private const val LOCAL = "local"

/**
 * What the hub's last probe found on [host], in words: "212 GB free · 16
 * CPUs · 64 GB memory". One line, read by the host's sheet and by Add a
 * project's Where step. Only what the hub sampled: a fact it never read is
 * left out, and null means it read none of them. The hub probes no
 * toolchains (a JDK, an SDK), so none is claimed.
 */
internal fun hostFacts(host: HostRow, logins: Boolean = true): String? = listOfNotNull(
    host.diskHomeFreeKb?.takeIf { it >= 0 }?.let { "${gigabytes(it)} free" },
    host.cpuCount?.takeIf { it > 0 }?.let { if (it == 1) "1 CPU" else "$it CPUs" },
    host.memTotalKb?.takeIf { it > 0 }?.let { "${gigabytes(it)} memory" },
    // Review M3: a signed-out login shows on the host even before a session lands on it.
    host.signedOutLogins.takeIf { logins && it.isNotEmpty() }?.let { out ->
        "signed out: " + out.joinToString(", ") { it.profile ?: "host login" }
    },
).joinToString(" · ").ifEmpty { null }

/** One signed-out login in the host sheet's Logins block: what it says, and the command that signs it in again. */
data class LoginLine(
    val text: String,
    val command: String,
    val token: Boolean = false,
    /** The login, for Sign in again (reviews w02-8 / w12-6). */
    val target: LoginTarget? = null,
)

/**
 * [host]'s signed-out logins for its sheet (review w23-2): "work · signed out
 * since 2 Nov", with the `claude /login` command to copy (the Control card's
 * [loginShellCommand]). The host's own login reads "Host login".
 */
internal fun loginLines(host: HostRow, offsetSeconds: (Long) -> Int): List<LoginLine> = host.signedOutLogins.map { l ->
    val since = if (l.since > 0) " since ${dayLabel(l.since, offsetSeconds(l.since))}" else ""
    // A setup token is renewed, not signed in again (review w12-3).
    val token = host.isSetupToken(l.profile)
    val text = if (token && l.profile != null) {
        "${l.profile} · setup token expired$since · ${setupTokenRenewal(host.alias, l.profile)}"
    } else {
        "${l.profile ?: "Host login"} · signed out$since"
    }
    val target = LoginTarget(host.alias, l.profile, token)
    LoginLine(text, target.command, token, target)
}

/**
 * [kb] kibibytes as "212 GB", or "3.4 GB" under ten; "0.2 GB" rather than
 * "0 GB" for a nearly full disk. The desktop's figure for the same host
 * (`hosts_view.ts` `gb`): binary gigabytes, rounded, not cut (review w47-2).
 */
internal fun gigabytes(kb: Long): String {
    val gb = kb / (1024.0 * 1024.0)
    if (gb >= 10) return "${kotlin.math.round(gb).toLong()} GB"
    val tenths = kotlin.math.round(gb * 10).toLong()
    return "${tenths / 10}.${tenths % 10} GB"
}
