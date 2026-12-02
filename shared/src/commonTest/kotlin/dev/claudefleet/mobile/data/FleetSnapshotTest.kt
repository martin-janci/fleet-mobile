package dev.claudefleet.mobile.data

import dev.claudefleet.mobile.model.HostRow
import dev.claudefleet.mobile.model.ProjectRow
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.StartProgress
import dev.claudefleet.mobile.model.StatusCategory
import dev.claudefleet.mobile.model.Ticket
import dev.claudefleet.mobile.net.HubEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Applying one frame to the snapshot: pure, no coroutines, no transport.
 *
 * The payloads are what `RowChange::payload()` produces
 * (`crates/fleet-core/src/events.rs`): `session:created` / `session:updated`
 * serialize the whole store row, `session:killed` is `{"id": n}`,
 * `host:added` / `host:probed` the whole host row, `host:removed` is
 * `{"alias": "..."}`.
 */
private val parse = Json { ignoreUnknownKeys = true; explicitNulls = false }

private fun row(name: String, json: String) = HubEvent.Row(name, parse.parseToJsonElement(json))

/**
 * A session row exactly as the store serializes it into an event: every column,
 * nulls included (the event path is plain serde, not `ok_json_compact`), and
 * **no `is_controller`** — that flag is added by `list_sessions`, not carried by
 * the row.
 */
private fun sessionPayload(
    id: Long,
    tmux: String = "sess-$id",
    status: String = "running",
    claudeStatus: String? = "working",
    activity: String? = "editing",
): String = """
{
  "id": $id,
  "tmux_name": "$tmux",
  "host_alias": "box",
  "project_id": 3,
  "worktree_id": null,
  "created_at": 1758100000,
  "last_activity_at": 1758153600,
  "status": "$status",
  "notes": null,
  "account_uuid": null,
  "kind": "work",
  "reviews_session_id": null,
  "worktree_key": null,
  "lost_at": null,
  "claude_session_id": null,
  "claude_status": ${claudeStatus?.let { "\"$it\"" } ?: "null"},
  "effort_level": null,
  "pr_url": null,
  "current_activity": ${activity?.let { "\"$it\"" } ?: "null"},
  "context_pct": 41.5,
  "stuck_kind": null,
  "friendly_name": null,
  "safe_kill_state": null,
  "safe_kill_nonce": null,
  "safe_kill_detail": null,
  "safe_kill_requested_at": null,
  "idle_since": null,
  "stuck_since": null,
  "last_playbook_at": null,
  "last_prompt": null,
  "started_at": null,
  "last_turn_at": null,
  "ci_status": null,
  "turn_seq": 9,
  "last_stop_at": null,
  "parent_session_id": null,
  "tags": ["mobile"],
  "usage_input_tokens": 120,
  "usage_cost_usd": 0.31
}
"""

private fun hostPayload(alias: String, reachable: Boolean = true): String = """
{
  "alias": "$alias",
  "ssh_alias": "$alias.local",
  "reachable": $reachable,
  "claude_version": "2.0.1",
  "tmux_version": "3.4",
  "hidden": false,
  "last_pinged_at": 1758153600,
  "account_uuid": null,
  "provisioned": true,
  "transport": "ssh"
}
"""

/**
 * [sessionPayload] as a hub with the work graph serializes it: `work` always
 * present (`null` when the session has none), `work_rejected` always, and
 * `work_suggested` only when there is a suggestion — the store row skips it
 * otherwise (`crates/fleet-core/src/store/rows.rs`).
 */
private fun workPayload(id: Long, work: String = "null", suggested: String? = null): String =
    sessionPayload(id).trimEnd().removeSuffix("}") +
        """, "work": $work, "work_rejected": []""" +
        (suggested?.let { """, "work_suggested": $it""" } ?: "") + "}"

private const val PAY7 =
    """{"link_id":11,"item_id":70,"key":"PAY-7","title":"Refund retries","source":"branch",""" +
        """"status_category":"in_progress","status_name":"In Review","state":"confirmed"}"""

private const val PAY9_GUESS =
    """{"link_id":12,"item_id":90,"key":"PAY-9","title":"Ledger","source":"prompt","state":"suggested",""" +
        """"strength":"weak","rule":"R5","suggestions":2}"""

