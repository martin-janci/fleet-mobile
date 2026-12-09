package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.ConnectionStatus
import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.data.MissionActions
import dev.claudefleet.mobile.model.HostRow
import dev.claudefleet.mobile.model.Mission
import dev.claudefleet.mobile.model.MissionCard
import dev.claudefleet.mobile.model.MissionDetail
import dev.claudefleet.mobile.model.MissionAutonomy
import dev.claudefleet.mobile.model.MissionGrant
import dev.claudefleet.mobile.model.RunEstimate
import dev.claudefleet.mobile.model.spendAsk
import dev.claudefleet.mobile.model.GRANT_UNTIL_DONE_AT
import dev.claudefleet.mobile.model.grantHoursLeft
import dev.claudefleet.mobile.model.MissionPlan
import dev.claudefleet.mobile.model.MissionStep
import dev.claudefleet.mobile.model.ProjectRow
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.StartOutcome
import dev.claudefleet.mobile.model.StepResult
import dev.claudefleet.mobile.model.dollars
import dev.claudefleet.mobile.model.isQuestion
import dev.claudefleet.mobile.model.key
import dev.claudefleet.mobile.model.line
import dev.claudefleet.mobile.model.options
import dev.claudefleet.mobile.model.pauseMove
import dev.claudefleet.mobile.model.pauseMoveLabel
import dev.claudefleet.mobile.model.summary
import dev.claudefleet.mobile.net.HubCapabilities
import dev.claudefleet.mobile.net.json
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import dev.claudefleet.mobile.net.HubError
import dev.claudefleet.mobile.ui.kit.ListBody
import dev.claudefleet.mobile.ui.kit.listBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class MissionsFleet(caps: HubCapabilities) : FleetState {
    override val sessions = MutableStateFlow(emptyList<SessionRow>())
    override val hosts = MutableStateFlow(listOf(HostRow(alias = "pine", reachable = true)))
    override val projects = MutableStateFlow(emptyList<ProjectRow>())
    override val status = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Connected("0.9.3"))
    override val hubVersion = MutableStateFlow<String?>("0.9.3")
    override val clockSkewSeconds = MutableStateFlow(0L)
    override val sessionChanges = MutableSharedFlow<Long>(extraBufferCapacity = 16)
    override val capabilities = MutableStateFlow(caps)
    override val workChanges = MutableSharedFlow<Long>(extraBufferCapacity = 16)
    override suspend fun refresh() = Unit
}

private class FakeMissionActions : MissionActions {
    val calls = mutableListOf<String>()
    var list = listOf(Mission(id = 1, name = "Ship", state = "active", total = 3, done = 1, version = 4))
    var detail = MissionDetail(
        mission = list.first(),
        mayChange = true,
        plan = MissionPlan(steps = listOf(MissionStep(kind = "run", itemId = 12, reason = "ready"))),
    )
    var paused = listOf(1L)

    override suspend fun missions(): List<Mission> = list.also { calls += "missions" }

    override suspend fun mission(missionId: Long): MissionDetail = detail.also { calls += "mission $missionId" }

    override suspend fun start(missionId: Long, step: String?): StartOutcome {
        calls += "start $missionId ${step ?: "all"}"
        val s = detail.plan!!.steps.first()
        return StartOutcome(missionId, listOf(StepResult(step = s, ok = true, detail = "task 7")))
    }

    /** What `decideCard` throws, when set. */
    var decideFails: Throwable? = null

    override suspend fun decideCard(cardId: Long, ok: Boolean, note: String?): MissionCard {
        calls += "decide $cardId $ok ${note ?: "-"}"
        decideFails?.let { throw it }
        return MissionCard(id = cardId, state = if (ok) "applied" else "dismissed")
    }

    /** How many `setState` calls answer E_CONFLICT before one goes through. */
    var stateConflicts = 0

    /** What every `setState` throws, when set. */
    var stateFails: Throwable? = null

    override suspend fun setState(missionId: Long, state: String, expectedVersion: Long): Mission {
        calls += "state $missionId $state $expectedVersion"
        stateFails?.let { throw it }
        if (stateConflicts > 0) {
            stateConflicts -= 1
            throw dev.claudefleet.mobile.net.HubError.Tool("E_CONFLICT", "the mission moved on")
        }
        return list.first().copy(state = state)
    }

    override suspend fun pauseAll(): List<Long> = paused.also { calls += "pause_all" }

    override suspend fun regrant(missionId: Long, grant: MissionGrant, budgetCents: Long, hours: Int?): MissionGrant {
        calls += "grant $missionId level=${grant.level} cents=$budgetCents hours=$hours hosts=${grant.hosts} parallel=${grant.maxParallel} profile=${grant.profile}"
        return grant.copy(budgetMicros = budgetCents * 10_000)
    }

    override suspend fun signGrant(missionId: Long, level: Int, hours: Int, budgetCents: Long?): MissionGrant {
        calls += "sign $missionId level=$level hours=$hours cents=${budgetCents ?: "none"}"
        return MissionGrant(level = level)
    }

    override suspend fun retryItem(itemId: Long): StepResult {
        calls += "retry $itemId"
        return StepResult(step = MissionStep(kind = "run", itemId = itemId, reason = "retry"), ok = true, detail = "task 9")
    }
}

/** The Missions sheet: the wire shapes, the desktop's words, and what a press sends. */
class MissionsTest {

