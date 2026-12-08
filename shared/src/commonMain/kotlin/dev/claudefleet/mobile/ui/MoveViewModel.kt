package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.data.MoveActions
import dev.claudefleet.mobile.model.HostRow
import dev.claudefleet.mobile.model.MoveOutcome
import dev.claudefleet.mobile.model.MovePreview
import dev.claudefleet.mobile.net.HubError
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

data class MoveUiState(
    val available: Boolean = false,
    val open: Boolean = false,
    /** Hosts it could go to: reachable, shown, not the one it is on. */
    val targets: List<HostRow> = emptyList(),
    /**
     * Shown hosts it cannot go to now because the hub cannot reach them
     * (redesign 14.5): listed, disabled, with why — not silently missing.
     */
    val offline: List<HostRow> = emptyList(),
    /** Live sessions per host alias, for each option's facts. */
    val running: Map<String, Int> = emptyMap(),
    val target: String? = null,
    val keepSource: Boolean = false,
    val whenIdle: Boolean = false,
    val preview: MovePreview? = null,
    val busy: Boolean = false,
    /** A move waiting for the session to go idle: where to, and by when. */
    val waiting: MoveOutcome.Waiting? = null,
    val warnings: List<String> = emptyList(),
    val error: Friendly? = null,
)

/**
 * The desktop's Transfer sheet on the phone: pick a host, see what the move
 * would carry (a dry run — uncommitted and unpushed work, git-ignored files,
 * the Claude state, and what is already at the target), then move now or
 * when the session goes idle. A moved session opens on its new host.
 */
