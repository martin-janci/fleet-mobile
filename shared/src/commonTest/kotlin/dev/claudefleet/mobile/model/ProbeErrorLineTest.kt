package dev.claudefleet.mobile.model

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Review 12-08 w33-3: Host detail says why a host is unreachable. */
class ProbeErrorLineTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun the_hosts_row_carries_the_probe_error() {
        val row = json.decodeFromString(
            HostRow.serializer(),
            """{"alias":"mercury","reachable":false,"last_probe_error":"Permission denied (publickey).","last_probe_error_code":"E_SSH"}""",
        )
        assertEquals("E_SSH", row.lastProbeErrorCode)
        assertEquals("Permission denied (publickey).", probeErrorLine(row))
    }

    @Test
    fun the_line_is_sshs_last_not_the_banner() {
        val banner = "@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@\n" +
            "@    WARNING: REMOTE HOST IDENTIFICATION HAS CHANGED!     @\n" +
            "@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@\n" +
            "Host key verification failed.\n"
        assertEquals("Host key verification failed.", probeErrorLine(HostRow("mercury", lastProbeError = banner)))
    }

    @Test
    fun a_reachable_host_or_no_error_says_nothing() {
        assertNull(probeErrorLine(HostRow("mercury", reachable = true, lastProbeError = "old")))
        assertNull(probeErrorLine(HostRow("mercury")))
    }
}
