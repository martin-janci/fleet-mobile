package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.model.relativeAgo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import dev.claudefleet.mobile.utcOffsetSeconds
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.claudefleet.mobile.model.HostCheck
import dev.claudefleet.mobile.model.isNeverChecked
import dev.claudefleet.mobile.model.probeErrorLine
import dev.claudefleet.mobile.model.LostCandidate
import dev.claudefleet.mobile.model.lines
import dev.claudefleet.mobile.model.RestorePlanEntry
import dev.claudefleet.mobile.model.relativeTime
import dev.claudefleet.mobile.ui.components.ErrorBanner
import dev.claudefleet.mobile.ui.components.rememberCopied
import dev.claudefleet.mobile.ui.kit.OrbitChip
import dev.claudefleet.mobile.ui.kit.StatusWord
import dev.claudefleet.mobile.model.checkedAgo
import dev.claudefleet.mobile.model.hostLoad
import dev.claudefleet.mobile.model.loadParts
import dev.claudefleet.mobile.model.troubleSentence

/** A found conversation's Resume (or Start anyway) button, by its `claude_session_id`. */
const val HOST_RESUME_TAG = "host.resume."

/** One login conflict's sentence in the host sheet's Logins block. */
const val HOST_LOGIN_CONFLICT_TAG = "host.login.conflict"
/** A signed-out login's Sign in again, where the hub offers it (reviews w02-8 / w12-6). */
const val HOST_LOGIN_SIGN_IN_TAG = "host.login.sign_in"

data class HostDetailHandlers(
    val onClose: () -> Unit = {},
    val onProbe: () -> Unit = {},
    /** Run the health checklist (`check_host`). */
    val onCheck: () -> Unit = {},
    val onShowSessions: () -> Unit = {},
    val onCheckLost: () -> Unit = {},
    val onRestore: () -> Unit = {},
    val onResume: (LostCandidate) -> Unit = {},
    /** Resume past the login's pause line, after the hub refused it as such (review w12-2). */
    val onResumeAnyway: (LostCandidate) -> Unit = {},
    val onDismissError: () -> Unit = {},
    /** Arm and disarm Run plan when back. */
    val onRunWhenBack: () -> Unit = {},
    val onCancelWhenBack: () -> Unit = {},
    /** Open the fleet-agent install's review for this host; null where the hub or pairing cannot install. */
    val onInstallAgent: (() -> Unit)? = null,
)

