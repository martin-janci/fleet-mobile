package dev.claudefleet.mobile.data

import dev.claudefleet.mobile.epochSeconds
import dev.claudefleet.mobile.log.FleetLog
import dev.claudefleet.mobile.ui.ProjectFileNames
import dev.claudefleet.mobile.ui.explain
import dev.claudefleet.mobile.model.AccountBlocks
import dev.claudefleet.mobile.model.AccountUsageSnapshot
import dev.claudefleet.mobile.model.blocks
import dev.claudefleet.mobile.model.HostRow
import dev.claudefleet.mobile.model.LoadLimits
import dev.claudefleet.mobile.model.loadLimitsOf
import dev.claudefleet.mobile.model.MyAccess
import dev.claudefleet.mobile.model.OrgDirectory
import dev.claudefleet.mobile.model.ProjectRow
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.StartProgress
import dev.claudefleet.mobile.model.Ticket
import dev.claudefleet.mobile.model.TrackerRow
import dev.claudefleet.mobile.net.EventStream
import dev.claudefleet.mobile.net.HubCapabilities
import dev.claudefleet.mobile.store.Credentials
import dev.claudefleet.mobile.net.HubClient
import dev.claudefleet.mobile.net.HubError
import dev.claudefleet.mobile.net.HubEvent
import dev.claudefleet.mobile.net.contractVerdict
import dev.claudefleet.mobile.net.isUnknownAction
import dev.claudefleet.mobile.net.sentence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Where the app stands with its hub. */
sealed interface ConnectionStatus {
    /** The stream is up. [hubVersion] is what the `ready` frame named. */
    data class Connected(val hubVersion: String?) : ConnectionStatus

    /**
     * Attempt [attempt] is pending or underway — 1 is the first connect, so a
     * screen that says "reconnecting" should read the attempt, not the name.
     * [reason] is why the last one ended, and is null before the first.
     *
     * [reason] is drawn by `ConnectionBanner` — if it were computed but never
     * read, a person watching the app retry would see a rising counter and
     * never what it was retrying from. It is a sentence from `explain`, not a
     * raw throwable message, for the same reason every other string that
     * reaches a screen is.
     *
     * [reason] is a plain sentence ([connectionReason]); [details] is what
     * `explain` says about the same failure — the exception's kind, an HTTP
     * status — for a Details line and never for the banner's own text.
     */
    data class Reconnecting(val attempt: Int, val reason: String?, val details: String? = null) : ConnectionStatus

    /** Not streaming, and not going to without a nudge. */
    data class Offline(val reason: String) : ConnectionStatus

    /**
     * The hub answered, and this build will not talk to it: its `ready` frame
     * named a wire contract outside
     * [dev.claudefleet.mobile.net.MIN_HUB_CONTRACT]..[dev.claudefleet.mobile.net.MAX_HUB_CONTRACT].
     *
     * Its own state rather than an [Offline] carrying a different sentence,
     * because the two call for opposite behaviour. Offline means "the hub may
     * well be there, keep trying": a session screen probes it, and Send
     * follows that probe. Refused means "the hub is there and must not be
     * used" — a probe would answer `true` and hand a person a Send button for
     * a hub whose shape this build has already decided it cannot read. So
     * [reason] is drawn, nothing is probed, and no tool is called.
     */
    data class Refused(val reason: String) : ConnectionStatus
}

/**
 * The app's picture of the fleet: one snapshot, kept current by the hub's own
 * change stream rather than by polling.
 *
 * Three rules live here:
 *
 *  1. **`ready` means resync.** Anything that happened while the app was away
 *     was never streamed to it, so every connection starts with a full refetch.
 *  2. **`lagged` means resync too.** The hub's subscriber ring overflowed and
 *     it is telling us the picture has a hole in it. Reconnecting and re-listing
 *     is the only honest recovery; patching on is not.
 *  3. **A drop is retried with a growing wait; a 401 is not retried at all.**
 *     Only the operator can issue another token, so hammering a revoked one
 *     costs the phone's battery and the hub's rate limiter for nothing.
 *
 * The snapshot outlives the connection on purpose: `stop()` leaves the last
 * rows in place so a backgrounded app has something to draw on resume, behind
 * whatever banner [status] calls for.
 */
