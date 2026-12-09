package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.BuiltInAgentActions
import dev.claudefleet.mobile.data.ConnectionStatus
import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.model.AgentAction
import dev.claudefleet.mobile.model.ActionAbout
import dev.claudefleet.mobile.model.AgentJob
import dev.claudefleet.mobile.model.AgentRule
import dev.claudefleet.mobile.model.AgentRunForm
import dev.claudefleet.mobile.model.AgentRunStarted
import dev.claudefleet.mobile.model.AgentsStatus
import dev.claudefleet.mobile.model.HostRow
import dev.claudefleet.mobile.model.ProjectRow
import dev.claudefleet.mobile.model.SELF_DEBUG
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.agentRunArgs
import dev.claudefleet.mobile.model.agentActionTitle
import dev.claudefleet.mobile.model.actionOrigin
import dev.claudefleet.mobile.model.groupAgentActions
import dev.claudefleet.mobile.model.ruleAgentName
import dev.claudefleet.mobile.model.ruleLine
import dev.claudefleet.mobile.net.HubCapabilities
import dev.claudefleet.mobile.net.HubError
import dev.claudefleet.mobile.net.json
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class AgentsFleet(caps: HubCapabilities) : FleetState {
    override val sessions = MutableStateFlow(emptyList<SessionRow>())
    override val hosts = MutableStateFlow(listOf(HostRow(alias = "pine", reachable = true)))
    override val projects = MutableStateFlow(emptyList<ProjectRow>())
    override val status = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Connected("0.9.3"))
    override val hubVersion = MutableStateFlow<String?>("0.9.3")
    override val clockSkewSeconds = MutableStateFlow(0L)
    override val sessionChanges = MutableSharedFlow<Long>(extraBufferCapacity = 16)
    override val capabilities = MutableStateFlow(caps)
    override suspend fun refresh() = Unit
}

private const val REVIEW = """{"repo":"o/r","number":4,"event":"REQUEST_CHANGES","body":"x","comments":[{},{}]}"""

private fun action(id: Long = 7, payload: String = REVIEW) = AgentAction(id = id, jobId = 1, kind = "post_review", payload = payload)

private class FakeAgents(
    var pending: List<AgentAction> = listOf(action()),
    var refuse: Throwable? = null,
) : BuiltInAgentActions {
    val calls = mutableListOf<String>()

    override suspend fun status(): AgentsStatus {
        calls += "status"
        refuse?.let { throw it }
        return AgentsStatus(pending)
    }

    override suspend fun decide(id: Long, approve: Boolean): AgentAction {
        calls += "decide $id $approve"
        refuse?.let { throw it }
        pending = pending.filterNot { it.id == id }
        return action(id).copy(state = if (approve) "approved" else "rejected")
    }
    override suspend fun revoke(id: Long) {
        calls += "revoke $id"
        refuse?.let { throw it }
    }

    override suspend fun run(id: Long, form: AgentRunForm): AgentRunStarted {
        calls += "run $id ${form.request}"
        refuse?.let { throw it }
        return AgentRunStarted(id, "r$id:manual:1:abcd")
    }
}

private val withAgents = HubCapabilities(tools = setOf(AgentActionsViewModel.TOOL))

