package dev.claudefleet.mobile.ui

import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.heightIn
import dev.claudefleet.mobile.ui.theme.OrbitTokens
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.claudefleet.mobile.model.FailingRoutine
import dev.claudefleet.mobile.model.GrantLevel
import dev.claudefleet.mobile.model.MyAccess
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.AccountUsageSnapshot
import dev.claudefleet.mobile.model.limitAt
import dev.claudefleet.mobile.model.askedAt
import dev.claudefleet.mobile.ui.components.ScreenHeader
import dev.claudefleet.mobile.ui.help.TourAnchor
import dev.claudefleet.mobile.ui.help.TourAnchors
import dev.claudefleet.mobile.ui.help.tourAnchor
import dev.claudefleet.mobile.ui.kit.OrbitPullToRefresh
import dev.claudefleet.mobile.ui.kit.PhoneConnection
import dev.claudefleet.mobile.ui.kit.StatusWord
import dev.claudefleet.mobile.ui.theme.Fleet
import dev.claudefleet.mobile.ui.theme.StatusTone
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.OutlinedButton
import dev.claudefleet.mobile.model.Mission
import dev.claudefleet.mobile.model.ReviewRequest
import dev.claudefleet.mobile.model.reviewAskLine
import dev.claudefleet.mobile.model.AgentAction
import dev.claudefleet.mobile.model.AgentActionGroup
import dev.claudefleet.mobile.model.actionOrigin
import dev.claudefleet.mobile.model.actionBody
import dev.claudefleet.mobile.model.agentActionTitle
import dev.claudefleet.mobile.model.missionWaitLabel
import dev.claudefleet.mobile.model.loginLabel
import dev.claudefleet.mobile.model.relativeTime
import dev.claudefleet.mobile.model.relativeWithin
import dev.claudefleet.mobile.model.roomText
import dev.claudefleet.mobile.ui.kit.OrbitChip
import dev.claudefleet.mobile.ui.kit.BottomSheet
import dev.claudefleet.mobile.ui.kit.SheetAction
import dev.claudefleet.mobile.ui.kit.PhoneRow

/**
 * What needs a person, fleet-wide, oldest ask first: the New layout's first
 * tab. Not the Sessions list's *Needs you* filter, which follows that list's
 * other filters; the Inbox is every session that needs you, whatever the
 * Sessions tab is narrowed to, and its count is the bar's one badge.
 *
 * Sorted by when each one asked ([askedAt]: the hub's attention stamp, else
 * the nearest the phone has), so the one waiting longest is on top, then by
 * id so the list does not reshuffle on every event frame.
 */
fun inboxRows(sessions: List<SessionRow>, access: MyAccess = MyAccess.UNKNOWN): List<SessionRow> =
    sessions.filter { it.needsAttention && access.waitsOnMe(it) && answersHere(access.levelFor(it), it) }
        .sortedWith(compareBy<SessionRow, Long?>(nullsLast()) { it.askedAt }.thenBy { it.id })

/**
 * Jev's "probably waiting" rows (hub contract 15, gap plan G1.6): a
 * proposal, kept apart from [inboxRows] and never in its count — the Inbox
 * header says "+N proposed" instead. The desktop's `proposedRows`, oldest
 * first like the Inbox.
 */
fun proposedRows(
    sessions: List<SessionRow>,
    access: MyAccess = MyAccess.UNKNOWN,
    /** Readings set aside with Not waiting on this phone ([proposalKey]), left out (G5.4). */
    setAside: Set<String> = emptySet(),
): List<SessionRow> =
    sessions.filter { it.isProposed && access.mineOrUnclaimed(it) && proposalKey(it) !in setAside }
        .sortedWith(compareBy<SessionRow, Long?>(nullsLast()) { it.askedAt }.thenBy { it.id })

/**
 * Everything that needs this person, as one count: the Inbox's header, the
 * bar's badge and Today's "N need you" (review w09-6), so the three agree.
 */
fun needYouCount(sessions: Int, missions: Int, agentActions: Int, reviewAsks: Int, failedRoutines: Int): Int =
    sessions + missions + agentActions + reviewAsks + failedRoutines

