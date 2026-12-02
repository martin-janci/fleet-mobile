package dev.claudefleet.mobile.ui

import dev.claudefleet.mobile.data.ConnectionStatus
import dev.claudefleet.mobile.data.DownloadActions
import dev.claudefleet.mobile.net.FetchedFile
import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.data.RepoActions
import dev.claudefleet.mobile.model.ChangedFile
import dev.claudefleet.mobile.model.Commit
import dev.claudefleet.mobile.model.CommitDetail
import dev.claudefleet.mobile.model.Download
import dev.claudefleet.mobile.model.DownloadList
import dev.claudefleet.mobile.model.FileContent
import dev.claudefleet.mobile.model.FileDiff
import dev.claudefleet.mobile.model.HostRow
import dev.claudefleet.mobile.model.ProjectRow
import dev.claudefleet.mobile.model.RepoTree
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.net.HubCapabilities
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val S = 3L

private class RepoFleet(tools: Set<String>) : FleetState {
    override val sessions = MutableStateFlow(listOf(SessionRow(id = S, tmuxName = "s", hostAlias = "pine")))
    override val hosts = MutableStateFlow(listOf(HostRow(alias = "pine", reachable = true)))
    override val projects = MutableStateFlow(emptyList<ProjectRow>())
    override val status = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Connected("0.9.3"))
    override val hubVersion = MutableStateFlow<String?>("0.9.3")
    override val clockSkewSeconds = MutableStateFlow(0L)
    override val sessionChanges = MutableSharedFlow<Long>(extraBufferCapacity = 16)
    override val capabilities = MutableStateFlow(HubCapabilities(tools = tools))
    override suspend fun refresh() = Unit
}

private class Repo : RepoActions {
    val calls = mutableListOf<String>()
    var logPages = ArrayDeque(listOf(List(50) { Commit(hash = "h$it") }, listOf(Commit(hash = "last"))))
    override suspend fun changes(sessionId: Long): List<ChangedFile> {
        calls += "changes"
        return listOf(ChangedFile("src/a.kt", "M"))
    }
    override suspend fun diff(sessionId: Long, path: String): FileDiff {
        calls += "diff:$path"
        return FileDiff(path, "@@ -1 +1 @@\n-a\n+b")
    }
    override suspend fun log(sessionId: Long, skip: Int): List<Commit> {
        calls += "log:$skip"
        return logPages.removeFirstOrNull() ?: emptyList()
    }
    override suspend fun commit(sessionId: Long, hash: String) = CommitDetail(hash, files = listOf(ChangedFile("x", "A")))
    override suspend fun commitDiff(sessionId: Long, hash: String, path: String) = FileDiff(path, "+x")
    override suspend fun tree(sessionId: Long): RepoTree {
        calls += "tree"
        return RepoTree(listOf("src/Main.kt", "src/test/MainTest.kt", "README.md"))
    }
    var failFile = false
    override suspend fun file(sessionId: Long, path: String): FileContent {
        if (failFile) throw IllegalStateException("no such file")
        return FileContent(path, "hello")
    }
}

private class Downloads : DownloadActions {
    val sent = mutableListOf<String>()
    override suspend fun list(sessionId: Long?, limit: Int?): DownloadList = error("unused")
    override suspend fun send(sessionId: Long, path: String, note: String?): Download {
        sent += path
        return Download(id = 1)
    }
    override suspend fun remove(id: Long): Boolean = error("unused")
    override suspend fun fetch(download: Download, destination: String, onProgress: (Long, Long?) -> Unit): FetchedFile =
        error("unused")
    override suspend fun isCached(download: Download, destination: String): Boolean = error("unused")
}

private val ALL_REPO = setOf(
    HubCapabilities.REPO_CHANGES, HubCapabilities.REPO_DIFF, HubCapabilities.REPO_LOG, HubCapabilities.REPO_COMMIT,
    HubCapabilities.REPO_COMMIT_DIFF, HubCapabilities.REPO_TREE, HubCapabilities.REPO_FILE, HubCapabilities.SEND_FILE,
)

class RepoViewModelTest {

