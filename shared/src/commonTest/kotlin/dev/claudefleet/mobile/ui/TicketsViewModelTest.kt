@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.model.LiveWork
import dev.claudefleet.mobile.model.OrgDetail
import dev.claudefleet.mobile.model.OrgDirectory
import dev.claudefleet.mobile.model.OrgTracker
import dev.claudefleet.mobile.model.ResumeCandidate
import dev.claudefleet.mobile.model.ResumeMode
import dev.claudefleet.mobile.model.ResumePlan
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.Ticket
import dev.claudefleet.mobile.model.TicketCard
import dev.claudefleet.mobile.model.TicketList
import dev.claudefleet.mobile.model.WorkSummary
import dev.claudefleet.mobile.net.HubCapabilities
import dev.claudefleet.mobile.net.HubError
import dev.claudefleet.mobile.net.ToolCatalog
import dev.claudefleet.mobile.ui.components.BannerTone
import dev.claudefleet.mobile.ui.components.bannerTone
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

private val PAY9 = Ticket(id = 90, key = "PAY-9", title = "Ledger")
private val PAY7 = Ticket(id = 70, key = "PAY-7", title = "Refund", liveSessionIds = listOf(5))

/** A live session with no work of its own: what makes a listed or planned id count as live. */
private fun alive(id: Long) = SessionRow(id = id, tmuxName = "s$id", hostAlias = "pine")

private fun plan(ok: Boolean = true, live: List<LiveWork> = emptyList()) = ResumePlan(
    key = "PAY-9",
    hostAlias = "pine",
    live = live,
    modes = listOf(ResumeMode("last", ok = ok), ResumeMode("fresh", ok = true)),
    hosts = listOf("pine", "hetzner"),
)

class TicketsViewModelTest {

    private class Nav {
        val opened = mutableListOf<Long>()
        val started = mutableListOf<String>()
    }

    private fun vm(
        fleet: WorkFleet,
        actions: FakeWorkActions,
        scope: kotlinx.coroutines.CoroutineScope,
        nav: Nav,
        canWrite: Boolean = true,
    ) = TicketsViewModel(fleet, actions, scope, canWrite, onOpenSession = { nav.opened += it }, onStartHere = { nav.started += it })

    @Test
    fun opening_the_sheet_reads_my_work_the_sprint_and_recent() = runTest {
        val fleet = WorkFleet()
        val actions = FakeWorkActions().apply { ticketsAnswer = mapOf("mine" to listOf(PAY9), "recent" to listOf(PAY7)) }
        val tickets = vm(fleet, actions, backgroundScope, Nav())

        assertTrue(tickets.state.value.available)
        tickets.open()
        runCurrent()

        assertEquals(listOf("My work", "Current sprint", "Recent"), tickets.state.value.sections.map { it.title })
        assertEquals(listOf("PAY-9"), tickets.state.value.sections[0].tickets.map { it.key })
        assertEquals(setOf("tickets mine", "tickets sprint", "tickets recent"), actions.calls.toSet())
        assertEquals(listOf(90L, 70L), fleet.remembered.map { it.id }, "the cache learns what the sheet listed")
    }

    @Test
    fun a_hub_without_the_work_graph_offers_no_sheet() = runTest {
        val actions = FakeWorkActions()
        val tickets = vm(WorkFleet(caps = HubCapabilities()), actions, backgroundScope, Nav())

        assertFalse(tickets.state.value.available)
        tickets.open()
        runCurrent()
        assertEquals(emptyList(), actions.calls)
    }

    /** A ticket a session is already on offers Open, and never Start. */
    @Test
    fun a_ticket_with_a_live_session_offers_open_and_open_jumps_there() = runTest {
        val nav = Nav()
        val tickets = vm(WorkFleet(listOf(alive(5))), FakeWorkActions(), backgroundScope, nav)
        tickets.select(PAY7)
        runCurrent()

        val detail = tickets.state.value.selected!!
        assertEquals(5L, detail.liveSessionId)
        assertFalse(detail.canStart)
        tickets.openLive()
        assertEquals(listOf(5L), nav.opened)
    }

