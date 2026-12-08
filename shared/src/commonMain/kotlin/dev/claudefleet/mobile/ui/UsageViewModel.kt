package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.net.HubError
import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.data.UsageActions
import dev.claudefleet.mobile.model.AccountRow
import dev.claudefleet.mobile.model.AccountUsageSnapshot
import dev.claudefleet.mobile.model.AutoSwitchView
import dev.claudefleet.mobile.model.LoginTarget
import dev.claudefleet.mobile.model.signedOutByAccount
import dev.claudefleet.mobile.model.OrgDetail
import dev.claudefleet.mobile.model.ProjectRow
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.UsageReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The windows the Usage screen offers, as `usage_report`'s `since_secs`. */
enum class UsageWindow(val label: String, val seconds: Long) {
    Day("24 h", 86_400),
    Week("7 days", 7 * 86_400),
    Month("30 days", 30 * 86_400),
}

/** The Usage screen's big figure, and what it is a figure of. */
data class UsageHeadline(val costMicros: Long, val tokens: Long, val outputTokens: Long, val label: String)

/**
 * What was spent in the days the report lists: the sum of its `by_day`, the
 * hub's durable roll-up, labelled by those days ("24 h" spans two UTC days).
 * `usage_report`'s `total` and `by_host` are not that: they are the whole
 * lifetime cost of every session whose usage moved in the window, so a
 * three-week session that ran one turn today counts in full (review w07-1).
 * A report with no days (an older hub) shows `total` under its true name.
 */
fun usageHeadline(report: UsageReport): UsageHeadline {
    val days = report.byDay
    if (days.isEmpty()) {
        return UsageHeadline(report.total.costMicros, report.total.tokens, report.total.outputTokens, WHOLE_COST_LABEL)
    }
    val first = days.minOf { it.day }
    val last = days.maxOf { it.day }
    return UsageHeadline(
        costMicros = days.sumOf { it.costMicros },
        tokens = days.sumOf { it.inputTokens + it.outputTokens + it.cacheWriteTokens + it.cacheReadTokens },
        outputTokens = days.sumOf { it.outputTokens },
        label = if (first == last) "Spent on $first (UTC)" else "Spent $first to $last (UTC days)",
    )
}

const val WHOLE_COST_LABEL = "Whole cost of the sessions active in this time"

/** What an account's live sessions are doing, for its Accounts row (review 2026-11-03 F11). */
data class AccountSessions(val live: Int = 0, val paused: Int = 0)

/**
 * Each account's live sessions, by its uuid: neither lost nor a ghost, and
 * not a shell or an external pane (those carry no account). [AccountSessions.paused]
 * counts the ones paused on their login: at the account's limit or signed out.
 */
fun sessionsByAccount(rows: List<SessionRow>): Map<String, AccountSessions> =
    rows.asSequence()
        .filter { it.lostAt == null && it.status != "ghost" && it.kind != "shell" && it.kind != "external" }
        .mapNotNull { r -> r.accountUuid?.let { it to r } }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, rs) ->
            AccountSessions(
                live = rs.size,
                paused = rs.count { it.pausedOnLogin },
            )
        }

/** "2 sessions · 1 paused", or null for an account with none running. */
fun accountSessionsLine(s: AccountSessions?): String? {
    if (s == null || s.live == 0) return null
    val n = if (s.live == 1) "1 session" else "${s.live} sessions"
    return if (s.paused > 0) "$n · ${s.paused} paused" else n
}