    /** Review r13 (P13-9): a failed list read is not "No missions yet", and Retry reads again. */
    @Test
    fun a_failed_list_read_is_not_an_empty_list_and_retry_reads_again() = runTest {
        val actions = object : MissionActions by FakeMissionActions() {
            var fail = true
            override suspend fun missions(): List<Mission> =
                if (fail) throw HubError.Transport(IllegalStateException("x")) else emptyList()
        }
        val vm = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        vm.refresh().join()
        runCurrent()
        val failed = vm.state.value
        assertTrue(failed.listFailed)
        assertFalse(failed.loaded)
        assertEquals(ListBody.Failed, listBody(failed.loaded, failed.listFailed, empty = failed.missions.isEmpty()))

        actions.fail = false
        vm.refresh().join()
        runCurrent()
        val answered = vm.state.value
        assertFalse(answered.listFailed)
        assertEquals(ListBody.Empty, listBody(answered.loaded, answered.listFailed, empty = answered.missions.isEmpty()))
    }

    private val loop = HubCapabilities(
        tools = setOf(HubCapabilities.WORK, HubCapabilities.WORK_LINK),
        actions = mapOf(
            HubCapabilities.WORK to setOf("missions", "mission"),
            HubCapabilities.WORK_LINK to setOf("mission_start", "card_decide", "mission_state", "missions_pause_all"),
        ),
    )

    @Test
    fun a_mission_reads_in_the_hubs_wire_shape() {
        // `work { action: mission }` as fleet-core serialises `MissionDetail`,
        // with fields the phone does not draw left in to pass by.
        val wire = """
            {"mission":{"id":3,"name":"Payments","goal":"Ship v2","mode":"finite","state":"active",
              "level":2,"plan_version":1,"created_at":1,"updated_at":2,"version":5,"total":4,"done":1,
              "policy":{},"repos":[]},
             "items":[{"id":3,"source":"local","title":"Payments","status_category":"todo","created_at":0,"updated_at":0},
                      {"id":9,"key":"PAY-9","source":"jira","title":"Schema","status_category":"doing","created_at":0,"updated_at":0}],
             "events":[],"phase":"running",
             "graph":{"nodes":[{"item_id":9,"state":"running","wave":1,"depends_on":[]}],"waves":1},
             "may_change":true,
             "plan":{"steps":[{"kind":"review","item_id":9,"role":"review","reason":"implemented","auto":true}],
                     "cards":[{"id":11,"mission_id":3,"decision_id":"p:1","source":"planner","kind":"ask",
                               "payload":{"question":"Which db?","options":["pg","sqlite"]},"state":"open","created_at":5}],
                     "autonomy":{"asked":2,"ceiling":1,"effective":1,"why":"the fleet's ceiling is 1","enabled":true},
                     "cost_micros":1234567,"counts":{"total":1,"open":1}}}
        """.trimIndent()
        val d = json.decodeFromString(MissionDetail.serializer(), wire)
        assertEquals("Payments", d.mission.name)
        assertEquals("1/4 done · active", d.mission.summary())
        assertEquals("PAY-9", d.items[1].key)
        assertEquals("running", d.graph.nodes.single().state)
        val plan = d.plan!!
        assertEquals("review:9", plan.steps.single().key())
        assertEquals("Review: implemented", plan.steps.single().line())
        val card = plan.cards.single()
        assertTrue(card.isQuestion)
        assertEquals("Which db?", card.line())
        assertEquals(listOf("pg", "sqlite"), card.options)
        assertEquals(1, plan.autonomy.effective)
        assertEquals("$1.23", dollars(plan.costMicros))
    }

    /** A mission's live child sessions: the top-level list, for any state of the mission. */
    @Test
    fun a_missions_sessions_read_from_the_wire() {
        val wire = """
            {"mission":{"id":3,"state":"active"},
             "items":[{"id":9,"title":"Schema"}],
             "sessions":[{"session_id":41,"item_id":9,"host_alias":"pine","tmux_name":"pay-schema","kind":"claude","worktree_kb":2048},
                         {"session_id":42,"item_id":9,"host_alias":"oak","tmux_name":"pay-review","kind":"claude"}]}
        """.trimIndent()
        val d = json.decodeFromString(MissionDetail.serializer(), wire)
        assertEquals(listOf(41L, 42L), d.childSessions.map { it.sessionId })
        val first = d.childSessions.first()
        assertEquals(9, first.itemId)
        assertEquals("pine", first.hostAlias)
        assertEquals("pay-schema", first.tmuxName)
        assertEquals("claude", first.kind)
        assertEquals(2048, first.worktreeKb)
        assertNull(d.childSessions[1].worktreeKb)
    }

    /** An older hub sends no `sessions`: a finished mission's `finish.sessions` stand in; none at all is empty. */
    @Test
    fun an_older_hub_falls_back_to_the_finished_missions_sessions() {
        val finished = """
            {"mission":{"id":3,"state":"completed"},
             "finish":{"sessions":[{"session_id":7,"item_id":2,"host_alias":"pine","tmux_name":"w-2","kind":"claude"}],"prs":[]}}
        """.trimIndent()
        val d = json.decodeFromString(MissionDetail.serializer(), finished)
        assertTrue(d.sessions.isEmpty())
        assertEquals(listOf(7L), d.childSessions.map { it.sessionId })

        val both = """
            {"mission":{"id":3,"state":"completed"},
             "sessions":[{"session_id":8,"item_id":2,"host_alias":"pine","tmux_name":"w-2b","kind":"claude"}],
             "finish":{"sessions":[{"session_id":7,"item_id":2,"host_alias":"pine","tmux_name":"w-2","kind":"claude"}]}}
        """.trimIndent()
        assertEquals(listOf(8L), json.decodeFromString(MissionDetail.serializer(), both).childSessions.map { it.sessionId }, "the top-level list wins")

        val old = json.decodeFromString(MissionDetail.serializer(), """{"mission":{"id":3,"state":"active"}}""")
        assertTrue(old.childSessions.isEmpty())
        assertNull(old.finish)
    }