    /** The fleet's own rows count as live too: a session linked since the listing still means Jump. */
    @Test
    fun a_session_linked_since_the_listing_also_means_open() = runTest {
        val linked = SessionRow(id = 8, tmuxName = "t", work = WorkSummary(linkId = 1, itemId = 90, key = "PAY-9"))
        val tickets = vm(WorkFleet(rows = listOf(linked)), FakeWorkActions(), backgroundScope, Nav())
        tickets.select(PAY9)
        runCurrent()

        assertEquals(8L, tickets.state.value.selected?.liveSessionId)
        assertFalse(tickets.state.value.selected!!.canStart)
    }

    @Test
    fun start_here_hands_the_key_to_the_form() = runTest {
        val nav = Nav()
        val tickets = vm(WorkFleet(), FakeWorkActions(), backgroundScope, nav)
        tickets.select(PAY9)
        runCurrent()

        assertTrue(tickets.state.value.selected!!.canStart)
        tickets.startHere()
        assertEquals(listOf("PAY-9"), nav.started)
    }

    /** Resume uses the `last` mode, with only a host to choose — the override is passed through. */
    @Test
    fun resume_uses_the_last_mode_and_passes_the_host_override() = runTest {
        val nav = Nav()
        val actions = FakeWorkActions().apply { planAnswer = plan() }
        val tickets = vm(WorkFleet(), actions, backgroundScope, nav)
        tickets.select(PAY9)
        runCurrent()

        val detail = tickets.state.value.selected!!
        assertTrue(detail.canResume)
        assertEquals(listOf("pine", "hetzner"), detail.resumeHosts)
        assertEquals("pine", detail.resumeHost, "the hub's own suggestion is the default")
        tickets.selectResumeHost("hetzner")
        tickets.resume()
        tickets.confirmResume()
        runCurrent()

        assertEquals(listOf("resume_plan PAY-9", "resume PAY-9 hetzner"), actions.calls)
        assertEquals(listOf(99L), nav.opened)
    }

    /** Resume starts a session: the tap only asks, and says what and where. */
    @Test
    fun resume_asks_before_it_calls_the_hub() = runTest {
        val nav = Nav()
        val actions = FakeWorkActions().apply { planAnswer = plan() }
        val tickets = vm(WorkFleet(), actions, backgroundScope, nav)
        tickets.select(PAY9)
        runCurrent()

        tickets.resume()
        runCurrent()

        assertEquals(listOf("resume_plan PAY-9"), actions.calls, "nothing is resumed on the tap alone")
        assertEquals(emptyList(), nav.opened)
        val ask = assertNotNull(tickets.state.value.confirmResume)
        assertEquals(ResumeConfirm("PAY-9", "Ledger", "pine"), ask)
        assertEquals("This starts a session on pine that picks up the last conversation on PAY-9 · Ledger.", resumeQuestion(ask))

        tickets.confirmResume()
        runCurrent()
        assertEquals(listOf("resume_plan PAY-9", "resume PAY-9 pine"), actions.calls)
        assertNull(tickets.state.value.confirmResume)
    }

    /**
     * Review w16-3: a resume that lands after the person closed the sheet
     * does not pull them into the session, and reopening meanwhile does not
     * offer Resume a second time.
     */
    @Test
    fun a_resume_that_lands_after_the_sheet_closed_opens_nothing() = runTest {
        val nav = Nav()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val actions = FakeWorkActions().apply { planAnswer = plan(); resumeGate = gate }
        val tickets = vm(WorkFleet(), actions, backgroundScope, nav)
        tickets.select(PAY9)
        runCurrent()
        tickets.resume()
        tickets.confirmResume()
        runCurrent()
        tickets.close()
        assertTrue(tickets.state.value.busy, "the resume is still on the wire")
        gate.complete(Unit)
        runCurrent()
        assertEquals(emptyList(), nav.opened)
        assertFalse(tickets.state.value.busy)
    }

