package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.BuiltInAgentActions
import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.model.ActionAbout
import dev.claudefleet.mobile.model.AgentAction
import dev.claudefleet.mobile.model.AgentActionGroup
import dev.claudefleet.mobile.model.AgentJob
import dev.claudefleet.mobile.model.AgentRule
import dev.claudefleet.mobile.model.AgentRunForm
import dev.claudefleet.mobile.model.SELF_DEBUG
import dev.claudefleet.mobile.model.SelfDebugReport
import dev.claudefleet.mobile.model.groupAgentActions
import dev.claudefleet.mobile.model.ruleAgentName
import dev.claudefleet.mobile.model.ruleRunnable
import dev.claudefleet.mobile.model.selfDebugJob
import dev.claudefleet.mobile.model.selfDebugReport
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

/*
 * The agents' actions in the Inbox (claude-fleet agents design step 5): the
 * reviews the PR reviewer waits on a person to post, each with Approve and
 * Reject. The hub serves `agents` only to the owner's own device, and only a
 * trusted full one may answer; a hub without the tool (or one that refuses
 * this device) shows nothing.
 */

data class AgentActionsUiState(
    /** The hub serves `agents` to this device. */
    val available: Boolean = false,
    /** This device may approve or reject (a write token; the hub still checks trust). */
    val canAnswer: Boolean = false,
    val pending: List<AgentAction> = emptyList(),
    /** [pending] as Inbox cards: one agent's repeats of the same write fold into one. */
    val groups: List<AgentActionGroup> = emptyList(),
    /** The standing rules: built-in agents' and fleet agents' instances (Automation › Agents). */
    val rules: List<AgentRule> = emptyList(),
    /** Actions with a press on the wire. */
    val busy: Set<Long> = emptySet(),
    /** What the last press did, in words, by action. */
    val notices: Map<Long, String> = emptyMap(),
    /**
     * What the last press did when its card is gone (an approve takes the
     * row away): drawn once above the cards, not under a row no one sees
     * (review w52-2). Null when nothing to say.
     */
    val lastNotice: String? = null,
    /** What the last Revoke or Run… did, in words. */
    val ruleNotice: String? = null,
    /** This device may start a manual fleet agent (`agents { action: run }`). */
    val canRun: Boolean = false,
    /** Rules with a Run… on the wire. */
    val running: Set<Long> = emptySet(),
    /** The self debug agent's run the findings card shows, if any. */
    val selfDebug: SelfDebugView? = null,
)

/** A self debug job and, once it is done, what it found. */
data class SelfDebugView(val job: AgentJob, val report: SelfDebugReport?)