class AgentActionsTest {
    /** 2026-11-06: seven identical "Call jira.jira_update_issue" rows. One agent's repeats fold into one card that names each issue. */
    @Test
    fun one_agents_repeats_fold_into_one_card_that_names_each_item() = runTest {
        val s = json.decodeFromString(
            AgentsStatus.serializer(),
            """{"rules":[],"jobs":[],
               "pending":[{"id":3,"kind":"mcp_call","payload":"{\"binding\":\"jira\",\"tool\":\"jira_update_issue\"}","created_at":30},
                          {"id":2,"kind":"kb_learn","payload":"{}","created_at":20},
                          {"id":1,"kind":"mcp_call","payload":"{\"binding\":\"jira\",\"tool\":\"jira_update_issue\"}","created_at":10}],
               "pending_about":[
                 {"id":3,"rule_id":4,"from":"jira-triage · PD board","subject":"a scheduled run",
                  "title":"Jira: update issue PD-2 (status)","what":"Jira: update issue","group":"4:mcp_call:jira_update_issue"},
                 {"id":1,"rule_id":4,"from":"jira-triage · PD board","subject":"a scheduled run",
                  "title":"Jira: update issue PD-1 (status)","what":"Jira: update issue","group":"4:mcp_call:jira_update_issue"}]}""",
        )
        val groups = groupAgentActions(s.pending, s.pendingAbout)
        assertEquals(listOf(listOf(3L, 1L), listOf(2L)), groups.map { g -> g.items.map { it.first.id } })
        assertEquals("Jira: update issue", groups[0].what)
        assertEquals("jira-triage · PD board", groups[0].from)
        assertEquals("Jira: update issue PD-2 (status)", agentActionTitle(groups[0].items[0].first, groups[0].items[0].second))
        assertEquals("jira-triage · PD board · on a scheduled run", actionOrigin(groups[0].items[0].second))
        assertEquals("on a scheduled run", actionOrigin(groups[0].items[0].second, withFrom = false))
        // An older hub: tool calls still fold by tool, the rest stay apart.
        assertEquals(listOf(2, 1), groupAgentActions(s.pending, emptyList()).map { it.items.size })

        // Approve all answers each, and the card leaves the Inbox.
        val agents = FakeAgents(pending = s.pending)
        val vm = AgentActionsViewModel(AgentsFleet(withAgents), agents, backgroundScope, canWrite = true)
        runCurrent()
        vm.refresh()?.join()
        runCurrent()
        vm.approveAll(groups[0])?.join()
        runCurrent()
        assertEquals(listOf("status", "decide 3 true", "decide 1 true", "status"), agents.calls, "and the list is read again (review w52-1)")
        assertEquals(listOf(2L), vm.state.value.pending.map { it.id })
        // No row of the group is left: said above the cards (review w52-2).
        assertEquals("Approved 2: they run within a minute.", vm.state.value.lastNotice)
    }

    @Test
    fun only_tool_calls_fold_and_a_partial_approve_all_is_said_under_what_is_left() = runTest {
        // Agents review 3: two reviews on two PRs shared the hub's `2:post_review:`
        // key and one "Approve all 2". 11: the notice went to a row no longer shown.
        val reviews = listOf(action(5), action(4, REVIEW.replace("\"number\":4", "\"number\":5")))
        val about = reviews.map { ActionAbout(id = it.id, what = "post review", group = "2:post_review:") }
        assertEquals(listOf(1, 1), groupAgentActions(reviews, about).map { it.items.size })

        val calls = listOf(
            AgentAction(id = 9, kind = "mcp_call", payload = "{}"),
            AgentAction(id = 8, kind = "mcp_call", payload = "{}"),
        )
        val group = groupAgentActions(calls, calls.map { ActionAbout(id = it.id, group = "4:jira.jira_update_issue") }).single()
        val fake = FakeAgents(pending = calls)
        val agents = object : BuiltInAgentActions by fake {
            override suspend fun decide(id: Long, approve: Boolean): AgentAction =
                if (id == 9L) {
                    fake.pending = fake.pending.filterNot { it.id == 9L }
                    AgentAction(id = 9, kind = "mcp_call", state = "approved")
                } else {
                    throw HubError.Tool("E_SSH_TIMEOUT", "timed out")
                }
        }
        val vm = AgentActionsViewModel(AgentsFleet(withAgents), agents, backgroundScope, canWrite = true)
        runCurrent()
        vm.refresh()?.join()
        runCurrent()
        vm.approveAll(group)?.join()
        runCurrent()
        assertEquals(listOf(8L), vm.state.value.pending.map { it.id })
        assertTrue(vm.state.value.notices[8L].orEmpty().startsWith("Approved 1"), "said under the row still shown")
    }

