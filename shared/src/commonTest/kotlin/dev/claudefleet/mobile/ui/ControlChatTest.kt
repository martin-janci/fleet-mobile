package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.AgentActions
import dev.claudefleet.mobile.data.ConnectionStatus
import dev.claudefleet.mobile.data.ControlActions
import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.model.ConfirmRequest
import dev.claudefleet.mobile.model.ControlHandoff
import dev.claudefleet.mobile.model.HandoffItem
import dev.claudefleet.mobile.model.FieldProblem
import dev.claudefleet.mobile.model.FormView
import dev.claudefleet.mobile.model.LoginChoice
import dev.claudefleet.mobile.model.OperatorAccount
import dev.claudefleet.mobile.model.OperatorLoginView
import dev.claudefleet.mobile.model.OperatorStatus
import dev.claudefleet.mobile.model.PinnedLogin
import dev.claudefleet.mobile.model.ProjectRow
import dev.claudefleet.mobile.model.ReplyField
import dev.claudefleet.mobile.model.ReplyForm
import dev.claudefleet.mobile.model.ReplyStep
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.HostRow
import dev.claudefleet.mobile.net.HubCapabilities
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import dev.claudefleet.mobile.net.HubError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val CONTROL_TOOLS = setOf(
    HubCapabilities.ENSURE_OPERATOR,
    HubCapabilities.OPERATOR_STATUS,
    HubCapabilities.MCP_CONFIRMS,
    HubCapabilities.ANSWER_MCP_CONFIRM,
    HubCapabilities.CONTROL_HANDOFFS,
)

private class ControlFleet(tools: Set<String>) : FleetState {
    override val sessions = MutableStateFlow(emptyList<SessionRow>())
    override val hosts = MutableStateFlow(emptyList<HostRow>())
    override val projects = MutableStateFlow(emptyList<ProjectRow>())
    override val status = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Connected("0.9.3"))
    override val hubVersion = MutableStateFlow<String?>("0.9.3")
    override val clockSkewSeconds = MutableStateFlow(0L)
    override val sessionChanges = MutableSharedFlow<Long>(extraBufferCapacity = 16)
    override val capabilities = MutableStateFlow(HubCapabilities(tools = tools))
    val confirmFrames = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    override val confirmChanges = confirmFrames
    val handoffFrames = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    override val handoffChanges = handoffFrames
    override suspend fun refresh() = Unit
}

private class FakeControl(var status: OperatorStatus) : ControlActions, AgentActions {
    var statusReads = 0
    var confirmReads = 0
    var wakes = 0
    val answers = mutableListOf<Pair<String, Boolean>>()
    var recorded = true
    var confirms = listOf(
        ConfirmRequest(nonce = "n1", tool = "kill_session", summary = "Stop pine/api", operator = true),
        ConfirmRequest(nonce = "n2", tool = "merge_pr", summary = "Merge #12", caller = "ci-bot"),
    )

    override suspend fun status(): OperatorStatus { statusReads++; return status }
    override suspend fun confirms(): List<ConfirmRequest> { confirmReads++; return confirms }
    override suspend fun answer(nonce: String, approved: Boolean): Boolean {
        answers += nonce to approved
        confirms = confirms.filterNot { it.nonce == nonce }
        return recorded
    }
    var handoffReads = 0
    var handoffs = listOf<ControlHandoff>()
    override suspend fun handoffs(limit: Int): List<ControlHandoff> { handoffReads++; return handoffs.take(limit) }
    /** Thrown by [ensureOperator] after Control started anyway: the call outlived its timeout. */
    var wakeTimesOut: Throwable? = null
    override suspend fun ensureOperator(): SessionRow {
        wakes++
        status = OperatorStatus(ready = true, session = SessionRow(id = 77))
        wakeTimesOut?.let { throw it }
        return SessionRow(id = 77)
    }
    val restarts = mutableListOf<Long>()
    var restartFails: Throwable? = null
    override suspend fun restart(sessionId: Long) {
        restarts += sessionId
        restartFails?.let { throw it }
    }
    val chosen = mutableListOf<PinnedLogin?>()
    var view = OperatorLoginView(choices = listOf(LoginChoice("mac", "work", usedPct = 20.0)))
    var loginsFail: Throwable? = null
    override suspend fun logins(): OperatorLoginView = loginsFail?.let { throw it } ?: view
    /** Thrown by [chooseLogin]: the hub refused the choice, or the restart under it failed. */
    var chooseFails: Throwable? = null
    override suspend fun chooseLogin(login: PinnedLogin?): OperatorLoginView {
        chosen += login
        chooseFails?.let { throw it }
        status = status.copy(pinned = login)
        return view.copy(pinned = login)
    }
}

class ControlChatTest {