class FleetRepository(
    private val client: HubClient,
    private val events: EventStream,
    private val scope: CoroutineScope,
    /** How long to wait after N consecutive failures. Injectable for tests. */
    private val backoff: (Int) -> Duration = ::reconnectDelay,
    /**
     * What to do when the hub answers 401 — drop the credential and return to
     * Pair.
     *
     * This repository is the one caller that holds a raw [HubClient] rather than
     * going through `AppSession.withClient`, which is where "a 401 drops the
     * credential" lives. Without this it stopped the loop and said so in a
     * banner, and the app sat on a revoked token while the identical 401 through
     * `HubSessionActions` would have routed to Pair. A callback rather than an
     * `AppSession` reference, so the repository still knows nothing about
     * storage and the test can count the calls.
     *
     * Failures are swallowed on purpose: the stream is already going `Offline`
     * and a store that will not clear must not turn that into a crash.
     */
    private val onRevoked: suspend () -> Unit = {},
    /** This device's clock, in unix seconds. Injectable so the skew is testable. */
    private val clock: () -> Long = { epochSeconds() },
    /**
     * The hub's effective settings (`get_settings`), read on every connection
     * and again on each `settings:changed` frame: the notifier's matrix and
     * quiet hours follow a change made on another device while the phone is
     * in a pocket, with no screen composed (reviews w11-4, w13-1).
     */
    private val onFleetSettings: (Map<String, String>) -> Unit = {},
    /** The fleet id each `ready` names, kept so Settings' Hub address can tell this fleet from another (review w18-9). */
    private val onFleetId: (String) -> Unit = {},
    /**
     * The device mode this connection's `tools/list` shows ([listedMode]): an
     * operator may change it after pairing, and no frame says so (review w18-2).
     */
    private val onMode: suspend (String) -> Unit = {},
) : FleetState {
    // Starts empty rather than from a cache: see the "no cold-start cache"
    // deviation in the design appendix — the app's one persistence seam is
    // sized for a credential, not fleet data.
    private val _loadLimits = MutableStateFlow(LoadLimits())
    override val loadLimits: StateFlow<LoadLimits> = _loadLimits.asStateFlow()

    private val _sessions = MutableStateFlow<List<SessionRow>>(emptyList())
    override val sessions: StateFlow<List<SessionRow>> = _sessions.asStateFlow()

    private val _hosts = MutableStateFlow<List<HostRow>>(emptyList())
    override val hosts: StateFlow<List<HostRow>> = _hosts.asStateFlow()

    private val _projects = MutableStateFlow<List<ProjectRow>>(emptyList())
    override val projects: StateFlow<List<ProjectRow>> = _projects.asStateFlow()

    /**
     * The project file names a session's Files tab read this run, which
     * Search everywhere matches (gap plan G7.17); this hub's only, so they go
     * with the repository on a re-pair.
     */
    val projectFiles: ProjectFileNames = ProjectFileNames()

    private val _status = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Offline(NOT_STARTED))
    override val status: StateFlow<ConnectionStatus> = _status.asStateFlow()

    // Written from every `ready` and never cleared: see [FleetState.hubVersion].
    // A drop does not un-see which hub this is, and the next connection's own
    // `ready` overwrites it with whatever is there now.
    private val _hubVersion = MutableStateFlow<String?>(null)
    override val hubVersion: StateFlow<String?> = _hubVersion.asStateFlow()
    private val _clockSkewSeconds = MutableStateFlow(0L)
    override val clockSkewSeconds: StateFlow<Long> = _clockSkewSeconds.asStateFlow()

    // Buffered rather than rendezvous: emitting must never suspend `follow()`
    // waiting on a session screen that may not be open at all. `DROP_OLDEST`
    // is fine because this is a hint to refetch, not the fact itself — a
    // dropped id just means the next one (or the caller's own `ready`/`lagged`
    // resync) carries the same signal.
    private val _sessionChanges = MutableSharedFlow<Long>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val sessionChanges: Flow<Long> = _sessionChanges.asSharedFlow()

    private val _capabilities = MutableStateFlow(HubCapabilities())
    override val capabilities: StateFlow<HubCapabilities> = _capabilities.asStateFlow()

    private val _tickets = MutableStateFlow<List<Ticket>>(emptyList())
    override val tickets: StateFlow<List<Ticket>> = _tickets.asStateFlow()

    private val _myWork = MutableStateFlow<Set<Long>?>(null)
    override val myWork: StateFlow<Set<Long>?> = _myWork.asStateFlow()

    private val _orgs = MutableStateFlow(OrgDirectory.EMPTY)
    override val orgs: StateFlow<OrgDirectory> = _orgs.asStateFlow()

    private val _accountNames = MutableStateFlow<Map<String, String>>(emptyMap())
    override val accountNames: StateFlow<Map<String, String>> = _accountNames.asStateFlow()

    private val _accountBlocks = MutableStateFlow<Map<String, AccountBlocks>>(emptyMap())
    override val accountBlocks: StateFlow<Map<String, AccountBlocks>> = _accountBlocks.asStateFlow()

    private val _accountUsage = MutableStateFlow<Map<String, AccountUsageSnapshot>>(emptyMap())
    override val accountUsage: StateFlow<Map<String, AccountUsageSnapshot>> = _accountUsage.asStateFlow()

    private val _trackers = MutableStateFlow<List<TrackerRow>>(emptyList())
    override val trackers: StateFlow<List<TrackerRow>> = _trackers.asStateFlow()

    private val _access = MutableStateFlow(MyAccess.UNKNOWN)
    override val access: StateFlow<MyAccess> = _access.asStateFlow()

    // False from each `ready` until that connection has read `my_grants` (or
    // learned there is none to read): see [FleetState.accessSettled].
    private val _accessSettled = MutableStateFlow(false)
    override val accessSettled: StateFlow<Boolean> = _accessSettled.asStateFlow()

    private val _hubContract = MutableStateFlow<Int?>(null)
    override val hubContract: StateFlow<Int?> = _hubContract.asStateFlow()

    // Lossy and buffered like `_sessionChanges`: hints to re-read, never the fact.
    private val _settingsChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val settingsChanges: Flow<Unit> = _settingsChanges.asSharedFlow()
    private val _routineRunChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val routineRunChanges: Flow<Unit> = _routineRunChanges.asSharedFlow()

    // Buffered and lossy for the reason `_sessionChanges` is: a timeline
    // entry is news for whichever screen is waiting on one, and emitting must
    // never suspend `follow()`.
    private val _timeline = MutableSharedFlow<TimelineFrame>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val timeline: Flow<TimelineFrame> = _timeline.asSharedFlow()

    // Lossy and buffered like `_sessionChanges`: a hint to re-read the picker's list.
    private val _conversationChanges = MutableSharedFlow<Long>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val conversationChanges: Flow<Long> = _conversationChanges.asSharedFlow()

    // Lossy and buffered like `_sessionChanges`: a hint to re-read, never the fact.
    private val _workChanges = MutableSharedFlow<Long>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val workChanges: Flow<Long> = _workChanges.asSharedFlow()
    private var workTicks = 0L

    // Lossy and buffered like `_sessionChanges`: a hint to re-read, never the fact.
    private val _downloadChanges = MutableSharedFlow<Long>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val downloadChanges: Flow<Long> = _downloadChanges.asSharedFlow()

    // Lossy and buffered like `_sessionChanges`: a hint to re-check, never the fact.
    private val _updateDecisions = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val updateDecisions: Flow<Unit> = _updateDecisions.asSharedFlow()
    private val _confirmChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val confirmChanges: Flow<Unit> = _confirmChanges.asSharedFlow()
    private val _handoffChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val handoffChanges: Flow<Unit> = _handoffChanges.asSharedFlow()

    // Lossy and buffered like `_sessionChanges`: a start's step, for the form waiting on it.
    private val _startProgress = MutableSharedFlow<StartProgress>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val startProgress: Flow<StartProgress> = _startProgress.asSharedFlow()
    private val _repairProgress = MutableSharedFlow<StartProgress>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val repairProgress: Flow<StartProgress> = _repairProgress.asSharedFlow()

    override fun actionMissing(tool: String, action: String) {
        _capabilities.update { it.forgetting(tool, action) }
    }

    override fun rememberTickets(tickets: List<Ticket>) {
        if (tickets.isEmpty()) return
        val fresh = tickets.associateBy { it.id }
        _tickets.update { cached ->
            // One set of known ids, not a scan of the cache per new ticket
            // (thousands x hundreds per page; perf MB-11).
            val known = cached.mapTo(HashSet()) { it.id }
            cached.map { fresh[it.id] ?: it } + tickets.filter { it.id !in known }
        }
    }

    private var job: Job? = null

    /** This connection's `tools/list` and My-work read; replaced on every `ready`. */
    private var discovery: Job? = null

    /** Subscribe, and keep subscribing. Idempotent: a second call is a no-op. */
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch { follow() }
    }

    /** Drop the subscription. The snapshot stays; [status] goes [ConnectionStatus.Offline]. */
    fun stop() {
        val running = job
        job = null
        running?.cancel()
        discovery?.cancel()
        myWorkRead?.cancel()
        usageRead?.cancel()
        settingsRead?.cancel()
        _status.value = ConnectionStatus.Offline(STOPPED)
    }

    /**
     * Wakes a waiting [follow]: the backoff's sleep ends now and the count of
     * failures starts again, so the next attempt is the first one's short wait
     * rather than the 30 s cap. What a HubBanner Retry calls — without it,
     * Retry re-listed over a dead stream and the banner stayed up until the
     * backoff came round on its own. Conflated: a burst of taps is one wake.
     * Starts the loop when it is not running (the lifecycle stopped it).
     */
    override fun reconnectNow() {
        if (job?.isActive != true) {
            start()
            return
        }
        wake.trySend(Unit)
    }

    private val wake = Channel<Unit>(Channel.CONFLATED)

    /**
     * Re-list everything, replacing the snapshot.
     *
     * All or nothing: the flows are written only once every call has answered,
     * so a refresh that fails half way leaves the old picture intact rather than
     * pairing new sessions with stale hosts. Failures are raised, not swallowed
     * — a pull-to-refresh has to be able to say it did not work.
     *
     * The three calls go out together. They were sequential, and this runs on
     * every app open and every reconnect: three round trips at a measured
     * ~105 ms each from the same continent as the hub, on a link where that is
     * the optimistic figure. `coroutineScope` keeps the contract above — the
     * first failure cancels its siblings and is raised before `publish`, so a
     * half-built snapshot still cannot reach the flows.
     */
    override suspend fun refresh() {
        // Every pull gets Sessions' guards (review 12-08 w34-3): a hub this
        // build refused is not re-listed into the snapshot it refused, and a
        // pull while the stream is down also wakes the reconnect loop.
        val now = _status.value
        if (now is ConnectionStatus.Refused) return
        // Only a running loop is woken; a stopped one stays stopped.
        if (now !is ConnectionStatus.Connected && job?.isActive == true) wake.trySend(Unit)
        relist()
        // A pull or a `lagged` resync re-reads *My work* too: which tickets
        // are the person's changes on the tracker, and no frame says so. A
        // `ready` does not come through here — its discovery reads it.
        if (_capabilities.value.work) readMyWorkSoon()
        // And the account reads: no frame repeats a change a `lagged` gap
        // dropped, and a pull is a person asking for fresh limits too.
        readAccountsSoon()
        readAccountUsageSoon()
        readGrantsSoon()
    }

    /**
     * The re-list itself.
     *
     * The ticket cache is emptied by it, not carried over. The cache is newer
     * than the session rows only while every `work:item` frame since it was
     * filled has been applied, and a re-list is exactly the case where some
     * were not — the stream lagged or dropped. Carried over, a stale ticket
     * would be overlaid on rows the re-list just made fresh (the work
     * heading's status, a chip's title). What refills it is whatever next
     * reads tickets: *My work*, or the Tickets sheet.
     */
    private suspend fun relist() {
        // Spent before the re-list, not after: the fresh snapshot is newer
        // than every frame the id points past, so a later resume from it would
        // replay older rows over newer ones. Cleared up front so a refresh
        // that fails still leaves no id promising continuity it cannot give.
        lastEventId = null
        // Every frame applied while this re-list is in flight, so they can be
        // applied again on top of its answer — see [relistsInFlight].
        val applied = mutableListOf<HubEvent.Row>()
        // The picture before the re-list, so a failure after the early
        // sessions publish below can put it back: all or nothing still holds.
        // And this re-list's generation — see [relistGen].
        val (before, gen) = snapshotLock.withLock {
            relistsInFlight += applied
            snapshot() to ++relistGen
        }
        var halfPublished = false
        try {
            coroutineScope {
                val sessions = async { client.listSessions() }
                val hosts = async { client.listHosts() }
                val projects = async { client.listProjects() }
                // Sessions first: they carry what needs a person (a dialog,
                // a stuck pane), and they need not wait for the host and
                // project lists to be drawn.
                val rows = sessions.await()
                snapshotLock.withLock {
                    if (claimPublish(gen)) {
                        publish(applied.fold(snapshot().copy(sessions = rows)) { snapshot, frame -> snapshot.applying(frame) })
                        halfPublished = true
                    }
                }
                val fresh = FleetSnapshot(rows, hosts.await(), projects.await(), tickets = emptyList())
                snapshotLock.withLock {
                    if (claimPublish(gen)) publish(applied.fold(fresh) { snapshot, frame -> snapshot.applying(frame) })
                    halfPublished = false
                    relistsInFlight -= applied
                }
            }
        } catch (t: Throwable) {
            // Hosts or projects failed after the sessions went out: back to the
            // old sessions, with every frame applied since on top of them.
            // Unless a newer re-list has published since: its picture is newer
            // than both.
            if (halfPublished) {
                withContext(NonCancellable) {
                    snapshotLock.withLock {
                        if (claimPublish(gen)) publish(applied.fold(before) { snapshot, frame -> snapshot.applying(frame) })
                    }
                }
            }
            throw t
        } finally {
            withContext(NonCancellable) { snapshotLock.withLock { relistsInFlight -= applied } }
        }
    }

    /**
     * Guards read-modify-write of the snapshot: a frame from [follow] and the
     * answer of a [refresh] running beside it (pull-to-refresh) touch the same
     * flows from different coroutines.
     */
    private val snapshotLock = Mutex()

    /**
     * The generation of the latest re-list started, and of the latest one
     * that published; both under [snapshotLock].
     *
     * Re-lists overlap — a pull-to-refresh beside a `ready`, a `lagged`
     * resync beside either — and answer in any order. The frames applied
     * while one waits are replayed on top of its answer ([relistsInFlight]),
     * but a frame the stream never delivered (the gap that triggered the
     * newer re-list) is not: an older answer landing last would put back a
     * session the newer one had already seen killed. So a re-list publishes
     * only while no newer one has.
     */
    private var relistGen = 0L
    private var publishedGen = 0L

    /** Whether re-list [gen] may publish now, claiming it if so. Call under [snapshotLock]. */
    private fun claimPublish(gen: Long): Boolean {
        if (gen < publishedGen) return false
        publishedGen = gen
        return true
    }

    /**
     * One list per re-list in flight, collecting every frame applied while it
     * waits on the hub.
     *
     * A re-list answers rows the hub read *before* those frames were applied,
     * so publishing it as-is rolled them back — a session killed in that
     * window came back, and nothing would ever remove it again, because
     * `session:killed` is the last frame a session gets. The frames are
     * applied again on top of the fresh rows instead. Replaying one the rows
     * already include is harmless: each frame carries its whole row, in hub
     * order, so the last one applied is the newest.
     */
    private val relistsInFlight = mutableListOf<MutableList<HubEvent.Row>>()

    /**
     * The `id:` of the last row frame applied to the snapshot, which the next
     * connection sends as `Last-Event-ID` so a dropped stream costs the frames
     * it missed instead of a full re-list (61 KB and three round trips,
     * measured, on every lift, tunnel and app switch).
     *
     * Taken from what [follow] APPLIED, not from what the transport read: a
     * frame read into a buffer and lost with the connection must not be
     * counted as seen. [refresh] clears it.
     */
    private var lastEventId: String? = null

    /** The connection just closed was ended by a `lagged` frame (see [follow]). */
    private var lagged = false

    /**
     * `lagged` endings in a row; reset by any other ending, and by a
     * connection that lived [LAG_STREAK_FORGET_SECONDS] past its `ready`:
     * two lags hours apart are not a phone that keeps falling behind
     * (review w18-4).
     */
    private var lagStreak = 0

    /** When this connection's `ready` was applied ([clock]); null before it. */
    private var readyAt: Long? = null

    private suspend fun follow() {
        var failures = 0
        var reason: String? = null
        var details: String? = null
        // The first attempt, announced once. Every later one is announced by
        // the line at the foot of the loop, before the wait — which is where it
        // has to be, so the banner names the attempt a person is waiting
        // *through* rather than only after the wait is over. This used to be
        // published at the head of the loop as well, with the same `failures`
        // and the same `reason`: an identical value into a `StateFlow`, which
        // conflates it, on every iteration but the first.
        _status.value = ConnectionStatus.Reconnecting(1, null)
        while (true) {
            try {
                // Set once this connection's `ready` names a contract this
                // build does not trust, and never cleared for the rest of
                // this `collect` — every later frame on the SAME connection
                // is then a no-op. Reset to false on every new attempt
                // (declared inside the loop body, not above it) so a fresh
                // connection — one that might carry an upgraded hub, or run
                // against an upgraded app — gets its own fair verdict rather
                // than inheriting the last one's refusal.
                var contractRefused = false
                lagged = false
                readyAt = null
                events.connect(lastEventId).collect { event ->
                    if (contractRefused) return@collect
                    when (event) {
                        is HubEvent.Ready -> {
                            // Before the contract verdict, deliberately: a
                            // refused hub is still a hub whose version a
                            // screen may want to name, and this is the only
                            // frame that carries it.
                            _hubVersion.value = event.version
                            event.fleetId?.let(onFleetId)
                            val refusal = contractVerdict(event.contract).sentence()
                            if (refusal != null) {
                                // Not a transport failure — the hub answered
                                // fine, just with a contract this build (or
                                // that hub) is on the wrong side of. Skip the
                                // resync and ignore every later frame of this
                                // connection; the reconnect/backoff loop below
                                // is untouched, so an upgrade on either side
                                // is picked up the next time it connects.
                                contractRefused = true
                                // Forget what the LAST hub let this token do.
                                // Discovery is skipped on a refused hub, and
                                // the work screens gate on capabilities alone:
                                // left in place, the previous connection's
                                // `work_link` would keep Confirm, Start and
                                // Resume live against a hub this build has
                                // just decided not to call. A My work read
                                // still in flight would refill `myWork`.
                                discovery?.cancel()
                                myWorkRead?.cancel()
                                _capabilities.value = HubCapabilities()
                                _myWork.value = null
                                _orgs.value = OrgDirectory.EMPTY
                                _accountNames.value = emptyMap()
                                _accountBlocks.value = emptyMap()
                                _accountUsage.value = emptyMap()
                                _trackers.value = emptyList()
                                grantsRead?.cancel()
                                _access.value = MyAccess.UNKNOWN
                                _hubContract.value = null
                                _status.value = ConnectionStatus.Refused(refusal)
                                return@collect
                            }
                            // Reset AFTER the refetch, not before. A connection
                            // is not a success until the resync it exists for
                            // has worked: a hub whose `/events` answers and
                            // whose `/mcp` does not used to zero the count on
                            // every `ready`, so the wait never grew past its
                            // first step and the phone reconnected once a second
                            // for as long as the half-outage lasted.
                            // A hub that honoured `Last-Event-ID` replays what
                            // this app missed as ordinary row frames, so there
                            // is nothing to re-list. Anything short of a clear
                            // yes — `false`, or a hub that cannot resume — is
                            // the old path.
                            if (event.resumed != true) relist()
                            failures = 0
                            readyAt = clock()
                            // A wake left over from before this connection is
                            // spent here, not before the next wait: one sent
                            // while an attempt was in flight (Retry, signal
                            // back) is a real request, and used to be thrown
                            // away when that attempt failed (review w18-5).
                            wake.tryReceive()
                            // A `lagged` reconnect leaves `status` Connected,
                            // so no screen sees a transition to re-read on.
                            val wasConnected = _status.value is ConnectionStatus.Connected
                            // This connection has not read `my_grants` yet.
                            _accessSettled.value = false
                            // Re-measured per connection, so a device whose
                            // clock is corrected by NTP heals on the next
                            // reconnect rather than staying wrong until a
                            // restart. A hub that sends no `now` leaves the
                            // last reading alone rather than zeroing it.
                            event.now?.let { _clockSkewSeconds.value = it - clock() }
                            _hubContract.value = event.contract
                            _status.value = ConnectionStatus.Connected(event.version)
                            FleetLog.info("stream", "connected to the hub (${event.version})")
                            _sessionChanges.tryEmit(ALL_SESSIONS_CHANGED)
                            _downloadChanges.tryEmit(ALL_DOWNLOADS_CHANGED)
                            // The hole a lag reports is where `work:*`,
                            // `confirm:changed` and `handoff:changed` frames
                            // were lost, and the hub replays none to a device:
                            // the work screens re-read (review w18-4). An
                            // ordinary reconnect has its status transition.
                            if (wasConnected) {
                                _workChanges.tryEmit(++workTicks)
                                _confirmChanges.tryEmit(Unit)
                                _handoffChanges.tryEmit(Unit)
                                _updateDecisions.tryEmit(Unit)
                            }
                            _settingsChanges.tryEmit(Unit)
                            _routineRunChanges.tryEmit(Unit)
                            discover()
                        }
                        is HubEvent.Lagged -> {
                            // The hub closes the stream right after this
                            // frame, and the reconnect below resyncs: a
                            // replay when the hub still holds what was
                            // missed, else a re-list on `ready`. Re-listing
                            // here as well paid for the whole fleet twice
                            // before the next status frame was applied.
                            lagged = true
                        }
                        is HubEvent.Row -> {
                            snapshotLock.withLock {
                                publish(snapshot().applying(event))
                                relistsInFlight.forEach { it += event }
                                event.id?.let { lastEventId = it }
                            }
                            event.sessionId()?.let { _sessionChanges.tryEmit(it) }
                            event.conversationsSessionId()?.let { _conversationChanges.tryEmit(it) }
                            event.timelineFrame()?.let { _timeline.tryEmit(it) }
                            // Any `work:*` frame — `work:changed` above all,
                            // which changes nothing in the snapshot and
                            // exists only to say "re-read". An unknown kind
                            // stays a no-op for the snapshot either way.
                            if (event.isWorkFrame()) _workChanges.tryEmit(++workTicks)
                            if (event.isAccountUsageFrame()) readAccountUsageSoon()
                            if (event.isAccountFrame()) readAccountsSoon()
                            if (event.isGrantFrame()) readGrantsSoon()
                            if (event.isUpdateDecisionFrame()) _updateDecisions.tryEmit(Unit)
                            if (event.isConfirmFrame()) _confirmChanges.tryEmit(Unit)
                            if (event.isHandoffFrame()) _handoffChanges.tryEmit(Unit)
                            if (event.isSettingsFrame()) {
                                readFleetSettingsSoon()
                                _settingsChanges.tryEmit(Unit)
                            }
                            if (event.isRoutineRunFrame()) _routineRunChanges.tryEmit(Unit)
                            event.downloadId()?.let { _downloadChanges.tryEmit(it) }
                            event.startProgress()?.let { _startProgress.tryEmit(it) }
                            event.repairProgress()?.let { _repairProgress.tryEmit(it) }
                        }
                    }
                }
                reason = STREAM_CLOSED
                details = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: HubError.Unauthorized) {
                _status.value = ConnectionStatus.Offline(REVOKED_CREDENTIAL_REASON)
                try {
                    onRevoked()
                } catch (_: Exception) {
                    // Already Offline and already giving up; see the KDoc.
                }
                return
            } catch (t: Throwable) {
                // `explain(t)`, not `t.message`. This was a SECOND
                // throwable-to-words mapping, which is the one thing `explain`
                // exists to prevent: an unexpected throwable's own message
                // walking onto the screen. It mattered little while `reason`
                // was never drawn; now that the banner shows it, it is the
                // difference between a sentence written for a person and
                // whatever a library author put in a constructor.
                //
                // And now not `explain(t)` on the banner either: that names
                // the exception's class and the HTTP status, which belongs
                // under Details. The banner gets a sentence.
                reason = connectionReason(t)
                details = explain(t)
            }
            // Fell behind, not fell over: the hub is fine and the stream
            // only needs reopening, so no backoff — every second here is a
            // second of status frames (a dialog going up) nobody applies.
            // Once or twice: a phone that keeps falling behind gets the
            // ordinary backoff, not a reconnect loop.
            if (lagged && readyAt?.let { clock() - it >= LAG_STREAK_FORGET_SECONDS } == true) lagStreak = 0
            if (lagged && ++lagStreak <= LAG_RECONNECTS_WITHOUT_BACKOFF) {
                lagged = false
                continue
            }
            if (!lagged) lagStreak = 0
            lagged = false
            failures += 1
            _status.value = ConnectionStatus.Reconnecting(failures + 1, reason, details)
            FleetLog.warn("stream", "reconnecting, attempt ${failures + 1}: ${details ?: reason ?: "the stream ended"}")
            // A wake sent while the attempt above was in flight ends this
            // wait at once; one from before the stream came up was spent at
            // its `ready` (review w18-5).
            if (withTimeoutOrNull(backoff(failures)) { wake.receive() } != null) {
                failures = 0
                _status.value = ConnectionStatus.Reconnecting(1, reason, details)
            }
        }
    }

    /**
     * Ask the hub what this token may call, then — when it has the work graph
     * and a tracker — which tickets are *My work*.
     *
     * Once per connection, off the stream's own coroutine: it is a second
     * opinion on features, not part of the resync, so a slow `tools/list`
     * must not hold `Connected` back and a failed one must not tear the
     * stream down. A failure reads as the old hub — every work feature
     * hidden — which is the safe answer; the next `ready` asks again.
     * `missing` actions reset here with the rest, because a reconnect may be
     * to an upgraded hub.
     */
    private fun discover() {
        discovery?.cancel()
        discovery = scope.launch {
            catalogAnswered = false
            val caps = readCapabilities()
            _capabilities.value = caps
            // Only from a list the hub answered just now, and only from a hub
            // known to list per mode: a failed read says nothing about it.
            if (catalogAnswered && (_hubContract.value ?: 0) >= MODE_LISTED_CONTRACT) {
                listedMode(caps.tools)?.let { mode ->
                    try {
                        onMode(mode)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        // A store that will not write keeps the mode it has.
                    }
                }
            }
            if (HubCapabilities.GET_SETTINGS in caps.tools) {
                readFleetSettingsSoon()
            } else if (catalogAnswered) {
                // The hub answered and this token has no `get_settings` (an
                // org-bound device, an older hub): no matrix is this hub's,
                // so one read under another pairing is dropped (review w41-3).
                settingsRead?.cancel()
                _loadLimits.value = LoadLimits()
                onFleetSettings(emptyMap())
            }
            myWorkRead?.cancel()
            // Three independent reads, side by side rather than one after
            // another: on a resume they are round trips before the account
            // chips and the Inbox's access settle (review r16). Usage goes
            // through the cancellable read, so a frame's newer read started
            // meanwhile is never overwritten by this older answer.
            readAccountUsageSoon()
            coroutineScope {
                launch { _orgs.value = readOrgs(caps) }
                launch { _accountNames.value = readAccountNames(caps) }
                launch {
                    // Settled on an answer, or on a catalog the hub answered
                    // that lists no `my_grants`. A read that fails is tried
                    // again before the notifier is let look with whatever
                    // was known: a hub that keeps failing must still alert
                    // (review r5-08-4).
                    for (wait in GRANTS_RETRY_MS) {
                        if (wait > 0) delay(wait)
                        if (!caps.myGrants) {
                            if (catalogAnswered) _access.value = MyAccess.UNKNOWN
                            break
                        }
                        val read = readGrantsOrNull() ?: continue
                        _access.value = read
                        break
                    }
                    // Read, or nothing to read: the notifier may look now (reviews w11-5, w05-1).
                    _accessSettled.value = true
                }
            }
            if (!caps.work) _trackers.value = emptyList()
            _myWork.value = if (caps.work) readMyWork() else null
        }
    }

    /**
     * `tools/list`, with a second and third try on a failure that says
     * nothing about the hub (a dropped connection, a timeout, a 5xx). One
     * flaky read used to wipe every capability until the next `ready`, which
     * on a healthy stream can be hours: Control read "not offered", Missions
     * vanished. A hub that answers and refuses (no `tools/list`) is the old
     * hub, at once; a hub that never answers keeps what this connection's
     * last read found, else the old hub's nothing.
     */
    private suspend fun readCapabilities(): HubCapabilities {
        var last: Throwable? = null
        for (wait in CATALOG_RETRY_MS) {
            if (wait > 0) delay(wait)
            try {
                return HubCapabilities.of(client.toolCatalog()).also { catalogAnswered = true }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (!isTransientHubFailure(t)) return HubCapabilities()
                last = t
            }
        }
        return if (last != null && _capabilities.value.tools.isNotEmpty()) _capabilities.value else HubCapabilities()
    }

    /** [readCapabilities]'s last answer came from the hub, not from a failure's fallback. */
    private var catalogAnswered = false

    /** A `get_settings` read in flight; a newer `settings:changed` replaces it. */
    private var settingsRead: Job? = null

    private fun readFleetSettingsSoon() {
        settingsRead?.cancel()
        settingsRead = scope.launch {
            delay(SIGNAL_COALESCE_MS)
            val values = try {
                client.settingValues()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Keep what the last read found: a blip is not "no matrix".
                return@launch
            }
            // The fleet's `health.*` limits, for every host's load (review 12-08 w54-5).
            _loadLimits.value = loadLimitsOf(values)
            onFleetSettings(values)
        }
    }

    /** A *My work* read in flight from [refresh]; a newer read replaces it. */
    private var myWorkRead: Job? = null

    private fun readMyWorkSoon() {
        myWorkRead?.cancel()
        myWorkRead = scope.launch {
            _orgs.value = readOrgs(_capabilities.value)
            _myWork.value = readMyWork()
        }
    }

    /**
     * The org directory, when the hub lists `work orgs`; empty otherwise, and
     * on a failed read — labels and a filter a person can do without, so a
     * failure hides them rather than saying anything. A hub whose `action` is
     * a free string and that does not know `orgs` has it forgotten for the
     * connection, as every other work action is.
     */
    private suspend fun readOrgs(caps: HubCapabilities): OrgDirectory {
        if (!caps.has(HubCapabilities.WORK, ORGS)) return OrgDirectory.EMPTY
        return try {
            OrgDirectory.of(client.workOrgs())
        } catch (e: CancellationException) {
            throw e
        } catch (e: HubError.Tool) {
            if (e.isUnknownAction()) actionMissing(HubCapabilities.WORK, ORGS)
            OrgDirectory.EMPTY
        } catch (_: Throwable) {
            OrgDirectory.EMPTY
        }
    }

    /** A `my_grants` read in flight; a newer `grant:changed` replaces it. */
    private var grantsRead: Job? = null

    private fun readGrantsSoon() {
        grantsRead?.cancel()
        grantsRead = scope.launch {
            delay(SIGNAL_COALESCE_MS)
            _access.value = readGrants(_capabilities.value)
        }
    }

    /**
     * Who this person is and what is shared with them, when the hub lists
     * `my_grants`; [MyAccess.UNKNOWN] otherwise. A failed read keeps the last
     * answer rather than dropping to UNKNOWN: unknown gates nothing, so
     * forgetting a watch grant on a blip would light up a Send the hub will
     * refuse.
     */
    /** One `my_grants` read; null when it did not answer. */
    private suspend fun readGrantsOrNull(): MyAccess? = try {
        MyAccess.of(client.myGrants())
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

    private suspend fun readGrants(caps: HubCapabilities): MyAccess {
        if (!caps.myGrants) return MyAccess.UNKNOWN
        return try {
            MyAccess.of(client.myGrants())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            _access.value
        }
    }

    /** An `account_usage` read in flight; a newer frame replaces it. */
    private var usageRead: Job? = null

    private fun readAccountUsageSoon() {
        usageRead?.cancel()
        usageRead = scope.launch {
            delay(SIGNAL_COALESCE_MS)
            _accountUsage.value = readAccountUsage(_capabilities.value)
        }
    }

    /** A `list_accounts` read in flight; a newer `account:*` frame replaces it. */
    private var accountsRead: Job? = null

    private fun readAccountsSoon() {
        accountsRead?.cancel()
        accountsRead = scope.launch { _accountNames.value = readAccountNames(_capabilities.value) }
    }

    /**
     * Every account's last usage reading by uuid, when the hub lists
     * `account_usage`; empty otherwise. A failed read keeps the last answer,
     * as [readGrants] does: a blip must not drop a paused row's reset time.
     */
    private suspend fun readAccountUsage(caps: HubCapabilities): Map<String, AccountUsageSnapshot> {
        if (!caps.accountUsage) return emptyMap()
        return try {
            client.accountUsage().associateBy { it.accountUuid }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            _accountUsage.value
        }
    }

    /**
     * Account labels by uuid, when the hub lists `list_accounts`; empty
     * otherwise. A failed read keeps the last answer rather than dropping
     * every row's account chip.
     */
    private suspend fun readAccountNames(caps: HubCapabilities): Map<String, String> {
        if (!caps.accounts) {
            _accountBlocks.value = emptyMap()
            return emptyMap()
        }
        return try {
            val rows = client.listAccounts()
            // The same read says what each account is kept off ([accountBlocks]).
            _accountBlocks.value = rows.associate { it.uuid to it.blocks() }.filterValues { !it.isEmpty }
            rows.associate { it.uuid to it.label }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            _accountNames.value
        }
    }

    /**
     * The item ids in the hub's *My work* view, or null when there is none to
     * ask for — no tracker — or the read failed, which hides the chip rather
     * than filtering the list to nothing. The tickets it answers refill the
     * cache. The tracker list it asks first is kept as [trackers], for the
     * state a ticket's tracker is in; a failed read empties it rather than
     * leaving an old state standing.
     */
    private suspend fun readMyWork(): Set<Long>? = try {
        val connected = client.workTrackers()
        _trackers.value = connected
        if (connected.isEmpty()) {
            null
        } else {
            client.workTickets(MY_WORK).also { rememberTickets(it) }.map { it.id }.toSet()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        _trackers.value = emptyList()
        null
    }

    private fun snapshot() = FleetSnapshot(_sessions.value, _hosts.value, _projects.value, _tickets.value)

    private fun publish(snapshot: FleetSnapshot) {
        _sessions.value = snapshot.sessions
        _hosts.value = snapshot.hosts
        _projects.value = snapshot.projects
        _tickets.value = snapshot.tickets
    }

    internal companion object {
        /** The status before [start]: offline, but not for any reason the person needs to read. */
        const val NOT_STARTED = "not connected yet"
        private const val STREAM_CLOSED = "The hub closed the connection."

        /**
         * How long a signal frame (`grant`, `account_usage`) waits before its
         * re-read. Each new frame cancels the waiting read, so a burst of K
         * frames costs the hub one call, not K (review r16).
         */
        const val SIGNAL_COALESCE_MS = 250L
    }
}

/**
 * Why the stream dropped, as a sentence a person can read: no exception
 * class, no HTTP status, no `E_*` code — those are [explain]'s, for Details.
 */
internal fun connectionReason(t: Throwable): String = when (t) {
    is HubError.Transport -> "Can't reach the hub from this network."
    is HubError.Http -> "The hub answered with an error."
    is HubError.Tool -> "The hub refused the connection."
    // The allowed-hosts refusal (a 403): no retry can fix it (review w16-5).
    is HubError.Forbidden -> "The hub refused this address. Only its operator can allow it."
    is HubError -> "The hub's answer could not be read."
    else -> "The connection dropped."
}

/**
 * The reason [FleetRepository.stop] publishes — the lifecycle put the stream
 * down on purpose, so nothing is coming and nothing should be tried.
 *
 * Out here rather than in the repository's private companion because a screen
 * has to be able to tell this Offline apart from the ones worth probing
 * through: `SessionViewModel` does not ping a hub the app itself has stopped
 * talking to. One constant, compared against, rather than the same four words
 * written down twice.
 */
internal const val STOPPED = "not connected"

/**
 * Not a real session id: the signal a `ready` or `lagged` resync emits on
 * [FleetRepository.sessionChanges] once its `refresh()` has landed, since a
 * full snapshot has no per-row events of its own for a screen to key on.
 *
 * A resync can touch far more rows than `sessionChanges`'s 16-slot buffer
 * holds, so `tryEmit`-ing every id in the fresh snapshot could have that
 * buffer's own `DROP_OLDEST` silently drop the one id an open session screen
 * is actually filtering for. One sentinel per resync avoids that: it never
 * scales with the snapshot's size, and dropping an *older*, undelivered copy
 * of it changes nothing, since a newer one carries the identical instruction.
 * `SessionViewModel` treats it as "refetch me too," alongside its own id.
 */
internal const val ALL_SESSIONS_CHANGED: Long = Long.MIN_VALUE

/** The hub's view name for the tickets assigned to the tracker account. */
internal const val MY_WORK = "mine"

/** The `work` action that lists the organisations (claude-fleet M5). */
internal const val ORGS = "orgs"

/** The first wait, after one failure. */
internal val BASE_RECONNECT_DELAY = 1.seconds

/**
 * The longest wait between attempts. A phone that has been out of signal for an
 * hour should notice the hub within half a minute of coming back, and half a
 * minute of idle radio is cheap.
 */
internal val MAX_RECONNECT_DELAY = 30.seconds

/**
 * How long to wait after [failures] consecutive failed connections: 1 s, 2 s,
 * 4 s, 8 s, 16 s, then [MAX_RECONNECT_DELAY] forever.
 *
 * Deterministic, with no jitter. One phone reconnecting to one hub is not a
 * thundering herd, and a fixed schedule is one a test can assert exactly.
 */
/** The waits before each `tools/list` try: at once, then 1 s, then 4 s. */
internal val CATALOG_RETRY_MS: List<Long> = listOf(0L, 1_000L, 4_000L)

/** A failure that says nothing about what the hub offers: the call may well work again. */
internal fun isTransientHubFailure(t: Throwable): Boolean =
    t is HubError.Transport || (t is HubError.Http && t.status >= 500)

internal fun reconnectDelay(failures: Int): Duration {
    val doublings = (failures - 1).coerceIn(0, 5)
    return minOf(BASE_RECONNECT_DELAY * (1 shl doublings), MAX_RECONNECT_DELAY)
}

/** The waits before each `my_grants` try of a connection: at once, then 1 s, then 4 s. */
internal val GRANTS_RETRY_MS: List<Long> = listOf(0L, 1_000L, 4_000L)

/** How long a connection lives past its `ready` before an earlier `lagged` ending is forgotten. */
internal const val LAG_STREAK_FORGET_SECONDS: Long = 60

/**
 * The hub contract from which [listedMode] is trusted: a hub that lists
 * `tools/list` per device mode (`mode_allows_tool`). An older one is left
 * with the mode pairing stored.
 */
internal const val MODE_LISTED_CONTRACT: Int = 15

/**
 * The device mode a `tools/list` answer shows (review w18-2): the hub lists a
 * tool only to a mode that may call it, so `new_session` or `queue_prompt`
 * means `full`, `send_prompt` without them `answer` (it takes only a dialog
 * key from such a device), and neither `readonly`. Null for an empty list,
 * which says nothing.
 */
internal fun listedMode(tools: Set<String>): String? = when {
    tools.isEmpty() -> null
    HubCapabilities.NEW_SESSION in tools || HubCapabilities.QUEUE_PROMPT in tools -> Credentials.FULL
    HubCapabilities.SEND_PROMPT in tools -> Credentials.ANSWER
    else -> Credentials.READONLY
}

/** How many `lagged` endings in a row reconnect at once, before the ordinary backoff applies. */
internal const val LAG_RECONNECTS_WITHOUT_BACKOFF: Int = 2
