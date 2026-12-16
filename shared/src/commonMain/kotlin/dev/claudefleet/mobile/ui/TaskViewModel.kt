package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.ConnectionStatus
import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.data.WorkActions
import dev.claudefleet.mobile.epochSeconds
import dev.claudefleet.mobile.model.Criterion
import dev.claudefleet.mobile.model.GroupRef
import dev.claudefleet.mobile.model.acceptanceCriteria
import dev.claudefleet.mobile.model.GroupSource
import dev.claudefleet.mobile.model.LinkState
import dev.claudefleet.mobile.model.OrgDirectory
import dev.claudefleet.mobile.model.OrgSource
import dev.claudefleet.mobile.model.StatusCategory
import dev.claudefleet.mobile.model.TicketCheck
import dev.claudefleet.mobile.model.TaskDetail
import dev.claudefleet.mobile.model.TaskComment
import dev.claudefleet.mobile.model.TaskResult
import dev.claudefleet.mobile.model.EpicFacet
import dev.claudefleet.mobile.model.TrackerCommentRow
import dev.claudefleet.mobile.model.COMMENT_MAX
import dev.claudefleet.mobile.model.PromoteTarget
import dev.claudefleet.mobile.model.PromotionView
import dev.claudefleet.mobile.model.WorkTaskLink
import dev.claudefleet.mobile.model.WorkTreeFilters
import dev.claudefleet.mobile.model.epicChoicesFrom
import dev.claudefleet.mobile.model.subtaskRollup
import dev.claudefleet.mobile.model.takesSubtask
import dev.claudefleet.mobile.net.HubCapabilities
import dev.claudefleet.mobile.net.HubCapabilities.Companion.WORK
import dev.claudefleet.mobile.net.HubCapabilities.Companion.WORK_LINK
import dev.claudefleet.mobile.net.HubError
import dev.claudefleet.mobile.net.existingSessionId
import dev.claudefleet.mobile.net.isUnknownAction
import dev.claudefleet.mobile.utcOffsetSeconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import dev.claudefleet.mobile.model.PastWorkSummary

data class TaskUiState(
    val taskId: String,
    val loading: Boolean = false,
    val detail: TaskDetail? = null,
    /** Live and confirmed, the primary first. */
    val active: List<WorkTaskLink> = emptyList(),
    /** Guesses nobody has decided: never counted as the task's sessions. */
    val suggested: List<WorkTaskLink> = emptyList(),
    /** Ended (newest first) and rejected — never drawn as active. */
    val past: List<WorkTaskLink> = emptyList(),
    /** "Acme · from its tracker", or null without an org. */
    val orgLine: String? = null,
    /** "ABC · from the tracker (ABC)". */
    val groupLine: String = "",
    /** The group is the tracker's: a placement here is local only, never a tracker edit. */
    val trackerControlled: Boolean = false,
    val connected: Boolean = false,
    /** **Place in group…**: a full token, `work_link place`, a connection. */
    val canPlace: Boolean = false,
    /** A person's placement is showing, so it can be cleared back to what is derived. */
    val canClearPlacement: Boolean = false,
    /**
     * **Continue**: resume the last conversation — no live, confirmed link to
     * a live session is on the task, and an *ended* link (never a rejected
     * or suggested one: that session was not on this task) left a
     * conversation that can resume and that no live session still holds.
     */
    val canContinue: Boolean = false,
    /** **Start here**: a fresh session on the key — none is live on it. */
    val canStart: Boolean = false,
    val placeOpen: Boolean = false,
    /**
     * Group labels the sheet offers: the Work tree's `label:` groups (a
     * person's or a rule's), never a derived one — see [placeableGroups].
     */
    val knownGroups: List<String> = emptyList(),
    /** How many tasks each of [knownGroups] holds, by label ("4 tasks"); a group missing here has no count. */
    val groupCounts: Map<String, Int> = emptyMap(),
    /** The placement's note, kept by a placement unless the person edits it. */
    val placementNote: String = "",
    val busy: Boolean = false,
    /** Why the last write was refused: said in its sheet (or the screen), until dismissed or the next write. */
    val error: Friendly? = null,
    val conflict: Boolean = false,
    /**
     * Why the last read of the task failed. Apart from [error], so a re-read
     * (any work change fleet-wide) never wipes the refusal a sheet is showing.
     */
    val loadError: Friendly? = null,
    /** The hub does not know this task, or it is not visible to this token. */
    val gone: Boolean = false,
    val stale: String? = null,
    /** A past session can be summarised for the journal (`work_link { action: summarize }`). */
    val canSummarize: Boolean = false,
    /** The past session being summarised (its link), while the model call runs. */
    val summarizing: Long? = null,
    /** The last summary, until dismissed. */
    val summary: PastWorkSummary? = null,
    /**
     * Every summary written while this task is open, per link: the New
     * layout draws each inline on its past session's card, marked Drafted,
     * until Clear.
     */
    val summaries: Map<Long, PastWorkSummary> = emptyMap(),
    /** A suggested session can be linked or turned down here (`confirm` and `reject`), not only in To review. */
    val canDecide: Boolean = false,
    /** The task's organisation by name and colour, for the New layout's chip. */
    val orgName: String? = null,
    val orgColor: String? = null,
    /**
     * **Edit…**: fleet's own task (a local item, never a ticket), a full
     * token, a hub that serves `work_link edit`, a connection.
     */
    val canEdit: Boolean = false,
    /**
     * The Edit sheet offers priority, labels and estimate: the hub's
     * `work_link` names them (`accepts(WORK_LINK, "priority")`). An older hub
     * would drop them and call the edit saved.
     */
    val editSizes: Boolean = false,
    /** The status chips set it: the same, for `work_link set_status`. */
    val canSetStatus: Boolean = false,
    /** The tracker the status chips move the ticket at; null for fleet's own task. */
    val statusAtTracker: String? = null,
    val editOpen: Boolean = false,
    /** A delegated job's description is its prompt: shown, never edited. */
    val notesLocked: Boolean = false,
    /** What the Edit sheet starts from. */
    val editFields: TaskEditFields = TaskEditFields(),
    /**
     * The acceptance criteria the description names (MobileWork), read the
     * way the hub reads a ticket card's ([acceptanceCriteria]) — with what
     * is ticked, for "1 of 3 done". Empty when it names none.
     */
    val criteria: List<Criterion> = emptyList(),
    /** The label of the epic or task this one is filed under ([parentTaskId]), once read. */
    val parentLabel: String? = null,
    /** "2 of 5 subtasks done", or null with none. */
    val subtaskRollup: String? = null,
    /**
     * **Add subtask**: fleet's own task above the deepest level (epic → task
     * → subtask), a full token, `work_link create`, a connection.
     */
    val canAddSubtask: Boolean = false,
    val subtaskOpen: Boolean = false,
    /** **Test now** / **Rerun**: the hub offers it, a full token, `work_link check`, a connection. */
    val canRunCheck: Boolean = false,
    /** **Accept anyway**: a failed check, `work_link verify`. */
    val canAcceptCheck: Boolean = false,
    /** The project's switch can be changed here (`work_link check_setup`). */
    val canSetupCheck: Boolean = false,
    /**
     * **Promote to ticket…**: fleet's own task, a tracker the hub offers
     * ([promoteTargets]), none on its way already, a full token,
     * `work_link promote`, a connection.
     */
    val canPromote: Boolean = false,
    val promoteOpen: Boolean = false,
    /** No tracker takes it yet: what would bring Promote (shown with the button off). */
    val promoteHint: String? = null,
    /** "Creating the ticket in Acme Jira…", or why it was not created. */
    val promotionLine: String? = null,
    /** **Comment**: a task fleet has an item for, a full token, `work_link comment`, a connection. */
    val canComment: Boolean = false,
    /** *Also post to <tracker>* is offered beside Comment. */
    val canPostToTracker: Boolean = false,
    /** **Delete** on the reader's own comments: `work_link comment_delete`. */
    val canDeleteComment: Boolean = false,
    /** What is typed in the comment box, kept across a failed send. */
    val commentDraft: String = "",
    /** The ticket's own comments at [commentsTracker], read once per visit (and on Refresh). */
    val trackerComments: List<TrackerCommentRow> = emptyList(),
    /** Reading them failed: said in one line, the fleet comments still show. */
    val trackerCommentsFailed: Boolean = false,
    /** The item's result (`work { result }`): the newest finished task's report, gate and PRs. */
    val result: TaskResult? = null,
    /** **Make a task** on a result's follow-up: `work_link followup`. */
    val canFollowup: Boolean = false,
    /**
     * **Under epic…**: fleet's own task that is not an epic itself, a full
     * token, `work_link set_parent`, a connection. The hub refuses a filing
     * that would nest too deep, naming why.
     */
    val canFile: Boolean = false,
    /** The epics it may go under: fleet's own (`item:<id>`), never itself or where it already is. */
    val epicChoices: List<EpicFacet> = emptyList(),
    val fileOpen: Boolean = false,
) {
    val task get() = detail?.task

    /** The epic or task this one is filed under (`item:<id>`). */
    val parentTaskId: String? get() = detail?.task?.parentTaskId

    /** The trackers Promote may create the ticket in. */
    val promoteTargets: List<PromoteTarget> get() = detail?.promoteTargets.orEmpty()

    val promotionFailed: Boolean get() = detail?.promotion?.state == "failed"

    /** Fleet's comments on the task, oldest first. */
    val comments: List<TaskComment> get() = detail?.comments.orEmpty()

    /** The ticket's tracker by name, when a comment can be posted there too ([canPostToTracker]). */
    val commentsTracker: String? get() = detail?.commentsTracker
}

