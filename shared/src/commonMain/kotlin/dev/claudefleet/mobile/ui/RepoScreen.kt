package dev.claudefleet.mobile.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.VerticalDivider
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.claudefleet.mobile.model.ChangedFile
import dev.claudefleet.mobile.model.branchLine
import dev.claudefleet.mobile.model.NoteAnchor
import dev.claudefleet.mobile.model.noteAnchor
import dev.claudefleet.mobile.model.noteQuote
import dev.claudefleet.mobile.model.ReviewNote
import dev.claudefleet.mobile.model.anchor
import dev.claudefleet.mobile.model.lineCounts
import dev.claudefleet.mobile.model.pushedLabel
import dev.claudefleet.mobile.model.Commit
import dev.claudefleet.mobile.model.CommitDetail
import dev.claudefleet.mobile.model.FileContent
import dev.claudefleet.mobile.model.FileDiff
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.gitStatusLetter
import dev.claudefleet.mobile.model.githubCommitUrl
import dev.claudefleet.mobile.model.ticketRefUrl
import dev.claudefleet.mobile.model.ticketRefs
import dev.claudefleet.mobile.ui.components.ErrorBanner
import dev.claudefleet.mobile.ui.components.MarkdownText
import dev.claudefleet.mobile.ui.components.ScreenHeader
import dev.claudefleet.mobile.ui.components.rememberCopied
import dev.claudefleet.mobile.ui.theme.diffColors
import dev.claudefleet.mobile.ui.theme.FleetIcons
import kotlinx.coroutines.launch
import kotlin.math.round
import dev.claudefleet.mobile.ui.kit.InlineLoading

/** What the worktree screen reports. */
data class RepoHandlers(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onSelect: (RepoTab) -> Unit = {},
    val onQuery: (String) -> Unit = {},
    val onOpenDiff: (String) -> Unit = {},
    val onOpenCommit: (String) -> Unit = {},
    val onOpenCommitDiff: (String, String) -> Unit = { _, _ -> },
    val onOpenFile: (String) -> Unit = {},
    val onMoreLog: () -> Unit = {},
    val onSendToDownloads: (String) -> Unit = {},
    val onDismissError: () -> Unit = {},
    val onDismissNotice: () -> Unit = {},
    /**
     * Put words in the session's composer — never send them: "Ask Claude Code
     * to commit", or a long-pressed diff line. Null on the standalone worktree
     * screen ([RepoScreen]), which has no composer beside it.
     */
    val onAsk: ((String) -> Unit)? = null,
    /** Step out of the open diff, commit or file (the Files tab has no header of its own). */
    val onClose: (() -> Unit)? = null,
)

/**
 * A session's worktree on the phone, read-only — the desktop's Files panel
 * without its writes: what the agent changed and each change's diff, the
 * commit history and each commit's files, and the files themselves, any of
 * which can be sent to Downloads. Back steps out of what is open first.
 *
 * The standalone screen; inside a session the same body is its Files tab
 * ([RepoBody]).
 */
@Composable
fun RepoScreen(state: RepoUiState, handlers: RepoHandlers, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxSize()) {
        ScreenHeader(
            title = state.session?.displayName?.let { "Worktree · $it" } ?: "Worktree",
            subtitle = listOfNotNull(state.session?.hostAlias, state.session?.branch).joinToString(" · "),
            titleStyle = MaterialTheme.typography.titleMedium,
            navigation = {
                IconButton(onClick = handlers.onBack) { Icon(FleetIcons.ArrowBack, contentDescription = "Back") }
            },
            actions = {
                IconButton(onClick = handlers.onRefresh, enabled = !state.loading) {
                    Icon(FleetIcons.Refresh, contentDescription = "Refresh")
                }
            },
        )
        RepoBody(state, handlers)
    }
}

/**
 * The worktree without a header: Changes, History and Files, and the diff,
 * commit or file opened from them. The worktree screen's body, and a session's
 * Files tab on the New bar (redesign 14.4, MobileSessionFiles), where it keeps
 * the session's header above it instead of a header of its own.
 */