    @Test
    fun cards_read_as_the_desktops_card_line() {
        fun card(kind: String, item: Long? = null, vararg p: Pair<String, String>) = MissionCard(
            id = 1,
            kind = kind,
            workItemId = item,
            payload = buildJsonObject { p.forEach { (k, v) -> put(k, v) } },
        )
        val create = MissionCard(
            id = 1,
            kind = "create",
            payload = buildJsonObject {
                put("tree", buildJsonArray { add(buildJsonObject { put("title", "schema") }); add(buildJsonObject { put("title", "api") }) })
            },
        )
        assertEquals("Create 2 tasks: schema, api", create.line())
        assertEquals("Make task 4 wait for 7", MissionCard(id = 1, kind = "add_dep", workItemId = 4, payload = buildJsonObject { put("depends_on", 7) }).line())
        assertEquals("Run task 4 (test)", card("run", 4, "role" to "test").line())
        assertEquals("Retry task 4: flaky", card("retry", 4, "note" to "flaky").line())
        assertEquals("Complete the mission", card("complete").line())
        assertEquals("hold task 4", card("hold", 4).line())
        assertEquals("A question", card("ask").line())
    }

    @Test
    fun dollars_round_to_cents() {
        assertEquals("$0.00", dollars(0))
        assertEquals("$0.01", dollars(5_000))
        assertEquals("$12.50", dollars(12_500_000))
    }

    @Test
    fun a_hub_without_missions_or_a_readonly_pairing_is_offered_nothing_it_would_refuse() = runTest {
        val old = MissionsViewModel(MissionsFleet(HubCapabilities(tools = setOf(HubCapabilities.WORK))), FakeMissionActions(), backgroundScope, canWrite = true)
        runCurrent()
        assertFalse(old.state.value.available)

        val readonly = MissionsViewModel(MissionsFleet(loop), FakeMissionActions(), backgroundScope, canWrite = false)
        runCurrent()
        val s = readonly.state.value
        assertTrue(s.available, "a readonly pairing still sees its missions")
        assertFalse(s.canStart || s.canDecide || s.canPause || s.canPauseAll)
    }

    /** Review w21-2: a mission that moves on the hub is read again, its open detail with it. */
    @Test
    fun a_work_change_rereads_the_missions_and_the_open_one() = runTest {
        val actions = FakeMissionActions()
        val fleet = MissionsFleet(loop)
        val vm = MissionsViewModel(fleet, actions, backgroundScope, canWrite = true)
        runCurrent()
        vm.refresh().join()
        vm.openOne(1).join()
        runCurrent()
        actions.calls.clear()
        fleet.workChanges.emit(2)
        runCurrent()
        assertEquals(listOf("missions", "mission 1"), actions.calls)
    }

    /** Review w53-1: a reconnect re-reads the list its readers hold, with the sheet closed too, quietly. */
    @Test
    fun a_reconnect_rereads_the_list_with_the_sheet_closed() = runTest {
        val actions = FakeMissionActions()
        val fleet = MissionsFleet(loop)
        val vm = MissionsViewModel(fleet, actions, backgroundScope, canWrite = true)
        runCurrent()
        vm.refresh().join()
        runCurrent()
        actions.calls.clear()
        fleet.status.value = ConnectionStatus.Offline("dropped")
        runCurrent()
        fleet.status.value = ConnectionStatus.Connected("0.9.3")
        runCurrent()
        assertEquals(listOf("missions"), actions.calls)
    }

    /** Review w24: nothing read yet is nothing to re-read, and a press in flight reads after itself. */
    @Test
    fun a_work_change_before_open_or_during_a_press_reads_nothing() = runTest {
        val gate = CompletableDeferred<Unit>()
        val fake = FakeMissionActions()
        val actions = object : MissionActions by fake {
            override suspend fun start(missionId: Long, step: String?): StartOutcome {
                gate.await()
                return fake.start(missionId, step)
            }
        }
        val fleet = MissionsFleet(loop)
        val vm = MissionsViewModel(fleet, actions, backgroundScope, canWrite = true)
        runCurrent()
        fleet.workChanges.emit(1)
        runCurrent()
        assertEquals(emptyList(), fake.calls, "nothing read yet")

        advanceTimeBy(2_001)
        vm.refresh().join()
        vm.openOne(1).join()
        runCurrent()
        fake.calls.clear()
        val press = vm.start()
        runCurrent()
        assertEquals("all", vm.state.value.busy)
        fleet.workChanges.emit(2)
        runCurrent()
        assertFalse("missions" in fake.calls, "a press in flight: ${fake.calls}")
        gate.complete(Unit)
        press.join()
    }

