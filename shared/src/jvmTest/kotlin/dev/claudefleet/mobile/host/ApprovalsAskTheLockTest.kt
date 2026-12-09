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
        // Approve plan starts the agent changing code; the session's form is its question (review w98-5).
        "planApprovedPrompt(",
        "onFormSubmit = {",
    )

    @Test
    fun every_approval_goes_through_the_gate() {
        val unguarded = calls.flatMap { call ->
            app.lines().filter { call in it && ".guard(" !in it }.map { "$call: ${it.trim()}" }
        }
        assertEquals(emptyList(), unguarded)
        for (call in calls) check(call in app) { "$call no longer in App.kt: update this list" }
    }

    /** The form card's submit buttons run through the gate the session screen is handed (review w98-5). */
    @Test
    fun the_form_cards_submit_through_their_gate() {
        val bare = listOf(
            "shared/src/commonMain/kotlin/dev/claudefleet/mobile/ui/ChatFormCard.kt",
            "shared/src/commonMain/kotlin/dev/claudefleet/mobile/ui/OrbitChatForm.kt",
        ).flatMap { path ->
            Repo.file(path).readText().lines().filter { "model.answer()" in it && "gate {" !in it }.map { "$path: ${it.trim()}" }
        }
        assertEquals(emptyList(), bare)
        val screen = Repo.file("shared/src/commonMain/kotlin/dev/claudefleet/mobile/ui/SessionScreen.kt").readText()
        check("gate = onFormSubmit" in screen) { "the session screen no longer hands its form card the gate" }
    }
}
