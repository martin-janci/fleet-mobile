package dev.claudefleet.mobile.data

import dev.claudefleet.mobile.model.HostHealthPing
import dev.claudefleet.mobile.model.HostRow
import dev.claudefleet.mobile.model.diskUsedPct
import dev.claudefleet.mobile.model.memUsedPct
import dev.claudefleet.mobile.model.withHealth
import dev.claudefleet.mobile.model.ProjectRow
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.StartProgress
import dev.claudefleet.mobile.model.Ticket
import dev.claudefleet.mobile.net.HubEvent
import dev.claudefleet.mobile.net.json
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.long
import kotlin.math.roundToInt

/** What the app knows about the fleet at one moment. */
data class FleetSnapshot(
    val sessions: List<SessionRow> = emptyList(),
    val hosts: List<HostRow> = emptyList(),
    /** Not drawn on their own: what names the groups the session list is cut into. */
    val projects: List<ProjectRow> = emptyList(),
    /**
     * Tracker tickets the app has been shown — by `work { tickets }` or
     * `lookup` — kept current by `work:item` frames. A cache, not a view:
     * which ones a sheet lists is the view's answer; this only makes what it
     * lists fresh.
     */
    val tickets: List<Ticket> = emptyList(),
)

/**
 * The event kinds the snapshot acts on, and therefore what the stream asks the
 * hub for with `?kinds=`.
 *
 * The hub publishes a dozen (`EVENT_KINDS` in `crates/fleet-core/src/events.rs`);
 * a phone draws four of them. `work` is harmless to ask an older hub for — the
 * route ignores kinds it does not know — and a session's primary work rides
 * `session:updated`, so only the ticket cache needs it. `HubEventStream`'s default carries the same list
 * and a test on each side pins it, so the filter and the applier cannot drift
 * apart — a filter that is too narrow leaves rows quietly stale, and one that
 * is too wide spends a phone's radio on frames that get dropped.
 */
val SNAPSHOT_EVENT_KINDS: List<String> = listOf("session", "host", "project", "work")

/**
 * Kinds that change nothing in the snapshot and are subscribed to only as a
 * signal to re-read: `download` (`download:changed { id }`, claude-fleet
 * file downloads) tells the Files tab to ask `list_downloads` again;
 * `account_usage` (`account_usage:updated`) re-reads the accounts' usage,
 * because `?fields=` projects its payload to the row fields; `grant`
 * re-reads `my_grants`; `account` (`account:upserted`, a new account or a
 * nickname change) re-reads `list_accounts`; `update` (`update:decision`,
 * the hub's update decision for some client moved) asks `/update/check`
 * again; `confirm` (`confirm:changed`, an empty object) says a call is
 * waiting for a person, or was answered, so Control's queue is read at once
 * rather than on its poll; `handoff` (`handoff:changed`) likewise says
 * Control's handoff receipts moved (review w19-5); `settings`
 * (`settings:changed`) re-reads `get_settings`, so the notification matrix
 * and quiet hours follow a change made on another device (reviews w11-4,
 * w13-1); `run` (`run:changed`, a routine's run moved) re-reads the Inbox's
 * Failed routines (review w05-7). A hub that does not know the kind ignores
 * it in `?kinds=`.
 *
 * Kept apart from [SNAPSHOT_EVENT_KINDS] so that list still means "what the
 * snapshot applies" — `FleetSnapshotTest` holds every entry of it to changing
 * the snapshot, which a signal never does.
 */
val SIGNAL_EVENT_KINDS: List<String> =
    listOf("download", "account_usage", "grant", "account", "update", "confirm", "handoff", "settings", "run")

/**
 * Kinds that carry a fact a screen waits on and the snapshot does not keep:
 * `start` (`start:progress`, claude-fleet redesign step 5.13), the steps of a
 * `new_session` this phone started with a `start_token`. The frame carries
 * the token, the step and its state, nothing else; the New session form
 * reads it from [FleetState.startProgress]. `repair` (`repair:progress`,
 * hub contract 17) is the same for a `repair_session` this phone sent with a
 * `progress_token`: the session's repair loader ticks from
 * [FleetState.repairProgress]. A hub that does not know a kind ignores it in
 * `?kinds=`.
 */