    /** Review w24: a background re-read that answers after Back does not pull the person back in. */
    @Test
    fun a_late_work_change_reread_does_not_undo_back_or_a_new_pick() = runTest {
        val fake = FakeMissionActions()
        var hold: CompletableDeferred<Unit>? = null
        val actions = object : MissionActions by fake {
            override suspend fun mission(missionId: Long): MissionDetail {
                hold?.await()
                return fake.mission(missionId)
            }
        }
        val fleet = MissionsFleet(loop)
        val vm = MissionsViewModel(fleet, actions, backgroundScope, canWrite = true)
        vm.refresh().join()
        vm.openOne(1).join()
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        hold = gate
        fleet.workChanges.emit(2)
        runCurrent()
        vm.close()
        gate.complete(Unit)
        runCurrent()
        assertNull(vm.state.value.detail, "Back stays back")
        assertFalse(vm.state.value.loading)
        assertNull(vm.state.value.error)
    }

    /** Review w24: a re-read the person did not ask for raises no banner when it fails. */
    @Test
    fun a_failed_work_change_reread_raises_no_banner() = runTest {
        val fake = FakeMissionActions()
        var fail = false
        val actions = object : MissionActions by fake {
            override suspend fun missions(): List<Mission> =
                if (fail) throw HubError.Transport(IllegalStateException("x")) else fake.missions()
        }
        val fleet = MissionsFleet(loop)
        val vm = MissionsViewModel(fleet, actions, backgroundScope, canWrite = true)
        vm.refresh().join()
        runCurrent()
        fail = true
        fleet.workChanges.emit(2)
        runCurrent()
        assertNull(vm.state.value.error)
        assertFalse(vm.state.value.listFailed)
    }

    /** Review 7: a pick's read that answers after the person picked another raises no banner and keeps the new spinner. */
    @Test
    fun a_stale_mission_read_leaves_the_new_picks_spinner_and_banner_alone() = runTest {
        val fake = FakeMissionActions()
        val gates = mutableMapOf<Long, CompletableDeferred<Unit>>()
        val actions = object : MissionActions by fake {
            override suspend fun mission(missionId: Long): MissionDetail {
                gates[missionId]?.await()
                if (missionId == 1L) throw HubError.Tool("E_NOTFOUND", "gone")
                return fake.mission(missionId)
            }
        }
        val vm = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        vm.refresh().join()
        val a = CompletableDeferred<Unit>().also { gates[1L] = it }
        val b = CompletableDeferred<Unit>().also { gates[2L] = it }
        vm.openOne(1)
        runCurrent()
        vm.close()
        vm.openOne(2)
        runCurrent()
        assertTrue(vm.state.value.loading)

        a.complete(Unit)
        runCurrent()
        assertNull(vm.state.value.error, "A's failure is not about B")
        assertTrue(vm.state.value.loading, "B is still loading")

        b.complete(Unit)
        runCurrent()
        assertFalse(vm.state.value.loading)
        assertNotNull(vm.state.value.detail)
    }

    /** Review 7: Back during a press does not reopen the mission when the press answers. */
    @Test
    fun back_during_a_press_stays_back() = runTest {
        val gate = CompletableDeferred<Unit>()
        val fake = FakeMissionActions()
        val actions = object : MissionActions by fake {
            override suspend fun start(missionId: Long, step: String?): StartOutcome {
                gate.await()
                return fake.start(missionId, step)
            }
        }
        val vm = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        vm.refresh().join()
        vm.openOne(1).join()
        runCurrent()
        fake.calls.clear()
        val press = vm.start()
        runCurrent()
        vm.close()
        gate.complete(Unit)
        press.join()
        runCurrent()
        assertNull(vm.state.value.detail, "Back stays back")
        assertFalse(vm.state.value.loading)
        assertEquals(listOf("start 1 all"), fake.calls, "no read of the mission left")
    }

    /** Review w16-1: a press on mission 1 that lands after the person opened mission 2 writes nothing there. */
    @Test
    fun a_press_that_lands_after_another_mission_opened_says_nothing_there() = runTest {
        var gate = CompletableDeferred<Unit>()
        val fake = FakeMissionActions()
        var fail = false
        val actions = object : MissionActions by fake {
            override suspend fun start(missionId: Long, step: String?): StartOutcome {
                gate.await()
                if (fail) throw HubError.Tool("E_CONFLICT", "moved")
                return fake.start(missionId, step)
            }
        }
        val vm = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        vm.refresh().join()
        vm.openOne(1).join()
        runCurrent()
        val press = vm.start()
        runCurrent()
        vm.openOne(2)
        runCurrent()
        gate.complete(Unit)
        press.join()
        runCurrent()
        assertNull(vm.state.value.results, "mission 1's step is not mission 2's")
        assertNull(vm.state.value.notice)
        assertNull(vm.state.value.error)

        fail = true
        gate = CompletableDeferred()
        vm.openOne(1).join()
        runCurrent()
        val failing = vm.start()
        runCurrent()
        vm.close()
        gate.complete(Unit)
        failing.join()
        runCurrent()
        assertNull(vm.state.value.error, "a failure on a mission left behind raises no banner")
        assertNull(vm.state.value.busy)
    }