    @Test
    fun an_action_says_what_it_will_post() {
        assertEquals("Post a review on o/r#4: request changes, 2 comments", agentActionTitle(action()))
        assertEquals(
            "Post a review on o/r#4: approve, 1 comment",
            agentActionTitle(action(payload = """{"repo":"o/r","number":4,"event":"APPROVE","comments":[{}]}""")),
        )
        assertEquals("jira comment", agentActionTitle(AgentAction(id = 1, kind = "jira_comment", payload = "not json")))
        assertEquals(
            "Label o/r#4: +core −lgtm",
            agentActionTitle(AgentAction(id = 1, kind = "pr_labels", payload = """{"repo":"o/r","number":4,"add":["core"],"remove":["lgtm"]}""")),
        )
        assertEquals(
            "Answer the test debate on o/r#4: hold",
            agentActionTitle(AgentAction(id = 1, kind = "debate_reply", payload = """{"repo":"o/r","number":4,"decision":"hold"}""")),
        )
        assertEquals("Describe o/r#4", agentActionTitle(AgentAction(id = 1, kind = "pr_description", payload = """{"repo":"o/r","number":4}""")))
        assertEquals("Teach the support KB: errors/a.yaml", agentActionTitle(AgentAction(id = 1, kind = "kb_learn", payload = """{"path":"errors/a.yaml"}""")))
        assertEquals(
            "File a bug in PD for a logged error: x",
            agentActionTitle(AgentAction(id = 1, kind = "jira_create_bug", payload = """{"project":"PD","source_key":null,"summary":"x"}""")),
        )
        assertEquals("Comment on L2S-7", agentActionTitle(AgentAction(id = 1, kind = "jira_comment", payload = """{"key":"L2S-7"}""")))
        assertEquals(
            "File a bug in PD for L2S-7: [pay] NPE",
            agentActionTitle(
                AgentAction(id = 1, kind = "jira_create_bug", payload = """{"project":"PD","source_key":"L2S-7","summary":"[pay] NPE"}"""),
            ),
        )
        assertEquals(
            "Link PD-4 to L2S-7 (causes)",
            agentActionTitle(
                AgentAction(id = 1, kind = "jira_link", payload = """{"bug_key":"PD-4","source_key":"L2S-7","link_type":"Causes"}"""),
            ),
        )
        // The hub's row decodes, its extra fields ignored.
        val row = json.decodeFromString(
            AgentsStatus.serializer(),
            """{"rules":[],"jobs":[],"pending":[{"id":3,"job_id":9,"kind":"post_review","payload":"{}","state":"pending",
               "decided_by":null,"decided_at":null,"executed_at":null,"error":null,"created_at":100}]}""",
        )
        assertEquals(listOf(3L to 100L), row.pending.map { it.id to it.createdAt })
    }