val PROGRESS_EVENT_KINDS: List<String> = listOf("start", "repair")

/** Everything the stream asks the hub for with `?kinds=`. */
val STREAM_EVENT_KINDS: List<String> = SNAPSHOT_EVENT_KINDS + SIGNAL_EVENT_KINDS + PROGRESS_EVENT_KINDS

/**
 * The payload keys the snapshot decodes, and therefore what the stream asks
 * the hub for with `?fields=`.
 *
 * A hub session row is about 1.2 KB and this app reads roughly a third of it;
 * the rest is decoded and dropped, around twelve hundred times an hour. The
 * hub projects a frame's payload to these names before writing it.
 *
 * **Derived, never written down.** The list is the union of what the four row
 * serializers declare, so it cannot drift from what `applying` decodes the way
 * a hand-kept literal would. The union matters because `?fields=` is one list
 * for every frame on the connection: a session-shaped list would project a
 * `host:probed` payload down to nothing, and the failure would be a host row
 * that quietly stopped updating — no error, no log line, just a stale screen.
 *
 * The removal frames (`{"id": n}`, `{"alias": "…"}`) need no entry of their
 * own: both keys are already fields of the rows they remove. `FleetSnapshotTest`
 * pins that by filtering a realistic payload of every event name through this
 * set and asserting the snapshot still changes.
 */
val SNAPSHOT_PAYLOAD_FIELDS: List<String> =
    listOf(
        SessionRow.serializer().descriptor,
        HostRow.serializer().descriptor,
        ProjectRow.serializer().descriptor,
        Ticket.serializer().descriptor,
    )
        .flatMap { d -> (0 until d.elementsCount).map { d.getElementName(it) } }
        .distinct()
        .sorted()

/**
 * The keys of a `host:pinged` frame that are no field of [HostRow]: the
 * nested `health` sample (which [HostRow] keeps flattened) and the stamp of
 * the last Claude version check. Written down, because no serializer here
 * declares them — the ping is read field by field ([applyPing]) — and the
 * hub's projection keeps top-level keys only, so without `health` every
 * ping arrived with its load stripped.
 */
internal val PING_PAYLOAD_FIELDS: List<String> = listOf("claude_version_at", "health")

/**
 * The keys of a `session:event` frame ([timelineFrame]) and of a
 * `session:conversations` one that no row declares: the session they are
 * about and the entry's detail. Without them the projection sent
 * `{"id":…,"kind":…}`, and the handover status and the open session's
 * refresh on a timeline entry never fired (review w06-new-1).
 */
internal val TIMELINE_PAYLOAD_FIELDS: List<String> = listOf("session_id", "detail")

/**
 * What the stream asks the hub for with `?fields=`: [SNAPSHOT_PAYLOAD_FIELDS],
 * the keys of a `start:progress` frame ([StartProgress]), derived the same
 * way, [PING_PAYLOAD_FIELDS] and [TIMELINE_PAYLOAD_FIELDS]. `?fields=` is one list for every frame, so
 * a progress frame projected to the row fields alone would arrive as `{}`.
 */
val STREAM_PAYLOAD_FIELDS: List<String> =
    (
        SNAPSHOT_PAYLOAD_FIELDS +
            StartProgress.serializer().descriptor.let { d -> (0 until d.elementsCount).map { d.getElementName(it) } } +
            PING_PAYLOAD_FIELDS +
            TIMELINE_PAYLOAD_FIELDS
    )
        .distinct()
        .sorted()

/**
 * Apply one row event, returning the snapshot it produces.
 *
 * Pure: no coroutines, no transport, no clock. Returns *this very instance*
 * when the event changes nothing, so a caller can tell a no-op from a change
 * without comparing lists.
 *
 * The payloads are what `RowChange::payload()` builds — the whole store row for
 * a create/update/probe, and `{"id": n}` / `{"alias": "…"}` for a removal.
 * Anything that does not fit is ignored rather than thrown: a hub that grows a
 * variant must not corrupt what is already on screen, and a live stream is not
 * worth tearing down over one bad frame.
 */
