@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.ConnectionStatus
import dev.claudefleet.mobile.model.GroupRef
import dev.claudefleet.mobile.model.GroupSource
import dev.claudefleet.mobile.model.LinkState
import dev.claudefleet.mobile.model.TaskDetail
import dev.claudefleet.mobile.model.WorkTask
import dev.claudefleet.mobile.net.HubCapabilities
import dev.claudefleet.mobile.model.PromotionView
import dev.claudefleet.mobile.net.HubError
import dev.claudefleet.mobile.net.ToolCatalog
import dev.claudefleet.mobile.net.json
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val DETAIL: TaskDetail = json.decodeFromString(TaskDetail.serializer(), WorkTreeJson.TASK)

/** The same task with its live and suggested sessions gone: only past work, one resumable. */
private val PAST_ONLY: TaskDetail = DETAIL.copy(
    task = DETAIL.task.copy(
        sessions = DETAIL.task.sessions.filter { it.state == LinkState.Ended || it.state == LinkState.Rejected },
        counts = DETAIL.task.counts.copy(active = 0, suggested = 0),
    ),
)

private class TaskNav {
    val opened = mutableListOf<Long>()
    val started = mutableListOf<String>()
    val tasks = mutableListOf<String>()
}

private fun TestScope.taskVm(
    fleet: WorkFleet = WorkFleet(),
    actions: FakeWorkActions = FakeWorkActions().apply { taskAnswer = DETAIL },
    canWrite: Boolean = true,
    nav: TaskNav = TaskNav(),
    scope: CoroutineScope = backgroundScope,
    callScope: CoroutineScope = scope,
    epics: List<dev.claudefleet.mobile.model.EpicFacet> = emptyList(),
    commentDrafts: TaskCommentDrafts? = null,
) = TaskViewModel(
    taskId = "item:12",
    fleet = fleet,
    actions = actions,
    scope = scope,
    canWrite = canWrite,
    knownGroups = {
        listOf(
            GroupRef("label:Payments", "Payments", GroupSource.Rule),
            GroupRef("label:Ops", "Ops", GroupSource.Manual),
            // Derived: where a task sits by itself, never offered as a placement.
            GroupRef("tracker:1:ABC", "ABC", GroupSource.Tracker),
            GroupRef("repo:acme/api", "acme/api", GroupSource.Repo),
        )
    },
    knownEpics = { epics },
    onOpenSession = { nav.opened += it },
    onStartHere = { nav.started += it },
    onOpenTask = { nav.tasks += it },
    clock = { 1_790_000_000 },
    utcOffset = { 0 },
    refreshDebounceMs = 500,
    callScope = callScope,
    commentDrafts = commentDrafts,
)

class TaskViewModelTest {

    /** Every session, by state: active (primary first), suggested, and past — ended and rejected, never active. */
    @Test
    fun it_reads_the_task_and_sorts_its_sessions_by_state() = runTest {
        val vm = taskVm()
        runCurrent()

        val s = vm.state.value
        assertEquals(listOf(42L), s.active.map { it.linkId })
        assertEquals(listOf(43L), s.suggested.map { it.linkId })
        assertEquals(listOf(40L, 39L), s.past.map { it.linkId }, "ended newest first, then the rejected one")
        assertEquals("Org 1 · from its tracker", s.orgLine)
        assertEquals("ABC · from the tracker (ABC)", s.groupLine)
        assertTrue(s.trackerControlled, "the tracker's own group is labelled as such")
        assertEquals(listOf("Payments", "Ops"), s.knownGroups, "only a person's or a rule's groups — never the tracker's or a repository's")
        assertFalse(s.canContinue || s.canStart, "a live session is on it: Open, not a second one")
        assertTrue(s.canPlace)
    }

    /**
     * Place sends the placement's version, and the placement's note back
     * unchanged (the hub clears a note a `place` leaves out); it is shown
     * only after the hub answers, then re-read.
     */
    @Test
    fun placing_sends_the_placement_version_and_keeps_the_note() = runTest {
        val actions = FakeWorkActions().apply {
            taskAnswer = DETAIL
            placeAnswer = DETAIL.task.copy(group = GroupRef("label:Payments", "Payments", GroupSource.Manual), placementVersion = 3, sessions = emptyList())
        }
        val vm = taskVm(actions = actions)
        runCurrent()
        assertEquals("moved for the audit", vm.state.value.placementNote)
        vm.openPlace()

        vm.place(" Payments ")
        runCurrent()

        assertEquals(listOf("place item:12 \"Payments\" v=2 note=\"moved for the audit\""), actions.calls)
        assertEquals(2, actions.taskCalls, "the answer is followed by a re-read")
        assertFalse(vm.state.value.placeOpen)
    }

    /** An edited note is sent as edited; an emptied one is dropped on purpose; clearing the placement drops it too. */
    @Test
    fun an_edited_note_is_sent_and_clearing_drops_it() = runTest {
        val placed = DETAIL.copy(task = DETAIL.task.copy(group = GroupRef("label:Ops", "Ops", GroupSource.Manual)))
        val actions = FakeWorkActions().apply { taskAnswer = placed }
        val vm = taskVm(actions = actions)
        runCurrent()

        vm.place("Ops", note = " for the release ")
        runCurrent()
        vm.place("Ops", note = "")
        runCurrent()
        vm.clearPlacement()
        runCurrent()

        assertEquals(
            listOf("place item:12 \"Ops\" v=2 note=\"for the release\"", "place item:12 \"Ops\" v=2", "place item:12 \"\" v=2"),
            actions.calls,
        )
    }