    /** Review w05-4: a press ending after the person opened another mission does not drop that mission's read. */
    @Test
    fun a_press_that_ends_during_another_missions_read_leaves_that_read_alone() = runTest {
        val pressGate = CompletableDeferred<Unit>()
        var readGate: CompletableDeferred<Unit>? = null
        val fake = FakeMissionActions()
        val actions = object : MissionActions by fake {
            override suspend fun mission(missionId: Long): MissionDetail {
                if (missionId == 2L) readGate?.await()
                return fake.detail.copy(mission = fake.detail.mission.copy(id = missionId))
            }
            override suspend fun start(missionId: Long, step: String?): StartOutcome {
                pressGate.await()
                return fake.start(missionId, step)
            }
        }
        val vm = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        vm.refresh().join()
        vm.openOne(1).join()
        runCurrent()
        val press = vm.start()
        runCurrent()
        readGate = CompletableDeferred()
        vm.openOne(2)
        runCurrent()
        assertTrue(vm.state.value.loading)

        pressGate.complete(Unit)
        press.join()
        runCurrent()
        readGate!!.complete(Unit)
        runCurrent()

        assertEquals(2, vm.state.value.detail?.mission?.id)
        assertFalse(vm.state.value.loading, "the spinner ends with the read")
    }

    /** r5-09-7: a press that ends after the person left and reopened the same mission still reads it again. */
    @Test
    fun a_press_that_ends_after_the_mission_was_reopened_reads_it_again() = runTest {
        val gate = CompletableDeferred<Unit>()
        val fake = FakeMissionActions()
        val actions = object : MissionActions by fake {
            override suspend fun start(missionId: Long, step: String?): StartOutcome {
                gate.await()
                return fake.start(missionId, step)
            }
        }
        val vm = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        vm.refresh().join()
        vm.openOne(1).join()
        runCurrent()
        val press = vm.start()
        runCurrent()
        vm.close()
        vm.openOne(1).join()
        runCurrent()
        assertNotNull(vm.state.value.busy)
        fake.calls.clear()
        fake.detail = fake.detail.copy(mission = fake.detail.mission.copy(state = "paused"))
        gate.complete(Unit)
        press.join()
        runCurrent()

        assertNull(vm.state.value.busy)
        assertEquals("paused", vm.state.value.detail?.mission?.state, "what the press changed is on screen")
    }

    /** Review w05-5: a press still in flight on a mission is still held when the person comes back to it. */
    @Test
    fun a_mission_left_under_a_press_cannot_be_pressed_twice() = runTest {
        val gates = mutableMapOf(1L to CompletableDeferred<Unit>(), 2L to CompletableDeferred<Unit>())
        val fake = FakeMissionActions()
        val actions = object : MissionActions by fake {
            override suspend fun mission(missionId: Long): MissionDetail =
                fake.detail.copy(mission = fake.detail.mission.copy(id = missionId))
            override suspend fun start(missionId: Long, step: String?): StartOutcome {
                fake.calls += "start $missionId"
                gates.getValue(missionId).await()
                return StartOutcome(missionId, emptyList())
            }
        }
        val vm = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        vm.refresh().join()
        vm.openOne(1).join()
        runCurrent()
        vm.start()
        runCurrent()
        vm.openOne(2).join()
        runCurrent()
        assertNull(vm.state.value.busy, "mission 2 is free")
        vm.start()
        runCurrent()
        assertNotNull(vm.state.value.busy)

        vm.openOne(1).join()
        runCurrent()
        assertNotNull(vm.state.value.busy, "mission 1's press is still out")
        vm.start().join()
        runCurrent()
        assertEquals(listOf("start 1", "start 2"), fake.calls.filter { it.startsWith("start") })

        gates.getValue(2L).complete(Unit)
        runCurrent()
        assertNotNull(vm.state.value.busy, "mission 2's end does not free mission 1")
        gates.getValue(1L).complete(Unit)
        runCurrent()
        assertNull(vm.state.value.busy)
    }

    /** Review w16-1: a failed steer on one mission shows in that mission's composer only. */
    @Test
    fun a_steer_error_shows_on_its_own_mission() {
        val s = SteerState(error = Friendly("Not sent", "x", isError = true), errorFor = 1)
        assertEquals("Not sent", s.errorOn(1)?.title)
        assertNull(s.errorOn(2))
    }

    @Test
    fun go_sends_the_steps_key_and_reads_the_mission_again() = runTest {
        val actions = FakeMissionActions()
        val vm = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        vm.refresh().join()
        vm.openOne(1).join()
        runCurrent()
        val step = vm.state.value.detail!!.plan!!.steps.single()

        vm.start(step).join()
        runCurrent()
        assertTrue("start 1 run:12" in actions.calls, "${actions.calls}")
        assertEquals(2, actions.calls.count { it == "mission 1" }, "read again after the press")
        assertTrue(vm.state.value.results!!.single().ok)
        assertNull(vm.state.value.busy)
    }

    @Test
    fun a_question_is_answered_with_its_words_and_pause_sends_the_version() = runTest {
        val actions = FakeMissionActions()
        val vm = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        vm.refresh().join()
        vm.openOne(1).join()
        runCurrent()

        vm.decide(MissionCard(id = 11, kind = "ask", payload = buildJsonObject { put("question", JsonPrimitive("Which db?")) }), ok = true, note = "pg").join()
        runCurrent()
        assertTrue("decide 11 true pg" in actions.calls, "${actions.calls}")

        vm.togglePause().join()
        runCurrent()
        assertTrue("state 1 paused 4" in actions.calls, "${actions.calls}")
        assertEquals("Paused.", vm.state.value.notice)
    }