/** A `work:item` payload: the hub's `WorkItemRow`, no live sessions. */
internal fun ticketPayload(id: Long, key: String, trackerId: Long = 1, title: String = "t"): String =
    """{"id":$id,"source":"jira","key":"$key","title":"$title","status_category":"todo",""" +
        """"created_at":1,"updated_at":2,"tracker_id":$trackerId}"""

class FleetSnapshotTest {

    private val two = FleetSnapshot(
        sessions = listOf(SessionRow(id = 1, tmuxName = "one"), SessionRow(id = 2, tmuxName = "two")),
        hosts = listOf(HostRow(alias = "box"), HostRow(alias = "pine")),
    )

    // ---- a malformed frame must not change what is on the screen ----
    //
    // `applying`'s own KDoc promises exactly this: "Anything that does not fit
    // is ignored rather than thrown: a hub that grows a variant must not
    // corrupt what is already on screen, and a live stream is not worth
    // tearing down over one bad frame." Two of the guards keeping that promise
    // had no test, so a sweep could delete them and nothing objected.

    /**
     * `box`, one with a blank alias, and one literally called `123`.
     *
     * The last is what makes the type guard testable at all. Without a host
     * whose alias equals the stringified number, a frame carrying `"alias":
     * 123` removes nothing either way — the filter simply matches nothing —
     * and an assertion that the snapshot is unchanged passes whether the guard
     * is there or not. It took the sweep to notice that; the first version of
     * this test was green against the mutation it was written to catch.
     */
    private val twoHosts = FleetSnapshot(
        hosts = listOf(HostRow(alias = "box"), HostRow(alias = ""), HostRow(alias = "123")),
    )

    /**
     * A removal naming no host removes no host.
     *
     * The blank check is not decoration. `HostRow.alias` defaults to the empty
     * string, so a row that arrived without one sits in the list under a blank
     * alias — and a `host:removed` frame whose alias is blank or whitespace
     * would match it and take it off the screen. The frame names nothing, so
     * it must do nothing.
     */
    @Test
    fun a_host_removal_with_a_blank_alias_removes_nothing() {
        for (alias in listOf("\"\"", "\"   \"")) {
            val after = twoHosts.applying(row("host:removed", """{"alias": $alias}"""))
            assertSame(twoHosts, after, "a blank alias named no host, so nothing may change")
        }
    }

    /**
     * And neither does one whose alias is not a string.
     *
     * An alias arriving as a number or an object is a frame this app does not
     * understand, and the rule for those is to ignore them. Reading `123` as
     * the alias `"123"` would be a guess, and a guess that deletes a row is
     * the wrong kind of guess.
     *
     * Numeric *ids* are read the other way round on purpose: `{"id": "7"}` is
     * accepted, because a quoted number still names exactly one session and
     * the reading cannot be wrong. Only the guess that could be is refused.
     */
    @Test
    fun a_host_removal_whose_alias_is_not_a_string_removes_nothing() {
        for (alias in listOf("123", "true", "null", """{"name":"box"}""", """["box"]""")) {
            val after = twoHosts.applying(row("host:removed", """{"alias": $alias}"""))

            assertSame(twoHosts, after, "alias $alias is not an alias")
            assertEquals(
                twoHosts.hosts.map { it.alias },
                after.hosts.map { it.alias },
                "the host called \"123\" must survive a frame carrying the number 123",
            )
        }
    }

    /** And the removal that does name a host still works: these are guards, not a wall. */
    @Test
    fun a_host_removal_that_names_a_host_still_removes_it() {
        val after = twoHosts.applying(row("host:removed", """{"alias": "box"}"""))

        assertEquals(listOf("", "123"), after.hosts.map { it.alias }, "only the named host goes")
    }

    @Test
    fun a_session_updated_frame_replaces_the_row_with_that_id() {
        val after = two.applying(row("session:updated", sessionPayload(id = 2, tmux = "renamed")))

        assertEquals(2, after.sessions.size)
        assertEquals("renamed", after.sessions[1].tmuxName)
        assertEquals("editing", after.sessions[1].currentActivity)
        assertEquals(listOf("mobile"), after.sessions[1].tags)
        assertEquals("one", after.sessions[0].tmuxName, "the other row is untouched")
    }

    /** A replacement keeps its place, or every update would reshuffle the list. */
    @Test
    fun a_replaced_row_stays_where_it_was() {
        val after = two.applying(row("session:updated", sessionPayload(id = 1)))

        assertEquals(listOf(1L, 2L), after.sessions.map { it.id })
    }

