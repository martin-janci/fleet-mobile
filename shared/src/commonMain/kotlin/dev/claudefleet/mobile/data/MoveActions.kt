package dev.claudefleet.mobile.data

import dev.claudefleet.mobile.model.MoveOutcome
import dev.claudefleet.mobile.model.unresolvedMoveWait

/** Moving a session to another host (`move_session`). */
interface MoveActions {
    suspend fun preview(sessionId: Long, targetHost: String, keepSource: Boolean): MoveOutcome
    suspend fun move(sessionId: Long, targetHost: String, keepSource: Boolean, whenIdle: Boolean): MoveOutcome
    suspend fun cancelWait(sessionId: Long, targetHost: String): MoveOutcome

    /** The move-when-idle the session's timeline still has armed, or null (review w09-7). */
    suspend fun recordedWait(sessionId: Long): MoveOutcome.Waiting? = null
}

class HubMoveActions(private val session: AppSession) : MoveActions {
    override suspend fun preview(sessionId: Long, targetHost: String, keepSource: Boolean) =
        session.withClient { it.moveSession(sessionId, targetHost, keepSource, dryRun = true) }
    override suspend fun move(sessionId: Long, targetHost: String, keepSource: Boolean, whenIdle: Boolean) =
        session.withClient { it.moveSession(sessionId, targetHost, keepSource, whenIdle = whenIdle) }
    override suspend fun cancelWait(sessionId: Long, targetHost: String) =
        session.withClient { it.moveSession(sessionId, targetHost, cancelWait = true) }
    override suspend fun recordedWait(sessionId: Long): MoveOutcome.Waiting? =
        unresolvedMoveWait(session.withClient { it.sessionHistory(sessionId) })
}