    @Test
    fun a_draft_is_started_or_discarded_from_the_phone() = runTest {
        // Review w21-6: the desktop's draft moves, Start and Cancel.
        val draft = Mission(id = 1, name = "Ship", state = "draft", version = 2)
        assertEquals("active", draft.pauseMove())
        assertEquals("Start", draft.pauseMoveLabel())
        assertEquals("Resume", draft.copy(state = "paused").pauseMoveLabel())
        assertNull(draft.copy(state = "completed").pauseMove())

        val actions = FakeMissionActions()
        actions.list = listOf(draft)
        actions.detail = MissionDetail(mission = draft, mayChange = true)
        val vm = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        vm.refresh().join()
        vm.openOne(1).join()
        runCurrent()

        vm.togglePause().join()
        runCurrent()
        assertTrue("state 1 active 2" in actions.calls, "${actions.calls}")
        assertEquals("Started.", vm.state.value.notice)

        vm.discardDraft().join()
        runCurrent()
        assertTrue("state 1 cancelled 2" in actions.calls, "${actions.calls}")
        assertEquals("Draft discarded.", vm.state.value.notice)

        // Only a draft is discarded.
        actions.detail = MissionDetail(mission = draft.copy(state = "active"), mayChange = true)
        vm.openOne(1).join()
        runCurrent()
        val before = actions.calls.count { it.startsWith("state") }
        vm.discardDraft().join()
        runCurrent()
        assertEquals(before, actions.calls.count { it.startsWith("state") })
    }

    @Test
    fun pause_all_says_how_many_and_reads_the_list_again() = runTest {
        val actions = FakeMissionActions()
        actions.paused = listOf(1L, 2L)
        val vm = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        vm.refresh().join()
        runCurrent()
        assertEquals(1, vm.state.value.running)

        vm.pauseAll().join()
        runCurrent()
        assertTrue("pause_all" in actions.calls)
        assertEquals(2, actions.calls.count { it == "missions" })
        assertEquals("Paused 2 missions.", vm.state.value.notice)
    }

    @Test
    fun a_tap_on_the_missions_screen_opens_the_sheet_on_that_mission() = runTest {
        val actions = FakeMissionActions()
        val vm = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        vm.openOne(1).join()
        runCurrent()
        assertTrue(vm.state.value.open)
        assertEquals(1L, vm.state.value.detail?.mission?.id)
        assertEquals(listOf("mission 1"), actions.calls, "the screen has the list already; only the mission is read")
    }

    // ---- the spend ask (redesign 14.16) ----

    private val spendLoop = HubCapabilities(
        tools = setOf(HubCapabilities.WORK, HubCapabilities.WORK_LINK),
        actions = mapOf(
            HubCapabilities.WORK to setOf("missions", "mission"),
            HubCapabilities.WORK_LINK to setOf("mission_start", "card_decide", "mission_state", "missions_pause_all", "mission_grant"),
        ),
    )

    private val braked = MissionDetail(
        mission = Mission(id = 1, name = "Hub federation v2", state = "paused", version = 9, costMicros = 31_800_000),
        mayChange = true,
        plan = MissionPlan(
            steps = listOf(MissionStep(kind = "run", itemId = 12, reason = "ready"), MissionStep(kind = "run", itemId = 13, reason = "ready")),
            cards = listOf(
                MissionCard(
                    id = 77,
                    missionId = 1,
                    source = "loop",
                    kind = "ask",
                    payload = buildJsonObject { put("question", "paused: the workers spent \$31.80 of the grant's \$30.00") },
                    createdAt = 500,
                ),
            ),
            autonomy = MissionAutonomy(
                asked = 2,
                ceiling = 3,
                effective = 2,
                grant = MissionGrant(level = 2, grantedBy = "martin", budgetMicros = 30_000_000, expiresAt = 1_000 + 5 * 3_600 - 10, hosts = listOf("pine"), maxParallel = 2, profile = "work"),
            ),
            costMicros = 31_800_000,
            runEstimate = RunEstimate(micros = 3_600_000, runs = 5, basis = "mission"),
        ),
    )

    @Test
    fun a_spend_ask_is_read_from_the_brake_and_asks_for_the_next_runs() {
        val ask = spendAsk(braked)!!
        assertEquals(77, ask.cardId)
        assertEquals(31_800_000, ask.spentMicros)
        assertEquals(30_000_000, ask.budgetMicros)
        assertEquals(8_000_000, ask.moreMicros, "two runs at about \$3.60, rounded up to a dollar")
        assertEquals(39_800_000, ask.newLimitMicros, "over the budget already: the new limit starts from what was spent")
        assertEquals("The workers spent \$31.80 of the grant's \$30.00", ask.why)
        // Half a cent over: the limit said is the one signed in cents (review w47-5).
        val odd = spendAsk(braked.copy(plan = braked.plan!!.copy(costMicros = 31_805_000)))!!
        assertEquals(39_810_000, odd.newLimitMicros)
        assertEquals(0, odd.newLimitMicros % 10_000)
        assertEquals(5, grantHoursLeft(ask.grant, nowSeconds = 1_000))
        // No brake card, a running mission or no budget: no ask.
        assertNull(spendAsk(braked.copy(plan = braked.plan!!.copy(cards = emptyList()))))
        assertNull(spendAsk(braked.copy(mission = braked.mission.copy(state = "active"))))
        assertNull(spendAsk(braked.copy(plan = braked.plan!!.copy(autonomy = MissionAutonomy(grant = MissionGrant(level = 2))))))
    }