/**
 * Whether [row], at share [level], is this person's to answer (review
 * w08-3, option a): their own (null) for any reason; shared at Answer only
 * while it asks something (a question or a form), at Steer also when its turn
 * failed (a prompt retries it). An account at its limit, a signed-out login
 * and every other reason are the owner's to act on: the hub refuses a
 * grantee the restart they take (review w05-2). At Watch nothing is theirs,
 * so it is neither counted nor notified.
 */
fun answersHere(level: String?, row: SessionRow): Boolean = when (level) {
    null -> true
    GrantLevel.ANSWER -> row.asksSomething
    GrantLevel.DRIVE -> row.asksSomething || row.attentionReason == "failed"
    else -> false
}

private val SessionRow.asksSomething: Boolean
    get() = attentionReason == "waiting" || pendingInput != null || pendingForm != null

/** One session someone else shared with this person, and at what level (redesign 11.10, the Watch board). */
data class SharedRow(val row: SessionRow, val level: String)

/**
 * The Inbox's *Shared with me* section: every session shared with this
 * person, most recently active first. At Watch its questions are its
 * owner's, so [inboxRows] leaves it out; at Answer or Steer a waiting one is
 * under *Needs you* as well (review w08-3).
 */
fun sharedRows(sessions: List<SessionRow>, access: MyAccess): List<SharedRow> =
    sessions.mapNotNull { row -> access.levelFor(row)?.let { SharedRow(row, it) } }
        .sortedWith(compareByDescending<SharedRow, Long?>(nullsFirst()) { it.row.lastActivityAt }.thenBy { it.row.id })

/**
 * "Watch · waiting for its owner": a shared row's line under its name. At
 * Watch the question is its owner's; at Answer or Steer it is this person's
 * to answer, so it reads "needs an answer" (review w08-2).
 */
internal fun sharedLine(s: SharedRow): String =
    GrantLevel.word(s.level) + when {
        !s.row.needsAttention -> ""
        s.level == GrantLevel.WATCH -> " · waiting for its owner"
        else -> " · needs an answer"
    }

/**
 * The word a needs-you row leads with: Paused for an account at its limit
 * (it waits on a reset or a switch, not an answer), Failed for stuck and
 * failed, else Needs you.
 */
internal fun inboxWord(row: SessionRow): StatusWord =
    when (StatusWord.of(StatusTone.of(row))) {
        StatusWord.PAUSED -> StatusWord.PAUSED
        StatusWord.FAILED -> StatusWord.FAILED
        else -> StatusWord.NEEDS_YOU
    }

/**
 * The Inbox's three views (boards MobileNav, MobileTutorials): Needs you,
 * Working, Done today. The boards say Running; the manual's six status words
 * say Working (review r14 CopyRulesTest).
 */
enum class InboxView(val label: String) { NeedsYou("Needs you"), Running("Working"), DoneToday("Done today") }

/** Running: the sessions working now, most recently active first. */
fun runningRows(sessions: List<SessionRow>): List<SessionRow> =
    sessions.filter { it.claudeStatus == "working" && it.stuckKind.isNullOrBlank() }
        .sortedWith(compareByDescending<SessionRow, Long?>(nullsLast()) { it.lastActivityAt }.thenBy { it.id })

/**
 * Done today: the sessions whose turn finished since [midnight] (local), the
 * newest first. A turn that ended with a question or a failure is under
 * Needs you instead; a working session is Running.
 */
fun doneTodayRows(sessions: List<SessionRow>, midnight: Long): List<SessionRow> =
    sessions.filter { r ->
        !r.needsAttention && r.stuckKind.isNullOrBlank() && (r.lastActivityAt ?: 0) >= midnight &&
            StatusWord.of(StatusTone.of(r.claudeStatus, r.stuckKind)).let { it == StatusWord.DONE || it == StatusWord.IDLE }
    }.sortedWith(compareByDescending<SessionRow, Long?>(nullsLast()) { it.lastActivityAt }.thenBy { it.id })

/**
 * "4 need you · 6 working · +1 proposed · 6 paused": the Inbox header's line,
 * in the Working chip's word and count (review w52-11);
 * Jev's proposals ([proposedRows]) never join the count, nor do the paused
 * rows ([pausedRows]), which are named so a mass loss is not silent (review w04-4).
 */
internal fun inboxSubtitle(needYou: Int, running: Int, proposed: Int = 0, paused: Int = 0): String =
    "$needYou need${if (needYou == 1) "s" else ""} you · $running working" +
        (if (proposed > 0) " · +$proposed proposed" else "") +
        (if (paused > 0) " · $paused paused" else "")

