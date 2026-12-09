package dev.claudefleet.mobile.model

import dev.claudefleet.mobile.data.ConnectionStatus
import dev.claudefleet.mobile.data.FleetState
import dev.claudefleet.mobile.data.forbiddenAccountsIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The accounts a project forbids (claude-fleet migrations 217/218): the
 * phone's login choices skip them, as the desktop's do (`accountsForbiddenFor`,
 * here [forbiddenAccounts] over [AccountBlocks]; `headroomForAccount`,
 * `allowedLogins`), so it never proposes a login the hub refuses with
 * `E_ACCOUNT_FORBIDDEN`.
 */
class ForbiddenAccountsTest {
    private val own = HostLogin(profile = null, accountUuid = "personal", usedPct = 10.0)
    private val spare = HostLogin(profile = "spare", accountUuid = "spare-acct", usedPct = 5.0)
    private val team = HostLogin(profile = "team", accountUuid = "team-acct", usedPct = 60.0)
    private val full = HostLogin(profile = "full", accountUuid = "full-acct", usedPct = 100.0)

    @Test
    fun the_project_forbids_an_account_itself_or_through_its_org() {
        val accounts = listOf(
            AccountRow("a", forbiddenProjectIds = listOf(3)),
            AccountRow("b", forbiddenOrgIds = listOf(9)),
            AccountRow("c", forbiddenProjectIds = listOf(4), forbiddenOrgIds = listOf(8)),
        ).associate { it.uuid to it.blocks() }
        assertEquals(setOf("a"), forbiddenAccounts(accounts, 3))
        assertEquals(setOf("a", "b"), forbiddenAccounts(accounts, 3, orgId = 9))
        assertEquals(setOf("c"), forbiddenAccounts(accounts, 4, orgId = 7))
        assertEquals(emptySet(), forbiddenAccounts(accounts, null, orgId = 9), "no project, nothing forbidden")
    }

    @Test
    fun the_freest_login_skips_a_forbidden_account() {
        assertEquals(spare, freestLogin(listOf(own, spare, team)))
        assertEquals(own, freestLogin(listOf(own, spare, team), forbidden = setOf("spare-acct")))
        assertEquals(team, freestLogin(listOf(own, spare, team), forbidden = setOf("spare-acct", "personal")))
        assertNull(freestLogin(listOf(own), forbidden = setOf("personal")))
    }

    @Test
    fun the_switch_suggestion_skips_a_forbidden_account() {
        val h = Headroom(pauseAtPct = 95.0, logins = listOf(full, spare, team))
        assertEquals(spare, h.forAccount("full-acct").suggestion)
        assertEquals(team, h.forAccount("full-acct", forbidden = setOf("spare-acct")).suggestion)
        assertNull(h.forAccount("full-acct", forbidden = setOf("spare-acct", "team-acct")).suggestion)
    }

    /** A row whose account has no login on the host keeps the hub's answer, but never a forbidden suggestion. */
    @Test
    fun the_hubs_own_suggestion_gives_way_when_forbidden() {
        val h = Headroom(pauseAtPct = 95.0, chosen = full, over = true, suggestion = spare, logins = listOf(full, spare, team))
        assertEquals(spare, h.forAccount("elsewhere").suggestion)
        assertNull(h.forAccount("elsewhere", forbidden = setOf("spare-acct")).suggestion)
        assertEquals(spare, h.forAccount("elsewhere", forbidden = setOf("team-acct")).suggestion)
    }

    @Test
    fun a_signed_out_session_is_never_offered_a_forbidden_login() {
        val h = Headroom(pauseAtPct = 95.0, logins = listOf(own, spare, team))
        assertEquals(spare, h.signedInElsewhere("work", { false }))
        assertEquals(own, h.signedInElsewhere("work", { false }, setOf("spare-acct")))
        assertNull(h.signedInElsewhere("work", { false }, setOf("spare-acct", "personal", "team-acct")))
    }

    // ---- the project's org, as the hub reads it (`Store::project_org`) ----

    private fun dir(vararg rules: OrgRule) = OrgDirectory(rules = rules.toList())