@Composable
fun RepoBody(
    state: RepoUiState,
    handlers: RepoHandlers,
    modifier: Modifier = Modifier,
    /** A diff may go side by side where it is wide enough (New bar, redesign 14.21); the worktree screen keeps one column. */
    split: Boolean = false,
    /** Notes on the uncommitted diff's lines (review notes); null where the hub has none. */
    notes: ReviewNotesUi? = null,
) {
    Column(modifier = modifier.fillMaxSize()) {
        if (state.tabs.size > 1 && state.top == null) {
            PrimaryTabRow(selectedTabIndex = state.tabs.indexOf(state.tab).coerceAtLeast(0)) {
                for (tab in state.tabs) {
                    val count = if (tab == RepoTab.Changes) state.changes?.size?.takeIf { it > 0 } else null
                    Tab(
                        selected = tab == state.tab,
                        onClick = { handlers.onSelect(tab) },
                        text = { Text(count?.let { "${tab.label} $it" } ?: tab.label) },
                    )
                }
            }
        }
        // A tab inside the session has no header of its own: its way out of
        // an open diff, commit or file, and its refresh, ride here.
        if (handlers.onClose != null) {
            Row(modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (state.top != null) TextButton(onClick = handlers.onClose) { Text("‹ Back") }
                Text(
                    listOfNotNull(
                        state.session?.branch,
                        // Staged is not committed either (review w87-3): every change counts.
                        state.changes?.takeIf { it.isNotEmpty() }?.let { "${it.size} not committed" },
                        state.branch?.let(::branchLine),
                    )
                        .joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                )
                IconButton(onClick = handlers.onRefresh, enabled = !state.loading) {
                    Icon(FleetIcons.Refresh, contentDescription = "Refresh")
                }
            }
        }
        InlineLoading(waiting = state.loading)
        ErrorBanner(state.error, onDismiss = handlers.onDismissError)
        state.notice?.let { Notice(it, handlers.onDismissNotice) }
        // The open folder is held above the panes: the list leaves the
        // composition while a file is on top, and stepping back from it
        // dropped the Files tab to the repository root (review w40-7).
        var filesDir by remember(state.tab) { mutableStateOf("") }
        // Likewise where each list was scrolled to: History 150 commits down
        // is still there after a look at one of them.
        val changesScroll = rememberLazyListState()
        val historyScroll = rememberLazyListState()
        val filesScroll = remember(state.tab, filesDir) { LazyListState() }
        when (val top = state.top) {
            is RepoView.Diff -> DiffPane(top.path, top.diff, handlers, openFile = if (opensFile(state.changes, top.path)) ({ handlers.onOpenFile(top.path) }) else null, split = split, notes = notes)
            is RepoView.CommitDiff -> DiffPane(top.path, top.diff, handlers, openFile = null, split = split)
            is RepoView.CommitView -> CommitPane(top.hash, top.detail, state, handlers)
            is RepoView.File -> FilePane(top.path, top.content, state, handlers)
            null -> when {
                state.tabs.isEmpty() -> Quiet("This hub does not serve a session's worktree.")
                state.tab == RepoTab.Changes -> ChangesList(state.changes, askToCommitLabel(state.session), handlers, changesScroll)
                state.tab == RepoTab.History -> HistoryList(state, handlers, historyScroll)
                else -> FilesList(state, handlers, filesDir, filesScroll) { filesDir = it }
            }
        }
    }
}

@Composable
internal fun Notice(text: String, onDismiss: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Row(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    }
}

@Composable
private fun Quiet(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(24.dp),
    )
}

/** What the Files tab's commit button puts in the composer. */
internal const val ASK_TO_COMMIT: String = "Commit the changes in this worktree with a clear message."

/**
 * The commit button's words, after the session's agent as its tabs name it
 * ([agentName]): "Ask Codex to commit" in a Codex session, and "Ask Claude
 * Code to commit" where the hub does not say.
 */
internal fun askToCommitLabel(row: SessionRow?): String = "Ask ${agentName(row)} to commit"

/** What changed, not committed then staged, and the one action: ask the agent to commit ([askLabel]). */
@Composable
private fun ChangesList(changes: List<ChangedFile>?, askLabel: String, handlers: RepoHandlers, listState: LazyListState) {
    if (changes == null) return
    if (changes.isEmpty()) {
        Quiet("No uncommitted changes.")
        return
    }
    // Not committed, then staged, each its own group: what is staged is a
    // different promise from what is merely changed.
    val groups = listOf("Not committed" to changes.filter { !it.staged }, "Staged" to changes.filter { it.staged })
        .filter { it.second.isNotEmpty() }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        for ((title, files) in groups) {
            item(key = "group:$title") { GroupTitle("$title ${files.size}") }
            items(files, key = { "${it.status}:${it.path}:${it.staged}" }) { change ->
                FileRow(
                    status = change.status,
                    path = change.path,
                    sub = change.origPath?.let { "from $it" },
                    counts = change,
                    onClick = { handlers.onOpenDiff(change.path) },
                )
            }
        }
        handlers.onAsk?.let { ask ->
            item(key = "ask") {
                OutlinedButton(
                    onClick = { ask(ASK_TO_COMMIT) },
                    modifier = Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 48.dp),
                ) { Text(askLabel) }
            }
        }
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
    )
}

/**
 * One file: its name first, in full, and its folder under it trimmed from the
 * left — the end of a path is the part that tells two files apart, and the
 * old rows lost it ("HostsViewModelTes…"). At least a thumb tall.
 */
@Composable
private fun FileRow(status: String?, path: String, sub: String? = null, counts: ChangedFile? = null, onClick: () -> Unit) {
    val (name, folder) = nameAndFolder(path)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (status != null) StatusLetter(status)
        Column(modifier = Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val second = listOfNotNull(folder.takeIf { it.isNotEmpty() }, sub).joinToString(" · ")
            if (second.isNotEmpty()) {
                Text(
                    second,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.StartEllipsis,
                )
            }
        }
        // +N −M (claude-fleet M15 G1.10): absent for a binary or untracked file, and from an older hub.
        if (counts != null && lineCounts(counts) != null) {
            val diff = diffColors()
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.clearAndSetSemantics { contentDescription = "${counts.added ?: 0} lines added, ${counts.removed ?: 0} removed" },
            ) {
                Text("+${counts.added ?: 0}", style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, color = diff.addedFg)
                Text("−${counts.removed ?: 0}", style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, color = diff.removedFg)
            }
        }
    }
}