/**
 * What the screen says for [TaskUiState.gone]. The hub answers a task outside
 * this token's scope (a phone paired with `--org`, say) exactly as one that
 * does not exist, so the sentence names both.
 */
internal const val TASK_NOT_VISIBLE = "This task is not on the hub, or this device may not see it."

/**
 * One task and every session it has had — the Work view's detail
 * (`work { task }`). Pushed over My work, or over a session's *Tasks*.
 *
 * Its actions go through the flows that already exist: **Open** is a
 * session screen, **Continue** is `work_link resume` (an `E_EXISTS` jumps to
 * the session it names), **Start here** is the New session form in ticket
 * mode. The one edit is **Place in group…** — `work_link place`, a local
 * placement under the task's `placement_version`, so a placement made on
 * another device meanwhile is refused with `E_CONFLICT` rather than
 * overwritten. A tracker's own values are labelled as the tracker's: fleet
 * never edits a tracker. A placement keeps the placement's note unless the
 * person edited it (the hub clears a note a `place` does not send).
 *
 * Writes run in [callScope], which outlives this screen: backing out of a
 * task while its placement or resume is on the wire does not cancel the
 * request half way. What it answers is delivered back — the re-read, the
 * session to open — only while this screen's [scope] is still alive.
 */
class TaskViewModel(
    private val taskId: String,
    private val fleet: FleetState,
    private val actions: WorkActions,
    private val scope: CoroutineScope,
    private val canWrite: Boolean,
    /** The groups the Work tree knows, for *Place in group…*. */
    private val knownGroups: () -> List<GroupRef> = { emptyList() },
    /** Tasks per placeable group label, for the rows of *Place in group…* ("4 tasks"). */
    private val groupCounts: () -> Map<String, Int> = { emptyMap() },
    /** The epics the Work tree knows, for *Under epic…*. */
    private val knownEpics: () -> List<EpicFacet> = { emptyList() },
    private val onOpenSession: (Long) -> Unit = {},
    /** The New session form in ticket mode, for this key. */
    private val onStartHere: (String) -> Unit = {},
    /** Another task's page: the one this task is filed under. */
    private val onOpenTask: (String) -> Unit = {},
    private val clock: () -> Long = { epochSeconds() },
    private val utcOffset: (Long) -> Int = ::utcOffsetSeconds,
    private val refreshDebounceMs: Long = 2_000,
    /** Where writes run: the fleet's scope, not this screen's. */
    private val callScope: CoroutineScope = scope,
    /**
     * The comment box's text and its send, by task, outliving this screen
     * (review w16-5): null keeps them here only.
     */
    private val commentDrafts: TaskCommentDrafts? = null,
) {
    private data class Local(
        val loading: Boolean = false,
        val detail: TaskDetail? = null,
        val asOf: Long? = null,
        val placeOpen: Boolean = false,
        val busy: Boolean = false,
        /** This task's comment is on the wire, from this visit or one the person left ([TaskCommentDrafts.sending]). */
        val commentSending: Boolean = false,
        val error: Friendly? = null,
        val conflict: Boolean = false,
        val loadError: Friendly? = null,
        val gone: Boolean = false,
        val summarizing: Long? = null,
        val summary: PastWorkSummary? = null,
        val summaries: Map<Long, PastWorkSummary> = emptyMap(),
        val editOpen: Boolean = false,
        val parentLabel: String? = null,
        val subtaskOpen: Boolean = false,
        val promoteOpen: Boolean = false,
        val commentDraft: String = "",
        val trackerComments: List<TrackerCommentRow> = emptyList(),
        val trackerCommentsFailed: Boolean = false,
        /** The key whose tracker comments were read, so a re-read of the task does not ask the tracker again. */
        val trackerCommentsFor: String? = null,
        val fileOpen: Boolean = false,
        val result: TaskResult? = null,
        /** Every epic of fleet's own, read when *Under epic…* opens; null until then (or from a hub that cannot say). */
        val epics: List<EpicFacet>? = null,
    )

    private val local = MutableStateFlow(
        Local(
            commentDraft = commentDrafts?.text(taskId).orEmpty(),
            // A comment the hub refused after the person had left: said on return.
            error = commentDrafts?.takeFailure(taskId),
        ),
    )

    /** The re-read while an AI check runs on the hub. */
    private var checkPoll: Job? = null

    /** Bumped by every [load]: an answer from an earlier one, landing after a later one, is dropped. */
    private var loadSeq = 0L

    val state: StateFlow<TaskUiState> =
        combine(fleet.capabilities, fleet.status, fleet.orgs, local) { caps, status, orgs, l -> assemble(caps, status, orgs, l) }
            .stateIn(scope, SharingStarted.Eagerly, assemble(fleet.capabilities.value, fleet.status.value, fleet.orgs.value, local.value))

    init {
        scope.launch {
            // First read, and again on every reconnect.
            fleet.status.map { it.isConnected() }.distinctUntilChanged().collect { if (it) load() }
        }
        scope.launch {
            // Throttled, not debounced, and apart: a `work:changed` is never
            // held behind session rows, and a row whose status merely moved
            // is not a change ([workSignatureChanges]).
            merge(fleet.workChanges.throttleLatest(refreshDebounceMs), fleet.workSignatureChanges().throttleLatest(refreshDebounceMs))
                .collect { if (fleet.status.value.isConnected()) load() }
        }
        // How a comment sent from a visit the person left ended is heard on
        // the visit they are on (review w05-6): held while it is on the wire,
        // its words out of the box once the hub took them, its refusal said now.
        commentDrafts?.let { drafts ->
            scope.launch {
                drafts.sending.map { taskId in it }.distinctUntilChanged().collect { on -> local.update { it.copy(commentSending = on) } }
            }
            scope.launch {
                drafts.outcomes.collect { o ->
                    if (o.taskId != taskId) return@collect
                    if (o.body != null) local.update { it.copy(commentDraft = if (it.commentDraft.trim() == o.body) "" else it.commentDraft) }
                    if (o.failure != null) drafts.takeFailure(taskId)?.let { why -> local.update { it.copy(error = why) } }
                }
            }
        }
    }

    /** **Refresh**, or *Reload* after a conflict: read again, the tracker's comments too; the conflict is answered by the re-read. */
    fun refresh(): Job = scope.launch {
        local.update { l -> l.copy(trackerCommentsFor = null, error = l.error.takeIf { !l.conflict }, conflict = false) }
        load()
    }

    /**
     * Read the task, then what hangs off it. Latest wins: entered from a
     * reconnect, a work change, a write's re-read and the check poll, so an
     * earlier read's answer that lands after a later one is dropped rather
     * than shown over it. A write's refusal ([Local.error]) is not touched.
     */
    private suspend fun load() {
        if (!fleet.capabilities.value.has(WORK, TASK)) return
        val seq = ++loadSeq
        local.update { it.copy(loading = true) }
        try {
            val detail = actions.task(taskId)
            if (seq != loadSeq) return
            local.update { it.copy(loading = false, detail = detail, asOf = clock(), gone = false, loadError = null) }
            pollWhileChecking(detail.check)
            // The parent's name, for "Under …": a second read, and a parent
            // this token may not see (or one that is gone) just stays unnamed.
            val label = detail.task.parentTaskId?.let { orNullUnlessCancelled { actions.task(it).task.label } }
            if (seq != loadSeq) return
            local.update { it.copy(parentLabel = label) }
            // Fleet's own read first: the Result card (and its Make a task)
            // never waits on a live call to the tracker.
            loadResult(detail, seq)
            loadTrackerComments(detail, seq)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            if (seq != loadSeq) return
            if (t is HubError.Tool && t.isUnknownAction()) fleet.actionMissing(WORK, TASK)
            val gone = t is HubError.Tool && t.code == "E_NOTFOUND"
            local.update { it.copy(loading = false, gone = gone, loadError = if (gone) null else friendlyWork(t)) }
        }
    }

    /**
     * The ticket's own comments at its tracker, beside fleet's: read live from
     * the tracker, so once per key while this screen lives (Refresh reads
     * again), never on every `work:changed`. A failure is one quiet line.
     */
    private suspend fun loadTrackerComments(detail: TaskDetail, seq: Long) {
        val key = detail.task.key?.takeIf { it.isNotBlank() } ?: return
        if (detail.commentsTracker == null || !fleet.capabilities.value.has(WORK, TRACKER_COMMENTS)) return
        if (local.value.trackerCommentsFor == key) return
        local.update { it.copy(trackerCommentsFor = key) }
        val read = fleet.readOrNull(TRACKER_COMMENTS) { actions.trackerComments(key).comments }
        if (seq != loadSeq) {
            // A later load took over: it reads them again rather than trust this one.
            local.update { if (it.trackerCommentsFor == key) it.copy(trackerCommentsFor = null) else it }
            return
        }
        local.update { it.copy(trackerComments = read.orEmpty(), trackerCommentsFailed = read == null) }
    }

    /**
     * The item's result: fleet's own read, so with every load (a worker that
     * finishes changes it). A hub without the action, or a failed read,
     * leaves the last one shown.
     */
    private suspend fun loadResult(detail: TaskDetail, seq: Long) {
        val itemId = detail.task.itemId ?: return
        if (!fleet.capabilities.value.has(WORK, RESULT)) return
        var failed = false
        val read = fleet.readOrNull(RESULT, onFail = { failed = true }) { actions.result(itemId) }
        if (failed || seq != loadSeq) return
        local.update { it.copy(result = read) }
    }

    /** **Make a task** from follow-up [index] of the result; the re-read shows it made. */
    fun makeFollowup(index: Int): Job? {
        val r = state.value.result ?: return null
        if (r.followups.firstOrNull { it.index == index }?.itemId != null) return null
        return itemWrite(FOLLOWUP) { actions.followup(r.taskId, index) }
    }

    /** **Open**: a live session of the task. */
    fun openSession(link: WorkTaskLink) {
        val id = link.sessionId ?: return
        if (link.state == LinkState.Ended || link.state == LinkState.Rejected) return
        onOpenSession(id)
    }

    /** **Continue**: resume the last conversation on the task's key. */
    fun continueWork(): Job? {
        val s = state.value
        val key = s.task?.key ?: return null
        if (local.value.busy) return null
        if (!s.canContinue) return null.also { refuseOffline(RESUME) }
        local.update { it.copy(busy = true, error = null, conflict = false) }
        return callScope.launch {
            try {
                val row = actions.resume(key, null)
                local.update { it.copy(busy = false) }
                // Opened only while the task is still showing: a resume that
                // lands after the person left must not yank them into it.
                if (scope.isActive) onOpenSession(row.id)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val jump = (t as? HubError.Tool)?.existingSessionId()
                if (jump != null) {
                    local.update { it.copy(busy = false) }
                    if (scope.isActive) onOpenSession(jump)
                } else {
                    if (t is HubError.Tool && t.isUnknownAction()) fleet.actionMissing(WORK_LINK, RESUME)
                    local.update { it.copy(busy = false, error = friendlyWork(t)) }
                }
            }
        }
    }

    /** **Start here**: the New session form, in ticket mode. */
    fun startHere() {
        val s = state.value
        val key = s.task?.key ?: return
        if (!s.canStart) return
        onStartHere(key)
    }

    fun openPlace() {
        if (state.value.canPlace) local.update { it.copy(placeOpen = true) }
    }

    fun closePlace() {
        local.update { it.copy(placeOpen = false) }
    }

    /**
     * Put the task in [group] (a label; blank clears a person's placement).
     * Sent with the placement's version (`0` = "I expect none"); shown only
     * once the hub has answered, and an `E_CONFLICT` keeps the sheet's choice
     * unsent and says what the hub has now.
     *
     * [note] null keeps the placement's note as it is — the hub clears a note
     * a `place` leaves out, so it is sent back unchanged; a string (blank
     * included) is the person's edit. Clearing the placement drops its note
     * with it.
     */
    fun place(group: String, note: String? = null): Job? {
        val detail = state.value.detail ?: return null
        val task = detail.task
        if (local.value.busy) return null
        if (!state.value.canPlace) return null.also { refuseOffline(PLACE) }
        val label = group.trim()
        val sentNote = if (label.isEmpty()) null else (note ?: detail.placement?.note)?.trim()?.takeIf { it.isNotEmpty() }
        val expected = expectedPlacementVersion(detail)
        local.update { it.copy(busy = true, error = null, conflict = false) }
        return callScope.launch {
            try {
                if (!allowed(fleet.capabilities.value, fleet.status.value, PLACE)) {
                    refuseOffline(PLACE)
                    return@launch
                }
                val answered = actions.place(task.taskId, label, expectedVersion = expected, note = sentNote)
                local.update { l ->
                    val detail = l.detail ?: return@update l
                    // The answer is the task; its session list may be cut to
                    // the tree's size, so the one already read stays.
                    val sessions = answered.sessions.ifEmpty { detail.task.sessions }
                    l.copy(detail = detail.copy(task = answered.copy(sessions = sessions)), placeOpen = false)
                }
                // The re-read belongs to the screen: none once it is gone.
                if (scope.isActive) scope.launch { load() }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (t is HubError.Tool && t.isUnknownAction()) fleet.actionMissing(WORK_LINK, PLACE)
                local.update { it.copy(error = friendlyWorkWrite(t), conflict = t.isConflict()) }
            } finally {
                local.update { it.copy(busy = false) }
            }
        }
    }

    /** Back to the derived group: an empty `group`. */
    fun clearPlacement(): Job? = if (state.value.canClearPlacement) place("") else null

    /**
     * A Claude-written summary of a past session on this task (a model call
     * on its host), kept in the work's journal and shown until dismissed.
     */
    fun summarize(link: WorkTaskLink): Job? {
        val s = state.value
        val key = s.task?.key ?: return null
        if (!s.canSummarize || local.value.summarizing != null) return null
        local.update { it.copy(summarizing = link.linkId, error = null) }
        return callScope.launch {
            try {
                val summary = actions.summarize(key, link.linkId)
                local.update { it.copy(summarizing = null, summary = summary, summaries = it.summaries + (link.linkId to summary)) }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                local.update { it.copy(summarizing = null, error = friendly(t)) }
            }
        }
    }

    fun dismissSummary() {
        local.update { it.copy(summary = null) }
    }

    /** Clear: the drafted summary leaves its card. The journal keeps it; Summarize writes a new one. */
    fun clearSummary(linkId: Long) {
        local.update { l -> l.copy(summaries = l.summaries - linkId, summary = l.summary?.takeIf { it.linkId != linkId }) }
    }

    /**
     * **Link** on a suggested session: `confirm` under the link's version, so
     * one decided on another device first is refused, not overwritten. It
     * takes the session's primary only when the session has none (its row is
     * here and carries no work); an unknown session never loses its primary.
     */
    fun confirmLink(link: WorkTaskLink): Job? {
        val sessionId = link.sessionId ?: return null
        val row = fleet.sessions.value.firstOrNull { it.id == sessionId }
        val primary = row != null && row.work == null
        return decide(CONFIRM) { actions.confirm(sessionId, link.linkId, primary = primary, expectedVersion = link.linkVersion) }
    }

    /** **Not this** on a suggested session: `reject` under the link's version. */
    fun rejectLink(link: WorkTaskLink): Job? {
        val sessionId = link.sessionId ?: return null
        return decide(REJECT) { actions.reject(sessionId, link.linkId, expectedVersion = link.linkVersion) }
    }

    private fun decide(action: String, call: suspend () -> Unit): Job? {
        if (local.value.busy) return null
        if (!allowed(fleet.capabilities.value, fleet.status.value, action)) return null.also { refuseOffline(action) }
        local.update { it.copy(busy = true, error = null, conflict = false) }
        return callScope.launch {
            try {
                call()
                if (scope.isActive) scope.launch { load() }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (t is HubError.Tool && t.isUnknownAction()) fleet.actionMissing(WORK_LINK, action)
                local.update { it.copy(error = friendlyWorkWrite(t), conflict = t.isConflict()) }
            } finally {
                local.update { it.copy(busy = false) }
            }
        }
    }

    /** The banner's ✕: a write's refusal first, then a failed read's. */
    fun dismissError() {
        local.update { if (it.error != null) it.copy(error = null, conflict = false) else it.copy(loadError = null) }
    }

    fun openEdit() {
        if (state.value.canEdit) local.update { it.copy(editOpen = true, error = null, conflict = false) }
    }

    fun closeEdit() {
        local.update { it.copy(editOpen = false) }
    }

    /**
     * **Save** in the Edit sheet: only the fields that changed. The sheet
     * stays open on a refusal, with the hub's reason in it.
     */
    fun saveEdit(typed: TaskEdit): Job? {
        val itemId = state.value.task?.itemId ?: return null
        // Never sent to a hub that would drop them and call the edit saved.
        val edit = if (state.value.editSizes) typed else typed.withoutSizes()
        if (edit.isEmpty) return null.also { closeEdit() }
        return itemWrite(EDIT) {
            actions.editItem(
                itemId,
                title = edit.title,
                notes = edit.notes,
                assignees = edit.assignees,
                dueAt = edit.dueAt,
                priority = edit.priority,
                labels = edit.labels,
                estimate = edit.estimate,
                estimateUnit = edit.estimateUnit,
            )
            local.update { it.copy(editOpen = false) }
        }
    }

    /** **Under …**: the epic or task this one is filed under. */
    fun openParent() {
        state.value.parentTaskId?.let(onOpenTask)
    }

    /** A subtask in the list: its own page. */
    fun openChild(taskId: String) {
        if (taskId.isNotBlank()) onOpenTask(taskId)
    }

    fun openSubtask() {
        if (state.value.canAddSubtask) local.update { it.copy(subtaskOpen = true, error = null, conflict = false) }
    }

    fun closeSubtask() {
        local.update { it.copy(subtaskOpen = false) }
    }

    /**
     * **Create** in the Add subtask sheet: a new task filed under this one.
     * The sheet closes once the hub has made it and this page re-reads, so
     * the roll-up counts it; a refusal stays in the sheet with the hub's
     * reason (one past the deepest level, say).
     */
    fun addSubtask(title: String, notes: String, dueAt: String): Job? {
        val s = state.value
        val parent = s.task?.takeIf { it.editable }?.taskId ?: return null
        if (!s.canAddSubtask) return null.also { refuseOffline(CREATE) }
        return itemWrite(CREATE) {
            actions.createSubtask(parent, title.trim(), notes.trim().ifBlank { null }, dueAt.trim().ifBlank { null })
            local.update { it.copy(subtaskOpen = false) }
        }
    }

    /**
     * A status chip: a person's status for fleet's own task, final over the
     * derived one; for a tracker's ticket that takes it, a move at the
     * tracker (the hub reads the ticket back, which may settle on a
     * neighbouring status).
     */
    fun setStatus(status: StatusCategory): Job? {
        val s = state.value
        val itemId = s.task?.itemId ?: return null
        if (status == StatusCategory.Unknown || status == s.task?.statusCategory) return null
        return itemWrite(SET_STATUS) { actions.setStatus(itemId, status.wire) }
    }

    fun openPromote() {
        if (state.value.canPromote) local.update { it.copy(promoteOpen = true, error = null, conflict = false) }
    }

    fun closePromote() {
        local.update { it.copy(promoteOpen = false) }
    }

    /**
     * **Create ticket** in the Promote sheet: [target] with [container] (a
     * subtask of a ticket sends neither — it goes under that ticket). The
     * hub queues it; the task page then says it is being created, and the
     * task becomes the ticket — same sessions, comments and subtasks — once
     * the tracker answers. A refusal stays in the sheet with the hub's reason.
     */
    fun promote(target: PromoteTarget, container: String?): Job? {
        val s = state.value
        val itemId = s.task?.itemId ?: return null
        if (!s.canPromote) return null.also { refuseOffline(PROMOTE) }
        val under = target.parentKey != null
        return itemWrite(PROMOTE) {
            actions.promoteItem(itemId, if (under) null else target.trackerId, if (under) null else container?.trim()?.ifBlank { null })
            local.update { it.copy(promoteOpen = false) }
        }
    }

    /**
     * **Under epic…**: opens on the epics already known, and reads every
     * epic of fleet's own the way the desktop does — one tree read grouped by
     * epic, archived included, one task — so an epic with nothing under it
     * yet is offered too. A failed read (or a hub that does not group by
     * epic) leaves the ones the Work tree named.
     */
    fun openFile() {
        if (!state.value.canFile) return
        local.update { it.copy(fileOpen = true, error = null, conflict = false) }
        if (!fleet.capabilities.value.has(WORK, TREE)) return
        scope.launch {
            val page = fleet.readOrNull(TREE) { actions.tree(WorkTreeFilters(archived = true, groupBy = "epic"), limit = 1) } ?: return@launch
            val epics = epicChoicesFrom(page)
            if (epics.isNotEmpty()) local.update { it.copy(epics = epics) }
        }
    }

    fun closeFile() {
        local.update { it.copy(fileOpen = false) }
    }

    /** File the task under epic [parent] (`item:<id>`), or `""` to take it out to the top; then re-read. */
    fun fileUnder(parent: String): Job? {
        val s = state.value
        val itemId = s.task?.itemId ?: return null
        if (!s.canFile) return null.also { refuseOffline(SET_PARENT) }
        if (parent == (s.parentTaskId ?: "")) return null.also { closeFile() }
        return itemWrite(SET_PARENT) {
            actions.setParent(itemId, parent)
            local.update { it.copy(fileOpen = false) }
        }
    }

    fun setCommentDraft(text: String) {
        val t = text.take(COMMENT_MAX)
        local.update { it.copy(commentDraft = t) }
        commentDrafts?.keep(taskId, t)
    }

    /**
     * **Comment**: the box's text on the task, and with [postToTracker] (where
     * offered) on its ticket too. The box empties once the hub took it; a
     * refusal keeps it, with the hub's reason.
     */
    fun comment(postToTracker: Boolean = false): Job? {
        val s = state.value
        val itemId = s.task?.itemId ?: return null
        // The box's text as typed, not [state]'s: that copy follows a beat later.
        val body = local.value.commentDraft.trim().ifEmpty { return null }
        if (!s.canComment) return null.also { refuseOffline(COMMENT) }
        // One send per task, from any visit: a comment still on the wire from
        // a visit the person left is not posted a second time (review w16-5).
        if (commentDrafts?.startSend(taskId) == false) return null
        return itemWrite(COMMENT, onFailure = { why -> commentDrafts?.endSend(taskId, failure = why?.takeIf { !scope.isActive }) }) {
            actions.comment(itemId, body, postToTracker && s.canPostToTracker)
            commentDrafts?.endSend(taskId, failure = null)
            // Only what was sent leaves the box: words typed meanwhile stay.
            commentDrafts?.sent(taskId, body)
            local.update { it.copy(commentDraft = if (it.commentDraft.trim() == body) "" else it.commentDraft) }
        }
    }

    /** **Delete** one of the reader's own comments. */
    fun deleteComment(id: Long): Job? {
        val c = state.value.comments.firstOrNull { it.id == id } ?: return null
        if (!c.mine) return null
        return itemWrite(COMMENT_DELETE) { actions.deleteComment(id) }
    }

    /** A running check finishes on the hub: read the task again until it does. */
    private fun pollWhileChecking(check: TicketCheck?) {
        if (check?.state != "running" || checkPoll?.isActive == true) return
        checkPoll = scope.launch {
            delay(CHECK_POLL_MS)
            checkPoll = null
            if (fleet.status.value.isConnected()) load()
        }
    }

    /** **Test now** / **Rerun**: the AI check of the item's finished work. */
    fun runCheck(): Job? {
        val itemId = state.value.task?.itemId ?: return null
        if (!state.value.canRunCheck) return null
        return itemWrite(CHECK) { actions.runTicketCheck(itemId) }
    }

    /** **Accept anyway**: the failed check, with the person's note. */
    fun acceptCheck(note: String): Job? {
        val itemId = state.value.task?.itemId ?: return null
        if (!state.value.canAcceptCheck) return null
        return itemWrite(VERIFY) { actions.acceptTicketCheck(itemId, note) }
    }

    /** The project's switch: `off`, `ask` or `auto`, and its test command. */
    fun setCheck(mode: String, command: String): Job? {
        val setup = state.value.detail?.check?.setup ?: return null
        return itemWrite(CHECK_SETUP) { actions.setTicketCheck(setup.projectId, mode, command) }
    }

    /** One write about the item, then the task re-read. [onFailure] hears a write that did not go: its refusal's words, or null when none was made. */
    private fun itemWrite(action: String, onFailure: (Friendly?) -> Unit = {}, call: suspend () -> Unit): Job? {
        if (local.value.busy) return null.also { onFailure(null) }
        if (!allowed(fleet.capabilities.value, fleet.status.value, action)) return null.also { refuseOffline(action); onFailure(null) }
        local.update { it.copy(busy = true, error = null, conflict = false) }
        return callScope.launch {
            try {
                call()
                if (scope.isActive) scope.launch { load() }
            } catch (e: CancellationException) {
                onFailure(null)
                throw e
            } catch (t: Throwable) {
                if (t is HubError.Tool && t.isUnknownAction()) fleet.actionMissing(WORK_LINK, action)
                val unknown = mayHaveRun(t)
                val why = friendlyWorkWrite(t).let {
                    // A comment has no request id: sent again, it posts twice, to the tracker too (reviews w29-8, w39-4).
                    if (unknown && action == COMMENT) it.copy(body = "It may have been posted anyway. Check the comments before you send it again.") else it
                }
                onFailure(why)
                local.update { it.copy(error = why, conflict = t.isConflict()) }
                // The task as the hub has it now says whether it landed.
                if (unknown && scope.isActive) scope.launch { load() }
            } finally {
                local.update { it.copy(busy = false) }
            }
        }
    }

    /** A write this token and hub may make, tapped while offline: said, never silently dropped. */
    private fun refuseOffline(action: String) {
        if (canWrite && fleet.capabilities.value.has(WORK_LINK, action) && !fleet.status.value.isConnected()) {
            local.update { it.copy(error = OFFLINE_WRITE, conflict = false) }
        }
    }

    private fun allowed(caps: HubCapabilities, status: ConnectionStatus, action: String): Boolean =
        canWrite && status.isConnected() && caps.has(WORK_LINK, action)

    private fun assemble(caps: HubCapabilities, status: ConnectionStatus, orgs: OrgDirectory, l: Local): TaskUiState {
        val connected = status.isConnected()
        val detail = l.detail
        val task = detail?.task
        val links = task?.sessions.orEmpty()
        val active = links.filter { it.state == LinkState.Active }.sortedByDescending { it.primary }
        val suggested = links.filter { it.state == LinkState.Suggested }
        val past = links.filter { it.state == LinkState.Ended || it.state == LinkState.Rejected || it.state == LinkState.Unknown }
            .sortedByDescending { it.endedAt ?: it.decidedAt ?: Long.MIN_VALUE }
        // A live session on the task: a confirmed link whose session is
        // still there. Rejected, suggested and ended links never count.
        val hasLive = active.any { it.sessionId != null } || (task?.counts?.active ?: 0) > 0
        val key = task?.key?.takeIf { it.isNotBlank() }
        val orgLine = task?.orgId?.let { "${orgs.name(it)} · ${orgSourceWords(task.orgSource)}" }
            ?: task?.takeIf { it.orgSource != OrgSource.None }?.let { orgSourceWords(it.orgSource) }
        val group = task?.group
        val promoteTargets = detail?.promoteTargets.orEmpty()
        val promotion = detail?.promotion
        val promoting = promotion?.state == "pending"
        return TaskUiState(
            taskId = taskId,
            loading = l.loading,
            detail = detail,
            active = active,
            suggested = suggested,
            past = past,
            orgLine = orgLine,
            groupLine = group?.let { "${it.title} · ${groupSourceWords(it)}" }.orEmpty(),
            trackerControlled = group?.source == GroupSource.Tracker,
            connected = connected,
            canPlace = task != null && allowed(caps, status, PLACE),
            canClearPlacement = task != null && group?.isPlacedByHand == true && allowed(caps, status, PLACE),
            canContinue = key != null && !hasLive && past.any { it.isContinuable } && allowed(caps, status, RESUME),
            canStart = key != null && !hasLive && allowed(caps, status, START),
            placeOpen = l.placeOpen,
            knownGroups = placeableGroups(knownGroups()),
            groupCounts = groupCounts(),
            placementNote = detail?.placement?.note.orEmpty(),
            busy = l.busy || l.commentSending,
            error = l.error,
            conflict = l.conflict,
            loadError = l.loadError,
            gone = l.gone,
            stale = if (!connected && detail != null) l.asOf?.let { staleLine(it, utcOffset(it)) } else null,
            canSummarize = key != null && allowed(caps, status, SUMMARIZE),
            summarizing = l.summarizing,
            summary = l.summary,
            summaries = l.summaries,
            canDecide = suggested.isNotEmpty() && allowed(caps, status, CONFIRM) && allowed(caps, status, REJECT),
            orgName = task?.orgId?.let { orgs.name(it) },
            orgColor = task?.orgId?.let { orgs.orgs[it]?.color },
            canEdit = task?.editable == true && allowed(caps, status, EDIT),
            editSizes = caps.accepts(WORK_LINK, PRIORITY),
            canSetStatus = (task?.editable == true || task?.movesAtTracker == true) && allowed(caps, status, SET_STATUS),
            statusAtTracker = task?.takeIf { it.movesAtTracker }?.let { it.trackerName?.ifBlank { null } ?: "its tracker" },
            editOpen = l.editOpen,
            notesLocked = task?.origin == "agent",
            parentLabel = l.parentLabel,
            subtaskRollup = task?.let(::subtaskRollup),
            canAddSubtask = task != null && takesSubtask(task) && allowed(caps, status, CREATE),
            subtaskOpen = l.subtaskOpen,
            editFields = detail?.let {
                TaskEditFields(
                    title = it.task.title,
                    notes = it.notes.orEmpty(),
                    assignees = it.task.assignees,
                    dueAt = it.task.dueAt.orEmpty(),
                    priority = it.task.priority.orEmpty(),
                    labels = it.task.labels,
                    estimate = it.task.estimate?.takeIf { e -> e > 0.0 } ?: 0.0,
                    estimateUnit = it.task.estimateUnit?.takeIf { u -> u == "hours" } ?: "points",
                )
            } ?: TaskEditFields(),
            canRunCheck = detail?.check?.canRun == true && allowed(caps, status, CHECK),
            canAcceptCheck = detail?.check?.acceptable == true && allowed(caps, status, VERIFY),
            canSetupCheck = detail?.check?.setup != null && allowed(caps, status, CHECK_SETUP),
            canPromote = task?.itemId != null && promoteTargets.isNotEmpty() && !promoting && allowed(caps, status, PROMOTE),
            promoteOpen = l.promoteOpen,
            promoteHint = detail?.promoteHint?.takeIf {
                task?.itemId != null && promoteTargets.isEmpty() && !promoting && canWrite && caps.has(WORK_LINK, PROMOTE)
            },
            promotionLine = promotion?.let(::promotionLine),
            canComment = task?.itemId != null && allowed(caps, status, COMMENT),
            canPostToTracker = detail?.commentsTracker != null && detail.canPostToTracker && allowed(caps, status, COMMENT),
            canDeleteComment = allowed(caps, status, COMMENT_DELETE),
            commentDraft = l.commentDraft,
            canFile = task?.editable == true && !task.epic && allowed(caps, status, SET_PARENT),
            epicChoices = (l.epics ?: knownEpics())
                .filter { it.taskId.startsWith("item:") && it.taskId != task?.taskId && it.taskId != task?.parentTaskId },
            fileOpen = l.fileOpen,
            trackerComments = l.trackerComments.takeIf { detail?.commentsTracker != null }.orEmpty(),
            trackerCommentsFailed = l.trackerCommentsFailed && detail?.commentsTracker != null,
            result = l.result?.takeIf { detail?.task?.itemId != null },
            canFollowup = l.result != null && allowed(caps, status, FOLLOWUP),
            criteria = acceptanceCriteria(detail?.description?.takeIf { it.isNotBlank() } ?: detail?.notes.orEmpty()),
        )
    }

    private companion object {
        /**
         * Something **Continue** can resume: an ended link — the session was
         * on this task and has left it — whose conversation can resume and
         * is not held by a session that is still live (an ended link keeps
         * its `session_id` only while that session lives on, and the hub
         * never resumes a conversation a live session holds).
         */
        val WorkTaskLink.isContinuable: Boolean
            get() = state == LinkState.Ended && resumable && sessionId == null

        /**
         * The version a placement is sent under: the task's
         * `placement_version`, else the placement's own, else `0` ("I expect
         * none").
         */
        fun expectedPlacementVersion(detail: TaskDetail): Long =
            detail.task.placementVersion.takeIf { it != 0L } ?: detail.placement?.version ?: 0L

        const val TASK = "task"
        const val TREE = "tree"

        /** A `work_link` argument only a hub whose `edit` takes priority, labels and estimate names. */
        const val PRIORITY = "priority"
        const val PLACE = "place"
        const val RESUME = "resume"
        const val START = "start"
        const val SUMMARIZE = "summarize"
        const val CONFIRM = "confirm"
        const val REJECT = "reject"
        const val EDIT = "edit"
        const val SET_STATUS = "set_status"
        const val CREATE = "create"
        const val CHECK = "check"
        const val VERIFY = "verify"
        const val CHECK_SETUP = "check_setup"
        const val PROMOTE = "promote"
        const val COMMENT = "comment"
        const val SET_PARENT = "set_parent"
        const val COMMENT_DELETE = "comment_delete"
        const val TRACKER_COMMENTS = "tracker_comments"
        const val RESULT = "result"
        const val FOLLOWUP = "followup"
        const val CHECK_POLL_MS = 10_000L
    }
}