fun FleetSnapshot.applying(event: HubEvent.Row): FleetSnapshot = when (event.name) {
    "session:created", "session:updated" -> upsertSession(event.payload)
    "session:killed" -> removeSession(event.payload)
    "host:added", "host:probed" -> upsertHost(event.payload)
    "host:pinged" -> applyPing(event.payload)
    "host:removed" -> removeHost(event.payload)
    "project:updated" -> upsertProject(event.payload)
    "work:item" -> upsertTicket(event.payload)
    "work:tracker_removed" -> trackerRemoved(event.payload)
    // `work:tracker` (a tracker's own state) and `work:changed` (the Work
    // view's structure, ids only — see `FleetState.workChanges`) change
    // nothing drawn from the snapshot.
    else -> this
}

/**
 * The id of the session a `session:*` row event names, or null for any other
 * kind — `host:probed`, `project:updated` — and for a `session:*` frame whose
 * payload does not carry one.
 *
 * What lets a session screen tell "the hub reported a change for the session
 * I have open" from every other row event on the same stream, without
 * decoding the row into a [dev.claudefleet.mobile.model.SessionRow] first.
 *
 * Two frames on that prefix are not a row, and both were read wrong:
 *
 * - **`session:event`** is a timeline entry, where `id` is the
 *   `session_events` rowid — a number in the millions — and the session is in
 *   `session_id`. Reading `id` there meant the open screen never refreshed on
 *   a real timeline entry, and pushed a nonexistent id into the change flow.
 * - **an `mcp_call` timeline entry** says somebody called a tool, which
 *   includes this app's own reads. Taking it as a change is a loop: a read
 *   produces a frame, the frame triggers a read. Recent hubs no longer
 *   announce read-only calls at all, but an older one does, and one client
 *   spinning against it is not a failure mode worth leaving open.
 */
fun HubEvent.Row.sessionId(): Long? = when {
    !name.startsWith("session:") -> null
    name == "session:event" ->
        if (payload.text("kind") == "mcp_call") null else payload.number("session_id")
    // Not a row: it says the session's list of conversations changed ([conversationsSessionId]).
    name == "session:conversations" -> null
    else -> payload.number("id")
}

/** The session whose conversations a `session:conversations` frame says changed (`{"session_id": n}`), or null. */
fun HubEvent.Row.conversationsSessionId(): Long? =
    if (name == "session:conversations") payload.number("session_id") else null

/**
 * A `work:*` frame: what makes the Work view re-read. `work:changed`
 * (claude-fleet M14: a placement, rule, view or org changed; ids only) is
 * the one the snapshot itself ignores — [applying] leaves it a no-op.
 */
fun HubEvent.Row.isWorkFrame(): Boolean = name.startsWith("work:")

/** An `account_usage:*` frame: an account's usage reading changed. */
fun HubEvent.Row.isAccountUsageFrame(): Boolean = name.startsWith("account_usage:")

/**
 * An `account:*` frame: an account was first seen or its nickname changed. A
 * re-read signal, as [isAccountUsageFrame] is; `list_accounts` answers it.
 * (`account_usage:*` does not start with `account:`.)
 */
fun HubEvent.Row.isAccountFrame(): Boolean = name.startsWith("account:")

/**
 * A `grant:changed` frame: a share on a session this person holds or owns
 * moved. A re-read signal like [isAccountUsageFrame], never a row — the
 * payload's ids are projected away by `?fields=`, and `my_grants` is the
 * answer anyway.
 */
fun HubEvent.Row.isGrantFrame(): Boolean = name.startsWith("grant:")

/** `confirm:changed`: the hub's queue of calls waiting for a person moved. */
fun HubEvent.Row.isConfirmFrame(): Boolean = name == "confirm:changed"

/** `handoff:changed`: Control's handoff receipts moved (review w19-5). */
fun HubEvent.Row.isHandoffFrame(): Boolean = name == "handoff:changed"

/** `update:decision`: a decision moved (a pin, a new channel, a policy); which client's does not matter. */
fun HubEvent.Row.isUpdateDecisionFrame(): Boolean = name == "update:decision"

/** A setting changed on the hub (`settings:changed`): `get_settings` is read again. */
fun HubEvent.Row.isSettingsFrame(): Boolean = name == "settings:changed"

/** A routine's run started or ended (`run:changed`): what is failing may have moved. */
fun HubEvent.Row.isRoutineRunFrame(): Boolean = name == "run:changed"