    /** A session that appeared while the app was away still has to land. */
    @Test
    fun an_update_for_an_id_the_snapshot_never_saw_is_added() {
        val after = two.applying(row("session:updated", sessionPayload(id = 9)))

        assertEquals(listOf(1L, 2L, 9L), after.sessions.map { it.id })
    }

    @Test
    fun a_session_created_frame_adds_the_row() {
        val after = two.applying(row("session:created", sessionPayload(id = 3)))

        assertEquals(listOf(1L, 2L, 3L), after.sessions.map { it.id })
    }

    @Test
    fun a_session_killed_frame_removes_the_row() {
        val after = two.applying(row("session:killed", """{"id":1}"""))

        assertEquals(listOf(2L), after.sessions.map { it.id })
    }

    @Test
    fun a_kill_for_a_row_that_is_already_gone_changes_nothing() {
        assertSame(two, two.applying(row("session:killed", """{"id":404}""")))
    }

    /**
     * `is_controller` is flattened onto each row by `list_sessions` and is **not
     * a column**, so no event payload can carry it. Replacing a row wholesale
     * would therefore quietly clear it on the first update.
     */
    @Test
    fun an_update_keeps_the_controller_flag_the_event_cannot_carry() {
        val known = FleetSnapshot(sessions = listOf(SessionRow(id = 1, isController = true)))

        val after = known.applying(row("session:updated", sessionPayload(id = 1)))

        assertTrue(after.sessions.single().isController, "the flag must survive an update")
    }

    @Test
    fun a_host_probed_frame_replaces_the_host_with_that_alias() {
        val after = two.applying(row("host:probed", hostPayload("pine", reachable = true)))

        assertEquals(listOf("box", "pine"), after.hosts.map { it.alias })
        assertTrue(after.hosts[1].reachable)
        assertEquals("2.0.1", after.hosts[1].claudeVersion)
    }

    /**
     * The same frame, for the row that happens to be **first**.
     *
     * Every upsert here was tested only against a row in the middle of a list —
     * `pine` at index 1, session `2` at index 1 — so `indexOfFirst` never
     * returned 0 in any test, and `if (at < 0)` could have been `if (at <= 0)`
     * with the whole suite still green. Found by mutation, not by reading: the
     * two branches differ on exactly one input and no test supplied it.
     *
     * What the mutant did is worth naming, because it is the shape of a real
     * bug rather than a wrong number. Appending instead of replacing leaves
     * **both** copies of the host in the snapshot, so the fleet list grows a
     * duplicate entry every time the first host is probed — and `host:probed`
     * is one of the three kinds this app subscribes to, so it arrives on a
     * timer forever.
     */
    @Test
    fun a_host_probed_frame_replaces_the_first_host_too() {
        val after = two.applying(row("host:probed", hostPayload("box", reachable = true)))

        assertEquals(listOf("box", "pine"), after.hosts.map { it.alias }, "replaced in place")
        assertEquals(2, after.hosts.size, "replaced, not appended")
        assertTrue(after.hosts[0].reachable)
        assertEquals("2.0.1", after.hosts[0].claudeVersion)
    }

    /** The same boundary on the session list, which has the extra carry-over. */
    @Test
    fun a_session_updated_frame_replaces_the_first_row_too() {
        val after = two.applying(row("session:updated", sessionPayload(id = 1, tmux = "renamed")))

        assertEquals(2, after.sessions.size, "replaced, not appended")
        assertEquals(listOf(1L, 2L), after.sessions.map { it.id })
        assertEquals("renamed", after.sessions[0].tmuxName)
        assertEquals("two", after.sessions[1].tmuxName, "the other row is untouched")
    }

    /** And on the project list. */
    @Test
    fun a_project_frame_replaces_the_first_row_too() {
        val before = FleetSnapshot(
            projects = listOf(ProjectRow(id = 1, owner = "a", repo = "one"), ProjectRow(id = 2)),
        )

        val after = before.applying(
            row("project:updated", """{"id":1,"owner":"a","repo":"renamed","last_session_at":9}"""),
        )

        assertEquals(2, after.projects.size, "replaced, not appended")
        assertEquals(listOf(1L, 2L), after.projects.map { it.id })
        assertEquals("renamed", after.projects[0].repo)
    }

