package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.model.TidyApplyItem
import dev.claudefleet.mobile.model.TidyApplyResult
import dev.claudefleet.mobile.model.TidyCandidate

/**
 * Tidy-up's rules, held to the desktop's `tidy.ts`: what a candidate may be
 * turned into, what is suggested, and what is ticked to begin with.
 */
enum class TidyChoice(val wire: String, val label: String) {
    // One name on every surface: the desktop's tidy.ts says "Clean up".
    SafeKill("safe_kill", "Clean up"),
    Kill("kill", "Kill"),
    // The desktop's words (tidy.ts, review 12-08 w56-7): Snooze and Keep read the same to a person.
    Archive("archive", "Archive"),
    Snooze("snooze", "Keep for $KEEP_DAYS days"),
    Never("never", "Never"),
    Keep("keep", "Keep for $KEEP_DAYS days"),
}

/** How long Keep (and Snooze) hold a session out of Tidy-up. */
const val KEEP_DAYS: Int = 7

private val REASON_LABELS = mapOf(
    "done_idle" to "Done and idle",
    "pr_merged_idle" to "PR merged, idle",
    "not_planned" to "Won't do / duplicate",
    "duplicate_worktree" to "Duplicate on one worktree",
    "ghost_expiring" to "Lost session about to expire",
    "idle_unlinked" to "Idle, no work linked",
)

internal fun tidyReasonLabel(reason: String): String = REASON_LABELS[reason] ?: reason.replace('_', ' ')

/** What [c] may become: its suggested kill, then what its link allows (archive, snooze, never), or keep. */
internal fun tidyChoices(c: TidyCandidate): List<TidyChoice> = buildList {
    if (c.action == "safe_kill") add(TidyChoice.SafeKill)
    if (c.action == "kill") add(TidyChoice.Kill)
    if (c.linkId != null) {
        if (c.action != "resume_or_expire" && !c.archived) add(TidyChoice.Archive)
        add(TidyChoice.Snooze)
        add(TidyChoice.Never)
    } else if (c.action == "safe_kill" || c.action == "kill") {
        add(TidyChoice.Keep)
    }
}

/** The suggested choice: the hub's own action when it is one, else the first offered. */
internal fun tidyDefault(c: TidyCandidate): TidyChoice? {
    val choices = tidyChoices(c)
    return choices.firstOrNull { it.wire == c.action } ?: choices.firstOrNull()
}

/** What to send for the ticked candidates, each with its chosen (or suggested) action. */
internal fun tidyItems(
    candidates: List<TidyCandidate>,
    ticked: Set<Long>,
    chosen: Map<Long, TidyChoice>,
): List<TidyApplyItem> = candidates.mapNotNull { c ->
    if (c.sessionId !in ticked) return@mapNotNull null
    val choice = chosen[c.sessionId] ?: tidyDefault(c) ?: return@mapNotNull null
    TidyApplyItem(
        sessionId = c.sessionId,
        action = choice.wire,
        linkId = c.linkId,
        days = KEEP_DAYS.takeIf { choice == TidyChoice.Snooze || choice == TidyChoice.Keep },
    )
}

/** An applied choice that **Undo** can take back: an archive (`unarchive` restores the link). */
internal fun tidyUndoable(item: TidyApplyItem): Boolean = item.action == TidyChoice.Archive.wire && item.linkId != null

/** The hub's outcome for a kill it only asked for: Claude commits and pushes first, the session still runs. */
internal const val TIDY_SAFE_KILL_REQUESTED = "safe_kill_requested"

/** What the result says for a kill the hub refused to run without a yes on the hub (review w40-6). */
internal const val TIDY_NEEDS_YES = "needs a yes on the hub"

/**
 * One applied choice in the result's words: "Archived", "Killed", "Snoozed
 * 7 d". A kill is worded from the hub's [outcome], not from what was sent:
 * the hub looks at the worktree itself and only asks a session with
 * uncommitted work to finish (review w40-4).
 */
internal fun tidyDoneWord(action: String, outcome: String? = null): String = when (action) {
    TidyChoice.Kill.wire, TidyChoice.SafeKill.wire -> if (outcome == TIDY_SAFE_KILL_REQUESTED) "Asked to finish and close" else "Killed"
    else -> tidyActionWord(action)
}

private fun tidyActionWord(action: String): String = when (action) {
    TidyChoice.Archive.wire -> "Archived"
    TidyChoice.Kill.wire, TidyChoice.SafeKill.wire -> "Killed"
    TidyChoice.Snooze.wire -> "Snoozed $KEEP_DAYS d"
    TidyChoice.Keep.wire -> "Kept $KEEP_DAYS d"
    TidyChoice.Never.wire -> "Never for this work"
    else -> action.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

/**
 * The result's headline: "✓ Archived 2, killed 1", counting what the hub
 * took (an archive taken back with Undo no longer counts); "Nothing was
 * applied" when it took none.
 */
internal fun tidyDoneLine(results: List<TidyApplyResult>, undone: Set<Long>): String {
    val took = results.filter { it.ok && it.sessionId !in undone }
    if (took.isEmpty()) return "Nothing was applied"
    val parts = took.groupBy { tidyDoneWord(it.action, it.outcome).substringBefore(' ') }.entries.mapIndexed { i, (word, rs) ->
        (if (i == 0) word else word.lowercase()) + " ${rs.size}" + if (word == "Asked") " to close" else ""
    }
    return "✓ " + parts.joinToString(", ")
}

/** What one row of the result says under the session's name. */
internal fun tidyOutcomeLine(r: TidyApplyResult, undone: Boolean): String = when {
    undone -> "Undone · back in the list"
    // Words only: the hub's outcome token (`archived`, `safe_kill_requested`) is not for reading.
    r.ok -> tidyDoneWord(r.action, r.outcome)
    else -> "Could not ${tidyVerb(r.action)}" +
        (r.error?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")
}

/** A candidate's reason line on the New sheet: the rule's reason, its ticket, how long it has been idle. */
internal fun tidyReasonLine(c: TidyCandidate): String = listOfNotNull(
    tidyReasonLabel(c.reason),
    c.key?.takeIf { it.isNotBlank() }?.let { k -> listOfNotNull(k, c.itemStatus?.takeIf { it.isNotBlank() }).joinToString(" is ") },
    c.idleSecs?.let { "idle ${formatIdle(it)}" },
).joinToString(" · ")

/** The verb for a choice, as "Could not …" says it. */
private fun tidyVerb(action: String): String = when (action) {
    TidyChoice.Kill.wire, TidyChoice.SafeKill.wire -> "kill"
    TidyChoice.Archive.wire -> "archive"
    TidyChoice.Snooze.wire -> "snooze"
    TidyChoice.Keep.wire -> "keep"
    TidyChoice.Never.wire -> "set never"
    else -> action.replace('_', ' ')
}

/** 90 → "1 min", 7200 → "2 h", 200000 → "2 d" — as the desktop's `formatIdle`. */
internal fun formatIdle(secs: Long): String {
    val s = secs.coerceAtLeast(0)
    return when {
        s >= 86_400 -> "${s / 86_400} d"
        s >= 3_600 -> "${s / 3_600} h"
        else -> "${(s / 60).coerceAtLeast(1)} min"
    }
}