/** The step a `start:progress` frame reports, or null for any other frame and for one that does not decode. */
fun HubEvent.Row.startProgress(): StartProgress? =
    if (name == "start:progress") decode(StartProgress.serializer(), payload) else null

/** The step a `repair:progress` frame reports (same shape as a start's), or null for any other frame. */
fun HubEvent.Row.repairProgress(): StartProgress? =
    if (name == "repair:progress") decode(StartProgress.serializer(), payload) else null

/** The download a `download:changed` frame names, or null for any other frame. */
fun HubEvent.Row.downloadId(): Long? =
    if (name == "download:changed") payload.number("id") else null

/** The timeline entry a `session:event` frame carries, or null for any other frame. */
fun HubEvent.Row.timelineFrame(): TimelineFrame? {
    if (name != "session:event") return null
    val id = payload.number("session_id") ?: return null
    val kind = payload.text("kind") ?: return null
    return TimelineFrame(id, kind, payload.text("detail"))
}

/**
 * Replace the row [sameRow] picks out, or append [incoming] when there is none.
 *
 * The three upserts below were the same eleven lines three times, differing
 * only in which field identifies a row — and in the one place where a row needs
 * something carried over from the copy it replaces, which is the whole reason
 * [merge] exists. Writing it once is what makes that exception visible: two
 * callers take the default and one does not, and the one that does not says
 * why on the spot.
 *
 * **Not in the list** is an append rather than a drop: a session created while
 * the app was backgrounded, or one whose `session:created` never arrived, is
 * still a session.
 */
private inline fun <T> List<T>.upserted(
    incoming: T,
    merge: (existing: T) -> T = { incoming },
    sameRow: (T) -> Boolean,
): List<T> {
    val at = indexOfFirst(sameRow)
    if (at < 0) return this + incoming
    return toMutableList().also { it[at] = merge(this[at]) }
}

private fun FleetSnapshot.upsertSession(payload: JsonElement): FleetSnapshot {
    val incoming = decode(SessionRow.serializer(), payload) ?: return this
    return copy(
        sessions = sessions.upserted(
            incoming,
            // `is_controller` is flattened onto each row by `list_sessions` and
            // is not a column, so no event payload can carry it. Taking the
            // incoming row wholesale would silently clear it on the first
            // update after a refresh. This is the only row with anything to
            // carry, which is why the other two take the default.
            //
            // `work` and `work_suggested` are deliberately NOT carried. Unlike
            // `is_controller` they are columns, and every frame carries them
            // when they are set — but the hub strips nulls from each frame
            // (`strip_nulls` in `events.rs`) and skips an empty
            // `work_suggested`, so an absent key is how a cleared link or a
            // decided suggestion arrives. Keeping the old value would leave a
            // chip nobody can clear.
            merge = { existing ->
                incoming.copy(isController = existing.isController)
            },
        ) { it.id == incoming.id },
    )
}

private fun FleetSnapshot.removeSession(payload: JsonElement): FleetSnapshot {
    val id = payload.number("id") ?: return this
    val remaining = sessions.filterNot { it.id == id }
    return if (remaining.size == sessions.size) this else copy(sessions = remaining)
}

private fun FleetSnapshot.upsertHost(payload: JsonElement): FleetSnapshot {
    val incoming = decode(HostRow.serializer(), payload) ?: return this
    return copy(hosts = hosts.upserted(incoming) { it.alias == incoming.alias })
}

/**
 * `host:pinged` (`{alias, last_pinged_at, reachable, claude_version_at,
 * health}`) is what the hub sends when a probe moved only the stamp and the
 * health sample, once per host per pass. Two things in it change what is
 * drawn: a host's first stamp (until then it has never been probed, "not
 * probed yet", and what the first import still reads), and its load (host
 * health, claude-fleet migration 193: CPU, memory, disk and the hub's two
 * judgments). The load is taken only when a figure the screens draw moved,
 * or the sample the row holds is getting old ([PING_RESAMPLE_SECS]), so a
 * quiet fleet does not redraw each pass and a steady host's sample never
 * reads as stale.
 */
