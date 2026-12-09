package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.model.SessionEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * A session's event timeline, sorted the way the desktop's `timeline.ts`
 * sorts it, so the same event lands in the same filter on both: turns,
 * prompts, errors, ops, and everything else.
 */
enum class EventCategory(val label: String) {
    Turns("Turns"),
    Prompts("Prompts"),
    Errors("Errors"),
    Ops("Ops"),
    Other("Other"),
}

/** The filter chips, in the desktop's order; [EventCategory.Other] has none — it shows under no filter. */
val FILTER_CATEGORIES: List<EventCategory> =
    listOf(EventCategory.Turns, EventCategory.Prompts, EventCategory.Errors, EventCategory.Ops)

private val OPS_KINDS = setOf(
    // An automatic account switch restarts the session: an op, as the desktop's thread treats it (review w83-5).
    "account_switched",
    "killed", "recreated", "gc_killed", "playbook_applied", "mcp_call", "message_sent", "message_undeliverable",
)

private val TURN_KINDS = setOf(
    "conversation_started", "conversation_ended", "compact_started", "compact_done", "turn_done",
    "stop_blocked_for_message", "work_classify_nudge",
)

private val ERROR_KINDS = setOf("stop_block_cap_reached")

internal fun eventCategory(event: SessionEvent): EventCategory {
    val k = event.kind
    if (k == "stuck" || k.endsWith("_failed") || "error" in k || k in ERROR_KINDS) return EventCategory.Errors
    if (k == "status_change") {
        val d = event.detail.orEmpty().lowercase()
        return if (Regex("\\b(failed|blocked)\\b").containsMatchIn(d)) EventCategory.Errors else EventCategory.Turns
    }
    if (k in TURN_KINDS) return EventCategory.Turns
    if (k.startsWith("prompt") || k == "keys_sent") return EventCategory.Prompts
    if (k in OPS_KINDS || k.startsWith("repair") || k.startsWith("workspace") ||
        k.startsWith("safe_kill") || k.startsWith("task_")
    ) {
        return EventCategory.Ops
    }
    return EventCategory.Other
}

/** `turn_done` → `turn done`; an account switch in the desktop's words (review w83-5). */
internal fun kindLabel(kind: String): String = when (kind) {
    EVENT_SWITCHED -> "Switched account automatically"
    EVENT_SWITCH_FAILED -> "Automatic account switch failed"
    else -> kind.replace('_', ' ')
}

internal const val EVENT_SWITCHED = "account_switched"
internal const val EVENT_SWITCH_FAILED = "account_switch_failed"

/**
 * One automatic switch's timeline detail (hub `account_switch::detail`), the
 * desktop's `SwitchDetail`. Null when the detail is not one.
 */
internal data class SwitchDetail(
    val fromAccount: String,
    val toAccount: String,
    val profile: String? = null,
    val usedPct: Double? = null,
    val error: String? = null,
    val continued: Boolean = false,
    /** `limit` or `signed_out`: why the session had to move (review w83-4). */
    val reason: String? = null,
)

private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

internal fun parseSwitchDetail(detail: String?): SwitchDetail? {
    if (detail.isNullOrBlank()) return null
    val o: JsonObject = try {
        lenient.parseToJsonElement(detail).jsonObject
    } catch (_: Exception) {
        return null
    }
    fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val from = str("from_account") ?: return null
    val to = str("to_account") ?: return null
    return SwitchDetail(
        fromAccount = from,
        toAccount = to,
        profile = str("profile"),
        usedPct = (o["used_pct"] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.longOrNull?.toDouble() },
        error = str("error"),
        continued = (o["continue"] as? JsonPrimitive)?.booleanOrNull == true,
        reason = str("reason"),
    )
}

/**
 * The switch in words, for the timeline (review w83-5): "Now on work (ada@…) ·
 * personal ran out · 70% left · told to continue", or why it failed. Null for
 * any other event, or a detail that is not a switch's.
 */
internal fun switchLine(event: SessionEvent, accountName: (String) -> String? = { null }): String? {
    if (event.kind != EVENT_SWITCHED && event.kind != EVENT_SWITCH_FAILED) return null
    val d = parseSwitchDetail(event.detail) ?: return null
    val name = { uuid: String -> accountName(uuid) ?: uuid.take(8) }
    val from = name(d.fromAccount)
    val to = d.profile?.let { "$it (${name(d.toAccount)})" } ?: name(d.toAccount)
    val why = if (d.reason == "signed_out") "$from is signed out" else "$from ran out"
    if (event.kind == EVENT_SWITCH_FAILED) {
        return "$why · switching to $to failed${d.error?.let { " ($it)" } ?: ""}; it stays paused"
    }
    val left = d.usedPct?.let { " · ${(100 - it).coerceIn(0.0, 100.0).toInt()}% left" } ?: ""
    return "Now on $to · $why$left" + if (d.continued) " · told to continue" else ""
}

/** The detail on one line, cut to [max] characters with an ellipsis. */
internal fun shortDetail(detail: String?, max: Int = 120): String {
    if (detail == null) return ""
    val one = detail.replace(Regex("\\s+"), " ").trim()
    return if (one.length > max) one.take(max - 1) + "…" else one
}

/** No filter chosen shows everything; otherwise the events in any chosen category. */
internal fun filterEvents(events: List<SessionEvent>, active: Set<EventCategory>): List<SessionEvent> =
    if (active.isEmpty()) events else events.filter { eventCategory(it) in active }
