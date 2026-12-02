package dev.claudefleet.mobile.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.abs

/**
 * A mission (claude-fleet orchestration O1–O8): a goal a person runs as a
 * graph of tasks, which the hub's loop drives as far as a grant lets it.
 * `work { action: missions }` lists them; the fields the phone draws, and
 * nothing it would only carry.
 */
@Serializable
data class Mission(
    val id: Long,
    val name: String = "",
    val goal: String = "",
    /** `finite` | `continuous` — tolerant of more. */
    val mode: String = "finite",
    /** `draft` | `active` | `paused` | `completed` | `failed` | `cancelled`. */
    val state: String = "draft",
    /** The autonomy asked for, 0–3. */
    val level: Int = 0,
    val total: Int = 0,
    val done: Int = 0,
    @SerialName("updated_at") val updatedAt: Long = 0,
    val version: Long = 0,
    /** What it has spent, in micro-USD; from a contract-14 hub's list and detail. */
    @SerialName("cost_micros") val costMicros: Long? = null,
    /** The live grant's budget, in micro-USD, when it sets one (contract 14). */
    @SerialName("budget_micros") val budgetMicros: Long? = null,
    /** Why it waits on a person, when it does (contract 15, gap plan G1.6); null from an older hub. */
    @SerialName("waiting_on") val waitingOn: MissionWait? = null,
)

/**
 * A mission waiting on a person, and since when (the hub's `MissionWait`,
 * contract 15). [reason] is the hub's word — `question`, `sign_grant` or
 * `confirm` — kept as text so a reason a later hub adds still reads.
 */
@Serializable
data class MissionWait(
    val reason: String = "",
    /** Unix second it started waiting. */
    val since: Long = 0,
    /** Open cards in its confirm queue. */
    @SerialName("open_cards") val openCards: Int = 0,
)

/**
 * The wait that counts in Needs you (review w03-7): the hub's [Mission.waitingOn],
 * except that a paused mission counts only for the brake's own card. A brake
 * pauses the mission and asks at once, so its card is no older than the pause
 * ([Mission.updatedAt]); a question already open when the person paused it
 * (or pressed Pause all) waits for Resume, quietly.
 */
val Mission.personWait: MissionWait?
    get() = waitingOn?.takeIf { state != "paused" || it.since >= updatedAt }

/** "Waits on you · a question": a waiting mission's line, in words. */
fun missionWaitLabel(w: MissionWait): String {
    val what = when (w.reason) {
        "question" -> "a question"
        "sign_grant" -> "a grant to sign"
        "confirm" -> if (w.openCards == 1) "1 command to confirm" else "${w.openCards} commands to confirm"
        else -> w.reason.replace('_', ' ')
    }
    return "Waits on you · $what"
}

/** A member of a mission (`WorkItemRow`, the fields a line needs). */
@Serializable
data class MissionItem(
    val id: Long,
    val key: String? = null,
    val title: String = "",
    @SerialName("status_category") val statusCategory: String = "",
)

/** One node of the mission's graph: its derived state and wave. */
@Serializable
data class MissionNode(
    @SerialName("item_id") val itemId: Long,
    /** done | proposed | rejected | running | failed | held | doing | blocked | waiting | ready. */
    val state: String = "",
    val wave: Int = 0,
)

@Serializable
data class MissionGraph(val nodes: List<MissionNode> = emptyList())

/** One next step of the loop (`orchestrate::steps::Step`). */
@Serializable
data class MissionStep(
    /** `run` | `retry` | `review` | `test` | `integrate` | `close` | `complete` | `ask`. */
    val kind: String,
    @SerialName("item_id") val itemId: Long? = null,
    val role: String? = null,
    val reason: String = "",
    /** The loop may take it under a grant; an ask is a person's only. */
    val auto: Boolean = false,
)

/** One card of the confirm queue (`store::CardRow`): what the planner or the loop proposes. */
@Serializable
data class MissionCard(
    val id: Long,
    @SerialName("mission_id") val missionId: Long = 0,
    /** `planner` | `loop`. */
    val source: String = "",
    val kind: String = "",
    @SerialName("work_item_id") val workItemId: Long? = null,
    val payload: JsonObject? = null,
    /** `open` | `applied` | `dismissed` | `refused` | `stale`. */
    val state: String = "open",
    val note: String? = null,
    @SerialName("created_at") val createdAt: Long = 0,
)