    @Test
    fun a_fleet_agents_action_and_rule_say_what_they_are() {
        fun title(kind: String, payload: String) = agentActionTitle(AgentAction(id = 1, kind = kind, payload = payload))
        assertEquals("Comment on L2S-7", title("tracker_comment", """{"key":"L2S-7"}"""))
        assertEquals(
            "File a bug in BUG for L2S-7: Key expired",
            title("tracker_issue", """{"project":"BUG","issue_type":"Bug","summary":"Key expired","link":{"to":"L2S-7"}}"""),
        )
        assertEquals("Link BUG-9 to L2S-7 (causes)", title("tracker_link", """{"from":"BUG-9","to":"L2S-7","link_type":"Causes"}"""))
        assertEquals("Remember NPE in memory", title("record", """{"store":"memory","key":"NPE"}"""))
        assertEquals("Call kb.add_known_error", title("mcp_call", """{"binding":"kb","tool":"add_known_error"}"""))
        assertEquals("Comment on o/r#4", title("pr_comment", """{"repo":"o/r","number":4}"""))
        assertEquals(
            "Review o/r#4: request changes, 1 line comment",
            title("pr_review", """{"repo":"o/r","number":4,"event":"REQUEST_CHANGES","findings":[{"path":"a","line":1,"body":"y"}]}"""),
        )
        assertEquals(
            "Reply in a review thread on o/r#4 and resolve it",
            title("pr_reply", """{"repo":"o/r","number":4,"root_id":7,"resolve":true}"""),
        )
        assertEquals("Create a task: Flaky reconnect (2 steps)", title("work_task", """{"title":"Flaky reconnect","steps":["a","b"]}"""))
        assertEquals("Start a session on o/r (htz): Fix backoff", title("fix_session", """{"project":"o/r","host":"htz","title":"Fix backoff"}"""))
        assertEquals("Change hub.probe_secs from 30 to 60", title("setting", """{"key":"hub.probe_secs","value":"60","was":"30"}"""))
        assertEquals("Recover fed-v2 on htz", title("session_recover", """{"session":"fed-v2","host":"htz"}"""))
        val s = json.decodeFromString(
            AgentsStatus.serializer(),
            """{"rules":[{"id":12,"agent":"fleet","scope":"l2-prod","level":"propose","host_alias":"mercury",
               "project_id":null,"config":"{}","granted_by":"x","granted_at":1,"expires_at":null,
               "definition":"l2-support","bindings":"[]","active":true,
               "budget_micros":25000000,"spent_today_micros":3204999},
              {"id":3,"agent":"review","scope":"gh:o/r","level":"watch","host_alias":"box","active":false}],
              "jobs":[],"pending":[]}""",
        )
        assertEquals(listOf("l2-support", "PR reviewer"), s.rules.map { ruleAgentName(it) })
        assertEquals(
            listOf("l2-prod at propose on mercury · $3.20 of $25.00 today", "gh:o/r at watch on box (expired)"),
            s.rules.map { ruleLine(it) },
        )
    }

    @Test
    fun a_rule_is_revoked_and_leaves_the_list() = runTest {
        val rule = AgentRule(id = 12, agent = "fleet", scope = "l2-prod", level = "watch", hostAlias = "m", definition = "l2-support")
        val agents = object : BuiltInAgentActions by FakeAgents() {
            val calls = mutableListOf<String>()
            override suspend fun status() = AgentsStatus(rules = listOf(rule))
            override suspend fun revoke(id: Long) {
                calls += "revoke $id"
            }
        }
        val vm = AgentActionsViewModel(AgentsFleet(withAgents), agents, backgroundScope, canWrite = true)
        runCurrent()
        vm.refresh()?.join()
        runCurrent()
        assertEquals(listOf(rule), vm.state.value.rules)
        vm.revoke(rule)?.join()
        runCurrent()
        assertEquals(listOf("revoke 12"), agents.calls)
        assertEquals(emptyList(), vm.state.value.rules)
        assertEquals("l2-prod revoked.", vm.state.value.ruleNotice)
    }

    /** Review w08-10: another definition's run promises the Inbox, not the self-debug card. */
    @Test
    fun run_of_another_definition_says_its_proposals_reach_the_inbox() = runTest {
        val l2 = AgentRule(id = 12, agent = "fleet", scope = "l2-prod", level = "propose", hostAlias = "m", definition = "l2-support")
        val agents = object : BuiltInAgentActions by FakeAgents() {
            override suspend fun status() = AgentsStatus(rules = listOf(l2))
            override suspend fun run(id: Long, form: AgentRunForm): AgentRunStarted = AgentRunStarted(id, "r12:manual:1:abcd")
        }
        val vm = AgentActionsViewModel(AgentsFleet(withAgents), agents, backgroundScope, canWrite = true)
        runCurrent()
        vm.refresh()?.join()
        runCurrent()
        vm.run(l2, AgentRunForm(request = "look", minutes = 60))?.join()
        runCurrent()
        assertEquals("l2-support queued. What it proposes reaches the Inbox when it is done.", vm.state.value.ruleNotice)
    }