    @Test
    fun a_cancelled_resume_calls_nothing() = runTest {
        val nav = Nav()
        val actions = FakeWorkActions().apply { planAnswer = plan() }
        val tickets = vm(WorkFleet(), actions, backgroundScope, nav)
        tickets.select(PAY9)
        runCurrent()

        tickets.resume()
        runCurrent()
        assertNotNull(tickets.state.value.confirmResume, "seen asking first (review 12-08 w71-4)")
        tickets.cancelResume()
        runCurrent()
        assertNull(tickets.state.value.confirmResume)
        tickets.confirmResume()
        runCurrent()

        assertEquals(listOf("resume_plan PAY-9"), actions.calls)
        assertEquals(emptyList(), nav.opened)
    }

    /** A question asked about one ticket is not an answer for another. */
    @Test
    fun selecting_another_ticket_drops_the_question() = runTest {
        val actions = FakeWorkActions().apply { planAnswer = plan() }
        val tickets = vm(WorkFleet(), actions, backgroundScope, Nav())
        tickets.select(PAY9)
        runCurrent()
        tickets.resume()

        tickets.select(PAY7)
        runCurrent()
        assertNull(tickets.state.value.confirmResume)
        tickets.confirmResume()
        runCurrent()
        assertFalse(actions.calls.any { it.startsWith("resume ") }, actions.calls.toString())
    }

    @Test
    fun a_plan_that_cannot_resume_last_offers_no_resume() = runTest {
        val actions = FakeWorkActions().apply { planAnswer = plan(ok = false) }
        val tickets = vm(WorkFleet(), actions, backgroundScope, Nav())
        tickets.select(PAY9)
        runCurrent()

        assertFalse(tickets.state.value.selected!!.canResume)
        assertTrue(tickets.state.value.selected!!.canStart)
    }

    /** The plan saying it is live is Jump, not Resume and not Start. */
    @Test
    fun a_plan_that_says_live_is_a_jump() = runTest {
        val actions = FakeWorkActions().apply { planAnswer = plan(ok = false, live = listOf(LiveWork(sessionId = 12, hostAlias = "pine"))) }
        val tickets = vm(WorkFleet(listOf(alive(12))), actions, backgroundScope, Nav())
        tickets.select(PAY9)
        runCurrent()

        val detail = tickets.state.value.selected!!
        assertEquals(12L, detail.liveSessionId)
        assertFalse(detail.canStart || detail.canResume)
    }

    @Test
    fun a_resume_refused_as_existing_jumps_to_the_named_session() = runTest {
        val nav = Nav()
        val actions = FakeWorkActions().apply {
            planAnswer = plan()
            fail = HubError.Tool("E_EXISTS", "PAY-9 is live; jump to it", buildJsonObject { put("session_id", 41) })
        }
        val tickets = vm(WorkFleet(), actions, backgroundScope, nav)
        tickets.select(PAY9)
        runCurrent()
        tickets.resume()
        tickets.confirmResume()
        runCurrent()

        assertEquals(listOf(41L), nav.opened)
        assertNull(tickets.state.value.error)
    }

    /** A resume that lost to a start names the session it made; the sheet says so. */
    @Test
    fun a_resume_that_lost_the_race_names_its_orphan_instead_of_jumping() = runTest {
        val nav = Nav()
        val actions = FakeWorkActions().apply {
            planAnswer = plan()
            fail = HubError.Tool(
                "E_EXISTS",
                "PAY-9 is live in w on pine — jump to it; the session this resume made (dev-pay-9-r) is not linked to it",
                buildJsonObject { put("session_id", 41); put("orphan_session_id", 43) },
            )
        }
        val tickets = vm(WorkFleet(), actions, backgroundScope, nav)
        tickets.select(PAY9)
        runCurrent()
        tickets.resume()
        tickets.confirmResume()
        runCurrent()

        assertEquals(emptyList(), nav.opened)
        val error = assertNotNull(tickets.state.value.error)
        assertTrue("dev-pay-9-r" in error.body, error.body)
        assertEquals("Someone else got there first", error.title)
        // Stored is not shown: the sheet's banner must actually draw it — as
        // a note, since nothing failed that the person could retry.
        assertEquals(BannerTone.Info, bannerTone(error), "a note naming the orphan reaches the screen")
    }