/** What the task page says about a promotion on its way, or one that was not made (the desktop's words). */
internal fun promotionLine(p: PromotionView): String? {
    val where = p.tracker.ifBlank { "the tracker" }
    return when (p.state) {
        // A try already failed (r2 w07-3): the hub serves its error while it
        // retries, so a promotion stuck for hours does not read as just sent.
        // The hub's in-flight marker (`sending`) is no failure (review w29-6).
        "pending" -> p.error?.takeIf { it.isNotBlank() && it != "sending" }?.let { "Still trying to create the ticket in $where: $it" } ?: "Creating the ticket in $where…"
        "sending" -> "Creating the ticket in $where…"
        "failed" -> "Not created in $where: ${p.error ?: "the tracker refused it"}"
        else -> null
    }
}

/**
 * The task comment box beyond one visit (review w16-5): its text by task,
 * which comment is on the wire, and a refusal that came after the person had
 * left, said when they come back. Held by the app for this run; a task page
 * is a new view model on every visit.
 */
class TaskCommentDrafts {
    private val texts = mutableMapOf<String, String>()
    private val _sending = MutableStateFlow<Set<String>>(emptySet())
    private val failures = mutableMapOf<String, Friendly>()
    private val _outcomes = MutableSharedFlow<CommentOutcome>(extraBufferCapacity = 16)
    private var hub: String? = null

