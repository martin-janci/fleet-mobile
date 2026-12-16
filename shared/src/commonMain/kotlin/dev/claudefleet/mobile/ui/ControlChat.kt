package dev.claudefleet.mobile.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.claudefleet.mobile.data.AgentActions
import dev.claudefleet.mobile.data.ChatFormActions
import dev.claudefleet.mobile.data.ConnectionStatus
import dev.claudefleet.mobile.data.ControlActions
import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.model.ConfirmRequest
import dev.claudefleet.mobile.model.ControlHandoff
import dev.claudefleet.mobile.model.FollowMark
import dev.claudefleet.mobile.model.followMarks
import dev.claudefleet.mobile.model.approvalWords
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.OperatorAccount
import dev.claudefleet.mobile.model.OperatorLoginView
import dev.claudefleet.mobile.model.leftPct
import dev.claudefleet.mobile.model.OperatorStatus
import dev.claudefleet.mobile.model.PinnedLogin
import dev.claudefleet.mobile.model.loginLabel
import dev.claudefleet.mobile.model.QueuedPrompt
import dev.claudefleet.mobile.model.queuedChipText
import dev.claudefleet.mobile.net.HubCapabilities
import dev.claudefleet.mobile.net.HubError
import dev.claudefleet.mobile.ui.components.ErrorBanner
import dev.claudefleet.mobile.ui.components.ScreenHeader
import dev.claudefleet.mobile.ui.components.isWebUrl
import dev.claudefleet.mobile.ui.kit.Atom
import dev.claudefleet.mobile.ui.kit.BottomSheet
import dev.claudefleet.mobile.ui.kit.SheetAction
import dev.claudefleet.mobile.ui.theme.Fleet
import dev.claudefleet.mobile.ui.theme.OrbitTokens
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop

/*
 * Control on the phone (redesign 9.8 and 14.7, the MobileControl board): the
 * fleet's coordinator as the Control tab itself rather than a row that opens
 * its session. The tab is Control's conversation under a "Control · N need
 * you" header with its views, and the calls Control waits on a person's yes
 * for (9.2's confirms) as cards above the composer, Approve and Deny, neither
 * pre-selected. A lesson's prompt and Missions' "New mission in Control"
 * wake it and land here too (AgentViewModel).
 */

/** Control's views across the top of the tab. Sessions and Missions open their own screens. */
enum class ControlView { Chat, Sessions, Missions, PullRequests }

data class ControlUiState(
    /** The hub offers the coordinator to this pairing at all. */
    val available: Boolean = false,
    /** `operator_status` answered at least once (or the hub has no such tool). */
    val known: Boolean = false,
    /** Control's session, when it has one that takes messages. */
    val sessionId: Long? = null,
    /** Why it cannot take one: `absent`, `lost`, `no_mcp`, `token_revoked`, `no_host`, `host_down`. */
    val blocked: String? = null,
    val host: String? = null,
    /** Under `host_down`: the host Control would move to, as the hub names it; null when none can take it. */
    val fallback: String? = null,
    val waking: Boolean = false,
    /** This device may answer Control's confirms (the hub lists both tools to it). */
    val canConfirm: Boolean = false,
    val confirms: List<ConfirmRequest> = emptyList(),
    /** Nonces with an answer in flight. */
    val answering: Set<String> = emptySet(),
    /** What Control handed on, oldest first, as chips (redesign 9.3): every receipt read, one per session; empty on a hub without the receipts. */
    val handoffs: List<HandoffChip> = emptyList(),
    /** The receipts themselves, for the threads list and the task graph card (claude-fleet #914). */
    val receipts: List<ControlHandoff> = emptyList(),
    /**
     * The journal's threads by key ([followMarks]): which ones Control still
     * follows (review w04-1). Null until read, and on a hub or a device the
     * journal is not for: then every thread counts as followed.
     */
    val follows: Map<String, FollowMark>? = null,
    /** "Watching CI on #476 and #477" ([watchingCiLine]); null while no handed-on PR's checks run. */
    val watchingCi: String? = null,
    val error: Friendly? = null,
    /** The stream to the hub is up: while it is not, nothing here can be asked. */
    val connected: Boolean = true,
    /** The last `operator_status` read failed: Control's state is unknown, not "not running". */
    val statusFailed: Boolean = false,
    /** A Retry ([ControlViewModel.refresh]) is reading Control's state again. */
    val refreshing: Boolean = false,
    /** A Restart ([ControlViewModel.restart]) is in flight. */
    val restarting: Boolean = false,
    /** The host and login a person chose for Control; null = Automatic (Martin, 2026-12-12). */
    val pinned: PinnedLogin? = null,
    /** The hub lets this device choose Control's login (`operator_login` is listed). */
    val loginChoosable: Boolean = false,
    /** The logins Control could take, read when the picker opens; null until then. */
    val logins: OperatorLoginView? = null,
    /** The picker is reading the logins. */
    val loadingLogins: Boolean = false,
    /** A choice ([ControlViewModel.chooseLogin]) is in flight: the hub restarts Control under it. */
    val choosingLogin: Boolean = false,
    /** Why the last list read failed, for the picker. A failed choice is [error]: the sheet is closed by then. */
    val loginError: String? = null,
    /** The hub refused this device the list (`E_FORBIDDEN`): it may not choose Control's login (review w24-1). */
    val loginsForbidden: Boolean = false,
    /**
     * Control has a session row, ready or not: the hub moves a Control whose
     * host is down or whose session is lost to a chosen login, so the picker
     * needs a row and not a conversation (review w16-5).
     */
    val hasSession: Boolean = false,
    /** The host Control's session is on, which is not always [host], its home (review w03-6). */
    val sessionHost: String? = null,
    /** The login Control runs under now, from the newest read that said so (review w16-4). */
    val current: OperatorAccount? = null,
) {
    /**
     * The picker may be offered: the hub has the tool, is up, and Control's
     * state is read. No session row is needed: the hub keeps a pin for
     * Control's next birth, as the desktop offers it (review w24-3).
     */
    val canChooseLogin: Boolean get() = loginChoosable && available && connected && known && blocked != "no_mcp" && !restarting && !waking

    /** This device may only look at the logins (`can_choose` false in the list answer, or the list refused). */
    val loginReadOnly: Boolean get() = logins?.canChoose == false || loginsForbidden

    /**
     * A row of the picker may be tapped: the list answered and lets this
     * device choose. Not known yet is not "may" (review w24-1).
     */
    val mayPickLogin: Boolean get() = logins?.canChoose == true && !loginsForbidden && !choosingLogin

    /** "Login: Paused · limit" while Control's login cannot take a turn; null otherwise. */
    val accountNote: String? get() = current?.takeIf { it.stopped }?.let {
        "Login: ${it.label?.takeIf(String::isNotBlank) ?: if (it.state == "limit") "at its limit" else "signed out"}"
    }

    /** Restart may be offered: Control has a session and the hub is up (Martin, 2026-12-09). */
    val canRestart: Boolean get() = available && connected && sessionId != null && !restarting && !waking

    /** Waking may help: nothing runs, or what ran is gone or lost its tools. */
    val canWake: Boolean get() = available && connected && !statusFailed && sessionId == null &&
        (blocked == null || blocked in WAKEABLE || movable)

    /** Control's host is down and the hub has somewhere else to start it: waking moves it there. */
    val movable: Boolean get() = blocked == "host_down" && fallback != null
}

/**
 * What the Control tab says before there is a conversation. A failed status
 * read is not "Control is not running" — nothing is known — and a hub that is
 * down is said to be down rather than asked about.
 */
internal fun controlWaitingLine(state: ControlUiState): String = when {
    !state.available -> "The hub does not offer Control to this device."
    !state.connected -> "Not connected to the hub. Control's state shows once it answers."
    state.waking -> "Waking Control…"
    state.statusFailed -> "Couldn't read Control's state."
    !state.known -> "Asking the hub about Control…"
    else -> controlBlockedLine(state.blocked, state.host, state.fallback)
}