    /** Review r13 (P13-7): a failed status read is not "not running"; Retry and a reconnect read it again. */
    @Test
    fun a_failed_status_read_is_said_and_read_again_when_the_hub_returns() = runTest {
        val fleet = ControlFleet(CONTROL_TOOLS)
        val fake = object : ControlActions by FakeControl(OperatorStatus(ready = false, blocked = "absent")) {
            var fail = true
            var reads = 0
            override suspend fun status(): OperatorStatus {
                reads += 1
                if (fail) throw dev.claudefleet.mobile.net.HubError.Transport(IllegalStateException("x"))
                return OperatorStatus(ready = true, session = SessionRow(id = 9))
            }
        }
        val agent = FakeControl(OperatorStatus(ready = false))
        val vm = ControlViewModel(fleet, fake, agent, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach()
        runCurrent()
        assertTrue(vm.state.value.statusFailed)
        assertEquals("Couldn't read Control's state.", controlWaitingLine(vm.state.value))
        assertFalse(vm.state.value.canWake)

        // The hub drops and comes back: the status is read again on its own.
        fleet.status.value = ConnectionStatus.Reconnecting(2, "Can't reach the hub from this network.")
        runCurrent()
        assertTrue(controlWaitingLine(vm.state.value).startsWith("Not connected"))
        fake.fail = false
        fleet.status.value = ConnectionStatus.Connected("0.9.3")
        runCurrent()
        assertEquals(2, fake.reads)
        assertFalse(vm.state.value.statusFailed)
        assertEquals(9L, vm.state.value.sessionId)
        vm.detach()
    }

    @Test
    fun a_running_control_opens_its_conversation_in_the_tab_and_wakes_nothing() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5), host = "pine"))
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach()
        runCurrent()
        assertEquals(5L, vm.state.value.sessionId)
        assertTrue(vm.state.value.known)
        assertEquals(0, fake.wakes)
    }

    /** Martin, 2026-12-09: a way to restart Control by hand, for one that looks ready but is stuck. */
    @Test
    fun restart_restarts_controls_own_session_and_reads_its_state_again() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5), host = "pine"))
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach()
        runCurrent()
        assertTrue(vm.state.value.canRestart)
        val reads = fake.statusReads

        vm.restart()?.join(); runCurrent()

        assertEquals(listOf(5L), fake.restarts)
        assertTrue(fake.statusReads > reads)
        assertFalse(vm.state.value.restarting)
        assertNull(vm.state.value.error)
        assertEquals(5L, vm.state.value.sessionId)
        vm.detach()
    }

    @Test
    fun restart_is_not_offered_without_a_session_and_says_a_failure() = runTest {
        val idle = FakeControl(OperatorStatus(ready = false, blocked = "absent"))
        val none = ControlViewModel(ControlFleet(CONTROL_TOOLS), idle, idle, backgroundScope, canWrite = true, pollMs = 100)
        none.attach(); runCurrent()
        assertFalse(none.state.value.canRestart)
        assertNull(none.restart())
        assertTrue(idle.restarts.isEmpty())
        none.detach()

        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        fake.restartFails = HubError.Tool("E_SSH", "host did not answer")
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach(); runCurrent()
        vm.restart()?.join(); runCurrent()
        assertEquals(listOf(5L), fake.restarts)
        assertTrue(vm.state.value.error != null)
        assertFalse(vm.state.value.restarting)
        vm.detach()
    }

    /** Martin, 2026-12-12: Control's login chosen by hand, offered only where the hub lists the tool. */
    @Test
    fun a_login_is_chosen_only_where_the_hub_offers_it_and_automatic_clears_it() = runTest {
        val old = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        val without = ControlViewModel(ControlFleet(CONTROL_TOOLS), old, old, backgroundScope, canWrite = true, pollMs = 100)
        without.attach(); runCurrent()
        assertFalse(without.state.value.canChooseLogin)
        assertNull(without.chooseLogin(PinnedLogin("mac", "work")))
        without.detach()

        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS + HubCapabilities.OPERATOR_LOGIN), fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach(); runCurrent()
        assertTrue(vm.state.value.canChooseLogin)
        assertNull(vm.state.value.pinned)
        vm.loadLogins()?.join(); runCurrent()
        assertEquals("mac", vm.state.value.logins?.choices?.single()?.hostAlias)

        vm.chooseLogin(PinnedLogin("mac", "work"))?.join(); runCurrent()
        assertEquals(listOf<PinnedLogin?>(PinnedLogin("mac", "work")), fake.chosen)
        assertEquals(PinnedLogin("mac", "work"), vm.state.value.pinned)
        assertFalse(vm.state.value.choosingLogin)

        vm.chooseLogin(null)?.join(); runCurrent()
        assertNull(vm.state.value.pinned)
        vm.detach()
    }

    /** Reviews w03-1, w16-3, w19-1: the sheet is closed by then, so the tab's banner says it, with the hub's reason. */
    @Test
    fun a_refused_login_choice_is_said_in_the_banner_and_can_be_chosen_again() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        fake.chooseFails = HubError.Tool("E_INVALID_STATE", "Control cannot run on mac under login work: at its limit")
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS + HubCapabilities.OPERATOR_LOGIN), fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach(); runCurrent()

        vm.chooseLogin(PinnedLogin("mac", "work"))?.join(); runCurrent()

        val said = vm.state.value.error
        assertTrue(said != null && said.isError)
        assertTrue("at its limit" in said!!.line(), said.line())
        assertNull(vm.state.value.pinned)
        assertFalse(vm.state.value.choosingLogin)
        assertNull(vm.state.value.loginError)

        fake.chooseFails = null
        vm.chooseLogin(PinnedLogin("mac", "work"))?.join(); runCurrent()
        assertEquals(2, fake.chosen.size)
        assertEquals(PinnedLogin("mac", "work"), vm.state.value.pinned)
        vm.detach()
    }

    /** Review w24-2: a choice that started Control on another host is not called a refusal. */
    @Test
    fun a_login_choice_that_landed_elsewhere_is_not_called_refused() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        fake.chooseFails = HubError.Tool("E_INVALID_STATE", "Control could not be started on htz: it runs on local now. Choose again once htz answers")
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS + HubCapabilities.OPERATOR_LOGIN), fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach(); runCurrent()
        vm.chooseLogin(PinnedLogin("htz", "work"))?.join(); runCurrent()
        assertEquals("Control started elsewhere", vm.state.value.error?.title)
        assertTrue("runs on local now" in vm.state.value.error!!.body)
        assertFalse(controlMovedElsewhere(HubError.Tool("E_INVALID_STATE", "Control cannot run on mac under login work: at its limit")))
        vm.detach()
    }

    /** Review w48-3: a strict start refused as E_HOST_OFFLINE says Control was not moved, in the hub's words. */
    @Test
    fun a_refused_strict_login_choice_says_control_was_not_moved() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        fake.chooseFails = HubError.Tool("E_HOST_OFFLINE", "Control cannot be started on htz now: the host must be reachable, in no org, with claude installed. Nothing was changed")
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS + HubCapabilities.OPERATOR_LOGIN), fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach(); runCurrent()
        vm.chooseLogin(PinnedLogin("htz", "work"))?.join(); runCurrent()
        assertEquals("Control was not moved", vm.state.value.error?.title)
        assertTrue("Nothing was changed" in vm.state.value.error!!.body)
        assertEquals("Control was moved meanwhile", loginChoiceRefused(HubError.Tool("E_CONFLICT", "Control was moved to mac meanwhile; choose again"))?.title)
        assertNull(loginChoiceRefused(HubError.Tool("E_FORBIDDEN", "no")), "a trust refusal keeps its own words")
        vm.detach()
    }

    /** Review w03-3: a move that outlasted the call is read again later, not once mid-move. */
    @Test
    fun a_login_choice_that_may_still_run_reads_controls_state_again_later() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        fake.chooseFails = HubError.Tool("E_TIMEOUT", "timed out")
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS + HubCapabilities.OPERATOR_LOGIN), fake, fake, backgroundScope, canWrite = true, pollMs = 100_000)
        vm.attach(); runCurrent()
        vm.chooseLogin(PinnedLogin("pine", null))?.join(); runCurrent()
        assertEquals("Control may still be moving", vm.state.value.error?.title)
        val reads = fake.statusReads

        fake.status = OperatorStatus(ready = true, session = SessionRow(id = 9, hostAlias = "pine"), pinned = PinnedLogin("pine", null))
        advanceTimeBy(6_000); runCurrent()

        assertTrue(fake.statusReads > reads)
        assertEquals(9L, vm.state.value.sessionId)
        vm.detach()
    }

    /** Reviews w03-4, w16-2: the list answer's pin is newer than the status read when the tab opened. */
    @Test
    fun the_list_answers_pin_replaces_the_one_the_tab_read_earlier() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS + HubCapabilities.OPERATOR_LOGIN), fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach(); runCurrent()
        assertNull(vm.state.value.pinned)
        // Pinned on the desktop since.
        fake.view = fake.view.copy(pinned = PinnedLogin("mac", "work"), current = OperatorAccount("mac", null, state = "limit", label = "Paused · limit"))

        vm.loadLogins()?.join(); runCurrent()

        assertEquals(PinnedLogin("mac", "work"), vm.state.value.pinned)
        // Review w16-4: where Control runs now, and that it is stopped there.
        assertEquals("mac", vm.state.value.current?.hostAlias)
        assertEquals("Login: Paused · limit", vm.state.value.accountNote)
        assertEquals("2 need you · Login: Paused · limit", controlSubtitle("2 need you", vm.state.value))
        // `can_choose` absent reads as true; false makes the rows read-only.
        assertFalse(vm.state.value.loginReadOnly)
        fake.view = fake.view.copy(canChoose = false)
        vm.loadLogins()?.join(); runCurrent()
        assertTrue(vm.state.value.loginReadOnly)
        vm.detach()
    }

    /** Review w16-5: the hub moves a Control whose host is down to a chosen login, so the picker needs a row only. */
    @Test
    fun the_login_picker_is_offered_for_a_control_whose_host_is_down() = runTest {
        val fake = FakeControl(OperatorStatus(ready = false, blocked = "host_down", session = SessionRow(id = 5, hostAlias = "pine"), host = "mac"))
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS + HubCapabilities.OPERATOR_LOGIN), fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach(); runCurrent()

        assertNull(vm.state.value.sessionId)
        assertFalse(vm.state.value.canRestart)
        assertTrue(vm.state.value.canChooseLogin)
        // Review w03-6: the host the session is on, not Control's home.
        assertEquals("pine", vm.state.value.sessionHost)

        // Review w24-3: no row at all, the hub keeps the pin for Control's next birth.
        val none = FakeControl(OperatorStatus(ready = false, blocked = "absent"))
        val idle = ControlViewModel(ControlFleet(CONTROL_TOOLS + HubCapabilities.OPERATOR_LOGIN), none, none, backgroundScope, canWrite = true, pollMs = 100)
        idle.attach(); runCurrent()
        assertTrue(idle.state.value.canChooseLogin)
        // A hub with no MCP for Control has nothing to start under it.
        val noMcp = FakeControl(OperatorStatus(ready = false, blocked = "no_mcp"))
        val dark = ControlViewModel(ControlFleet(CONTROL_TOOLS + HubCapabilities.OPERATOR_LOGIN), noMcp, noMcp, backgroundScope, canWrite = true, pollMs = 100)
        dark.attach(); runCurrent()
        assertFalse(dark.state.value.canChooseLogin)
        vm.detach(); idle.detach(); dark.detach()
    }

    /** Review w24-1: not known yet is not "may choose", and a list the hub refuses is the read-only picker. */
    @Test
    fun the_login_rows_wait_for_a_list_that_lets_this_device_choose() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS + HubCapabilities.OPERATOR_LOGIN), fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach(); runCurrent()
        assertFalse(vm.state.value.mayPickLogin, "no list yet")
        vm.loadLogins()?.join(); runCurrent()
        assertTrue(vm.state.value.mayPickLogin)

        fake.loginsFail = HubError.Tool("E_FORBIDDEN", "Control's login is Control's and its owner's")
        vm.loadLogins()?.join(); runCurrent()
        assertTrue(vm.state.value.loginReadOnly)
        assertFalse(vm.state.value.mayPickLogin)
        assertNull(vm.state.value.loginError, "a note, not an error")
        vm.detach()
    }

    /** Review w03-3: Control moved to another host (from the desktop): its old row is killed and leaves the list. */
    @Test
    fun a_control_session_that_leaves_the_fleets_list_is_read_again() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        val fleet = ControlFleet(CONTROL_TOOLS)
        val vm = ControlViewModel(fleet, fake, fake, backgroundScope, canWrite = true, pollMs = 100_000)
        vm.attach(); runCurrent()
        // Not listed yet at a cold start: not a kill.
        val cold = fake.statusReads
        fleet.sessions.value = listOf(SessionRow(id = 5), SessionRow(id = 6))
        runCurrent()
        assertEquals(cold, fake.statusReads)

        fake.status = OperatorStatus(ready = true, session = SessionRow(id = 9, hostAlias = "pine"))
        fleet.sessions.value = listOf(SessionRow(id = 6))
        runCurrent()

        assertTrue(fake.statusReads > cold)
        assertEquals(9L, vm.state.value.sessionId)
        vm.detach()
    }

    @Test
    fun control_is_woken_only_on_the_tap() = runTest {
        val fake = FakeControl(OperatorStatus(ready = false, blocked = "absent"))
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach()
        runCurrent()
        assertNull(vm.state.value.sessionId)
        assertTrue(vm.state.value.canWake)
        assertEquals(0, fake.wakes)

        vm.wake()?.join(); runCurrent()
        runCurrent()
        assertEquals(1, fake.wakes)
        assertEquals(77L, vm.state.value.sessionId)
    }

    /** Review w17-6: a Wake that timed out but did start Control leaves no failure banner over it. */
    @Test
    fun a_wake_that_timed_out_but_landed_leaves_no_banner() = runTest {
        val fake = FakeControl(OperatorStatus(ready = false, blocked = "absent"))
        fake.wakeTimesOut = HubError.Tool("E_TIMEOUT", "timed out")
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.refresh().join(); runCurrent()
        vm.wake()?.join(); runCurrent()
        assertEquals(77L, vm.state.value.sessionId)
        assertNull(vm.state.value.error, "Control runs: no \"the hub did not answer\" over it")
    }

    @Test
    fun a_revoked_token_or_a_missing_host_is_not_woken() = runTest {
        for (blocked in listOf("token_revoked", "no_host", "host_down")) {
            val fake = FakeControl(OperatorStatus(ready = false, blocked = blocked))
            val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, fake, backgroundScope, canWrite = true)
            vm.refresh().join(); runCurrent()
            assertFalse(vm.state.value.canWake, blocked)
            assertNull(vm.wake(), blocked)
            assertEquals(0, fake.wakes, blocked)
        }
    }

    // 2026-10-15: mefistos stopped answering and the phone showed "comes back
    // when the host does" with no button, while the hub could move Control.
    @Test
    fun a_down_host_with_somewhere_to_go_is_moved_on_the_tap() = runTest {
        val fake = FakeControl(OperatorStatus(ready = false, blocked = "host_down", host = "mefistos", fallback = "htz"))
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, fake, backgroundScope, canWrite = true)
        vm.refresh().join(); runCurrent()
        assertTrue(vm.state.value.movable)
        assertTrue(vm.state.value.canWake)
        assertTrue("Move it to htz" in controlWaitingLine(vm.state.value))
        vm.wake()?.join(); runCurrent()
        assertEquals(1, fake.wakes)
    }

    // 2026-10-15: the line named the configured home (mefistos, up) while
    // the session Control lived on was on another host, the one down.
    @Test
    fun a_down_host_is_the_one_controls_session_lives_on() = runTest {
        val fake = FakeControl(
            OperatorStatus(
                ready = false,
                session = SessionRow(id = 7, hostAlias = "oak"),
                blocked = "host_down",
                host = "mefistos",
                fallback = "mefistos",
            ),
        )
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, fake, backgroundScope, canWrite = true)
        vm.refresh().join(); runCurrent()
        val line = controlWaitingLine(vm.state.value)
        assertTrue("host (oak) does not answer" in line, line)
        assertTrue("Move it to mefistos" in line, line)
    }

    @Test
    fun confirms_are_read_while_the_tab_shows_and_stop_when_it_goes() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach()
        runCurrent()
        assertEquals(listOf("n1", "n2"), vm.state.value.confirms.map { it.nonce })
        advanceTimeBy(101)
        runCurrent()
        assertEquals(2, fake.confirmReads)

        vm.detach()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(2, fake.confirmReads)
    }

    @Test
    fun an_offline_or_stopped_hub_is_not_polled_until_it_is_back() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        val fleet = ControlFleet(CONTROL_TOOLS)
        fleet.status.value = ConnectionStatus.Offline("stopped")
        val vm = ControlViewModel(fleet, fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(0, fake.confirmReads)

        fleet.status.value = ConnectionStatus.Connected("0.9.3")
        advanceTimeBy(101)
        runCurrent()
        assertTrue(fake.confirmReads >= 1)
        vm.detach()
    }

    /** A `confirm:changed` frame reads the queue at once, not a poll later. */
    @Test
    fun a_confirm_frame_reads_the_queue_at_once() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        val fleet = ControlFleet(CONTROL_TOOLS)
        val vm = ControlViewModel(fleet, fake, fake, backgroundScope, canWrite = true, pollMs = 600_000)
        vm.attach()
        runCurrent()
        val before = fake.confirmReads

        fleet.confirmFrames.emit(Unit)
        runCurrent()

        assertEquals(before + 1, fake.confirmReads)
        vm.detach()
    }

    /** Review w19-5: a `handoff:changed` frame reads the receipts at once; the poll is only the net. */
    @Test
    fun a_handoff_frame_reads_the_receipts_at_once() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        val fleet = ControlFleet(CONTROL_TOOLS)
        val vm = ControlViewModel(fleet, fake, fake, backgroundScope, canWrite = true, pollMs = 600_000)
        vm.attach()
        runCurrent()
        val before = fake.handoffReads

        fleet.handoffFrames.emit(Unit)
        runCurrent()

        assertEquals(before + 1, fake.handoffReads)
        assertTrue(ControlViewModel.CONFIRM_POLL_MS >= 30_000L, "not 30 calls a minute while the tab is open")
        vm.detach()
    }

    @Test
    fun an_answer_goes_on_the_tap_and_takes_its_card_away() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, fake, backgroundScope, canWrite = true)
        vm.refresh().join(); runCurrent()
        assertEquals(emptyList(), fake.answers)

        vm.answer("n2", false)?.join(); runCurrent()
        assertEquals(listOf("n2" to false), fake.answers)
        assertEquals(listOf("n1"), vm.state.value.confirms.map { it.nonce })
        assertNull(vm.answer("missing", true))
    }

    @Test
    fun an_answer_the_hub_did_not_record_is_said() = runTest {
        // The desktop answered first (the hub keeps the first answer), or the
        // request expired: the tap counted for nothing, and the screen says so.
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5))).apply { recorded = false }
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, fake, backgroundScope, canWrite = true)
        vm.refresh().join(); runCurrent()

        vm.answer("n1", true)?.join(); runCurrent()
        assertEquals(listOf("n2"), vm.state.value.confirms.map { it.nonce })
        assertEquals("Already answered or expired", vm.state.value.error?.title)
    }

    /** An answer that keeps failing must not leave a card up for good: Hide puts it away on this phone. */
    @Test
    fun a_confirm_whose_answer_fails_can_be_hidden_and_stays_hidden_across_reads() = runTest {
        val base = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        val fake = object : ControlActions by base {
            override suspend fun answer(nonce: String, approved: Boolean): Boolean =
                throw dev.claudefleet.mobile.net.HubError.Transport(IllegalStateException("x"))
        }
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, base, backgroundScope, canWrite = true)
        vm.refresh().join(); runCurrent()

        vm.answer("n1", true)?.join(); runCurrent()
        assertEquals(listOf("n1", "n2"), vm.state.value.confirms.map { it.nonce }, "a transport failure keeps the card")
        assertTrue(vm.state.value.error != null)

        vm.hide("n1"); runCurrent()
        assertEquals(listOf("n2"), vm.state.value.confirms.map { it.nonce })
        vm.refresh().join(); runCurrent()
        assertEquals(listOf("n2"), vm.state.value.confirms.map { it.nonce }, "the hub still lists it; this phone does not show it")
        assertNull(vm.answer("n1", true), "a hidden card takes no answer")
    }

    /** The hub no longer knows the call: the card goes, as a refused answer does. */
    @Test
    fun an_answer_to_a_confirm_the_hub_no_longer_has_takes_the_card_away() = runTest {
        val base = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        val fake = object : ControlActions by base {
            override suspend fun answer(nonce: String, approved: Boolean): Boolean =
                throw dev.claudefleet.mobile.net.HubError.Tool("E_NOTFOUND", "no such confirm")
        }
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, base, backgroundScope, canWrite = true)
        vm.refresh().join(); runCurrent()

        vm.answer("n1", false)?.join(); runCurrent()
        assertEquals(listOf("n2"), vm.state.value.confirms.map { it.nonce })
        assertEquals("Already answered or expired", vm.state.value.error?.title)
        assertTrue(vm.state.value.answering.isEmpty())
    }

    /** Review w39-3: a second answer after a lost first one is not blamed on another device. */
    @Test
    fun a_second_answer_after_a_lost_first_one_says_the_first_may_have_counted() = runTest {
        val base = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5))).apply { recorded = false }
        var lose = true
        val fake = object : ControlActions by base {
            override suspend fun answer(nonce: String, approved: Boolean): Boolean {
                if (lose) throw dev.claudefleet.mobile.net.HubError.Transport(IllegalStateException("reset"))
                return base.answer(nonce, approved)
            }
        }
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, base, backgroundScope, canWrite = true)
        vm.refresh().join(); runCurrent()

        vm.answer("n1", true)?.join(); runCurrent()
        assertEquals("May have gone through", vm.state.value.error?.title)
        assertTrue(vm.state.value.error?.body.orEmpty().contains("approval may have reached the hub"), "an approval's words, not a prompt's (w46-5)")
        assertFalse(vm.state.value.error?.body.orEmpty().contains("conversation"))
        lose = false
        vm.answer("n1", false)?.join(); runCurrent()
        assertEquals("Already answered", vm.state.value.error?.title)
        assertTrue(vm.state.value.error?.body.orEmpty().contains("earlier approval from this phone"), "names the first answer (w46-5)")

        // n2 was never answered from here: a refusal is still another device's or an expiry.
        vm.answer("n2", true)?.join(); runCurrent()
        assertEquals("Already answered or expired", vm.state.value.error?.title)
    }

    /** Retry shows that it is reading, and is done when the read is. */
    @Test
    fun retry_says_it_is_reading_until_the_read_ends() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val base = FakeControl(OperatorStatus(ready = false, blocked = "absent"))
        val fake = object : ControlActions by base {
            override suspend fun status(): OperatorStatus {
                gate.await()
                throw dev.claudefleet.mobile.net.HubError.Transport(IllegalStateException("x"))
            }
        }
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, base, backgroundScope, canWrite = true)
        val job = vm.refresh()
        runCurrent()
        assertTrue(vm.state.value.refreshing)

        gate.complete(Unit)
        job.join(); runCurrent()
        assertFalse(vm.state.value.refreshing)
        assertTrue(vm.state.value.statusFailed)
    }

    @Test
    fun a_hub_without_the_tools_is_never_asked() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        val vm = ControlViewModel(ControlFleet(setOf(HubCapabilities.ENSURE_OPERATOR)), fake, fake, backgroundScope, canWrite = true)
        vm.attach()
        runCurrent()
        assertEquals(0, fake.statusReads)
        assertEquals(0, fake.confirmReads)
        assertFalse(vm.state.value.canConfirm)
        assertTrue(vm.state.value.known)
        assertNull(vm.answer("n1", true))
    }

    @Test
    fun a_readonly_pairing_gets_no_control() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        val vm = ControlViewModel(ControlFleet(CONTROL_TOOLS), fake, fake, backgroundScope, canWrite = false)
        vm.refresh().join(); runCurrent()
        assertFalse(vm.state.value.available)
        assertNull(vm.state.value.sessionId)
        assertNull(vm.wake())
    }

    @Test
    fun handoffs_are_read_with_the_confirms_and_follow_the_session_live() = runTest {
        val fleet = ControlFleet(CONTROL_TOOLS)
        fleet.sessions.value = listOf(SessionRow(id = 3, tmuxName = "api", claudeStatus = "working"))
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        fake.handoffs = listOf(ControlHandoff(id = 1, kind = "session", tool = "send_prompt", sessionId = 3, preview = "Fix CI"))
        val vm = ControlViewModel(fleet, fake, fake, backgroundScope, canWrite = true, pollMs = 100)
        vm.attach()
        runCurrent()
        assertEquals(listOf(HandoffChip(1, "Sent to api", "working", 3)), vm.state.value.handoffs)

        fleet.sessions.value = listOf(SessionRow(id = 3, tmuxName = "api", claudeStatus = "completed"))
        runCurrent()
        assertEquals("done", vm.state.value.handoffs.single().state)
        vm.detach()
    }

    @Test
    fun a_hub_without_receipts_draws_no_chips_and_is_not_asked() = runTest {
        val fake = FakeControl(OperatorStatus(ready = true, session = SessionRow(id = 5)))
        fake.handoffs = listOf(ControlHandoff(id = 1, kind = "session", sessionId = 3))
        val tools = CONTROL_TOOLS - HubCapabilities.CONTROL_HANDOFFS
        val vm = ControlViewModel(ControlFleet(tools), fake, fake, backgroundScope, canWrite = true)
        vm.refresh().join(); runCurrent()
        assertEquals(0, fake.handoffReads)
        assertEquals(emptyList(), vm.state.value.handoffs)
    }

    @Test
    fun each_kind_of_handoff_reads_as_a_chip() {
        val ended = handoffChip(ControlHandoff(id = 1, kind = "session", sessionId = 9, preview = "Fix CI"), emptyList())
        assertEquals(HandoffChip(1, "Sent to Fix CI · ended", null), ended)
        val mission = handoffChip(ControlHandoff(id = 2, kind = "mission", missionId = 4, missionName = "Release", missionState = "active"), emptyList())
        assertEquals(HandoffChip(2, "Mission Release", "working"), mission)
        val task = handoffChip(ControlHandoff(id = 3, kind = "task", item = HandoffItem(7, "Write docs", "done")), emptyList())
        assertEquals(HandoffChip(3, "Task Write docs", "done"), task)
        val tree = handoffChip(
            ControlHandoff(
                id = 4,
                kind = "tree",
                item = HandoffItem(1, "Ship 2.0", "todo"),
                items = listOf(HandoffItem(2, "a", "todo", "proposed"), HandoffItem(3, "b", "todo", "accepted")),
            ),
            emptyList(),
        )
        assertEquals("Proposed 2 subtasks under Ship 2.0 · 1 to decide on the desktop", tree.label)
        assertEquals("waiting", tree.state)
        assertEquals("failed", handoffSessionState(SessionRow(id = 1, claudeStatus = "working", stuckKind = "oom")))
    }

    /** Review wave 24 (w24-5): the desktop's "pre-approved" / "approved" chip. */
    @Test
    fun a_session_handoff_says_how_it_was_let_through() {
        val row = SessionRow(id = 9, friendlyName = "Fix CI", claudeStatus = "working")
        val pre = handoffChip(ControlHandoff(id = 1, kind = "session", sessionId = 9, approval = "pre_approved"), listOf(row))
        assertEquals("Sent to Fix CI · pre-approved", pre.label)
        val person = handoffChip(ControlHandoff(id = 2, kind = "session", sessionId = 9, approval = "person"), listOf(row))
        assertEquals("Sent to Fix CI · approved", person.label)
        val none = handoffChip(ControlHandoff(id = 3, kind = "session", sessionId = 9), listOf(row))
        assertEquals("Sent to Fix CI", none.label)
    }

    @Test
    fun the_newest_three_show_oldest_first() {
        val hs = (5L downTo 1L).map { ControlHandoff(id = it, kind = "task", item = HandoffItem(it, "t$it", "todo")) }
        assertEquals(listOf(3L, 4L, 5L), handoffChips(hs, emptyList()).map { it.id })
    }

    @Test
    fun two_handoffs_to_one_session_are_one_chip_the_newest() {
        val row = SessionRow(id = 9, friendlyName = "STA3-3", claudeStatus = "idle")
        val hs = listOf(
            ControlHandoff(id = 4, kind = "session", sessionId = 9),
            ControlHandoff(id = 3, kind = "session", sessionId = 9),
            ControlHandoff(id = 2, kind = "task", item = HandoffItem(2, "t2", "todo")),
            ControlHandoff(id = 1, kind = "session", sessionId = 7),
        )
        // The repeat does not take a slot: the three are still three different things.
        assertEquals(listOf(1L, 2L, 4L), handoffChips(hs, listOf(row)).map { it.id })
    }

    /** Review w08-5: the row counts every session handed off it read, not the three an inline row draws. */
    @Test
    fun more_than_three_handed_off_are_counted_and_a_fourth_waiting_one_turns_the_chip_amber() {
        val rows = (1L..8L).map { SessionRow(id = it, friendlyName = "s$it", claudeStatus = if (it == 1L) "blocked" else "working") }
        // Newest first, as the hub answers; session 1 (the oldest) waits on a person.
        val hs = (8L downTo 1L).map { ControlHandoff(id = it, kind = "session", sessionId = it) }
        val chips = handoffChips(hs, rows, limit = ControlViewModel.HANDOFFS_SHOWN)
        assertEquals(8, chips.size)
        val handed = activityCounts(0, chips, plan = false, threads = emptyList()).single()
        assertEquals("↗ 8 handed off", handed.label)
        assertTrue(handed.attention, "the waiting fourth-or-later one counts")
        assertEquals(3, handoffChips(hs, rows).size, "the inline cut stays three")
    }

    @Test
    fun the_activity_row_counts_only_what_there_is() {
        assertEquals(emptyList(), activityCounts(0, emptyList(), plan = false, threads = emptyList()))
        val chips = listOf(HandoffChip(1, "Sent to api", "working", 3), HandoffChip(2, "Sent to web", "waiting", 4))
        val counts = activityCounts(56, chips, plan = false, threads = emptyList())
        assertEquals(listOf("Needs you · 56", "↗ 2 handed off"), counts.map { it.label })
        assertTrue(counts.all { it.attention })
        assertFalse(activityCounts(0, chips.take(1), plan = false, threads = emptyList()).single().attention)
        assertEquals("↗ Plan", activityCounts(0, emptyList(), plan = true, threads = emptyList()).single().label)
    }

    @Test
    fun each_blocked_state_says_what_to_do() {
        assertTrue("Wake" in controlBlockedLine(null, null))
        assertTrue("Control panel" in controlBlockedLine("token_revoked", null))
        assertTrue("(pine)" in controlBlockedLine("host_down", "pine"))
        assertTrue("comes back when the host does" in controlBlockedLine("host_down", "pine"))
        assertTrue("Move it to oak" in controlBlockedLine("host_down", "pine", "oak"))
        // The hub's own word is not a sentence: it stays off the screen (r13).
        assertFalse("odd" in controlBlockedLine("odd", null))
        assertEquals("Control cannot take a message right now.", controlBlockedLine("odd", null))
    }
}