/** A person's signature on what the loop may do on its own. */
@Serializable
data class MissionGrant(
    val level: Int = 0,
    @SerialName("granted_by") val grantedBy: String = "",
    @SerialName("budget_micros") val budgetMicros: Long? = null,
    @SerialName("expires_at") val expiresAt: Long = 0,
    /** The hosts its runs may use; null = any host the mission's owner may drive. */
    val hosts: List<String>? = null,
    @SerialName("max_parallel") val maxParallel: Int? = null,
    /** The login its runs bill: a credential profile; null = the host's own. */
    val profile: String? = null,
    /**
     * The grant lasts until the mission completes (claude-fleet #1003): the
     * hub stores it with [expiresAt] = [GRANT_UNTIL_DONE_AT] and its budget is
     * its only bound. A re-sign must say so again, never turn it into hours.
     */
    @SerialName("until_done") val untilDone: Boolean = false,
) {
    /** Until done by the flag, or by the hub's sentinel expiry when the flag is missing. */
    val lastsUntilDone: Boolean get() = untilDone || expiresAt >= GRANT_UNTIL_DONE_AT
}

/** The hub's `expires_at` for a grant that lasts until the mission completes (9999-12-31). */
const val GRANT_UNTIL_DONE_AT: Long = 253_402_300_799

/** The autonomy that applies: the least of the mission's level, the fleet's ceiling and a live grant. */
@Serializable
data class MissionAutonomy(
    val asked: Int = 0,
    val ceiling: Int = 0,
    val effective: Int = 0,
    val grant: MissionGrant? = null,
    val why: String = "",
    val enabled: Boolean = true,
)

/** The loop's view of a mission: its next steps, the cards waiting, the autonomy, what it spent. */
@Serializable
data class MissionPlan(
    val steps: List<MissionStep> = emptyList(),
    val cards: List<MissionCard> = emptyList(),
    val autonomy: MissionAutonomy = MissionAutonomy(),
    @SerialName("cost_micros") val costMicros: Long = 0,
    /** What the next run will likely cost (contract 14); absent with no history. */
    @SerialName("run_estimate") val runEstimate: RunEstimate? = null,
)

/** An average run's cost (`orchestrate::RunEstimate`). */
@Serializable
data class RunEstimate(
    val micros: Long = 0,
    /** How many finished runs it averages. */
    val runs: Int = 0,
    /** `mission` | `fleet`. */
    val basis: String = "",
)

/** `work { action: mission }`. */
@Serializable
data class MissionDetail(
    val mission: Mission,
    val items: List<MissionItem> = emptyList(),
    /** `running` | `blocked` | `waiting`, for an active mission only. */
    val phase: String? = null,
    val graph: MissionGraph = MissionGraph(),
    /** Whether this caller may change it: the buttons, not a fence. */
    @SerialName("may_change") val mayChange: Boolean = false,
    /** Absent for a draft or a finished mission, and from a hub before the loop. */
    val plan: MissionPlan? = null,
    /** What a finished mission leaves (G3.7); absent unless it finished, and from an older hub. */
    val finish: MissionFinish? = null,
    /**
     * The live sessions on its tasks, in any state of the mission (a running
     * one's workers included). Absent from a hub before it: read
     * [childSessions], which falls back to [finish]'s.
     */
    val sessions: List<MissionSession> = emptyList(),
) {
    /** The mission's live child sessions: [sessions], or a finished mission's from an older hub. */
    val childSessions: List<MissionSession> get() = sessions.ifEmpty { finish?.sessions.orEmpty() }
}

/** One live session on a mission's task (the hub's `FinishSession`). */
@Serializable
data class MissionSession(
    @SerialName("session_id") val sessionId: Long,
    /** The task it works on. */
    @SerialName("item_id") val itemId: Long = 0,
    @SerialName("host_alias") val hostAlias: String = "",
    @SerialName("tmux_name") val tmuxName: String = "",
    val kind: String = "",
    /** Its worktree's size in kB, once the host probe measured it. */
    @SerialName("worktree_kb") val worktreeKb: Long? = null,
)