/**
 * One host: what the hub knows about it and a re-probe; what a reboot took
 * from it — the sessions fleet can restore (a plan, then Restore, asked
 * first) and the conversations it has no row for (each resumable into a new
 * session).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostDetailSheet(state: HostDetailUiState, handlers: HostDetailHandlers, nowSeconds: Long) {
    var confirming by remember { mutableStateOf(false) }
    var confirmingBack by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = handlers.onClose) {
        LazyColumn(modifier = Modifier.fillMaxWidth()) {
            item {
                val host = state.host
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
                    Text(state.alias.orEmpty(), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                    Text(
                        listOfNotNull(
                            when {
                                host?.reachable == true -> "reachable"
                                host?.isNeverChecked == true -> "not checked yet"
                                else -> "unreachable"
                            },
                            host?.transport?.takeIf { it != "ssh" },
                            relativeAgo(host?.lastPingedAt, nowSeconds)?.let { "pinged $it" },
                            pingWords(host?.latencyMs)?.takeIf { host?.reachable == true },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // Why it is unreachable, in ssh's own words (review 12-08 w33-3).
                    host?.let(::probeErrorLine)?.let { why ->
                        Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Text(
                        listOfNotNull(host?.claudeVersion?.let { "claude $it" }, host?.tmuxVersion?.let { "tmux $it" })
                            .joinToString(" · ").ifEmpty { "not probed yet" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    host?.let { hostFacts(it, logins = false) }?.let { facts ->
                        Text(facts, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    host?.let { h -> LoginsBlock(remember(h.alias, h.signedOutLogins, h.claudeProfiles) { loginLines(h) { utcOffsetSeconds(it) } }, state.loginConflicts) }
                    // Host health (claude-fleet #913): the load now, and what it means when it is trouble.
                    host?.takeIf { it.healthAt != null }?.let { hostLoad(it, nowSeconds, state.limits) }?.let { load ->
                        Text(
                            (loadParts(load) + checkedAgo(load.at, nowSeconds)).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        troubleSentence(load)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                        if (state.canProbe) {
                            OutlinedButton(onClick = handlers.onProbe, enabled = !state.probing) { Text(if (state.probing) "Probing…" else "Re-probe") }
                        }
                        if (state.canCheck) {
                            OutlinedButton(onClick = handlers.onCheck, enabled = !state.checking) { Text(if (state.checking) "Checking…" else "Check health") }
                        }
                        OutlinedButton(onClick = handlers.onShowSessions) {
                            Text("${state.sessionCount} session${if (state.sessionCount == 1) "" else "s"}")
                        }
                    }
                    // The desktop offers the agent in Host detail, not on every list row (review w23-12).
                    if (host?.transport == "ssh" && host?.reachable == true) {
                        handlers.onInstallAgent?.let { install -> TextButton(onClick = install) { Text("Install agent") } }
                    }
                }
                state.check?.let { c -> HealthLines(c) }
                ErrorBanner(state.error, onDismiss = handlers.onDismissError)
            }
            if (state.canRestore || state.canDiscover) {
                item {
                    HorizontalDivider()
                    Row(modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("After a reboot", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = handlers.onCheckLost) { Text("Check again") }
                    }
                }
            }
            if (state.canRestore) {
                item {
                    Column(modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp)) {
                        val plan = state.plan
                        when {
                            plan == null -> Text("Looking for lost sessions…", style = MaterialTheme.typography.bodySmall)
                            plan.plan.isEmpty() -> Text("No lost sessions to restore.", style = MaterialTheme.typography.bodySmall)
                            else -> {
                                for (entry in plan.plan) {
                                    PlanEntryRow(entry)
                                }
                                if (state.restorable > 0 && state.canRestoreNow) {
                                    OutlinedButton(
                                        onClick = { confirming = true },
                                        enabled = !state.restoring,
                                        modifier = Modifier.padding(top = 8.dp),
                                    ) { Text(if (state.restoring) "Restoring…" else "Restore ${sessionsWord(state.restorable)}") }
                                }
                            }
                        }
                        if (state.whenBack) {
                            Text(
                                "Runs when ${state.alias} answers again, from this phone while Orbit Fleet is open and connected.",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            TextButton(onClick = handlers.onCancelWhenBack) { Text("Don't run it") }
                        } else if (state.canRunWhenBack) {
                            OutlinedButton(onClick = { confirmingBack = true }, modifier = Modifier.padding(top = 8.dp)) { Text("Run plan when back") }
                        }
                        state.backNote?.let { Text(it, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp)) }
                        state.restored?.results?.takeIf { it.isNotEmpty() }?.let { results ->
                            val ok = results.count { it.ok }
                            Text("Restored $ok of ${results.size}.", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                            for (r in results.filter { !it.ok }) {
                                Text("${r.tmuxName}: ${r.error ?: "failed"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
            if (state.canDiscover) {
                val resumable = state.resumable
                item {
                    Text(
                        state.discoverNote?.takeIf { state.candidates == null }
                            ?: if (state.candidates == null) "Looking for untracked conversations…"
                        else if (resumable.isEmpty()) "No untracked conversations to resume."
                        else "Conversations fleet has no session for",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp),
                    )
                }
                // By what the hub keeps unique: it removes duplicates by `cwd`,
                // so one conversation id found under two folders is two rows,
                // and a repeated key closes the app (review w36-4).
                items(resumable, key = { "${it.claudeSessionId}:${it.cwd}" }) { c ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(c.cwd, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(c.gitBranch, c.rankHint.replace('_', ' ').takeIf { it.isNotBlank() }, relativeAgo(c.transcriptMtime, nowSeconds))
                                    .joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (state.canRestore) {
                            val anyway = c.claudeSessionId in state.overLimit
                            TextButton(
                                onClick = { if (anyway) handlers.onResumeAnyway(c) else handlers.onResume(c) },
                                enabled = state.resuming == null,
                                modifier = Modifier.testTag(HOST_RESUME_TAG + c.claudeSessionId),
                            ) {
                                Text(if (state.resuming == c.claudeSessionId) "Starting…" else if (anyway) "Start anyway" else "Resume")
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Restore ${sessionsWord(state.restorable)}?") },
            text = { Text("Each resumes its conversation in its own worktree, under its own name, a few at a time.") },
            confirmButton = { TextButton(onClick = { confirming = false; handlers.onRestore() }) { Text("Restore") } },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
        )
    }
    if (confirmingBack) {
        AlertDialog(
            onDismissRequest = { confirmingBack = false },
            title = { Text("Run the plan when ${state.alias} is back?") },
            text = {
                Text(
                    "When the hub next sees ${state.alias} answer, every lost session the plan can bring back resumes in its own worktree. " +
                        "This phone starts it, so it runs only while Orbit Fleet is open and connected.",
                )
            },
            confirmButton = { TextButton(onClick = { confirmingBack = false; handlers.onRunWhenBack() }) { Text("Run when back") } },
            dismissButton = { TextButton(onClick = { confirmingBack = false }) { Text("Cancel") } },
        )
    }
}

/**
 * The verdict a restore plan gives one lost session (MobileMore: "Resume /
 * Recreate / Skip with the reason"), as the word on its chip. The hub plans
 * `restore` (the conversation resumes in its own worktree) or `skip` (with
 * its reason); any other word it adds later is shown as it comes.
 */