    @Test
    fun a_host_added_frame_adds_it() {
        val after = two.applying(row("host:added", hostPayload("mac")))

        assertEquals(listOf("box", "pine", "mac"), after.hosts.map { it.alias })
    }

    @Test
    fun a_host_removed_frame_removes_it_by_alias() {
        val after = two.applying(row("host:removed", """{"alias":"box"}"""))

        assertEquals(listOf("pine"), after.hosts.map { it.alias })
    }

    /**
     * `project:updated` carries the **store** row (`base_path`, `adopted`, no
     * `worktree_count`), where `list_projects` answers the slim summary
     * (`worktree_count`, no `base_path`). Only the fields both shapes carry are
     * modelled, so a frame cannot silently blank a field the list had filled in.
     */
    @Test
    fun a_project_frame_replaces_the_row_by_id() {
        val before = FleetSnapshot(
            projects = listOf(ProjectRow(id = 3, owner = "martin-janci", repo = "old-name")),
        )
        val after = before.applying(
            row(
                "project:updated",
                """{"id":3,"owner":"martin-janci","repo":"claude-fleet",
                   "base_path":"/home/dev/projects","last_session_at":1758153600,"adopted":false}""",
            ),
        )

        assertEquals(listOf("martin-janci/claude-fleet"), after.projects.map { it.label })
        assertEquals(1758153600L, after.projects.single().lastSessionAt)
    }

    @Test
    fun a_project_the_snapshot_has_never_seen_is_added_rather_than_dropped() {
        val after = FleetSnapshot().applying(
            row("project:updated", """{"id":9,"owner":"o","repo":"r","base_path":"/p","adopted":true}"""),
        )

        assertEquals(listOf(9L), after.projects.map { it.id })
    }

    /** The hub streams ten kinds; the phone's snapshot holds three of them. */
    @Test
    fun an_event_name_the_snapshot_knows_nothing_about_is_ignored() {
        for (name in listOf("task:updated", "account_usage:updated", "sync:progress", "worktree:updated")) {
            assertSame(two, two.applying(row(name, """{"id":1}""")), "$name must not touch the snapshot")
        }
    }

    /** A hub that grows a variant must not corrupt what is already on screen. */
    @Test
    fun a_payload_that_does_not_fit_the_model_is_ignored_not_thrown() {
        assertSame(two, two.applying(row("session:updated", """{"id":"not-a-number"}""")))
        assertSame(two, two.applying(row("session:killed", """{"no-id-here":true}""")))
        assertSame(two, two.applying(row("host:removed", """{}""")))
        assertSame(two, two.applying(row("project:updated", """{"owner":"o","repo":"r"}""")))
    }

    /** The id a session screen needs in order to know it is the one that changed. */
    @Test
    fun sessionId_reads_the_id_off_a_session_row_event() {
        assertEquals(2L, row("session:updated", sessionPayload(id = 2)).sessionId())
        assertEquals(1L, row("session:created", sessionPayload(id = 1)).sessionId())
        assertEquals(9L, row("session:killed", """{"id":9}""").sessionId())
    }

    /**
     * On a `session:event` frame `id` is the `session_events` rowid, not the
     * session — a number in the millions. Reading it meant the open screen
     * never refreshed on a real timeline entry and pushed an id that matches
     * nothing into the change flow.
     */
    @Test
    fun sessionId_reads_session_id_on_a_timeline_frame_not_the_row_id() {
        val frame = """{"id":2125930,"session_id":21340,"at":1790027305,"kind":"status_change"}"""
        assertEquals(21340L, row("session:event", frame).sessionId())
    }

    /**
     * An `mcp_call` entry says somebody called a tool — including this app's
     * own reads. Treating it as a change is a loop: a read produces the frame,
     * the frame triggers a read. Current hubs no longer announce read-only
     * calls; an older one does.
     */
    @Test
    fun sessionId_is_null_for_an_mcp_call_timeline_frame() {
        val frame = """{"id":2125930,"session_id":21340,"kind":"mcp_call","detail":"list_sessions by client:phone"}"""
        assertEquals(null, row("session:event", frame).sessionId())
    }

    @Test
    fun sessionId_is_null_for_a_row_event_that_is_not_about_a_session() {
        assertEquals(null, row("host:probed", hostPayload("box")).sessionId())
        assertEquals(null, row("project:updated", """{"id":1,"owner":"o","repo":"r"}""").sessionId())
    }