/** A finished mission's leftovers; the phone reads only its sessions. */
@Serializable
data class MissionFinish(val sessions: List<MissionSession> = emptyList())

/** One step's outcome (`orchestrate::StepResult`). */
@Serializable
data class StepResult(
    val step: MissionStep,
    val ok: Boolean = false,
    val detail: String = "",
)

/** What `work_link { mission_start }` answers. */
@Serializable
data class StartOutcome(
    @SerialName("mission_id") val missionId: Long = 0,
    val results: List<StepResult> = emptyList(),
)

/** The key `mission_start` takes for one step (`run:12`), as the desktop's `stepKey`. */
fun MissionStep.key(): String = "$kind:${itemId ?: 0}"

/** A step as a short line, as the desktop's `stepLine`. */
fun MissionStep.line(): String {
    val verb = when (kind) {
        "run" -> "Run"
        "retry" -> "Retry"
        "review" -> "Review"
        "test" -> "Test"
        "integrate" -> "Integrate"
        "close" -> "Close"
        "complete" -> "Complete the mission"
        "ask" -> "Ask"
        else -> kind
    }
    return "$verb: $reason"
}

private fun JsonObject.text(key: String): String? = when (val v = this[key]) {
    null -> null
    is JsonPrimitive -> v.contentOrNull
    else -> v.toString()
}

/** What a card asks, in a sentence, as the desktop's `cardLine`. */
fun MissionCard.line(): String {
    val p = payload ?: JsonObject(emptyMap())
    val item = workItemId?.let { " task $it" } ?: ""
    return when (kind) {
        "create" -> {
            val tree = (p["tree"] as? JsonArray).orEmpty()
            val titles = tree.map { (it as? JsonObject)?.text("title") ?: "?" }
            "Create ${titles.size} task${if (titles.size == 1) "" else "s"}: ${titles.joinToString(", ")}"
        }
        "ask" -> p.text("question") ?: "A question"
        "add_dep" -> "Make$item wait for ${p.text("depends_on") ?: "?"}"
        "remove_dep" -> "Stop$item waiting for ${p.text("depends_on") ?: "?"}"
        "run" -> "Run$item" + (p.text("role")?.let { " ($it)" } ?: "")
        "retry" -> "Retry$item" + (p.text("note")?.let { ": $it" } ?: "")
        "complete" -> "Complete the mission"
        else -> kind.replace('_', ' ') + item
    }
}

/** A question card is answered in words; the rest are applied or dismissed. */
val MissionCard.isQuestion: Boolean get() = kind == "ask"

/**
 * The cards still waiting for a person. The hub's plan lists the latest
 * cards open first and then the decided ones; a decided card is history, and
 * pressing Answer on it only hears "card N is applied already".
 */
val MissionPlan.openCards: List<MissionCard> get() = cards.filter { it.state == "open" }

