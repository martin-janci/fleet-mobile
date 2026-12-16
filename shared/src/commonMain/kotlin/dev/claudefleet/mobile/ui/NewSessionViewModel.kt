package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.ConnectionStatus
import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.data.NewSessionActions
import dev.claudefleet.mobile.data.NewSessionRequest
import dev.claudefleet.mobile.data.WorkActions
import dev.claudefleet.mobile.model.withoutUntrustedMarker
import dev.claudefleet.mobile.model.BackgroundOptions
import dev.claudefleet.mobile.model.BG_AGENT_CLAUDE
import dev.claudefleet.mobile.model.backgroundAgents
import dev.claudefleet.mobile.model.Headroom
import dev.claudefleet.mobile.model.forbiddenAccounts
import dev.claudefleet.mobile.model.HostLogin
import dev.claudefleet.mobile.model.loginLabel
import dev.claudefleet.mobile.model.freestLogin
import dev.claudefleet.mobile.model.AccountBlocks
import dev.claudefleet.mobile.model.orgOfProject
import dev.claudefleet.mobile.model.orgForNewSession
import dev.claudefleet.mobile.model.roomText
import dev.claudefleet.mobile.model.NO_START_STEPS
import dev.claudefleet.mobile.model.StartStepState
import dev.claudefleet.mobile.model.folding
import dev.claudefleet.mobile.model.newStartToken
import dev.claudefleet.mobile.model.planDate
import dev.claudefleet.mobile.model.planFirstBrief
import dev.claudefleet.mobile.model.withPlanFirst
import dev.claudefleet.mobile.epochSeconds
import dev.claudefleet.mobile.model.HostRow
import dev.claudefleet.mobile.model.MultiStart
import dev.claudefleet.mobile.model.OrgDirectory
import dev.claudefleet.mobile.model.ProjectRow
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.StartSkip
import dev.claudefleet.mobile.model.Ticket
import dev.claudefleet.mobile.model.SuggestedHost
import dev.claudefleet.mobile.model.hostProposalLine
import dev.claudefleet.mobile.net.HubCapabilities
import dev.claudefleet.mobile.net.HubCapabilities.Companion.WORK_LINK
import dev.claudefleet.mobile.net.HubError
import dev.claudefleet.mobile.net.existingSessionId
import dev.claudefleet.mobile.net.isUnknownAction
import dev.claudefleet.mobile.ui.theme.StatusTone
import dev.claudefleet.mobile.utcOffsetSeconds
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * A machine the form can offer. An unreachable one is listed, greyed, and
 * cannot be picked. The counts are its live load, from the fleet's own rows,
 * so the person can choose by it (the wizard's Where step).
 */
data class HostChoice(
    val alias: String,
    val reachable: Boolean,
    val needsYou: Int = 0,
    val working: Int = 0,
    val idle: Int = 0,
    /** What the hub's last probe found there ("212 GB free · 16 CPUs"): Add a project's Where step shows it. */
    val facts: String? = null,
)

/** A project the form can offer, by the name a person recognises. */
data class ProjectChoice(val id: Long, val label: String)

data class NewSessionUiState(
    /** The existing worktree picked to start in, if any. */
    val worktreeId: Long? = null,
    /** A background agent may be started from here (`new_bg_session`, a pairing that may write, not ticket mode). */
    val backgroundAvailable: Boolean = false,
    /** The hub takes a background agent's project, read-only and stop-after (contract 14, redesign 14.16). */
    val backgroundOptions: Boolean = false,
    /**
     * The agents a background agent may run (MobileMissions): Claude Code,
     * and Codex only when the hub's `new_bg_session` enumerates it.
     */
    val backgroundAgents: List<String> = listOf(BG_AGENT_CLAUDE),
    val hosts: List<HostChoice> = emptyList(),
    /** The host the session will go to: the person's pick, or the form's guess. */
    val host: String? = null,
    /** The projects matching [projectQuery], most recently used first. */
    val projects: List<ProjectChoice> = emptyList(),
    val projectQuery: String = "",
    val projectId: Long? = null,
    /** [projectId]'s name, kept even when [projectQuery] hides it from [projects]. */
    val projectLabel: String? = null,
    val newWorktree: Boolean = false,
    val branch: String = "",
    val baseBranch: String = "",
    val friendlyName: String = "",
    val creating: Boolean = false,
    val canCreate: Boolean = false,
    /**
     * Why Create is off, in words, while the person can fix it: a greyed
     * button with no reason left them guessing which field was wrong.
     */
    val missing: String? = null,
    /** The branch typed is not one git would take. */
    val branchInvalid: Boolean = false,
    val status: ConnectionStatus = ConnectionStatus.Offline("not connected yet"),
    val error: Friendly? = null,
    /**
     * Set in ticket mode (M8.4): the session starts work on this key through
     * `work_link start`, so the hub names the worktree after the ticket and
     * links it; the worktree and label fields are not offered, and the
     * project may be left to the hub.
     */
    val ticketKey: String? = null,
    /**
     * Multi-start (work graph M13.4d, decision D15): ticket mode, a full
     * token, and a hub whose `work_link` takes `project_ids`. The extra
     * projects are offered once a first project is picked.
     */
    val canMultiStart: Boolean = false,
    /** The projects that may join the start — every other one, most recent first. */
    val alsoIn: List<ProjectChoice> = emptyList(),
    /** The ticked ones, in ticking order; at most [ALSO_IN_MAX]. */
    val alsoInIds: List<Long> = emptyList(),
    /** The ticket's organisation, when the phone knows it — shown beside the picker and on the confirm sheet. */
    val orgLabel: String? = null,
    /** The orgs and their rules: Add a project's Where step says which org the project lands in. */
    val orgs: OrgDirectory = OrgDirectory.EMPTY,
    /** The confirm sheet, while it is up: nothing is sent until it is confirmed. */
    val confirm: MultiStartConfirm? = null,
    /** What the last multi-start answered, project by project. */
    val result: MultiStartResult? = null,
    /** Start from a project (its checkout, a worktree, or a new branch) or from an existing branch. */
    val startFrom: StartFrom = StartFrom.Project,
    /** The optional first message, typed once the session's Claude is idle (`queue_prompt`). */
    val firstMessage: String = "",
    /** The hub keeps a first message for the new session (`queue_prompt`): the field is offered. */
    val firstMessageAvailable: Boolean = false,
    /**
     * Plan first (claude-fleet `docs/plan-first.md`): the first message goes
     * out with the instructions to write a plan file and wait under it.
     * Offered where the first message is.
     */
    val planFirst: Boolean = false,
    /**
     * The Review step's Account row: the login the session starts under and
     * its room, from `check_account_headroom`. Null while there is nothing
     * to say — ticket mode, an older hub, no host yet, or no answer.
     */
    val account: AccountChoice? = null,
    /** The logins on the host the person may pick instead, the chosen one included. */
    val logins: List<AccountChoice> = emptyList(),
    /**
     * Ticket mode: the branch the hub plans for the ticket (`preview_start`),
     * shown as drafted until the person edits or clears it. Null when there
     * is no draft to show.
     */
    val branchDraft: String? = null,
    /** Ticket mode: what the Branch field holds — the draft, or the person's own edit. */
    val ticketBranch: String = "",
    /** The person edited or cleared the drafted branch: it is theirs now, and it is what is sent. */
    val ticketBranchEdited: Boolean = false,
    /** The hub takes the person's own branch name for a ticket start (`work_link start { worktree }`). */
    val ticketBranchEditable: Boolean = false,
    /**
     * The start's real steps as the hub reports them (`start:progress`), or
     * null when this start asked for none — ticket mode, an older hub — and
     * the Starting panel lists the steps without ticking them.
     */
    val startSteps: Map<String, StartStepState>? = null,
    /**
     * Jev's host, while it is the one picked (MobileNewSession, Step 1):
     * "Proposed by Jev · why" under it, with Change. Null when the hub
     * proposed none, the person picked a host, or the hub cannot propose.
     */
    val hostProposal: HostProposal? = null,
)

/** Jev's pre-selected host and the line said under it ([hostProposalLine]). */
data class HostProposal(val host: String, val line: String)

/** Where a plain (non-ticket) session starts from: the Where step's chips. */
enum class StartFrom { Project, Branch }

/** One login on the host, as the Account row and its picker say it. */
data class AccountChoice(
    /** Null is the host's own login; else the credential profile's name. */
    val profile: String?,
    /** "m.janci@32bit.sk", or "work (m.janci@…)" for a profile. */
    val label: String,
    /** "75% left", or "no reading". */
    val room: String,
    /** At or past the hub's pause line: starting under it takes the person's say-so. */
    val over: Boolean,
    /** Fleet knows this login is signed out: a session started on it opens `/login`. */
    val signedOut: Boolean = false,
    /** Its account is kept off the chosen project: the hub refuses the start (`E_ACCOUNT_FORBIDDEN`). */
    val forbidden: Boolean = false,
)

/** The confirm sheet: what will start, how many, and in which organisation. */
data class MultiStartConfirm(
    val key: String,
    val host: String,
    /** `owner/repo` of each project, the first-picked first. */
    val projects: List<String>,
    /** The ticket's organisation; null when the phone does not know it. */
    val orgLabel: String?,
) {
    val count: Int get() = projects.size
}

/** How one project of a multi-start ended. */
enum class StartOutcome { STARTED, STARTED_WITH_WARNING, ALREADY_RUNNING, OUT_OF_TIME, CROSS_ORG, REFUSED }

/** One project's line in the result: what happened there, in words, and the session to open when there is one. */
data class ProjectResult(
    val projectId: Long,
    val project: String,
    val outcome: StartOutcome,
    val text: String,
    val sessionId: Long? = null,
)

data class MultiStartResult(val key: String, val projects: List<ProjectResult>) {
    val startedCount: Int get() = projects.count { it.outcome == StartOutcome.STARTED || it.outcome == StartOutcome.STARTED_WITH_WARNING }
}

/** The hub's cap on one multi-start (`MULTI_START_MAX`), the first project included. */
const val MULTI_START_MAX = 8

/** How many projects may be ticked beside the first. */
const val ALSO_IN_MAX = MULTI_START_MAX - 1

/**
 * The New session form: a host, a project, optionally a fresh worktree, and
 * a label.
 *
 * The tmux name is not asked for. The hub mints one when `name` is empty,
 * exactly as it does for the desktop's dialog, so the phone does not need a
 * second copy of that rule — see [dev.claudefleet.mobile.net.HubClient.newSession].
 *
 * **The host guess is derived, not stored.** The form can open before the first
 * `list_hosts` has landed, so "the host the list was filtered to", or "the only
 * reachable one", is worked out from the hosts as they stand every time, and
 * only a host the person actually tapped is remembered.
 *
 * Connection state does not gate Create. A dropped `/events` stream is not an
 * unreachable hub (see `SessionActions.ping`), and a create against a hub that
 * really is gone fails with its own explanation.
 */
class NewSessionViewModel(
    private val fleet: FleetState,
    private val actions: NewSessionActions,
    private val scope: CoroutineScope,
    /** `new_session` is not a readonly tool; a readonly pairing never gets to call it. */
    private val canWrite: Boolean,
    /** The Sessions list's host filter, if it had one — the form's first guess. */
    private val initialHost: String?,
    /** Called with the new session's id, once the hub has made it. */
    private val onCreated: (Long) -> Unit,
    /**
     * Where the `new_session` call itself runs — a scope that outlives this
     * screen. Leaving the form mid-create must not cancel the request: a
     * dropped connection can abort the hub's work half done (a worktree with
     * no session in it), which is worse than a session nobody is watching
     * being made. [onCreated] still fires; the navigator ignores it once the
     * form is no longer showing.
     */
    private val callScope: CoroutineScope = scope,
    /** Ticket mode: start work on this key instead of a plain session. */
    private val ticketKey: String? = null,
    /** How ticket mode starts work; required with [ticketKey]. */
    private val workActions: WorkActions? = null,
    /**
     * Where a first message the hub would not keep goes instead: the new
     * session's own box, unsent, so it is never lost. Null drops nothing
     * because nothing can be kept — the error then says so.
     */
    private val drafts: DraftMemory? = null,
    /** This device's clock, for the start token. */
    private val now: () -> Long = { epochSeconds() },
    /** This device's offset from UTC at a time, for the plan file's date. */
    private val utcOffset: (Long) -> Int = { utcOffsetSeconds(it) },
) {
    private data class Local(
        val pickedHost: String? = null,
        val projectQuery: String = "",
        val projectId: Long? = null,
        val newWorktree: Boolean = false,
        val branch: String = "",
        val baseBranch: String = "",
        val friendlyName: String = "",
        /** An existing worktree of the project on the host to start in (from the worktree list). */
        val worktreeId: Long? = null,
        val creating: Boolean = false,
        val error: Friendly? = null,
        /** The projects an `E_AMBIGUOUS` start offered; the list narrows to them. */
        val candidates: List<Long>? = null,
        /**
         * The hub said it cannot pick the project (`E_AMBIGUOUS`): from here
         * on the person must, or Create would send the same request and get
         * the same refusal.
         */
        val mustPickProject: Boolean = false,
        /** Multi-start: the extra projects ticked, in ticking order. */
        val alsoIn: List<Long> = emptyList(),
        val confirming: Boolean = false,
        val result: MultiStartResult? = null,
        val startFrom: StartFrom = StartFrom.Project,
        val firstMessage: String = "",
        val planFirst: Boolean = false,
        /** `check_account_headroom` for [headroomHost]; null until it answered. */
        val headroom: Headroom? = null,
        val headroomHost: String? = null,
        /** The person tapped a login; [pickedProfile] is it (null = the host's own). */
        val loginPicked: Boolean = false,
        val pickedProfile: String? = null,
        /**
         * The login (`host|profile`) the hub last refused as past its pause
         * line (`E_ACCOUNT_LIMIT` with `used_pct`): picked again, it starts
         * anyway even where this phone's own reading saw room (review w12-1).
         */
        val hubOverLogin: String? = null,
        /** Ticket mode: the hub's planned branch, and what it was planned for (`key|host|project`). */
        val draft: String? = null,
        val draftFor: String? = null,
        val ticketBranch: String = "",
        val ticketBranchEdited: Boolean = false,
        /** This start's `start_token`, and its steps as the frames reported them. */
        val startToken: String? = null,
        val startSteps: Map<String, StartStepState>? = null,
        /** Jev's host (`propose_host_placement`) and the project it was proposed for. */
        val proposal: SuggestedHost? = null,
        val proposalFor: Long? = null,
    )

    /** What ticket mode reads beyond the form: the hub's gates, and the ticket's org. */
    private data class WorkView(
        val caps: HubCapabilities,
        val tickets: List<Ticket>,
        val orgs: OrgDirectory,
        /** What each account is kept off ([FleetState.accountBlocks]), for the accounts the chosen project forbids. */
        val accountBlocks: Map<String, AccountBlocks> = emptyMap(),
    )

    private val local = MutableStateFlow(Local())

    val state: StateFlow<NewSessionUiState> =
        combine(
            combine(fleet.hosts, fleet.sessions, ::Pair),
            fleet.projects,
            fleet.status,
            local,
            combine(fleet.capabilities, fleet.tickets, fleet.orgs, fleet.accountBlocks, ::WorkView),
        ) { (hosts, sessions), projects, status, l, work ->
            assemble(hosts, projects, status, l, work, sessions)
        }.stateIn(scope, SharingStarted.Eagerly, current())

    init {
        // The steps of this form's own start, by its token; anyone else's
        // frame (another device's start) is not this form's business.
        scope.launch {
            fleet.startProgress.collect { p ->
                local.update { l ->
                    val steps = l.startSteps
                    if (steps == null || p.token != l.startToken) l else l.copy(startSteps = steps.folding(p.step, p.state))
                }
            }
        }
        // The Account row: the host's logins and their room, read again when
        // the host changes. Readonly, from usage the hub already keeps.
        scope.launch {
            // And when the project changes: the hub suggests no login on an
            // account the project forbids, given the project.
            state.map { s -> s.host.takeIf { accountGate() }?.let { it to s.projectId } }.distinctUntilChanged().collect { at ->
                if (at != null) readHeadroom(at.first, at.second)
            }
        }
        // Jev's host for the project (claude-fleet N5): asked when a project
        // is known and nobody has chosen a host — not the person, not the
        // Sessions list's filter. A refusal or an older hub proposes nothing.
        scope.launch {
            state.map { s -> s.projectId?.takeIf { proposeGate() } }.distinctUntilChanged().collect { projectId ->
                if (projectId != null && local.value.pickedHost == null) readProposal(projectId)
            }
        }
        // Ticket mode: the branch the hub would name, shown as drafted.
        if (ticketKey != null) scope.launch {
            state.map { s -> s.host?.let { h -> Triple(h, s.projectId, draftGate()) } }.distinctUntilChanged().collect { at ->
                if (at != null && at.third) readDraft(ticketKey, at.first, at.second)
            }
        }
    }

    private fun accountGate(): Boolean {
        val caps = fleet.capabilities.value
        return ticketKey == null && canWrite &&
            HubCapabilities.CHECK_ACCOUNT_HEADROOM in caps.tools && caps.accepts(HubCapabilities.NEW_SESSION, PROFILE)
    }

    private fun proposeGate(): Boolean = initialHost == null && fleet.capabilities.value.proposeHost

    private suspend fun readProposal(projectId: Long) {
        val answer = try {
            actions.proposeHost(projectId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Hidden on a refusal: the Where step keeps its own default host.
            null
        }
        local.update { it.copy(proposal = answer, proposalFor = projectId) }
    }

    private fun draftGate(): Boolean =
        ticketKey != null && canWrite && workActions != null && fleet.capabilities.value.has(WORK_LINK, PREVIEW_START)

    private suspend fun readHeadroom(host: String, projectId: Long?) {
        val answer = try {
            actions.headroomIn(host, projectId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // No row rather than a wrong one: the hub picks its own login as before.
            null
        }
        local.update { l ->
            if (l.headroomHost == host && answer == null) l
            else l.copy(headroom = answer, headroomHost = host, loginPicked = false, pickedProfile = null)
        }
    }

    private suspend fun readDraft(key: String, host: String, projectId: Long?) {
        val at = "$key|$host|${projectId ?: "-"}"
        val plan = try {
            workActions?.previewStart(key, host, projectId)?.plan
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val tool = t as? HubError.Tool
            if (tool != null && tool.isUnknownAction()) fleet.actionMissing(WORK_LINK, PREVIEW_START)
            null
        }
        local.update { it.copy(draft = plan?.branch?.trim()?.ifEmpty { null }, draftFor = at) }
    }

    /** Start from a project or from an existing branch (the Where step's chips). */
    fun setStartFrom(from: StartFrom) {
        if (ticketKey != null) return
        local.update { it.copy(startFrom = from, worktreeId = if (from == StartFrom.Branch) null else it.worktreeId) }
    }

    /**
     * Put back what was typed before the system killed the process (review
     * w17-7): the first message, the branch and the name. A field typed since
     * keeps its own text. The branch comes back with the switches that show
     * and send it ([newWorktree], [startFrom]): alone it sat in a hidden
     * field, sent nothing, and Cancel asked to discard text nobody could see
     * (review w05-7).
     */
    fun restoreTyped(firstMessage: String, branch: String, friendlyName: String, newWorktree: Boolean = false, startFrom: StartFrom? = null) {
        local.update { l ->
            val branchBack = l.branch.isEmpty() && branch.isNotEmpty()
            l.copy(
                firstMessage = l.firstMessage.ifEmpty { firstMessage },
                branch = l.branch.ifEmpty { branch },
                friendlyName = l.friendlyName.ifEmpty { friendlyName },
                newWorktree = if (branchBack && newWorktree) true else l.newWorktree,
                worktreeId = if (branchBack && newWorktree) null else l.worktreeId,
                startFrom = if (branchBack && startFrom != null) startFrom else l.startFrom,
            )
        }
    }

    fun onFirstMessageChange(text: String) {
        local.update { it.copy(firstMessage = text) }
    }

    fun onPlanFirstChange(on: Boolean) {
        local.update { it.copy(planFirst = on) }
    }

    /**
     * What the new session is sent first: what was typed, with the Plan
     * first instructions under it when that is on (then they go alone when
     * nothing was typed). Null sends nothing.
     */
    private fun firstPrompt(s: NewSessionUiState): String? {
        if (!s.firstMessageAvailable) return null
        val typed = s.firstMessage.trim()
        if (!s.planFirst) return typed.takeIf { it.isNotEmpty() }
        val at = now()
        return withPlanFirst(typed, planDate(at, utcOffset(at)))
    }

    /** Pick the login to start under; [profile] null is the host's own. One the host does not have is ignored. */
    fun pickLogin(profile: String?) {
        val logins = local.value.headroom?.logins.orEmpty()
        if (logins.none { it.profile == profile }) return
        // A login the project forbids is listed, not pickable.
        if (state.value.logins.any { it.profile == profile && it.forbidden }) return
        local.update { it.copy(loginPicked = true, pickedProfile = profile) }
    }

    /** Ticket mode: the person's own branch name; from the first keystroke the draft is theirs. */
    fun onTicketBranchChange(text: String) {
        local.update { it.copy(ticketBranch = text, ticketBranchEdited = true) }
    }

    /**
     * Ticket mode's **Regenerate**: ask the hub for the branch again, with
     * the same call that drafted it (`preview_start`), and show its answer
     * as drafted. Null when there is nothing to ask — no host, or a hub
     * that drafts none.
     */
    fun regenerateBranchDraft(): Job? {
        val key = ticketKey ?: return null
        val s = current()
        val host = s.host ?: return null
        if (!draftGate() || s.creating) return null
        local.update { it.copy(ticketBranch = "", ticketBranchEdited = false) }
        return scope.launch { readDraft(key, host, s.projectId) }
    }

    /**
     * **Change** under Jev's host: the proposal goes and the host is the
     * person's to pick, as if none had been proposed. Not asked again for
     * this project.
     */
    fun changeProposedHost() {
        local.update { it.copy(proposal = null) }
    }

    /** Ticket mode's Clear: the drafted branch goes, the field is the person's to fill or leave to the hub. */
    fun clearBranchDraft() {
        local.update { it.copy(ticketBranch = "", ticketBranchEdited = true) }
    }

    /** Pick a host. One the hub cannot reach is ignored — the row is greyed for that reason. */
    fun selectHost(alias: String) {
        if (fleet.hosts.value.none { it.alias == alias && it.reachable }) return
        local.update { it.copy(pickedHost = alias, worktreeId = null) }
    }

    fun onProjectQuery(query: String) {
        local.update { it.copy(projectQuery = query) }
    }

    fun selectProject(id: Long) {
        local.update { it.copy(projectId = id, worktreeId = null) }
    }

    /** Start in an existing worktree of the project (null: its main checkout); a new branch's worktree is off then. */
    fun selectWorktree(id: Long?) {
        local.update { it.copy(worktreeId = id, newWorktree = if (id != null) false else it.newWorktree) }
    }

    fun setNewWorktree(on: Boolean) {
        local.update { it.copy(newWorktree = on, worktreeId = if (on) null else it.worktreeId) }
    }

    fun onBranchChange(text: String) {
        local.update { it.copy(branch = text) }
    }

    fun onBaseBranchChange(text: String) {
        local.update { it.copy(baseBranch = text) }
    }

    fun onFriendlyNameChange(text: String) {
        local.update { it.copy(friendlyName = text) }
    }

    fun dismissError() {
        local.update { it.copy(error = null) }
    }

    /**
     * Tick or untick a project to start in beside the first. Past
     * [ALSO_IN_MAX] a tick is ignored — the hub would refuse the whole start.
     */
    fun toggleAlsoIn(id: Long) {
        if (!current().canMultiStart) return
        local.update { l ->
            when {
                id in l.alsoIn -> l.copy(alsoIn = l.alsoIn - id)
                l.alsoIn.size >= ALSO_IN_MAX -> l
                else -> l.copy(alsoIn = l.alsoIn + id)
            }
        }
    }

    /** Back out of the confirm sheet; nothing was sent. */
    fun cancelMultiStart() {
        local.update { it.copy(confirming = false) }
    }

    /**
     * The confirm sheet's **Start**: one `work_link start { project_ids }`
     * for the first project and every ticked one.
     *
     * Everything started cleanly → the first session opens, as a single
     * start's does. Anything else — a project already running, one refused,
     * one out of time — stays on the form as a line per project, because
     * leaving would hide exactly what went wrong. A cross-org refusal is said
     * in words and is final: the phone never sends the start again with
     * `force_cross_org` (decision D15).
     */
    fun confirmMultiStart(): Job? {
        val s = current()
        val confirm = s.confirm ?: return null
        val actions = workActions ?: return null
        val first = s.projectId ?: return null
        if (!s.canCreate || !s.canMultiStart) return null
        val ids = listOf(first) + s.alsoInIds
        val labels = fleet.projects.value.associate { it.id to it.label }
        local.update { it.copy(confirming = false, creating = true, error = null, result = null) }
        return callScope.launch {
            try {
                val answer = actions.startMany(confirm.key, confirm.host, ids)
                val result = multiStartResult(confirm.key, answer, ids, labels, confirm.orgLabel)
                // A multi-start sends no first message (the field hides once
                // a project is ticked): words typed before that wait in the
                // first started session's box, unsent (review w17-5).
                val typed = s.firstMessage.trim()
                if (typed.isNotEmpty()) result.projects.firstNotNullOfOrNull { it.sessionId }?.let { drafts?.fill(it, typed) }
                val clean = result.projects.all { it.outcome == StartOutcome.STARTED }
                local.update { it.copy(creating = false, result = result.takeUnless { clean }) }
                if (clean) result.projects.firstOrNull()?.sessionId?.let(onCreated)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val tool = t as? HubError.Tool
                if (tool != null && tool.isUnknownAction()) fleet.actionMissing(WORK_LINK, START)
                val error = if (tool != null && tool.isCrossOrg()) crossOrgRefusal(confirm.key, confirm.orgLabel, t) else explainCreateFailure(t)
                local.update { it.copy(creating = false, error = error) }
            }
        }
    }

    /** Open one session the multi-start made. */
    fun openStarted(sessionId: Long) {
        local.update { it.copy(result = null) }
        onCreated(sessionId)
    }

    fun dismissResult() {
        local.update { it.copy(result = null) }
    }

    /**
     * Ask the hub for the session, and hand its id to [onCreated].
     *
     * The form stays locked while the call runs — it can take minutes when the
     * hub clones the repository first — and a second tap in that time sends
     * nothing. A failure unlocks it with everything still filled in.
     */
    fun create(): Job? {
        if (ticketKey != null) {
            val s = current()
            // Ticked projects: a multi-start, which is confirmed first.
            if (s.canMultiStart && s.alsoInIds.isNotEmpty()) {
                if (s.canCreate) local.update { it.copy(confirming = true, error = null) }
                return null
            }
            return startWork(ticketKey)
        }
        // `canCreate` is false while a create is in flight, so a second tap
        // stops here.
        val s = current()
        val base = requestFrom(s) ?: return null
        // The real steps, when the hub reports them: a fresh token per start.
        val token = if (fleet.capabilities.value.accepts(HubCapabilities.NEW_SESSION, START_TOKEN)) newStartToken(now()) else null
        val request = base.copy(startToken = token)
        val message = firstPrompt(s)
        local.update { it.copy(creating = true, error = null, startToken = token, startSteps = token?.let { NO_START_STEPS }) }
        return callScope.launch {
            try {
                val row = actions.newSession(request)
                if (message != null) sendFirstMessage(row.id, message)
                local.update { it.copy(creating = false) }
                onCreated(row.id)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val over = if (canStartAnyway(t)) "${request.hostAlias}|${request.profile}" else null
                // Past the hub's pause line, a start anyway takes a fresh pick
                // of the login, never a plain re-tap of Create (review w04-5).
                local.update {
                    it.copy(
                        creating = false,
                        error = explainCreateFailure(t),
                        hubOverLogin = over ?: it.hubOverLogin,
                        loginPicked = if (over != null) false else it.loginPicked,
                        pickedProfile = if (over != null) null else it.pickedProfile,
                    )
                }
            }
        }
    }

    /**
     * The first message, once the session exists. The session is made either
     * way; a message the hub would not keep goes into the session's own box,
     * unsent, so the person finds it there rather than losing it.
     */
    private suspend fun sendFirstMessage(sessionId: Long, message: String) {
        try {
            actions.firstMessage(sessionId, message)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // An answer lost after the hub kept it: the message is queued, and
            // the same words in the box would be sent a second time (review w17-3).
            if (mayHaveRun(t) && queuedAlready(sessionId, message)) return
            drafts?.fill(sessionId, message)
        }
    }

    private suspend fun queuedAlready(sessionId: Long, message: String): Boolean = try {
        actions.queuedPrompts(sessionId)?.any { it.waiting && withoutUntrustedMarker(it.body).trim() == message.trim() } == true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        false
    }

    /**
     * A background agent on the chosen host instead: headless, supervised,
     * started on [prompt] (`new_bg_session`). Its fleet row arrives with the
     * next reconcile when the hub could not match it at once; then
     * [onUntracked] says so rather than [onCreated] opening nothing.
     */
    fun startBackground(
        name: String,
        prompt: String,
        options: BackgroundOptions = BackgroundOptions(),
        onUntracked: (String?) -> Unit,
    ): Job? {
        val s = current()
        val host = s.host ?: return null
        if (!s.backgroundAvailable || s.creating || prompt.isBlank()) return null
        local.update { it.copy(creating = true, error = null) }
        return callScope.launch {
            try {
                val shownName = name.trim().ifEmpty { prompt.trim().take(40) }
                // In the project picked on the form, when the hub takes one (contract 14).
                // A Codex agent is sent only where the hub listed it, which is a hub that takes the options.
                val result = if (s.backgroundOptions || options.agent != null) {
                    actions.newBackground(host, shownName, prompt.trim(), options.copy(projectId = options.projectId ?: s.projectId))
                } else {
                    actions.newBackground(host, shownName, prompt.trim())
                }
                local.update { it.copy(creating = false) }
                val row = result.session
                if (row != null) onCreated(row.id) else onUntracked(result.warning)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                local.update { it.copy(creating = false, error = friendly(t)) }
            }
        }
    }

    /**
     * Ticket mode's create: `work_link start` on the chosen host, with the
     * project only when the person picked one — otherwise the hub uses the
     * project that last worked on the key's prefix.
     *
     * Two refusals are answers rather than failures. `E_EXISTS` names the
     * session already on the ticket, and the phone opens it (Jump — never a
     * second session). `E_AMBIGUOUS` says the hub cannot pick a project and
     * lists candidates; the project list narrows to them.
     */
    private fun startWork(key: String): Job? {
        val s = current()
        val actions = workActions ?: return null
        if (!s.canCreate) return null
        val host = s.host ?: return null
        // The person's own branch, only when they edited the draft: the
        // draft itself is what the hub would name anyway, never sent as theirs.
        val worktree = s.ticketBranch.trim().takeIf { s.ticketBranchEditable && s.ticketBranchEdited && it.isNotEmpty() }
        // A hub that takes `plan_first` puts the paragraph under the ticket's
        // brief in the one first prompt; the typed words follow on their own
        // (review 12-08 w54-1). An older hub gets the paragraph as before.
        val plan = if (s.planFirst && fleet.capabilities.value.accepts(WORK_LINK, PLAN_FIRST)) {
            val at = now()
            planFirstBrief(planDate(at, utcOffset(at)))
        } else {
            null
        }
        val message = if (plan != null) s.firstMessage.trim().takeIf { s.firstMessageAvailable && it.isNotEmpty() } else firstPrompt(s)
        local.update { it.copy(creating = true, error = null, startToken = null, startSteps = null) }
        return callScope.launch {
            try {
                val row = when {
                    plan != null -> actions.start(key, host, s.projectId, worktree, plan)
                    // Plan first on a hub without `plan_first`: no brief ahead
                    // of the paragraph, which goes as the first message (review w10-6).
                    s.planFirst -> actions.startUnbriefed(key, host, s.projectId, worktree)
                    worktree != null -> actions.start(key, host, s.projectId, worktree)
                    else -> actions.start(key, host, s.projectId)
                }
                if (message != null) sendFirstMessage(row.id, message)
                local.update { it.copy(creating = false) }
                onCreated(row.id)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val tool = t as? HubError.Tool
                val jump = tool?.existingSessionId()
                when {
                    jump != null -> {
                        // The ticket already has a session: the words typed
                        // for a new one wait in its box, unsent (review w17-5).
                        s.firstMessage.trim().takeIf { it.isNotEmpty() }?.let { drafts?.fill(jump, it) }
                        local.update { it.copy(creating = false) }
                        onCreated(jump)
                    }
                    tool?.code == "E_AMBIGUOUS" -> {
                        val ids = projectCandidates(tool)
                        local.update {
                            it.copy(
                                creating = false,
                                candidates = ids.ifEmpty { null },
                                mustPickProject = true,
                                error = friendlyWork(t),
                            )
                        }
                    }
                    else -> {
                        if (tool != null && tool.isUnknownAction()) fleet.actionMissing(WORK_LINK, START)
                        local.update { it.copy(creating = false, error = explainCreateFailure(t)) }
                    }
                }
            }
        }
    }

    private fun current(): NewSessionUiState =
        assemble(
            fleet.hosts.value,
            fleet.projects.value,
            fleet.status.value,
            local.value,
            WorkView(fleet.capabilities.value, fleet.tickets.value, fleet.orgs.value, fleet.accountBlocks.value),
            fleet.sessions.value,
        )

    private fun assemble(
        hosts: List<HostRow>,
        projects: List<ProjectRow>,
        status: ConnectionStatus,
        l: Local,
        work: WorkView,
        sessions: List<SessionRow>,
    ): NewSessionUiState {
        val caps = work.caps
        // Hidden is the desktop's "do not show me this". The exception is the
        // host the list was filtered to: the person tapped + on that host's own
        // list, and a form without it would contradict the screen behind it.
        val offered = hosts
            .filter { !it.hidden || it.alias == initialHost }
            .sortedWith(BY_ALIAS)
        val reachable = offered.filter { it.reachable }.map { it.alias }
        // Jev's host, only for the project it was asked about, only while
        // nobody chose one, and never one that cannot be reached now.
        val proposed = l.proposal?.takeIf {
            l.pickedHost == null && initialHost == null && l.proposalFor != null && l.proposalFor == l.projectId && it.hostAlias in reachable
        }
        val host = when {
            l.pickedHost != null && l.pickedHost in reachable -> l.pickedHost
            l.pickedHost != null -> null
            initialHost != null -> initialHost.takeIf { it in reachable }
            proposed != null -> proposed.hostAlias
            else -> reachable.singleOrNull()
        }

        val query = l.projectQuery.trim()
        val chosen = projects.firstOrNull { it.id == l.projectId }
        val listed = projects
            .sortedWith(MOST_RECENT_FIRST)
            .filter { l.candidates == null || it.id in l.candidates }
            .filter { query.isEmpty() || it.label.contains(query, ignoreCase = true) }
            .map { ProjectChoice(it.id, it.label) }

        val fromBranch = ticketKey == null && l.startFrom == StartFrom.Branch
        val branchOk = when {
            fromBranch -> isBranchName(l.branch.trim()) && l.branch.trim() !in DEFAULT_BRANCHES
            else -> !l.newWorktree || isBranchName(l.branch.trim())
        }
        val ticketBranchEditable = ticketKey != null && caps.accepts(WORK_LINK, WORKTREE)
        // A multi-start names one branch for every project: the hub's, never an edit.
        val ownBranch = l.ticketBranchEdited && l.alsoIn.isEmpty()
        val ticketBranch = if (ownBranch) l.ticketBranch else l.draft.orEmpty()
        val ticketBranchOk = !ticketBranchEditable || !ownBranch || ticketBranch.isBlank() ||
            (isBranchName(ticketBranch.trim()) && ticketBranch.trim() !in DEFAULT_BRANCHES)
        val ready = if (ticketKey != null) {
            // The project is the hub's to pick unless the person chose one —
            // or the hub already said it cannot.
            workActions != null && caps.has(WORK_LINK, START) && (!l.mustPickProject || chosen != null) && ticketBranchOk
        } else {
            chosen != null && branchOk
        }
        // Multi-start needs the first project named: `project_ids` is every
        // repository, and the hub picks none of them.
        val canMultiStart = ticketKey != null && canWrite && workActions != null &&
            caps.has(WORK_LINK, START) && caps.accepts(WORK_LINK, PROJECT_IDS)
        val others = if (canMultiStart && chosen != null) {
            projects.filter { it.id != chosen.id }.sortedWith(MOST_RECENT_FIRST)
        } else {
            emptyList()
        }
        // A tick counts only while its project is still offered: never a
        // start in a repository the form does not show.
        val ticked = l.alsoIn.filter { id -> others.any { it.id == id } }
        val alsoIn = others
            .filter { query.isEmpty() || it.label.contains(query, ignoreCase = true) || it.id in ticked }
            .map { ProjectChoice(it.id, it.label) }
        val orgLabel = ticketKey?.let { key ->
            work.tickets.firstOrNull { it.key == key }?.let(work.orgs::orgOf)?.let(work.orgs::name)
        }
        val names = fleet.accountNames.value
        val headroom = l.headroom?.takeIf { l.headroomHost == host && host != null && ticketKey == null }
        val pauseAt = headroom?.pauseAtPct ?: 100.0
        // The accounts the chosen project forbids, itself or through its org
        // (the desktop's `forbiddenHere`): shown, never the default, never sent.
        // The hub's refusal counts the org the session would have on this
        // host as well: its best rule, host-bound ones included, else the
        // host's org (review w43-4).
        val forbidden = chosen?.let {
            forbiddenAccounts(work.accountBlocks, it.id, work.orgs.orgOfProject(it)) +
                forbiddenAccounts(work.accountBlocks, it.id, work.orgs.orgForNewSession(it, host))
        }.orEmpty()
        val logins = headroom?.logins.orEmpty().map { accountChoice(it, pauseAt, names, it.accountUuid in forbidden) }
        // Unpicked, the row shows the login the start will use: the signed-in
        // one with the most room, as the desktop's New session defaults
        // (`freestLogin`), else the hub's own choice (review M1/F4) — on an
        // account the project allows while there is one.
        val account = headroom?.let { h ->
            if (l.loginPicked) {
                logins.firstOrNull { it.profile == l.pickedProfile }
            } else {
                val allowed = h.logins.filter { it.accountUuid !in forbidden }
                (freestLogin(allowed) ?: h.chosen?.takeIf { it.accountUuid !in forbidden } ?: allowed.firstOrNull() ?: h.chosen)
                    ?.let { accountChoice(it, h.pauseAtPct, names, it.accountUuid in forbidden) }
            }
        }
        // A default the hub would refuse (past the pause line) or that opens
        // `/login` (signed out) waits for the person to pick a login. One the
        // project forbids is refused picked or not.
        val accountBlock = account?.let {
            when {
                it.forbidden && logins.all { c -> c.forbidden } ->
                    "No login on $host is on an account allowed for this project: pick another host."
                it.forbidden -> "Pick a login: ${it.label} is not for this project."
                l.loginPicked || !(it.over || it.signedOut) -> null
                it.signedOut -> "Pick a login: ${it.label} is signed out on $host."
                else -> "Pick a login: ${it.label} is past the pause line."
            }
        }
        val canCreate = canWrite && !l.creating && host != null && ready && accountBlock == null
        val branchInvalid = (l.newWorktree || fromBranch) && l.branch.isNotBlank() && !branchOk
        val missing = when {
            !canWrite || l.creating || canCreate -> null
            host == null -> if (reachable.isEmpty()) "No host is reachable right now." else "Pick a host."
            ticketKey == null && chosen == null -> "Pick a project."
            ticketKey != null && l.mustPickProject && chosen == null -> "Pick a project — the hub could not choose one."
            fromBranch && !branchOk -> branchProblem(l.branch.trim(), "Name the branch to start from.")
            ticketKey == null && !branchOk -> if (l.branch.isBlank()) "Name the new branch." else "A branch name has no spaces."
            ticketKey != null && !ticketBranchOk -> branchProblem(ticketBranch.trim(), "Name the branch.")
            accountBlock != null -> accountBlock
            else -> null
        }
        // A draft is shown only for what it was planned for: a changed host
        // or project waits for its own.
        val draftHere = l.draft?.takeIf { ticketKey != null && l.draftFor == "$ticketKey|$host|${l.projectId ?: "-"}" }
        val byId = projects.associateBy { it.id }
        val confirm = if (l.confirming && canCreate && host != null && ticketKey != null && chosen != null && ticked.isNotEmpty()) {
            MultiStartConfirm(
                key = ticketKey,
                host = host,
                projects = (listOf(chosen.id) + ticked).map { byId[it]?.label ?: unnamedLabel(it) },
                orgLabel = orgLabel,
            )
        } else {
            null
        }
        return NewSessionUiState(
            hosts = offered.map { hostChoice(it, sessions) },
            host = host,
            projects = listed,
            projectQuery = l.projectQuery,
            projectId = l.projectId,
            projectLabel = chosen?.label,
            newWorktree = l.newWorktree,
            branch = l.branch,
            baseBranch = l.baseBranch,
            friendlyName = l.friendlyName,
            creating = l.creating,
            canCreate = canCreate,
            missing = missing,
            branchInvalid = branchInvalid,
            status = status,
            error = l.error,
            ticketKey = ticketKey,
            canMultiStart = canMultiStart,
            alsoIn = alsoIn,
            alsoInIds = ticked,
            orgLabel = orgLabel,
            orgs = work.orgs,
            confirm = confirm,
            result = l.result,
            backgroundAvailable = canWrite && ticketKey == null && caps.newBgSession,
            backgroundOptions = caps.accepts(HubCapabilities.NEW_BG_SESSION, "read_only"),
            backgroundAgents = backgroundAgents(caps.paramValues[HubCapabilities.NEW_BG_SESSION]?.get(AGENT)),
            worktreeId = l.worktreeId,
            startFrom = if (ticketKey == null) l.startFrom else StartFrom.Project,
            firstMessage = l.firstMessage,
            // One session gets the message: never on a multi-start.
            firstMessageAvailable = canWrite && HubCapabilities.QUEUE_PROMPT in caps.tools && ticked.isEmpty(),
            planFirst = l.planFirst,
            account = account,
            logins = logins,
            branchDraft = draftHere,
            ticketBranch = if (ownBranch) l.ticketBranch else draftHere.orEmpty(),
            ticketBranchEdited = ownBranch,
            ticketBranchEditable = ticketBranchEditable && ticked.isEmpty(),
            startSteps = l.startSteps,
            hostProposal = proposed?.let { HostProposal(it.hostAlias, hostProposalLine(it)) },
        )
    }

    private fun requestFrom(s: NewSessionUiState): NewSessionRequest? {
        if (!s.canCreate) return null
        val l = local.value
        // The login the row shows is the one sent, picked or defaulted; only a
        // picked one may start past the pause line (the person chose it).
        val login = s.account
        val overOk = l.loginPicked && (login?.over == true || (login != null && l.hubOverLogin == "${s.host}|${login.profile}"))
        if (s.startFrom == StartFrom.Branch) {
            // An existing branch: its own worktree, checked out rather than
            // forked — the hub's script takes `base == name` as "this branch".
            val branch = s.branch.trim()
            return NewSessionRequest(
                hostAlias = s.host ?: return null,
                projectId = s.projectId ?: return null,
                newWorktree = branch,
                baseBranch = branch,
                friendlyName = s.friendlyName.trim().ifEmpty { null },
                profile = login?.profile,
                overLimitOk = overOk,
            )
        }
        return NewSessionRequest(
            hostAlias = s.host ?: return null,
            projectId = s.projectId ?: return null,
            newWorktree = s.branch.trim().takeIf { s.newWorktree },
            baseBranch = s.baseBranch.trim().takeIf { s.newWorktree && it.isNotEmpty() },
            friendlyName = s.friendlyName.trim().ifEmpty { null },
            worktreeId = s.worktreeId.takeIf { !s.newWorktree },
            profile = login?.profile,
            overLimitOk = overOk,
        )
    }
}

private const val START = "start"
private const val PREVIEW_START = "preview_start"
private const val WORKTREE = "worktree"
private const val PLAN_FIRST = "plan_first"
private const val PROFILE = "profile"
private const val START_TOKEN = "start_token"
private const val AGENT = "agent"

/** The names the hub refuses for a new worktree: they are the project's own checkout. */
private val DEFAULT_BRANCHES = setOf("main", "master")

/** Why a branch name will not do, in words; [empty] when there is none. */
private fun branchProblem(name: String, empty: String): String = when {
    name.isEmpty() -> empty
    name in DEFAULT_BRANCHES -> "$name is the project's own checkout: start from A project to work there."
    else -> "A branch name has no spaces."
}

/** One login as the Account row says it: who, and the room left under the tighter window. */
internal fun accountChoice(l: HostLogin, pauseAtPct: Double, names: Map<String, String>, forbidden: Boolean = false): AccountChoice {
    val used = l.usedPct
    return AccountChoice(
        profile = l.profile,
        label = loginLabel(l) { names[it] },
        room = roomText(l),
        over = used != null && used >= pauseAtPct,
        signedOut = l.signedOut,
        forbidden = forbidden,
    )
}

/** [host] with its load: the live sessions on it, by status word. A lost row is not load. */
private fun hostChoice(host: HostRow, sessions: List<SessionRow>): HostChoice {
    val here = sessions.filter { it.hostAlias == host.alias && it.lostAt == null }
    val tones = here.map { StatusTone.of(it.claudeStatus, it.stuckKind) }
    return HostChoice(
        alias = host.alias,
        reachable = host.reachable,
        // The count the Sessions list's host heading shows.
        needsYou = here.count { it.needsAttention },
        working = tones.count { it == StatusTone.WORKING },
        idle = tones.count { it == StatusTone.IDLE },
        facts = hostFacts(host),
    )
}
private const val PROJECT_IDS = "project_ids"

private fun unnamedLabel(id: Long) = ProjectRow(id).label

/** The org rule's refusal: `details.cross_org`, as the hub's `check_cross_org` sets it. */
internal fun HubError.Tool.isCrossOrg(): Boolean =
    ((details as? JsonObject)?.get("cross_org") as? JsonPrimitive)?.content == "true"

/**
 * A cross-org refusal, in words. It names what happened and where it can be
 * done instead — and deliberately not the hub's own hint to pass
 * `force_cross_org`, which the phone never does (decision D15).
 */
internal fun crossOrgWords(key: String, orgLabel: String?): String =
    "Not started: this project belongs to a different organisation than $key" +
        (orgLabel?.let { " ($it)" } ?: "") +
        ". The phone does not start work across organisations; do it from the desktop if it is meant."

private fun crossOrgRefusal(key: String, orgLabel: String?, t: HubError.Tool): Friendly =
    Friendly("Another organisation", crossOrgWords(key, orgLabel), isError = true, details = explain(t))

/**
 * One line per project the person asked for, in the order they asked: the
 * hub's four lists folded back onto the projects. A project the answer does
 * not mention says so rather than vanishing.
 */
internal fun multiStartResult(
    key: String,
    answer: MultiStart,
    asked: List<Long>,
    labels: Map<Long, String>,
    orgLabel: String?,
): MultiStartResult {
    fun label(id: Long) = labels[id] ?: unnamedLabel(id)
    val warned = answer.warnings.associateBy { it.projectId }
    val lines = mutableMapOf<Long, ProjectResult>()
    for (row in answer.started) {
        val id = row.projectId ?: continue
        val warning = warned[id]
        lines[id] = if (warning == null) {
            ProjectResult(id, label(id), StartOutcome.STARTED, "Started", row.id)
        } else {
            ProjectResult(id, label(id), StartOutcome.STARTED_WITH_WARNING, "Started, but ${warning.message}", row.id)
        }
    }
    for (skip in answer.skipped) {
        val id = skip.projectId
        lines[id] = if (skip.reason == StartSkip.SKIP_DEADLINE) {
            ProjectResult(id, label(id), StartOutcome.OUT_OF_TIME, "Not started: the hub ran out of time before this one. Start again to add it.")
        } else {
            ProjectResult(id, label(id), StartOutcome.ALREADY_RUNNING, "Already running there — not started again.", skip.sessionId)
        }
    }
    for (f in answer.failed) {
        val id = f.projectId
        lines[id] = if (f.crossOrg) {
            ProjectResult(id, label(id), StartOutcome.CROSS_ORG, crossOrgWords(key, orgLabel))
        } else {
            ProjectResult(id, label(id), StartOutcome.REFUSED, "Not started: ${f.message}")
        }
    }
    val ordered = asked.distinct().map { id ->
        lines.remove(id) ?: ProjectResult(id, label(id), StartOutcome.REFUSED, "Not started: the hub did not say what happened here.")
    }
    // A session the hub made somewhere nobody asked is still shown, not lost.
    return MultiStartResult(key, ordered + lines.values)
}

/** The project ids an `E_AMBIGUOUS` start offers — `{"candidates": [{"id", "owner", "repo"}]}`. */
private fun projectCandidates(e: HubError.Tool): List<Long> =
    ((e.details as? JsonObject)?.get("candidates") as? JsonArray).orEmpty()
        .mapNotNull { ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.longOrNull }

/**
 * Enough of a branch name to be worth sending: something, with no whitespace.
 * The hub validates the rest and says what it did not like.
 */
private fun isBranchName(name: String): Boolean = name.isNotEmpty() && name.none { it.isWhitespace() }

/**
 * [friendly], except that a connection lost mid-create is not a plain failure.
 * The call's own deadline sits above the hub's, so losing it means the
 * connection went, not that the hub gave up — the session may well exist, and
 * "try again" would make a second one.
 */
private fun explainCreateFailure(t: Throwable): Friendly {
    val base = friendly(t)
    return when {
        t is HubError.Transport -> base.copy(body = "The session may still have been created — check the list before trying again.")
        // Only New session has the Account field, and only a login past its
        // pause line (not a spent daily limit) can be started anyway (review w12-1).
        canStartAnyway(t) -> {
            // The person is already in New session: its login is picked under Account (review w04-5).
            val elsewhere = "; start it from New session to choose that login."
            val body = if (base.body.endsWith(elsewhere)) {
                base.body.removeSuffix(elsewhere) + ": pick that login under Account, or pick this one again to start anyway."
            } else {
                "${base.body} Pick another account under Account, or pick this one again to start anyway."
            }
            base.copy(body = body)
        }
        else -> base
    }
}

/** Most recently used first; never-used projects after, by name. */
private val MOST_RECENT_FIRST: Comparator<ProjectRow> =
    compareByDescending<ProjectRow> { it.lastSessionAt ?: Long.MIN_VALUE }.thenBy { it.label }
