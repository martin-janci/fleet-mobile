package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.QuickReplyActions
import dev.claudefleet.mobile.net.HubError
import dev.claudefleet.mobile.model.QuickReply
import dev.claudefleet.mobile.store.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/**
 * The chip row above the composer, and the draft history behind the composer
 * field's leading icon. Two lists that look alike and belong in different
 * places, which is the whole point of this class doc.
 *
 * # The chips belong to the fleet
 *
 * They used to be a device preference — a list of bare strings in [Prefs],
 * "never sent to the hub", as this file said. So the same person editing the
 * same row of buttons kept two unrelated lists (this one and the desktop's
 * `localStorage` presets), a phone reinstall lost its own silently, and a chip
 * written on the laptop was not there on the phone that needed it.
 *
 * Now the hub stores one list (`quick_replies`, `service::quick_replies`) and
 * every client reads and writes it. [refresh] pulls, every edit pushes the
 * whole list, and the hub's answer — not the list that was sent — becomes
 * [chips], because the hub normalises (trim, drop a duplicate prompt, restore
 * the built-in defaults for an empty list).
 *
 * [Prefs] keeps its role, demoted to one job: a cache of the last list the hub
 * served, so the row draws the buttons you know on launch and while a read is
 * in flight rather than appearing empty and filling in. An edit is never
 * "saved" by writing it there.
 *
 * A first launch that cannot reach the hub therefore has no chips, and that is
 * deliberate: the defaults live on the hub so a later release can improve one
 * without every installed app pinning a copy of the old set. Nothing is lost
 * by it — a phone that cannot reach the hub cannot send a prompt either.
 *
 * # The history stays on the device
 *
 * [history] is what was typed *here*, and [remember] is called from exactly
 * one place: `SessionViewModel.deliver`, the single path `send()`,
 * `sendCommand()` and `sendQuick()` all go through once a prompt has been
 * accepted by the hub. A key press (`answer(Answer.Enter)`, …) or an answer
 * typed from the blocked card never goes through `deliver`, so neither lands
 * here — this is a history of what this phone *composed*, not of everything
 * this screen ever sent, and it is nobody else's business.
 */
/** Whether the chip row offers "+" and Edit chips: a device that may write, on a hub that lets it replace the list. */
fun quickRepliesEditable(caps: dev.claudefleet.mobile.net.HubCapabilities, canWrite: Boolean): Boolean =
    canWrite && caps.quickRepliesWrite