/**
 * The sessions fleet paused for no one to answer — lost, a ghost, on their way
 * out (`lifecycle`, state Paused): out of the Inbox and its notifications, and
 * counted in its header as the desktop's footer does (`notWaiting`, review w04-4).
 */
fun pausedRows(sessions: List<SessionRow>, access: MyAccess = MyAccess.UNKNOWN): List<SessionRow> =
    sessions.filter {
        (it.attention?.state == "paused" || it.attentionReason == "lifecycle") && access.mineOrUnclaimed(it)
    }

/**
 * What an empty Inbox says. "Nothing needs you" is a claim about the fleet,
 * and only a live hub can make it: while connecting or offline an empty list
 * may just be a list the phone has not been told about yet.
 */
internal fun inboxEmptyText(connection: PhoneConnection, aboveList: Boolean = false): String = when (connection) {
    // A proposed setting change above the list is an Inbox item too (review w52-6).
    PhoneConnection.Live -> if (aboveList) "Nothing else needs you." else "Nothing needs you."
    is PhoneConnection.Reconnecting -> "Connecting to the hub. Anything that needs you appears once it answers."
    is PhoneConnection.Offline -> "Not connected. This phone can't tell whether anything needs you until the hub answers."
    is PhoneConnection.Refused -> "Not connected. This hub can't be used from this phone."
}