internal fun planVerdict(entry: RestorePlanEntry): String = when (entry.action) {
    "restore" -> "Resume"
    "skip" -> "Skip"
    "" -> "Unknown"
    else -> entry.action.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
}

/** One lost session in the plan: its name, why the hub decided so, and the verdict as a chip. */
@Composable
private fun PlanEntryRow(entry: RestorePlanEntry) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(entry.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            entry.reason?.takeIf { it.isNotBlank() }?.let { reason ->
                Text(
                    reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // The word carries the verdict; the colour only repeats it.
        OrbitChip(planVerdict(entry), modifier = Modifier.padding(start = 8.dp), word = if (entry.restores) StatusWord.WORKING else StatusWord.IDLE)
    }
}

/** The health checklist's lines, or why the host could not be asked. */
/**
 * The host's signed-out Claude logins, each with its sign-in command to copy
 * and run in a terminal (review w23-2, the desktop host sheet's Logins), and
 * Sign in again where the hub offers it to this phone (w02-8 / w12-6).
 */
@Composable
private fun LoginsBlock(lines: List<LoginLine>, conflicts: List<String> = emptyList()) {
    if (lines.isEmpty() && conflicts.isEmpty()) return
    val clipboard = LocalClipboardManager.current
    val copied = rememberCopied(lines)
    Column(modifier = Modifier.padding(top = 8.dp)) {
        Text("Logins", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        for (l in lines) {
            // Sign in again from the phone where the hub offers it (reviews
            // w02-8 / w12-6); the command stays, for a computer.
            val signIn = l.target?.let { signInFor(it) }
            val copy: @Composable () -> Unit = {
                TextButton(onClick = { clipboard.setText(AnnotatedString(l.command)); copied.mark(l.command) }) {
                    Text(if (copied.isCopied(l.command)) "Copied" else if (l.token) "Copy token command" else "Copy login command")
                }
            }
            if (signIn == null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(l.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                    copy()
                }
            } else {
                Text(l.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = signIn, modifier = Modifier.testTag(HOST_LOGIN_SIGN_IN_TAG)) { Text("Sign in again") }
                    copy()
                }
            }
        }
        // Two copies of one login, which keep signing each other out: why
        // signing in again does not last, and what to stop (review w12-4).
        for (c in conflicts) {
            Text(c, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp).testTag(HOST_LOGIN_CONFLICT_TAG))
        }
    }
}

@Composable
private fun HealthLines(check: HostCheck) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp)) {
        check.error?.let {
            Text("The hub could not ask ${check.alias}: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        for (line in check.lines()) {
            Text(
                "${if (line.ok) "✓" else "!"} ${line.label}: ${line.detail}",
                style = MaterialTheme.typography.bodySmall,
                color = if (line.ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            )
        }
    }
}
