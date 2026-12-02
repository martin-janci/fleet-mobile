package dev.claudefleet.mobile.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The Today digest, `work { action: today, since }` (claude-fleet M9.1):
 * the sessions active since [since] grouped by their work, and what shipped.
 *
 * Mirrors `Today` in the hub's `service/work/today.rs`. The hub buckets each
 * group; the phone re-buckets after its org filter drops sessions, with the
 * hub's own rule ([bucketOf]). Every title is the tracker's text.
 */
@Serializable
data class Today(
    val since: Long = 0,
    val now: Long = 0,
    val groups: List<TodayGroup> = emptyList(),
    val shipped: List<TodayShipped> = emptyList(),
    /**
     * Missions waiting on a person (hub contract 15, gap plan G1.6), listed
     * beside the sessions in Needs you on the desktop. Absent from an older
     * hub, and when none waits.
     */
    val missions: List<TodayMission> = emptyList(),
)

/** A mission that waits on a person, as Today lists it (the hub's `TodayMission`). */
@Serializable
data class TodayMission(
    val id: Long,
    val name: String = "",
    @SerialName("org_id") val orgId: Long? = null,
    @SerialName("waiting_on") val waitingOn: MissionWait? = null,
)

@Serializable
data class TodayGroup(
    /** `waiting` | `in_progress` | `stale` — the hub's; see [bucketOf]. */
    val bucket: String = "",
    /** Null for the sessions with no work, which the hub groups per bucket. */
    val key: String? = null,
    @SerialName("item_id") val itemId: Long? = null,
    val title: String = "",
    @SerialName("status_category") val statusCategory: StatusCategory? = null,
    @SerialName("status_name") val statusName: String? = null,
    val url: String? = null,
    @SerialName("org_id") val orgId: Long? = null,
    val sessions: List<TodaySession> = emptyList(),
)

@Serializable
data class TodaySession(
    val id: Long,
    /** The friendly name, else the tmux name — the hub picks. */
    val name: String = "",
    @SerialName("host_alias") val hostAlias: String = "",
    @SerialName("last_activity_at") val lastActivityAt: Long = 0,
    @SerialName("org_id") val orgId: Long? = null,
    /** Why it needs a person: `waiting` | `stuck` | `failed` | `lifecycle`; null when nobody is needed. */
    val attention: String? = null,
    /**
     * `probably_waiting` when Jev proposes the session waits on a person
     * (contract 15). Kept apart from [attention], so it never puts its group
     * in Waiting.
     */
    val proposed: String? = null,
    /** `idle` (quiet for days) or `done` (its ticket is done, the session still running). */
    val stale: String? = null,
    @SerialName("claude_status") val claudeStatus: String? = null,
    @SerialName("pr_url") val prUrl: String? = null,
    @SerialName("ci_status") val ciStatus: String? = null,
)

@Serializable
data class TodayShipped(
    /** `done` (the ticket moved to done) or `pr` (a PR from ended work). */
    val how: String = "",
    val key: String? = null,
    val title: String = "",
    val url: String? = null,
    @SerialName("pr_url") val prUrl: String? = null,
    val at: Long = 0,
    @SerialName("org_id") val orgId: Long? = null,
)

/** A Today group's bucket, after the phone's org filter. */
enum class TodayBucket { Waiting, InProgress, Stale }

/**
 * What the Today sheet draws: the four sections, in the desktop's order, and
 * the missions waiting on a person, listed under Waiting on me (review w09-6).
 */
data class TodayView(
    val waiting: List<TodayGroup> = emptyList(),
    val inProgress: List<TodayGroup> = emptyList(),
    val shipped: List<TodayShipped> = emptyList(),
    val stale: List<TodayGroup> = emptyList(),
    val missions: List<TodayMission> = emptyList(),
) {
    val isEmpty: Boolean get() = waiting.isEmpty() && inProgress.isEmpty() && shipped.isEmpty() && stale.isEmpty() && missions.isEmpty()
}