/** A path as its name and the folder it is in: `a/b/c.kt` → (`c.kt`, `a/b`); a folder keeps its slash. */
internal fun nameAndFolder(path: String): Pair<String, String> {
    val trimmed = path.trimEnd('/')
    val cut = trimmed.lastIndexOf('/')
    val slash = if (path.endsWith('/')) "/" else ""
    return if (cut < 0) (trimmed + slash) to "" else (trimmed.substring(cut + 1) + slash) to trimmed.substring(0, cut)
}

/** git's status letter, coloured: added green, deleted red, everything else the accent. */
@Composable
private fun StatusLetter(status: String) {
    // The hub sends the word ("modified"); the row shows git's letter for it.
    val letter = gitStatusLetter(status)
    val diff = diffColors()
    val color = when (letter) {
        "A", "?" -> diff.addedFg
        "D" -> diff.removedFg
        else -> MaterialTheme.colorScheme.primary
    }
    // The letter is git's; the colour is a hint. A screen reader gets the word.
    Text(
        letter,
        style = MaterialTheme.typography.labelLarge,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        color = color,
        modifier = Modifier.widthIn(min = 16.dp).semantics { contentDescription = gitStatusWord(letter) },
    )
}

/** git's status letter as a word. */
internal fun gitStatusWord(letter: String): String = when (letter) {
    "A" -> "added"
    "D" -> "deleted"
    "M" -> "modified"
    "R" -> "renamed"
    "C" -> "copied"
    "U" -> "conflicted"
    "?" -> "untracked"
    else -> "changed"
}

@Composable
private fun HistoryList(state: RepoUiState, handlers: RepoHandlers, listState: LazyListState) {
    val log = state.log ?: return
    if (log.isEmpty()) {
        Quiet("No commits.")
        return
    }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        items(log, key = { it.hash }) { commit -> CommitRow(commit, onClick = { handlers.onOpenCommit(commit.hash) }) }
        if (!state.logEnd) {
            item {
                TextButton(onClick = handlers.onMoreLog, enabled = !state.loading, modifier = Modifier.fillMaxWidth()) { Text("Older commits") }
            }
        }
    }
}

