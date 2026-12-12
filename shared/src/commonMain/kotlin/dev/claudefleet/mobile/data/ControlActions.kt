package dev.claudefleet.mobile.data

import dev.claudefleet.mobile.model.ConfirmRequest
import dev.claudefleet.mobile.model.ControlHandoff
import dev.claudefleet.mobile.model.JournalFollow
import dev.claudefleet.mobile.model.OperatorLoginView
import dev.claudefleet.mobile.model.OperatorStatus
import dev.claudefleet.mobile.model.PinnedLogin

/**
 * Control on the phone (redesign 9.8 and 14.7): its state without waking it,
 * and the calls it waits on a person's yes for. Waking it and its
 * conversation stay with [AgentActions] and the session tools.
 */
interface ControlActions {
    suspend fun status(): OperatorStatus
    suspend fun confirms(): List<ConfirmRequest>
    suspend fun answer(nonce: String, approved: Boolean): Boolean
    suspend fun handoffs(limit: Int): List<ControlHandoff>

    /** The journal's threads and whether Control still follows each (`control_journal { read }`); empty where the hub has none. */
    suspend fun follows(): List<JournalFollow> = emptyList()

    /**
     * Restart Control's own session (`restart_session`, Martin 2026-12-09:
     * a way to restart Control by hand). The hub keeps the row and resumes
     * the conversation; `restart_session` is exempt from the hub's guard on
     * the operator's session because it is that session's own recovery.
     */
    suspend fun restart(sessionId: Long)

    /** The logins Control could run under and the choice (`operator_login { list }`). */
    suspend fun logins(): OperatorLoginView = OperatorLoginView()

    /** Pin Control to [login] (the hub restarts it there), or null for Automatic. */
    suspend fun chooseLogin(login: PinnedLogin?): OperatorLoginView = OperatorLoginView()
}

/** [ControlActions] against the paired hub, through [AppSession.withClient]. */
class HubControlActions(private val session: AppSession) : ControlActions {
    override suspend fun status(): OperatorStatus = session.withClient { it.operatorStatus() }
    override suspend fun confirms(): List<ConfirmRequest> = session.withClient { it.mcpConfirms() }
    override suspend fun answer(nonce: String, approved: Boolean): Boolean = session.withClient { it.answerMcpConfirm(nonce, approved) }
    override suspend fun handoffs(limit: Int): List<ControlHandoff> = session.withClient { it.controlHandoffs(limit) }
    override suspend fun follows(): List<JournalFollow> = session.withClient { it.controlFollows() }
    override suspend fun restart(sessionId: Long) = session.withClient { it.restart(sessionId) }
    override suspend fun logins(): OperatorLoginView = session.withClient { it.operatorLogin("list") }
    override suspend fun chooseLogin(login: PinnedLogin?): OperatorLoginView = session.withClient {
        if (login == null) it.operatorLogin("auto") else it.operatorLogin("set", login.hostAlias, login.profile)
    }
}