private val WAKEABLE = setOf("absent", "lost", "no_mcp")

/** Lost or ghosted: a row nobody can talk to any more. */
private fun gone(row: SessionRow): Boolean = row.lostAt != null || row.status == "ghost"

/** The blocked state in words, and what the person can do about it. */
fun controlBlockedLine(blocked: String?, host: String?, fallback: String? = null): String {
    val on = host?.let { " ($it)" }.orEmpty()
    return when (blocked) {
        null, "absent" -> "Control is not running. Wake it to start the chat."
        // The hub restarts a lost Control by itself (`recovery.auto_restore`,
        // claude-fleet #913) and tells it what happened; Wake does it now.
        "lost" -> "Control's session was lost. Fleet restarts it by itself within a minute or two and tells it what happened; Wake restarts it now."
        "no_mcp" -> "Control cannot reach the hub's tools. Waking it restarts it with them."
        // Review 12-08 w56-1: the places that can fix it, and an expired token is not a revocation.
        "token_revoked" -> "Control's token was revoked or expired. Replace Control from the desktop's Control panel: it starts a new session with a new token."
        "no_host" -> "Control's host isn't in this fleet. Add that host, or have the hub's operator start the hub with --operator-host <alias>."
        // The desktop moves it without asking; the phone offers the same move
        // as its one button, since nothing else here can unstick it.
        "host_down" -> if (fallback != null) {
            "Control's host$on does not answer. Move it to $fallback to keep working; its conversation so far stays on ${host ?: "the old host"}."
        } else {
            "Control's host$on does not answer. It comes back when the host does."
        }
        // The hub's own word for it is not a sentence; it stays off the screen.
        else -> "Control cannot take a message right now."
    }
}

/**
 * Control's state on the phone. [attach] while the tab shows: it reads
 * `operator_status` once, and Control's confirms and handoffs on each
 * `confirm:changed` / `handoff:changed` frame, with a poll every [pollMs] as
 * the net under a lost frame. [wake] is the
 * one write, and only on a tap: `ensure_operator` may start a session.
 */