private fun field(name: String, type: String = "text", required: Boolean = true) =
    ReplyField(name, type, name.replaceFirstChar { it.uppercase() }, null, required, null, null, null, emptyList(), null, null, false)

private fun step(title: String, vararg fields: ReplyField) = ReplyStep(title, null, null, fields.toList())

class OrbitChatFormTest {

    @Test
    fun one_step_is_inline_short_steps_a_sheet_and_long_or_secret_forms_the_whole_screen() {
        assertEquals(FormSize.Inline, formSize(ReplyForm("A", null, null, listOf(step("One", field("a"))))))
        assertEquals(
            FormSize.Sheet,
            formSize(ReplyForm("A", null, null, listOf(step("One", field("a")), step("Two", field("b"), field("c"))))),
        )
        assertEquals(
            FormSize.Full,
            formSize(ReplyForm("A", null, null, (1..4).map { step("S$it", field("f$it")) })),
        )
        assertEquals(
            FormSize.Full,
            formSize(ReplyForm("A", null, null, listOf(step("One", field("token", type = "secret"))))),
        )
    }

    @Test
    fun the_forward_button_names_what_is_missing_until_the_last_step_sends() {
        val name = field("name")
        assertEquals(name, firstMissing(listOf(name), emptyMap()))
        assertNull(firstMissing(listOf(name), mapOf("name" to JsonPrimitive("api"))))
        assertEquals("Fill in Name", pageButton(name, last = false, submit = null))
        assertEquals("Next", pageButton(null, last = false, submit = "Deploy"))
        assertEquals("Deploy", pageButton(null, last = true, submit = "Deploy"))
        assertEquals("Send answers", pageButton(null, last = true, submit = null))
    }