@Composable
fun InboxScreen(
    rows: List<SessionRow>,
    running: Int,
    nowSeconds: Long,
    onOpenSession: (Long) -> Unit,
    onOpenToday: (() -> Unit)?,
    modifier: Modifier = Modifier,
    live: Boolean = true,
    /** Where the phone stands with the hub: what an empty Inbox may claim. */
    connection: PhoneConnection = PhoneConnection.Live,
    refreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    /** Above the list: the hub-version banner and the Update ready line (14.18), when there are any. */
    top: @Composable () -> Unit = {},
    /** [top] holds an item to decide (a proposed setting change): the empty line says "else" (review w52-6). */
    topItems: Boolean = false,
    /** Where the tour's stops are (14.22); null records nothing. */
    anchors: TourAnchors? = null,
    /** Account uuid → label, for a row's account and a paused row's line (step 4.10). */
    accountNames: Map<String, String> = emptyMap(),
    /** Account uuid → usage reading, for when a paused row's limit resets (step 4.10). */
    accountUsage: Map<String, AccountUsageSnapshot> = emptyMap(),
    /** Sessions shared with this person (redesign 11.10), drawn under *Needs you*. */
    shared: List<SharedRow> = emptyList(),
    /** The Running view's rows ([runningRows]); empty leaves the view switch out. */
    runningList: List<SessionRow> = emptyList(),
    /** The Done today view's rows ([doneTodayRows]). */
    doneTodayList: List<SessionRow> = emptyList(),
    /** Jev's "probably waiting" rows ([proposedRows]): named in the header, never counted. */
    proposed: Int = 0,
    /** The paused rows ([pausedRows]): named in the header, never counted (review w04-4). */
    paused: Int = 0,
    /** Those rows themselves (G5.4), drawn under Needs you with Not waiting. */
    proposedList: List<SessionRow> = emptyList(),
    /** Missions that wait on a person ([missionWaits]), rows of their own under the sessions (G5.4). */
    missionRows: List<Mission> = emptyList(),
    onOpenMission: (Long) -> Unit = {},
    /** Reviews a colleague asked of this person (claude-fleet "Ask for review…"), with Done. */
    reviews: ReviewRequestsUiState = ReviewRequestsUiState(),
    onReviewDone: (ReviewRequest) -> Unit = {},
    /** A session's name by id, for a review ask's title; null falls back to its number. */
    sessionTitle: (Long) -> String? = { null },
    /** The agents' actions waiting for a person (claude-fleet agents step 5), with Approve and Reject. */
    agentActions: AgentActionsUiState = AgentActionsUiState(),
    onApproveAction: (AgentAction) -> Unit = {},
    onRejectAction: (AgentAction) -> Unit = {},
    /** Approve or reject every action of a folded card. */
    onApproveActions: (AgentActionGroup) -> Unit = {},
    onRejectActions: (AgentActionGroup) -> Unit = {},
    /** Put away what the last agent-action press said ([AgentActionsUiState.lastNotice]). */
    onDismissActionNotice: () -> Unit = {},
    /** Pause all is on: an approved action waits for it to be off (review w52-4). */
    automationPaused: Boolean = false,
    /** The rows' inline answers (G5.4): what each row offers, and what was pressed. */
    inbox: InboxUiState = InboxUiState(),
    rowActions: (SessionRow) -> InboxRowActions = { InboxRowActions() },
    rowHandlers: InboxRowHandlers = InboxRowHandlers(),
    /** Routines whose newest run failed, which this person may change ([failedRoutineRows], review w09-7). */
    failedRoutines: List<FailingRoutine> = emptyList(),
    onOpenRoutine: (Long) -> Unit = {},
) {
    var view by rememberSaveable { mutableStateOf(InboxView.NeedsYou) }
    // A mission waiting on a person is one more thing that needs you (G5.4).
    // So is an agent's action waiting for an answer (agents step 5), and a
    // routine that failed (review w09-7).
    val needYou = needYouCount(rows.size, missionRows.size, agentActions.pending.size, reviews.asks.size, failedRoutines.size)
    Column(modifier = modifier.fillMaxSize()) {
        ScreenHeader(
            title = "Inbox",
            subtitle = inboxSubtitle(needYou, running, proposed, paused),
            modifier = Modifier.tourAnchor(anchors, TourAnchor.Header),
            actions = {
                onOpenToday?.let { TextButton(onClick = it, modifier = Modifier.tourAnchor(anchors, TourAnchor.Today)) { Text("Today") } }
            },
        )
        top()
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            for (v in InboxView.entries) {
                val n = when (v) {
                    InboxView.NeedsYou -> needYou
                    InboxView.Running -> runningList.size
                    InboxView.DoneToday -> doneTodayList.size
                }
                // Exclusive: said as a radio choice, not a check box (review 12-08 w43-3).
                FilterChip(
                    selected = v == view,
                    onClick = { view = v },
                    label = { Text("${v.label} $n") },
                    modifier = Modifier.exclusiveChoice("${v.label} $n", v == view) { view = v },
                )
            }
        }
        if (view != InboxView.NeedsYou) {
            val list = if (view == InboxView.Running) runningList else doneTodayList
            OrbitPullToRefresh(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    if (list.isEmpty()) {
                        item(key = "empty-${view.name}") {
                            Box(modifier = Modifier.fillParentMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    if (view == InboxView.Running) "Nothing is running." else "Nothing finished today yet.",
                                    color = Fleet.colors.fgMuted,
                                    fontSize = 15.sp,
                                )
                            }
                        }
                    }
                    items(list, key = { "${view.name}-${it.id}" }) { row ->
                        PhoneSessionRow(
                            row = row,
                            nowSeconds = nowSeconds,
                            live = live,
                            showHost = true,
                            accountName = row.accountUuid?.let(accountNames::get),
                            onClick = { onOpenSession(row.id) },
                        )
                    }
                }
            }
        } else OrbitPullToRefresh(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                // What the last Approve / Reject did, once its card is gone (review w52-2).
                agentActions.lastNotice?.let { said ->
                    item(key = "agent-notice") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(said, color = Fleet.colors.fg2, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = onDismissActionNotice) { Text("Dismiss") }
                        }
                    }
                }
                if (needYou == 0 && shared.isEmpty() && proposedList.isEmpty()) {
                    item(key = "empty") {
                        Box(modifier = Modifier.fillParentMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                            Text(inboxEmptyText(connection, topItems), color = Fleet.colors.fgMuted, fontSize = 15.sp, textAlign = TextAlign.Center)
                        }
                    }
                } else if (needYou > 0) {
                    item(key = "heading") {
                        Text(
                            "Needs you · oldest first",
                            color = Fleet.colors.fgMuted,
                            fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
                        )
                    }
                }
                items(rows, key = { it.id }) { row ->
                    Column {
                        PhoneSessionRow(
                            modifier = if (row.id == rows.first().id) Modifier.tourAnchor(anchors, TourAnchor.FirstRow) else Modifier,
                            row = row,
                            nowSeconds = nowSeconds,
                            live = live,
                            showHost = true,
                            since = row.askedAt,
                            accountName = row.accountUuid?.let(accountNames::get),
                            limit = row.accountUuid?.let(accountUsage::get)?.limitAt(nowSeconds, row.launchModel),
                            onClick = { onOpenSession(row.id) },
                        )
                        InboxRowButtons(
                            row = row,
                            a = rowActions(row),
                            inbox = inbox,
                            nowSeconds = nowSeconds,
                            handlers = rowHandlers,
                            onOpenLog = { onOpenSession(row.id) },
                            accountName = { accountNames[it] },
                        )
                    }
                }
                // One agent's repeats of the same write fold into one card
                // (2026-11-06: seven "Call jira.jira_update_issue" rows).
                items(agentActions.groups, key = { "agent-group-${it.key}" }) { g ->
                    if (g.items.size == 1) {
                        val (a, about) = g.items.first()
                        Column {
                            PhoneRow(
                                title = agentActionTitle(a, about),
                                line = actionOrigin(about).ifEmpty { "proposed by an agent" },
                                word = StatusWord.NEEDS_YOU,
                                lead = phoneLead(StatusWord.NEEDS_YOU, live),
                                age = relativeTime(a.createdAt.takeIf { it > 0 }, nowSeconds),
                                // No tap: the answer buttons are below (review 12-08 w43-8).
                                onClick = null,
                                chips = { OrbitChip("Agent") },
                            )
                            AgentActionButtons(a, agentActions, onApproveAction, onRejectAction)
                        }
                    } else {
                        AgentActionGroupCard(
                            g = g,
                            state = agentActions,
                            live = live,
                            nowSeconds = nowSeconds,
                            onApprove = onApproveAction,
                            onReject = onRejectAction,
                            onApproveAll = onApproveActions,
                            onRejectAll = onRejectActions,
                            paused = automationPaused,
                        )
                    }
                }
                items(reviews.asks, key = { "review-${it.id}" }) { r ->
                    Column {
                        PhoneRow(
                            title = sessionTitle(r.sessionId) ?: "Session ${r.sessionId}",
                            line = reviewAskLine(r) + (r.note?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                            word = StatusWord.NEEDS_YOU,
                            lead = phoneLead(StatusWord.NEEDS_YOU, live),
                            age = relativeTime(r.createdAt.takeIf { it > 0 }, nowSeconds),
                            onClick = { onOpenSession(r.sessionId) },
                            chips = { OrbitChip("Review") },
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 4.dp),
                        ) {
                            reviews.notices[r.id]?.let {
                                Text(it, color = Fleet.colors.fgMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            } ?: Spacer(Modifier.weight(1f))
                            TextButton(onClick = { onReviewDone(r) }, enabled = r.id !in reviews.busy) { Text("Done") }
                        }
                    }
                }
                items(missionRows, key = { "mission-${it.id}" }) { m ->
                    PhoneRow(
                        title = m.name.ifBlank { "Mission ${m.id}" },
                        line = m.waitingOn?.let(::missionWaitLabel).orEmpty(),
                        word = StatusWord.NEEDS_YOU,
                        lead = phoneLead(StatusWord.NEEDS_YOU, live),
                        age = relativeTime(m.waitingOn?.since?.takeIf { it > 0 }, nowSeconds),
                        onClick = { onOpenMission(m.id) },
                        chips = { OrbitChip("Mission") },
                    )
                }
                items(failedRoutines, key = { "routine-${it.run.id}" }) { f ->
                    PhoneRow(
                        title = f.routine.name.ifBlank { "Routine ${f.routine.id}" },
                        line = f.run.reason?.trim()?.takeIf { it.isNotEmpty() } ?: "Its last run failed",
                        word = StatusWord.FAILED,
                        lead = phoneLead(StatusWord.FAILED, live),
                        age = relativeTime(f.run.startedAt.takeIf { it > 0 }, nowSeconds),
                        onClick = { onOpenRoutine(f.routine.id) },
                        chips = { OrbitChip("Routine") },
                    )
                }
                if (proposedList.isNotEmpty()) {
                    item(key = "proposed-heading") {
                        Text(
                            "Proposed by Jev · not counted",
                            color = Fleet.colors.fgMuted,
                            fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                        )
                    }
                    items(proposedList, key = { "proposed-${it.id}" }) { row ->
                        Column {
                            PhoneSessionRow(
                                row = row,
                                nowSeconds = nowSeconds,
                                live = live,
                                showHost = true,
                                accountName = row.accountUuid?.let(accountNames::get),
                                onClick = { onOpenSession(row.id) },
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 4.dp),
                            ) {
                                Text(
                                    "Proposed by Jev · $PROPOSED_LINE",
                                    color = Fleet.colors.fg2,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { rowHandlers.onNotWaiting(row) }) { Text("Not waiting") }
                            }
                        }
                    }
                }
                if (shared.isNotEmpty()) {
                    item(key = "shared-heading") {
                        Text(
                            "Shared with me · ${shared.size}",
                            color = Fleet.colors.fgMuted,
                            fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                        )
                    }
                    items(shared, key = { "shared-${it.row.id}" }) { s ->
                        Column {
                            PhoneSessionRow(
                                row = s.row,
                                nowSeconds = nowSeconds,
                                live = live,
                                showHost = true,
                                accountName = s.row.accountUuid?.let(accountNames::get),
                                onClick = { onOpenSession(s.row.id) },
                            )
                            Text(
                                sharedLine(s),
                                color = Fleet.colors.fg2,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** What the Inbox's inline answers call (G5.4); the defaults do nothing. */
class InboxRowHandlers(
    val onRetry: (SessionRow) -> Unit = {},
    val onProposeSwitch: (SessionRow) -> Unit = {},
    val onConfirmSwitch: (SessionRow) -> Unit = {},
    val onCancelSwitch: (Long) -> Unit = {},
    val onWait: (Long, Long) -> Unit = { _, _ -> },
    val onNotWaiting: (SessionRow) -> Unit = {},
    /** A tap on a row's notice puts it away (review w17-5). */
    val onDismissNotice: (Long) -> Unit = {},
)

/**
 * A Needs you row's fix, under it (board MobileNav): Open log and Retry on a
 * failed row; Switch account and Wait on one paused at its account's limit.
 * Switch account asks first and moves only on Switch; Wait folds the buttons
 * into "Waiting for the reset". Neither is pre-selected.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentActionButtons(
    a: AgentAction,
    state: AgentActionsUiState,
    onApprove: (AgentAction) -> Unit,
    onReject: (AgentAction) -> Unit,
) {
    val notice = state.notices[a.id]
    val body = actionBody(a)
    if (!state.canAnswer && notice == null && body == null) return
    val busy = a.id in state.busy
    Column(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
        // What it will post, readable before Approve (review w52-3).
        body?.let { ActionBody(it) }
        if (state.canAnswer) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onApprove(a) }, enabled = !busy) { Text("Approve") }
                TextButton(onClick = { onReject(a) }, enabled = !busy) { Text("Reject") }
            }
        }
        notice?.let { Text(it, color = Fleet.colors.fg2, fontSize = 12.sp) }
    }
}

/**
 * One agent's proposals of the same write: "6 proposals: Jira: update issue",
 * from whom, Approve all / Reject all, and each item (which issue, which
 * fields) under Show each with its own Approve and Reject.
 */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun AgentActionGroupCard(
    g: AgentActionGroup,
    state: AgentActionsUiState,
    live: Boolean,
    nowSeconds: Long,
    onApprove: (AgentAction) -> Unit,
    onReject: (AgentAction) -> Unit,
    onApproveAll: (AgentActionGroup) -> Unit,
    onRejectAll: (AgentActionGroup) -> Unit,
    paused: Boolean = false,
) {
    var open by remember(g.key) { mutableStateOf(false) }
    // Approve all asks first, naming each write: one tap answers every one.
    var confirmingAll by remember(g.key) { mutableStateOf(false) }
    val newest = g.items.first().first
    val busy = g.items.any { it.first.id in state.busy }
    if (confirmingAll) {
        BottomSheet(
            title = "Approve all ${g.items.size}?",
            meta = (if (paused) "They run when automation resumes (Pause all is on)." else "Each runs within a minute.")
                .let { runs -> g.from?.let { "Proposed by $it. $runs" } ?: runs },
            onDismiss = { confirmingAll = false },
            primary = SheetAction("Approve all ${g.items.size}", enabled = !busy) {
                confirmingAll = false
                onApproveAll(g)
            },
            scrollable = true,
        ) {
            for ((a, about) in g.items) Text("• " + agentActionTitle(a, about), color = Fleet.colors.fg, fontSize = 14.sp)
        }
    }
    val notice = g.items.firstNotNullOfOrNull { state.notices[it.first.id] }
    Column {
        PhoneRow(
            title = "${g.items.size} proposals: ${g.what}",
            line = g.from?.let { "from $it" } ?: "proposed by an agent",
            word = StatusWord.NEEDS_YOU,
            lead = phoneLead(StatusWord.NEEDS_YOU, live),
            age = relativeTime(newest.createdAt.takeIf { it > 0 }, nowSeconds),
            onClick = { open = !open },
            chips = { OrbitChip("Agent") },
        )
        Column(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.canAnswer) {
                    OutlinedButton(onClick = { confirmingAll = true }, enabled = !busy) { Text("Approve all ${g.items.size}…") }
                    TextButton(onClick = { onRejectAll(g) }, enabled = !busy) { Text("Reject all") }
                }
                TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Show each") }
            }
            notice?.let { Text(it, color = Fleet.colors.fg2, fontSize = 12.sp) }
            if (open) {
                for ((a, about) in g.items) {
                    Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Text(agentActionTitle(a, about), color = Fleet.colors.fg, fontSize = 14.sp)
                        val age = relativeTime(a.createdAt.takeIf { it > 0 }, nowSeconds)
                        val line = listOf(actionOrigin(about, withFrom = false), age.orEmpty()).filter { it.isNotEmpty() }
                        if (line.isNotEmpty()) Text(line.joinToString(" · "), color = Fleet.colors.fgMuted, fontSize = 12.sp)
                        actionBody(a)?.let { ActionBody(it) }
                        if (state.canAnswer) {
                            val itemBusy = a.id in state.busy
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { onApprove(a) }, enabled = !itemBusy) { Text("Approve") }
                                TextButton(onClick = { onReject(a) }, enabled = !itemBusy) { Text("Reject") }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** An agent action's body behind "What it sends" (review w52-3). */
@Composable
private fun ActionBody(body: String) {
    var open by remember(body) { mutableStateOf(false) }
    TextButton(onClick = { open = !open }) { Text(if (open) "Hide what it sends" else "What it sends") }
    if (open) Text(body, color = Fleet.colors.fg, fontSize = 13.sp, lineHeight = 18.sp)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InboxRowButtons(
    row: SessionRow,
    a: InboxRowActions,
    inbox: InboxUiState,
    nowSeconds: Long,
    handlers: InboxRowHandlers,
    onOpenLog: () -> Unit,
    accountName: (String) -> String?,
) {
    val notice = inbox.notices[row.id]
    val target = inbox.switchTargets[row.id]
    val waiting = inbox.waiting[row.id]?.takeIf { it > nowSeconds }
    if (!a.any && notice == null) return
    val busy = row.id in inbox.busy
    val o = Fleet.colors
    Column(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
        when {
            target != null -> {
                Text("Resume under ${loginLabel(target, accountName)} · ${roomText(target)}?", color = o.fg2, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { handlers.onConfirmSwitch(row) }, enabled = !busy) { Text("Switch") }
                    TextButton(onClick = { handlers.onCancelSwitch(row.id) }, enabled = !busy) { Text("Cancel") }
                }
            }
            waiting != null -> Text(
                relativeWithin(waiting, nowSeconds)?.let { "Waiting for the reset · in $it" } ?: "Waiting for the reset",
                color = o.fg2,
                fontSize = 13.sp,
            )
            a.any -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (a.openLog) TextButton(onClick = onOpenLog) { Text("Open log") }
                if (a.retryPrompt != null) OutlinedButton(onClick = { handlers.onRetry(row) }, enabled = !busy) { Text("Retry") }
                if (a.switchAccount) OutlinedButton(onClick = { handlers.onProposeSwitch(row) }, enabled = !busy) { Text("Switch account") }
                a.waitUntil?.let { resets ->
                    waitLabel(resets, nowSeconds)?.let { label ->
                        TextButton(onClick = { handlers.onWait(row.id, resets) }, enabled = !busy) { Text(label) }
                    }
                }
            }
        }
        notice?.let {
            Text(
                it,
                color = o.fg2,
                fontSize = 12.sp,
                // The touch minimum, not the 12 sp line (review 12-08 w43-4).
                modifier = Modifier
                    .heightIn(min = OrbitTokens.spacing("touch-min").dp)
                    .clickable(onClickLabel = "Dismiss") { handlers.onDismissNotice(row.id) }
                    .wrapContentHeight(Alignment.CenterVertically),
            )
        }
    }
}
