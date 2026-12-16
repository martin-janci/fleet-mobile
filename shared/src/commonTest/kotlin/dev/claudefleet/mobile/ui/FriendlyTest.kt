package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.net.HubError
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FriendlyTest {
    @Test
    fun a_tool_refusal_hides_the_code_in_details() {
        val f = friendly(HubError.Tool("E_FORBIDDEN", "kill_session is fleet-wide session control"))
        assertEquals("The hub refused that", f.title)
        assertEquals("kill_session is fleet-wide session control", f.body)
        assertTrue(f.isError)
        assertEquals("E_FORBIDDEN: kill_session is fleet-wide session control", f.details)
    }

    @Test
    fun no_transcript_is_not_an_error_to_a_conversation_read() {
        val f = friendlySession(HubError.Tool("E_NO_TRANSCRIPT", "no transcript for claude session 0b63c561-66fd on htz"))
        assertFalse(f.isError)
        assertEquals("Nothing has been said yet", f.title)
        assertFalse("0b63c561" in f.body, "the UUID never reaches the summary line")
    }

    /** Review w18-6: a Move whose source transcript is missing failed, and says so in the hub's words. */
    @Test
    fun no_transcript_is_an_error_everywhere_else() {
        val f = friendly(HubError.Tool("E_NO_TRANSCRIPT", "no transcript to move for claude session 0b63 on htz"))
        assertTrue(f.isError)
        assertEquals("That didn't work", f.title)
        assertEquals("no transcript to move for claude session 0b63 on htz", f.body)
    }

    /** Review w18-5: a failure the phone has no row for is not "refused"; a refusal still is. */
    @Test
    fun only_a_refusal_is_titled_refused() {
        for (code in listOf("E_SHELL", "E_REPO", "E_GIT", "E_GIT_SETUP", "E_UPLOAD", "E_IO", "E_HOST_WRITE", "E_WORKTREE_REMOVE", "E_NO_WORKTREE")) {
            val f = friendly(HubError.Tool(code, "worktree remove failed: busy"))
            assertEquals("That didn't work", f.title, code)
            assertEquals("worktree remove failed: busy", f.body, code)
            assertTrue(f.isError, code)
        }
        for (code in listOf("E_INVALID", "E_VALIDATE", "E_INVALID_STATE", "E_CONFLICT", "E_EXISTS", "E_LOCAL_ONLY", "E_SELF_TARGET", "E_ACCOUNT_FORBIDDEN")) {
            assertEquals("The hub refused that", friendly(HubError.Tool(code, "no")).title, code)
        }
    }

    @Test
    fun a_pinned_refusal_says_to_unpin_on_the_desktop() {
        val f = friendly(HubError.Tool("E_PINNED", "safe_kill_session refused: s on h is pinned. Unpin it first."))
        assertEquals("This session is pinned", f.title)
        assertTrue(f.body.contains("⋮ › Unpin"), "the phone unpins too")
        assertTrue(f.isError)
    }

    /** Review w15-2: only the session screen says a missing thing is the session. */
    @Test
    fun a_missing_thing_reads_as_not_found_and_a_missing_session_as_gone() {
        val f = friendly(HubError.Tool("E_NOTFOUND", "routine 4 not found"))
        assertEquals("Not found", f.title)
        assertFalse("session" in f.body)
        assertEquals("E_NOTFOUND: routine 4 not found", f.details)
        assertEquals("This session is gone", friendlySession(HubError.Tool("E_NOTFOUND", "no session 21520")).title)
    }

    /** Review w15-3: transport and internal failures in words, not "refused" over log text. */
    @Test
    fun transport_and_internal_codes_read_plainly_with_the_log_under_details() {
        val ssh = friendly(HubError.Tool("E_SSH", "ssh mercury: no free connection within 20s"))
        assertEquals("Couldn't reach the host over SSH", ssh.title)
        assertFalse("mercury" in ssh.body)
        assertEquals("E_SSH: ssh mercury: no free connection within 20s", ssh.details)
        for (code in listOf("E_HOST_OFFLINE", "E_AGENT_OFFLINE", "E_TMUX", "E_SQLITE", "E_LOCK", "E_INTERNAL")) {
            assertTrue(friendly(HubError.Tool(code, "log text")).title != "The hub refused that", code)
        }
        // A write that may have run still says so.
        assertEquals("May have gone through", friendlyWrite(HubError.Tool("E_SSH_TIMEOUT", "x")).title)
    }

    /** Review 12-08 w34-6: an answer this build cannot decode is not "Cannot reach the hub". */
    @Test
    fun an_unreadable_answer_is_not_a_network_failure() {
        val f = friendly(HubError.Transport(kotlinx.serialization.SerializationException("null for a non-null field")))
        assertEquals("The hub's answer couldn't be read", f.title)
        assertEquals("Cannot reach the hub", friendly(HubError.Transport(IllegalStateException("x"))).title)
    }

    /** Review 12-08 w33-4: a failed Add host over SSH is not "refused", and ssh's reason picks the step. */
    @Test
    fun a_failed_probe_says_the_host_could_not_be_reached_and_what_to_do() {
        val details = buildJsonObject { put("ssh_failure", buildJsonObject { put("kind", "host_key_unknown") }) }
        val f = friendly(HubError.Tool("E_PROBE", "ssh mercury: host key not in known_hosts; exited Some(255): …", details))
        assertEquals("Couldn't reach the host over SSH", f.title)
        assertTrue("known_hosts" in f.body)
        assertEquals("Couldn't reach the host over SSH", friendly(HubError.Tool("E_PROBE", "log text")).title)
    }

    @Test
    fun transport_and_unknown_throwables_keep_the_token_rule() {
        val f = friendly(RuntimeException("Bearer abc123"))
        assertFalse("abc123" in f.body)
        assertEquals("Something went wrong", f.title)
        // Details exists now, and the token rule holds there too: it is
        // `explain`'s output, which never repeats an unexpected throwable's
        // own message.
        assertFalse("abc123" in f.details.orEmpty())
    }

    /**
     * Every branch offers Details.
     *
     * The four branches below had none, which inverted the design: a tool
     * refusal — the one failure that explains itself in its own message — had
     * the evidence behind a button, while the four a person can do least about
     * (signed out, cannot reach, an odd reply, an unexpected throwable) had
     * nothing to show an operator at all. The body is now the short thing to
     * do; the raw text is what Details holds.
     */
    @Test
    fun every_failure_has_a_body_to_read_and_details_to_open() {
        val cases = listOf(
            friendly(HubError.Unauthorized("the hub refused the credential")),
            friendly(HubError.Transport(RuntimeException("reset by peer"))),
            friendly(HubError.Http(502, "<html>bad gateway</html>")),
            friendly(RuntimeException("boom")),
        )

        for (f in cases) {
            assertTrue(f.title.isNotBlank(), "no title: $f")
            assertTrue(f.body.isNotBlank(), "no body: $f")
            assertTrue(f.isError, "these are all errors: $f")
            assertTrue(!f.details.isNullOrBlank(), "nothing behind Details: $f")
        }
    }

    @Test
    fun an_unreachable_hub_says_what_to_check_and_keeps_the_reason_behind_details() {
        val f = friendly(HubError.Transport(RuntimeException("Bearer abc123 was rejected")))

        assertEquals("Cannot reach the hub", f.title)
        assertEquals("Check the network and the hub address.", f.body)
        // `Transport` names the failure's TYPE and never its text, so this is
        // what Details can honestly hold — and the token rule survives it.
        assertEquals("could not reach the hub (RuntimeException)", f.details)
        assertFalse("abc123" in f.details.orEmpty())
    }

    /**
     * `explain(HubError.Http)` is a proxy's error page, up to a thousand
     * characters of it. That is evidence, not a summary line, so it belongs
     * behind Details and the banner says so in one sentence.
     */
    @Test
    fun an_odd_reply_keeps_the_hubs_own_words_out_of_the_summary_line() {
        val f = friendly(HubError.Http(502, "<html><body>bad gateway</body></html>"))

        assertEquals("The hub answered oddly", f.title)
        assertEquals("The hub's reply is under Details.", f.body)
        assertTrue("bad gateway" in f.details.orEmpty(), "the reply itself has to survive somewhere")
    }

    /** Review w12-1: an account limit says which limit, and only a usage-window one may be started anyway. */
    @Test
    fun an_account_limit_reads_by_its_details() {
        val daily = HubError.Tool(
            "E_ACCOUNT_LIMIT",
            "daily limit reached",
            buildJsonObject { put("daily_limit_usd", 20.0); put("spent_usd", 21.5) },
        )
        val d = friendly(daily)
        assertEquals("That account spent its daily limit", d.title)
        assertTrue("Accounts page" in d.body)
        assertFalse("start anyway" in d.body)
        assertFalse(canStartAnyway(daily))

        val window = HubError.Tool(
            "E_ACCOUNT_LIMIT",
            "pass over_limit_ok",
            buildJsonObject {
                put("used_pct", 97.0)
                put("pause_at_pct", 95.0)
                put("suggested_email", "me@example.com")
                put("suggested_host", "htz")
            },
        )
        val w = friendly(window)
        assertEquals("That login is at its limit", w.title)
        assertEquals(
            "This login has 3% left (fleet pauses a login at 5% left). me@example.com on htz has room; start it from New session to choose that login.",
            w.body,
        )
        assertTrue(canStartAnyway(window))

        val alone = friendly(HubError.Tool("E_ACCOUNT_LIMIT", "x", buildJsonObject { put("used_pct", 99.6) }))
        assertEquals("This login has 0% left. No other login has room right now.", alone.body)

        val bare = friendly(HubError.Tool("E_ACCOUNT_LIMIT", "x"))
        assertEquals("That account is at its limit", bare.title)
        assertFalse("Account," in bare.body, "no field named that this screen may not have")
        assertFalse(canStartAnyway(HubError.Tool("E_ACCOUNT_LIMIT", "x")))
    }

    /** Review w34-5: a one-line notice keeps both halves, and never points at a Details it lacks. */
    @Test
    fun a_one_line_notice_keeps_the_subject_and_the_hubs_words() {
        assertEquals(
            "This host is offline. It answers again once it is back.",
            Friendly("This host is offline", "It answers again once it is back.", isError = true).line(),
        )
        assertEquals(
            "The hub answered oddly: HTTP 502",
            Friendly("The hub answered oddly", "The hub's reply is under Details.", isError = true, details = "HTTP 502").line(),
        )
    }

    /** Review w48-6: an agent connection lost mid-request is not a version skew. */
    @Test
    fun an_agent_connection_lost_mid_request_is_not_called_a_version_skew() {
        val lost = friendly(HubError.Tool("E_AGENT_PROTOCOL", "agent on htz disconnected mid-request", buildJsonObject { put("connection_lost", true) }))
        assertEquals("The connection to the host's agent dropped", lost.title)
        assertFalse("Update" in lost.body)
        assertTrue(lost.details!!.contains("disconnected mid-request"))
        assertTrue(mayHaveRun(HubError.Tool("E_AGENT_PROTOCOL", "x", buildJsonObject { put("connection_lost", true) })))
        val skew = friendly(HubError.Tool("E_AGENT_PROTOCOL", "unknown frame"))
        assertTrue("Update" in skew.body, "a real protocol mismatch keeps its advice")
    }

    /** Review w46-5: a restart or an approval whose answer was lost says its own next step, not a prompt's. */
    @Test
    fun a_write_names_its_own_next_step_when_it_may_have_run() {
        val lost = HubError.Tool("E_TIMEOUT", "x")
        assertEquals(MAY_HAVE_RUN_PROMPT, friendlyWrite(lost).body)
        assertEquals("Wait.", friendlyWrite(lost, body = "Wait.").body)
        assertEquals("no", friendlyWrite(HubError.Tool("E_INVALID", "no"), body = "Wait.").body, "a refusal keeps the hub's words")
    }
}