    @Test
    fun sessionId_is_null_when_the_payload_has_no_id() {
        assertEquals(null, row("session:killed", """{"no-id-here":true}""").sessionId())
    }

    /**
     * What the stream asks the hub for (`?kinds=`) has to be what the snapshot
     * applies. Subscribe to too little and rows go stale in silence; subscribe
     * to too much and the phone pays for frames it drops.
     */
    @Test
    fun the_subscribed_kinds_are_exactly_the_ones_the_snapshot_acts_on() {
        assertEquals(listOf("session", "host", "project", "work"), SNAPSHOT_EVENT_KINDS)

        val empty = FleetSnapshot()
        val acted = listOf(
            "session" to row("session:created", sessionPayload(id = 1)),
            "host" to row("host:added", hostPayload("box")),
            "project" to row("project:updated", """{"id":3,"owner":"o","repo":"r","base_path":"/p","adopted":false}"""),
            "work" to row("work:item", ticketPayload(id = 70, key = "PAY-7")),
        )
        assertEquals(SNAPSHOT_EVENT_KINDS, acted.map { it.first })
        for ((kind, frame) in acted) {
            assertTrue(empty.applying(frame) !== empty, "$kind is subscribed but does nothing")
        }
    }

    /**
     * The stream asks for the snapshot's kinds plus `download`, a re-read
     * signal for the Files tab — kept out of [SNAPSHOT_EVENT_KINDS] because it
     * changes nothing here. Its `{ "id": n }` payload survives the `?fields=`
     * projection, and only a `download:changed` frame names a download.
     */
    @Test
    fun the_stream_also_asks_for_download_signals_which_leave_the_snapshot_alone() {
        assertEquals(listOf("session", "host", "project", "work", "download", "account_usage", "grant", "account", "update", "confirm", "handoff", "settings", "run", "start", "repair"), STREAM_EVENT_KINDS)
        assertEquals(listOf("download", "account_usage", "grant", "account", "update", "confirm", "handoff", "settings", "run"), SIGNAL_EVENT_KINDS)

        val frame = row("download:changed", """{"id":7}""")
        val empty = FleetSnapshot()
        assertTrue(empty.applying(frame) === empty, "a download signal is not a row")
        assertEquals(7L, frame.downloadId())
        assertTrue("id" in SNAPSHOT_PAYLOAD_FIELDS, "the projection would strip the id the frame carries")
        assertNull(row("session:updated", sessionPayload(id = 7)).downloadId())
        assertNull(row("download:changed", """{"what":7}""").downloadId())
    }

    /**
     * Review w39-4: the hub keeps the first `QUERY_LIST_MAX` = 128 names of
     * `?fields=` (claude-fleet `mcp/events_route.rs`) and drops the rest
     * without a word. The list is sorted, so one name over would cut
     * `work_*` / `worktree_id` out of every frame while `list_sessions` still
     * fills them. When this fails, raise the hub's limit first or ask for less.
     */
    @Test
    fun the_stream_asks_for_no_more_fields_than_the_hub_keeps() {
        assertTrue(
            STREAM_PAYLOAD_FIELDS.size <= 128,
            "${STREAM_PAYLOAD_FIELDS.size} names in ?fields=, and the hub's QUERY_LIST_MAX keeps 128",
        )
        assertEquals(STREAM_PAYLOAD_FIELDS.size, STREAM_PAYLOAD_FIELDS.toSet().size, "no name twice: each one costs a slot")
    }

    /**
     * `start:progress` (claude-fleet redesign 5.13) is read by the New
     * session form, never applied: the snapshot is left alone, the frame
     * decodes to its token and step, and its keys survive the `?fields=`
     * projection the stream asks for — the hub's wire shape, from
     * `start_progress_keeps_its_wire_shape` in `events.rs`.
     */
    @Test
    fun a_start_progress_frame_reaches_the_form_and_leaves_the_snapshot_alone() {
        val frame = row("start:progress", """{"token":"st-1","step":"tmux","index":2,"total":3,"state":"started"}""")
        val empty = FleetSnapshot()
        assertTrue(empty.applying(frame) === empty)
        assertEquals(StartProgress("st-1", "tmux", 2, 3, "started"), frame.startProgress())

        val keep = STREAM_PAYLOAD_FIELDS.toSet()
        val projected = HubEvent.Row(frame.name, JsonObject((frame.payload as JsonObject).filterKeys { it in keep }))
        assertEquals(frame.startProgress(), projected.startProgress(), "the projection keeps every key the frame needs")
        assertTrue(SNAPSHOT_PAYLOAD_FIELDS.all { it in keep }, "and every row field besides")

        assertNull(row("session:updated", sessionPayload(id = 7)).startProgress())
        assertNull(row("start:progress", """{"token":"st-1"}""").startProgress(), "a frame missing its step is dropped")
    }