    /**
     * A placement runs in the fleet's scope: backing out of the task while it
     * is on the wire does not cancel it, and nothing is re-read for a screen
     * that is gone.
     */
    @Test
    fun a_placement_outlives_the_screen_that_sent_it() = runTest {
        val gate = CompletableDeferred<Unit>()
        var answered = false
        val actions = FakeWorkActions().apply {
            taskAnswer = DETAIL
            writeGate = { gate.await(); answered = true }
        }
        val screen = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))
        val vm = taskVm(actions = actions, scope = screen, callScope = backgroundScope)
        runCurrent()
        vm.place("Ops")
        runCurrent()

        screen.cancel()
        gate.complete(Unit)
        runCurrent()

        assertEquals(1, actions.calls.count { it.startsWith("place") }, "sent once")
        assertTrue(answered, "and answered, though the screen is gone")
        assertEquals(1, actions.taskCalls, "no re-read for a screen that no longer exists")
    }

    /** Another device placed it first: nothing is shown as saved, the sheet stays, and the hub's sentence says why. */
    @Test
    fun a_conflicting_placement_is_refused_and_says_so() = runTest {
        val actions = FakeWorkActions().apply {
            taskAnswer = DETAIL
            failWrite = HubError.Tool("E_CONFLICT", "placed in Ops on another device", buildJsonObject { put("version", 2) })
        }
        val vm = taskVm(actions = actions)
        runCurrent()
        vm.openPlace()

        vm.place("Payments")
        runCurrent()

        val s = vm.state.value
        assertTrue(s.conflict)
        assertEquals("Changed on another device", s.error?.title)
        assertEquals("placed in Ops on another device", s.error?.body)
        assertEquals("ABC", s.task?.group?.title, "the old group stays until a read says otherwise")
        assertTrue(s.placeOpen)
        vm.refresh()
        runCurrent()
        assertNull(vm.state.value.error)
    }

    @Test
    fun a_placement_by_hand_can_be_cleared_back_to_what_is_derived() = runTest {
        val placed = DETAIL.copy(task = DETAIL.task.copy(group = GroupRef("label:Ops", "Ops", GroupSource.Manual), placementVersion = 2))
        val actions = FakeWorkActions().apply { taskAnswer = placed }
        val vm = taskVm(actions = actions)
        runCurrent()

        assertTrue(vm.state.value.canClearPlacement)
        vm.clearPlacement()
        runCurrent()

        assertEquals(listOf("place item:12 \"\" v=2"), actions.calls)
    }

    @Test
    fun a_readonly_token_and_a_dropped_connection_both_mean_no_edits() = runTest {
        val actions = FakeWorkActions().apply { taskAnswer = PAST_ONLY }
        val readonly = taskVm(actions = actions, canWrite = false)
        runCurrent()
        assertFalse(readonly.state.value.canPlace || readonly.state.value.canContinue || readonly.state.value.canStart)
        assertNull(readonly.place("Ops"))

        val fleet = WorkFleet()
        val offline = taskVm(fleet = fleet, actions = actions)
        runCurrent()
        assertTrue(offline.state.value.canPlace)
        fleet.status.value = ConnectionStatus.Offline("not connected")
        runCurrent()
        assertFalse(offline.state.value.canPlace || offline.state.value.canContinue)
        assertEquals("Offline · as of 14:13", offline.state.value.stale)
        assertNull(offline.place("Ops"))
        runCurrent()
        assertTrue(actions.calls.isEmpty())
        assertEquals(OFFLINE_WRITE, offline.state.value.error, "refused out loud, never queued")
    }

    /** Only past work: **Continue** resumes it and opens what the hub made; **Start here** opens the form. */
    @Test
    fun continue_resumes_the_key_and_start_here_opens_the_form() = runTest {
        val actions = FakeWorkActions().apply { taskAnswer = PAST_ONLY }
        val nav = TaskNav()
        val vm = taskVm(actions = actions, nav = nav)
        runCurrent()
        assertTrue(vm.state.value.canContinue && vm.state.value.canStart)

        vm.continueWork()
        runCurrent()
        vm.startHere()

        assertEquals(listOf("resume ABC-12 -"), actions.calls)
        assertEquals(listOf(99L), nav.opened)
        assertEquals(listOf("ABC-12"), nav.started)
    }

    /**
     * Continue needs an *ended* link that can resume: a rejected link (the
     * session was never on this task) does not enable it, nor does an ended
     * link whose session still lives (it holds the conversation), nor a
     * suggestion.
     */
    @Test
    fun only_an_ended_resumable_link_no_live_session_holds_enables_continue() = runTest {
        val ended = PAST_ONLY.task.sessions.first { it.state == LinkState.Ended }
        val rejected = PAST_ONLY.task.sessions.first { it.state == LinkState.Rejected }
        fun only(vararg links: dev.claudefleet.mobile.model.WorkTaskLink) =
            PAST_ONLY.copy(task = PAST_ONLY.task.copy(sessions = links.toList(), counts = PAST_ONLY.task.counts.copy(active = 0, suggested = 0)))

        val cases = listOf(
            only(rejected.copy(resumable = true, sessionId = 8)) to false,
            only(ended.copy(sessionId = 8)) to false,
            only(ended.copy(state = LinkState.Suggested, sessionId = 8, resumable = true)) to false,
            only(ended.copy(resumable = false)) to false,
            only(ended, rejected.copy(resumable = true)) to true,
        )
        for ((detail, expected) in cases) {
            val vm = taskVm(actions = FakeWorkActions().apply { taskAnswer = detail })
            runCurrent()
            assertEquals(expected, vm.state.value.canContinue, detail.task.sessions.joinToString { "${it.state}/${it.sessionId}/${it.resumable}" })
        }
        // A live, confirmed link to a live session: Open, never Continue.
        val live = taskVm()
        runCurrent()
        assertFalse(live.state.value.canContinue)
    }

    @Test
    fun continue_that_finds_a_live_session_jumps_to_it() = runTest {
        val actions = FakeWorkActions().apply {
            taskAnswer = PAST_ONLY
            fail = HubError.Tool("E_EXISTS", "ABC-12 is live", buildJsonObject { put("session_id", 41) })
        }
        val nav = TaskNav()
        val vm = taskVm(actions = actions, nav = nav)
        runCurrent()

        vm.continueWork()
        runCurrent()

        assertEquals(listOf(41L), nav.opened)
        assertNull(vm.state.value.error)
    }

    /** Open is for a live session; a past one has nothing to open. */
    @Test
    fun open_goes_to_a_live_session_only() = runTest {
        val nav = TaskNav()
        val vm = taskVm(nav = nav)
        runCurrent()

        vm.openSession(vm.state.value.active.single())
        vm.openSession(vm.state.value.past.first())

        assertEquals(listOf(7L), nav.opened)
    }

    @Test
    fun a_task_the_hub_does_not_show_is_gone_not_an_error() = runTest {
        val vm = taskVm(actions = FakeWorkActions())
        runCurrent()

        assertTrue(vm.state.value.gone)
        assertNull(vm.state.value.error)
    }

    @Test
    fun a_work_change_rereads_the_task_at_once_then_throttled() = runTest {
        val fleet = WorkFleet()
        val actions = FakeWorkActions().apply { taskAnswer = DETAIL }
        taskVm(fleet = fleet, actions = actions)
        runCurrent()
        assertEquals(1, actions.taskCalls)

        fleet.workChanges.emit(1)
        fleet.workChanges.emit(2)
        runCurrent()
        assertEquals(2, actions.taskCalls, "the first change re-reads at once")
        advanceTimeBy(501)
        runCurrent()

        assertEquals(3, actions.taskCalls, "the rest of the burst folds into one more")
    }

    @Test
    fun link_and_placement_words_say_state_in_words() {
        val s = DETAIL.task.sessions
        assertEquals("secondary", linkStateWords(s[0].copy(primary = false)))
        // A placement is local: its words never claim the tracker moved.
        assertEquals("placed by a person", groupSourceWords(WorkTask().group.copy(source = GroupSource.Manual)))
    }

    @Test
    fun a_past_session_is_summarised_and_the_summary_stays_until_dismissed() = runTest {
        val actions = FakeWorkActions().apply { taskAnswer = PAST_ONLY }
        val vm = taskVm(actions = actions)
        runCurrent()
        assertTrue(vm.state.value.canSummarize)
        val past = vm.state.value.past.first()

        vm.summarize(past)
        runCurrent()

        assertEquals("summarize ABC-12 ${past.linkId}", actions.calls.last())
        assertEquals("It fixed the refund rounding.", vm.state.value.summary?.summary)
        vm.dismissSummary()
        runCurrent()
        assertEquals(null, vm.state.value.summary)
    }

    /** New layout (14.9): each summary stays inline on its own card until Clear, and Regenerate replaces it. */
    @Test
    fun summaries_stay_on_their_card_until_cleared() = runTest {
        val actions = FakeWorkActions().apply { taskAnswer = PAST_ONLY }
        val vm = taskVm(actions = actions)
        runCurrent()
        val past = vm.state.value.past.first()

        vm.summarize(past)
        runCurrent()
        assertEquals("It fixed the refund rounding.", vm.state.value.summaries[past.linkId]?.summary)

        actions.summaryAnswer = actions.summaryAnswer.copy(summary = "Second draft.")
        vm.summarize(past)
        runCurrent()
        assertEquals("Second draft.", vm.state.value.summaries[past.linkId]?.summary)

        vm.clearSummary(past.linkId)
        runCurrent()
        assertNull(vm.state.value.summaries[past.linkId])
    }

    /**
     * A suggested session is answered on the task (14.9): Link confirms under
     * the link's version and never takes a primary from a session the phone
     * cannot see; Not this rejects; each re-reads the task.
     */
    @Test
    fun a_suggested_session_is_linked_or_turned_down_on_the_task() = runTest {
        val actions = FakeWorkActions().apply { taskAnswer = DETAIL }
        val vm = taskVm(actions = actions)
        runCurrent()
        assertTrue(vm.state.value.canDecide)
        val suggested = vm.state.value.suggested.single()
        val reads = actions.taskCalls

        vm.confirmLink(suggested)
        runCurrent()
        assertEquals("confirm ${suggested.sessionId} ${suggested.linkId} primary=false v=${suggested.linkVersion}", actions.workArgs.last())
        assertTrue(actions.taskCalls > reads, "the task is read again")

        vm.rejectLink(suggested)
        runCurrent()
        assertEquals("reject ${suggested.sessionId} ${suggested.linkId} v=${suggested.linkVersion}", actions.workArgs.last())
    }

    @Test
    fun linking_is_refused_offline_and_nothing_is_sent() = runTest {
        val fleet = WorkFleet()
        val actions = FakeWorkActions().apply { taskAnswer = DETAIL }
        val vm = taskVm(fleet = fleet, actions = actions)
        runCurrent()
        val suggested = vm.state.value.suggested.single()
        fleet.status.value = ConnectionStatus.Offline("gone")
        runCurrent()
        assertFalse(vm.state.value.canDecide)

        assertNull(vm.confirmLink(suggested))
        runCurrent()
        assertTrue(actions.workArgs.none { it.startsWith("confirm") })
        assertEquals(OFFLINE_WRITE, vm.state.value.error)
    }

    // ---- fleet's own task: its status and Edit (claude-fleet task editing) ----

    private val local: TaskDetail = DETAIL.copy(
        task = DETAIL.task.copy(
            kind = dev.claudefleet.mobile.model.TaskKind.Local,
            origin = "manual",
            dueAt = "2026-10-16",
            assignees = listOf("Ana"),
            statusCategory = dev.claudefleet.mobile.model.StatusCategory.Todo,
        ),
        notes = "old",
    )

    /** A ticket is its tracker's: no status chips, no Edit. Fleet's own task gets both. */
    @Test
    fun only_fleets_own_task_offers_status_and_edit() = runTest {
        val ticket = taskVm()
        runCurrent()
        assertFalse(ticket.state.value.canEdit || ticket.state.value.canSetStatus)

        val own = taskVm(actions = FakeWorkActions().apply { taskAnswer = local })
        runCurrent()
        val s = own.state.value
        assertTrue(s.canEdit && s.canSetStatus)
        assertEquals(TaskEditFields(title = "Login fails", notes = "old", assignees = listOf("Ana"), dueAt = "2026-10-16"), s.editFields)

        val readonly = taskVm(actions = FakeWorkActions().apply { taskAnswer = local }, canWrite = false)
        runCurrent()
        assertFalse(readonly.state.value.canEdit || readonly.state.value.canSetStatus)
    }

    /** Save sends only what changed, closes the sheet once the hub answered, and re-reads. */
    @Test
    fun saving_an_edit_sends_only_the_changed_fields() = runTest {
        val actions = FakeWorkActions().apply { taskAnswer = local }
        val vm = taskVm(actions = actions)
        runCurrent()
        vm.openEdit()
        runCurrent()
        assertTrue(vm.state.value.editOpen)

        val edit = taskEditOf("Login fails", "old", "Ana, Bo", "", vm.state.value.editFields, notesLocked = false)
        vm.saveEdit(edit)
        runCurrent()

        assertEquals(listOf("edit 12 title=null notes=null assignees=[Ana, Bo] due="), actions.calls)
        assertFalse(vm.state.value.editOpen)
        assertEquals(2, actions.taskCalls, "the answer is followed by a re-read")
    }

    /** A hub whose `work_link` names `priority` (and labels and estimate): what the Edit sheet needs to offer them. */
    private val sized = HubCapabilities.of(
        ToolCatalog(setOf("work", "work_link"), params = mapOf("work_link" to setOf("action", "item_id", "priority", "labels", "estimate", "estimate_unit"))),
    )

    /** A priority picked in the sheet goes with the edit. */
    @Test
    fun an_edit_sends_a_new_priority() = runTest {
        val actions = FakeWorkActions().apply { taskAnswer = local }
        val vm = taskVm(fleet = WorkFleet(caps = sized), actions = actions)
        runCurrent()
        assertTrue(vm.state.value.editSizes)
        runCurrent()
        vm.openEdit()
        runCurrent()
        val before = vm.state.value.editFields
        vm.saveEdit(taskEditOf(before.title, before.notes, before.assignees.joinToString(", "), before.dueAt, before, notesLocked = false, priority = "urgent"))
        runCurrent()
        assertEquals(listOf("edit 12 title=null notes=null assignees=null due=null priority=urgent"), actions.calls)
    }

    /** Labels and an estimate typed in the sheet go with the edit. */
    @Test
    fun an_edit_sends_labels_and_an_estimate() = runTest {
        val actions = FakeWorkActions().apply { taskAnswer = local }
        val vm = taskVm(fleet = WorkFleet(caps = sized), actions = actions)
        runCurrent()
        vm.openEdit()
        runCurrent()
        val before = vm.state.value.editFields
        vm.saveEdit(
            taskEditOf(
                before.title, before.notes, before.assignees.joinToString(", "), before.dueAt, before,
                notesLocked = false, labels = "ui, auth", estimate = "2", unit = "hours",
            ),
        )
        runCurrent()
        assertEquals(
            listOf("edit 12 title=null notes=null assignees=null due=null labels=[ui, auth] estimate=2.0 unit=hours"),
            actions.calls,
        )
    }

    /**
     * A hub whose `edit` predates priority, labels and estimate (it would drop
     * them and call the edit saved): the sheet does not offer them, and they
     * are never sent — an edit of nothing else sends nothing.
     */
    @Test
    fun an_older_hub_is_never_sent_priority_labels_or_estimate() = runTest {
        val actions = FakeWorkActions().apply { taskAnswer = local }
        val vm = taskVm(actions = actions)
        runCurrent()
        assertFalse(vm.state.value.editSizes)
        vm.openEdit()
        runCurrent()
        assertTrue(vm.state.value.editOpen, "seen open first (review 12-08 w71-4)")
        assertNull(vm.saveEdit(TaskEdit(priority = "urgent", labels = listOf("api"))))
        runCurrent()
        assertFalse(vm.state.value.editOpen)
        vm.openEdit()
        vm.saveEdit(TaskEdit(title = "Login fails often", priority = "urgent", estimate = 2.0, estimateUnit = "hours"))
        runCurrent()
        assertEquals(listOf("edit 12 title=Login fails often notes=null assignees=null due=null"), actions.calls)
    }

    /**
     * A refusal stays in its sheet while the task is re-read around it: a
     * read (any work change fleet-wide) answers for itself, never for a write.
     */
    @Test
    fun a_reread_does_not_wipe_a_refusal_the_sheet_is_showing() = runTest {
        val fleet = WorkFleet()
        val actions = FakeWorkActions().apply {
            taskAnswer = local
            failWrite = HubError.Tool("E_INVALID", "local work nests three levels deep at most")
        }
        val vm = taskVm(fleet = fleet, actions = actions)
        runCurrent()
        vm.openFile()
        vm.fileUnder("item:40")
        runCurrent()
        assertEquals("local work nests three levels deep at most", vm.state.value.error?.body)

        fleet.workChanges.tryEmit(1)
        runCurrent()
        assertEquals(2, actions.taskCalls)
        assertEquals("local work nests three levels deep at most", vm.state.value.error?.body, "still there for the sheet")
        assertTrue(vm.state.value.fileOpen)

        // A failed read is its own line, and leaves the refusal alone too.
        actions.failTask = HubError.Tool("E_INVALID", "db locked")
        vm.refresh()
        runCurrent()
        assertEquals("db locked", vm.state.value.loadError?.body)
        assertEquals("local work nests three levels deep at most", vm.state.value.error?.body)
        vm.dismissError()
        vm.dismissError()
        runCurrent()
        assertNull(vm.state.value.error)
        assertNull(vm.state.value.loadError)
    }

    /** Latest wins: an earlier read that answers after a later one is not shown over it. */
    @Test
    fun an_earlier_read_landing_late_is_dropped() = runTest {
        val fleet = WorkFleet()
        val old = local.copy(task = local.task.copy(priority = "low"))
        val new = local.copy(task = local.task.copy(priority = "urgent"))
        val first = CompletableDeferred<Unit>()
        val actions = FakeWorkActions().apply {
            taskAnswer = old
            taskGate = { n -> if (n == 1) first.await() }
        }
        val vm = taskVm(fleet = fleet, actions = actions)
        runCurrent()
        actions.taskAnswer = new
        fleet.workChanges.tryEmit(1)
        runCurrent()
        assertEquals("urgent", vm.state.value.task?.priority)

        actions.taskAnswer = old
        first.complete(Unit)
        runCurrent()
        assertEquals("urgent", vm.state.value.task?.priority, "the first read's late answer is dropped")
        assertFalse(vm.state.value.loading)
    }

    /** Fleet's own result is read before the live call to the tracker: the Result card never waits on it. */
    @Test
    fun the_result_does_not_wait_for_the_trackers_comments() = runTest {
        val r = dev.claudefleet.mobile.model.taskResultFrom(json.parseToJsonElement(resultJson))
        val tracker = CompletableDeferred<Unit>()
        val actions = FakeWorkActions().apply {
            taskAnswer = DETAIL.copy(commentsTracker = "Acme Jira")
            resultAnswer = r
            trackerCommentsGate = { tracker.await() }
        }
        val vm = taskVm(actions = actions)
        runCurrent()
        assertEquals(1, actions.trackerCommentKeys.size, "the tracker is being asked")
        assertEquals(501L, vm.state.value.result?.taskId, "and the result is already showing")
        tracker.complete(Unit)
        runCurrent()
    }

    /**
     * *Under epic…* reads the epics as the desktop does — the tree grouped by
     * epic, archived too, one task — so a childless epic is offered; a read
     * that names none leaves the ones the Work tree knew.
     */
    @Test
    fun under_epic_reads_every_epic_the_way_the_desktop_does() = runTest {
        val actions = FakeWorkActions().apply {
            taskAnswer = local
            treeAnswer = { f, _ ->
                if (f.groupBy == "epic") {
                    dev.claudefleet.mobile.model.WorkTreePage(
                        groups = listOf(
                            dev.claudefleet.mobile.model.TreeGroup(1, null, GroupRef("epic:41", "Empty so far"), 0),
                            dev.claudefleet.mobile.model.TreeGroup(1, null, GroupRef("epic:12", "itself"), 0),
                        ),
                    )
                } else {
                    dev.claudefleet.mobile.model.WorkTreePage()
                }
            }
        }
        val known = listOf(dev.claudefleet.mobile.model.EpicFacet(taskId = "item:40", title = "Payments"))
        val vm = taskVm(actions = actions, epics = known)
        runCurrent()
        assertEquals(listOf("item:40"), vm.state.value.epicChoices.map { it.taskId }, "before the read, what the tree knew")
        vm.openFile()
        runCurrent()
        val read = actions.treeCalls.single()
        assertEquals(dev.claudefleet.mobile.model.WorkTreeFilters(archived = true, groupBy = "epic"), read.filters)
        assertEquals(1, read.limit)
        assertEquals(listOf("item:41"), vm.state.value.epicChoices.map { it.taskId }, "a childless epic, never itself")

        val none = FakeWorkActions().apply { taskAnswer = local }
        val vm2 = taskVm(actions = none, epics = known)
        runCurrent()
        vm2.openFile()
        runCurrent()
        assertEquals(listOf("item:40"), vm2.state.value.epicChoices.map { it.taskId }, "an answer with no epic sections keeps the known ones")
    }

    /** A Result's PR on an http forge is kept, and named as a session's PR is on the same screen. */
    @Test
    fun a_result_pr_reads_like_a_session_pr() {
        val r = dev.claudefleet.mobile.model.taskResultFrom(
            json.parseToJsonElement(
                """{"task_id":1,"report":{"summary":"x"},"prs":[{"url":"http://forge.lan/acme/api/pull/12"},{"url":"ftp://x/pull/3"}]}""",
            ),
        )!!
        assertEquals(listOf("http://forge.lan/acme/api/pull/12"), r.prs.map { it.url })
        assertEquals("PR #12", dev.claudefleet.mobile.model.resultPrLabel(r.prs[0]))
        assertEquals(dev.claudefleet.mobile.model.prLabel(r.prs[0].url), dev.claudefleet.mobile.model.resultPrLabel(r.prs[0]))
    }

    /** A refused edit keeps the sheet open, with the hub's reason in it. */
    @Test
    fun a_refused_edit_stays_in_the_sheet() = runTest {
        val actions = FakeWorkActions().apply {
            taskAnswer = local
            failWrite = HubError.Tool("E_INVALID", "a due date is YYYY-MM-DD")
        }
        val vm = taskVm(actions = actions)
        runCurrent()
        vm.openEdit()
        vm.saveEdit(TaskEdit(dueAt = "soon"))
        runCurrent()
        assertTrue(vm.state.value.editOpen)
        assertTrue(vm.state.value.error != null)
    }

    /** A status chip sets fleet's own status; the one showing is not sent again. */
    @Test
    fun a_status_chip_sets_the_status() = runTest {
        val actions = FakeWorkActions().apply { taskAnswer = local }
        val vm = taskVm(actions = actions)
        runCurrent()
        vm.setStatus(dev.claudefleet.mobile.model.StatusCategory.Todo)
        vm.setStatus(dev.claudefleet.mobile.model.StatusCategory.Done)
        runCurrent()
        assertEquals(listOf("set_status 12 done"), actions.calls)
    }

    /**
     * A ticket whose tracker takes moves (`status_movable`) gets the status
     * chips, which move it at the tracker; Edit stays off, and the flag is
     * read off the wire.
     */
    @Test
    fun a_movable_ticket_is_moved_at_its_tracker() = runTest {
        val wire = json.decodeFromString(
            TaskDetail.serializer(),
            WorkTreeJson.TASK.replaceFirst("\"tracker_state\":\"ok\",", "\"tracker_state\":\"ok\",\"status_movable\":true,"),
        )
        assertTrue(wire.task.statusMovable && wire.task.movesAtTracker)
        val actions = FakeWorkActions().apply { taskAnswer = wire }
        val vm = taskVm(actions = actions)
        runCurrent()
        val s = vm.state.value
        assertTrue(s.canSetStatus)
        assertFalse(s.canEdit)
        assertEquals("Jira (acme)", s.statusAtTracker)
        vm.setStatus(dev.claudefleet.mobile.model.StatusCategory.Done)
        runCurrent()
        assertEquals(listOf("set_status 12 done"), actions.calls)

        val own = taskVm(actions = FakeWorkActions().apply { taskAnswer = local })
        runCurrent()
        assertNull(own.state.value.statusAtTracker, "fleet's own status is not a move anywhere")
    }

    // ---- Result (claude-fleet `work { result }`) ----

    private val resultJson = """
{"task_id":501,"item_id":12,"session_id":7,"role":"implement","at":1790000000,"marker":"FLEET_TASK_DONE_ab12",
 "report":{"summary":"Fixed the token refresh.","outcome":"done","done":["Retry on 401"],"tests_run":["cargo test auth"]},
 "prs":[{"url":"https://github.com/acme/api/pull/9","number":9,"state":"OPEN"},{"url":"javascript:alert(1)"}],
 "gate":{"state":"blocked","checks":[{"line":"tests pass","kind":"tests","state":"fail","detail":"2 failing"},{"line":"PR open","kind":"pr","state":"pass","detail":""}],
         "open_children":[{"id":13,"title":"Docs"}]},
 "followups":[{"text":"Add a retry test","item_id":88},{"text":""},{"text":"Document the refresh"}]}
"""

    /** The result decodes leniently: the report, the failed checks, the open subtasks, and only https PRs. */
    @Test
    fun a_result_is_read_with_its_gate_and_prs() {
        val r = dev.claudefleet.mobile.model.taskResultFrom(json.parseToJsonElement(resultJson))!!
        assertEquals(501, r.taskId)
        assertEquals("Fixed the token refresh.", r.report.summary)
        assertEquals(listOf("Retry on 401"), r.report.done)
        assertEquals(listOf("tests pass: 2 failing"), r.failedChecks)
        assertEquals(listOf("Docs"), r.openChildren)
        assertEquals(listOf("https://github.com/acme/api/pull/9"), r.prs.map { it.url })
        assertEquals("PR #9 · open", dev.claudefleet.mobile.model.resultPrLabel(r.prs[0]))
        assertEquals("Blocked: 1 check failed, 1 subtask open", dev.claudefleet.mobile.model.resultGateLine(r))
        assertEquals("Checks passed", dev.claudefleet.mobile.model.resultGateLine(r.copy(gate = "passed")))
        assertEquals("Not verified yet", dev.claudefleet.mobile.model.resultGateLine(r.copy(gate = "unverified")))
        assertEquals("Implement · 1 h ago", resultHeader(r, 1790003600))
        assertEquals(
            listOf(
                dev.claudefleet.mobile.model.ResultFollowup("Add a retry test", 88, 0),
                dev.claudefleet.mobile.model.ResultFollowup("Document the refresh", null, 2),
            ),
            r.followups,
            "a blank line is dropped and the rest keep the hub's index",
        )
        assertNull(dev.claudefleet.mobile.model.taskResultFrom(kotlinx.serialization.json.JsonNull), "no result yet is no card")
    }

    /** The task screen reads the item's result with the task; a failed read leaves the screen as it was. */
    @Test
    fun the_task_screen_shows_the_items_result() = runTest {
        val r = dev.claudefleet.mobile.model.taskResultFrom(json.parseToJsonElement(resultJson))
        val actions = FakeWorkActions().apply { taskAnswer = DETAIL; resultAnswer = r }
        val vm = taskVm(actions = actions)
        runCurrent()
        assertEquals(listOf(12L), actions.resultItems)
        assertEquals(501L, vm.state.value.result?.taskId)
        assertTrue(vm.state.value.canFollowup)
        vm.makeFollowup(0)
        runCurrent()
        assertTrue(actions.calls.isEmpty(), "a follow-up already made is not made again")
        vm.makeFollowup(2)
        runCurrent()
        assertEquals(listOf("followup 501 2"), actions.calls)

        val failing = FakeWorkActions().apply { taskAnswer = DETAIL; failResult = HubError.Tool("E_INTERNAL", "boom") }
        val quiet = taskVm(actions = failing)
        runCurrent()
        assertNull(quiet.state.value.result)
        assertNull(quiet.state.value.error, "a result that could not be read is not the screen's error")
    }

    // ---- Promote to ticket (claude-fleet `work_link promote`) ----

    private val jira = dev.claudefleet.mobile.model.PromoteTarget(
        trackerId = 3,
        tracker = "Acme Jira",
        provider = "jira",
        containers = listOf(listOf("ABC", "ABC"), listOf("OPS", "OPS")),
        containerRequired = true,
    )

    /** A tracker the hub offers: Promote opens the sheet and sends the tracker and project picked, then re-reads. */
    @Test
    fun fleets_own_task_is_promoted_to_the_tracker_and_project_picked() = runTest {
        val actions = FakeWorkActions().apply { taskAnswer = local.copy(promoteTargets = listOf(jira)) }
        val vm = taskVm(actions = actions)
        runCurrent()
        assertTrue(vm.state.value.canPromote)
        assertNull(vm.state.value.promoteHint)
        vm.openPromote()
        runCurrent()
        assertTrue(vm.state.value.promoteOpen)
        assertFalse(canPromoteTo(jira, ""), "Jira needs a project")
        assertEquals("", initialContainer(jira))
        assertEquals("ABC", initialContainer(jira.copy(containers = listOf(listOf("ABC", "ABC")))))
        vm.promote(jira, "OPS")
        runCurrent()
        assertEquals(listOf("promote 12 tracker=3 container=OPS"), actions.calls)
        assertFalse(vm.state.value.promoteOpen)
        assertEquals(2, actions.taskCalls, "the answer is followed by a re-read")
    }

    /** A subtask of a ticket goes under it: neither tracker nor container is sent. */
    @Test
    fun a_subtask_of_a_ticket_is_promoted_under_it() = runTest {
        val under = jira.copy(parentKey = "ABC-1", containers = emptyList(), containerRequired = false)
        val actions = FakeWorkActions().apply { taskAnswer = local.copy(promoteTargets = listOf(under)) }
        val vm = taskVm(actions = actions)
        runCurrent()
        assertTrue(canPromoteTo(under, ""))
        vm.promote(under, "ignored")
        runCurrent()
        assertEquals(listOf("promote 12 tracker=null container=null"), actions.calls)
    }

    /** Nowhere to go: the button stays off with the hub's hint; one on its way says so and offers nothing. */
    @Test
    fun with_no_tracker_the_hint_shows_and_a_pending_one_is_said() = runTest {
        val hint = "To promote it, a tracker admin turns on Create tickets for Acme Jira in Settings → Trackers."
        val vm = taskVm(actions = FakeWorkActions().apply { taskAnswer = local.copy(promoteHint = hint) })
        runCurrent()
        assertFalse(vm.state.value.canPromote)
        assertEquals(hint, vm.state.value.promoteHint)
        assertNull(vm.promote(jira, "ABC"))

        val pending = taskVm(
            actions = FakeWorkActions().apply {
                taskAnswer = local.copy(
                    promoteTargets = listOf(jira),
                    promotion = dev.claudefleet.mobile.model.PromotionView(state = "pending", tracker = "Acme Jira"),
                )
            },
        )
        runCurrent()
        assertFalse(pending.state.value.canPromote)
        assertEquals("Creating the ticket in Acme Jira…", pending.state.value.promotionLine)

        // A read-only token is told nothing about it.
        val ro = taskVm(actions = FakeWorkActions().apply { taskAnswer = local.copy(promoteHint = hint) }, canWrite = false)
        runCurrent()
        assertNull(ro.state.value.promoteHint)
    }

    /** The hub's `work { task }` promote fields decode with their snake_case keys. */
    @Test
    fun the_promote_fields_decode_from_the_hub() {
        val d = json.decodeFromString(
            TaskDetail.serializer(),
            """{"task":{"task_id":"item:12"},"promote_targets":[{"tracker_id":3,"tracker":"Acme Jira","provider":"jira",""" +
                """"containers":[["ABC","ABC"]],"container_required":true}],"promotion":{"state":"failed","tracker":"Acme Jira",""" +
                """"error":"403"},"promote_hint":null}""",
        )
        assertEquals(listOf("ABC" to "ABC"), d.promoteTargets.single().choices)
        assertTrue(d.promoteTargets.single().containerRequired)
        assertEquals("Not created in Acme Jira: 403", d.promotion?.let(::promotionLine))
        // r2 w07-3: a pending promotion whose try failed says why it is still trying.
        assertEquals(
            "Still trying to create the ticket in Acme Jira: rate limited",
            promotionLine(PromotionView(state = "pending", tracker = "Acme Jira", error = "rate limited")),
        )
        // Review w29-6: the hub's in-flight marker is not a reason.
        assertEquals("Creating the ticket in Acme Jira…", promotionLine(PromotionView(state = "pending", tracker = "Acme Jira", error = "sending")))
    }

    // ---- comments (claude-fleet `work_link comment`, the task page's Comments tab) ----

    /** A comment goes with the box's text (trimmed), the box empties, and the task is read again. */
    @Test
    fun a_comment_is_sent_and_the_box_empties() = runTest {
        val actions = FakeWorkActions().apply { taskAnswer = local.copy(commentsTracker = "Acme Jira", canPostToTracker = true) }
        val vm = taskVm(actions = actions)
        runCurrent()
        assertTrue(vm.state.value.canComment)
        assertTrue(vm.state.value.canPostToTracker)
        assertNull(vm.comment(), "an empty box sends nothing")
        vm.setCommentDraft("  looks done  ")
        vm.comment(postToTracker = true)
        runCurrent()
        assertEquals(listOf("comment 12 \"looks done\" tracker=true"), actions.calls)
        assertEquals("", vm.state.value.commentDraft)
        assertEquals(2, actions.taskCalls, "the answer is followed by a re-read")
    }

    /** A refusal keeps the text; with no tracker to post to the flag is never sent; a read-only token cannot comment. */
    @Test
    fun a_refused_comment_keeps_its_text_and_the_tracker_flag_needs_the_hubs_offer() = runTest {
        val actions = FakeWorkActions().apply {
            taskAnswer = local
            failWrite = HubError.Tool("E_INVALID", "too long")
        }
        val vm = taskVm(actions = actions)
        runCurrent()
        assertFalse(vm.state.value.canPostToTracker)
        vm.setCommentDraft("note")
        vm.comment(postToTracker = true)
        runCurrent()
        assertEquals(listOf("comment 12 \"note\" tracker=false"), actions.calls)
        assertEquals("note", vm.state.value.commentDraft)

        val ro = taskVm(actions = FakeWorkActions().apply { taskAnswer = local }, canWrite = false)
        runCurrent()
        assertFalse(ro.state.value.canComment)
    }

    /** Reviews w29-8, w39-4: a comment whose answer was lost may be posted; it says so and reads the task again. */
    @Test
    fun a_comment_whose_answer_was_lost_says_it_may_be_posted_and_reads_the_task_again() = runTest {
        val actions = FakeWorkActions().apply {
            taskAnswer = local
            failWrite = HubError.Transport(IllegalStateException("connection reset"))
        }
        val vm = taskVm(actions = actions)
        runCurrent()
        val before = actions.taskCalls
        vm.setCommentDraft("Blocked on the DB migration")
        vm.comment()
        runCurrent()
        assertEquals("May have gone through", vm.state.value.error?.title)
        assertTrue(vm.state.value.error?.body.orEmpty().contains("Check the comments"))
        assertEquals(before + 1, actions.taskCalls, "the re-read shows whether it landed")
    }

    /**
     * Review w16-5: the comment box outlives a visit. Typed words come back
     * on return; a comment refused after the person left comes back with
     * the refusal; one still on the wire is not posted a second time.
     */
    @Test
    fun a_comment_typed_or_sent_before_leaving_is_not_lost() = runTest {
        val drafts = TaskCommentDrafts()
        val gate = CompletableDeferred<Unit>()
        val actions = FakeWorkActions().apply { taskAnswer = local; writeGate = { gate.await() } }
        val screen = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))
        val first = taskVm(actions = actions, scope = screen, callScope = backgroundScope, commentDrafts = drafts)
        runCurrent()
        first.setCommentDraft("ship it")
        first.comment()
        runCurrent()
        screen.cancel()

        val second = taskVm(actions = actions, commentDrafts = drafts)
        runCurrent()
        assertEquals("ship it", second.state.value.commentDraft, "the box is as it was left")
        assertNull(second.comment(), "the first send is still on the wire")
        assertTrue(second.state.value.busy, "and the page on screen shows it")

        actions.failWrite = HubError.Tool("E_FORBIDDEN", "tracker post refused")
        gate.complete(Unit)
        runCurrent()
        // Review w05-6: the page the person is on hears the refusal now.
        assertNotNull(second.state.value.error, "the refusal is said on the visit the person is on")
        assertFalse(second.state.value.busy)
        assertEquals("ship it", second.state.value.commentDraft)
        val third = taskVm(actions = actions, commentDrafts = drafts)
        runCurrent()
        assertEquals("ship it", third.state.value.commentDraft)
        assertNull(third.state.value.error, "said once")
        assertEquals(1, actions.calls.count { it.startsWith("comment ") })
    }

    /** With nobody on the task when the refusal lands, it waits for the next visit. */
    @Test
    fun a_comment_refused_with_nobody_there_is_said_on_return() = runTest {
        val drafts = TaskCommentDrafts()
        val gate = CompletableDeferred<Unit>()
        val actions = FakeWorkActions().apply { taskAnswer = local; writeGate = { gate.await() } }
        val screen = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))
        val first = taskVm(actions = actions, scope = screen, callScope = backgroundScope, commentDrafts = drafts)
        runCurrent()
        first.setCommentDraft("ship it")
        first.comment()
        runCurrent()
        screen.cancel()
        actions.failWrite = HubError.Tool("E_FORBIDDEN", "tracker post refused")
        gate.complete(Unit)
        runCurrent()

        val back = taskVm(actions = actions, commentDrafts = drafts)
        runCurrent()
        assertNotNull(back.state.value.error)
        assertEquals("ship it", back.state.value.commentDraft)
    }

    /** Review w05-6: a send from the visit left that succeeds empties the box on screen, so it is not posted twice. */
    @Test
    fun a_comment_that_lands_after_the_person_came_back_leaves_the_box() = runTest {
        val drafts = TaskCommentDrafts()
        val gate = CompletableDeferred<Unit>()
        val actions = FakeWorkActions().apply { taskAnswer = local; writeGate = { gate.await() } }
        val screen = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))
        val first = taskVm(actions = actions, scope = screen, callScope = backgroundScope, commentDrafts = drafts)
        runCurrent()
        first.setCommentDraft("ship it")
        first.comment()
        runCurrent()
        screen.cancel()

        val second = taskVm(actions = actions, commentDrafts = drafts)
        runCurrent()
        assertEquals("ship it", second.state.value.commentDraft)
        gate.complete(Unit)
        runCurrent()

        assertEquals("", second.state.value.commentDraft, "what was sent is out of the box")
        assertFalse(second.state.value.busy)
        assertNull(second.comment(), "nothing left to post a second time")
        assertEquals(1, actions.calls.count { it.startsWith("comment ") })
    }

    /** Only the reader's own comment is deleted. */
    @Test
    fun only_the_readers_own_comment_is_deleted() = runTest {
        val mine = dev.claudefleet.mobile.model.TaskComment(id = 5, itemId = 12, body = "mine", mine = true)
        val theirs = dev.claudefleet.mobile.model.TaskComment(id = 6, itemId = 12, author = "client:ana", body = "theirs")
        val actions = FakeWorkActions().apply { taskAnswer = local.copy(comments = listOf(mine, theirs)) }
        val vm = taskVm(actions = actions)
        runCurrent()
        assertNull(vm.deleteComment(6))
        vm.deleteComment(5)
        runCurrent()
        assertEquals(listOf("comment_delete 5"), actions.calls)
    }

    /** The ticket's own comments are read from its tracker once, beside fleet's; Refresh reads them again; a failure is one line. */
    @Test
    fun the_trackers_comments_are_read_once_and_again_on_refresh() = runTest {
        val row = dev.claudefleet.mobile.model.TrackerCommentRow(id = "9", author = "Ana", body = "on it", createdAt = 150)
        val actions = FakeWorkActions().apply {
            taskAnswer = DETAIL.copy(commentsTracker = "Acme Jira")
            trackerCommentsAnswer = dev.claudefleet.mobile.model.TrackerComments(key = "ABC-12", tracker = "Acme Jira", comments = listOf(row))
        }
        val vm = taskVm(actions = actions)
        runCurrent()
        assertEquals(listOf(row), vm.state.value.trackerComments)
        vm.setCommentDraft("x")
        vm.comment()
        runCurrent()
        assertEquals(listOf("ABC-12"), actions.trackerCommentKeys, "a re-read of the task does not ask the tracker again")
        vm.refresh()
        runCurrent()
        assertEquals(listOf("ABC-12", "ABC-12"), actions.trackerCommentKeys)

        val failing = FakeWorkActions().apply {
            taskAnswer = DETAIL.copy(commentsTracker = "Acme Jira")
            failTrackerComments = HubError.Tool("E_UNAVAILABLE", "jira down")
        }
        val vm2 = taskVm(actions = failing)
        runCurrent()
        assertTrue(vm2.state.value.trackerCommentsFailed)
        assertFalse(vm2.state.value.gone)

        // No tracker that reads comments: nothing is asked.
        val none = FakeWorkActions().apply { taskAnswer = DETAIL }
        taskVm(actions = none)
        runCurrent()
        assertTrue(none.trackerCommentKeys.isEmpty())
    }

    /** One timeline, oldest first; at the same second fleet's comment first. */
    @Test
    fun fleets_and_the_trackers_comments_share_one_timeline() {
        val f = dev.claudefleet.mobile.model.TaskComment(id = 1, body = "f", createdAt = 200)
        val t1 = dev.claudefleet.mobile.model.TrackerCommentRow(id = "a", author = "Ana", body = "t", createdAt = 100)
        val t2 = dev.claudefleet.mobile.model.TrackerCommentRow(id = "b", author = "", body = "t", createdAt = 200)
        val line = commentTimeline(listOf(f), listOf(t2, t1))
        assertEquals(listOf<CommentEntry>(CommentEntry.Tracker(t1), CommentEntry.Fleet(f), CommentEntry.Tracker(t2)), line)
        assertEquals("Ana · on Acme Jira · 5 min ago", trackerCommentHeader(t1, "Acme Jira", 400))
        assertEquals("Someone · on Acme Jira · 3 min ago", trackerCommentHeader(t2, "Acme Jira", 400))
    }

    /** A task's priority, estimate and labels decode and read as the desktop words them (claude-fleet migration 171). */
    @Test
    fun priority_estimate_and_labels_read_as_the_desktop_words_them() {
        val d = json.decodeFromString(
            TaskDetail.serializer(),
            """{"task":{"task_id":"item:12","priority":"high","labels":["api","bug"],"estimate":2.5,"estimate_unit":"points"}}""",
        )
        assertEquals("High", dev.claudefleet.mobile.model.priorityLabel(d.task.priority))
        assertEquals(listOf("api", "bug"), d.task.labels)
        assertEquals("2.5 pts", dev.claudefleet.mobile.model.estimateLabel(d.task.estimate, d.task.estimateUnit))
        assertEquals("1 pt", dev.claudefleet.mobile.model.estimateLabel(1.0, "points"))
        assertEquals("4 h", dev.claudefleet.mobile.model.estimateLabel(4.0, "hours"))
        assertNull(dev.claudefleet.mobile.model.estimateLabel(0.0, "points"))
        assertNull(dev.claudefleet.mobile.model.priorityLabel("p0"), "a value this build does not know says nothing")
    }

    // ---- Under epic… (claude-fleet `work_link set_parent`) ----

    /** Fleet's own epics are offered (never itself or where it is), one tap files it, and a filed task can go back to the top. */
    @Test
    fun a_task_is_filed_under_an_epic_and_back_to_the_top() = runTest {
        val epics = listOf(
            dev.claudefleet.mobile.model.EpicFacet(taskId = "item:40", key = "TASK-40", title = "Payments", count = 3),
            dev.claudefleet.mobile.model.EpicFacet(taskId = "tracker:1:PAY-1", key = "PAY-1", title = "A ticket epic"),
            dev.claudefleet.mobile.model.EpicFacet(taskId = "item:12", title = "itself"),
        )
        val actions = FakeWorkActions().apply { taskAnswer = local }
        val vm = taskVm(actions = actions, epics = epics)
        runCurrent()
        assertTrue(vm.state.value.canFile)
        assertEquals(listOf("item:40"), vm.state.value.epicChoices.map { it.taskId })
        assertEquals("TASK-40 Payments (3)", epicChoiceLabel(vm.state.value.epicChoices.single()))
        vm.openFile()
        vm.fileUnder("item:40")
        runCurrent()
        assertEquals(listOf("set_parent 12 item:40"), actions.calls)
        assertFalse(vm.state.value.fileOpen)

        val filed = FakeWorkActions().apply { taskAnswer = local.copy(task = local.task.copy(parentTaskId = "item:40")) }
        val vm2 = taskVm(actions = filed, epics = epics)
        runCurrent()
        assertTrue(vm2.state.value.epicChoices.isEmpty(), "where it already is is not offered")
        assertNull(vm2.fileUnder("item:40"), "filing it where it is sends nothing")
        vm2.fileUnder("")
        runCurrent()
        assertEquals(listOf("set_parent 12 "), filed.calls)

        val epic = taskVm(actions = FakeWorkActions().apply { taskAnswer = local.copy(task = local.task.copy(epic = true)) }, epics = epics)
        runCurrent()
        assertFalse(epic.state.value.canFile, "an epic is not filed under another")
    }

    /** The hub's comment fields decode, and read as the desktop words them. */
    @Test
    fun comments_decode_and_read_as_the_desktop_words_them() {
        val d = json.decodeFromString(
            TaskDetail.serializer(),
            """{"task":{"task_id":"item:12"},"comments":[{"id":1,"item_id":12,"author":"client:phone","body":"first","created_at":100,""" +
                """"mine":true,"tracker_post":{"state":"failed","error":"403"}},{"id":2,"item_id":12,"author":"host:htz","body":"b",""" +
                """"created_at":200}],"comments_tracker":"Acme Jira","can_post_to_tracker":true}""",
        )
        assertEquals(2, d.comments.size)
        assertTrue(d.canPostToTracker)
        assertEquals("You · 5 min ago", commentHeader(d.comments[0], 400))
        assertEquals("An agent on htz", dev.claudefleet.mobile.model.commentAuthor(d.comments[1]))
        assertEquals("phone", dev.claudefleet.mobile.model.commentAuthor(d.comments[0].copy(mine = false)))
        assertEquals("Someone", dev.claudefleet.mobile.model.commentAuthor(dev.claudefleet.mobile.model.TaskComment()))
        assertEquals("Not sent: 403", dev.claudefleet.mobile.model.commentPostLine(d.comments[0].trackerPost, "Acme Jira"))
        assertEquals(
            "Sent to Acme Jira",
            dev.claudefleet.mobile.model.commentPostLine(dev.claudefleet.mobile.model.CommentPost(state = "done"), "Acme Jira"),
        )
        // Review w29-6: the hub's in-flight marker is "Sending…", not a retry reason.
        val inFlight = dev.claudefleet.mobile.model.CommentPost(state = "pending", error = "sending")
        assertEquals("Sending…", dev.claudefleet.mobile.model.commentPostLine(inFlight, "Acme Jira"))
        assertTrue(dev.claudefleet.mobile.model.commentPostSending(inFlight))
        assertEquals(
            "Sending… (retrying: 502)",
            dev.claudefleet.mobile.model.commentPostLine(dev.claudefleet.mobile.model.CommentPost(state = "pending", error = "502"), "Acme Jira"),
        )
        assertFalse(dev.claudefleet.mobile.model.commentPostSending(dev.claudefleet.mobile.model.CommentPost(state = "pending", error = "502")))
    }

    // ---- the AI check on done (claude-fleet work-graph.md, *AI check on done*) ----

    private val setup = dev.claudefleet.mobile.model.CheckSetup(projectId = 7, project = "acme/api", mode = "ask", command = "cargo test")

    /** A failed check offers Rerun and Accept anyway; each is one write, then the task re-read. */
    @Test
    fun a_failed_check_reruns_or_is_accepted_with_a_note() = runTest {
        val failed = dev.claudefleet.mobile.model.TicketCheck(
            state = "failed",
            setup = setup,
            blockers = listOf("login() returns 500"),
            canRun = true,
        )
        val actions = FakeWorkActions().apply { taskAnswer = local.copy(check = failed) }
        val vm = taskVm(actions = actions)
        runCurrent()
        val s = vm.state.value
        assertTrue(s.canRunCheck && s.canAcceptCheck && s.canSetupCheck)
        assertEquals("Rerun", s.detail?.check?.runLabel)
        assertEquals(dev.claudefleet.mobile.ui.kit.StatusWord.FAILED to "Failed · not ready", ticketCheckHeadline(failed))

        vm.runCheck()
        runCurrent()
        vm.acceptCheck("flaky on CI only")
        runCurrent()
        vm.setCheck("auto", "cargo test")
        runCurrent()
        assertEquals(
            listOf("check 12", "accept_check 12 note=\"flaky on CI only\"", "check_setup 7 auto \"cargo test\""),
            actions.calls,
        )
    }

    /** No check from the hub (or an older hub): no card and nothing to tap; a passed one offers no Accept anyway. */
    @Test
    fun no_check_draws_no_card() = runTest {
        val none = taskVm(actions = FakeWorkActions().apply { taskAnswer = local })
        runCurrent()
        assertNull(none.state.value.detail?.check)
        assertFalse(none.state.value.canRunCheck || none.state.value.canAcceptCheck)
        assertNull(none.runCheck())

        val passed = dev.claudefleet.mobile.model.TicketCheck(state = "passed", canRun = false, whyNot = "the newest work is already checked")
        val vm = taskVm(actions = FakeWorkActions().apply { taskAnswer = local.copy(check = passed) })
        runCurrent()
        assertFalse(vm.state.value.canAcceptCheck || vm.state.value.canRunCheck)
        assertEquals("Done · tests passed", ticketCheckHeadline(passed).second)
    }

    /** The hub's `check` on `work { task }` decodes with its snake_case keys. */
    @Test
    fun the_check_decodes_from_the_hub() {
        val c = json.decodeFromString(
            dev.claudefleet.mobile.model.TicketCheck.serializer(),
            """{"state":"ready","setup":{"project_id":7,"project":"acme/api","mode":"auto"},"tests_run":["cargo test"],"can_run":true,"why_not":null}""",
        )
        assertEquals("Test now", c.runLabel)
        assertEquals(7L, c.setup?.projectId)
        assertEquals(listOf("cargo test"), c.testsRun)
        assertEquals("When done", checkModeLabel("auto"))
    }

    // ---- epics: epic → task → subtask (claude-fleet: local work three levels deep) ----

    private fun own(level: Int, parent: String? = null, epic: Boolean = false, total: Int = 0, done: Int = 0) = local.copy(
        task = local.task.copy(level = level, parentTaskId = parent, epic = epic, childrenTotal = total, childrenDone = done),
    )

    /** An epic says so, with its roll-up; a task under it names its parent, and a tap opens it. */
    @Test
    fun a_task_names_its_parent_and_an_epic_rolls_up_its_subtasks() = runTest {
        val epic = taskVm(actions = FakeWorkActions().apply { taskAnswer = own(level = 1, epic = true, total = 5, done = 2) })
        runCurrent()
        assertEquals("2 of 5 subtasks done", epic.state.value.subtaskRollup)
        assertNull(epic.state.value.parentTaskId)

        val parent = own(level = 1, epic = true).let { it.copy(task = it.task.copy(title = "Checkout revamp", key = null)) }
        val actions = FakeWorkActions().apply {
            taskAnswer = own(level = 2, parent = "item:7")
            taskAnswers = mapOf("item:7" to parent)
        }
        val nav = TaskNav()
        val child = taskVm(actions = actions, nav = nav)
        runCurrent()
        assertEquals(listOf("item:12", "item:7"), actions.taskIds, "the parent is read once, for its name")
        assertEquals("item:7", child.state.value.parentTaskId)
        assertEquals("Checkout revamp", child.state.value.parentLabel)
        child.openParent()
        assertEquals(listOf("item:7"), nav.tasks)
    }

    /** Three levels: an epic and a task take a subtask, a subtask does not; an older hub nests one level. */
    @Test
    fun add_subtask_is_offered_above_the_deepest_level_only() = runTest {
        fun offered(detail: TaskDetail, canWrite: Boolean = true): Boolean {
            val vm = taskVm(actions = FakeWorkActions().apply { taskAnswer = detail }, canWrite = canWrite)
            runCurrent()
            return vm.state.value.canAddSubtask
        }
        assertTrue(offered(own(level = 1)))
        assertTrue(offered(own(level = 2, parent = "item:7")))
        assertFalse(offered(own(level = 3, parent = "item:8")))
        // A hub that reports no level: a top-level item takes one, a child does not.
        assertTrue(offered(own(level = 0)))
        assertFalse(offered(own(level = 0, parent = "item:7")))
        // Never a ticket, never a readonly token.
        assertFalse(offered(DETAIL))
        assertFalse(offered(own(level = 1), canWrite = false))
    }

    /** Create files the subtask under this task, closes the sheet and re-reads, so the roll-up counts it. */
    @Test
    fun a_subtask_is_created_under_this_task() = runTest {
        val actions = FakeWorkActions().apply { taskAnswer = own(level = 1, epic = true) }
        val vm = taskVm(actions = actions)
        runCurrent()
        vm.openSubtask()
        runCurrent()
        assertTrue(vm.state.value.subtaskOpen)
        vm.addSubtask(" Pay by card ", "", "2026-10-30")
        runCurrent()
        assertEquals(listOf("create \"Pay by card\" parent=item:12 notes=null due=2026-10-30"), actions.calls)
        assertFalse(vm.state.value.subtaskOpen)
        assertEquals(2, actions.taskCalls, "the answer is followed by a re-read")
    }

    /** A refusal (past the deepest level, say) stays in the sheet with the hub's reason. */
    @Test
    fun a_refused_subtask_stays_in_the_sheet() = runTest {
        val actions = FakeWorkActions().apply {
            taskAnswer = own(level = 2, parent = "item:7")
            taskAnswers = mapOf("item:7" to own(level = 1))
            failWrite = HubError.Tool("E_INVALID", "local work nests three levels deep at most")
        }
        val vm = taskVm(actions = actions)
        runCurrent()
        vm.openSubtask()
        vm.addSubtask("Too deep", "", "")
        runCurrent()
        assertTrue(vm.state.value.subtaskOpen)
        assertTrue(vm.state.value.error != null)
    }
}
