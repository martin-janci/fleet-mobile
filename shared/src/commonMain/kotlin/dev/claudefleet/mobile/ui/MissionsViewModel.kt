package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.ConnectionStatus
import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.data.MissionActions
import dev.claudefleet.mobile.model.Mission
import dev.claudefleet.mobile.model.MissionCard
import dev.claudefleet.mobile.model.MissionDetail
import dev.claudefleet.mobile.model.MissionStep
import dev.claudefleet.mobile.model.StepResult
import dev.claudefleet.mobile.model.grantHoursLeft
import dev.claudefleet.mobile.model.dollars
import dev.claudefleet.mobile.model.SpendAsk
import dev.claudefleet.mobile.model.key
import dev.claudefleet.mobile.model.pauseMove
import dev.claudefleet.mobile.net.HubCapabilities
import dev.claudefleet.mobile.net.HubError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

data class MissionsUiState(
    /** The hub keeps missions and lists them to this token. */
    val available: Boolean = false,
    /** A person may press a step (`mission_start`). */
    val canStart: Boolean = false,
    /** A person may apply or dismiss a card (`card_decide`). */
    val canDecide: Boolean = false,
    /** A person may pause or resume one mission (`mission_state`). */
    val canPause: Boolean = false,
    /** A person may pause every mission at once (`missions_pause_all`). */
    val canPauseAll: Boolean = false,
    /**
     * A person may answer a spend ask (redesign 14.16): re-sign the grant
     * (`mission_grant`), resume (`mission_state`) and answer its card.
     */
    val canAnswerSpend: Boolean = false,
    /** A person may sign a mission's grant here (`mission_grant`, gap plan G5.7). */
    val canSignGrant: Boolean = false,
    /** A person may try a failed task again (`work_link { retry }`, G5.7). */
    val canRetry: Boolean = false,
    val open: Boolean = false,
    val loading: Boolean = false,
    val missions: List<Mission> = emptyList(),
    /** The mission opened from the list; null shows the list. */
    val detail: MissionDetail? = null,
    /** What is being sent: a step key, `card:<id>`, `state`, `pause_all`. */
    val busy: String? = null,
    /** The last press's outcome, one line per step. */
    val results: List<StepResult>? = null,
    /** A short line after a press that has no step results ("Paused 2 missions"). */
    val notice: String? = null,
    val error: Friendly? = null,
    /** The list has answered at least once. */
    val loaded: Boolean = false,
    /** The last list read failed: its body says so rather than "No missions yet". */
    val listFailed: Boolean = false,
) {
    /** Missions the loop may be driving now — what Pause all would stop. */
    val running: Int get() = missions.count { it.state == "active" }
}

/**
 * The desktop's Missions tab on the phone (claude-fleet orchestration O4–O8):
 * the list, and one mission's next steps, its confirm queue and the autonomy
 * that applies — each step pressed by a person (Go), each card applied or
 * dismissed, a question answered in words; Pause and Resume for one mission,
 * Pause all for every one. A grant is signed here only from its review sheet,
 * which spells every term out and pre-selects none (gap plan G5.7); planning
 * and editing a mission stay on the desktop.
 */
