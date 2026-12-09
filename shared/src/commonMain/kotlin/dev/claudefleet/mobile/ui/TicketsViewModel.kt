package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.data.WorkActions
import dev.claudefleet.mobile.model.Facet
import dev.claudefleet.mobile.model.OrgDirectory
import dev.claudefleet.mobile.model.OrgInfo
import dev.claudefleet.mobile.model.ResumeCandidate
import dev.claudefleet.mobile.model.ResumePlan
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.Ticket
import dev.claudefleet.mobile.model.TicketCard
import dev.claudefleet.mobile.model.TicketFacetId
import dev.claudefleet.mobile.model.TicketFilters
import dev.claudefleet.mobile.model.TicketList
import dev.claudefleet.mobile.model.TicketSessionFilter
import dev.claudefleet.mobile.model.TicketSort
import dev.claudefleet.mobile.model.TrackerRow
import dev.claudefleet.mobile.model.WorkStatusFilter
import dev.claudefleet.mobile.model.sortTickets
import dev.claudefleet.mobile.model.ticketFacets
import dev.claudefleet.mobile.model.ticketMatchesQuery
import dev.claudefleet.mobile.model.ticketStatusNames
import dev.claudefleet.mobile.model.without
import dev.claudefleet.mobile.net.HubCapabilities
import dev.claudefleet.mobile.net.HubCapabilities.Companion.WORK
import dev.claudefleet.mobile.net.HubCapabilities.Companion.WORK_LINK
import dev.claudefleet.mobile.net.HubError
import dev.claudefleet.mobile.net.existingSessionId
import dev.claudefleet.mobile.net.isUnknownAction
import dev.claudefleet.mobile.store.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * One section of the Tickets sheet: a hub view and what it answered. In
 * [TicketsUiState.sections], [tickets] is what the filters let through, in
 * the chosen sort, and [total] is how many the hub listed — so a section can
 * say "Nothing here" apart from "3 hidden by filters".
 */
data class TicketSection(val view: String, val title: String, val tickets: List<Ticket>, val total: Int = tickets.size)

/** What a person can do with the ticket they tapped. */
data class TicketDetail(
    val ticket: Ticket,
    /** A session already on it: **Open** jumps there, and nothing starts a second one. */
    val liveSessionId: Long? = null,
    /** **Start here** — only with no live session, a write credential, and `work_link start`. */
    val canStart: Boolean = false,
    /** Past work the hub can pick up (`resume_plan` allows `last`), once the plan has answered. */
    val plan: ResumePlan? = null,
    val canResume: Boolean = false,
    /** Where a resume may go: the plan's reachable hosts, its own suggestion first. */
    val resumeHosts: List<String> = emptyList(),
    val resumeHost: String? = null,
    /**
     * The ticket's context card (`work card`, claude-fleet M9.2): its
     * acceptance criteria, or an excerpt — null until it answers, and on a
     * hub without the action or a key it has not cached.
     */
    val card: TicketCard? = null,
    /**
     * Past work on the key, newest first — the resume plan's candidates,
     * shown whether or not a session is live on it now: what was done
     * before is worth reading either way.
     */
    val pastWork: List<ResumeCandidate> = emptyList(),
    /**
     * Why Resume is not offered, in the hub's words ([resumeWhyNot]): the
     * plan's `last` mode said no, and why. Null when it said yes or gave
     * no reason, and while a session is live on the ticket.
     */
    val resumeWhyNot: String? = null,
    /** What is wrong with the ticket or its tracker, as plain text ([ticketTrouble]). */
    val trouble: List<String> = emptyList(),
    /**
     * **Archive** / **Unarchive** — a write credential and a hub that names
     * `work_link archive_item` (claude-fleet migration 190). Which of the two
     * is the ticket's [Ticket.archived].
     */
    val canArchive: Boolean = false,
)

/**
 * **Resume**, waiting on the person's yes: what it will pick up and where.
 * The tap only asks; [TicketsViewModel.confirmResume] is what calls the hub,
 * and it resumes exactly this key on exactly this host.
 */
data class ResumeConfirm(val key: String, val title: String, val host: String?)