    /** The tasks with a comment on the wire, for the page on screen. */
    val sending: StateFlow<Set<String>> = _sending.asStateFlow()

    /** How a send ended, for the page on screen: the one that sent it may be gone. */
    val outcomes: SharedFlow<CommentOutcome> = _outcomes.asSharedFlow()

    /** Task ids repeat across hubs: another hub's boxes and refusals go. */
    fun forHub(hubUrl: String) {
        if (hub != null && hub != hubUrl) {
            texts.clear()
            failures.clear()
            _sending.value = emptySet()
        }
        hub = hubUrl
    }

    fun text(taskId: String): String? = texts[taskId]

    fun keep(taskId: String, text: String) {
        if (text.isEmpty()) texts.remove(taskId) else texts[taskId] = text
    }

    /** Mark [taskId]'s comment on the wire; false when one already is. */
    fun startSend(taskId: String): Boolean {
        var added = false
        _sending.update {
            added = taskId !in it
            it + taskId
        }
        return added
    }

    /**
     * The send is over; [failure] is a refusal the page that sent it was not
     * there to read. A page on that task now takes it ([outcomes]); else it
     * waits for the next visit ([takeFailure]).
     */
    fun endSend(taskId: String, failure: Friendly?) {
        _sending.update { it - taskId }
        if (failure != null) {
            failures[taskId] = failure
            _outcomes.tryEmit(CommentOutcome(taskId, body = null, failure = failure))
        }
    }

    /** The hub took [body]: the box forgets it, unless it holds other words by now. */
    fun sent(taskId: String, body: String) {
        if (texts[taskId]?.trim() == body) texts.remove(taskId)
        _outcomes.tryEmit(CommentOutcome(taskId, body = body, failure = null))
    }

    /** A refusal kept for the next visit, once. */
    fun takeFailure(taskId: String): Friendly? = failures.remove(taskId)
}

/** How a comment's send ended: the hub took [body], or refused with [failure]. */
data class CommentOutcome(val taskId: String, val body: String?, val failure: Friendly?)