/**
 * Local midnight of [nowSeconds] in unix seconds, for a clock [utcOffsetSeconds]
 * ahead of UTC: "today" is the viewer's, as on the desktop. Pure, so the
 * arithmetic is tested without a time zone; the offset comes from the platform.
 */
fun localMidnight(nowSeconds: Long, utcOffsetSeconds: Int): Long {
    val local = nowSeconds + utcOffsetSeconds
    return local - local.mod(DAY_SECONDS) - utcOffsetSeconds
}

private const val DAY_SECONDS = 86_400L

/** The hub's rule (`today.rs`), re-applied after the org filter drops sessions. */
fun bucketOf(sessions: List<TodaySession>): TodayBucket = when {
    sessions.any { it.attention != null } -> TodayBucket.Waiting
    sessions.isNotEmpty() && sessions.all { it.stale != null } -> TodayBucket.Stale
    else -> TodayBucket.InProgress
}

/**
 * Cut the digest to [org] — null keeps everything — the way the Sessions
 * list's org filter does: a session by [orgOfSession] (its live row's org,
 * which falls back to the digest's own `org_id` for a session the phone has
 * no row for), a shipped entry and a waiting mission by its `org_id`. Groups left empty are dropped
 * and the rest re-bucketed. The desktop's `scopeToday`, with an org id where
 * the desktop has a scope id.
 */
fun scopeToday(today: Today, org: Long?, orgOfSession: (TodaySession) -> Long?): TodayView {
    val waiting = mutableListOf<TodayGroup>()
    val inProgress = mutableListOf<TodayGroup>()
    val stale = mutableListOf<TodayGroup>()
    for (g in today.groups) {
        val sessions = if (org == null) g.sessions else g.sessions.filter { orgOfSession(it) == org }
        if (sessions.isEmpty()) continue
        val group = g.copy(sessions = sessions)
        when (bucketOf(sessions)) {
            TodayBucket.Waiting -> waiting += group
            TodayBucket.Stale -> stale += group
            TodayBucket.InProgress -> inProgress += group
        }
    }
    val shipped = if (org == null) today.shipped else today.shipped.filter { it.orgId == org }
    val missions = today.missions.filter { it.waitingOn != null && (org == null || it.orgId == org) }
    return TodayView(waiting, inProgress, shipped, stale, missions)
}

/**
 * Why a session is under Waiting on me, in the standup's words: the
 * desktop's `ATTENTION_WORDS`, pinned by the shared standup fixture. Any
 * other reason is printed as it came, as the desktop's copy does.
 */
private val ATTENTION_WORDS = mapOf(
    "waiting" to "waiting for an answer",
    "stuck" to "stuck",
    "failed" to "turn failed",
    "lifecycle" to "needs a look",
)

/** Why a session waits on a person, in the standup's words. */
fun attentionWords(reason: String): String = ATTENTION_WORDS[reason] ?: reason

/** How a session reads in a line: its name, and why it is listed. */
fun sessionPhrase(s: TodaySession, bucket: TodayBucket): String = when {
    bucket == TodayBucket.Waiting && s.attention != null -> "${s.name} (${attentionWords(s.attention)})"
    bucket == TodayBucket.Stale && s.stale != null ->
        "${s.name} (${if (s.stale == "done") "ticket done, session still running" else "idle"})"
    else -> s.name
}

/** `KEY title` for a group; the no-work group names nothing itself. */
fun groupLabel(key: String?, title: String): String {
    if (key.isNullOrEmpty()) return "No work"
    val t = title.trim()
    return if (t.isNotEmpty()) "$key $t" else key
}