    @Test
    fun a_project_is_in_the_org_of_its_most_specific_owner_or_repo_rule() {
        val p = ProjectRow(3, owner = "Acme", repo = "api")
        assertEquals(1, dir(OrgRule(id = 5, orgId = 1, owner = "acme")).orgOfProject(p), "owner, case-insensitively")
        assertEquals(
            2,
            dir(OrgRule(id = 5, orgId = 1, owner = "acme"), OrgRule(id = 6, orgId = 2, owner = "acme", repo = "API")).orgOfProject(p),
            "a repo rule outranks an owner rule",
        )
        assertEquals(1, dir(OrgRule(id = 5, orgId = 1, owner = "acme"), OrgRule(id = 6, orgId = 2, owner = "acme")).orgOfProject(p), "a tie goes to the older rule")
        assertNull(dir(OrgRule(id = 5, orgId = 1, owner = "other")).orgOfProject(p))
        assertNull(dir(OrgRule(id = 5, orgId = 1, owner = "acme", hostAlias = "mac")).orgOfProject(p), "a host-bound rule places sessions, not projects")
        assertNull(dir(OrgRule(id = 5, orgId = 1, owner = "local")).orgOfProject(ProjectRow(4, owner = "local", repo = "x")), "a local project has no owner")
    }

    /**
     * Review w43-4: the org a start on a host is filed under is the hub's
     * `org_for_new_session`, in both directions the old "always the host's
     * org, never a host-bound rule" got wrong.
     */
    @Test
    fun a_new_sessions_org_is_the_best_rule_and_the_hosts_only_without_one() {
        val p = ProjectRow(3, owner = "acme", repo = "api")
        val acme = OrgRule(id = 5, orgId = 1, owner = "acme")
        // (a) Acme's project on a host filed under Client: the rule wins, Client forbids nothing here.
        val a = OrgDirectory(rules = listOf(acme), hostOrg = mapOf("client-vm" to 2L))
        assertEquals(1, a.orgForNewSession(p, "client-vm"))
        // (b) A host-bound rule files it under Client on that host only, with no host org.
        val b = dir(acme, OrgRule(id = 6, orgId = 2, owner = "acme", hostAlias = "vm1"))
        assertEquals(2, b.orgForNewSession(p, "vm1"), "the host qualifier breaks the tie")
        assertEquals(1, b.orgForNewSession(p, "vm2"))
        assertEquals(1, b.orgOfProject(p), "the project's own org is still Acme: both are forbidden on vm1")
        // No rule: the host's org, or none.
        val none = OrgDirectory(hostOrg = mapOf("pine" to 9L))
        assertEquals(9, none.orgForNewSession(p, "pine"))
        assertNull(none.orgForNewSession(p, "elm"))
        // A host-only rule ranks under any owner rule.
        assertEquals(1, dir(acme, OrgRule(id = 2, orgId = 7, hostAlias = "vm1")).orgForNewSession(p, "vm1"))
        // A path rule that could apply: unknown here, the hub decides.
        assertNull(OrgDirectory(rules = listOf(acme, OrgRule(id = 8, orgId = 3, pathPrefix = "/srv")), hostOrg = mapOf("vm1" to 2L)).orgForNewSession(p, "vm1"))
    }

    /** The phone has no base path: a path rule that could match makes the org unknown rather than guessed. */
    @Test
    fun a_path_rule_that_could_apply_makes_the_org_unknown() {
        val p = ProjectRow(3, owner = "acme", repo = "api")
        assertNull(dir(OrgRule(id = 5, orgId = 1, owner = "acme"), OrgRule(id = 6, orgId = 2, pathPrefix = "/srv/acme")).orgOfProject(p))
        assertEquals(
            1,
            dir(OrgRule(id = 5, orgId = 1, owner = "acme"), OrgRule(id = 6, orgId = 2, owner = "other", pathPrefix = "/srv")).orgOfProject(p),
            "a path rule for another owner cannot apply",
        )
    }

