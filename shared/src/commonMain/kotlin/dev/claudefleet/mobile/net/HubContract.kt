package dev.claudefleet.mobile.net

/**
 * The hub wire-contract revisions this build understands (up to claude-fleet
 * revision 18). A hub
 * outside the range is refused the way the desktop refuses it: the banner
 * says which side is behind, and no row event from that hub is applied.
 *
 * [MAX_HUB_CONTRACT] mirrors the desktop's own maximum, because both sides
 * read the same row shapes off the wire and a shape this build has never
 * seen (revision 2 added `MoveOutcome`/`dry_run`; revision 3 gave
 * `move_session` a `when` argument) is exactly what the maximum exists to
 * catch. Revision 4 added the `bash` and `harness` conversation item kinds —
 * modelled here since fleet-mobile #22, and any unknown kind degrades to
 * [dev.claudefleet.mobile.model.ConvItem.Unsupported] rather than failing the
 * conversation — and the `session_activity` tool, which this app calls only
 * behind [HUB_VERSION_DIGIT_KEYS], to re-read a dialog before answering it.
 * Left at 3, it refused the 0.2.36 hub outright with "this app is too old"
 * (2026-09-24). Revision 5 made `add_project` and `list_github_repos` hub
 * tools (and `GithubRepo` a report type): this app neither calls nor reads
 * them, so a revision-5 hub is safe here. Left at 4, it refused every
 * current hub as "too old" (2026-09-28). Revision 6 made `catalog_admin` (a
 * paired desktop granted the asset catalog manages it) a hub tool the desktop
 * routes to; this app never calls it and reads no new row shape, so a
 * revision-6 hub is safe here too. Revision 7 added file downloads — the
 * tools `send_file`, `list_downloads` and `remove_download`, the `Download`
 * row, `GET /downloads/<id>` and the `download:changed` event — all
 * additive: this app calls the three tools only when `tools/list` names them
 * (`HubCapabilities.downloads`), and reads the row and the event itself (the
 * Files tab). Left at 6, it would refuse every hub that has the feature.
 * Revision 8 made multi-user M1's sharing tools (`session_share`,
 * `session_unshare`, `session_narrow`, `session_access`, `my_grants`) hub
 * tools, and M1's new `SessionRow` fields (`owner_person_id`, `visibility`)
 * are additive, so a revision-8 hub is safe here. Left at 7, it refused the
 * 0.4.8 hub as "too old" (2026-10-05). The phone calls all five since
 * redesign 11.10 (share and watch), each gated on `tools/list` naming it;
 * the Answer level they take from revision 13 is offered only by a hub
 * whose `ready` names 13 or later (`HUB_CONTRACT_ANSWER_LEVEL`).
 * Revision 9 added chat forms: the `ask` tool (an agent opens a form in its
 * session's chat; a person answers it) becomes a hub tool the desktop routes
 * `list_forms` / `get_form` / `answer_form` / `decline_form` to, and
 * `SessionRow` gains `pending_form`. The phone answers those forms since
 * redesign step 10.8 (`ask { get | answer | decline }`, gated on `tools/list`
 * naming `ask`, so an older hub simply shows no form card).
 * Revision 10 added debug devices: the `debug_devices` tool (phones,
 * emulators and simulators on the fleet's hosts) becomes a hub tool the
 * desktop routes its Debug devices page to. The phone's own Debug devices
 * sheet (redesign 11.10) calls it too, gated on `tools/list` naming it, so
 * an older hub simply shows no row on More.
 * Revision 11 is the Orbit Fleet redesign's M2: `needs_attention.reason`
 * gains `host_down`, `account_limit` and `no_credentials`, and
 * `needs_attention` carries a `state` beside the reason; session rows gain
 * `agent`, `origin`, `last_viewed_at`, `turn_outcome` and `proposals`. The
 * reason is read as a string ([reasonLabel] words an unknown one) and every
 * new key is ignored, so a revision-11 hub is safe here; ranking the three
 * new reasons as Blocked is step 2.7's change.
 * Revision 12 adds tools only (the prompt queue, branch and range diffs,
 * presence, peer linking, the MCP confirm pair, routines, agent installs)
 * and the row shapes they answer; nothing this app already reads changed
 * meaning, so a revision-12 hub is safe here. Revision 13 adds
 * control_route, library, lost_target, place_transcript, start_rules, the
 * Answer grant level, and the owner's trusted phone reaching add_host,
 * install_agent and tracker work_admin; nothing renamed, so it is safe too.
 * Revision 14 adds check_account_headroom, pr_shepherd, routines' `failing`
 * action, new_bg_session's project / agent / read-only / stop-after
 * arguments, a listed mission's spend and budget and a plan's run estimate;
 * all additive, so it is safe too.
 * Revision 15 widens the fleet.form/1 spec (gap plan G1.1: option objects,
 * step `name` and `kind: "review"`, field `other` / `disabled_reason` /
 * `drafted` / `secret_note`, form `save_later`), which the phone's form
 * reader now takes ([dev.claudefleet.mobile.model.readAskForm]), and adds
 * the attention model's two classes (G1.6): `needs_attention.reason`
 * `probably_waiting` in `state` `proposed`, shown softly and never counted
 * ([dev.claudefleet.mobile.model.SessionRow.isProposed]), and a mission's
 * `waiting_on`, Today's `missions` and a Today session's `proposed`, all
 * optional here.
 * Revision 16 (gap plan M15, batch 2) adds routine triggers and guards,
 * named Control API tokens with a scope, org switches and `org_projects`,
 * access requests for a shared session and wizard resume. Every one is a new
 * tool or an optional field: nothing this app already reads is renamed or
 * changes meaning, and an unknown key is ignored, so a revision-16 hub is
 * safe here. The phone rises first, before the hub sends 16.
 * Revision 17 (gap plan M15, batch 3) adds start rules naming a host,
 * account, model and agent, a resumable `wizard_state`, repair progress
 * frames, Meta chords in `send_prompt` keys, a Codex background agent,
 * playbook run counts, Jev's host proposal for phone tokens and the hub's
 * sync facts. New tools and optional fields only, each read behind
 * `tools/list`, so a revision-17 hub is safe here. The phone rises first.
 * Revision 18 (session environment variables, claude-fleet CF-2) adds the
 * `env_vars` tool, an optional `env` map on `new_session` and an optional
 * `env_target` on a form's secret field. A new tool and optional fields
 * only: this app calls none of them, so a revision-18 hub is safe here.
 * The phone rises first. Since then the hub's rows grew a session's
 * `pinned_at` and `prompt_suggestion`, a host's load (`HostRow`,
 * `host:pinged`'s `health`) and `runs { trace }`; the phone reads each as an
 * optional field, absent from an older hub, so no revision moved for them.
 *
 * [MIN_HUB_CONTRACT] does NOT mirror the desktop's minimum. The desktop
 * raised its own to 3 because a pre-3 hub would silently misperform
 * `move_session { when: cancel }`. This app calls `move_session` too, and
 * meets that hazard per tool instead: Move is offered only to a hub whose
 * schema lists `dry_run` and `when` ([HubCapabilities.moveSession], review
 * w09-8). The floor stays `0` because an older hub is gated per tool
 * rather than refused: each call newer than the oldest hub is made only when
 * that hub's `tools/list` names it ([HubCapabilities]), so what an old hub
 * does serve keeps working. This is the phone's own floor, not a copy of the
 * desktop's.
 */