    /** The plan's Verified by: a spend ask approves only on a tap. */
    @Test
    fun a_spend_ask_approves_only_on_a_tap() = runTest {
        val actions = FakeMissionActions().apply { detail = braked; list = listOf(braked.mission) }
        val vm = MissionsViewModel(MissionsFleet(spendLoop), actions, backgroundScope, canWrite = true)
        vm.openOne(1).join()
        runCurrent()
        vm.refresh().join()
        runCurrent()
        assertTrue(vm.state.value.canAnswerSpend)
        val ask = spendAsk(assertNotNullDetail(vm))!!
        // Opening, reading and refreshing the mission answered nothing.
        assertTrue(actions.calls.none { it.startsWith("grant") || it.startsWith("state") || it.startsWith("decide") }, "${actions.calls}")

        vm.approveSpend(ask, nowSeconds = 1_000).join()
        runCurrent()
        val writes = actions.calls.filter { it.startsWith("grant") || it.startsWith("state") || it.startsWith("decide") }
        assertEquals(
            listOf(
                "grant 1 level=2 cents=3980 hours=5 hosts=[pine] parallel=2 profile=work",
                "state 1 active 9",
                "decide 77 true Approved \$8.00 more; the new limit is \$39.80.",
            ),
            writes,
            "the same grant re-signed with the new limit only, then resumed, then the lead told",
        )
    }

    /**
     * A grant that lasts until the mission completes (claude-fleet #1003) is
     * re-signed until done, not for the hours its year-9999 expiry would clamp
     * to: raising the budget must not turn it into a 7-day grant.
     */
    @Test
    fun an_approve_keeps_a_grant_that_lasts_until_the_mission_completes() = runTest {
        val grant = braked.plan!!.autonomy.grant!!.copy(expiresAt = GRANT_UNTIL_DONE_AT, untilDone = true)
        val untilDone = braked.copy(plan = braked.plan!!.copy(autonomy = braked.plan!!.autonomy.copy(grant = grant)))
        val actions = FakeMissionActions().apply { detail = untilDone; list = listOf(untilDone.mission) }
        val vm = MissionsViewModel(MissionsFleet(spendLoop), actions, backgroundScope, canWrite = true)
        vm.openOne(1).join()
        runCurrent()

        val ask = spendAsk(untilDone)!!
        assertNull(grantHoursLeft(ask.grant, nowSeconds = 1_000))
        // The sentinel expiry alone still reads as until done.
        assertNull(grantHoursLeft(grant.copy(untilDone = false), nowSeconds = 1_000))
        vm.approveSpend(ask, nowSeconds = 1_000).join()
        runCurrent()
        assertEquals(
            "grant 1 level=2 cents=3980 hours=null hosts=[pine] parallel=2 profile=work",
            actions.calls.first { it.startsWith("grant") },
        )
    }

    /**
     * The resume loses a version race after the budget was raised: it is
     * tried again against the mission as it is now, and the lead is still
     * told — not a raised budget behind a paused mission and no button left.
     */
    @Test
    fun an_approve_whose_resume_loses_a_version_race_resumes_anyway() = runTest {
        val actions = FakeMissionActions().apply { detail = braked; list = listOf(braked.mission); stateConflicts = 1 }
        val vm = MissionsViewModel(MissionsFleet(spendLoop), actions, backgroundScope, canWrite = true)
        vm.openOne(1).join()
        runCurrent()

        vm.approveSpend(spendAsk(braked)!!, nowSeconds = 1_000).join()
        runCurrent()

        val writes = actions.calls.filter { it.startsWith("state") || it.startsWith("decide") }
        assertEquals(2, writes.count { it.startsWith("state 1 active") }, "$writes")
        assertTrue(writes.last().startsWith("decide 77 true"), "$writes")
        assertNull(vm.state.value.error)
    }

    /**
     * An approve that goes partway says what went through: the card is gone
     * with the ask, so a bare error hid that the limit had moved and whether
     * the mission still waits for Resume.
     */
    @Test
    fun an_approve_that_goes_partway_says_the_limit_moved_and_what_is_left() = runTest {
        val failure = dev.claudefleet.mobile.net.HubError.Tool("E_INTERNAL", "boom")
        val notResumed = FakeMissionActions().apply { detail = braked; list = listOf(braked.mission); stateFails = failure }
        val vm = MissionsViewModel(MissionsFleet(spendLoop), notResumed, backgroundScope, canWrite = true)
        vm.openOne(1).join()
        runCurrent()
        vm.approveSpend(spendAsk(braked)!!, nowSeconds = 1_000).join()
        runCurrent()
        val error = vm.state.value.error!!
        assertEquals("The limit is \$39.80 now", error.title)
        assertTrue("Press Resume" in error.body, error.body)
        assertNull(vm.state.value.notice)

        val unanswered = FakeMissionActions().apply { detail = braked; list = listOf(braked.mission); decideFails = failure }
        val vm2 = MissionsViewModel(MissionsFleet(spendLoop), unanswered, backgroundScope, canWrite = true)
        vm2.openOne(1).join()
        runCurrent()
        vm2.approveSpend(spendAsk(braked)!!, nowSeconds = 1_000).join()
        runCurrent()
        val error2 = vm2.state.value.error!!
        assertEquals("The limit is \$39.80 now", error2.title)
        assertTrue("runs again" in error2.body, error2.body)
    }