    @Test
    fun run_starts_a_manual_fleet_agent_and_the_card_follows_its_job() = runTest {
        val selfDebug = AgentRule(id = 4, agent = "fleet", scope = "me", level = "watch", hostAlias = "m", definition = SELF_DEBUG)
        val review = AgentRule(id = 3, agent = "review", scope = "gh:o/r", level = "watch", hostAlias = "m")
        var jobs = emptyList<AgentJob>()
        val agents = object : BuiltInAgentActions by FakeAgents() {
            val calls = mutableListOf<String>()
            override suspend fun status() = AgentsStatus(rules = listOf(selfDebug, review), jobs = jobs)
            override suspend fun run(id: Long, form: AgentRunForm): AgentRunStarted {
                calls += "run $id ${agentRunArgs(id, form)}"
                return AgentRunStarted(id, "r4:manual:9:abcd")
            }
        }
        val vm = AgentActionsViewModel(AgentsFleet(withAgents), agents, backgroundScope, canWrite = true)
        runCurrent()
        vm.refresh()?.join()
        runCurrent()
        assertTrue(vm.state.value.canRun)
        assertNull(vm.state.value.selfDebug)
        // A built-in agent has no Run….
        assertNull(vm.run(review, AgentRunForm()))

        jobs = listOf(AgentJob(id = 1, ruleId = 4, dedupKey = "r4:manual:9:abcd", state = "pending"))
        vm.run(selfDebug, AgentRunForm(request = "why", minutes = 60))?.join()
        runCurrent()
        assertEquals(listOf("""run 4 {"action":"run","id":4,"request":"why","run_scope":{"minutes":60}}"""), agents.calls)
        assertEquals("pending", vm.state.value.selfDebug?.job?.state)
        assertNull(vm.state.value.selfDebug?.report)
        assertEquals("self-debug queued. Its findings show here when it is done.", vm.state.value.ruleNotice)

        jobs = listOf(
            AgentJob(
                id = 1, ruleId = 4, dedupKey = "r4:manual:9:abcd", state = "done",
                result = """{"answer":{"summary":"ok","healthy":true,"findings":[{"title":"a","severity":"info"},{"title":"b","severity":"high"}]}}""",
            ),
        )
        vm.refresh()?.join()
        runCurrent()
        assertEquals(listOf("b", "a"), vm.state.value.selfDebug?.report?.findings?.map { it.title })
    }

    @Test
    fun a_readonly_pairing_or_an_older_hub_has_no_run() = runTest {
        val readonly = AgentActionsViewModel(AgentsFleet(withAgents), FakeAgents(), backgroundScope, canWrite = false)
        val older = AgentActionsViewModel(
            AgentsFleet(HubCapabilities(tools = setOf(AgentActionsViewModel.TOOL), actions = mapOf(AgentActionsViewModel.TOOL to setOf("status", "approve", "reject", "revoke")))),
            FakeAgents(),
            backgroundScope,
            canWrite = true,
        )
        runCurrent()
        assertFalse(readonly.state.value.canRun)
        assertFalse(older.state.value.canRun)
        assertTrue(older.state.value.canAnswer)
    }

    @Test
    fun a_hub_without_the_tool_shows_nothing_and_asks_nothing() = runTest {
        val agents = FakeAgents()
        val vm = AgentActionsViewModel(AgentsFleet(HubCapabilities(tools = setOf("work"))), agents, backgroundScope, canWrite = true)
        runCurrent()
        assertFalse(vm.state.value.available)
        assertNull(vm.refresh())
        assertTrue(agents.calls.isEmpty())
    }

    /** Review w52-3: what an action posts is readable before Approve. */
    @Test
    fun an_actions_body_is_what_it_will_post() {
        assertEquals("x", dev.claudefleet.mobile.model.actionBody(action()))
        assertNull(dev.claudefleet.mobile.model.actionBody(action(payload = "{}")))
        assertNull(dev.claudefleet.mobile.model.actionBody(action(payload = "not json")))
    }

