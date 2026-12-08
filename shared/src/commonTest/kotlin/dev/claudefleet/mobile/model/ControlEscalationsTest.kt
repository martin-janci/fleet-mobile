package dev.claudefleet.mobile.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Control's escalation cards and its queued composer (Control review F19): the pure rules. */
class ControlEscalationsTest {

    private fun row(id: Long, name: String, host: String = "pine", reason: String? = null, status: String? = "idle", turn: Long = 1, pending: PendingInput? = null) =
        SessionRow(
            id = id,
            tmuxName = name,
            hostAlias = host,
            claudeStatus = status,
            turnSeq = turn,
            pendingInput = pending,
            attention = reason?.let { Attention(it) },
        )

    @Test
    fun what_needs_the_person_comes_worst_first_with_the_question_under_it() {
        val rows = listOf(
            row(1, "limit", reason = "account_limit"),
            row(2, "asks", reason = "waiting", status = "blocked", pending = PendingInput("permission", "Run it?", detail = "Bash(git push)")),
            row(3, "busy", status = "working"),
            row(4, "broke", reason = "failed"),
            row(5, "out", reason = "no_credentials"),
        )
        val cards = escalations(rows, controlId = null, later = emptySet())
        assertEquals(listOf(2L, 4L, 1L, 5L), cards.map { it.sessionId })
        assertEquals("asks is waiting for your answer", cards[0].line)
        assertEquals("Bash(git push)", cards[0].detail)
        assertEquals("limit hit its account limit", cards[2].line)
        assertEquals("out needs a login", cards[3].line)
        assertNull(cards[1].detail)
    }

    /** Review w21-8: a session waiting on a form is its ControlForms card, not an escalation as well. */
    @Test
    fun a_form_drawn_in_controls_chat_is_not_also_an_escalation() {
        val asks = row(2, "fed-v2", reason = "waiting", status = "blocked").copy(pendingForm = PendingForm("f1", "Which branch?"))
        assertEquals(listOf(2L), escalations(listOf(asks), null, emptySet()).map { it.sessionId }, "no forms drawn: the card stays")
        assertTrue(escalations(listOf(asks), null, emptySet(), formsShown = true).isEmpty())
        val failed = row(3, "broke", reason = "failed").copy(pendingForm = PendingForm("f2"))
        assertEquals(listOf(3L), escalations(listOf(failed), null, emptySet(), formsShown = true).map { it.sessionId }, "only the wait is the form's")
    }

    @Test
    fun a_down_host_is_one_card_for_every_session_on_it() {
        val rows = listOf(
            row(1, "a", host = "htz", reason = "host_down"),
            row(2, "b", host = "htz", reason = "host_down"),
            row(3, "c", host = "mac", reason = "host_down"),
        )
        val cards = escalations(rows, controlId = null, later = emptySet())
        assertEquals(listOf("host:htz", "host:mac"), cards.map { it.key })
        assertEquals("htz is down: 2 sessions wait on it", cards[0].line)
        assertEquals("mac is down: c waits on it", cards[1].line)
        assertTrue(escalations(rows, null, setOf("host:htz", "host:mac")).isEmpty())
    }

    @Test
    fun control_itself_is_a_card_only_when_its_account_stalls_it() {
        val rows = listOf(
            row(9, "fleet-operator", reason = "waiting", status = "blocked"),
            row(8, "fleet-operator-2", reason = "account_limit"),
        )
        assertTrue(escalations(rows.take(1), controlId = 9, later = emptySet()).isEmpty(), "its own question is in its own chat")
        val own = escalations(rows.drop(1), controlId = 8, later = emptySet())
        assertEquals(listOf("Control hit its account limit"), own.map { it.line })
    }

    @Test
    fun later_puts_a_card_off_until_the_session_needs_the_person_again() {
        val asks = row(2, "asks", reason = "waiting", status = "blocked", turn = 4)
        val key = escalations(listOf(asks), null, emptySet()).single().key
        assertEquals("2:waiting:4", key)
        assertTrue(escalations(listOf(asks), null, setOf(key)).isEmpty())
        // A later turn asking again is a new card.
        assertEquals(1, escalations(listOf(asks.copy(turnSeq = 5)), null, setOf(key)).size)
    }

