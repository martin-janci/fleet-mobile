package dev.claudefleet.mobile.data

import dev.claudefleet.mobile.model.AccountBlocks
import dev.claudefleet.mobile.model.AccountUsageSnapshot
import dev.claudefleet.mobile.model.HostRow
import dev.claudefleet.mobile.model.LoadLimits
import dev.claudefleet.mobile.model.MyAccess
import dev.claudefleet.mobile.model.OrgDirectory
import dev.claudefleet.mobile.model.ProjectRow
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.StartProgress
import dev.claudefleet.mobile.model.Ticket
import dev.claudefleet.mobile.model.TrackerRow
import dev.claudefleet.mobile.model.forbiddenAccounts
import dev.claudefleet.mobile.model.orgOfProject
import dev.claudefleet.mobile.net.HubCapabilities
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow

private val DEFAULT_LOAD_LIMITS: StateFlow<LoadLimits> = MutableStateFlow(LoadLimits())

/**
 * The fleet's live picture, as a screen sees it.
 *
 * [FleetRepository] is the one implementation; this exists so a view model can
 * be tested against four flows and a counter instead of a mock HTTP engine and
 * a fake event stream — the same seam `EventStream` puts under itself for the
 * same reason: the thing being tested here is how rows become groups, not
 * how bytes become rows.
 *
 * It is also a narrowing. A screen gets no `HubClient` through this interface
 * and therefore cannot make a call that skips `AppSession.withClient` and its
 * "a 401 returns us to Pair" rule.
 */
interface FleetState {
    val sessions: StateFlow<List<SessionRow>>
    val hosts: StateFlow<List<HostRow>>

    /**
     * The fleet's `health.*` limits a host's load is judged against
     * ([dev.claudefleet.mobile.model.hostLoad]); the hub's defaults until its
     * settings are read, and for a hub or a device without `get_settings`.
     */
    val loadLimits: StateFlow<LoadLimits> get() = DEFAULT_LOAD_LIMITS
    val projects: StateFlow<List<ProjectRow>>
    val status: StateFlow<ConnectionStatus>

    /**
     * The version string the hub's last `ready` frame named, or null until one
     * has — which is also what a hub too old to name one looks like.
     *
     * Separate from [ConnectionStatus.Connected]'s own `hubVersion` because the
     * two answer different questions. That one is part of "the stream is up
     * right now" and goes away with it; this one is "which hub is this",
     * which a screen still needs while the stream is down and which a `ready`
     * whose contract was then refused has answered just as well. It is what
     * gates the features the wire contract does not move for — see
     * [dev.claudefleet.mobile.net.HUB_VERSION_KEYS].
     */
    val hubVersion: StateFlow<String?>

    /**
     * The id of a session the hub just reported a row change for —
     * `session:created`, `session:updated` or `session:killed` — one at a time,
     * as they arrive. A `ready` or `lagged` resync also emits
     * [dev.claudefleet.mobile.data.ALL_SESSIONS_CHANGED] once its own refetch
     * has landed, since a resync has no per-row events for a screen to key on.
     *
     * A hot flow, not a `StateFlow`: there is no "current" changed session, only
     * a sequence of them, and a screen that was not collecting when one fired
     * simply missed it, same as it would miss the row event itself. A session
     * screen uses this to know when to refetch its conversation; it is *not* the
     * conversation, which stays a `session_conversation` call.
     */
    val sessionChanges: Flow<Long>

    /**
     * Seconds to add to this device's clock to read the hub's, measured from
     * the `now` on each `ready` frame. Zero until a hub says otherwise, and
     * zero forever against a hub that sends no `now`.
     *
     * Every relative time on screen is a hub timestamp minus a local clock, so
     * a device whose time is off shifts the whole fleet at once: behind, and
     * everything reads "just now"; ahead, and a session that is working reads
     * as hours idle. The fact needed to correct it is already on the wire once
     * per connection, and was being dropped.
     */
    val clockSkewSeconds: StateFlow<Long>

    /** Re-list everything. Raises rather than swallowing, so a pull-to-refresh can say it failed. */
    suspend fun refresh()

    /**
     * Try the hub again now rather than when the backoff says: HubBanner's
     * Retry. A no-op for a fake that has no stream to wake.
     */
    fun reconnectNow() {}

    /**
     * What this hub serves this token, discovered with `tools/list` on every
     * `ready` — the gate for every work-graph feature. Until a hub has said,
     * and forever for a hub that cannot, nothing work-shaped is offered.
     *
     * The members below default to "an old hub" so a fake that does not care
     * about the work graph need not model it.
     */
    val capabilities: StateFlow<HubCapabilities> get() = NoWork.capabilities

    /** The ticket cache, kept fresh by `work:item` frames. */
    val tickets: StateFlow<List<Ticket>> get() = NoWork.tickets