@Composable
private fun CommitRow(commit: Commit, onClick: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(commit.subject, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val refs = commit.refs.joinToString(" ") { it.name }
        Text(
            listOf(commit.shortHash.ifEmpty { commit.hash.take(7) }, commit.author, shortDate(commit.date), refs)
                .filter { it.isNotBlank() }.joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    HorizontalDivider()
}

/** `2026-10-04T18:10:13+02:00` → `2026-10-04 18:10`; anything else as it came. */
internal fun shortDate(iso: String): String {
    val m = Regex("^(\\d{4}-\\d{2}-\\d{2})[T ](\\d{2}:\\d{2})").find(iso) ?: return iso
    return "${m.groupValues[1]} ${m.groupValues[2]}"
}

/** One row of a folder in the Files tab: a folder to step into, or a file to open. */
internal data class TreeEntry(val name: String, val path: String, val folder: Boolean)

/**
 * The folders and files directly in [dir] (`""` is the top, otherwise ending in
 * `/`), folders first, each group by name. Built from the hub's flat list, which
 * holds folders as `shared/` and files by their whole path; a file whose folder
 * was never listed on its own still makes that folder appear.
 */
internal fun folderListing(entries: List<String>, dir: String): List<TreeEntry> {
    val seen = LinkedHashMap<String, TreeEntry>()
    for (entry in entries) {
        if (!entry.startsWith(dir) || entry == dir) continue
        val rest = entry.substring(dir.length)
        val slash = rest.indexOf('/')
        val entryHere = if (slash < 0) {
            TreeEntry(rest, entry, folder = false)
        } else {
            val name = rest.substring(0, slash)
            TreeEntry(name, "$dir$name/", folder = true)
        }
        if (entryHere.path !in seen) seen[entryHere.path] = entryHere
    }
    return seen.values.sortedWith(compareBy<TreeEntry>({ !it.folder }, { it.name.lowercase() }))
}

@Composable
private fun FilesList(state: RepoUiState, handlers: RepoHandlers, dir: String, listState: LazyListState, onDir: (String) -> Unit) {
    val tree = state.tree ?: return
    // Which folder is open: the screen's own place, not the view model's —
    // a read of the tree never moves it.
    Column(modifier = Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = state.query,
            onValueChange = handlers.onQuery,
            singleLine = true,
            placeholder = { Text("Find a file") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (tree.truncated) Quiet("Only part of the tree is listed — find narrows what was sent.")
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            if (state.query.isNotBlank()) {
                // Find looks everywhere, so its hits are whole paths.
                items(state.shownEntries, key = { it }) { path ->
                    FileRow(status = null, path = path, onClick = { handlers.onOpenFile(path) })
                }
            } else {
                if (dir.isNotEmpty()) {
                    item(key = "up") {
                        val parent = nameAndFolder(dir).second.let { if (it.isEmpty()) "" else "$it/" }
                        Text(
                            "‹ ${dir.trimEnd('/')}",
                            style = MaterialTheme.typography.labelLarge,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.StartEllipsis,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onDir(parent) }.padding(horizontal = 16.dp, vertical = 14.dp),
                        )
                    }
                }
                items(folderListing(tree.entries, dir), key = { it.path }) { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { if (entry.folder) onDir(entry.path) else handlers.onOpenFile(entry.path) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(if (entry.folder) "▸" else " ", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            if (entry.folder) "${entry.name}/" else entry.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (entry.folder) FontWeight.Medium else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PathBar(path: String, subtitle: String? = null, actions: @Composable () -> Unit = {}) {
    val (name, folder) = nameAndFolder(path)
    Row(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val second = listOfNotNull(folder.takeIf { it.isNotEmpty() }, subtitle).joinToString(" · ")
            if (second.isNotEmpty()) {
                Text(second, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.StartEllipsis)
            }
        }
        actions()
    }
}

@Composable
private fun DiffPane(path: String, diff: FileDiff?, handlers: RepoHandlers, openFile: (() -> Unit)?, split: Boolean = false, notes: ReviewNotesUi? = null) {
    if (split) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            // Notes are written in one column: a side-by-side diff has two numbers per row.
            if (twoPaneWide(maxWidth.value, maxHeight.value) && notes == null) {
                Column(modifier = Modifier.fillMaxSize()) { SplitDiffPane(path, diff, handlers, openFile) }
            } else {
                Column(modifier = Modifier.fillMaxSize()) { DiffPane(path, diff, handlers, openFile, notes = notes) }
            }
        }
        return
    }
    val lines = remember(diff) { diff?.diff?.takeIf { it.isNotBlank() && !diff.binary }?.let(::diffLines).orEmpty() }
    val hunks = remember(lines) { hunkStarts(lines) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // The hunk on screen: the last one that starts at or above the top line.
    val at by remember(hunks) { derivedStateOf { hunks.indexOfLast { it <= listState.firstVisibleItemIndex }.coerceAtLeast(0) } }
    PathBar(path, subtitle = if (hunks.size > 1) "hunk ${at + 1} of ${hunks.size}" else null) {
        if (openFile != null) TextButton(onClick = openFile) { Text("Open file") }
    }
    if (diff == null) return
    when {
        diff.binary -> Quiet("A binary file — no diff to show.")
        diff.diff.isBlank() -> Quiet("No difference.")
        else -> Column(modifier = Modifier.fillMaxSize()) {
            if (notes != null) {
                val sent = notes.state.sent
                val elsewhere = remember(lines, sent) { notesElsewhere(path, lines, sent) }
                NotesElsewhere(elsewhere, notes)
            }
            Column(modifier = Modifier.weight(1f)) {
                CodeLines(
                    lines,
                    truncated = diff.truncated,
                    listState = listState,
                    // Long-press a line to ask about it: the words go to the composer, not to the agent.
                    onLongPress = handlers.onAsk?.let { ask ->
                        { line: CodeLine -> ask(askAboutLine(path, line)) }
                    },
                    // Tap a line to write a note on it (review notes).
                    onTap = notes?.let { n ->
                        { line: CodeLine ->
                            val at = lineAnchor(path, line)
                            if (at != null) n.onOpenLine(at, noteQuote(line.text))
                        }
                    },
                    badge = notes?.let { n -> { line: CodeLine -> noteBadge(lineAnchor(path, line), noteQuote(line.text), n.state) } },
                )
            }
            if (notes != null) {
                NotesSendBar(notes)
                ReviewNoteSheet(notes)
            }
            if (hunks.size > 1) {
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { scope.launch { listState.animateScrollToItem(hunks[at - 1]) } }, enabled = at > 0) { Text("‹ Previous hunk") }
                    TextButton(onClick = { scope.launch { listState.animateScrollToItem(hunks[at + 1]) } }, enabled = at < hunks.size - 1) { Text("Next hunk ›") }
                }
            }
        }
    }
}

/**
 * A diff side by side (redesign 14.21): the old file on the left, the new on
 * the right, each with its own line numbers, a hunk header across both, and
 * the hunk arrows at the top right. Lines wrap rather than scroll sideways,
 * so the two halves stay row for row.
 */
@Composable
private fun SplitDiffPane(path: String, diff: FileDiff?, handlers: RepoHandlers, openFile: (() -> Unit)?) {
    val rows = remember(diff) { diff?.diff?.takeIf { it.isNotBlank() && !diff.binary }?.let { splitDiffRows(diffLines(it)) }.orEmpty() }
    val hunks = remember(rows) { splitHunkStarts(rows) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val at by remember(hunks) { derivedStateOf { hunks.indexOfLast { it <= listState.firstVisibleItemIndex }.coerceAtLeast(0) } }
    PathBar(path, subtitle = if (hunks.size > 1) "hunk ${at + 1} of ${hunks.size} · split" else "split") {
        if (hunks.size > 1) {
            TextButton(onClick = { scope.launch { listState.animateScrollToItem(hunks[at - 1]) } }, enabled = at > 0) { Text("‹") }
            TextButton(onClick = { scope.launch { listState.animateScrollToItem(hunks[at + 1]) } }, enabled = at < hunks.size - 1) { Text("›") }
        }
        if (openFile != null) TextButton(onClick = openFile) { Text("Open file") }
    }
    if (diff == null) return
    when {
        diff.binary -> Quiet("A binary file — no diff to show.")
        diff.diff.isBlank() -> Quiet("No difference.")
        else -> {
            val gutter = (rows.maxOfOrNull { maxOf(it.old?.old ?: 0, it.new?.new ?: 0) } ?: 0).toString().length.coerceAtLeast(2)
            val onLongPress = handlers.onAsk?.let { ask -> { line: CodeLine -> ask(askAboutLine(path, line)) } }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().testTag(SPLIT_DIFF_TAG)) {
                itemsIndexed(rows) { _, row ->
                    val across = row.across
                    if (across != null) {
                        val hunk = across.kind == LineKind.Hunk
                        Surface(
                            color = if (hunk) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
                            contentColor = if (hunk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                across.text,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 1.dp),
                            )
                        }
                    } else {
                        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            SplitCell(row.old, row.old?.old, gutter, onLongPress, Modifier.weight(1f))
                            VerticalDivider()
                            SplitCell(row.new, row.new?.new, gutter, onLongPress, Modifier.weight(1f))
                        }
                    }
                }
                if (diff.truncated) item { Quiet("Cut short by the hub — the rest is not shown.") }
            }
        }
    }
}

@Composable
private fun SplitCell(line: CodeLine?, number: Int?, gutter: Int, onLongPress: ((CodeLine) -> Unit)?, modifier: Modifier) {
    val diff = diffColors()
    val bg = when (line?.kind) {
        LineKind.Added -> diff.addedBg
        LineKind.Removed -> diff.removedBg
        null -> MaterialTheme.colorScheme.surfaceContainerLow
        else -> Color.Transparent
    }
    Surface(
        color = bg,
        contentColor = MaterialTheme.colorScheme.onSurface,
        // Which side this is, in words: the colour and the column are all
        // that say it otherwise. And a hold only, with no click that does
        // nothing for TalkBack to offer (review 12-08 w43-7).
        modifier = modifier.fillMaxHeight().then(
            if (line != null) {
                Modifier.semantics {
                    contentDescription = splitCellWords(line, number)
                    if (onLongPress != null) onLongClick(label = "Ask about this line") { onLongPress(line); true }
                }.then(
                    if (onLongPress != null) {
                        Modifier.pointerInput(line, onLongPress) { detectTapGestures(onLongPress = { onLongPress(line) }) }
                    } else {
                        Modifier
                    },
                )
            } else {
                Modifier
            },
        ),
    ) {
        Row {
            Text(
                number?.toString().orEmpty().padStart(gutter),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                softWrap = false,
                modifier = Modifier.padding(start = 4.dp, end = 6.dp, top = 1.dp, bottom = 1.dp),
            )
            Text(
                // The +/- of the unified line is the side it sits on here.
                line?.let { l -> if (l.kind == LineKind.Plain) l.text.removePrefix(" ") else l.text.drop(1) }.orEmpty().ifEmpty { " " },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(end = 4.dp, top = 1.dp, bottom = 1.dp),
            )
        }
    }
}

/** "Removed, line 12: val a = 1" for a split-diff cell: its side, its line number and its text. */
internal fun splitCellWords(line: CodeLine, number: Int?): String {
    val side = when (line.kind) {
        LineKind.Added -> "Added"
        LineKind.Removed -> "Removed"
        else -> "Unchanged"
    }
    val text = if (line.kind == LineKind.Plain) line.text.removePrefix(" ") else line.text.drop(1)
    return side + (number?.let { ", line $it" } ?: "") + ": " + text.ifBlank { "blank" }
}

const val SPLIT_DIFF_TAG = "repo.diff.split"

/** What a long-pressed diff line puts in the composer. */
internal fun askAboutLine(path: String, line: CodeLine): String {
    val number = line.new ?: line.old
    return "About $path" + (number?.let { " line $it" } ?: "") + ":\n```\n${line.text}\n```\n"
}

/**
 * [text] with each ticket it names ([ticketRefs]) a link where the phone knows
 * the ticket's address ([ticketRefUrl]); a ticket without one stays plain.
 */
@Composable
private fun withTicketLinks(text: String, state: RepoUiState): AnnotatedString {
    val color = MaterialTheme.colorScheme.primary
    val work = state.session?.work
    val project = state.project
    return remember(text, work, project, color) {
        val styles = TextLinkStyles(style = SpanStyle(color = color, textDecoration = TextDecoration.Underline))
        buildAnnotatedString {
            var at = 0
            for (ref in ticketRefs(text)) {
                val url = ticketRefUrl(ref.key, work, project) ?: continue
                append(text.substring(at, ref.start))
                pushLink(LinkAnnotation.Url(url, styles))
                append(ref.key)
                pop()
                at = ref.end
            }
            append(text.substring(at))
        }
    }
}

/**
 * One commit (MobileSessionFiles › Commit): its message with ticket refs as
 * links, the copyable hash, pushed or not, its files with counts, and Open on
 * GitHub and Ask to push at the thumb. Open on GitHub needs the project's
 * owner/repo and a commit GitHub has (not one still only here); Ask to push
 * puts the words in the composer for a commit no remote has.
 */
@Composable
private fun CommitPane(hash: String, detail: CommitDetail?, state: RepoUiState, handlers: RepoHandlers) {
    if (detail == null) {
        PathBar(hash.take(12))
        return
    }
    val clipboard = LocalClipboardManager.current
    val uri = LocalUriHandler.current
    val githubUrl = githubCommitUrl(state.project, detail.hash)?.takeIf { detail.pushed != false }
    val ask = handlers.onAsk?.takeIf { detail.pushed == false }
    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
            item {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(withTicketLinks(detail.subject, state), style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            // Pushed / Not pushed (claude-fleet M15 G1.10); an older hub says neither.
                            listOfNotNull(detail.hash.take(12), detail.author, shortDate(detail.date), pushedLabel(detail))
                                .filter { it.isNotBlank() }.joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        val copied = rememberCopied(detail.hash)
                        TextButton(onClick = { clipboard.setText(AnnotatedString(detail.hash)); copied.mark() }) { Text(if (copied.copied) "Copied" else "Copy hash") }
                    }
                    if (detail.body.isNotBlank()) {
                        Text(withTicketLinks(detail.body.trim(), state), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                    }
                }
                HorizontalDivider()
                if (detail.files.isNotEmpty()) GroupTitle("${detail.files.size} ${if (detail.files.size == 1) "file" else "files"}")
            }
            items(detail.files, key = { "${it.status}:${it.path}" }) { file ->
                FileRow(status = file.status, path = file.path, counts = file, onClick = { handlers.onOpenCommitDiff(detail.hash, file.path) })
            }
        }
        if (githubUrl != null || ask != null) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (githubUrl != null) {
                    OutlinedButton(onClick = { runCatching { uri.openUri(githubUrl) } }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Open on GitHub") }
                }
                if (ask != null) {
                    OutlinedButton(onClick = { ask(askToPush(detail.hash.take(7))) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Ask to push") }
                }
            }
        }
    }
}

/** Whether a file is Markdown, drawn rendered with a Source switch. */
internal fun isMarkdown(path: String): Boolean =
    path.substringAfterLast('/').substringAfterLast('.', "").lowercase() in setOf("md", "markdown", "mdx")

/**
 * One file (MobileSessionFiles › File): Markdown rendered with a Source
 * switch, Find in the file, Send to Downloads, and Share, which hands the
 * text the hub sent to the platform's share sheet.
 *
 * Find steps through the lines, so on a Markdown file it shows the Source,
 * where each match has a line to scroll to; closing Find leaves the switch
 * where Find put it.
 */
/** Above this many characters a Markdown file opens as Source, not Rendered (review w67-3). */
internal const val RENDERED_MARKDOWN_MAX_CHARS: Int = 64 * 1024

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.FilePane(path: String, content: FileContent?, state: RepoUiState, handlers: RepoHandlers) {
    // A big Markdown file opens as Source: rendering lays every block out at
    // once on the main thread, where Source is a lazy list (review w67-3).
    val big = (content?.content?.length ?: 0) > RENDERED_MARKDOWN_MAX_CHARS
    var source by remember(path, big) { mutableStateOf(big) }
    var findOpen by remember(path) { mutableStateOf(false) }
    var findQuery by remember(path) { mutableStateOf("") }
    var findAt by remember(path) { mutableStateOf(0) }
    val text = content?.takeIf { !it.binary && !it.isDir }?.content
    val share = rememberShareText()
    PathBar(path, subtitle = content?.size?.let { sizeLabel(it) }) {
        if (text != null && !findOpen) {
            IconButton(onClick = { findOpen = true; source = true }) { Icon(FleetIcons.Search, contentDescription = "Find in file") }
        }
    }
    if (content == null) return
    val markdown = isMarkdown(path) && !content.binary && !content.isDir
    val rawLines = remember(content) { content.content.split('\n') }
    val matches = remember(rawLines, findQuery, findOpen) { if (findOpen) findInLines(rawLines, findQuery) else emptyList() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    fun showMatch(at: Int) {
        if (matches.isEmpty()) return
        findAt = at.mod(matches.size)
        scope.launch { listState.animateScrollToItem(matches[findAt].line) }
    }
    if (findOpen) {
        FindBar(
            query = findQuery,
            at = if (matches.isEmpty()) 0 else findAt + 1,
            count = matches.size,
            // The new query's matches are not computed yet; the first one is shown once they are.
            onQuery = { findQuery = it; findAt = 0 },
            // Up the file, then down it, as the arrows point.
            onOlder = { showMatch(findAt - 1) },
            onNewer = { showMatch(findAt + 1) },
            onClose = { findOpen = false; findQuery = ""; findAt = 0 },
            placeholder = "Find in file",
            olderLabel = "Previous match",
            newerLabel = "Next match",
        )
        LaunchedEffect(matches) { if (matches.isNotEmpty()) showMatch(0) }
    }
    if (markdown) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            SegmentedButton(selected = !source, onClick = { source = false }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text("Rendered") }
            SegmentedButton(selected = source, onClick = { source = true }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text("Source") }
        }
    }
    Column(modifier = Modifier.fillMaxWidth().weight(1f)) {
        when {
            content.isDir -> Quiet("A folder.")
            content.binary -> Quiet(binaryFileNote(content, state.canSendFile))
            markdown && !source -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                if (big) item { Quiet("A long file: Rendered may take a moment.") }
                item { MarkdownText(content.content, modifier = Modifier.padding(16.dp)) }
                if (content.truncated) item { Quiet("Cut short by the hub — the rest is not shown.") }
            }
            else -> {
                val lines = remember(rawLines) { rawLines.mapIndexed { i, line -> CodeLine(line, LineKind.Plain, new = i + 1) } }
                val marks = remember(matches, findAt, findQuery) { marksByLine(matches, findQuery.length, findAt) }
                CodeLines(lines, truncated = content.truncated, listState = listState, marks = marks)
            }
        }
    }
    // Share hands the text over only when it is the whole file and small
    // enough for the platform to carry; otherwise say why (review w11-8).
    val shareText = text?.takeIf { canShareText(content) }
    shareNote(content, state.canSendFile)?.let { Quiet(it) }
    // Save and Share at the thumb, as the board draws them.
    if (state.canSendFile || shareText != null) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.canSendFile) {
                OutlinedButton(onClick = { handlers.onSendToDownloads(path) }, enabled = !state.sending, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text("Send to Downloads", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (shareText != null) {
                OutlinedButton(onClick = { share(shareText) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Share") }
            }
        }
    }
}

/**
 * The most text Share hands the platform: Android carries it in a binder
 * parcel (about 1 MiB, UTF-16), and a larger one fails to start the share
 * sheet, silently (review w11-8).
 */
internal const val SHARE_TEXT_MAX = 200_000

/** Whether Share may hand [content]'s text on: the whole file, and small enough to carry. */
internal fun canShareText(content: FileContent): Boolean =
    !content.binary && !content.isDir && !content.truncated && content.content.length <= SHARE_TEXT_MAX

/** Why a text file has no Share, in a line; null when it has one (or is not text). */
internal fun shareNote(content: FileContent, canSendFile: Boolean): String? {
    if (content.binary || content.isDir || canShareText(content)) return null
    val why = if (content.truncated) "The hub sent only the first 512 KiB of this file, so it is not shared as text." else "This file is too large to share as text."
    return why + if (canSendFile) " Send it to Downloads to share the whole file." else ""
}

/** A binary file's line: Downloads only where this phone can send files there. */
internal fun binaryFileNote(content: FileContent, canSendFile: Boolean): String =
    "A binary file" + (content.size?.let { " ($it bytes)" } ?: "") +
        if (canSendFile) " — send it to Downloads to open it on the phone." else " — this phone can't open it here."

/** One place [findInLines] found the query: the line (0-based, the list's own index) and where on it the match starts. */
internal data class FileMatch(val line: Int, val start: Int)

/**
 * Every place [query] occurs in [lines], top to bottom and left to right,
 * ignoring case; occurrences on one line do not overlap. A blank query finds
 * nothing. The query is taken as typed — in code a leading space can matter.
 */
internal fun findInLines(lines: List<String>, query: String): List<FileMatch> {
    if (query.isBlank()) return emptyList()
    val found = mutableListOf<FileMatch>()
    lines.forEachIndexed { n, line ->
        var i = line.indexOf(query, ignoreCase = true)
        while (i >= 0) {
            found += FileMatch(n, i)
            i = line.indexOf(query, i + query.length, ignoreCase = true)
        }
    }
    return found
}

/** One stretch of a line to mark: [start] until [end], [current] for the match Find is on. */
internal data class LineMark(val start: Int, val end: Int, val current: Boolean)

/** [matches] as marks per line, each [length] long, the one at [at] (an index into [matches]) the current one. */
internal fun marksByLine(matches: List<FileMatch>, length: Int, at: Int): Map<Int, List<LineMark>> =
    matches.withIndex().groupBy({ it.value.line }, { LineMark(it.value.start, it.value.start + length, it.index == at) })

/** What a not-pushed commit's **Ask to push** puts in the composer. */
internal fun askToPush(shortHash: String): String = "Push this branch so commit $shortHash reaches the remote."

/** A byte count in the words a person reads: `812 B`, `2.1 KB`, `3.4 MB`. */
internal fun sizeLabel(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${round(bytes * 10.0 / 1024) / 10} KB"
    else -> "${round(bytes * 10.0 / (1024 * 1024)) / 10} MB"
}

internal enum class LineKind { Plain, Added, Removed, Hunk, Meta }

/** One line of a diff or file, with its line number on each side where it has one. */
internal data class CodeLine(val text: String, val kind: LineKind, val old: Int? = null, val new: Int? = null)

private val HUNK_HEADER = Regex("""^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@""")

/**
 * A unified diff's lines, each with what it is — an addition, a removal, a
 * hunk header or file metadata — and its line numbers, counted from each
 * hunk's header: a removal has only the old one, an addition only the new.
 */
internal fun diffLines(diff: String): List<CodeLine> {
    var old = 0
    var new = 0
    // `---`/`+++` are a file's headers only before its first `@@`: inside a
    // hunk they are a removed `-- ` (an SQL comment) or an added `++x` line,
    // which must count, or every later number in the hunk is one off.
    var inHunk = false
    return diff.trimEnd('\n').split('\n').map { line ->
        when {
            line.startsWith("diff ") -> {
                inHunk = false
                CodeLine(line, LineKind.Meta)
            }
            !inHunk && (line.startsWith("+++") || line.startsWith("---") || line.startsWith("index ")) ->
                CodeLine(line, LineKind.Meta)
            line.startsWith("@@") -> {
                inHunk = true
                // A crafted header with a number past Int keeps the counters it had.
                HUNK_HEADER.find(line)?.let {
                    old = it.groupValues[1].toIntOrNull() ?: old
                    new = it.groupValues[2].toIntOrNull() ?: new
                }
                CodeLine(line, LineKind.Hunk)
            }
            line.startsWith("+") -> CodeLine(line, LineKind.Added, new = new++)
            line.startsWith("-") -> CodeLine(line, LineKind.Removed, old = old++)
            line.startsWith("\\") -> CodeLine(line, LineKind.Meta)
            else -> CodeLine(line, LineKind.Plain, old = old++, new = new++)
        }
    }
}

/** The note anchor of a diff line, or null for a header or metadata. */
internal fun lineAnchor(path: String, line: CodeLine): NoteAnchor? = when (line.kind) {
    LineKind.Added, LineKind.Plain, LineKind.Removed -> noteAnchor(path, line.old, line.new, removed = line.kind == LineKind.Removed)
    else -> null
}

/**
 * The sent notes no row of [path]'s diff shows: a note sits on a row only
 * where that row's number and side are its anchor and its text is the line
 * the note quoted (review notes 4). The rest — a line the agent changed since,
 * a whole-file note, a note on another file — are listed above the diff.
 */
internal fun notesElsewhere(path: String, lines: List<CodeLine>, sent: List<ReviewNote>): List<ReviewNote> {
    if (sent.isEmpty()) return emptyList()
    val rows: Map<NoteAnchor, String> = lines.mapNotNull { l -> lineAnchor(path, l)?.let { it to noteQuote(l.text) } }.toMap()
    return sent.filterNot { n -> n.anchor()?.let { a -> rows[a]?.let { quoteMatches(n, it) } } == true }
}

/** Where each hunk starts in [lines]: the indices of its `@@` headers. */
internal fun hunkStarts(lines: List<CodeLine>): List<Int> = lines.indices.filter { lines[it].kind == LineKind.Hunk }

/**
 * Code as it is: a line-number gutter and no soft wrap — a long line scrolls
 * sideways, so indentation stays true.
 */
@Composable
private fun CodeLines(
    lines: List<CodeLine>,
    truncated: Boolean,
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    onLongPress: ((CodeLine) -> Unit)? = null,
    /** What a file's Find marks, by line index; none outside Find. */
    marks: Map<Int, List<LineMark>> = emptyMap(),
    /** A tap on a line: a review note on it. */
    onTap: ((CodeLine) -> Unit)? = null,
    /** What the gutter shows beside a line (a note's mark), if anything. */
    badge: ((CodeLine) -> String?)? = null,
) {
    val markColor = MaterialTheme.colorScheme.tertiaryContainer
    val currentColor = MaterialTheme.colorScheme.tertiary
    val onCurrentColor = MaterialTheme.colorScheme.onTertiary
    val numbers = lines.any { it.old != null || it.new != null }
    val gutter = (lines.maxOfOrNull { maxOf(it.old ?: 0, it.new ?: 0) } ?: 0).toString().length.coerceAtLeast(2)
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val width = maxWidth
        Column(modifier = Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().widthIn(min = width)) {
                itemsIndexed(lines) { index, line ->
                    val diff = diffColors()
                    val (bg, fg) = when (line.kind) {
                        LineKind.Added -> diff.addedBg to MaterialTheme.colorScheme.onSurface
                        LineKind.Removed -> diff.removedBg to MaterialTheme.colorScheme.onSurface
                        LineKind.Hunk -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.primary
                        LineKind.Meta -> Color.Transparent to MaterialTheme.colorScheme.onSurfaceVariant
                        LineKind.Plain -> Color.Transparent to MaterialTheme.colorScheme.onSurface
                    }
                    Surface(
                        color = bg,
                        contentColor = fg,
                        modifier = Modifier.widthIn(min = width).then(
                            if ((onLongPress != null || onTap != null) && line.kind != LineKind.Meta && line.kind != LineKind.Hunk) {
                                Modifier.combinedClickable(
                                    onClick = { onTap?.invoke(line) },
                                    onClickLabel = if (onTap != null) "Write a note on this line" else null,
                                    onLongClick = onLongPress?.let { { it(line) } },
                                    onLongClickLabel = if (onLongPress != null) "Ask about this line" else null,
                                )
                            } else {
                                Modifier
                            },
                        ),
                    ) {
                        Row {
                            if (badge != null) {
                                Text(
                                    badge(line).orEmpty().padEnd(2),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.primary,
                                    softWrap = false,
                                    modifier = Modifier.padding(start = 2.dp, top = 1.dp, bottom = 1.dp),
                                )
                            }
                            if (numbers) {
                                Text(
                                    (line.new ?: line.old)?.toString().orEmpty().padStart(gutter),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    softWrap = false,
                                    modifier = Modifier.padding(start = 4.dp, end = 8.dp, top = 1.dp, bottom = 1.dp),
                                )
                            }
                            val lineMarks = marks[index]
                            Text(
                                if (lineMarks.isNullOrEmpty()) {
                                    AnnotatedString(line.text.ifEmpty { " " })
                                } else {
                                    buildAnnotatedString {
                                        append(line.text)
                                        for (m in lineMarks) {
                                            val style = if (m.current) SpanStyle(background = currentColor, color = onCurrentColor) else SpanStyle(background = markColor)
                                            addStyle(style, m.start.coerceIn(0, line.text.length), m.end.coerceIn(0, line.text.length))
                                        }
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
                if (truncated) item { Quiet("Cut short by the hub — the rest is not shown.") }
            }
        }
    }
}