class MoveViewModel(
    private val sessionId: Long,
    private val fleet: FleetState,
    private val actions: MoveActions,
    private val scope: CoroutineScope,
    private val canWrite: Boolean,
) {
    private data class Local(
        val open: Boolean = false,
        val target: String? = null,
        val keepSource: Boolean = false,
        val whenIdle: Boolean = false,
        val preview: MovePreview? = null,
        val busy: Boolean = false,
        val waiting: MoveOutcome.Waiting? = null,
        val warnings: List<String> = emptyList(),
        val error: Friendly? = null,
    )

    private val local = MutableStateFlow(Local())

    val state: StateFlow<MoveUiState> = combine(local, fleet.hosts, fleet.sessions, fleet.capabilities) { l, hosts, rows, caps ->
        val from = rows.firstOrNull { it.id == sessionId }?.hostAlias
        MoveUiState(
            available = canWrite && caps.moveSession,
            open = l.open,
            targets = hosts.filter { it.reachable && !it.hidden && it.alias != from },
            offline = hosts.filter { !it.reachable && !it.hidden && it.alias != from },
            running = rows.filter { it.lostAt == null && it.status != "ghost" && it.status != "stopped" }
                .groupingBy { it.hostAlias }.eachCount(),
            target = l.target,
            keepSource = l.keepSource,
            whenIdle = l.whenIdle,
            preview = l.preview,
            busy = l.busy,
            waiting = l.waiting,
            warnings = l.warnings,
            error = l.error,
        )
    }.stateIn(scope, SharingStarted.Eagerly, MoveUiState())

    /**
     * Open the sheet. [fresh] (the New bar, redesign 14.5) forgets an earlier
     * pick, so it always opens with no host chosen.
     */
    fun open(fresh: Boolean = false) {
        local.update {
            if (fresh && it.waiting == null) it.copy(open = true, error = null, target = null, preview = null) else it.copy(open = true, error = null)
        }
        // A wait armed before this screen was opened lives only on the hub:
        // its timeline says where to and by when (review w09-7).
        if (local.value.waiting == null) scope.launch { adoptRecordedWait() }
    }

    /** Show the wait the session's timeline still has armed; [replace] one this screen only guessed. */
    private suspend fun adoptRecordedWait(replace: Boolean = false) {
        if (!allowed() || !fleet.capabilities.value.sessionHistory) return
        val recorded = try {
            actions.recordedWait(sessionId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } ?: return
        local.update { if (it.waiting == null || replace) it.copy(waiting = recorded) else it }
    }

    fun close() {
        local.update { it.copy(open = false) }
    }

    fun selectTarget(alias: String): Job {
        // Only a host it could go to now: an offline one is listed, never picked.
        // Read from the live hosts: `state` trails them by a dispatch.
        if (fleet.hosts.value.any { it.alias == alias && !it.reachable }) return Job().apply { complete() }
        local.update { it.copy(target = alias, preview = null, error = null) }
        return preview()
    }

    fun setKeepSource(on: Boolean) {
        local.update { it.copy(keepSource = on) }
    }

    fun setWhenIdle(on: Boolean) {
        local.update { it.copy(whenIdle = on) }
    }

    fun dismissError() {
        local.update { it.copy(error = null) }
    }

    /** The dry run for the chosen host: nothing changes. */
    fun preview(): Job = scope.launch {
        val l = local.value
        val target = l.target ?: return@launch
        if (!allowed()) return@launch
        local.update { it.copy(busy = true) }
        guarded {
            val out = actions.preview(sessionId, target, l.keepSource)
            local.update { if (it.target == target && out is MoveOutcome.Preview) it.copy(preview = out.preview) else it }
        }
        local.update { it.copy(busy = false) }
    }

    /** Move now, or arm the move for when the session goes idle; [onMoved] opens the moved session. */
    fun move(onMoved: (Long) -> Unit): Job = scope.launch {
        val l = local.value
        val target = l.target ?: return@launch
        if (!allowed() || l.busy) return@launch
        local.update { it.copy(busy = true, error = null) }
        guarded(moving = true) {
            when (val out = actions.move(sessionId, target, l.keepSource, l.whenIdle)) {
                is MoveOutcome.Moved -> {
                    local.update { it.copy(open = false, warnings = out.warnings) }
                    onMoved(out.target.id)
                }
                is MoveOutcome.Waiting -> local.update { it.copy(waiting = out) }
                else -> Unit
            }
        }
        local.update { it.copy(busy = false) }
    }

    /**
     * What a failed move means when it is not a failure: a wait armed
     * earlier that this screen forgot (the view model lives as long as the
     * session screen; review w09-7), or a move the hub is still doing after
     * the phone stopped waiting for the answer (review w09-6).
     */
    private fun understood(t: Throwable, moving: Boolean): Boolean {
        val target = local.value.target
        if (t is HubError.Tool && t.code == "E_INVALID_STATE" && "already waiting to move" in t.message && target != null) {
            // The hub keeps one wait per session; its host and deadline are
            // not in the refusal: shown at once (Cancel works by session),
            // then put right from the timeline where it records them.
            local.update { it.copy(waiting = MoveOutcome.Waiting(target, 0), error = null) }
            scope.launch { adoptRecordedWait(replace = true) }
            return true
        }
        // Only a move that left the phone: a connect timeout never did, and a
        // preview or a cancel moves nothing (review 12-08 w71-3).
        if (moving && t is HubError.Transport && !t.neverSent && "Timeout" in t.message.orEmpty()) {
            local.update {
                it.copy(
                    error = Friendly(
                        "Still moving on the hub",
                        "The phone stopped waiting, but the hub goes on with the move. The session appears on its new host when it is done; do not start the move again.",
                        isError = false,
                    ),
                )
            }
            return true
        }
        return false
    }

    /** End a move that is waiting for the session to go idle. */
    fun cancelWait(): Job = scope.launch {
        val waiting = local.value.waiting ?: return@launch
        local.update { it.copy(busy = true) }
        guarded {
            actions.cancelWait(sessionId, waiting.toHost)
            local.update { it.copy(waiting = null) }
        }
        local.update { it.copy(busy = false) }
    }

    /** [MoveUiState.available], read from the live sources: `state` trails them by a dispatch. */
    private fun allowed(): Boolean = canWrite && fleet.capabilities.value.moveSession

    private suspend fun guarded(moving: Boolean = false, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            if (!understood(t, moving)) local.update { it.copy(error = friendly(t)) }
        }
    }
}