const val MIN_HUB_CONTRACT: Int = 0
const val MAX_HUB_CONTRACT: Int = 18

/**
 * What a `contract` field that cannot be read as a revision counts as.
 *
 * `Int.MAX_VALUE`, mirroring the desktop's `u32::MAX`, and deliberately above
 * [MAX_HUB_CONTRACT] so it classifies as [ContractVerdict.AppTooOld]. A hub
 * that answers `"contract": "next"`, `1.5`, `true`, `{}` or a number past
 * `Int` is speaking a shape this build has no reading of, and the safe
 * reading of "I cannot parse this hub's version" is "this hub is ahead of
 * me", not "never mind, carry on". The previous `toIntOrNull()` dropped
 * straight to `null`, which is the one value [contractVerdict] trusts
 * unconditionally — so the least readable hub got the most trust.
 */
const val UNREADABLE_CONTRACT: Int = Int.MAX_VALUE

/** Where a hub's `ready`-frame `contract` stands against [MIN_HUB_CONTRACT]..[MAX_HUB_CONTRACT]. */
sealed interface ContractVerdict {
    /** Inside range, or the hub named no `contract` at all — pre-contract, and trusted. */
    data object Ok : ContractVerdict

    /** Below [MIN_HUB_CONTRACT]: this build has moved past a shape this hub still speaks. Update the hub. */
    data class HubTooOld(val revision: Int) : ContractVerdict