    @Test
    fun approve_answers_and_takes_the_row_out() = runTest {
        val agents = FakeAgents()
        val vm = AgentActionsViewModel(AgentsFleet(withAgents), agents, backgroundScope, canWrite = true)
        runCurrent()
        vm.refresh()
        runCurrent()
        assertEquals(listOf(7L), vm.state.value.pending.map { it.id })
        assertTrue(vm.state.value.canAnswer)
        vm.approve(action())
        runCurrent()
        assertEquals(listOf("status", "decide 7 true", "status"), agents.calls)
        assertTrue(vm.state.value.pending.isEmpty())
        assertEquals("Approved: it runs within a minute.", vm.state.value.lastNotice)
    }

    /** Reviews w52-1, w52-4: answered on another device, the card goes and says so; Pause all is named. */
    @Test
    fun an_action_answered_elsewhere_leaves_and_pause_all_is_named() = runTest {
        val agents = FakeAgents(pending = listOf(action(7), action(8)))
        val vm = AgentActionsViewModel(AgentsFleet(withAgents), agents, backgroundScope, canWrite = true)
        runCurrent()
        vm.refresh()
        runCurrent()
        agents.refuse = HubError.Tool("E_INVALID_STATE", "action 7 is already approved")
        vm.approve(action(7))
        runCurrent()
        assertEquals(listOf(8L), vm.state.value.pending.map { it.id })
        // No device is named: it may be this phone's own answer, lost on the way back (review w98-4).
        assertEquals("Already approved.", vm.state.value.lastNotice)
        assertNull(vm.state.value.notices[7L])
        agents.refuse = null
        vm.approve(action(8), paused = true)
        runCurrent()
        assertEquals("Approved: it runs when automation resumes (Pause all is on).", vm.state.value.lastNotice)
    }

    /** Review w98-4: an action the hub expired leaves saying nothing ran, not that someone answered it. */
    @Test
    fun an_expired_action_leaves_saying_nothing_ran() = runTest {
        val agents = FakeAgents(pending = listOf(action(7), action(8)))
        val vm = AgentActionsViewModel(AgentsFleet(withAgents), agents, backgroundScope, canWrite = true)
        runCurrent()
        vm.refresh()
        runCurrent()
        agents.refuse = HubError.Tool("E_INVALID_STATE", "action 7 is already expired")
        vm.approve(action(7))
        runCurrent()
        assertEquals(listOf(8L), vm.state.value.pending.map { it.id })
        assertEquals("This action expired; nothing ran.", vm.state.value.lastNotice)
        agents.refuse = HubError.Tool("E_NOTFOUND", "no action 8")
        vm.reject(action(8))
        runCurrent()
        assertEquals("It is gone.", vm.state.value.lastNotice)
    }

    @Test
    fun a_readonly_pairing_reads_but_never_answers() = runTest {
        val agents = FakeAgents()
        val vm = AgentActionsViewModel(AgentsFleet(withAgents), agents, backgroundScope, canWrite = false)
        runCurrent()
        vm.refresh()
        runCurrent()
        assertEquals(1, vm.state.value.pending.size)
        assertFalse(vm.state.value.canAnswer)
        assertNull(vm.reject(action()))
        assertEquals(listOf("status"), agents.calls)
    }

    @Test
    fun a_device_the_hub_refuses_stops_asking() = runTest {
        val agents = FakeAgents(refuse = HubError.Tool("E_FORBIDDEN", "not the owner's device"))
        val vm = AgentActionsViewModel(AgentsFleet(withAgents), agents, backgroundScope, canWrite = true)
        runCurrent()
        vm.refresh()
        runCurrent()
        assertFalse(vm.state.value.available)
        assertNull(vm.refresh())
        assertEquals(listOf("status"), agents.calls)
    }
}