class ControlViewModel(
    private val fleet: FleetState,
    private val actions: ControlActions,
    private val agent: AgentActions,
    private val scope: CoroutineScope,
    private val canWrite: Boolean,
    private val pollMs: Long = CONFIRM_POLL_MS,
) {
    private data class Local(
        val known: Boolean = false,
        val status: OperatorStatus? = null,
        val woken: Long? = null,
        val waking: Boolean = false,
        val confirms: List<ConfirmRequest> = emptyList(),
        val answering: Set<String> = emptySet(),
        val handoffs: List<ControlHandoff> = emptyList(),
        val follows: Map<String, FollowMark>? = null,
        val error: Friendly? = null,
        val statusFailed: Boolean = false,
        /** Confirms put away on this phone ([hide]); the hub still has them, and the desktop still answers them. */
        val hidden: Set<String> = emptySet(),
        val refreshing: Boolean = false,
        val restarting: Boolean = false,
        val logins: OperatorLoginView? = null,
        val loadingLogins: Boolean = false,
        val choosingLogin: Boolean = false,
        val loginError: String? = null,
        val loginsForbidden: Boolean = false,
    )

    private val local = MutableStateFlow(Local())

    /**
     * Counts list reads and choices: a list answer that a later read or a
     * pick overtook is dropped, so an older pin is not put back on the chip
     * (review w24-1).
     */
    private var loginReads = 0L
    private var loop: Job? = null

    val state: StateFlow<ControlUiState> =
        combine(local, fleet.capabilities, fleet.sessions, fleet.status) { l, caps, rows, status -> assemble(l, caps, rows, status) }
            .stateIn(scope, SharingStarted.Eagerly, assemble(local.value, fleet.capabilities.value, fleet.sessions.value, fleet.status.value))

    private fun assemble(l: Local, caps: HubCapabilities, rows: List<SessionRow>, status: ConnectionStatus): ControlUiState {
        val available = canWrite && caps.agent
        val op = l.status
        // A session the fleet now lists as lost or gone is not one to talk to
        // (its host rebooted, its agent was killed): the tab shows the
        // blocked state, and [attach] re-reads Control's status.
        val sessionId = (op?.session?.id?.takeIf { op.ready } ?: l.woken)?.takeUnless { id -> rows.firstOrNull { it.id == id }?.let(::gone) == true }
        return ControlUiState(
            available = available,
            known = l.known || !caps.operatorStatus,
            sessionId = if (available) sessionId else null,
            blocked = op?.blocked?.takeIf { sessionId == null },
            // Under `host_down` the host that does not answer is the one
            // Control's session lives on, which can differ from the
            // configured home the hub names as `host` (2026-10-15: the phone
            // blamed mefistos, which was up, for a session elsewhere).
            host = op?.session?.hostAlias?.takeIf { op.blocked == "host_down" && it.isNotEmpty() } ?: op?.host,
            fallback = op?.fallback?.takeIf { sessionId == null && op.blocked == "host_down" },
            waking = l.waking,
            canConfirm = caps.confirms,
            confirms = if (caps.confirms) l.confirms.filterNot { it.nonce in l.hidden } else emptyList(),
            answering = l.answering,
            handoffs = if (caps.handoffs) handoffChips(l.handoffs, rows, limit = HANDOFFS_SHOWN) else emptyList(),
            receipts = if (caps.handoffs) l.handoffs else emptyList(),
            follows = l.follows.takeIf { caps.controlJournal },
            watchingCi = if (caps.handoffs) watchingCiLine(l.handoffs, rows) else null,
            error = l.error,
            connected = status is ConnectionStatus.Connected,
            statusFailed = l.statusFailed,
            refreshing = l.refreshing,
            restarting = l.restarting,
            pinned = op?.pinned,
            hasSession = available && (sessionId != null || op?.session != null),
            sessionHost = op?.session?.hostAlias?.takeIf { it.isNotEmpty() },
            current = op?.account ?: l.logins?.current,
            loginChoosable = caps.operatorLogin,
            logins = l.logins,
            loadingLogins = l.loadingLogins,
            choosingLogin = l.choosingLogin,
            loginError = l.loginError,
            loginsForbidden = l.loginsForbidden,
        )
    }

    /** Follow Control while its tab shows. */
    fun attach(): Job {
        loop?.cancel()
        return scope.launch {
            // Read again whenever what the answer depends on moves: the hub
            // coming back (a read made while it was down failed), or a
            // reconnect to a hub that now lists `operator_status`. The first
            // value is the read below, so it is skipped.
            launch {
                combine(fleet.capabilities, fleet.status) { caps, status -> caps.operatorStatus to (status is ConnectionStatus.Connected) }
                    .distinctUntilChanged()
                    .drop(1)
                    .collect { (_, up) ->
                        if (up) {
                            readStatus()
                            // Frames missed while the stream was down are not replayed to this read.
                            if (fleet.capabilities.value.confirms) readConfirms()
                            if (fleet.capabilities.value.handoffs) readHandoffs()
                        }
                    }
            }
            // Control's own session going away under the tab (its host
            // rebooted, its agent was killed): read its status again rather
            // than keep showing a conversation nobody is in.
            launch {
                // The id the fleet has listed: a row that was there and is no
                // longer was killed (the hub moved Control to another host,
                // here or from the desktop). An id not listed yet at a cold
                // start is not that (review w03-3).
                var listed: Long? = null
                combine(fleet.sessions, local) { rows, l ->
                    val id = l.status?.takeIf { it.ready }?.session?.id ?: l.woken
                    val row = rows.firstOrNull { it.id == id }
                    when {
                        id == null -> false
                        row != null -> { listed = id; gone(row) }
                        else -> listed == id
                    }
                }
                    .distinctUntilChanged()
                    .collect { lost ->
                        if (lost) {
                            local.update { it.copy(woken = null) }
                            readStatus()
                            // Mid-move the hub still names the old session.
                            readAgainLater()
                        }
                    }
            }
            // A call waiting for a person is read the moment the hub says so,
            // not up to a poll later; the poll below stays as the net for a
            // hub that sends no `confirm:changed`, and for a lost frame.
            launch {
                fleet.confirmChanges.collect {
                    if (fleet.capabilities.value.confirms && fleet.status.value is ConnectionStatus.Connected) readConfirms()
                }
            }
            // Handoffs likewise, on `handoff:changed` (review w19-5).
            launch {
                fleet.handoffChanges.collect {
                    if (fleet.capabilities.value.handoffs && fleet.status.value is ConnectionStatus.Connected) readHandoffs()
                }
            }
            readStatus()
            // Every tick checks the capabilities, rather than the loop ending
            // when they are not known yet (a cold start before `tools/list`
            // answered): then handoffs and confirms were never read again.
            while (isActive) {
                // Offline or stopped (the app went to the background): no call
                // can land, so the tick waits for the next one (review r16).
                if (fleet.status.value is ConnectionStatus.Connected) {
                    if (fleet.capabilities.value.confirms) readConfirms()
                    if (fleet.capabilities.value.handoffs) readHandoffs()
                }
                delay(pollMs)
            }
        }.also { loop = it }
    }

    fun detach() {
        loop?.cancel()
        loop = null
        later?.cancel()
        later = null
    }

    private var later: Job? = null

    /**
     * Read Control's state again in a while: after a restart or a move that
     * may still be running, one read at once says what was true before it
     * ended (review w03-3).
     */
    private fun readAgainLater() {
        later?.cancel()
        later = scope.launch {
            for (wait in READ_AGAIN_MS) {
                delay(wait)
                if (fleet.status.value is ConnectionStatus.Connected) readStatus()
            }
        }
    }

    /** Re-read Control's state, as after a reconnect or a pull — and the Retry under a failed read. */
    fun refresh(): Job = scope.launch {
        local.update { it.copy(error = null, refreshing = true) }
        try {
            readStatus()
            if (fleet.capabilities.value.confirms) readConfirms()
            if (fleet.capabilities.value.handoffs) readHandoffs()
        } finally {
            local.update { it.copy(refreshing = false) }
        }
    }

    /**
     * Read Control's state once if nothing has read it yet: for a place
     * outside the tab that needs to know whether Control runs (a mission's
     * Steer box), without following it.
     */
    fun ensureKnown(): Job? {
        if (local.value.known) return null
        return scope.launch { readStatus() }
    }

    /** Wake Control: the one tap that may start its session. */
    fun wake(): Job? {
        if (!state.value.canWake || local.value.waking) return null
        local.update { it.copy(waking = true, error = null) }
        return scope.launch {
            try {
                val row = agent.ensureOperator()
                local.update { it.copy(waking = false, woken = row.id) }
                readStatus()
            } catch (e: CancellationException) {
                local.update { it.copy(waking = false) }
                throw e
            } catch (t: Throwable) {
                // Nothing was sent: a start that outlasted the call is still starting (review 12-08 w56-8).
                val words = if (mayHaveRun(t)) {
                    Friendly("Control may still be starting", "Wait a moment; this screen updates when it is up. Wake again only if it doesn't.", isError = true, details = explain(t))
                } else {
                    friendly(t)
                }
                local.update { it.copy(waking = false, error = words) }
                // Starting a session can outlast the call's timeout and still
                // land: ask what is true now rather than say "not running".
                readStatus()
                // It did land: no failure banner over a running Control (review w17-6).
                if (local.value.status?.ready == true) local.update { it.copy(error = null) }
            }
        }
    }

    /**
     * Restart Control's session by hand (Martin, 2026-12-09): for a Control
     * that still looks ready but is stuck. Only on a confirmed tap. The hub
     * keeps the row and resumes the conversation, so the tab stays on it.
     */
    fun restart(): Job? {
        val id = state.value.sessionId
        if (id == null || !state.value.canRestart) return null
        local.update { it.copy(restarting = true, error = null) }
        return scope.launch {
            try {
                actions.restart(id)
                local.update { it.copy(restarting = false) }
            } catch (e: CancellationException) {
                local.update { it.copy(restarting = false) }
                throw e
            } catch (t: Throwable) {
                val words = if (mayHaveRun(t)) {
                    Friendly("Control may still be restarting", "Wait a moment; this screen updates when it is back. Restart again only if it doesn't.", isError = true, details = explain(t))
                } else {
                    friendly(t)
                }
                local.update { it.copy(restarting = false, error = words) }
                if (mayHaveRun(t)) readAgainLater()
            }
            readStatus()
        }
    }

    /** Read the logins Control could run under, for the picker (Martin, 2026-12-12). */
    fun loadLogins(): Job? {
        if (!state.value.canChooseLogin || local.value.loadingLogins) return null
        local.update { it.copy(loadingLogins = true, loginError = null) }
        val read = ++loginReads
        return scope.launch {
            try {
                val v = actions.logins()
                local.update { if (read == loginReads) it.copy(loadingLogins = false, loginsForbidden = false).withLogins(v) else it.copy(loadingLogins = false) }
            } catch (e: CancellationException) {
                local.update { it.copy(loadingLogins = false) }
                throw e
            } catch (t: Throwable) {
                // A device the hub does not let choose is shown the read-only
                // picker, not an error (review w24-1); any other failure is
                // the hub's reason, not only "The hub refused that" (review w03-2).
                if (t is HubError.Tool && t.code == "E_FORBIDDEN") {
                    local.update { it.copy(loadingLogins = false, loginsForbidden = true) }
                } else {
                    local.update { it.copy(loadingLogins = false, loginError = friendly(t).line()) }
                }
            }
        }
    }

    /**
     * Pin Control to [login], or Automatic for null. Only on a tap. The hub
     * restarts Control under a pinned login (the same conversation on its own
     * host); Automatic moves nothing.
     */
    fun chooseLogin(login: PinnedLogin?): Job? {
        if (!state.value.canChooseLogin || local.value.choosingLogin) return null
        // A list answer still on its way is older than this pick (review w24-1).
        loginReads++
        local.update { it.copy(choosingLogin = true, loginError = null) }
        return scope.launch {
            try {
                val v = actions.chooseLogin(login)
                local.update { it.copy(choosingLogin = false).withLogins(v) }
                readStatus()
            } catch (e: CancellationException) {
                local.update { it.copy(choosingLogin = false) }
                throw e
            } catch (t: Throwable) {
                // The sheet closed on the tap, so the failure goes to the
                // tab's banner, with the hub's reason (reviews w03-1, w16-3, w19-1).
                val words = if (mayHaveRun(t)) {
                    Friendly("Control may still be moving", "Wait a moment; this screen updates when it is back. Choose again only if it doesn't.", isError = true, details = explain(t))
                } else if (controlMovedElsewhere(t)) {
                    // Not a refusal: the move happened, to another host (review w24-2).
                    Friendly("Control started elsewhere", (t as HubError.Tool).message, isError = true, details = explain(t))
                } else {
                    loginChoiceRefused(t) ?: friendly(t)
                }
                local.update { it.copy(choosingLogin = false) }
                readStatus()
                // What the hub holds now: the choice and where Control runs
                // come from a fresh list, not from what was tapped.
                try {
                    val v = actions.logins()
                    local.update { it.withLogins(v) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // The failed choice is what is said.
                }
                local.update { it.copy(error = words) }
                if (mayHaveRun(t)) readAgainLater()
            }
        }
    }

    /**
     * A list answer, and its `pinned` and `current` into the kept status: it
     * is newer than the status read when the tab opened, and the chip, the
     * tick and the Automatic row follow it (reviews w03-4, w16-2). A status
     * read after it is newer again.
     */
    private fun Local.withLogins(v: OperatorLoginView): Local =
        copy(logins = v, status = status?.copy(pinned = v.pinned, account = v.current ?: status.account))

    /**
     * Confirms this phone answered with no answer back ([mayHaveRun]): the
     * hub may have kept that first answer, so a later "not recorded" is this
     * phone's own earlier tap, not another device's (review w39-3). Kept with
     * that first answer (true: an approval), so the line can name it (w46-5).
     */
    private val mayHaveAnswered = mutableMapOf<String, Boolean>()

    /** What a confirm answer the hub did not record says, given whether this phone's earlier answer may be the one it kept. */
    private fun notRecordedFor(nonce: String, approved: Boolean): Friendly =
        mayHaveAnswered.remove(nonce)?.let { first -> firstAnswerMayHaveCounted(approved, first) } ?: notRecorded(approved)

    /** Approve or deny one of Control's calls; only on a tap, never pre-selected. */
    fun answer(nonce: String, approved: Boolean): Job? {
        val s = state.value
        if (!s.canConfirm || nonce in s.answering || s.confirms.none { it.nonce == nonce }) return null
        local.update { it.copy(answering = it.answering + nonce, error = null) }
        return scope.launch {
            try {
                val recorded = actions.answer(nonce, approved)
                // Gone either way: answered now, or already answered or expired elsewhere.
                local.update { l -> l.copy(confirms = l.confirms.filterNot { it.nonce == nonce }, answering = l.answering - nonce) }
                // The hub keeps the FIRST answer. False means the desktop got
                // there first or the request expired: this tap counted for
                // nothing, and the person must not believe it did.
                if (!recorded) {
                    local.update { it.copy(error = notRecordedFor(nonce, approved)) }
                } else {
                    mayHaveAnswered.remove(nonce)
                }
            } catch (e: CancellationException) {
                local.update { it.copy(answering = it.answering - nonce) }
                throw e
            } catch (t: Throwable) {
                if (confirmGone(t)) {
                    // The hub no longer knows this call: answered elsewhere or
                    // expired. It goes, as a refused answer does, rather than
                    // staying up with buttons that can only fail again.
                    local.update { l ->
                        l.copy(confirms = l.confirms.filterNot { it.nonce == nonce }, answering = l.answering - nonce, error = notRecordedFor(nonce, approved))
                    }
                } else {
                    // An answer is a write: one whose outcome is unknown says so (review w39-3).
                    // The first answer is the one the hub keeps: a later lost one does not replace it.
                    if (mayHaveRun(t) && nonce !in mayHaveAnswered) mayHaveAnswered[nonce] = approved
                    local.update { it.copy(answering = it.answering - nonce, error = friendlyWrite(t, answerMayHaveReached(approved))) }
                }
            }
        }
    }

    /**
     * Put one confirm away on this phone, unanswered: the way out of a card
     * whose answer keeps failing. The hub still holds it and the desktop can
     * still answer it; the call waits until someone does or it expires.
     */
    fun hide(nonce: String) {
        if (nonce in local.value.answering) return
        local.update { it.copy(hidden = it.hidden + nonce) }
    }

    fun dismissError() {
        local.update { it.copy(error = null) }
    }

    private suspend fun readStatus() {
        if (!fleet.capabilities.value.operatorStatus) return
        try {
            val status = actions.status()
            local.update { it.copy(known = true, status = status, woken = if (status.ready) null else it.woken, statusFailed = false) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            local.update { it.copy(known = true, error = friendly(t), statusFailed = true) }
        }
    }

    private suspend fun readConfirms() {
        try {
            val confirms = actions.confirms()
            local.update { it.copy(confirms = confirms) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Read again on the next tick; a confirm that waits is not lost.
        }
    }

    private var followsTick = 0

    private suspend fun readHandoffs() {
        try {
            val handoffs = actions.handoffs(HANDOFFS_SHOWN)
            local.update { it.copy(handoffs = handoffs) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Keep what is shown; the next tick reads again.
        }
        // What Control still follows moves slowly (a thread goes quiet after
        // hours): read with every [FOLLOWS_EVERY]th handoffs read, not each tick.
        if (fleet.capabilities.value.controlJournal && followsTick++ % FOLLOWS_EVERY == 0) readFollows()
    }

    private suspend fun readFollows() {
        try {
            val follows = followMarks(actions.follows())
            local.update { it.copy(follows = follows) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Not this device's journal (E_FORBIDDEN), or a failed read: every thread counts as followed.
        }
    }

    companion object {
        /**
         * The safety net under `confirm:changed` and `handoff:changed`, which
         * say each change at once: a hub without them, a lost frame (review w19-5).
         */
        const val CONFIRM_POLL_MS = 30_000L

        /** How many receipts Control reads, and how many chips it draws. */
        const val HANDOFFS_SHOWN = 20
        const val CHIPS_SHOWN = 3

        /** Control's follows are read with one handoffs read in this many. */
        const val FOLLOWS_EVERY = 8

        /** The waits of the reads after a restart or a move that may still run: 5 s, then 30 s in all. */
        val READ_AGAIN_MS = listOf(5_000L, 25_000L)
    }
}

const val CONTROL_VIEW_TAG = "control.view."
const val CONTROL_WAKE_TAG = "control.wake"
const val CONFIRM_CARD_TAG = "control.confirm."
/**
 * The hub's answer to a login choice whose host stopped being usable on the
 * way: Control was started, but on another host ("Control could not be
 * started on X: it runs on Y now"). Not a refusal: something moved (review w24-2).
 */
internal fun controlMovedElsewhere(t: Throwable): Boolean =
    t is HubError.Tool && t.code == "E_INVALID_STATE" && t.message.startsWith("Control could not be started on") && " runs on " in t.message

/**
 * A login choice the hub said no to, in its own sentence: a strict start
 * refused as `E_HOST_OFFLINE` ("Control cannot be started on X now: … Nothing
 * was changed") may be no outage at all (claude missing, an org), and the
 * fixed "The host is offline / It answers again once it is back" suggested
 * the pick was kept and waited; `E_CONFLICT` is a move made meanwhile, not a
 * refusal (review w48-3). Null for anything [friendly] words better.
 */
internal fun loginChoiceRefused(t: Throwable): Friendly? {
    if (t !is HubError.Tool) return null
    return when (t.code) {
        "E_CONFLICT" -> Friendly("Control was moved meanwhile", t.message, isError = true, details = explain(t))
        in LOGIN_CHOICE_REFUSALS -> Friendly("Control was not moved", t.message, isError = true, details = explain(t))
        else -> null
    }
}

private val LOGIN_CHOICE_REFUSALS = setOf("E_HOST_OFFLINE", "E_AGENT_OFFLINE", "E_INVALID_STATE", "E_INVALID")

/** An answer that failed because the hub no longer has the confirm: answered elsewhere, or expired. */
internal fun confirmGone(t: Throwable): Boolean = t is HubError.Tool && t.code in CONFIRM_GONE_CODES

private val CONFIRM_GONE_CODES = setOf("E_NOTFOUND", "E_CONFLICT", "E_EXPIRED")

/** What a confirm answer the hub refused says: answered elsewhere first, or expired. */
internal fun notRecorded(approved: Boolean): Friendly = Friendly(
    "Already answered or expired",
    "Your ${if (approved) "approval" else "denial"} was not recorded — the request was answered on another device first, or it had expired.",
    isError = false,
)

private fun answerWord(approved: Boolean) = if (approved) "approval" else "denial"

/** [friendlyWrite]'s next step for a confirm answer whose answer was lost: the card stays up, and there is no conversation to check (review w46-5). */
internal fun answerMayHaveReached(approved: Boolean): String =
    "Your ${answerWord(approved)} may have reached the hub, which keeps the first answer it gets. Answering again changes nothing if it did."

/**
 * A confirm answer not recorded after this phone's own earlier answer
 * ([first]: an approval) was lost on the way back: that one may be the
 * answer the hub kept (review w39-3), and the line names it (w46-5).
 */
internal fun firstAnswerMayHaveCounted(approved: Boolean, first: Boolean): Friendly = Friendly(
    "Already answered",
    "This ${answerWord(approved)} was not recorded. Your earlier ${answerWord(first)} from this phone may already have counted: the hub keeps the first answer it gets.",
    isError = false,
)

const val CONFIRM_APPROVE_TAG = "control.confirm.approve."
const val CONFIRM_DENY_TAG = "control.confirm.deny."
const val CONFIRM_HIDE_TAG = "control.confirm.hide."
const val CONFIRM_TITLE_TAG = "control.confirm.title."
const val CONFIRM_BODY_TAG = "control.confirm.body."
const val CONFIRM_DETAILS_TAG = "control.confirm.details."
const val CONTROL_RETRY_TAG = "control.retry"
const val CONTROL_FORM_CLOSE_TAG = "control.form.close."

const val CONTROL_RESTART_TAG = "control.restart"

/**
 * Restart in Control's header (Martin, 2026-12-09): restarts Control's own
 * session after one confirm, for a Control that looks ready but is stuck.
 * The conversation continues: the hub keeps the row and resumes it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ControlRestartAction(state: ControlUiState, onRestart: () -> Unit) {
    if (!state.canRestart && !state.restarting) return
    var asking by remember { mutableStateOf(false) }
    TextButton(
        onClick = { asking = true },
        enabled = state.canRestart,
        modifier = Modifier.testTag(CONTROL_RESTART_TAG),
    ) { Text(if (state.restarting) "Restarting…" else "Restart") }
    if (asking) {
        BottomSheet(
            title = "Restart Control?",
            meta = "Restarts Control's session${(state.sessionHost ?: state.host)?.let { " on $it" }.orEmpty()}. Use it when Control is stuck or not answering. Its conversation continues.",
            onDismiss = { asking = false },
            primary = SheetAction("Restart", onClick = { asking = false; onRestart() }),
        ) {}
    }
}

const val CONTROL_LOGIN_TAG = "control.login"
const val CONTROL_LOGIN_AUTO_TAG = "control.login.auto"
const val CONTROL_LOGIN_CHOICE_TAG = "control.login.choice."
const val CONTROL_LOGIN_CURRENT_TAG = "control.login.current"
const val CONTROL_LOGIN_READONLY_TAG = "control.login.readonly"

/** The header's subtitle, with what stops Control's login when something does (review w16-4). */
fun controlSubtitle(subtitle: String?, state: ControlUiState): String? =
    listOfNotNull(subtitle, state.accountNote).joinToString(" · ").takeIf { it.isNotEmpty() }

/**
 * Login in Control's header (Martin, 2026-12-12: "choose by hand where the
 * fleet operator signs in, or which account"): Automatic, or a host and
 * login Control is pinned to. The sheet lists Automatic, the logins it can
 * take with each account's headroom, and the ones it cannot, with why.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ControlLoginAction(
    state: ControlUiState,
    onOpen: () -> Unit,
    onChoose: (PinnedLogin?) -> Unit,
) {
    if (!state.canChooseLogin && !state.choosingLogin) return
    var open by remember { mutableStateOf(false) }
    val chip = state.pinned?.let { loginLabel(it.hostAlias, it.profile) } ?: "Automatic"
    TextButton(
        onClick = { open = true; onOpen() },
        enabled = state.canChooseLogin,
        modifier = Modifier.testTag(CONTROL_LOGIN_TAG),
    ) { Text(if (state.choosingLogin) "Switching…" else "Login: $chip", maxLines = 1) }
    if (open) {
        BottomSheet(
            title = "Control's login",
            meta = if (state.loginReadOnly) {
                "Which host and account Control signs in with."
            } else {
                "Which host and account Control signs in with. A login you choose restarts Control there and is kept, also at its limit."
            },
            onDismiss = { open = false },
            scrollable = true,
        ) {
            val pick: (PinnedLogin?) -> Unit = { open = false; onChoose(it) }
            val v = state.logins
            val may = state.mayPickLogin
            if (state.loginReadOnly) {
                Text(
                    "Only the fleet admin's device can change Control's login.",
                    color = Fleet.colors.fgMuted,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).testTag(CONTROL_LOGIN_READONLY_TAG),
                )
            }
            // A pin is a preference: where Control runs can differ (review w16-4).
            val current = state.current?.takeIf { it.hostAlias.isNotEmpty() }
            current?.let {
                val standing = it.label?.takeIf { _ -> it.state != "ok" && it.state.isNotEmpty() }?.let { l -> " ($l)" }.orEmpty()
                Text(
                    "Runs now as ${loginLabel(it.hostAlias, it.profile)}$standing",
                    color = Fleet.colors.fgMuted,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).testTag(CONTROL_LOGIN_CURRENT_TAG),
                )
            }
            LoginRow(
                label = "Automatic",
                hint = "fleet chooses",
                selected = state.pinned == null,
                enabled = may,
                tag = CONTROL_LOGIN_AUTO_TAG,
                // Only once the list is read (`may`), whose pin is the newest.
                onClick = { if (state.pinned != null) pick(null) else open = false },
            )
            when {
                state.loadingLogins -> Text("Loading logins…", modifier = Modifier.padding(12.dp))
                v != null -> {
                    v.choices.forEachIndexed { i, c ->
                        val mine = state.pinned?.let { it.hostAlias == c.hostAlias && it.profile == c.profile } == true
                        // Chosen, and Control does not run under it: the tap asks again.
                        val inForce = current == null || (current.hostAlias == c.hostAlias && current.profile == c.profile)
                        LoginRow(
                            label = loginLabel(c.hostAlias, c.profile) + (c.email?.let { " ($it)" } ?: ""),
                            hint = c.usedPct?.let { "${leftPct(it)}% left" } ?: "",
                            selected = mine,
                            enabled = may,
                            tag = CONTROL_LOGIN_CHOICE_TAG + i,
                            onClick = { if (mine && inForce) open = false else pick(PinnedLogin(c.hostAlias, c.profile)) },
                        )
                    }
                    v.unavailable.forEach { u ->
                        LoginRow(
                            label = if (u.host) u.hostAlias else loginLabel(u.hostAlias, u.profile),
                            hint = u.why,
                            selected = false,
                            enabled = false,
                            tag = null,
                            onClick = {},
                            stacked = true,
                        )
                    }
                }
            }
            state.loginError?.let { Text(it, color = Fleet.colors.danger, modifier = Modifier.padding(12.dp)) }
        }
    }
}

@Composable
private fun LoginRow(
    label: String,
    hint: String,
    selected: Boolean,
    enabled: Boolean,
    tag: String?,
    onClick: () -> Unit,
    /** The hint is a sentence (why a login cannot be taken): under the label, not beside it (review w03-7). */
    stacked: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected }
            .let { if (tag != null) it.testTag(tag) else it }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val name = (if (selected) "✓ " else "") + label
        val ink = if (enabled || selected) Fleet.colors.fg else Fleet.colors.fgMuted
        if (stacked) {
            Column(Modifier.weight(1f)) {
                Text(name, color = ink)
                if (hint.isNotEmpty()) Text(hint, style = Fleet.type.textSm, color = Fleet.colors.fgMuted)
            }
        } else {
            Text(name, modifier = Modifier.weight(1f), color = ink)
            if (hint.isNotEmpty()) Text(hint, color = Fleet.colors.fgMuted, maxLines = 1)
        }
    }
}

/** The header of the Control tab: "Control · N need you", and its views below. */
@Composable
fun ControlHeader(subtitle: String?, views: @Composable () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    ScreenHeader(
        title = "Control",
        subtitle = subtitle,
        actions = actions,
        modifier = Modifier.semantics { heading() },
        below = { views() },
    )
}

/** Chat, Sessions N, Missions N: the board's view tabs. Chat is this tab; the others open their screens. */
@Composable
fun ControlViews(
    sessions: Int?,
    missions: Int?,
    onSessions: () -> Unit,
    onMissions: (() -> Unit)?,
    pullRequests: Int? = null,
    onPullRequests: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Where the person is: no click, nothing to announce as an action.
        ViewPill("Chat", selected = true, tag = ControlView.Chat, onClick = null)
        ViewPill(listOfNotNull("Sessions", sessions?.toString()).joinToString(" "), selected = false, tag = ControlView.Sessions, onClick = onSessions)
        if (onMissions != null) {
            ViewPill(listOfNotNull("Missions", missions?.toString()).joinToString(" "), selected = false, tag = ControlView.Missions, onClick = onMissions)
        }
        // MobileControl: "Chat | Sessions 22 | Missions 3 | Pull requests 5" (review r09 B8).
        if (onPullRequests != null) {
            ViewPill(listOfNotNull("Pull requests", pullRequests?.toString()).joinToString(" "), selected = false, tag = ControlView.PullRequests, onClick = onPullRequests)
        }
    }
}

/**
 * One of Control's view pills. The pill is drawn 32 dp tall inside a
 * `touch-min` target, and the ones that open another screen are buttons, not
 * tabs (review w17-8); the selected Chat pill takes no tap.
 */
@Composable
private fun ViewPill(label: String, selected: Boolean, tag: ControlView, onClick: (() -> Unit)?) {
    val o = Fleet.colors
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = OrbitTokens.spacing("touch-min").dp)
            .semantics { this.selected = selected }
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .testTag(CONTROL_VIEW_TAG + tag.name),
    ) {
        Surface(
            color = if (selected) o.accent.copy(alpha = 0.16f) else o.bgPane,
            border = BorderStroke(1.dp, if (selected) o.accent else o.controlBorder),
            shape = RoundedCornerShape(50),
            modifier = Modifier.heightIn(min = 32.dp),
        ) {
            Text(label, style = Fleet.type.textSm, color = if (selected) o.fg else o.fg2, modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
        }
    }
}