    /**
     * `?fields=` is ONE list for every frame on the connection, so a
     * session-shaped list would project a `host:probed` payload down to
     * nothing — and the failure would be a host row that quietly stopped
     * updating: no error, no log line, just a stale screen.
     *
     * This filters a realistic payload of every event name the snapshot acts
     * on through the field set the stream asks for, the way the hub does
     * before it writes the frame, and asserts the snapshot still changes.
     */
    @Test
    fun every_event_survives_the_field_projection_the_stream_asks_for() {
        val keep = STREAM_PAYLOAD_FIELDS.toSet()
        fun project(frame: HubEvent.Row): HubEvent.Row {
            val obj = frame.payload as? JsonObject ?: return frame
            return HubEvent.Row(
                frame.name,
                JsonObject(obj.filterKeys { it in keep }),
            )
        }

        // Review w06-new-1: the timeline and conversations frames name their session in `session_id`.
        val entry = project(row("session:event", """{"id":2125930,"session_id":21340,"kind":"handover_written","detail":"note written"}"""))
        assertEquals(TimelineFrame(21340, "handover_written", "note written"), entry.timelineFrame())
        assertEquals(21340L, entry.sessionId())
        val convs = project(row("session:conversations", """{"session_id":21340}"""))
        assertEquals(21340L, convs.conversationsSessionId())
        assertEquals(null, convs.sessionId(), "not a row")
        assertEquals(null, entry.conversationsSessionId())

        val empty = FleetSnapshot()
        val frames = listOf(
            row("session:created", sessionPayload(id = 1)),
            row("host:added", hostPayload("box")),
            row("project:updated", """{"id":3,"owner":"o","repo":"r","base_path":"/p","adopted":false}"""),
            row("work:item", ticketPayload(id = 70, key = "PAY-7")),
        )
        for (frame in frames) {
            val projected = project(frame)
            assertTrue(
                empty.applying(projected) !== empty,
                "${frame.name} decoded nothing once projected — the field set is missing a key it needs",
            )
            assertEquals(
                empty.applying(frame),
                empty.applying(projected),
                "${frame.name} must apply the same projected as whole",
            )
        }

        // The two removal frames carry a single key each, and neither has a
        // field of its own in the set — they borrow the row's.
        val seeded = empty
            .applying(row("session:created", sessionPayload(id = 1)))
            .applying(row("host:added", hostPayload("box")))
        for (frame in listOf(
            row("session:killed", """{"id":1}"""),
            row("host:removed", """{"alias":"box"}"""),
        )) {
            assertTrue(
                seeded.applying(project(frame)) !== seeded,
                "${frame.name} lost its only key to the projection",
            )
        }

        // A ping patches a host already held, and its load rides nested
        // under `health`, a key no row declares.
        val ping = row(
            "host:pinged",
            """{"alias":"box","last_pinged_at":1758153700,"reachable":true,"claude_version_at":1758150000,"health":{"health_at":1758153700,"cpu_pct":97.4}}""",
        )
        assertTrue(seeded.applying(project(ping)) !== seeded, "host:pinged lost its health to the projection")
        assertEquals(seeded.applying(ping), seeded.applying(project(ping)), "host:pinged must apply the same projected as whole")
    }