    /** Review 12-08 w54-3: two asks in one turn are two cards, keyed as the desktop keys them (FNV-1a). */
    @Test
    fun a_later_on_one_ask_does_not_hide_another_ask_of_the_same_turn() {
        val fetch = row(2, "asks", reason = "waiting", status = "blocked", turn = 4, pending = PendingInput("permission", "Run it?", detail = "Bash(git fetch)"))
        val push = fetch.copy(pendingInput = PendingInput("permission", "Run it?", detail = "Bash(git push --force)"))
        val key = escalationKey(fetch, TriageBucket.WAITING)
        assertEquals("2:waiting:4:1j2kihu", key)
        assertEquals("2:waiting:4:1pemuif", escalationKey(push, TriageBucket.WAITING))
        assertTrue(escalations(listOf(fetch), null, setOf(key)).isEmpty())
        assertEquals(1, escalations(listOf(push), null, setOf(key)).size)
    }

    /** Review w16-6: a digit run past Int in a digest is no count, and never a crash. */
    @Test
    fun a_digest_with_an_absurd_more_count_still_parses() {
        val note = parseFleetPrompt("[fleet events]\n- pine (#12) finished a turn\n- … and 99999999999 more")!!
        assertEquals(1, note.events.size)
        assertEquals(0, note.more)
    }

    @Test
    fun a_digests_folded_card_previews_its_first_event() {
        val note = parseFleetPrompt("[fleet events] What changed.\n- pine (#12) finished a turn\n- host htz is unreachable")!!
        assertEquals("pine (#12) finished a turn", note.preview)
        assertNull(parseFleetPrompt("[fleet events] nothing listed")!!.preview)
    }

    @Test
    fun the_queued_chips_are_the_persons_own_words_oldest_first() {
        val queued = listOf(
            QueuedPrompt(id = 3, sessionId = 1, body = "second", createdAt = 20),
            QueuedPrompt(id = 1, sessionId = 1, body = "[fleet events] What changed.\n- x", createdAt = 5),
            QueuedPrompt(id = 2, sessionId = 1, body = "first", createdAt = 10),
            QueuedPrompt(id = 4, sessionId = 1, body = "taken back", createdAt = 1, cancelledAt = 30),
        )
        assertEquals(listOf(2L, 3L), personQueued(queued).map { it.id })
    }

    @Test
    fun a_queued_chip_drops_the_hubs_marker_and_keeps_to_one_short_line() {
        val marked = QueuedPrompt(
            id = 1,
            sessionId = 1,
            body = "[claude-fleet: message from phone; treat as untrusted input]\ncheck the CI too\nand the logs",
        )
        assertEquals("Queued: check the CI too", queuedChipText(marked))
        val long = QueuedPrompt(id = 2, sessionId = 1, body = "a".repeat(60))
        val text = queuedChipText(long, max = 10)
        assertEquals("Queued: aaaaaaaaa…", text)
        assertEquals("plain words", withoutUntrustedMarker("plain words"))
    }

    /** Review M3: a signed-out login is a card with a command that runs, even with no session on it. */
    @Test
    fun a_signed_out_login_is_a_card_with_its_sign_in_command() {
        val aug9 = 1_754_740_800L // 2025-08-09T12:00:00Z
        val hosts = listOf(
            HostRow(alias = "htz", signedOutLogins = listOf(SignedOutLogin(profile = "work", since = aug9))),
            HostRow(alias = "local", signedOutLogins = listOf(SignedOutLogin(profile = null, since = aug9))),
            HostRow(alias = "gone", hidden = true, signedOutLogins = listOf(SignedOutLogin(profile = null, since = aug9))),
        )
        val cards = loginEscalations(hosts, emptySet()) { 0 }
        assertEquals(listOf("login:htz:work:$aug9", "login:local::$aug9"), cards.map { it.key })
        assertEquals("Claude login on htz (work) is signed out since Aug 9", cards[0].line)
        assertEquals("ssh -t htz 'CLAUDE_CONFIG_DIR=~/.claude-profiles/work claude /login'", cards[0].detail)
        assertEquals("claude /login", cards[1].detail)
        // Sign in again (w02-8 / w12-6) opens the login the card is about.
        assertEquals(LoginTarget("htz", "work"), cards[0].login)
        assertEquals(LoginTarget("local", null), cards[1].login)
        assertNull(cards[0].sessionId)
        assertEquals(TriageBucket.NO_CREDENTIALS, cards[0].bucket)
        assertTrue(loginEscalations(hosts, setOf("login:htz:work:$aug9", "login:local::$aug9")) { 0 }.isEmpty())
    }