data class TicketsUiState(
    /** The hub has the work graph at all; without it the sheet is never offered. */
    val available: Boolean = false,
    val open: Boolean = false,
    val sections: List<TicketSection> = emptyList(),
    val loading: Boolean = false,
    val query: String = "",
    /** What a search found — drawn above the sections. */
    val found: Ticket? = null,
    /** What a search in words found in the hub's whole cache, beyond the
     *  tickets the sections already list. */
    val matches: List<Ticket> = emptyList(),
    val selected: TicketDetail? = null,
    val busy: Boolean = false,
    val error: Friendly? = null,
    /** [error] is a failed read of the lists: the banner offers Retry (review w53-7). */
    val readFailed: Boolean = false,
    /** A Resume asked for and not yet confirmed or cancelled; the sheet asks while it is set. */
    val confirmResume: ResumeConfirm? = null,
    /**
     * Ticket id → the name of its org (by its tracker), when the hub has two
     * or more orgs; empty otherwise, which draws no org labels at all.
     */
    val ticketOrgs: Map<Long, String> = emptyMap(),
    /** What narrows the lists; remembered on the device, like the Sessions list's. */
    val filters: TicketFilters = TicketFilters(),
    /** How each section is ordered — a view, outside the filters and their count. */
    val sort: TicketSort = TicketSort.TRACKER,
    /** The sheet shows its filter page instead of the lists. */
    val filtersOpen: Boolean = false,
    /** Every filter that is on, the search text included: what the empty state names. */
    val facets: List<Facet<TicketFacetId>> = emptyList(),
    /** Distinct tickets the lists show, and how many they hold unfiltered: "5 of 23". */
    val shown: Int = 0,
    val total: Int = 0,
    /** The filter page's chips: the tracker columns, orgs and trackers the lists hold. */
    val statusNameChoices: List<String> = emptyList(),
    val orgChoices: List<OrgInfo> = emptyList(),
    val trackerChoices: List<TrackerRow> = emptyList(),
) {
    /** The strip's chips: every facet but the one the search field already shows. */
    val stripFacets: List<Facet<TicketFacetId>> get() = facets.filterNot { it.id.onScreen }

    /** The lists hold tickets and the filters hide every one — the sheet says so, and why. */
    val allFiltered: Boolean get() = total > 0 && shown == 0 && facets.isNotEmpty()
}

/**
 * The Tickets sheet over the Sessions tab: *My work*, *Current sprint* and
 * *Recent* from the hub's tracker cache, and a search that takes a key or a
 * pasted URL. The phone is a pager, so this is a sheet and not a tab.
 *
 * Per ticket: **Open** when a session is already on it; otherwise **Start
 * here** (the New session form in ticket mode); and **Resume** when there is
 * past work, with a host picker and nothing else — the phone never edits the
 * hub's brief. Resume asks before it calls. A resume the hub refuses with
 * `E_EXISTS` opens the session it names instead.
 *
 * Every title and description here is third-party text: the screen draws it
 * as plain text only.
 */