data class UsageUiState(
    val available: Boolean = false,
    /** The hub has said what it serves; before that nothing reads as "not offered" (r13 P20). */
    val capsKnown: Boolean = false,
    val accountsAvailable: Boolean = false,
    /** This pairing may name an account (`set_account_nickname`, a full token). */
    val canRename: Boolean = false,
    /** This pairing may forbid an account for projects (`set_account_projects`, a full token). */
    val canSetProjects: Boolean = false,
    /** The fleet's projects, for an account's "Not for these projects" list. */
    val projects: List<ProjectRow> = emptyList(),
    /** The fleet's orgs, for "Not for these orgs" (read only where [canSetProjects]). */
    val orgs: List<OrgDetail> = emptyList(),
    val window: UsageWindow = UsageWindow.Week,
    val report: UsageReport? = null,
    val accounts: List<AccountRow> = emptyList(),
    /** Whether the hub serves the 5-hour and weekly limits (`account_usage`). */
    val limitsAvailable: Boolean = false,
    /** Each account's limits, by its uuid. */
    val limits: Map<String, AccountUsageSnapshot> = emptyMap(),
    /** Each account's live sessions, by its uuid ([sessionsByAccount]). */
    val sessions: Map<String, AccountSessions> = emptyMap(),
    /** Each account's signed-out logins, by its uuid, for Sign in again on its row (reviews w02-8 / w12-6). */
    val signedOut: Map<String, List<LoginTarget>> = emptyMap(),
    /** The person's answer to automatic switching; null until read or where the hub has no such tool. */
    val autoSwitch: AutoSwitchView? = null,
    /** The hub takes "continue after a switch" too. */
    val autoSwitchContinueAvailable: Boolean = false,
    /** This pairing may change it (a full token). */
    val canChangeAutoSwitch: Boolean = false,
    val loading: Boolean = false,
    val error: Friendly? = null,
)

/**
 * The fleet's ESTIMATED usage — the desktop's Usage page as far as the hub
 * serves it to a client: totals, by host, by day and the costliest sessions
 * over a chosen window, and the Claude accounts seen on the hosts with
 * their 5-hour and weekly limits where the hub serves them (`account_usage`,
 * read and kept fresh by the fleet connection, [FleetState.accountUsage]).
 */