    /**
     * The work item ids in the hub's *My work* view, or null when there is no
     * such view to ask — no `work` tool, or no tracker connected — which is
     * what hides the *My work* chip.
     */
    val myWork: StateFlow<Set<Long>?> get() = NoWork.myWork

    /**
     * The organisations this token can see and what their trackers are
     * (claude-fleet M5), read once per connection when the hub lists
     * `work orgs`; empty otherwise. A label and a filter, never a fence: the
     * hub does the fencing, and a phone paired with `--org` is listed only
     * its own org ([OrgDirectory]).
     */
    val orgs: StateFlow<OrgDirectory> get() = NoWork.orgs

    /**
     * Account uuid → its label (nickname, name or email), read once per
     * connection when the hub lists `list_accounts`; empty otherwise and on a
     * failed read. What a row's account chip and a paused row's line name
     * (redesign step 4.10).
     */
    val accountNames: StateFlow<Map<String, String>> get() = NoWork.accountNames

    /**
     * Account uuid → the projects and orgs it is forbidden for (claude-fleet
     * migrations 217/218), from the same `list_accounts` read as
     * [accountNames]: so the phone neither defaults to nor pre-picks a login
     * the hub would refuse. Empty from an older hub.
     */
    val accountBlocks: StateFlow<Map<String, AccountBlocks>> get() = NoWork.accountBlocks

    /**
     * Account uuid → its last usage reading, read when the hub lists
     * `account_usage` and again on each `account_usage:updated`; empty
     * otherwise. Says when a paused row's limit resets (step 4.10).
     */
    val accountUsage: StateFlow<Map<String, AccountUsageSnapshot>> get() = NoWork.accountUsage

    /**
     * The connected trackers and the state each is in (`ok`, `auth_failed`,
     * `unreachable` …), read with *My work*; empty without the work graph or
     * after a failed read. What a ticket's screen says when its tracker is
     * in trouble.
     */
    val trackers: StateFlow<List<TrackerRow>> get() = NoWork.trackers

    /**
     * Timeline entries as they arrive — `session:event` frames, one at a
     * time — for a screen waiting on something the hub does later, such as a
     * handover note written at the end of a turn. A hot flow like
     * [sessionChanges]: a screen not collecting when one arrived missed it.
     */
    val timeline: Flow<TimelineFrame> get() = emptyFlow()

    /**
     * The sessions whose list of conversations changed on the hub
     * (`session:conversations`), for an open session's picker. Hot and lossy
     * like [sessionChanges].
     */
    val conversationChanges: Flow<Long> get() = emptyFlow()

    /**
     * A tick for every `work:*` frame — `work:changed` (a placement, rule,
     * view or org moved; ids only), `work:item`, `work:tracker…` — as they
     * arrive. The Work view re-reads its visible page on one (debounced), the
     * way a session screen re-reads its conversation on [sessionChanges]. A
     * hot flow for the same reason: a screen not collecting missed it, and
     * its own `ready` reload covers the gap.
     *
     * The value is a counter and means nothing on its own; what a frame names
     * is not read, because every Work screen re-reads whole rather than
     * patching by id.
     */
    val workChanges: Flow<Long> get() = emptyFlow()

    /**
     * The id of a hub download that changed — a `download:changed` frame
     * (claude-fleet file downloads; ids only) — and [ALL_DOWNLOADS_CHANGED]
     * once per `ready` / `lagged` resync, since a scoped stream never carries
     * the frame and anything may have moved while the stream was down. The
     * Files tab re-reads `list_downloads` on one. Hot and lossy like
     * [sessionChanges].
     */
    val downloadChanges: Flow<Long> get() = emptyFlow()

    /**
     * One per `update:decision` frame: the hub's update decision for some
     * client moved, so the phone asks `/update/check` again rather than
     * waiting. Hot and lossy like [sessionChanges].
     */
    val updateDecisions: Flow<Unit> get() = emptyFlow()

    /**
     * One per `confirm:changed` frame: a call is waiting for a person, or one
     * was answered or expired. Hot and lossy like [sessionChanges]; Control
     * reads `mcp_confirms` on it.
     */
    val confirmChanges: Flow<Unit> get() = emptyFlow()

    /**
     * One per `handoff:changed` frame: Control handed something out, or a
     * receipt moved. Hot and lossy like [confirmChanges]; Control reads
     * `control_handoffs` on it (review w19-5).
     */
    val handoffChanges: Flow<Unit> get() = emptyFlow()

    /**
     * `start:progress` frames as they arrive (claude-fleet redesign 5.13):
     * the worktree, tmux and agent steps of a `new_session` some client
     * started with a `start_token`. The New session form keeps the ones that
     * carry its own token and ticks its steps off on them. Hot and lossy like
     * [sessionChanges]: a frame nobody was waiting for is gone.
     */
    val startProgress: Flow<StartProgress> get() = emptyFlow()