class TicketsViewModel(
    private val fleet: FleetState,
    private val actions: WorkActions,
    private val scope: CoroutineScope,
    private val canWrite: Boolean,
    /** Show a session — an Open, a resume, or an `E_EXISTS` jump. */
    private val onOpenSession: (Long) -> Unit,
    /** Open the New session form in ticket mode for this key. */
    private val onStartHere: (String) -> Unit,
    /** Where the filters and the sort are remembered; null remembers nothing. */
    private val prefs: Prefs? = null,
) {
    private data class Local(
        val filters: TicketFilters = TicketFilters(),
        val sort: TicketSort = TicketSort.TRACKER,
        val filtersOpen: Boolean = false,
        val open: Boolean = false,
        val sections: List<TicketSection> = emptyList(),
        val loading: Boolean = false,
        val query: String = "",
        val found: Ticket? = null,
        val matches: List<Ticket> = emptyList(),
        val selectedId: Long? = null,
        val selected: Ticket? = null,
        val plan: ResumePlan? = null,
        val card: TicketCard? = null,
        val resumeHost: String? = null,
        val confirmResume: ResumeConfirm? = null,
        val busy: Boolean = false,
        val error: Friendly? = null,
        val readFailed: Boolean = false,
    )

    private val local = MutableStateFlow(Local(filters = storedFilters(), sort = storedSort()))

    val state: StateFlow<TicketsUiState> =
        combine(
            fleet.capabilities,
            fleet.tickets,
            fleet.sessions,
            combine(fleet.orgs, fleet.trackers, ::Pair),
            local,
        ) { caps, cache, sessions, (orgs, trackers), l ->
            assemble(caps, cache, sessions, orgs, trackers, l)
        }.stateIn(
            scope,
            SharingStarted.Eagerly,
            assemble(
                fleet.capabilities.value,
                fleet.tickets.value,
                fleet.sessions.value,
                fleet.orgs.value,
                fleet.trackers.value,
                local.value,
            ),
        )

    /**
     * Open the sheet and read the three views — and *Archived* when the
     * filters pick it, which nobody reads otherwise.
     */
    fun open(): Job? {
        if (!fleet.capabilities.value.has(WORK, TICKETS)) return null
        local.update { it.copy(open = true, loading = true, error = null, readFailed = false) }
        return scope.launch { read(lists()) }
    }

    /** Read the lists again while the sheet is open: the failed-read banner's Retry (review w53-7). */
    fun refresh(): Job? {
        if (!local.value.open) return null
        local.update { it.copy(loading = true, error = null, readFailed = false) }
        return scope.launch { read(lists()) }
    }

    /** The lists a read covers: the defaults, and Archived while it is picked. */
    private fun lists(): List<TicketList> =
        TicketList.entries.filter { it in TicketList.defaults || local.value.filters.shows(it) }

    /** Read [lists] and put them in place of the sections the sheet holds, in list order. */
    private suspend fun read(lists: List<TicketList>) {
        try {
            val read = coroutineScope {
                lists.map { list -> async { TicketSection(list.wire, list.label, actions.tickets(list.wire)) } }
                    .map { it.await() }
            }
            fleet.rememberTickets(read.flatMap { it.tickets })
            local.update { l ->
                val byView = (l.sections + read).associateBy { it.view }
                val order = TicketList.entries.map { it.wire }
                l.copy(sections = byView.values.sortedBy { order.indexOf(it.view) }, loading = false, readFailed = false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            local.update { it.copy(loading = false, error = friendlyWork(t), readFailed = true) }
        }
    }

    /** Bumped by [close]: a resume that lands after it finds the person gone. */
    private var closes = 0

    fun close() {
        closes++
        // `busy` outlives the sheet: a resume still on the wire must not be
        // offered again on reopening (review w16-3).
        local.update { Local(filters = it.filters, sort = it.sort, sections = it.sections, busy = it.busy) }
    }

    // ── Filters ──

    fun openFilters() {
        local.update { it.copy(filtersOpen = true) }
    }

    fun closeFilters() {
        local.update { it.copy(filtersOpen = false) }
    }

    /**
     * A list's chip. From *All*, the tap picks that list alone — the chip
     * reads unselected under *All*, so a tap must select it, not hide it.
     * After that it adds or removes the list; none left, or all three, is *All*.
     */
    fun toggleList(list: TicketList) {
        setFilters { f ->
            val next = when {
                f.lists.isEmpty() -> setOf(list)
                list in f.lists -> f.lists - list
                else -> f.lists + list
            }
            f.copy(lists = if (next == TicketList.defaults) emptySet() else next)
        }
        // Archived is read only once it is picked, and each time it is: an
        // archive made from the other lists since the last read is not in
        // the copy held (review w40-8).
        val l = local.value
        if (list == TicketList.ARCHIVED && l.open && l.filters.shows(list)) {
            local.update { it.copy(loading = true) }
            scope.launch { read(listOf(list)) }
        }
    }

    fun toggleStatus(status: WorkStatusFilter) = setFilters { f ->
        f.copy(statuses = if (status in f.statuses) f.statuses - status else f.statuses + status)
    }

    /** A tracker column, matched case-insensitively, so "code review" and "Code Review" are one chip. */
    fun toggleStatusName(name: String) = setFilters { f ->
        val present = f.statusNames.firstOrNull { it.equals(name, ignoreCase = true) }
        f.copy(statusNames = if (present != null) f.statusNames - present else f.statusNames + name)
    }

    fun setOrg(id: Long?) = setFilters { it.copy(org = id) }

    fun setTracker(id: Long?) = setFilters { it.copy(tracker = id) }

    fun setSession(filter: TicketSessionFilter?) = setFilters { it.copy(session = filter) }

    /** One chip's ×: that filter back at its default. The search chip clears the field. */
    fun clearFacet(id: TicketFacetId) {
        if (id == TicketFacetId.SEARCH) local.update { it.copy(query = "", found = null, matches = emptyList()) } else setFilters { it.without(id) }
    }

    /** Every filter off and the search field empty: every listed ticket back. */
    fun clearAll() {
        local.update { it.copy(query = "", found = null, matches = emptyList()) }
        setFilters { TicketFilters() }
    }

    /** Tracker → Status → Updated → Tracker. Remembered, like the filters. */
    fun cycleSort() {
        var next = TicketSort.TRACKER
        local.update {
            next = it.sort.next
            it.copy(sort = next)
        }
        prefs?.putStringList(SORT_KEY, listOf(next.name))
    }

    /**
     * Change the filters and remember them. One `update {}`, with what it
     * committed read after, so two quick taps cannot both start from the
     * same value and lose one.
     */
    private fun setFilters(change: (TicketFilters) -> TicketFilters) {
        var stored = TicketFilters()
        local.update {
            stored = change(it.filters)
            it.copy(filters = stored)
        }
        prefs?.putStringList(FILTERS_KEY, listOf(json.encodeToString(TicketFilters.serializer(), stored)))
    }

    /** What was remembered; anything unreadable — an older or newer shape — is no filter at all. */
    private fun storedFilters(): TicketFilters {
        val stored = prefs?.getStringList(FILTERS_KEY)?.firstOrNull() ?: return TicketFilters()
        return try {
            json.decodeFromString(TicketFilters.serializer(), stored)
        } catch (_: Exception) {
            TicketFilters()
        }
    }

    private fun storedSort(): TicketSort {
        val stored = prefs?.getStringList(SORT_KEY)?.firstOrNull() ?: return TicketSort.TRACKER
        return TicketSort.entries.firstOrNull { it.name == stored } ?: TicketSort.TRACKER
    }

    fun onQuery(text: String) {
        // A search's matches were for the words it was given.
        local.update { it.copy(query = text, matches = if (text.trim() == it.query.trim()) it.matches else emptyList()) }
    }

    /**
     * A key such as `PAY-9` or a pasted ticket URL: the hub's cache, else one
     * live fetch. Anything else is words, searched for in the hub's whole
     * cache (key, title, assignees; accents ignored) and the caller's tasks.
     */
    fun search(): Job? {
        val reference = local.value.query.trim()
        if (reference.isEmpty()) return null
        if (!isTicketReference(reference)) return searchWords(reference)
        if (!fleet.capabilities.value.has(WORK, LOOKUP)) return null
        // An answer that lands after the sheet was closed belongs to no
        // sheet: it would be there on reopening, over an empty query (review w40-9).
        val asked = closes
        return scope.launch {
            local.update { it.copy(busy = true, error = null, found = null) }
            try {
                val ticket = actions.lookup(reference)
                fleet.rememberTickets(listOf(ticket))
                if (closes == asked) {
                    local.update { it.copy(found = ticket) }
                    select(ticket)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (t is HubError.Tool && t.isUnknownAction()) fleet.actionMissing(WORK, LOOKUP)
                if (closes == asked) local.update { it.copy(error = friendlyWork(t)) }
            } finally {
                local.update { it.copy(busy = false) }
            }
        }
    }

    private fun searchWords(words: String): Job? {
        if (!fleet.capabilities.value.has(WORK, TICKETS)) return null
        val asked = closes
        return scope.launch {
            local.update { it.copy(busy = true, error = null, found = null, matches = emptyList()) }
            try {
                val found = actions.searchTickets(words)
                fleet.rememberTickets(found)
                if (closes == asked) local.update { it.copy(matches = found) }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (closes == asked) local.update { it.copy(error = friendlyWork(t)) }
            } finally {
                local.update { it.copy(busy = false) }
            }
        }
    }

    /**
     * Show one ticket's actions, and ask the hub whether it has past work to
     * resume. The plan is a read (`work resume_plan`); a hub that answers
     * anything else — an older one's plain link list fails to parse — simply
     * offers no Resume.
     */
    fun select(ticket: Ticket?): Job? {
        local.update {
            it.copy(selectedId = ticket?.id, selected = ticket, plan = null, card = null, resumeHost = null, confirmResume = null)
        }
        val key = ticket?.key ?: return null
        val caps = fleet.capabilities.value
        return scope.launch {
            // The card and the plan are independent reads; neither waits on
            // the other, and either failing leaves the other standing.
            if (caps.has(WORK, CARD)) {
                launch {
                    val card = readOrNull(CARD) { actions.card(key) }?.takeIf { it.cached }
                    local.update { if (it.selectedId == ticket.id) it.copy(card = card) else it }
                }
            }
            if (caps.has(WORK, RESUME_PLAN)) {
                val plan = readOrNull(RESUME_PLAN) { actions.resumePlan(key) }
                local.update { if (it.selectedId == ticket.id) it.copy(plan = plan, resumeHost = plan?.hostAlias) else it }
            }
        }
    }

    /**
     * A read whose failure means "nothing to show": an older hub's answer
     * that does not parse, a key with no past work. An action the hub does
     * not know is forgotten for the connection.
     */
    private suspend fun <T> readOrNull(action: String, read: suspend () -> T): T? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        if (t is HubError.Tool && t.isUnknownAction()) fleet.actionMissing(WORK, action)
        null
    }

    fun selectResumeHost(alias: String) {
        local.update { it.copy(resumeHost = alias, confirmResume = null) }
    }

    /** **Open**: the session already on the ticket. */
    fun openLive() {
        val id = state.value.selected?.liveSessionId ?: return
        close()
        onOpenSession(id)
    }

    /** **Start here**: the New session form, in ticket mode. */
    fun startHere() {
        val detail = state.value.selected ?: return
        if (!detail.canStart) return
        val key = detail.ticket.key ?: return
        close()
        onStartHere(key)
    }

    /**
     * **Resume**: ask first. Resuming starts a session on a host, so the tap
     * only puts up the question — which key, on which host — and
     * [confirmResume] is what calls the hub.
     */
    fun resume() {
        val detail = state.value.selected ?: return
        val key = detail.ticket.key ?: return
        if (!detail.canResume || local.value.busy) return
        local.update { it.copy(confirmResume = ResumeConfirm(key, detail.ticket.title, it.resumeHost)) }
    }

    /** The person said no: nothing is resumed. */
    fun cancelResume() {
        local.update { it.copy(confirmResume = null) }
    }

    /**
     * The person said yes: resume the last conversation on the key and host
     * the question named. It runs in this view model's scope, which the
     * caller keeps as the fleet's — backing out never cancels a resume half
     * made. Checked again here: a ticket that has since gone live, or a
     * token that may not, resumes nothing.
     */
    fun confirmResume(): Job? {
        val ask = local.value.confirmResume ?: return null
        local.update { it.copy(confirmResume = null) }
        val detail = state.value.selected ?: return null
        if (detail.ticket.key != ask.key || !detail.canResume || local.value.busy) return null
        local.update { it.copy(busy = true, error = null) }
        val asked = closes
        return scope.launch {
            // The session opens only while the person is still on the sheet:
            // one who closed it, or whom a notification took elsewhere, is
            // not pulled into it when the resume lands (review w16-3); the
            // ticket's row shows it live.
            fun land(sessionId: Long) {
                val here = closes == asked
                local.update { it.copy(busy = false) }
                if (here) {
                    close()
                    onOpenSession(sessionId)
                }
            }
            try {
                land(actions.resume(ask.key, ask.host).id)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val jump = (t as? HubError.Tool)?.existingSessionId()
                if (jump != null) {
                    land(jump)
                } else {
                    if (t is HubError.Tool && t.isUnknownAction()) fleet.actionMissing(WORK_LINK, RESUME)
                    local.update { it.copy(busy = false, error = friendlyWork(t)) }
                }
            }
        }
    }

    /**
     * **Archive** the chosen ticket, or **Unarchive** an archived one: the
     * hub keeps it, so it leaves every list but *Archived* on every device.
     * Nothing changes in the ticket's tracker. The lists are read again after.
     */
    fun toggleArchived(): Job? {
        val detail = state.value.selected ?: return null
        if (!detail.canArchive || local.value.busy) return null
        val ticket = detail.ticket
        val on = !ticket.archived
        local.update { it.copy(busy = true, error = null) }
        return scope.launch {
            try {
                actions.archiveItem(ticket.id, on)
                val now = ticket.copy(archivedAt = if (on) ARCHIVED_NOW else null)
                fleet.rememberTickets(listOf(now))
                local.update { it.copy(busy = false, selected = if (it.selectedId == ticket.id) now else it.selected) }
                read(lists())
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (t is HubError.Tool && t.isUnknownAction()) fleet.actionMissing(WORK_LINK, ARCHIVE_ITEM)
                local.update { it.copy(busy = false, error = friendlyWork(t)) }
            }
        }
    }

    fun dismissError() {
        local.update { it.copy(error = null) }
    }

    private fun assemble(
        caps: HubCapabilities,
        cache: List<Ticket>,
        sessions: List<SessionRow>,
        orgs: OrgDirectory,
        trackers: List<TrackerRow>,
        l: Local,
    ): TicketsUiState {
        if (!caps.work) return TicketsUiState()
        // The cache is newer than a listing whenever a `work:item` frame has
        // landed since; the listing still decides which tickets are shown.
        val fresh = cache.associateBy { it.id }
        fun Ticket.current() = fresh[id]?.copy(liveSessionIds = liveSessionIds, views = views, description = description) ?: this
        val selected = (fresh[l.selectedId] ?: l.selected)?.let { ticket ->
            // Whoever knows of a live session wins: the fleet's own rows, the
            // ticket's listing, or the plan. Any one of them means Jump —
            // but the listing and the plan are snapshots from when the sheet
            // read them, so an id they name counts only while the fleet still
            // has that session. A session killed with the sheet open must turn
            // Open back into Resume, not jump to a row that is gone.
            val alive = sessions.mapTo(HashSet()) { it.id }
            val live = sessions.firstOrNull { it.work?.itemId == ticket.id }?.id
                ?: ticket.liveSessionIds.firstOrNull { it in alive }
                ?: l.plan?.live?.firstOrNull { it.sessionId in alive }?.sessionId
            val plan = l.plan?.takeIf { live == null }
            TicketDetail(
                ticket = ticket,
                liveSessionId = live,
                canStart = live == null && ticket.key != null && canWrite && caps.has(WORK_LINK, START),
                plan = plan,
                canResume = plan?.canResumeLast == true && canWrite && caps.has(WORK_LINK, RESUME),
                resumeHosts = plan?.let { p -> (listOfNotNull(p.hostAlias) + p.hosts).distinct() }.orEmpty(),
                resumeHost = l.resumeHost,
                card = l.card,
                pastWork = l.plan?.candidates.orEmpty().sortedByDescending { it.endedAt ?: Long.MIN_VALUE },
                resumeWhyNot = resumeWhyNot(plan),
                trouble = ticketTrouble(ticket, trackers),
                canArchive = canWrite && caps.lists(WORK_LINK, ARCHIVE_ITEM),
            )
        }
        val listedIds = l.sections.flatMapTo(HashSet()) { s -> s.tickets.map { it.id } }
        val matches = l.matches.filter { it.id !in listedIds && it.id != l.found?.id }
        val shown = l.sections.flatMap { it.tickets } + listOfNotNull(l.found, l.selected) + matches
        val ticketOrgs = if (orgs.orgs.size < 2) {
            emptyMap()
        } else {
            shown.mapNotNull { t -> orgs.orgOf(t)?.let { t.id to orgs.name(it) } }.toMap()
        }

        // The filters, over the listings as the cache now has them. The same
        // liveness rule as the detail's: a session the fleet still has.
        val alive = sessions.mapTo(HashSet()) { it.id }
        val liveItems = sessions.mapNotNullTo(HashSet()) { it.work?.itemId }
        val live = { t: Ticket -> t.id in liveItems || t.liveSessionIds.any { it in alive } }
        val f = l.filters
        val listed = l.sections
            .filter { s -> TicketList.of(s.view)?.let { f.shows(it) || it in TicketList.defaults } != false }
            .map { s -> s.copy(tickets = s.tickets.map { it.current() }) }
        val all = listed.flatMap { it.tickets }
        val sections = listed
            .filter { s -> TicketList.of(s.view)?.let { f.shows(it) } != false }
            .map { s ->
                val kept = s.tickets.filter { t -> f.matches(t, orgs::orgOf, live) && ticketMatchesQuery(t, l.query) }
                s.copy(tickets = sortTickets(kept, l.sort), total = s.tickets.size)
            }

        val orgIds = all.mapNotNullTo(LinkedHashSet()) { orgs.orgOf(it) }
        val orgChoices = if (orgs.orgs.size < 2 && f.org == null) {
            emptyList()
        } else {
            (orgIds + listOfNotNull(f.org)).map { id -> orgs.orgs[id] ?: OrgInfo(id, orgs.name(id)) }
                .sortedBy { it.name.lowercase() }
        }
        val trackerIds = all.mapNotNullTo(LinkedHashSet()) { it.trackerId } + listOfNotNull(f.tracker)
        val trackerChoices = trackerIds
            .map { id -> trackers.firstOrNull { it.id == id } ?: TrackerRow(id = id, name = "Tracker #$id") }
            .sortedBy { trackerName(it).lowercase() }
        return TicketsUiState(
            available = caps.has(WORK, TICKETS),
            open = l.open,
            sections = sections,
            loading = l.loading,
            query = l.query,
            found = l.found?.current(),
            matches = matches.map { it.current() },
            selected = selected,
            busy = l.busy,
            error = l.error,
            readFailed = l.readFailed,
            confirmResume = l.confirmResume?.takeIf { selected?.canResume == true && selected.ticket.key == it.key },
            ticketOrgs = ticketOrgs,
            filters = f,
            sort = l.sort,
            filtersOpen = l.filtersOpen,
            facets = ticketFacets(
                f,
                l.query,
                orgName = { id -> orgs.name(id) },
                trackerName = { id -> trackerChoices.firstOrNull { it.id == id }?.let(::trackerName) },
            ),
            shown = sections.flatMap { it.tickets }.distinctBy { it.id }.size,
            total = all.distinctBy { it.id }.size,
            statusNameChoices = ticketStatusNames(all),
            orgChoices = orgChoices,
            trackerChoices = if (trackerChoices.size > 1 || f.tracker != null) trackerChoices else emptyList(),
        )
    }

    private companion object {
        const val TICKETS = "tickets"
        const val CARD = "card"
        const val LOOKUP = "lookup"
        const val RESUME_PLAN = "resume_plan"
        const val START = "start"
        const val RESUME = "resume"
        const val ARCHIVE_ITEM = "archive_item"

        /** An archive's stamp until the lists are read again: only "archived or not" is read off it. */
        const val ARCHIVED_NOW = 1L
        const val FILTERS_KEY = "tickets.filters.v1"
        const val SORT_KEY = "tickets.sort"
        val json = Json { ignoreUnknownKeys = true }
    }
}

/** What a tracker chip reads: its name, else its provider. */
internal fun trackerName(t: TrackerRow): String = t.name.ifBlank { t.provider.ifBlank { "Tracker #${t.id}" } }

/**
 * A tracker key (`PAY-9`), a GitHub `owner/repo#12` or a pasted URL: what
 * `work lookup` resolves. Anything else typed in the search is words.
 */
internal fun isTicketReference(text: String): Boolean {
    val t = text.trim()
    return t.contains("://") || TICKET_KEY.matches(t) || GITHUB_ISSUE.matches(t)
}

private val TICKET_KEY = Regex("""^[A-Za-z][A-Za-z0-9_]{1,9}-\d{1,7}$""")
private val GITHUB_ISSUE = Regex("""^[\w.-]+/[\w.-]+#\d{1,9}$""")