    /** Above [MAX_HUB_CONTRACT]: the hub speaks a shape newer than this build understands. Update the app. */
    data class AppTooOld(val revision: Int) : ContractVerdict
}

/**
 * Classify a `ready` frame's `contract` field.
 *
 * `null` — a hub that names no `contract` at all — is [ContractVerdict.Ok]: every
 * hub released before this mechanism existed sends no such field, and the
 * desktop trusts that hub too (`hub_contract_revision` reads a missing or
 * unparseable field as revision `0`, which is in range).
 */
fun contractVerdict(revision: Int?): ContractVerdict = when {
    revision == null -> ContractVerdict.Ok
    revision < MIN_HUB_CONTRACT -> ContractVerdict.HubTooOld(revision)
    revision > MAX_HUB_CONTRACT -> ContractVerdict.AppTooOld(revision)
    else -> ContractVerdict.Ok
}

/** The banner's words for a refused [ContractVerdict], or null when there is nothing to say. */
fun ContractVerdict.sentence(): String? = when (this) {
    ContractVerdict.Ok -> null
    is ContractVerdict.HubTooOld -> "This hub is too old for this app (contract $revision). Update the hub."
    is ContractVerdict.AppTooOld ->
        if (revision == UNREADABLE_CONTRACT) {
            // Naming the revision here would print 2147483647, which is not
            // a number any hub sent — it is this app's word for "unreadable".
            "This hub reported a contract this app cannot read. Update the app."
        } else {
            "This app is too old for this hub (contract $revision). Update the app."
        }
}

/**
 * The first hub release that accepts `send_prompt { keys }` and carries
 * `pending_input` on a row. The wire-contract revision does not move for this
 * — it is an additive change — so it is gated on the hub's own version string
 * instead, via [semverAtLeast].
 */
const val HUB_VERSION_KEYS: String = "0.2.35"

/**
 * The first hub release whose `send_prompt { keys }` takes a digit `1`–`9`
 * and that offers `session_activity` — the two things answering a dialog's
 * numbered option needs.
 *
 * An option cannot go as typed text. The hub refuses text into a blocked
 * session (`E_INVALID_STATE`: "Enter would answer it"), and forcing it would
 * not help: the text path pastes, the REPL has bracketed paste on, so the
 * first byte the dialog would see is ESC — cancelling it instead of
 * answering. A hub between [HUB_VERSION_KEYS] and this one gets no option
 * chips, only Enter / Esc and the terminal.
 */
const val HUB_VERSION_DIGIT_KEYS: String = "0.2.36"

/**
 * The first hub release that takes `filters.sort: priority` (claude-fleet
 * #1066), and with it `filters.priority` and `filters.label` (#1082). An
 * older hub refuses an unknown sort and drops the two filters without a
 * word, so the phone offers and sends them only from here on
 * (`WorkTreeFilters.forHub`); a hub that names no version does not get them.
 */
const val HUB_VERSION_PRIORITY_SORT: String = "0.6.5"

/**
 * Whether [version] is at or above [floor], read as `major.minor.patch`.
 *
 * Both strings are parsed by taking the leading `major.minor.patch` digits —
 * a leading `v` is tolerated, and anything from a `-pre` or `+build` suffix
 * onward is ignored. `version` being `null` or not parsable this way (e.g.
 * `"garbage"`) reads as "not at least", the same conservative answer
 * [contractVerdict] gives an unreadable contract.
 */
fun semverAtLeast(version: String?, floor: String): Boolean {
    val v = parseSemver(version) ?: return false
    val f = parseSemver(floor) ?: return false
    return v >= f
}

private val semverPrefix = Regex("""^v?(\d+)\.(\d+)\.(\d+)""")

private fun parseSemver(raw: String?): Semver? {
    if (raw == null) return null
    val match = semverPrefix.find(raw.trim()) ?: return null
    val (major, minor, patch) = match.destructured
    return Semver(major.toInt(), minor.toInt(), patch.toInt())
}

private data class Semver(val major: Int, val minor: Int, val patch: Int) : Comparable<Semver> {
    override fun compareTo(other: Semver): Int {
        major.compareTo(other.major).let { if (it != 0) return it }
        minor.compareTo(other.minor).let { if (it != 0) return it }
        return patch.compareTo(other.patch)
    }
}