class MissionsViewModel(
    private val fleet: FleetState,
    private val actions: MissionActions,
    private val scope: CoroutineScope,
    private val canWrite: Boolean,
) {
    private data class Local(
        val open: Boolean = false,
        val loading: Boolean = false,
        val missions: List<Mission> = emptyList(),
        val detail: MissionDetail? = null,
        /**
         * The press in flight on each mission, by mission id. A press shows
         * (spinner, buttons held) only on its own mission's detail, so
         * leaving it while it runs does not hold another one (review w16-1),
         * and coming back finds it still held (review w05-5).
         */
        val busyBy: Map<Long, String> = emptyMap(),
        /** Pause all is in flight: it holds every mission. */
        val pausingAll: Boolean = false,
        val results: List<StepResult>? = null,
        val notice: String? = null,
        val error: Friendly? = null,
        val loaded: Boolean = false,
        val listFailed: Boolean = false,
        /**
         * Bumped by every move of the person's (open, pick, back, close) and
         * around every press: a mission read that started before the latest
         * bump answers for a sheet that is no longer on screen, so it is
         * dropped rather than pulling the person back into a mission they
         * left or overwriting what a press just read (review w24).
         */
        val pick: Long = 0,
    )

    private val local = MutableStateFlow(Local())

    val state: StateFlow<MissionsUiState> = combine(local, fleet.capabilities) { l, caps ->
        val link = { action: String -> canWrite && caps.lists(HubCapabilities.WORK_LINK, action) }
        MissionsUiState(
            available = caps.lists(HubCapabilities.WORK, "missions") && caps.lists(HubCapabilities.WORK, "mission"),
            canStart = link("mission_start"),
            canDecide = link("card_decide"),
            canPause = link("mission_state"),
            canPauseAll = link("missions_pause_all"),
            canAnswerSpend = link("mission_grant") && link("mission_state") && link("card_decide"),
            canSignGrant = link("mission_grant"),
            canRetry = link("retry"),
            open = l.open,
            loading = l.loading,
            missions = l.missions,
            detail = l.detail,
            busy = when {
                l.pausingAll -> "pause_all"
                l.detail != null -> l.busyBy[l.detail.mission.id]
                else -> l.busyBy.values.firstOrNull()
            },
            results = l.results,
            notice = l.notice,
            error = l.error,
            loaded = l.loaded,
            listFailed = l.listFailed,
        )
    }.stateIn(scope, SharingStarted.Eagerly, MissionsUiState())

    init {
        // The hub back after a drop: what is on screen was read before it,
        // and nothing replays a mission's changes to this sheet. Read again
        // while it is open, so Go and Approve act on what is true now.
        scope.launch {
            fleet.status
                .map { it is ConnectionStatus.Connected }
                .distinctUntilChanged()
                .drop(1)
                // Every reader of the list (the Missions screen, Control's strip, the
                // Inbox's waits, the badge), not only the open sheet: frames sent while
                // the phone was away are not replayed (review w53-1). Quiet unless the sheet is open.
                .collect { up -> if (up && local.value.loaded && state.value.available) read(quiet = !local.value.open) }
        }
        // A mission moves on the hub (a step taken, a grant signed on the
        // desktop): re-read what this phone has read, the open detail with
        // it, so the Control strip, the Missions pill and Go act on what is
        // true now (review w21-2; the desktop's `onWorkChangedDebounced`).
        // Not while an action of this phone's is in flight: it reads after.
        // Quiet: the person did nothing, so a failed re-read raises no banner.
        scope.launch {
            fleet.workChanges.throttleLatest(WORK_REREAD_MS).collect {
                if (local.value.loaded && !local.value.pressing && state.value.available) read(quiet = true)
            }
        }
    }

    /**
     * Open the sheet straight on one mission: the New layout's Missions
     * screen lists them itself and hands a tap to the sheet's detail.
     */
    fun openOne(missionId: Long): Job = scope.launch {
        local.update { it.copy(open = true, detail = null, results = null, notice = null, error = null, pick = it.pick + 1) }
        readOne(missionId)
    }

    fun close() {
        // `loading = false`: a read still in flight answers for what is no
        // longer on screen, and a stale answer leaves the spinner alone.
        local.update { it.copy(open = false, loading = false, detail = null, results = null, notice = null, pick = it.pick + 1) }
    }

    fun refresh(): Job = scope.launch { read() }

    fun dismissError() {
        local.update { it.copy(error = null) }
    }

    /** Go on one step; null takes every next step the loop lists. */
    fun start(step: MissionStep? = null): Job = act(step?.key() ?: "all") { id ->
        val out = actions.start(id, step?.key())
        say { it.copy(results = out.results) }
    }

    /** Apply ([ok]) or dismiss a card; a question's answer is [note]. */
    fun decide(card: MissionCard, ok: Boolean, note: String? = null): Job = act("card:${card.id}") {
        actions.decideCard(card.id, ok, note)
        say { it.copy(notice = if (ok) "Applied." else "Dismissed.") }
    }

    /**
     * The spend ask's Approve (redesign 14.16). Only ever from a person's tap
     * on the card — nothing calls it on a read, and the card has no default
     * answer. Re-signs the live grant with [ask]'s new limit (every other term
     * unchanged, for what is left of its time or, for a grant that lasts
     * until the mission completes, until it completes), resumes the mission, and
     * answers the brake's card so the lead knows.
     */
    fun approveSpend(ask: SpendAsk, nowSeconds: Long): Job = act("spend:${ask.missionId}") { id ->
        if (!state.value.canAnswerSpend || id != ask.missionId) return@act
        val m = local.value.detail?.mission ?: return@act
        actions.regrant(id, ask.grant, budgetCents = ask.newLimitMicros / 10_000, hours = grantHoursLeft(ask.grant, nowSeconds))
        // Three calls, not one step: the budget is raised by now, and the
        // card leaves the screen with it (`spendAsk` no longer reads it as an
        // ask). A resume that loses a version race must not leave the mission
        // paused behind a raised budget with no button left to resume it, so
        // it is tried once more against the version as it is now.
        //
        // Past the regrant a failure is a partial one: the card is gone with
        // the ask, so a bare error left the person not knowing the budget had
        // moved, or which step to take again. It says what went through.
        var resumed = false
        try {
            try {
                actions.setState(id, "active", m.version)
            } catch (e: HubError.Tool) {
                if (e.code != "E_CONFLICT") throw e
                val now = actions.mission(id).mission
                if (now.state != "active") actions.setState(id, "active", now.version)
            }
            resumed = true
            actions.decideCard(ask.cardId, ok = true, note = "Approved ${dollars(ask.moreMicros)} more; the new limit is ${dollars(ask.newLimitMicros)}.")
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            say { it.copy(error = spendPartlyApproved(friendly(t), ask, resumed)) }
            return@act
        }
        say { it.copy(notice = "Approved ${dollars(ask.moreMicros)} more. The mission runs again.") }
    }

    /**
     * The spend ask's Deny: the budget stays and the brake's card is
     * answered. The mission stays paused — the hub forwards no note to its
     * workers and plans only active missions — so the words say that, not
     * that the lead finishes within budget (review w05-4). The grant is not touched.
     */
    fun denySpend(ask: SpendAsk): Job = act("spend:${ask.missionId}") { id ->
        if (!state.value.canDecide || id != ask.missionId) return@act
        actions.decideCard(ask.cardId, ok = true, note = "No more spend: the budget stays at ${dollars(ask.budgetMicros)}.")
        say { it.copy(notice = "Denied. The mission stays paused.") }
    }

    /**
     * Sign the grant the open mission waits on (gap plan G5.7), from the
     * review sheet's Sign only: [level] is what the mission asked for, and
     * [hours] and [budgetDollars] (null: no cap) are what the person picked.
     */
    fun signGrant(level: Int, hours: Int, budgetDollars: Long?): Job = act("grant") { id ->
        if (!state.value.canSignGrant) return@act
        if (level !in 1..3 || hours !in 1..GRANT_MAX_HOURS || (budgetDollars != null && budgetDollars <= 0)) return@act
        actions.signGrant(id, level, hours, budgetDollars?.let { it * 100 })
        say {
            it.copy(notice = "Signed: level $level for $hours h" + (budgetDollars?.let { d -> ", up to \$$d." } ?: ", no spend cap."))
        }
    }

    /** Another attempt at the open mission's failed task (G5.7); the outcome is the step's line. */
    fun retryItem(itemId: Long): Job = act("retry:$itemId") {
        if (!state.value.canRetry) return@act
        val r = actions.retryItem(itemId)
        say { it.copy(results = listOf(r)) }
    }

    /** Pause an active mission, resume a paused one. */
    fun togglePause(): Job = act("state") { id ->
        val m = local.value.detail?.mission ?: return@act
        val to = m.pauseMove() ?: return@act
        actions.setState(id, to, m.version)
        val said = when {
            to == "paused" -> "Paused."
            m.state == "draft" -> "Started."
            else -> "Resumed."
        }
        say { it.copy(notice = said) }
    }

    /** Throw a draft away (`mission_state` → cancelled); only ever after the confirm. */
    fun discardDraft(): Job = act("state") { id ->
        val m = local.value.detail?.mission ?: return@act
        if (m.state != "draft") return@act
        actions.setState(id, "cancelled", m.version)
        say { it.copy(notice = "Draft discarded.") }
    }

    /** Pause every mission this person may change, and end their grants. */
    fun pauseAll(): Job = scope.launch {
        if (!state.value.canPauseAll || local.value.pressing) return@launch
        local.update { it.copy(pausingAll = true, error = null, results = null) }
        try {
            val paused = actions.pauseAll()
            local.update {
                it.copy(
                    pausingAll = false,
                    notice = when (paused.size) {
                        0 -> "Nothing was running."
                        1 -> "Paused 1 mission."
                        else -> "Paused ${paused.size} missions."
                    },
                )
            }
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            local.update { it.copy(pausingAll = false, error = friendly(t)) }
        }
    }

    /**
     * What a press may write: [say] changes the sheet only while the person
     * is still where they pressed ([Local.pick] unchanged since), so mission
     * A's outcome never lands on mission B's detail (review w16-1).
     */
    private inner class Press(private val mine: Long) {
        fun say(f: (Local) -> Local) {
            local.update { if (it.pick == mine) f(it) else it }
        }
    }

    /** [id]'s press is over. */
    private fun Local.done(id: Long): Local = copy(busyBy = busyBy - id)

    /** Any press in flight, on any mission. */
    private val Local.pressing: Boolean get() = pausingAll || busyBy.isNotEmpty()

    /**
     * End [id]'s press. [Local.pick] moves (dropping a read that started
     * under the press) only while the person is still where they pressed:
     * moved on, the bump would throw away the read of the mission they opened
     * meanwhile and leave its spinner on (review w05-4). True when still there.
     */
    private fun endPress(id: Long, mine: Long, failure: Friendly? = null): Boolean {
        var here = false
        local.update {
            here = it.pick == mine
            val l = it.done(id)
            // A failure is about the mission pressed: shown only if it is still the one on screen.
            if (here) l.copy(pick = l.pick + 1, error = failure ?: l.error) else l
        }
        return here
    }

    /** One press on the open mission, then a fresh read of it — whatever it changed is the hub's to say. */
    private fun act(busy: String, call: suspend Press.(Long) -> Unit): Job = scope.launch {
        val id = local.value.detail?.mission?.id ?: return@launch
        // One press per mission at a time, and none under Pause all; a press
        // on another mission may go while this one runs (review w16-1).
        if (local.value.pausingAll || id in local.value.busyBy) return@launch
        val mine = local.updateAndGet { it.copy(busyBy = it.busyBy + (id to busy), error = null, results = null, notice = null, pick = it.pick + 1) }.pick
        val here = try {
            Press(mine).call(id)
            endPress(id, mine)
        } catch (e: CancellationException) {
            local.update { it.done(id) }
            throw e
        } catch (t: Throwable) {
            endPress(id, mine, friendly(t))
        }
        // The person went Back, picked another mission or closed the sheet
        // while the press ran: its read would pull them back into this one.
        // Back on the same mission by another road (left and reopened): its
        // read ran under the press, so it is read again, quietly (r5-09-7).
        if (!here) {
            if (local.value.detail?.mission?.id == id) readOne(id, quiet = true)
            return@launch
        }
        readOne(id)
    }

    /**
     * The list, then the open mission. [quiet] is a re-read nobody asked for
     * (a work change): it shows no spinner and no banner, and a failure keeps
     * what is on screen rather than marking the list failed.
     */
    private suspend fun read(quiet: Boolean = false) {
        if (!quiet) local.update { it.copy(loading = true) }
        try {
            val missions = actions.missions()
            local.update { it.copy(loading = if (quiet) it.loading else false, missions = missions, loaded = true, listFailed = false) }
            local.value.detail?.mission?.id?.let { readOne(it, quiet) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            if (!quiet) local.update { it.copy(loading = false, error = friendly(t), listFailed = true) }
        }
    }

    private suspend fun readOne(missionId: Long, quiet: Boolean = false) {
        val pick = local.value.pick
        if (!quiet) local.update { it.copy(loading = true) }
        try {
            val detail = actions.mission(missionId)
            local.update { l ->
                // The person moved, or a press ran, since this read began:
                // what it answers is no longer what the sheet shows, and the
                // spinner belongs to whatever read the move started.
                if (l.pick != pick) return@update l
                l.copy(
                    loading = if (quiet) l.loading else false,
                    detail = detail,
                    // The list line follows the mission's state; its counts
                    // are the list's own, which the detail may not carry.
                    missions = l.missions.map {
                        if (it.id == missionId) it.copy(state = detail.mission.state, version = detail.mission.version) else it
                    },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // A stale failure is about a mission no longer on screen.
            if (!quiet) local.update { if (it.pick != pick) it else it.copy(loading = false, error = friendly(t)) }
        }
    }
}

/** At most one missions re-read per this long while work keeps changing. */
private const val WORK_REREAD_MS = 2_000L

/** A grant runs at most a week (the hub's `GRANT_MAX_SECS`). */
const val GRANT_MAX_HOURS: Int = 168

/**
 * The error after an approved spend ask went partway: the budget is raised by
 * then, and [resumed] says whether the mission runs again (only the brake's
 * card was left unanswered) or still waits for Resume.
 */
internal fun spendPartlyApproved(cause: Friendly, ask: SpendAsk, resumed: Boolean): Friendly = cause.copy(
    title = "The limit is ${dollars(ask.newLimitMicros)} now",
    body = if (resumed) {
        "The mission runs again, but its spend card was not answered: ${cause.body}"
    } else {
        "The mission did not resume: ${cause.body} Press Resume to run it again."
    },
)