    /** The plan's own reason for refusing `last` is shown where Resume would have been. */
    @Test
    fun a_plan_that_cannot_resume_last_says_why() = runTest {
        val actions = FakeWorkActions().apply {
            planAnswer = plan().copy(modes = listOf(ResumeMode("last", ok = false, reason = "its transcripts were purged"), ResumeMode("fresh", ok = true)))
        }
        val tickets = vm(WorkFleet(), actions, backgroundScope, Nav())
        tickets.select(PAY9)
        runCurrent()

        val detail = tickets.state.value.selected!!
        assertFalse(detail.canResume)
        assertEquals("Can't resume the last conversation: its transcripts were purged", detail.resumeWhyNot)
    }

    @Test
    fun a_plan_that_can_resume_has_no_reason_to_give() = runTest {
        val actions = FakeWorkActions().apply { planAnswer = plan() }
        val tickets = vm(WorkFleet(), actions, backgroundScope, Nav())
        tickets.select(PAY9)
        runCurrent()

        assertNull(tickets.state.value.selected!!.resumeWhyNot)
    }

    /** A ticket whose tracker was removed says so, rather than only being struck through. */
    @Test
    fun an_unavailable_ticket_says_why() = runTest {
        val fleet = WorkFleet()
        fleet.trackers.value = listOf(dev.claudefleet.mobile.model.TrackerRow(id = 4, name = "Linear", state = "unreachable"))
        val tickets = vm(fleet, FakeWorkActions(), backgroundScope, Nav())

        tickets.select(PAY9.copy(trackerId = 4, unavailableReason = "tracker_removed"))
        runCurrent()
        assertEquals(listOf("Its tracker was removed from fleet."), tickets.state.value.selected!!.trouble)

        tickets.select(PAY9.copy(trackerId = 4))
        runCurrent()
        assertEquals(
            listOf("Tracker Linear: fleet cannot reach it, so statuses here may be out of date."),
            tickets.state.value.selected!!.trouble,
        )
    }

    @Test
    fun a_readonly_token_gets_neither_start_nor_resume() = runTest {
        val actions = FakeWorkActions().apply { planAnswer = plan() }
        val nav = Nav()
        val tickets = vm(WorkFleet(), actions, backgroundScope, nav, canWrite = false)
        tickets.select(PAY9)
        runCurrent()

        assertFalse(tickets.state.value.selected!!.canStart || tickets.state.value.selected!!.canResume)
        tickets.startHere(); tickets.resume(); tickets.confirmResume()
        runCurrent()
        assertNull(tickets.state.value.confirmResume, "nothing to ask a readonly token")
        assertEquals(emptyList(), nav.started)
        assertEquals(listOf("resume_plan PAY-9"), actions.calls, "reading the plan is fine; nothing was written")
    }

    @Test
    fun search_looks_up_a_key_or_url_and_selects_what_it_found() = runTest {
        val actions = FakeWorkActions().apply { lookupAnswer = PAY9 }
        val tickets = vm(WorkFleet(caps = HubCapabilities.of(ToolCatalog(setOf("work")))), actions, backgroundScope, Nav())
        tickets.onQuery(" https://acme.atlassian.net/browse/PAY-9 ")
        tickets.search()
        runCurrent()

        assertEquals("PAY-9", tickets.state.value.found?.key)
        assertEquals(90L, tickets.state.value.selected?.ticket?.id)
        assertFalse(tickets.state.value.selected!!.canStart, "a hub that hides work_link: read-only")
        assertEquals("lookup https://acme.atlassian.net/browse/PAY-9", actions.calls.first())
    }

