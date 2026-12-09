package dev.claudefleet.mobile.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One machine in the fleet, as `list_hosts` reports it. */
@Serializable
data class HostRow(
    val alias: String,
    @SerialName("ssh_alias") val sshAlias: String? = null,
    val reachable: Boolean = false,
    @SerialName("claude_version") val claudeVersion: String? = null,
    @SerialName("tmux_version") val tmuxVersion: String? = null,
    val hidden: Boolean = false,
    @SerialName("last_pinged_at") val lastPingedAt: Long? = null,
    @SerialName("account_uuid") val accountUuid: String? = null,
    /**
     * The health probe's Keychain-and-file check, which it reports (true or
     * false) only for a Mac the hub reaches over SSH: there a `/login` of the
     * host's own login writes `~/.claude/.credentials.json` beside the
     * Keychain copy (the desktop's `ownLoginSplitRisk`, review w03-6). Null
     * elsewhere and from an older hub.
     */
    @SerialName("login_split") val loginSplit: Boolean? = null,
    val provisioned: Boolean = false,
    /** `ssh` | `agent` — how the hub reaches this host. */
    val transport: String = "ssh",
    /**
     * Probe facts (claude-fleet Orbit Fleet 4.6, migration 123): the round
     * trip of an empty command in ms (null for `local`, which is not timed),
     * free space under the host's `$HOME` in kB, online CPUs and physical
     * memory in kB. Null when never sampled or from an older hub.
     */
    @SerialName("latency_ms") val latencyMs: Long? = null,
    @SerialName("disk_home_free_kb") val diskHomeFreeKb: Long? = null,
    @SerialName("cpu_count") val cpuCount: Int? = null,
    @SerialName("mem_total_kb") val memTotalKb: Long? = null,
    /**
     * The rest of the hub's health sample (`list_hosts`, and every
     * `host:pinged` frame's `health`): `$HOME`'s size and available memory
     * in kB, and when it was sampled. Null when never sampled.
     */
    @SerialName("disk_home_total_kb") val diskHomeTotalKb: Long? = null,
    @SerialName("mem_avail_kb") val memAvailKb: Long? = null,
    @SerialName("health_at") val healthAt: Long? = null,
    /**
     * Host load (claude-fleet migration 193): CPU busy percent over the last
     * interval and memory pressure 0–100, null when the host cannot tell;
     * and the hub's two judgments, made when the sample was written. An
     * older hub omits all four, which reads as unknown and not loaded. See
     * [hostLoad].
     */
    @SerialName("cpu_pct") val cpuPct: Double? = null,
    @SerialName("mem_pressure") val memPressure: Double? = null,
    @SerialName("mem_low") val memLow: Boolean = false,
    @SerialName("cpu_saturated") val cpuSaturated: Boolean = false,
    /**
     * Why the last probe failed, as the hub stored it (`list_hosts` and the
     * `host:*` rows), and its error code. Null when the probe answered or
     * from an older hub (review 12-08 w33-3).
     */
    @SerialName("last_probe_error") val lastProbeError: String? = null,
    @SerialName("last_probe_error_code") val lastProbeErrorCode: String? = null,
    /**
     * The host's Claude logins fleet knows are signed out (claude-fleet
     * migration 197, `login_health`): the host's own (`profile` null) and its
     * login profiles. Empty from an older hub, and when every login is
     * signed in as far as fleet knows.
     */
    @SerialName("signed_out_logins") val signedOutLogins: List<SignedOutLogin> = emptyList(),
    /**
     * The host's Claude login profiles (`hosts.claude_profiles`): each one's
     * account and what signs it in. Null when never read, and from an older
     * hub. What tells a setup-token profile apart ([isSetupToken], review w12-3).
     */
    @SerialName("claude_profiles") val claudeProfiles: List<HostProfile>? = null,
)

/** One login profile on a host (the hub's `HostProfileRow`). */
@Serializable
data class HostProfile(
    val name: String = "",
    @SerialName("account_uuid") val accountUuid: String? = null,
    val email: String? = null,
    /** `setup_token` when fleet wrote a `claude setup-token` token there; null for a `/login` or an API key. */
    val credential: String? = null,
)

/**
 * The login [profile] on this host holds a setup token fleet wrote rather
 * than a `/login` (the hub's `login_health::is_setup_token`): `/login` does
 * not sign it in again, a new token does. The host's own login never does.
 */
fun HostRow.isSetupToken(profile: String?): Boolean =
    profile != null && claudeProfiles.orEmpty().any { it.name == profile && it.credential == "setup_token" }

/** One signed-out login on a host: its profile (null = the host's own login) and since when (unix seconds). */
@Serializable
data class SignedOutLogin(
    val profile: String? = null,
    val since: Long = 0,
    @SerialName("checked_at") val checkedAt: Long = 0,
)

/** [profile]'s login on this host is signed out (the hub's `login_health::is_signed_out`). */
fun HostRow.isSignedOut(profile: String?): Boolean = signedOutLogins.any { it.profile == profile }

/**
 * The health half of a `host:pinged` frame (claude-fleet's `HostHealth`):
 * the sample a probe pass took, which moves every pass and so never costs
 * a full `host:probed` row.
 */
@Serializable
data class HostHealthPing(
    @SerialName("disk_home_free_kb") val diskHomeFreeKb: Long? = null,
    @SerialName("disk_home_total_kb") val diskHomeTotalKb: Long? = null,
    @SerialName("mem_avail_kb") val memAvailKb: Long? = null,
    @SerialName("mem_total_kb") val memTotalKb: Long? = null,
    @SerialName("health_at") val healthAt: Long? = null,
    @SerialName("cpu_pct") val cpuPct: Double? = null,
    @SerialName("mem_pressure") val memPressure: Double? = null,
    @SerialName("mem_low") val memLow: Boolean = false,
    @SerialName("cpu_saturated") val cpuSaturated: Boolean = false,
)

/** [this] with [h]'s sample laid over it; a number the ping leaves out keeps the row's. */
fun HostRow.withHealth(h: HostHealthPing): HostRow = copy(
    diskHomeFreeKb = h.diskHomeFreeKb ?: diskHomeFreeKb,
    diskHomeTotalKb = h.diskHomeTotalKb ?: diskHomeTotalKb,
    memAvailKb = h.memAvailKb ?: memAvailKb,
    memTotalKb = h.memTotalKb ?: memTotalKb,
    healthAt = h.healthAt ?: healthAt,
    cpuPct = h.cpuPct ?: cpuPct,
    memPressure = h.memPressure ?: memPressure,
    memLow = h.memLow,
    cpuSaturated = h.cpuSaturated,
)

/** Never reached and never probed: "not checked yet", not offline (the Hosts list's own rule; review w23-13). */
val HostRow.isNeverChecked: Boolean
    get() = lastPingedAt == null && claudeVersion == null && tmuxVersion == null

/** Lost: the hub had it once and cannot reach it now. A host never checked is not offline. */
val HostRow.isSignalLost: Boolean
    get() = !reachable && !isNeverChecked

/**
 * The reason line for an unreachable host: the last non-empty line of the
 * probe's error, which is where ssh puts its own message (a changed host key
 * opens with a banner of `@`), capped for one line. Null when reachable or
 * nothing was stored (review 12-08 w33-3).
 */
fun probeErrorLine(host: HostRow): String? {
    if (host.reachable) return null
    val line = host.lastProbeError?.lines()?.map { it.trim() }?.lastOrNull { it.isNotEmpty() && it.any { c -> c != '@' } } ?: return null
    return if (line.length > 160) line.take(159) + "…" else line
}