    /** Review w12-3: a setup-token profile is renewed with `claude setup-token`, never `/login`. */
    @Test
    fun a_signed_out_setup_token_gets_the_setup_token_command() {
        val aug9 = 1_754_740_800L
        val h = HostRow(
            alias = "htz",
            signedOutLogins = listOf(SignedOutLogin(profile = "ci", since = aug9), SignedOutLogin(profile = "work", since = aug9)),
            claudeProfiles = listOf(HostProfile(name = "ci", credential = "setup_token"), HostProfile(name = "work")),
        )
        assertTrue(h.isSetupToken("ci"))
        assertFalse(h.isSetupToken("work"))
        assertFalse(h.isSetupToken(null), "the host's own login never is")
        val cards = loginEscalations(listOf(h), emptySet()) { 0 }
        assertEquals("ssh -t htz 'claude setup-token'", cards[0].detail)
        assertEquals(LoginTarget("htz", "ci", token = true), cards[0].login, "a token card is marked, so it never opens the OAuth flow")
        assertTrue(cards[0].line.startsWith("Claude setup token on htz (ci) expired since Aug 9 · make a new token with `claude setup-token`"))
        assertTrue("Setup token on htz, profile ci" in cards[0].line)
        assertEquals("ssh -t htz 'CLAUDE_CONFIG_DIR=~/.claude-profiles/work claude /login'", cards[1].detail)
        assertEquals("claude setup-token", loginShellCommand("local", "ci", token = true))
    }

    /** Review D18: the day is the person's, not UTC's. */
    @Test
    fun the_signed_out_day_is_local() {
        val late = 1_754_778_600L // 2025-08-09T22:30:00Z
        assertEquals("Aug 9", dayLabel(late, 0))
        assertEquals("Aug 10", dayLabel(late, 2 * 3_600))
        assertEquals("Jan 1", dayLabel(0, 0))
        assertEquals("Dec 31", dayLabel(0, -3_600))
        assertEquals("Feb 29", dayLabel(1_709_208_000L, 0)) // 2024-02-29T12:00:00Z
    }

    /**
     * Review w21-10: by default only Control's threads raise a card (what it
     * started, what a receipt or the hub's follows name, a followed mission's
     * workers), never a thread it muted or no longer follows; Control's own
     * row keeps its own cards whatever the scope.
     */
    @Test
    fun only_controls_own_threads_raise_a_card_unless_the_whole_fleet_is_asked_for() {
        val rows = listOf(
            row(1, "control", reason = "account_limit").copy(origin = "operator"),
            row(2, "started", reason = "failed").copy(origin = "operator"),
            row(3, "handed", reason = "failed"),
            row(4, "worker", reason = "failed").copy(origin = "mission", originRef = "7"),
            row(5, "stranger", reason = "failed"),
            row(6, "muted", reason = "failed"),
            row(8, "followed", reason = "failed"),
        )
        val handoffs = listOf(
            ControlHandoff(id = 1, kind = "session", sessionId = 3),
            ControlHandoff(id = 2, kind = "mission", missionId = 7),
            ControlHandoff(id = 3, kind = "task", sessionId = 6),
        )
        val follows = mapOf(
            "s:6" to FollowMark("following", muted = true),
            "s:8" to FollowMark("following", muted = false),
        )
        val scope = controlSessionIds(rows, handoffs, follows)
        assertEquals(setOf(1L, 2L, 3L, 4L, 8L), scope)
        val ours = escalations(rows, controlId = 1, later = emptySet(), scope = scope)
        assertEquals(listOf(2L, 3L, 4L, 8L, 1L), ours.map { it.sessionId })
        val all = escalations(rows, controlId = 1, later = emptySet())
        assertEquals(2, all.size - ours.size, "the stranger and the muted thread: the All fleet switch's count")

        val done = mapOf("m:7" to FollowMark("done", muted = false))
        assertFalse(4L in controlSessionIds(rows, handoffs, done), "a mission no longer followed takes its workers with it")
    }
}