private fun FleetSnapshot.applyPing(payload: JsonElement): FleetSnapshot {
    val alias = payload.text("alias") ?: return this
    val at = payload.number("last_pinged_at") ?: return this
    val i = hosts.indexOfFirst { it.alias == alias }
    if (i < 0) return this
    val host = hosts[i]
    var next = if (host.lastPingedAt == null) host.copy(lastPingedAt = at) else host
    val health = ((payload as? JsonObject)?.get("health") as? JsonObject)?.let { decode(HostHealthPing.serializer(), it) }
    if (health != null) {
        val sampled = next.withHealth(health)
        if (loadMoved(next, sampled)) next = sampled
    }
    if (next == host) return this
    return copy(hosts = hosts.toMutableList().also { it[i] = next })
}

/** A held sample older than this is replaced by the next ping even when no drawn figure moved. */
internal const val PING_RESAMPLE_SECS: Long = 600

/** Whether [after] draws differently from [before], or refreshes a sample that is getting old. */
private fun loadMoved(before: HostRow, after: HostRow): Boolean {
    fun drawn(h: HostRow) = listOf(
        h.cpuPct?.roundToInt(),
        h.memPressure?.roundToInt(),
        memUsedPct(h),
        diskUsedPct(h),
        h.memLow,
        h.cpuSaturated,
    )
    if (drawn(before) != drawn(after)) return true
    val was = before.healthAt ?: return after.healthAt != null
    val now = after.healthAt ?: return false
    return now - was >= PING_RESAMPLE_SECS
}

private fun FleetSnapshot.removeHost(payload: JsonElement): FleetSnapshot {
    val alias = payload.text("alias")?.takeIf { it.isNotBlank() } ?: return this
    val remaining = hosts.filterNot { it.alias == alias }
    return if (remaining.size == hosts.size) this else copy(hosts = remaining)
}

/**
 * There is no `project:removed`. The hub's stale-rows sweep deletes a project
 * row without an event, so a project only ever leaves this list at the next
 * refetch — which every `ready` and every `lagged` frame forces anyway. A
 * lingering row costs a heading nothing points at, and nothing more.
 */
private fun FleetSnapshot.upsertProject(payload: JsonElement): FleetSnapshot {
    val incoming = decode(ProjectRow.serializer(), payload) ?: return this
    return copy(projects = projects.upserted(incoming) { it.id == incoming.id })
}

/**
 * A `work:item` frame carries the hub's `WorkItemRow` — no live sessions, which
 * the `tickets` read joins on — so an upsert keeps them from the copy it
 * replaces. A frame for a ticket no sheet has listed yet is cached too: the
 * sheet draws only the ids its view answered, so an extra entry costs a row of
 * memory and saves a stale one the moment that view lists it.
 */
private fun FleetSnapshot.upsertTicket(payload: JsonElement): FleetSnapshot {
    val incoming = decode(Ticket.serializer(), payload) ?: return this
    return copy(
        tickets = tickets.upserted(
            incoming,
            merge = { existing ->
                incoming.copy(
                    liveSessionIds = existing.liveSessionIds,
                    description = incoming.description ?: existing.description,
                    views = incoming.views.ifEmpty { existing.views },
                )
            },
        ) { it.id == incoming.id },
    )
}

/**
 * `{"id": tracker_id}`: the tracker is gone, and every ticket it served is
 * now unavailable (missing is not gone — the hub keeps the items). Marked, not
 * dropped, so a session's chip can still say which ticket it was.
 */
private fun FleetSnapshot.trackerRemoved(payload: JsonElement): FleetSnapshot {
    val trackerId = payload.number("id") ?: return this
    if (tickets.none { it.trackerId == trackerId && !it.unavailable }) return this
    return copy(
        tickets = tickets.map {
            if (it.trackerId == trackerId && !it.unavailable) {
                it.copy(unavailableReason = TRACKER_REMOVED)
            } else {
                it
            }
        },
    )
}

/** The hub's own `unavailable_reason` for a ticket whose tracker was removed. */
internal const val TRACKER_REMOVED = "tracker_removed"

private fun <T> decode(serializer: DeserializationStrategy<T>, payload: JsonElement): T? = try {
    json.decodeFromJsonElement(serializer, payload)
} catch (_: Exception) {
    null
}

private fun JsonElement.number(key: String): Long? =
    ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.let { runCatching { it.long }.getOrNull() }

private fun JsonElement.text(key: String): String? =
    ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