    @Test
    fun only_the_tabs_the_hub_serves_are_offered_and_the_first_is_read() = runTest {
        val repo = Repo()
        val vm = RepoViewModel(S, RepoFleet(setOf(HubCapabilities.REPO_TREE, HubCapabilities.REPO_FILE)), repo, Downloads(), backgroundScope, canWrite = true)
        runCurrent()
        vm.load().join()
        runCurrent()

        assertEquals(listOf(RepoTab.Files), vm.state.value.tabs)
        assertEquals(listOf("tree"), repo.calls)
    }

    @Test
    fun a_tab_is_read_once_until_refresh() = runTest {
        val repo = Repo()
        val vm = RepoViewModel(S, RepoFleet(ALL_REPO), repo, Downloads(), backgroundScope, canWrite = true)
        runCurrent()
        vm.load().join()
        vm.select(RepoTab.Files).join()
        vm.select(RepoTab.Changes).join()
        vm.select(RepoTab.Files).join()
        runCurrent()
        assertEquals(listOf("changes", "tree"), repo.calls)

        vm.refresh().join()
        runCurrent()
        assertEquals("tree", repo.calls.last())
    }

    @Test
    fun a_diff_opens_over_the_tab_and_back_closes_it() = runTest {
        val vm = RepoViewModel(S, RepoFleet(ALL_REPO), Repo(), Downloads(), backgroundScope, canWrite = true)
        runCurrent()
        vm.load().join()

        vm.openDiff("src/a.kt").join()
        runCurrent()
        val top = assertIs<RepoView.Diff>(vm.state.value.top)
        assertNotNull(top.diff)

        assertTrue(vm.back())
        runCurrent()
        assertEquals(null, vm.state.value.top)
        assertFalse(vm.back(), "nothing open: back leaves the screen")
    }

    @Test
    fun the_log_pages_until_a_short_page() = runTest {
        val repo = Repo()
        val vm = RepoViewModel(S, RepoFleet(ALL_REPO), repo, Downloads(), backgroundScope, canWrite = true)
        runCurrent()
        vm.select(RepoTab.History).join()
        runCurrent()
        assertFalse(vm.state.value.logEnd)

        vm.moreLog().join()
        runCurrent()
        assertEquals("log:50", repo.calls.last())
        assertEquals(51, vm.state.value.log?.size)
        assertTrue(vm.state.value.logEnd)
    }

    /** Review w40-1: a commit made since page 1 shifts the hub's window; a repeated hash would crash the keyed list. */
    @Test
    fun an_overlapping_log_page_adds_no_commit_twice() = runTest {
        val repo = Repo()
        repo.logPages = ArrayDeque(listOf(List(50) { Commit(hash = "h$it") }, List(50) { Commit(hash = "h${it + 49}") }))
        val vm = RepoViewModel(S, RepoFleet(ALL_REPO), repo, Downloads(), backgroundScope, canWrite = true)
        runCurrent()
        vm.select(RepoTab.History).join()
        runCurrent()
        vm.moreLog().join()
        runCurrent()
        val hashes = vm.state.value.log.orEmpty().map { it.hash }
        assertEquals(hashes.distinct(), hashes)
        assertEquals(99, hashes.size)
        assertFalse(vm.state.value.logEnd, "a full page: there may be more")
    }

    /** Review w40-7 / w40-10: a double tap stacks one view; a read that fails steps back with the banner. */
    @Test
    fun a_view_opens_once_and_a_failed_read_leaves_no_blank_pane() = runTest {
        val repo = Repo()
        val vm = RepoViewModel(S, RepoFleet(ALL_REPO), repo, Downloads(), backgroundScope, canWrite = true)
        runCurrent()
        vm.openFile("README.md").join()
        vm.openFile("README.md").join()
        runCurrent()
        assertEquals(1, vm.state.value.views.size)
        vm.back()
        repo.failFile = true
        vm.openFile("gone.kt").join()
        runCurrent()
        assertTrue(vm.state.value.views.isEmpty())
        assertNotNull(vm.state.value.error)
        assertFalse(opensFile(listOf(ChangedFile("gone.kt", "deleted")), "gone.kt"))
        assertTrue(opensFile(listOf(ChangedFile("a.kt", "M")), "a.kt"))
        assertTrue(opensFile(null, "a.kt"))
    }