    /**
     * The stream's `?fields=` keeps top-level keys only (the hub's
     * `events_route::project`), so a ping's nested `health` survives only
     * because [STREAM_PAYLOAD_FIELDS] names it.
     */
    @Test
    fun a_pings_health_survives_the_stream_projection() {
        val keep = STREAM_PAYLOAD_FIELDS.toSet()
        val frame = row(
            "host:pinged",
            """{"alias":"box","last_pinged_at":2,"reachable":true,"health":{"mem_avail_kb":50,"mem_total_kb":1000,"health_at":160,"cpu_pct":97.4,"mem_low":true,"cpu_saturated":true}}""",
        )
        val projected = HubEvent.Row(frame.name, JsonObject((frame.payload as JsonObject).filterKeys { it in keep }))
        val seen = FleetSnapshot(hosts = listOf(HostRow(alias = "box", lastPingedAt = 1L, memTotalKb = 1000, memAvailKb = 500, healthAt = 100)))

        assertEquals(seen.applying(frame), seen.applying(projected))
        assertEquals(97.4, seen.applying(projected).hosts.single().cpuPct)
        assertTrue("claude_version_at" in keep)
    }

    /**
     * `host:pinged` is what a probe sends when only the stamp moved, every
     * pass. The first one for a host never probed is news (it is no longer
     * "not probed yet"); every later one changes nothing drawn.
     */
    @Test
    fun only_a_hosts_first_ping_changes_the_snapshot() {
        val fresh = FleetSnapshot(hosts = listOf(HostRow(alias = "box")))
        val pinged = fresh.applying(row("host:pinged", """{"alias":"box","last_pinged_at":1758153600,"reachable":false}"""))
        assertEquals(1758153600L, pinged.hosts.single().lastPingedAt)

        assertSame(pinged, pinged.applying(row("host:pinged", """{"alias":"box","last_pinged_at":1758153700,"reachable":false}""")))
        assertSame(fresh, fresh.applying(row("host:pinged", """{"alias":"other","last_pinged_at":1758153600}""")))
        assertSame(fresh, fresh.applying(row("host:pinged", """{"alias":"box"}""")))
    }

    /**
     * Host health (claude-fleet #913): a ping's `health` lands on the row
     * when a figure the screens draw moved, and a steady one is not a redraw.
     */
    @Test
    fun a_ping_carries_the_hosts_load_when_it_moved() {
        val seen = FleetSnapshot(hosts = listOf(HostRow(alias = "box", lastPingedAt = 1L, memTotalKb = 1000, memAvailKb = 500, healthAt = 100)))
        val loaded = seen.applying(
            row(
                "host:pinged",
                """{"alias":"box","last_pinged_at":2,"reachable":true,"health":{"mem_avail_kb":50,"mem_total_kb":1000,"health_at":160,"cpu_pct":97.4,"mem_low":true,"cpu_saturated":true}}""",
            ),
        )
        val box = loaded.hosts.single()
        assertEquals(50L, box.memAvailKb)
        assertEquals(97.4, box.cpuPct)
        assertTrue(box.memLow)
        assertEquals(160L, box.healthAt)

        // The same figures a pass later: nothing drawn moved.
        assertSame(
            loaded,
            loaded.applying(
                row(
                    "host:pinged",
                    """{"alias":"box","last_pinged_at":3,"reachable":true,"health":{"mem_avail_kb":50,"mem_total_kb":1000,"health_at":220,"cpu_pct":97.2,"mem_low":true,"cpu_saturated":true}}""",
                ),
            ),
        )
        // …until the held sample is getting old, so it never reads as stale.
        val later = 160 + PING_RESAMPLE_SECS
        val resampled = loaded.applying(
            row(
                "host:pinged",
                """{"alias":"box","last_pinged_at":4,"reachable":true,"health":{"mem_avail_kb":50,"mem_total_kb":1000,"health_at":$later,"cpu_pct":97.2,"mem_low":true,"cpu_saturated":true}}""",
            ),
        )
        assertEquals(later, resampled.hosts.single().healthAt)
        // A null health is no news.
        assertSame(loaded, loaded.applying(row("host:pinged", """{"alias":"box","last_pinged_at":5,"reachable":true,"health":null}""")))
    }

    // ---- the work graph (M8) ----

    @Test
    fun a_session_update_carries_its_work_and_its_suggestion() {
        val after = FleetSnapshot().applying(row("session:updated", workPayload(1, work = PAY7, suggested = PAY9_GUESS)))
        val s = after.sessions.single()
        assertEquals("PAY-7", s.work?.key)
        assertEquals(StatusCategory.InProgress, s.work?.statusCategory)
        assertEquals(12L, s.workSuggested?.linkId)
        assertEquals("R5", s.workSuggested?.rule)
    }