    /**
     * `repair:progress` frames (hub contract 17): the check, fix, verify and
     * pane steps of a `repair_session` some client sent with a
     * `progress_token`. The session screen keeps its own token's. Hot and
     * lossy like [startProgress].
     */
    val repairProgress: Flow<StartProgress> get() = emptyFlow()

    /**
     * Who this device's person is and what is shared with them, read with
     * `my_grants` when the hub lists it, again on every `grant:changed`
     * frame, and per connection; [MyAccess.UNKNOWN] otherwise, which gates
     * nothing. What a shared session's screen reads its level from.
     */
    val access: StateFlow<MyAccess> get() = NoWork.access

    /**
     * Whether the current connection has read [access] (or learned the hub
     * has no `my_grants`). False between a `ready` and that read: the
     * notifier holds its look meanwhile, because [MyAccess.UNKNOWN] reads
     * every row as this person's and a watched session would ring, then be
     * taken down a second later (reviews w11-5, w05-1). True for a fake.
     */
    val accessSettled: StateFlow<Boolean> get() = NoWork.settled

    /**
     * A hint that the hub's settings may have moved: each `settings:changed`
     * frame, and each `ready` (what changed while away was never streamed).
     * The fleet's settings pages read again (review w13-1).
     */
    val settingsChanges: Flow<Unit> get() = emptyFlow()

    /**
     * A hint that a routine's run moved (`run:changed`), and each `ready`:
     * the Inbox's Failed routines read again (review w05-7).
     */
    val routineRunChanges: Flow<Unit> get() = emptyFlow()

    /**
     * The wire-contract revision the hub's last trusted `ready` named, or
     * null before one and from a hub that names none. Gates what only a
     * newer contract carries, such as the Answer share level (revision 13).
     */
    val hubContract: StateFlow<Int?> get() = NoWork.hubContract

    /** The hub refused [action] of [tool] as unknown: hide it for the rest of this connection. */
    fun actionMissing(tool: String, action: String) {}

    /** Tickets a read just answered, merged into [tickets]. */
    fun rememberTickets(tickets: List<Ticket>) {}
}

/**
 * The accounts project [projectId] forbids, itself or through its org, from
 * the [FleetState.accountBlocks] this fleet already holds: the desktop's
 * `forbiddenOf` (account_limits.ts). Both orgs count, as on the hub
 * (`project_orgs_on`): the project's own as [orgOfProject] reads it from the
 * org rules, and [orgId] when the caller knows it (a session row's own, which
 * a host-qualified rule can make another org; review 12-08 w16-3). Where
 * neither can tell, only the project's own blocks count, and the hub still
 * refuses.
 */
fun FleetState.forbiddenAccountsIn(projectId: Long?, orgId: Long? = null): Set<String> {
    if (projectId == null) return emptySet()
    val own = projects.value.firstOrNull { it.id == projectId }?.let { orgs.value.orgOfProject(it) }
    val blocks = accountBlocks.value
    return forbiddenAccounts(blocks, projectId, own) + (orgId?.takeIf { it != own }?.let { forbiddenAccounts(blocks, projectId, it) } ?: emptySet())
}

/** The defaults [FleetState] hands a fake: a hub without the work graph. */
private object NoWork {
    val capabilities: StateFlow<HubCapabilities> = MutableStateFlow(HubCapabilities()).asStateFlow()
    val tickets: StateFlow<List<Ticket>> = MutableStateFlow<List<Ticket>>(emptyList()).asStateFlow()
    val myWork: StateFlow<Set<Long>?> = MutableStateFlow<Set<Long>?>(null).asStateFlow()
    val orgs: StateFlow<OrgDirectory> = MutableStateFlow(OrgDirectory.EMPTY).asStateFlow()
    val accountNames: StateFlow<Map<String, String>> = MutableStateFlow<Map<String, String>>(emptyMap()).asStateFlow()
    val accountBlocks: StateFlow<Map<String, AccountBlocks>> = MutableStateFlow<Map<String, AccountBlocks>>(emptyMap()).asStateFlow()
    val accountUsage: StateFlow<Map<String, AccountUsageSnapshot>> =
        MutableStateFlow<Map<String, AccountUsageSnapshot>>(emptyMap()).asStateFlow()
    val trackers: StateFlow<List<TrackerRow>> = MutableStateFlow<List<TrackerRow>>(emptyList()).asStateFlow()
    val access: StateFlow<MyAccess> = MutableStateFlow(MyAccess.UNKNOWN).asStateFlow()
    val hubContract: StateFlow<Int?> = MutableStateFlow<Int?>(null).asStateFlow()
    val settled: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()
}

/** What [FleetState.downloadChanges] carries for "re-read everything". Download ids start at 1. */
const val ALL_DOWNLOADS_CHANGED: Long = 0L

/** One `session:event` frame: which session's timeline, and what kind of entry. */
data class TimelineFrame(val sessionId: Long, val kind: String, val detail: String? = null)