    /** Review w40-9: a lookup that answers after the sheet closed is not waiting in it on reopening. */
    @Test
    fun a_lookup_that_lands_after_the_sheet_closed_shows_nothing() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val actions = FakeWorkActions().apply { lookupAnswer = PAY9; lookupGate = gate }
        val tickets = vm(WorkFleet(caps = HubCapabilities.of(ToolCatalog(setOf("work")))), actions, backgroundScope, Nav())
        tickets.onQuery("PAY-9")
        tickets.search()
        runCurrent()
        tickets.close()
        gate.complete(Unit)
        runCurrent()
        assertEquals(null, tickets.state.value.found)
        assertEquals(null, tickets.state.value.selected)
        assertFalse(tickets.state.value.busy)
    }

    /**
     * Words are not a key: they were sent to `lookup` as one and always
     * failed. They search the hub's whole cache, and what the sections
     * already list is not repeated.
     */
    @Test
    fun search_in_words_searches_the_whole_cache() = runTest {
        val old = Ticket(id = 30, key = "PAY-3", title = "Oprava prihlásenia")
        val actions = FakeWorkActions().apply {
            ticketsAnswer = mapOf("mine" to listOf(PAY9))
            searchAnswer = listOf(PAY9, old)
        }
        val tickets = vm(WorkFleet(), actions, backgroundScope, Nav())
        tickets.open()
        runCurrent()
        tickets.onQuery("prihlasenia ")
        tickets.search()
        runCurrent()

        assertEquals("search prihlasenia", actions.calls.last())
        assertEquals(listOf("PAY-3"), tickets.state.value.matches.map { it.key })
        assertNull(tickets.state.value.found)

        tickets.onQuery("something else")
        runCurrent()
        assertTrue(tickets.state.value.matches.isEmpty(), "matches belong to the words searched")
    }

    @Test
    fun a_key_a_url_or_an_issue_is_a_reference_and_words_are_not() {
        assertTrue(isTicketReference("PAY-9"))
        assertTrue(isTicketReference(" pay-9 "))
        assertTrue(isTicketReference("acme/api#12"))
        assertTrue(isTicketReference("https://acme.atlassian.net/browse/PAY-9"))
        assertFalse(isTicketReference("login bug"))
        assertFalse(isTicketReference("PAY"))
    }

    /**
     * The listing's `live_session_ids` and the plan's `live` are snapshots
     * from when the sheet read them. A session killed while the sheet is open
     * leaves the fleet, and the ticket must stop offering Open on it.
     */
    @Test
    fun a_session_killed_with_the_sheet_open_is_not_offered_as_open() = runTest {
        val fleet = WorkFleet(listOf(alive(5)))
        val tickets = vm(fleet, FakeWorkActions(), backgroundScope, Nav())
        tickets.select(PAY7)
        runCurrent()
        assertEquals(5L, tickets.state.value.selected!!.liveSessionId)

        fleet.sessions.value = emptyList() // `session:killed`
        runCurrent()

        val detail = tickets.state.value.selected!!
        assertNull(detail.liveSessionId, "Open would jump to a session that is gone")
        assertTrue(detail.canStart, "with nobody on it, the ticket can be started again")
    }

    @Test
    fun a_planned_live_session_that_is_gone_is_not_a_jump() = runTest {
        val actions = FakeWorkActions().apply { planAnswer = plan(live = listOf(LiveWork(sessionId = 12, hostAlias = "pine"))) }
        val tickets = vm(WorkFleet(), actions, backgroundScope, Nav())
        tickets.select(PAY9)
        runCurrent()

        val detail = tickets.state.value.selected!!
        assertNull(detail.liveSessionId)
        assertTrue(detail.canResume, "past work, nobody on it now: Resume")
    }

    // ---- M8.6: the card, past work, and orgs ----

    /** The card is read beside the plan; its criteria are what the detail shows. An uncached key shows none. */
    @Test
    fun a_ticket_shows_its_acceptance_criteria_from_the_card() = runTest {
        val actions = FakeWorkActions().apply {
            cardAnswer = TicketCard(key = "PAY-9", cached = true, acceptance = listOf("Retries back off"))
            planAnswer = plan()
        }
        val tickets = vm(WorkFleet(), actions, backgroundScope, Nav())
        tickets.select(PAY9)!!.join()
        runCurrent()
        assertEquals(listOf("PAY-9"), actions.cardCalls)
        assertEquals(listOf("Retries back off"), tickets.state.value.selected?.card?.acceptance)

        actions.cardAnswer = TicketCard(key = "PAY-9", cached = false)
        tickets.select(PAY9)!!.join()
        runCurrent()
        assertNull(tickets.state.value.selected?.card, "nothing cached: nothing to show")
    }

    /** A hub without `card` is not asked, and the plan still answers. */
    @Test
    fun a_hub_without_the_card_is_not_asked_for_one() = runTest {
        val caps = HubCapabilities.of(ToolCatalog(setOf("work", "work_link"), mapOf("work" to setOf("tickets", "resume_plan"))))
        val actions = FakeWorkActions().apply { planAnswer = plan() }
        val tickets = vm(WorkFleet(caps = caps), actions, backgroundScope, Nav())
        tickets.select(PAY9)!!.join()
        runCurrent()
        assertEquals(emptyList(), actions.cardCalls)
        assertTrue(tickets.state.value.selected!!.canResume)
    }

    /** Past work is listed newest first, and whether or not a session is live on the ticket now. */
    @Test
    fun past_work_is_listed_newest_first_even_beside_a_live_session() = runTest {
        val actions = FakeWorkActions().apply {
            planAnswer = plan(live = listOf(LiveWork(sessionId = 5))).copy(
                candidates = listOf(
                    ResumeCandidate(linkId = 1, endedAt = 100, name = "first"),
                    ResumeCandidate(linkId = 2, endedAt = 300, name = "latest", hostAlias = "pine", branch = "pay-9", prUrl = "https://gh/pr/2", conversations = 2),
                ),
            )
        }
        val tickets = vm(WorkFleet(rows = listOf(alive(5))), actions, backgroundScope, Nav())
        tickets.select(PAY9)!!.join()
        runCurrent()
        val detail = tickets.state.value.selected!!
        assertEquals(5L, detail.liveSessionId)
        assertEquals(listOf("latest", "first"), detail.pastWork.map { it.name })
        assertEquals("latest · on pine · pay-9 · PR https://gh/pr/2 · 2 conversations", pastWorkLine(detail.pastWork.first()))
        assertEquals("first", pastWorkLine(detail.pastWork.last()))
    }

    /** With two orgs, each ticket row names its org by its tracker; with one, none does. */
    @Test
    fun tickets_name_their_org_only_when_there_are_several() = runTest {
        val fleet = WorkFleet()
        val actions = FakeWorkActions().apply {
            ticketsAnswer = mapOf("mine" to listOf(PAY9.copy(trackerId = 7), PAY7.copy(trackerId = 8)))
        }
        val tickets = vm(fleet, actions, backgroundScope, Nav())
        fleet.orgs.value = OrgDirectory.of(listOf(OrgDetail(1, "Acme", trackers = listOf(OrgTracker(7)))))
        tickets.open()
        runCurrent()
        assertEquals(emptyMap(), tickets.state.value.ticketOrgs, "one org: no labels")

        fleet.orgs.value = OrgDirectory.of(
            listOf(OrgDetail(1, "Acme", trackers = listOf(OrgTracker(7))), OrgDetail(2, "Side", trackers = listOf(OrgTracker(8)))),
        )
        runCurrent()
        assertEquals(mapOf(90L to "Acme", 70L to "Side"), tickets.state.value.ticketOrgs)
    }

    /** A hub that names `work_link archive_item`: Archive is offered. */
    private val ARCHIVING = HubCapabilities.of(
        ToolCatalog(setOf("work", "work_link"), mapOf("work_link" to setOf("start", "resume", "archive_item"))),
    )

    @Test
    fun archived_tickets_are_read_only_once_the_archived_list_is_picked() = runTest {
        val archived = PAY9.copy(archivedAt = 100)
        val actions = FakeWorkActions().apply { ticketsAnswer = mapOf("mine" to listOf(PAY7), "archived" to listOf(archived)) }
        val tickets = vm(WorkFleet(caps = ARCHIVING), actions, backgroundScope, Nav())
        tickets.open()
        runCurrent()
        assertFalse("tickets archived" in actions.calls, "All never reads Archived")
        assertEquals(listOf("My work", "Current sprint", "Recent"), tickets.state.value.sections.map { it.title })

        tickets.toggleList(TicketList.ARCHIVED)
        runCurrent()
        assertTrue("tickets archived" in actions.calls)
        assertEquals(listOf("Archived"), tickets.state.value.sections.map { it.title })
        assertEquals(listOf("PAY-9"), tickets.state.value.sections[0].tickets.map { it.key })

        tickets.clearAll()
        runCurrent()
        assertEquals(listOf("My work", "Current sprint", "Recent"), tickets.state.value.sections.map { it.title }, "back to All: Archived is hidden again")

        // Review w40-8: archived elsewhere since; picking Archived again reads it again.
        actions.ticketsAnswer = mapOf("mine" to emptyList(), "archived" to listOf(archived, PAY7.copy(archivedAt = 200)))
        tickets.toggleList(TicketList.ARCHIVED)
        runCurrent()
        assertEquals(listOf("PAY-9", "PAY-7"), tickets.state.value.sections[0].tickets.map { it.key })
    }

    @Test
    fun archive_and_unarchive_ask_the_hub_and_read_the_lists_again() = runTest {
        val actions = FakeWorkActions().apply { ticketsAnswer = mapOf("mine" to listOf(PAY9)) }
        val tickets = vm(WorkFleet(caps = ARCHIVING), actions, backgroundScope, Nav())
        tickets.open()
        runCurrent()
        tickets.select(PAY9)
        runCurrent()
        assertTrue(tickets.state.value.selected!!.canArchive)
        assertEquals("Archive", archiveLabel(tickets.state.value.selected!!.ticket))

        actions.calls.clear()
        actions.ticketsAnswer = mapOf("mine" to emptyList())
        tickets.toggleArchived()
        runCurrent()
        assertEquals("archive 90 true", actions.calls.first())
        assertTrue("tickets mine" in actions.calls, "the lists are read again")
        assertEquals(emptyList(), tickets.state.value.sections[0].tickets, "it left My work")
        assertEquals("Unarchive", archiveLabel(tickets.state.value.selected!!.ticket))

        actions.calls.clear()
        tickets.toggleArchived()
        runCurrent()
        assertEquals("archive 90 false", actions.calls.first())
        assertEquals("Archive", archiveLabel(tickets.state.value.selected!!.ticket))
    }

    @Test
    fun a_hub_without_archive_item_or_a_readonly_token_offers_no_archive() = runTest {
        val actions = FakeWorkActions().apply { ticketsAnswer = mapOf("mine" to listOf(PAY9)) }
        val older = vm(WorkFleet(), actions, backgroundScope, Nav())
        older.open()
        runCurrent()
        older.select(PAY9)
        runCurrent()
        assertFalse(older.state.value.selected!!.canArchive)
        assertNull(older.toggleArchived())

        val readonly = vm(WorkFleet(caps = ARCHIVING), actions, backgroundScope, Nav(), canWrite = false)
        readonly.open()
        runCurrent()
        readonly.select(PAY9)
        runCurrent()
        assertFalse(readonly.state.value.selected!!.canArchive)
    }
}