    /** Review w43-4: the org a new session would have, as `org_for_new_session` decides it. */
    @Test
    fun a_new_session_s_org_is_the_best_rule_on_that_host_else_the_host_s_org() {
        val p = ProjectRow(3, owner = "acme", repo = "api")
        val clientVm = OrgDirectory(rules = listOf(OrgRule(id = 5, orgId = 1, owner = "acme")), hostOrg = mapOf("client-vm" to 2))
        assertEquals(1, clientVm.orgForNewSession(p, "client-vm"), "a rule matches: the host's org does not count")
        val bound = OrgDirectory(rules = listOf(OrgRule(id = 5, orgId = 2, owner = "acme", hostAlias = "vm1")))
        assertEquals(2, bound.orgForNewSession(p, "vm1"), "a host-bound rule counts on its host")
        assertNull(bound.orgForNewSession(p, "vm2"), "and only there")
        val both = OrgDirectory(rules = listOf(OrgRule(id = 5, orgId = 1, owner = "acme"), OrgRule(id = 6, orgId = 2, owner = "acme", hostAlias = "vm1")))
        assertEquals(2, both.orgForNewSession(p, "vm1"), "host-bound outranks the same rule without a host")
        assertEquals(7, OrgDirectory(hostOrg = mapOf("vm1" to 7)).orgForNewSession(p, "vm1"), "no rule: the host's org")
    }

    /** Review w09-9: a login a conflict names is picked after every other, and still when it is all there is. */
    @Test
    fun a_conflicted_login_ranks_last_in_every_pick() {
        val copied = HostLogin(profile = "copied", accountUuid = "copied-acct", usedPct = 5.0, conflicted = true)
        val b = HostLogin(profile = "b", accountUuid = "b-acct", usedPct = 60.0)
        val full = HostLogin(profile = "own", accountUuid = "own-acct", usedPct = 99.0)
        assertEquals(b, freestLogin(listOf(copied, b)))
        assertEquals(copied, freestLogin(listOf(copied)))
        val h = Headroom(pauseAtPct = 95.0, logins = listOf(full, copied, b))
        assertEquals(b, h.forAccount("own-acct").suggestion)
        assertEquals(copied, h.copy(logins = listOf(full, copied)).forAccount("own-acct").suggestion)
        assertEquals(b, h.signedInElsewhere("own", { false }))
    }

    @Test
    fun a_conflicted_login_decodes_and_defaults_to_false() {
        val l = dev.claudefleet.mobile.net.json.decodeFromString(HostLogin.serializer(), """{"account_uuid":"a","used_pct":5,"conflicted":true}""")
        assertTrue(l.conflicted)
        assertFalse(dev.claudefleet.mobile.net.json.decodeFromString(HostLogin.serializer(), """{"account_uuid":"a"}""").conflicted)
    }

    /**
     * Review 12-08 w16-3: a row filed under another org (a host-qualified
     * rule) still counts its project's own org, as the hub's
     * `project_orgs_on` does.
     */
    @Test
    fun a_rows_org_adds_to_the_projects_own_org_not_instead_of_it() {
        val fleet = object : FleetState {
            override val sessions = MutableStateFlow(emptyList<SessionRow>())
            override val hosts = MutableStateFlow(emptyList<HostRow>())
            override val projects = MutableStateFlow(listOf(ProjectRow(3, owner = "acme", repo = "api")))
            override val status = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Connected(null))
            override val hubVersion = MutableStateFlow<String?>(null)
            override val sessionChanges = emptyFlow<Long>()
            override val clockSkewSeconds = MutableStateFlow(0L)
            override suspend fun refresh() {}
            override val orgs = MutableStateFlow(OrgDirectory(rules = listOf(OrgRule(orgId = 1, owner = "acme"), OrgRule(orgId = 2, owner = "acme", hostAlias = "client-vm"))))
            override val accountBlocks = MutableStateFlow(
                listOf(AccountRow("x", forbiddenOrgIds = listOf(1)), AccountRow("y", forbiddenOrgIds = listOf(2))).associate { it.uuid to it.blocks() },
            )
        }
        assertEquals(setOf("x", "y"), fleet.forbiddenAccountsIn(3, orgId = 2))
        assertEquals(setOf("x"), fleet.forbiddenAccountsIn(3))
    }
}