/** How long a confirm card stays put before its buttons take a tap (review w52-10). */
internal const val CONFIRM_SETTLE_MS: Long = 600

/**
 * Control's calls that wait on this device's yes, oldest first: what it wants
 * done in words (the hub's [ConfirmRequest.about]: the ticket, host, project
 * and brief, the exact call behind Exact call; an older hub's bound summary
 * with the tool in mono), and Approve or Deny. Neither is
 * pre-selected; a card answered elsewhere goes on the next read. Hide puts a
 * card away on this phone without answering it ([ControlViewModel.hide]).
 */
@Composable
fun ConfirmCards(state: ControlUiState, onAnswer: (String, Boolean) -> Unit, onHide: (String) -> Unit) {
    if (state.confirms.isEmpty()) return
    val o = Fleet.colors
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((index, c) in state.confirms.withIndex()) {
            val busy = c.nonce in state.answering
            // A card that just appeared or moved (one above it answered on the
            // desktop) takes no tap for a moment: a tap meant for the card that
            // was there must not land on this one's Approve (review w52-10).
            var settled by remember(c.nonce, index) { mutableStateOf(false) }
            LaunchedEffect(c.nonce, index) {
                delay(CONFIRM_SETTLE_MS)
                settled = true
            }
            // Which answer is in flight, so a Deny never reads "Approving…" (review 12-08 w52-9).
            var pressed by remember(c.nonce) { mutableStateOf<Boolean?>(null) }
            Surface(
                color = o.bgPane,
                border = BorderStroke(1.dp, o.statusWaiting),
                shape = RoundedCornerShape(OrbitTokens.radius("radius-phone-card").dp),
                modifier = Modifier.fillMaxWidth().testTag(CONFIRM_CARD_TAG + c.nonce),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (c.operator) "Control asks" else "${c.caller.ifBlank { "A caller" }} asks",
                        style = Fleet.type.textSm,
                        color = o.statusWaiting,
                    )
                    val about = c.about
                    if (about != null && about.title.isNotBlank()) {
                        ConfirmAboutBlock(c, about)
                    } else {
                        Text(c.summary.ifBlank { c.tool }, style = Fleet.type.textMd, color = o.fg)
                        Text(
                            c.tool,
                            style = Fleet.type.code,
                            color = o.fgMuted,
                            modifier = Modifier.background(o.bgSunk, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = { pressed = false; onAnswer(c.nonce, false) },
                            enabled = !busy && settled,
                            modifier = Modifier.testTag(CONFIRM_DENY_TAG + c.nonce),
                        ) { Text(if (busy && pressed == false) "Denying…" else "Deny") }
                        OutlinedButton(
                            onClick = { pressed = true; onAnswer(c.nonce, true) },
                            enabled = !busy && settled,
                            modifier = Modifier.testTag(CONFIRM_APPROVE_TAG + c.nonce),
                        ) { Text(if (busy && pressed != false) "Approving…" else "Approve") }
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            onClick = { onHide(c.nonce) },
                            enabled = !busy,
                            modifier = Modifier.testTag(CONFIRM_HIDE_TAG + c.nonce),
                        ) { Text("Hide") }
                    }
                }
            }
        }
    }
}