class AgentActionsViewModel(
    private val fleet: FleetState,
    private val actions: BuiltInAgentActions,
    private val scope: CoroutineScope,
    private val canWrite: Boolean,
) {
    private data class Local(
        val pending: List<AgentAction> = emptyList(),
        val about: List<ActionAbout> = emptyList(),
        val rules: List<AgentRule> = emptyList(),
        val jobs: List<AgentJob> = emptyList(),
        /** The job key of the last Run… started here, which the findings card follows. */
        val lastRun: String? = null,
        val running: Set<Long> = emptySet(),
        val ruleNotice: String? = null,
        val busy: Set<Long> = emptySet(),
        val lastNotice: String? = null,
        val notices: Map<Long, String> = emptyMap(),
        /** The hub refused this device the tool: stop asking this connection. */
        val refused: Boolean = false,
    )

    private val local = MutableStateFlow(Local())

    val state: StateFlow<AgentActionsUiState> = combine(local, fleet.capabilities) { l, caps ->
        val available = caps.has(TOOL, "status") && !l.refused
        val job = if (available) selfDebugJob(l.rules, l.jobs, l.lastRun) else null
        AgentActionsUiState(
            available = available,
            canAnswer = available && canWrite && caps.has(TOOL, "approve"),
            pending = if (available) l.pending else emptyList(),
            groups = if (available) groupAgentActions(l.pending, l.about) else emptyList(),
            rules = if (available) l.rules else emptyList(),
            busy = l.busy,
            notices = l.notices,
            lastNotice = l.lastNotice,
            ruleNotice = l.ruleNotice,
            canRun = available && canWrite && caps.has(TOOL, "run"),
            running = l.running,
            selfDebug = job?.let { SelfDebugView(it, selfDebugReport(it.result)) },
        )
    }.stateIn(scope, SharingStarted.Eagerly, AgentActionsUiState())

    /** Read the waiting actions again (the Inbox does on show). */
    fun refresh(): Job? {
        if (!state.value.available) return null
        return scope.launch {
            try {
                val s = actions.status()
                local.update { it.copy(pending = s.pending, about = s.pendingAbout, rules = s.rules, jobs = s.jobs) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: HubError.Tool) {
                if (e.code == "E_FORBIDDEN") local.update { it.copy(refused = true, pending = emptyList()) }
            } catch (_: Throwable) {
                // Keep the last list: a dropped connection is not "nothing waits".
            }
        }
    }

    /** End a rule (a fleet agent's instance); the list drops it. */
    fun revoke(r: AgentRule): Job? {
        if (!state.value.canAnswer) return null
        return scope.launch {
            val notice = try {
                actions.revoke(r.id)
                local.update { l -> l.copy(rules = l.rules.filterNot { it.id == r.id }) }
                "${r.scope} revoked."
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                friendly(t).line()
            }
            local.update { it.copy(ruleNotice = notice) }
        }
    }

    /**
     * Start a manual fleet agent's instance now with [form]'s focus; the
     * findings card then follows the job it queued. The hub refuses an
     * instance that finds its own work, and the refusal is the notice.
     */
    fun run(r: AgentRule, form: AgentRunForm): Job? {
        val s = state.value
        if (!s.canRun || !ruleRunnable(r) || r.id in s.running) return null
        local.update { it.copy(running = it.running + r.id, ruleNotice = null) }
        return scope.launch {
            val notice = try {
                val started = actions.run(r.id, form)
                local.update { it.copy(lastRun = started.job.ifBlank { it.lastRun }) }
                // The findings card follows self debug runs only; another
                // definition's proposals go to the Inbox (review w08-10).
                if (r.definition == SELF_DEBUG) {
                    "${ruleAgentName(r)} queued. Its findings show here when it is done."
                } else {
                    "${ruleAgentName(r)} queued. What it proposes reaches the Inbox when it is done."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                friendly(t).line()
            }
            local.update { it.copy(running = it.running - r.id, ruleNotice = notice) }
            refresh()
        }
    }

    /** [paused]: Pause all is on, so nothing runs until it is off (review w52-4). */
    fun approve(a: AgentAction, paused: Boolean = false): Job? = answer(a, true, paused)

    /** Approve every action of [g], one after another. */
    fun approveAll(g: AgentActionGroup, paused: Boolean = false): Job? = answerAll(g, true, paused)

    /** Reject every action of [g]. */
    fun rejectAll(g: AgentActionGroup): Job? = answerAll(g, false)

    private fun answerAll(g: AgentActionGroup, approve: Boolean, paused: Boolean = false): Job? {
        val s = state.value
        val ids = g.items.map { it.first.id }
        if (!s.canAnswer || ids.isEmpty() || ids.any { it in s.busy }) return null
        local.update { it.copy(busy = it.busy + ids, notices = it.notices - ids.toSet()) }
        return scope.launch {
            var done = 0
            var gone = 0
            val goneSaid = mutableSetOf<String>()
            var failure: String? = null
            for (id in ids) {
                try {
                    val d = actions.decide(id, approve)
                    done += 1
                    local.update { l -> l.copy(pending = l.pending.filterNot { it.id == d.id }) }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    val settled = settledAlready(t)
                    if (settled != null) {
                        gone += 1
                        goneSaid += settled
                        local.update { l -> l.copy(pending = l.pending.filterNot { it.id == id }) }
                    } else if (failure == null) {
                        failure = friendly(t).line()
                    }
                }
            }
            val said = when {
                done == 0 && gone > 0 && failure == null -> goneSaid.singleOrNull() ?: ALREADY_SETTLED
                done == 0 -> failure ?: "Nothing changed."
                approve -> "Approved $done: ${runsWhen(paused, done)}"
                else -> "Rejected $done."
            } + if (done > 0 && gone > 0) " $gone already answered or expired." else ""
            val notice = if (done > 0 && failure != null) "$said Some failed: $failure" else said
            // The notice stays under what is left of the group: the first item
            // still pending, else (all went) the first, which no row shows.
            local.update { l ->
                val left = l.pending.map { it.id }.toSet()
                val at = ids.firstOrNull { it in left }
                if (at != null) {
                    l.copy(busy = l.busy - ids.toSet(), notices = l.notices + (at to notice))
                } else {
                    // Every card went: say it above the list, where it can be read (review w52-2).
                    l.copy(busy = l.busy - ids.toSet(), lastNotice = notice)
                }
            }
            refresh()
        }
    }

    fun reject(a: AgentAction): Job? = answer(a, false)

    private fun answer(a: AgentAction, approve: Boolean, paused: Boolean = false): Job? {
        val s = state.value
        if (!s.canAnswer || a.id in s.busy) return null
        local.update { it.copy(busy = it.busy + a.id, notices = it.notices - a.id) }
        return scope.launch {
            var went = false
            val notice = try {
                val done = actions.decide(a.id, approve)
                local.update { l -> l.copy(pending = l.pending.filterNot { it.id == done.id }) }
                went = true
                if (approve) "Approved: ${runsWhen(paused, 1)}" else "Rejected."
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // No longer waiting: the card goes, and says why (reviews w52-1, w98-4).
                val settled = settledAlready(t)
                if (settled != null) {
                    local.update { l -> l.copy(pending = l.pending.filterNot { it.id == a.id }) }
                    went = true
                    settled
                } else {
                    friendly(t).line()
                }
            }
            local.update {
                if (went) it.copy(busy = it.busy - a.id, lastNotice = notice)
                else it.copy(busy = it.busy - a.id, notices = it.notices + (a.id to notice))
            }
            refresh()
        }
    }

    /** Put the list-level notice away. */
    fun dismissNotice() {
        local.update { it.copy(lastNotice = null) }
    }

    /**
     * What to say when [t] is the hub refusing an action that no longer waits,
     * else null. `decide` answers "action N is already <state>" for every state
     * but pending: an expired action ran nothing and nobody answered it, and an
     * approved one may be this phone's own answer that was lost on the way
     * back, so no device is named (review w98-4).
     */
    private fun settledAlready(t: Throwable): String? {
        if (t !is HubError.Tool) return null
        return when (t.code) {
            "E_NOTFOUND" -> "It is gone."
            "E_INVALID_STATE" -> when (ALREADY_STATE.find(t.message)?.groupValues?.get(1)) {
                "expired" -> "This action expired; nothing ran."
                "approved" -> "Already approved."
                "rejected" -> "Already rejected."
                else -> "Already answered."
            }
            else -> null
        }
    }

    private fun runsWhen(paused: Boolean, n: Int): String = when {
        // `execute_approved` runs nothing while automation is paused (review w52-4).
        paused -> if (n == 1) "it runs when automation resumes (Pause all is on)." else "they run when automation resumes (Pause all is on)."
        n == 1 -> "it runs within a minute."
        else -> "they run within a minute."
    }

    companion object {
        const val TOOL = "agents"
        /** A batch whose actions had left in different ways (review w98-4). */
        const val ALREADY_SETTLED = "Already answered or expired."
        private val ALREADY_STATE = Regex("is already (\\w+)")
    }
}