/** The options a question card offers, if it named any. */
val MissionCard.options: List<String>
    get() = (payload?.get("options") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

/** Dollars from micro-USD, two places, as the desktop's `dollars`. */
fun dollars(micros: Long): String {
    val cents = (micros + if (micros >= 0) 5_000 else -5_000) / 10_000
    val sign = if (cents < 0) "-" else ""
    val c = abs(cents)
    return "$sign\$${c / 100}.${(c % 100).toString().padStart(2, '0')}"
}

/**
 * The next run's likely cost (contract 14, redesign 14.16): "Next run about
 * $0.42 · the average of 5 runs of this mission", or "… across the fleet"
 * while the mission has no history of its own.
 */
fun runEstimateLine(e: RunEstimate): String {
    val runs = if (e.runs == 1) "1 run" else "${e.runs} runs"
    val where = if (e.basis == "mission") "of this mission" else "across the fleet"
    return "Next run about ${dollars(e.micros)} · the average of $runs $where"
}

/** What the autonomy level lets the loop do, in words. */
fun autonomyLabel(level: Int): String = when (level) {
    0 -> "keeps the cards only"
    1 -> "proposes; a person presses every step"
    2 -> "runs ready work under a grant"
    else -> "runs and closes work under a grant"
}

/** A mission's progress for a list line: "3/5 done · active". */
fun Mission.summary(): String = buildList {
    if (total > 0) add("$done/$total done")
    add(state)
    if (mode == "continuous") add("continuous")
}.joinToString(" · ")

/**
 * The single-mission move the phone offers inline (the desktop's
 * `MISSION_MOVES`, review w21-6): start a draft, pause a running one,
 * resume a paused one.
 */
fun Mission.pauseMove(): String? = when (state) {
    "draft" -> "active"
    "active" -> "paused"
    "paused" -> "active"
    else -> null
}

/** [pauseMove]'s button: "Start", "Pause" or "Resume". */
fun Mission.pauseMoveLabel(): String? = when (state) {
    "draft" -> "Start"
    "active" -> "Pause"
    "paused" -> "Resume"
    else -> null
}

/**
 * A mission's spend ask (redesign 14.16, board MobileMissions): the loop
 * spent its grant's budget and the brake paused it (`orchestrate::tick_mission`,
 * "the workers spent $X of the grant's $Y") with an ask card open. Approve
 * re-signs the same grant with [newLimitMicros] and resumes the mission; Deny
 * answers the card, so the mission finishes within its budget.
 */
data class SpendAsk(
    val missionId: Long,
    /** The brake's open ask card, answered either way. */
    val cardId: Long,
    val spentMicros: Long,
    val budgetMicros: Long,
    /** What Approve adds, in whole dollars. */
    val moreMicros: Long,
    val newLimitMicros: Long,
    /** The brake's own words, from the card. */
    val why: String,
    val askedAt: Long,
    val grant: MissionGrant,
)

/** The brake's card says why it paused: "paused: the workers spent …". */
private const val BUDGET_BRAKE = "paused: the workers spent"

/** A whole dollar, in micro-USD. */
private const val DOLLAR = 1_000_000L
private const val CENT = 10_000L

/**
 * The spend ask a mission waits on, or null. All of: a paused mission, a live
 * grant with a budget, spending at or over it, and the budget brake's ask card
 * still open. The amount asked for is what the plan's next runs will likely
 * cost — the run estimate times the runs it lists (at least one) — or a
 * quarter of the budget while there is no estimate, rounded up to a dollar.
 */
fun spendAsk(detail: MissionDetail): SpendAsk? {
    val m = detail.mission
    val plan = detail.plan ?: return null
    if (m.state != "paused") return null
    val grant = plan.autonomy.grant ?: return null
    val budget = grant.budgetMicros ?: return null
    val spent = maxOf(plan.costMicros, m.costMicros ?: 0)
    if (spent < budget) return null
    val card = plan.openCards.firstOrNull { c ->
        c.kind == "ask" && c.payload.question()?.startsWith(BUDGET_BRAKE) == true
    } ?: return null
    val runs = plan.steps.count { it.kind == "run" || it.kind == "retry" }.coerceAtLeast(1)
    val raw = plan.runEstimate?.micros?.takeIf { it > 0 }?.let { it * runs } ?: (budget / 4)
    val more = ((raw + DOLLAR - 1) / DOLLAR).coerceAtLeast(1) * DOLLAR
    // Up to a whole cent: the grant is signed in cents, and the limit the
    // sheet promises is the one it signs (review w47-5).
    val base = (maxOf(budget, spent) + CENT - 1) / CENT * CENT
    return SpendAsk(
        missionId = m.id,
        cardId = card.id,
        spentMicros = spent,
        budgetMicros = budget,
        moreMicros = more,
        newLimitMicros = base + more,
        why = card.payload.question()?.removePrefix("paused: ")?.replaceFirstChar { it.uppercase() } ?: "",
        askedAt = card.createdAt,
        grant = grant,
    )
}

private fun JsonObject?.question(): String? = (this?.get("question") as? JsonPrimitive)?.contentOrNull

/**
 * The hours a re-signed grant keeps: what is left of the old one, rounded up,
 * 1 to [maxHours]; null for a grant that lasts until the mission completes,
 * which is re-signed as such and not for hours.
 */
fun grantHoursLeft(grant: MissionGrant, nowSeconds: Long, maxHours: Int = 168): Int? {
    if (grant.lastsUntilDone) return null
    val left = grant.expiresAt - nowSeconds
    return ((left + 3_599) / 3_600).toInt().coerceIn(1, maxHours)
}