/** A brief or prompt longer than this folds to its first lines until tapped. */
private const val CONFIRM_BODY_FOLD = 280

/**
 * A confirm in words: what Approve does, the ticket (tappable), host and
 * project by name, the brief itself (folded when long), and the exact call
 * the approval binds to behind "Exact call", the desktop's word (`ConfirmAbout.svelte`).
 */
@Composable
private fun ConfirmAboutBlock(c: ConfirmRequest, about: dev.claudefleet.mobile.model.ConfirmAbout) {
    val o = Fleet.colors
    val uri = LocalUriHandler.current
    var bodyOpen by remember(c.nonce) { mutableStateOf(false) }
    var detailsOpen by remember(c.nonce) { mutableStateOf(false) }
    Text(about.title, style = Fleet.type.textMd, color = o.fg, modifier = Modifier.testTag(CONFIRM_TITLE_TAG + c.nonce))
    for (f in about.facts) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(f.label, style = Fleet.type.textSm, color = o.fgMuted, modifier = Modifier.widthIn(min = 72.dp))
            // Only an http(s) link opens; anything else reads as plain text.
            val url = f.url?.trim()?.takeIf(::isWebUrl)
            if (url == null) {
                Text(f.value, style = Fleet.type.textSm, color = o.fg)
            } else {
                Text(
                    "${f.value} ↗",
                    style = Fleet.type.textSm,
                    color = o.accent,
                    modifier = Modifier.clickable(role = Role.Button) { runCatching { uri.openUri(url) } },
                )
            }
        }
    }
    about.body?.takeIf { it.text.isNotBlank() }?.let { b ->
        val long = b.text.length > CONFIRM_BODY_FOLD
        val shown = if (long && !bodyOpen) b.text.take(CONFIRM_BODY_FOLD).trimEnd() + "…" else b.text
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(o.bgSunk, RoundedCornerShape(6.dp))
                .then(if (long) Modifier.clickable(role = Role.Button) { bodyOpen = !bodyOpen } else Modifier)
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag(CONFIRM_BODY_TAG + c.nonce),
        ) {
            Text(b.label, style = Fleet.type.textSm, color = o.fgMuted)
            Text(shown, style = Fleet.type.textSm, color = o.fg)
            if (long) Text(if (bodyOpen) "Show less" else "Show all", style = Fleet.type.textSm, color = o.accent)
        }
    }
    TextButton(
        onClick = { detailsOpen = !detailsOpen },
        modifier = Modifier.testTag(CONFIRM_DETAILS_TAG + c.nonce),
    ) { Text("Exact call") }
    if (detailsOpen) {
        Text(
            listOf(c.tool, c.summary).filter { it.isNotBlank() }.joinToString(" "),
            style = Fleet.type.code,
            color = o.fgMuted,
            modifier = Modifier.background(o.bgSunk, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * The Control tab before there is a conversation to show: why, and Wake
 * Control when waking can help. A hub that does not offer the coordinator to
 * this pairing says so instead.
 */
@Composable
fun ControlWaiting(
    state: ControlUiState,
    subtitle: String?,
    views: @Composable () -> Unit,
    onWake: () -> Unit,
    onAnswer: (String, Boolean) -> Unit,
    onDismissError: () -> Unit,
    /** Put one confirm away on this phone ([ControlViewModel.hide]). */
    onHide: (String) -> Unit,
    below: @Composable () -> Unit = {},
    /** Read Control's state again after a failed read. */
    onRetry: () -> Unit = {},
    /** The login picker, for a Control with a row and no conversation: host down, lost (review w16-5). */
    onOpenLogins: () -> Unit = {},
    onChooseLogin: (PinnedLogin?) -> Unit = {},
) {
    val o = Fleet.colors
    val gutter = OrbitTokens.spacing("phone-gutter").dp
    Column(modifier = Modifier.fillMaxSize()) {
        ControlHeader(controlSubtitle(subtitle, state), views, actions = {
            ControlLoginAction(state, onOpen = onOpenLogins, onChoose = onChooseLogin)
        })
        // One Retry: the body's button when it is drawn, the banner's otherwise.
        val bodyRetry = state.available && state.connected && state.statusFailed && !state.waking
        ErrorBanner(state.error, onDismiss = onDismissError, onRetry = onRetry.takeIf { state.statusFailed && state.connected && !bodyRetry })
        Column(modifier = Modifier.padding(horizontal = gutter, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                controlWaitingLine(state),
                style = Fleet.type.textMd,
                color = o.fg2,
            )
            if (bodyRetry) {
                OutlinedButton(
                    onClick = onRetry,
                    enabled = !state.refreshing,
                    modifier = Modifier.heightIn(min = OrbitTokens.spacing("touch-min").dp).testTag(CONTROL_RETRY_TAG),
                ) { Text(if (state.refreshing) "Retrying…" else "Retry") }
            }
            if (state.canWake && state.known) {
                Button(
                    onClick = onWake,
                    enabled = !state.waking,
                    modifier = Modifier.heightIn(min = OrbitTokens.spacing("touch-min").dp).testTag(CONTROL_WAKE_TAG),
                ) {
                    Text(
                        when {
                            state.waking -> if (state.movable) "Moving…" else "Waking…"
                            state.movable -> "Move to ${state.fallback}"
                            else -> "Wake Control"
                        },
                    )
                }
            }
        }
        ConfirmCards(state, onAnswer, onHide)
        Spacer(Modifier.height(8.dp))
        below()
    }
}

/** What the Control tab puts on the conversation: its header, and what goes above the composer. */
class ControlChrome(
    val header: @Composable () -> Unit,
    val aboveComposer: @Composable () -> Unit,
    /** What Control's chat lends its own forms ([FormContext]): the session an answer started, Jev's host. */
    val formContext: FormContext? = null,
)

/**
 * One handoff as a chip: what was handed on, to what, and the target's state
 * now in the manual's five words (working, waiting, done, failed, idle), or
 * null once the target is gone. [sessionId] is set when a tap opens it.
 */
data class HandoffChip(
    val id: Long,
    val label: String,
    val state: String?,
    val sessionId: Long? = null,
)

/** A session's live state as one of the five. */
fun handoffSessionState(row: SessionRow): String = when {
    row.stuckKind != null -> "failed"
    row.claudeStatus == "working" -> "working"
    row.claudeStatus == "blocked" || row.pendingForm != null -> "waiting"
    row.claudeStatus == "failed" -> "failed"
    row.claudeStatus == "completed" -> "done"
    else -> "idle"
}

/** A mission's or a task's state as one of the five. */
fun handoffWorkState(state: String?): String = when (state) {
    "active", "in_progress", "running" -> "working"
    "completed", "done" -> "done"
    "failed", "cancelled" -> "failed"
    "blocked" -> "waiting"
    else -> "idle"
}

/**
 * The newest [limit] receipts as chips, oldest first (the order a transcript reads).
 * Several handoffs to one session are one chip, the newest: its state is the session's, so two
 * read the same twice (Martin, 2026-11-11). Control's activity row counts and lists every
 * receipt it read ([ControlViewModel.HANDOFFS_SHOWN], review w08-5); [ControlViewModel.CHIPS_SHOWN]
 * is for an inline row of chips.
 */
fun handoffChips(handoffs: List<ControlHandoff>, rows: List<SessionRow>, limit: Int = ControlViewModel.CHIPS_SHOWN): List<HandoffChip> =
    handoffs
        .distinctBy { h -> if (h.kind == "session" && h.sessionId != null) "s${h.sessionId}" else "h${h.id}" }
        .take(limit).reversed().map { h -> handoffChip(h, rows) }

fun handoffChip(h: ControlHandoff, rows: List<SessionRow>): HandoffChip = when (h.kind) {
    "session" -> {
        val row = rows.firstOrNull { it.id == h.sessionId }
        if (row == null) {
            HandoffChip(h.id, "Sent to ${h.preview ?: "a session"} · ended", null)
        } else {
            // The desktop's approval chip (HandoffCards): a call that went
            // through without a card must not read like one a person approved.
            val approval = approvalWords(h)?.let { " · $it" }.orEmpty()
            HandoffChip(h.id, "Sent to ${row.displayName}$approval", handoffSessionState(row), row.id)
        }
    }
    "mission" -> HandoffChip(
        h.id,
        "Mission ${h.missionName ?: "#${h.missionId}"}",
        h.missionName?.let { handoffWorkState(h.missionState) },
    )
    "task" -> HandoffChip(h.id, "Task ${h.item?.title ?: "(gone)"}", h.item?.let { handoffWorkState(it.status) })
    "tree" -> {
        val waiting = h.items.count { it.proposalState == "proposed" }
        val parent = h.item?.title?.let { " under $it" }.orEmpty()
        HandoffChip(
            h.id,
            "Proposed ${h.items.size} subtasks$parent" + if (waiting > 0) " · $waiting to decide on the desktop" else "",
            if (waiting > 0) "waiting" else "done",
        )
    }
    else -> HandoffChip(h.id, h.preview ?: h.tool, null)
}

const val HANDOFF_CHIP_TAG = "control.handoff."
const val CONTROL_WATCHING_TAG = "control.watching"
const val CONTROL_TODAY_TAG = "control.today"

/**
 * What Control watches, in words (MobileControl: "Watching CI on #476 and
 * #477"): the pull requests of the sessions it handed work to whose checks
 * still run (`ci_status` pending), lowest number first. Null when none runs:
 * a green or red CI is the chip's to say, not a watch.
 */
fun watchingCiLine(handoffs: List<ControlHandoff>, rows: List<SessionRow>): String? {
    val handed = handoffs.filter { it.kind == "session" }.mapNotNull { it.sessionId }.toSet()
    val numbers = rows
        .filter { it.id in handed && it.ciStatus == "pending" }
        .mapNotNull { r -> r.prUrl?.substringAfterLast('/')?.takeIf { n -> n.isNotEmpty() && n.all { it.isDigit() } }?.toLongOrNull() }
        .distinct()
        .sorted()
        .map { "#$it" }
    if (numbers.isEmpty()) return null
    val list = if (numbers.size == 1) numbers.single() else numbers.dropLast(1).joinToString(", ") + " and " + numbers.last()
    return "Watching CI on $list"
}

private val TODAY_WORDS = Regex("""\b(today|this morning)\b""", RegexOption.IGNORE_CASE)
private val RECAP_WORDS = Regex(
    """\b(ship|shipped|merge|merged|land|landed|done|did|finish|finished|happen|happened|worked on|progress|recap|summary|summari[sz]e|standup)\b""",
    RegexOption.IGNORE_CASE,
)

/**
 * Whether what the person last asked Control is about their day ("what did
 * I ship today?"), so the answer offers Open Today (MobileSessionsTools:
 * "Today opens … from a Control answer"). The hub marks no answer as being
 * about today, so this reads the question: a word for today and a word for
 * what got done, both. "Run the tests today" is not a recap.
 */
fun asksAboutToday(prompt: String?): Boolean {
    val p = prompt?.trim().orEmpty()
    return p.isNotEmpty() && TODAY_WORDS.containsMatchIn(p) && RECAP_WORDS.containsMatchIn(p)
}

/** Open Today under Control's answer about the day: the same sheet as Inbox's Today. */
@Composable
fun TodayLink(onOpen: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) {
        OutlinedButton(
            onClick = onOpen,
            modifier = Modifier.heightIn(min = 36.dp).testTag(CONTROL_TODAY_TAG),
        ) { Text("Open Today ›") }
    }
}

/** Control's recent handoffs, above its confirms: "Sent to api · Working". A session's chip opens it. */
@Composable
fun HandoffChips(
    chips: List<HandoffChip>,
    onOpenSession: (Long) -> Unit,
    /** What Control watches now ([watchingCiLine]), with the kit's Atom; null draws none. */
    watching: String? = null,
) {
    if (watching != null) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag(CONTROL_WATCHING_TAG),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Atom(size = 18.dp)
            Text(watching, style = Fleet.type.textSm, color = Fleet.colors.fgMuted)
        }
    }
    if (chips.isEmpty()) return
    val o = Fleet.colors
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (c in chips) {
            val tint = when (c.state) {
                "working" -> o.statusWorking
                "waiting" -> o.statusWaiting
                "done" -> o.statusDone
                "failed" -> o.statusFailed
                else -> o.statusIdle
            }
            Surface(
                color = o.bgPane,
                border = BorderStroke(1.dp, o.controlBorder),
                shape = RoundedCornerShape(50),
                modifier = Modifier
                    .heightIn(min = 32.dp)
                    .then(if (c.sessionId != null) Modifier.clickable(role = Role.Button) { onOpenSession(c.sessionId) } else Modifier)
                    .testTag(HANDOFF_CHIP_TAG + c.id),
            ) {
                Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("↗ ", style = Fleet.type.textSm, color = o.fgMuted)
                    Text(c.label, style = Fleet.type.textSm, color = o.fg, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                    c.state?.let {
                        Text(" · ", style = Fleet.type.textSm, color = o.fgMuted)
                        Text(it.replaceFirstChar { ch -> ch.uppercase() }, style = Fleet.type.textSm, color = tint)
                    }
                }
            }
        }
    }
}