    @Test
    fun deny_keeps_the_budget_and_signs_nothing() = runTest {
        val actions = FakeMissionActions().apply { detail = braked; list = listOf(braked.mission) }
        val vm = MissionsViewModel(MissionsFleet(spendLoop), actions, backgroundScope, canWrite = true)
        vm.openOne(1).join()
        runCurrent()
        vm.denySpend(spendAsk(braked)!!).join()
        runCurrent()
        assertTrue(actions.calls.none { it.startsWith("grant") || it.startsWith("state") })
        assertTrue("decide 77 true No more spend: the budget stays at \$30.00." in actions.calls)
        // Review w05-4: nothing makes the lead finish within budget; the mission stays paused.
        assertEquals("Denied. The mission stays paused.", vm.state.value.notice)
    }

    @Test
    fun a_spend_ask_cannot_be_approved_without_mission_grant_or_by_a_readonly_token() = runTest {
        val actions = FakeMissionActions().apply { detail = braked; list = listOf(braked.mission) }
        val old = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        val readonly = MissionsViewModel(MissionsFleet(spendLoop), actions, backgroundScope, canWrite = false)
        for (vm in listOf(old, readonly)) {
            vm.openOne(1).join()
            runCurrent()
            assertFalse(vm.state.value.canAnswerSpend)
            vm.approveSpend(spendAsk(braked)!!, nowSeconds = 1_000).join()
            runCurrent()
        }
        assertTrue(actions.calls.none { it.startsWith("grant") })
    }

    private fun assertNotNullDetail(vm: MissionsViewModel): MissionDetail = vm.state.value.detail ?: error("no detail open")

    private val grantLoop = HubCapabilities(
        tools = setOf(HubCapabilities.WORK, HubCapabilities.WORK_LINK),
        actions = mapOf(
            HubCapabilities.WORK to setOf("missions", "mission"),
            HubCapabilities.WORK_LINK to setOf("mission_start", "mission_grant", "retry"),
        ),
    )

    /** Gap plan G5.7: the grant is signed with what the person picked, in cents, and said back. */
    @Test
    fun sign_grant_sends_the_picked_terms_and_says_them_back() = runTest {
        val actions = FakeMissionActions()
        val vm = MissionsViewModel(MissionsFleet(grantLoop), actions, backgroundScope, canWrite = true)
        vm.openOne(1).join()
        runCurrent()
        assertTrue(vm.state.value.canSignGrant)

        vm.signGrant(level = 2, hours = 24, budgetDollars = 20).join()
        runCurrent()
        assertTrue("sign 1 level=2 hours=24 cents=2000" in actions.calls, "${actions.calls}")
        assertEquals("Signed: level 2 for 24 h, up to \$20.", vm.state.value.notice)

        vm.signGrant(level = 1, hours = 8, budgetDollars = null).join()
        runCurrent()
        assertTrue("sign 1 level=1 hours=8 cents=none" in actions.calls)
        assertEquals("Signed: level 1 for 8 h, no spend cap.", vm.state.value.notice)
    }

    @Test
    fun a_grant_out_of_range_or_without_mission_grant_signs_nothing() = runTest {
        val actions = FakeMissionActions()
        val vm = MissionsViewModel(MissionsFleet(grantLoop), actions, backgroundScope, canWrite = true)
        val old = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        val readonly = MissionsViewModel(MissionsFleet(grantLoop), actions, backgroundScope, canWrite = false)
        for (m in listOf(vm, old, readonly)) {
            m.openOne(1).join()
            runCurrent()
        }
        vm.signGrant(level = 4, hours = 24, budgetDollars = 20).join()
        vm.signGrant(level = 2, hours = GRANT_MAX_HOURS + 1, budgetDollars = 20).join()
        vm.signGrant(level = 2, hours = 24, budgetDollars = 0).join()
        old.signGrant(level = 2, hours = 24, budgetDollars = 20).join()
        readonly.signGrant(level = 2, hours = 24, budgetDollars = 20).join()
        runCurrent()
        assertFalse(old.state.value.canSignGrant)
        assertFalse(readonly.state.value.canSignGrant)
        assertTrue(actions.calls.none { it.startsWith("sign") }, "${actions.calls}")
    }

    /** Gap plan G5.7: Retry on a failed task is `work_link { retry }`, and its outcome is the step's line. */
    @Test
    fun retry_tries_the_failed_task_again_and_shows_the_outcome() = runTest {
        val actions = FakeMissionActions()
        val vm = MissionsViewModel(MissionsFleet(grantLoop), actions, backgroundScope, canWrite = true)
        vm.openOne(1).join()
        runCurrent()
        assertTrue(vm.state.value.canRetry)
        vm.retryItem(12).join()
        runCurrent()
        assertTrue("retry 12" in actions.calls)
        assertEquals(listOf(12L), vm.state.value.results?.map { it.step.itemId })

        val old = MissionsViewModel(MissionsFleet(loop), actions, backgroundScope, canWrite = true)
        old.openOne(1).join()
        runCurrent()
        assertFalse(old.state.value.canRetry)
        old.retryItem(12).join()
        runCurrent()
        assertEquals(1, actions.calls.count { it == "retry 12" })
    }
}