    /**
     * The hub strips nulls from every frame (`strip_nulls` in `events.rs`),
     * so a link cleared on the desktop — or by *Clear* here — arrives as an
     * update with no `work` key. That must clear the chip: unlike
     * `is_controller`, `work` is a column every frame carries when it is set.
     * The second frame is the whole store row, nulls stripped, which is what
     * the hub actually sends.
     */
    @Test
    fun a_session_update_without_work_clears_it() {
        val linked = FleetSnapshot().applying(row("session:updated", workPayload(1, work = PAY7)))
        val stripped = Json.parseToJsonElement(sessionPayload(id = 1, activity = "testing")).jsonObject
            .filterValues { it !is JsonNull }
        val after = linked.applying(HubEvent.Row("session:updated", JsonObject(stripped)))
        assertEquals("testing", after.sessions.single().currentActivity, "the rest of the row did update")
        assertNull(after.sessions.single().work)
    }

    /** A present `null` (a hub that did not strip) means the same. */
    @Test
    fun a_session_update_with_work_null_clears_it() {
        val linked = FleetSnapshot().applying(row("session:updated", workPayload(1, work = PAY7)))
        val after = linked.applying(row("session:updated", workPayload(1, work = "null")))
        assertNull(after.sessions.single().work)
    }

    /** `is_controller` is still carried: events never have it, so its absence says nothing. */
    @Test
    fun a_work_update_still_keeps_is_controller() {
        val mine = FleetSnapshot(sessions = listOf(SessionRow(id = 1, isController = true)))
        val after = mine.applying(row("session:updated", workPayload(1, work = PAY7)))
        assertTrue(after.sessions.single().isController)
        assertEquals("PAY-7", after.sessions.single().work?.key)
    }

    /**
     * `work_suggested` is skipped by the hub when there is none, so its
     * absence is the answer: a confirmed or rejected guess must leave, or the
     * phone keeps offering Confirm on something already decided.
     */
    @Test
    fun a_decided_suggestion_leaves_with_the_next_update() {
        val guessed = FleetSnapshot().applying(row("session:updated", workPayload(1, suggested = PAY9_GUESS)))
        val after = guessed.applying(row("session:updated", workPayload(1, work = PAY7)))
        assertNull(after.sessions.single().workSuggested)
        assertEquals("PAY-7", after.sessions.single().work?.key)
    }

    @Test
    fun a_work_item_frame_upserts_the_ticket_and_keeps_its_live_sessions() {
        val cached = FleetSnapshot(
            tickets = listOf(Ticket(id = 70, key = "PAY-7", title = "old", liveSessionIds = listOf(1))),
        )
        val after = cached.applying(row("work:item", ticketPayload(70, "PAY-7", title = "Refund retries")))
        val t = after.tickets.single()
        assertEquals("Refund retries", t.title)
        assertEquals(listOf(1L), t.liveSessionIds, "a work:item frame cannot carry live sessions")

        val added = after.applying(row("work:item", ticketPayload(90, "PAY-9")))
        assertEquals(listOf(70L, 90L), added.tickets.map { it.id })
    }

    @Test
    fun a_removed_tracker_marks_its_tickets_unavailable_and_leaves_the_others() {
        val cached = FleetSnapshot(
            tickets = listOf(Ticket(id = 70, key = "PAY-7", trackerId = 1), Ticket(id = 80, key = "OPS-1", trackerId = 2)),
        )
        val after = cached.applying(row("work:tracker_removed", """{"id":1}"""))
        assertTrue(after.tickets.first { it.id == 70L }.unavailable)
        assertFalse(after.tickets.first { it.id == 80L }.unavailable)
        assertSame(after, after.applying(row("work:tracker_removed", """{"id":1}""")), "already marked: a no-op")
        assertSame(cached, cached.applying(row("work:tracker_removed", """{"id":"x"}""")))
    }

    /** Step 4.10: an `account_usage:updated` frame is a re-read signal, never a row. */
    @Test
    fun an_account_usage_frame_is_a_signal_that_leaves_the_snapshot_alone() {
        val frame = row("account_usage:updated", """{"account_uuid":"a","status":"ok"}""")
        val empty = FleetSnapshot()
        assertTrue(empty.applying(frame) === empty, "a usage reading is not a row")
        assertTrue(frame.isAccountUsageFrame())
        assertTrue(!row("session:updated", sessionPayload(id = 7)).isAccountUsageFrame())
    }
}