    @Test
    fun a_refused_answer_goes_back_to_its_page() {
        val form = ReplyForm("A", null, null, listOf(step("One", field("a")), step("Two", field("b"))))
        val pages = formPages(form, emptyMap())
        assertEquals(2, pages.size)
        assertEquals(1, pageOfProblem(pages, listOf(FieldProblem("b", "too long"))))
        assertNull(pageOfProblem(pages, listOf(FieldProblem("zzz", "unknown"))))
    }

    @Test
    fun a_decided_form_folds_to_one_line() {
        val f = FormView(formId = "f", title = "Deploy")
        assertEquals("✓ Deploy · answered by Martin", formOutcomeLine(f.copy(state = "answered", answeredBy = "Martin")))
        assertEquals("✕ Deploy · declined", formOutcomeLine(f.copy(state = "declined")))
        assertEquals("◷ Deploy · expired", formOutcomeLine(f.copy(state = "expired")))
        assertEquals("✕ Deploy · withdrawn by the agent", formOutcomeLine(f.copy(state = "cancelled")))
    }

    /** MobileControl: "Watching CI on #476 and #477", the Atom's line, from the handed-on sessions' PRs. */
    @Test
    fun control_watches_ci_on_the_prs_of_the_sessions_it_handed_work_to() {
        val handoffs = listOf(
            ControlHandoff(id = 1, kind = "session", sessionId = 5),
            ControlHandoff(id = 2, kind = "session", sessionId = 6),
            ControlHandoff(id = 3, kind = "session", sessionId = 7),
            ControlHandoff(id = 4, kind = "mission", missionId = 2),
        )
        val rows = listOf(
            SessionRow(id = 5, prUrl = "https://github.com/o/r/pull/477", ciStatus = "pending"),
            SessionRow(id = 6, prUrl = "https://github.com/o/r/pull/476", ciStatus = "pending"),
            SessionRow(id = 7, prUrl = "https://github.com/o/r/pull/478", ciStatus = "passing"),
            SessionRow(id = 8, prUrl = "https://github.com/o/r/pull/479", ciStatus = "pending"),
        )
        assertEquals("Watching CI on #476 and #477", watchingCiLine(handoffs, rows))
        assertEquals("Watching CI on #477", watchingCiLine(handoffs.take(1), rows))
        val three = rows + SessionRow(id = 9, prUrl = "https://github.com/o/r/pull/12", ciStatus = "pending")
        assertEquals("Watching CI on #12, #476 and #477", watchingCiLine(handoffs + ControlHandoff(id = 5, kind = "session", sessionId = 9), three))
        assertNull(watchingCiLine(handoffs, rows.map { it.copy(ciStatus = "passing") }), "nothing runs: no watch")
        assertNull(watchingCiLine(emptyList(), rows), "a session Control did not hand work to is not its watch")
    }

    /** MobileSessionsTools: Today opens from a Control answer ("what did I ship today?"). */
    @Test
    fun a_question_about_the_day_offers_today() {
        assertTrue(asksAboutToday("what did I ship today?"))
        assertTrue(asksAboutToday("What got merged this morning"))
        assertTrue(asksAboutToday("Give me a recap of today"))
        assertFalse(asksAboutToday("Run the tests today"), "a plan for today is not a recap")
        assertFalse(asksAboutToday("what did I ship yesterday?"))
        assertFalse(asksAboutToday(null))
        assertFalse(asksAboutToday("  "))
    }
}