private fun groupLines(g: TodayGroup, bucket: TodayBucket): List<String> {
    if (g.key.isNullOrEmpty()) return g.sessions.map { "- ${sessionPhrase(it, bucket)}" }
    val extras = buildList {
        g.statusName?.let { add(it) }
        g.sessions.firstOrNull { it.prUrl != null }?.let { s ->
            add(if (s.ciStatus != null) "PR ${s.prUrl} (CI ${s.ciStatus})" else "PR ${s.prUrl}")
        }
    }
    val names = g.sessions.joinToString(", ") { sessionPhrase(it, bucket) }
    val tail = (extras + names).filter { it.isNotEmpty() }.joinToString(" · ")
    return listOf("- ${groupLabel(g.key, g.title)}" + if (tail.isNotEmpty()) " — $tail" else "")
}

private fun shippedLine(x: TodayShipped): String {
    val label = if (!x.key.isNullOrEmpty()) groupLabel(x.key, x.title) else x.title.ifEmpty { "Untitled work" }
    val what = if (x.how == "done") "done" else "PR"
    val link = x.prUrl ?: x.url ?: ""
    return "- $label — $what" + if (link.isNotEmpty()) " $link" else ""
}

/**
 * The standup as plain text: Shipped, In progress, Waiting on me, Stale —
 * each only when it has something. The desktop's `standupText`, line for
 * line, so the same digest copies the same text from either. Tracker titles
 * are copied as they are: the clipboard is the person's own, not an agent's.
 *
 * [waitingSessions], when given, are Waiting on me's session lines as the
 * sheet draws them (the live Inbox rows, [waitingLine]) in place of the
 * digest's, so the copy says what the screen shows (review w09-6).
 */
fun standupText(v: TodayView, waitingSessions: List<String>? = null): String {
    val parts = mutableListOf<String>()
    fun section(title: String, lines: List<String>) {
        if (lines.isNotEmpty()) parts += (listOf(title) + lines).joinToString("\n")
    }
    section("Shipped", v.shipped.map(::shippedLine))
    section("In progress", v.inProgress.flatMap { groupLines(it, TodayBucket.InProgress) })
    section("Waiting on me", (waitingSessions ?: v.waiting.flatMap { groupLines(it, TodayBucket.Waiting) }) + v.missions.map(::missionLine))
    section("Stale", v.stale.flatMap { groupLines(it, TodayBucket.Stale) })
    return if (parts.isNotEmpty()) parts.joinToString("\n\n") + "\n" else "Nothing to report.\n"
}

/** "- Mission Ship 1.4 — sign the autonomy grant": the desktop's `missionLine`. */
fun missionLine(m: TodayMission): String {
    val w = m.waitingOn
    val words = when (w?.reason) {
        null -> "needs you"
        "question" -> "answer its question"
        "sign_grant" -> "sign the autonomy grant"
        "confirm" -> "${w.openCards} to confirm"
        else -> w.reason.replace('_', ' ')
    }
    return "- Mission ${m.name.ifBlank { "${m.id}" }} — $words"
}

/** A live waiting session as the standup reads it: "- pay (waiting for an answer)". */
fun waitingLine(name: String, reason: String?): String =
    "- " + if (reason != null) "$name (${attentionWords(reason)})" else name

/** A section of the Today sheet, as its filter chips name them. */
enum class TodaySection(val label: String) {
    Waiting("Waiting on me"),
    InProgress("In progress"),
    Shipped("Shipped"),
    Stale("Stale"),
}

/**
 * What the Today sheet's chips narrow the digest to — the phone's, on top of
 * the Sessions list's org filter ([scopeToday]); the desktop has no copy.
 * Empty [sections] shows every section, as *Any* does in the Sessions filters.
 */
data class TodayFilters(
    val sections: Set<TodaySection> = emptySet(),
    /** One host's sessions; null keeps every host. */
    val host: String? = null,
    /** Hide the sessions no ticket is linked to (the no-work groups). */
    val ticketsOnly: Boolean = false,
) {
    val any: Boolean get() = sections.isNotEmpty() || host != null || ticketsOnly
}

/**
 * [v] narrowed by [f]. The host filter drops sessions, so groups are
 * re-bucketed with the hub's rule ([bucketOf]), as [scopeToday] does after
 * the org filter: a group waiting only because of a session on another host
 * is in progress here. Shipped entries carry no host, so the host filter
 * leaves them alone — the sheet says so on the section.
 */
