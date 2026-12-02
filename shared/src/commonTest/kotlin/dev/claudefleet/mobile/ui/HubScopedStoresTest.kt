package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.FakeQuickReplyActions
import dev.claudefleet.mobile.store.FakePrefs
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Review w41-4: the chip cache, the composer history and the escalation
 * cards' Later list are one hub's. After a re-pair to another hub they are
 * dropped, as `DraftMemory.forHub` drops its drafts: the cached chips are
 * what an edit is saved from, and a Later key (`host:local`, a session id and
 * turn) names something else on the next hub.
 */
class HubScopedStoresTest {

    @Test
    fun another_hub_drops_the_chip_cache_and_the_history() {
        val prefs = FakePrefs()
        prefs.putStringList("quick_reply_chips", listOf("""{"label":"go","text":"continue"}"""))
        val replies = QuickReplies(prefs, FakeQuickReplyActions())
        replies.remember("typed for hub A")

        replies.forHub("https://a.example")
        assertEquals(listOf("continue"), replies.chips.value.map { it.text }, "kept from before a hub was recorded: this hub's")
        assertEquals(listOf("typed for hub A"), replies.history())
        replies.forHub("https://a.example")
        assertEquals(1, replies.chips.value.size, "the same hub keeps them")

        replies.forHub("https://b.example")
        assertEquals(emptyList(), replies.chips.value)
        assertEquals(emptyList(), replies.history())
        assertEquals(emptyList(), QuickReplies(prefs, FakeQuickReplyActions()).chips.value, "and the next launch reads none")
    }

    @Test
    fun another_hub_drops_the_later_list() {
        val prefs = FakePrefs()
        val later = EscalationLater(prefs, now = { 1_000L })
        later.forHub("https://a.example")
        later.putOff("host:local")
        later.forHub("https://a.example")
        assertEquals(listOf("host:local"), later.later.value)

        later.forHub("https://b.example")
        assertEquals(emptyList(), later.later.value)
        assertEquals(emptyList(), EscalationLater(prefs, now = { 1_000L }).later.value)
    }
}
