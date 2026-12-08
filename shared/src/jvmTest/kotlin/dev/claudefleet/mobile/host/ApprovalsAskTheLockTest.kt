package dev.claudefleet.mobile.host

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * With This phone's lock on, every approval made from the app waits for the
 * fingerprint, not only a session's dialog (review 12-08 w11-1). A source scan
 * of App.kt: each approve handler runs inside a `guard(`.
 */
class ApprovalsAskTheLockTest {
    private val app by lazy {
        Repo.file("shared/src/commonMain/kotlin/dev/claudefleet/mobile/App.kt").readText()
            .replace(Regex("""//[^\n]*"""), "")
    }

    private val calls = listOf(
        "control.answer(",
        "agentActionsVm.approve(",
        "agentActionsVm.approveAll(",
        "missions.decide(card, true",
        "missions.approveSpend(",
        "missions.signGrant(",
        "vm.answerInWords(",
        "vm.answer(",
    )

    @Test
    fun every_approval_goes_through_the_gate() {
        val unguarded = calls.flatMap { call ->
            app.lines().filter { call in it && ".guard(" !in it }.map { "$call: ${it.trim()}" }
        }
        assertEquals(emptyList(), unguarded)
        for (call in calls) check(call in app) { "$call no longer in App.kt: update this list" }
    }
}