fun filterToday(v: TodayView, f: TodayFilters): TodayView {
    val waiting = mutableListOf<TodayGroup>()
    val inProgress = mutableListOf<TodayGroup>()
    val stale = mutableListOf<TodayGroup>()
    for (g in v.waiting + v.inProgress + v.stale) {
        if (f.ticketsOnly && g.key.isNullOrEmpty()) continue
        val sessions = if (f.host == null) g.sessions else g.sessions.filter { it.hostAlias == f.host }
        if (sessions.isEmpty()) continue
        val group = if (sessions.size == g.sessions.size) g else g.copy(sessions = sessions)
        when (bucketOf(sessions)) {
            TodayBucket.Waiting -> waiting += group
            TodayBucket.InProgress -> inProgress += group
            TodayBucket.Stale -> stale += group
        }
    }
    fun keep(s: TodaySection) = f.sections.isEmpty() || s in f.sections
    return TodayView(
        waiting = if (keep(TodaySection.Waiting)) waiting else emptyList(),
        inProgress = if (keep(TodaySection.InProgress)) inProgress else emptyList(),
        shipped = if (keep(TodaySection.Shipped)) v.shipped else emptyList(),
        stale = if (keep(TodaySection.Stale)) stale else emptyList(),
        // A mission names no host and no ticket: only the section chips narrow it.
        missions = if (keep(TodaySection.Waiting)) v.missions else emptyList(),
    )
}

/**
 * The view beside the live Waiting list (the Inbox's rows, [live] by session
 * id), which the sheet draws in place of the digest's Waiting groups. A group
 * the digest files under Waiting holds every session of its ticket, the
 * working ones too, and sessions the live list leaves out (not this person's
 * to answer): those are not dropped with the group but filed by what else
 * they are, In progress or Stale (review w40-2).
 */
fun TodayView.besideLiveWaiting(live: Set<Long>): TodayView {
    val moved = waiting.mapNotNull { g ->
        val rest = g.sessions.filter { it.id !in live }.map { it.copy(attention = null) }
        if (rest.isEmpty()) null else g.copy(sessions = rest)
    }
    val (toStale, toProgress) = moved.partition { bucketOf(it.sessions) == TodayBucket.Stale }
    return copy(waiting = emptyList(), inProgress = inProgress + toProgress, stale = stale + toStale)
}

/** How many entries a section lists: its tasks (a no-work group counts once), or its shipped lines. */
fun TodayView.count(s: TodaySection): Int = when (s) {
    TodaySection.Waiting -> waiting.size + missions.size
    TodaySection.InProgress -> inProgress.size
    TodaySection.Shipped -> shipped.size
    TodaySection.Stale -> stale.size
}

/** Every session the view lists, once each. */
val TodayView.sessions: List<TodaySession>
    get() = (waiting + inProgress + stale).flatMap { it.sessions }.distinctBy { it.id }

/** The hosts the view's sessions run on, sorted — the sheet's host chips. */
fun todayHosts(v: TodayView): List<String> = v.sessions.map { it.hostAlias }.filter { it.isNotEmpty() }.distinct().sorted()


/**
 * The words on a session's attention chip. The hub's reasons
 * (`attention.rs`'s `Reason`) are wire tokens — `ci_failing` must never
 * reach a screen as it is, and an unknown one reads as words rather than
 * snake case. The standup keeps [sessionPhrase]'s words, the desktop's,
 * byte for byte; this is the sheet's alone.
 */
fun attentionLabel(reason: String): String = reasonLabel(reason)

/** The words on a stale session's chip: why it is listed under Stale. */
fun staleLabel(stale: String): String = if (stale == "done") "Ticket done" else "Idle"

/** Whether any group is the no-work one — what *Tickets only* would hide. */
val TodayView.hasUnlinked: Boolean get() = (waiting + inProgress + stale).any { it.key.isNullOrEmpty() }