    @Test
    fun find_narrows_the_tree_by_every_word() = runTest {
        val vm = RepoViewModel(S, RepoFleet(ALL_REPO), Repo(), Downloads(), backgroundScope, canWrite = true)
        runCurrent()
        vm.select(RepoTab.Files).join()
        vm.setQuery("src TEST")
        runCurrent()
        assertEquals(listOf("src/test/MainTest.kt"), vm.state.value.shownEntries)
    }

    @Test
    fun a_read_tree_is_kept_under_the_sessions_project_for_search() = runTest {
        val fleet = RepoFleet(ALL_REPO)
        fleet.sessions.value = listOf(SessionRow(id = S, tmuxName = "s", hostAlias = "pine", projectId = 7))
        fleet.projects.value = listOf(ProjectRow(id = 7, owner = "acme", repo = "billing"))
        val names = ProjectFileNames()
        val vm = RepoViewModel(S, fleet, Repo(), Downloads(), backgroundScope, canWrite = true, fileNames = names)
        runCurrent()
        vm.select(RepoTab.Files).join()
        runCurrent()

        assertEquals(listOf("src/Main.kt", "src/test/MainTest.kt", "README.md"), names.byProject.value[7L])
        // The project is what Open on GitHub and `#N` links are built from.
        assertEquals("acme", vm.state.value.project?.owner)
    }

    @Test
    fun send_to_downloads_needs_a_token_that_may_write() = runTest {
        val readonly = Downloads()
        val ro = RepoViewModel(S, RepoFleet(ALL_REPO), Repo(), readonly, backgroundScope, canWrite = false)
        runCurrent()
        ro.sendToDownloads("a").join()
        assertTrue(readonly.sent.isEmpty())

        val full = Downloads()
        val vm = RepoViewModel(S, RepoFleet(ALL_REPO), Repo(), full, backgroundScope, canWrite = true)
        runCurrent()
        vm.sendToDownloads("README.md").join()
        runCurrent()
        assertEquals(listOf("README.md"), full.sent)
        assertNotNull(vm.state.value.notice)
    }

    /** Review w16-6: a hunk header with a number past Int is still a hunk line, not a crash. */
    @Test
    fun a_hunk_header_with_an_absurd_number_does_not_throw() {
        val lines = diffLines("@@ -3 +3 @@\n a\n@@ -99999999999 +1 @@\n b")
        assertEquals(listOf(LineKind.Hunk, LineKind.Plain, LineKind.Hunk, LineKind.Plain), lines.map { it.kind })
    }

    @Test
    fun diff_lines_know_what_they_are() {
        val kinds = diffLines("diff --git a/x b/x\n--- a/x\n+++ b/x\n@@ -1 +1 @@\n-a\n+b\n c").map { it.kind }
        assertEquals(
            listOf(LineKind.Meta, LineKind.Meta, LineKind.Meta, LineKind.Hunk, LineKind.Removed, LineKind.Added, LineKind.Plain),
            kinds,
        )
        // Review notes 11: inside a hunk, `--- x` is a removed `-- x` line and counts.
        val sql = diffLines("diff --git a/m.sql b/m.sql\n--- a/m.sql\n+++ b/m.sql\n@@ -3,3 +3,2 @@\n--- old comment\n-DROP x;\n+++y\n keep")
        assertEquals(
            listOf(LineKind.Meta, LineKind.Meta, LineKind.Meta, LineKind.Hunk, LineKind.Removed, LineKind.Removed, LineKind.Added, LineKind.Plain),
            sql.map { it.kind },
        )
        assertEquals(4, sql[5].old, "the line after a removed `-- ` keeps its number")
        assertEquals(3, sql[6].new)
        assertEquals(5 to 4, sql[7].old to sql[7].new)
        // A second file's headers are headers again.
        assertEquals(LineKind.Meta, diffLines("@@ -1 +1 @@\n-a\ndiff --git a/y b/y\n--- a/y\n+++ b/y").last().kind)
        assertEquals("2026-10-04 18:10", shortDate("2026-10-04T18:10:13+02:00"))
        assertEquals("yesterday", shortDate("yesterday"))
    }
}