class QuickReplies(
    private val prefs: Prefs,
    private val actions: QuickReplyActions,
) {
    private val _chips = MutableStateFlow(readCache())

    /** The chip row, in the order the hub stores it. */
    val chips: StateFlow<List<QuickReply>> = _chips.asStateFlow()

    /**
     * Read the fleet's list and adopt it.
     *
     * Throws whatever the transport threw — the caller decides whether a
     * failure is worth saying anything about (opening a session screen: no;
     * the edit sheet: yes) — and leaves [chips] on the cached list either way,
     * so a failed read never empties a row that was drawing fine.
     */
    suspend fun refresh() {
        adopt(actions.quickReplies())
    }

    /** Add a chip, ignoring a blank one or a prompt already on the list. */
    suspend fun add(chip: QuickReply) {
        val trimmed = chip.copy(label = chip.label.trim(), text = chip.text.trim())
        push { list -> if (trimmed.text.isEmpty() || list.any { it.text == trimmed.text }) null else list + trimmed }
    }

    /** Remove a chip. A no-op if it is not there. */
    suspend fun remove(chip: QuickReply) {
        push { list -> list.filterNot { it.text == chip.text }.takeIf { it.size != list.size } }
    }

    /**
     * Replace [original] with [edited], in place rather than at the end: an
     * edited chip that jumped to the end of the row would be a different
     * button as far as muscle memory is concerned.
     */
    suspend fun replace(original: QuickReply, edited: QuickReply) {
        val chip = edited.copy(label = edited.label.trim(), text = edited.text.trim())
        if (chip.text.isEmpty() || chip == original) return
        push { list ->
            val at = list.indexOfFirst { it.text == original.text }
            if (at < 0) null else list.toMutableList().also { it[at] = chip }
        }
    }

    /**
     * Move [chip] one place towards the start ([by] = -1) or the end (1).
     * The row draws the list in the hub's order on every device, so the
     * order is part of the list and saved like any other edit. A no-op at
     * either end, or for a chip that is not there.
     */
    suspend fun move(chip: QuickReply, by: Int) {
        push { list ->
            val at = list.indexOfFirst { it.text == chip.text }
            val to = at + by
            if (at < 0 || to !in list.indices || to == at) null
            else list.toMutableList().also { it.add(to, it.removeAt(at)) }
        }
    }

    /**
     * Apply one [edit] to the list and send it, showing it immediately and
     * putting it back on failure. [edit] answers null when there is nothing
     * to change.
     *
     * Optimistic, because a chip tap-to-edit that waited on a round trip
     * before redrawing would feel broken on a phone; reverted on failure,
     * because the alternative is a row showing a chip the fleet does not have
     * — which the next [refresh] would silently take away again.
     *
     * The list is the fleet's, and this phone's copy is only the last read:
     * the write names that copy (`expected`), and when another device saved
     * in between (`E_CONFLICT`) the list is read again and the one edit is
     * applied to it, once — never the stale list over the other device's
     * chips (review w14-9).
     */
    private suspend fun push(edit: (List<QuickReply>) -> List<QuickReply>?) {
        val before = _chips.value
        val list = edit(before) ?: return
        _chips.value = list
        try {
            adopt(actions.replaceQuickReplies(list.map { it.fitted() }, expected = before))
        } catch (t: Throwable) {
            _chips.value = before
            if ((t as? HubError.Tool)?.code != "E_CONFLICT") throw t
            val fresh = actions.quickReplies()
            adopt(fresh)
            val again = edit(fresh) ?: return
            _chips.value = again
            try {
                adopt(actions.replaceQuickReplies(again.map { it.fitted() }, expected = fresh))
            } catch (t2: Throwable) {
                _chips.value = fresh
                throw t2
            }
        }
    }

    private fun adopt(list: List<QuickReply>) {
        _chips.value = list
        prefs.putStringList(CHIPS_KEY, list.map { Json.encodeToString(QuickReply.serializer(), it) })
    }

    /**
     * The cached list.
     *
     * Lenient by necessity: a device that ran a build older than the hub-backed
     * list has bare prompt strings under this key, not JSON. They are read as
     * label-less chips rather than discarded, so an upgrade keeps drawing the
     * chips that were there until the first [refresh] replaces them with the
     * fleet's.
     */
    private fun readCache(): List<QuickReply> =
        prefs.getStringList(CHIPS_KEY).mapNotNull { raw ->
            val trimmed = raw.trim()
            if (trimmed.startsWith("{")) {
                try {
                    Json.decodeFromString(QuickReply.serializer(), trimmed)
                } catch (_: Throwable) {
                    null
                }
            } else {
                QuickReply.of(trimmed).takeIf { it.text.isNotEmpty() }
            }
        }

    /** The draft history, most recent first — read fresh from [Prefs] every call. */
    fun history(): List<String> = prefs.getStringList(HISTORY_KEY)

    /**
     * Record a delivered prompt: moved to the front if it repeats rather than
     * duplicated, and the list capped at [HISTORY_CAP] — see the class doc for
     * the one call site this is meant to have.
     */
    fun remember(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        val updated = (listOf(t) + history().filter { it != t }).take(HISTORY_CAP)
        prefs.putStringList(HISTORY_KEY, updated)
    }

    /**
     * The chip cache and the history belong to the hub at [hubUrl]; another
     * hub drops the last one's (review w41-4). The cached row is what an edit
     * is made on, so hub A's chips shown under hub B could be saved over hub
     * B's list, and what was typed to one fleet's sessions is not offered in
     * another's composer. What was kept before a hub was recorded is taken to
     * be the current hub's, as `DraftMemory.forHub` takes its drafts.
     */
    fun forHub(hubUrl: String) {
        val was = prefs.getStringList(HUB_KEY).firstOrNull()
        if (was == hubUrl) return
        prefs.putStringList(HUB_KEY, listOf(hubUrl))
        if (was == null) return
        _chips.value = emptyList()
        prefs.putStringList(CHIPS_KEY, emptyList())
        prefs.putStringList(HISTORY_KEY, emptyList())
    }

    companion object {
        const val HISTORY_CAP = 20

        /**
         * The cache key, unchanged from when it held bare strings so that an
         * upgrade inherits that device's chips — see [readCache].
         */
        private const val CHIPS_KEY = "quick_reply_chips"
        private const val HISTORY_KEY = "draft_history"
        private const val HUB_KEY = "quick_reply_hub"
    }
}