class UsageViewModel(
    private val fleet: FleetState,
    private val actions: UsageActions,
    private val scope: CoroutineScope,
    private val canWrite: Boolean = true,
) {
    private data class Local(
        val window: UsageWindow = UsageWindow.Week,
        val report: UsageReport? = null,
        val accounts: List<AccountRow> = emptyList(),
        val autoSwitch: AutoSwitchView? = null,
        val orgs: List<OrgDetail> = emptyList(),
        val loading: Boolean = false,
        val error: Friendly? = null,
    )

    private val local = MutableStateFlow(Local())

    private val accountSessions = fleet.sessions.map(::sessionsByAccount).distinctUntilChanged()

    /** The fleet's projects with each account's signed-out logins, as one flow (combine takes five). */
    private val projectsAndLogins = combine(fleet.projects, fleet.hosts.map(::signedOutByAccount).distinctUntilChanged()) { p, s -> p to s }

    val state: StateFlow<UsageUiState> = combine(
        local,
        fleet.capabilities,
        fleet.accountUsage,
        accountSessions,
        projectsAndLogins,
    ) { l, caps, limits, sessions, (projects, signedOut) ->
        UsageUiState(
            signedOut = signedOut,
            available = caps.usage,
            capsKnown = caps.known,
            accountsAvailable = caps.accounts,
            canRename = canWrite && caps.accountNickname,
            canSetProjects = canWrite && caps.accountProjects,
            projects = projects,
            orgs = l.orgs,
            window = l.window,
            report = l.report,
            accounts = l.accounts,
            limitsAvailable = caps.accountUsage,
            limits = limits,
            sessions = sessions,
            autoSwitch = l.autoSwitch.takeIf { caps.autoSwitch },
            autoSwitchContinueAvailable = caps.autoSwitchContinue,
            canChangeAutoSwitch = canWrite && caps.autoSwitch,
            loading = l.loading,
            error = l.error,
        )
    }.stateIn(scope, SharingStarted.Eagerly, UsageUiState())

    private var follow: Job? = null

    /**
     * The screen is showing: read now, and again whenever the hub's
     * capabilities change what it serves, until [detach]. Discovery lands a
     * beat after the connection is ready, so a Usage screen opened before it
     * would otherwise read nothing and never try again.
     */
    fun attach() {
        if (follow?.isActive == true) return
        follow = scope.launch {
            fleet.capabilities
                .map { Triple(it.usage, it.accounts, it.autoSwitch) }
                .distinctUntilChanged()
                .collect { (usage, accounts, autoSwitch) -> if (usage || accounts || autoSwitch) read(withAccounts = true) }
        }
    }

    /** The screen is gone: stop following. What was read stays for the next visit. */
    fun detach() {
        follow?.cancel()
        follow = null
    }

    fun select(window: UsageWindow): Job = scope.launch {
        if (local.value.window == window) return@launch
        // The old window's totals never stand under the new chip, even when
        // the new read fails (review M6).
        local.update { it.copy(window = window, report = null) }
        read(withAccounts = false)
    }

    fun refresh(): Job = scope.launch { read(withAccounts = true) }

    /** Name [uuid] (blank clears); the row takes the hub's answer. */
    fun rename(uuid: String, nickname: String): Job = scope.launch {
        if (!state.value.canRename) return@launch
        try {
            val row = actions.setNickname(uuid, nickname.trim().ifEmpty { null })
            local.update { l -> l.copy(accounts = l.accounts.map { if (it.uuid == row.uuid) row else it }) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            local.update { it.copy(error = friendly(t)) }
        }
    }

    /**
     * Forbid [uuid] for exactly [projectIds] and every project of exactly
     * [orgIds], later ones too (empty clears a list, null keeps it): one
     * call, which the hub applies as one, so a Save is never half-applied
     * and two answers never race for the row. The row takes the hub's answer.
     */
    fun setAccountBlocks(uuid: String, projectIds: List<Long>?, orgIds: List<Long>?): Job = scope.launch {
        if (!state.value.canSetProjects || (projectIds == null && orgIds == null)) return@launch
        try {
            val row = actions.setAccountBlocks(uuid, projectIds?.distinct()?.sorted(), orgIds?.distinct()?.sorted())
            local.update { l -> l.copy(accounts = l.accounts.map { if (it.uuid == row.uuid) row else it }) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            local.update { it.copy(error = friendly(t)) }
        }
    }

    /** Change the person's automatic-switching answer; the screen takes the hub's. */
    fun setAutoSwitch(enabled: Boolean? = null, continueAfter: Boolean? = null): Job = scope.launch {
        if (!state.value.canChangeAutoSwitch) return@launch
        try {
            val view = actions.autoSwitch(enabled, continueAfter)
            local.update { it.copy(autoSwitch = view) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            local.update { it.copy(error = friendly(t)) }
        }
    }

    fun dismissError() {
        local.update { it.copy(error = null) }
    }

    private suspend fun read(withAccounts: Boolean) {
        val caps = fleet.capabilities.value
        local.update { it.copy(loading = true, error = null) }
        // Each read stands alone: a report that times out on a large fleet
        // still leaves the accounts and their meters (review w23-9). The
        // first failure is the banner's.
        var failure: Throwable? = null
        try {
            if (caps.usage) {
                val window = local.value.window
                try {
                    val report = actions.report(window.seconds)
                    local.update { if (it.window == window) it.copy(report = report) else it }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    failure = t
                }
            }
            if (withAccounts && caps.accounts) {
                try {
                    val accounts = actions.accounts()
                    local.update { it.copy(accounts = accounts) }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    if (failure == null) failure = t
                }
            }
            if (withAccounts && canWrite && caps.accountProjects) {
                // Quiet on failure: the org list only feeds the account dialog.
                val orgs = try {
                    actions.orgs().sortedBy { it.name.lowercase() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                if (orgs != null) local.update { it.copy(orgs = orgs) }
            }
            if (withAccounts && caps.autoSwitch) {
                // Quiet on failure: a pairing that speaks for no person is
                // refused it (a tool refusal hides the rows), and the rest of
                // the screen is still good. Any other failure keeps the last
                // answer, so a blip does not hide the switch (review 12-08 w34-7).
                try {
                    val view = actions.autoSwitch()
                    local.update { it.copy(autoSwitch = view) }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: HubError.Tool) {
                    local.update { it.copy(autoSwitch = null) }
                } catch (_: Throwable) {
                    // Kept as it was.
                }
            }
            failure?.let { t -> local.update { it.copy(error = friendly(t)) } }
        } finally {
            local.update { it.copy(loading = false) }
        }
    }
}

/** 1234 → "1.2k", 2_500_000 → "2.5M". */
internal fun compactCount(n: Long): String = when {
    // A unit steps up where its rounded figure would read 1000 ("1000k").
    n >= 999_950_000 -> oneDecimal(n / 1_000_000_000.0) + "B"
    n >= 999_950 -> oneDecimal(n / 1_000_000.0) + "M"
    n >= 1_000 -> oneDecimal(n / 1_000.0) + "k"
    else -> n.toString()
}

private fun oneDecimal(x: Double): String {
    val tenths = kotlin.math.round(x * 10).toLong()
    return if (tenths % 10 == 0L) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
}