/** How many other sessions' forms Control's chat lists before "+N more". */
const val CONTROL_FORMS_SHOWN = 3

/**
 * The forms other sessions wait on, for Control's chat (MobileChatForms:
 * "Asked by PD-3012 …"): every row with a pending form but Control's own,
 * whose form its own conversation already carries.
 */
fun controlForms(rows: List<SessionRow>, controlSessionId: Long?): List<SessionRow> =
    // A lost session's form waits on an agent that is gone (review w13-2).
    rows.filter { it.pendingForm != null && it.isLive && it.id != controlSessionId }

const val CONTROL_FORM_TAG = "control.form."

/**
 * Other sessions' waiting forms in Control's chat: who asks and what, with
 * Answer here (the form opens in place, as in its own session) and Open
 * session. The hub checks every answer again; [canAnswer] only hides the
 * buttons a device could not use.
 */
@Composable
fun ControlForms(
    rows: List<SessionRow>,
    actions: ChatFormActions,
    canAnswer: Boolean,
    onOpenSession: (Long) -> Unit,
) {
    if (rows.isEmpty()) return
    val o = Fleet.colors
    var answering by remember { mutableStateOf<String?>(null) }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (row in rows.take(CONTROL_FORMS_SHOWN)) {
            val pending = row.pendingForm
            if (pending != null && answering == pending.formId) {
                Column {
                    OrbitChatFormCard(
                        pending = pending,
                        sessionName = row.displayName,
                        actions = actions,
                        canAnswer = canAnswer,
                        open = true,
                        onDismiss = { answering = null },
                        onAskAgain = null,
                    )
                    // Open, the card itself offers no way back: Close folds it to its row again.
                    TextButton(
                        onClick = { answering = null },
                        modifier = Modifier.padding(horizontal = 12.dp).testTag(CONTROL_FORM_CLOSE_TAG + pending.formId),
                    ) { Text("Close") }
                }
            } else if (pending != null) {
                Surface(
                    color = o.bgPane,
                    border = BorderStroke(1.dp, o.statusWaiting),
                    shape = RoundedCornerShape(OrbitTokens.radius("radius-phone-card").dp),
                    modifier = Modifier.fillMaxWidth().testTag(CONTROL_FORM_TAG + pending.formId),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Asked by ${row.displayName}", style = Fleet.type.textSm, color = o.statusWaiting)
                        Text(pending.title.ifBlank { "A form" }, style = Fleet.type.textMd, color = o.fg)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (canAnswer) {
                                OutlinedButton(onClick = { answering = pending.formId }) { Text("Answer here") }
                            }
                            TextButton(onClick = { onOpenSession(row.id) }) { Text("Open session") }
                        }
                    }
                }
            }
        }
        val more = rows.size - CONTROL_FORMS_SHOWN
        if (more > 0) {
            Text(
                if (more == 1) "1 more form waits in Inbox" else "$more more forms wait in Inbox",
                style = Fleet.type.textSm,
                color = o.fgMuted,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

const val QUEUED_CHIP_TAG = "control.queued."
const val QUEUED_CANCEL_TAG = "control.queued.cancel."

/**
 * The messages typed while Control was mid-turn (Control review F4/F19),
 * each a chip "Queued: … · Cancel" above the composer until the turn ends
 * and the hub types it. Cancel takes it back before Control gets it.
 */
@Composable
fun QueuedChips(
    queued: List<QueuedPrompt>,
    enabled: Boolean,
    onCancel: (Long) -> Unit,
    /** When each goes, after its text ("tomorrow 09:00"); none by default (Control's queue goes at its next idle). */
    caption: (QueuedPrompt) -> String? = { null },
) {
    if (queued.isEmpty()) return
    val o = Fleet.colors
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (q in queued) {
            Surface(
                color = o.bgPane,
                border = BorderStroke(1.dp, o.controlBorder),
                shape = RoundedCornerShape(50),
                modifier = Modifier.heightIn(min = 32.dp).testTag(QUEUED_CHIP_TAG + q.id),
            ) {
                Row(modifier = Modifier.padding(start = 12.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        queuedChipText(q) + (caption(q)?.let { " · $it" } ?: ""),
                        style = Fleet.type.textSm,
                        color = o.fg2,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    TextButton(
                        onClick = { onCancel(q.id) },
                        enabled = enabled,
                        modifier = Modifier.testTag(QUEUED_CANCEL_TAG + q.id),
                    ) { Text("Cancel") }
                }
            }
        }
    }
}
