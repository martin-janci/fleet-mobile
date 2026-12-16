package dev.claudefleet.mobile.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import dev.claudefleet.mobile.AppContainer
import dev.claudefleet.mobile.data.AuthState
import dev.claudefleet.mobile.data.ConnectionStatus
import dev.claudefleet.mobile.net.HubClient
import dev.claudefleet.mobile.notify.BackgroundNotifier
import dev.claudefleet.mobile.notify.NeedsYouAlert
import dev.claudefleet.mobile.notify.NeedsYouResolved
import dev.claudefleet.mobile.notify.NotifyAction
import dev.claudefleet.mobile.notify.NotifyActionKind
import dev.claudefleet.mobile.notify.MISSION_WAITING_REASON
import dev.claudefleet.mobile.notify.MissionWaitAlert
import dev.claudefleet.mobile.notify.ROUTINE_FAILED_REASON
import dev.claudefleet.mobile.notify.RoutineFailedAlert
import dev.claudefleet.mobile.notify.MissionWaitWatch
import dev.claudefleet.mobile.notify.RoutineFailedWatch
import dev.claudefleet.mobile.notify.keepSeenForHub
import dev.claudefleet.mobile.notify.missionWaitActions
import dev.claudefleet.mobile.notify.needsYouContent
import dev.claudefleet.mobile.notify.decodeSeen
import dev.claudefleet.mobile.notify.encodeSeen
import dev.claudefleet.mobile.notify.needsYouEvents
import dev.claudefleet.mobile.notify.notifyAllows
import dev.claudefleet.mobile.notify.heldByQuietHours
import dev.claudefleet.mobile.notify.holdForQuiet
import dev.claudefleet.mobile.notify.localMinuteOfDay
import dev.claudefleet.mobile.notify.quietSummaryDue
import dev.claudefleet.mobile.notify.quietSummaryOver
import dev.claudefleet.mobile.notify.unholdForQuiet
import dev.claudefleet.mobile.notify.quietSummaryTitle
import dev.claudefleet.mobile.notify.QUIET_SUMMARY_TEXT
import dev.claudefleet.mobile.notify.androidNotificationsNote
import dev.claudefleet.mobile.notify.watchingNotice
import dev.claudefleet.mobile.store.Credentials
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Holds the hub's event stream open while the app is away, and posts a
 * notification when a session comes to need the person (`needsYouAlerts`).
 *
 * A foreground service, so the system keeps it — with its own quiet ongoing
 * notification, which is the honest price of a socket that stays open — of
 * type `specialUse`: none of the named types is "watch a server for a
 * person". It follows the app's own credential, through the process's
 * [AppContainer]: a re-pair restarts the watch with the new token, another
 * hub starts it afresh, a revoked token (401) unpairs here as it would there,
 * and it stops itself when there is no credential to watch with.
 */
class NeedsYouService : Service() {
    // Default, not Main: SSE parsing and the row decode run per frame, and this
    // service shares the app's process, so on Main they compete with its UI (review r16).
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var watching: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channels(this)
        // "Later" on a notification: put it away. The session keeps waiting
        // and stays in the Inbox; nothing is answered.
        if (intent?.action == ACTION_LATER) {
            intent.getLongExtra(EXTRA_SESSION_ID, -1L).takeIf { it >= 0 }?.let(::withdraw)
        }
        // Started through `startForegroundService` (Later is a foreground
        // PendingIntent), so the system wants `startForeground` within seconds
        // whatever happens next — even on the way out.
        // A START_STICKY restart while the app is off screen is no exemption
        // on Android 12+: `startForeground` throws there, and uncaught it
        // would crash the process again on every restart (review w37-3). The
        // next launch, boot or app update starts the watch, as they do after
        // any other refused background start.
        try {
            ServiceCompat.startForeground(
                this,
                ONGOING_ID,
                // The trouble line the watch last wrote, not a fresh "Watching
                // the fleet" over an outage that still lasts (review w37-4).
                ongoing(trouble),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
            )
        } catch (_: RuntimeException) {
            stopSelf()
            return START_NOT_STICKY
        }
        // The stored choice, read here and not assumed: a Later tapped after
        // "Notify me" was turned off, or a START_STICKY restart, must not
        // bring the watcher back against it.
        if (!AndroidBackgroundNotifier.isEnabled(this)) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (watching == null) watching = scope.launch { watch() }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Follow the stored credential for as long as the service runs. The
     * process's own [AppContainer] and its session, not a copy read once: a
     * pair, a Forget or a 401 anywhere in the app is seen here at once. The
     * watch for one credential ends when it changes (its stream, polls and
     * all), and the service stops when there is none.
     */
    private suspend fun watch() {
        val container = (application as FleetApplication).container
        val session = container.session
        // Started at boot, or by the system after the process died: nothing
        // has read the store yet.
        if (session.state.value == AuthState.Unknown) {
            try {
                session.restore()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                stopSelf()
                return
            }
        }
        val http = hubHttpClient()
        session.state
            .map { (it as? AuthState.Paired)?.credentials }
            .distinctUntilChanged()
            .collectLatest { credentials ->
                if (credentials == null) {
                    // Forgotten or revoked: this phone no longer sees that
                    // fleet, and its notifications would open another's ids.
                    withdrawAll()
                    stopSelf()
                } else {
                    watchHub(container, http, credentials)
                }
            }
    }

    /** One credential's watch: the stream and the two polls, ended together when it changes. */
    private suspend fun watchHub(container: AppContainer, http: HttpClient, credentials: Credentials) = coroutineScope {
        // What the last run saw, so a session that began waiting while the
        // service was down is still news when it comes back.
        val memory = getSharedPreferences("notifications", MODE_PRIVATE)
        // Another hub's ids are other sessions, runs and missions: what the
        // old one's looks saw, and its notifications, go.
        if (container.prefs.keepSeenForHub(credentials.hub)) {
            memory.edit().remove(SEEN).apply()
            withdrawAll()
        }
        // Every alert this watch posts names its hub, so a tap on one left up
        // after a re-pair cannot open the same id on another hub (review w16-1).
        hub = credentials.hub
        // A previous credential's trouble line is not this one's.
        trouble = null
        val fleet = container.repository(credentials, this)
        fleet.start()
        // The ongoing notice says when the watch cannot do its job — the hub
        // refused this build, or has not answered for a while — rather than
        // claiming to watch all evening (review w16-2).
        launch {
            var downSince: Long? = null
            // Never a line: the first look always writes, so a previous
            // credential's trouble line does not stay up.
            var said: String? = "\u0000"
            fleet.status.collect { status ->
                downSince = if (status is ConnectionStatus.Connected) null else downSince ?: (System.currentTimeMillis() / 1000)
                val line = watchingNotice(status, downSince)
                trouble = line
                if (line != said) {
                    said = line
                    manager(this@NeedsYouService).notify(ONGOING_ID, ongoing(line))
                }
            }
        }
        // Asked again when the stream says a run or a piece of work changed,
        // and on a slow safety tick otherwise: a look every minute was 2,880
        // calls a day for lists that almost never change (perf MB-9).
        val runSignal = Channel<Unit>(Channel.CONFLATED)
        val workSignal = Channel<Unit>(Channel.CONFLATED)
        launch { fleet.routineRunChanges.collect { runSignal.trySend(Unit) } }
        launch { fleet.workChanges.collect { workSignal.trySend(Unit) } }
        launch { watchRoutines(HubClient(http, credentials.hub, credentials.token), container, runSignal) }
        launch { watchMissions(HubClient(http, credentials.hub, credentials.token), container, workSignal) }
        // Quiet hours end at no event of their own: look each minute whether
        // what they held still waits, and say it once (review w11-12).
        launch {
            while (true) {
                delay(QUIET_LOOK_MS)
                val seen = memory.getStringSet(SEEN, null)?.let { decodeSeen(it.toList()) } ?: continue
                // Everyone the summary counted was answered: it comes down (review w05-8).
                if (container.prefs.quietSummaryOver(seen)) manager(this@NeedsYouService).cancel(QUIET_SUMMARY_ID)
                val count = container.prefs.quietSummaryDue(seen) ?: continue
                if (!AppVisibility.foreground) postQuietSummary(count)
            }
        }
        val remembered = memory.getStringSet(SEEN, null)?.let { decodeSeen(it.toList()) }
        needsYouEvents(fleet, remembered) { seen -> memory.edit().putStringSet(SEEN, encodeSeen(seen).toSet()).apply() }
            .collect { event ->
                when (event) {
                    // On screen, the app already shows it: no second word for it.
                    // A kind turned off on This phone is not posted; read
                    // each time, so a switch flipped in the app counts now.
                    is NeedsYouAlert -> if (!AppVisibility.foreground) {
                        val minute = localMinuteOfDay()
                        when {
                            container.prefs.notifyAllows(event.reason, minute) -> {
                                post(event)
                                // Said on its own: not counted in the summary again (review w05-8).
                                container.prefs.unholdForQuiet(event.sessionId)
                            }
                            // Held by quiet hours: said in the summary when they end.
                            container.prefs.heldByQuietHours(event.reason, minute) -> container.prefs.holdForQuiet(event.sessionId)
                        }
                    }
                    // Answered here or elsewhere: it no longer needs saying.
                    is NeedsYouResolved -> withdraw(event.sessionId)
                }
            }
    }

    /**
     * The sessions with a notification up, for the group's summary. Touched
     * from the watch (Default) and from `onStartCommand` (main, Later), so
     * every use holds its lock (review w37-5).
     */
    private val shown = linkedMapOf<Long, String>()

    /** The ongoing notice's trouble line as the watch last wrote it; null while it watches (review w37-4). */
    @Volatile
    private var trouble: String? = null

    /** The hub the current watch is for, carried by every alert's taps ([EXTRA_HUB]). */
    @Volatile
    private var hub: String? = null

    /**
     * Every alert this app has up — sessions, the summary, routines,
     * missions, whichever instance posted them — but not the ongoing notice
     * or another channel's (the update's).
     */
    private fun withdrawAll() {
        synchronized(shown) { shown.clear() }
        withdrawAlerts(this)
    }

    /**
     * Put one alert away. By id, whether or not this instance posted it:
     * [shown] is this instance's memory, and a Later tapped on an alert a
     * previous instance posted (the system restarted the service, or the
     * person turned it off and on) found nothing there and did nothing.
     */
    private fun withdraw(sessionId: Long) {
        synchronized(shown) { shown.remove(sessionId) }
        manager(this).cancel(TAG_SESSION, alertId(sessionId))
        summarize()
    }

    /**
     * One summary over the group — "3 sessions need you" — so ten waiting
     * agents are one heads-up and a list, not ten.
     */
    private fun summarize() = synchronized(shown) {
        val m = manager(this)
        // An alert the person tapped (auto-cancel) or swiped away left
        // without telling [shown]: count only what is still showing.
        val showing = m.activeNotifications.filter { it.tag == TAG_SESSION }.map { it.id }.toSet()
        shown.keys.retainAll { alertId(it) in showing }
        if (shown.size < 2) {
            m.cancel(SUMMARY_ID)
            return@synchronized
        }
        val style = NotificationCompat.InboxStyle()
        shown.values.forEach { style.addLine(it) }
        val n = NotificationCompat.Builder(this, ALERTS)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("${shown.size} sessions need you")
            .setStyle(style)
            .setGroup(GROUP)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
        m.notify(SUMMARY_ID, n)
    }

    /**
     * One "needs you" notification (redesign 14.8): the question, Answer (or
     * Open log, or Open) and Later — never an action that answers. A failure
     * that can be tried again offers Retry in Later's place: an activity
     * intent like the tap, so it brings the app up (unlocked) and the app
     * retries there. The lock screen shows only the session and why until
     * the phone is unlocked.
     */
    private fun post(alert: NeedsYouAlert) {
        // A quiet alert only redraws one that is up: `setOnlyAlertOnce` is silent
        // only then, so one the person dismissed would ring as new (review w58-5).
        if (alert.quiet && manager(this).activeNotifications.none { it.tag == TAG_SESSION && it.id == alertId(alert.sessionId) }) return
        val c = needsYouContent(alert)
        // Its own action: the request code alone is shared with the other
        // kinds' taps (a mission's, the update notice's), and extras do not
        // tell two PendingIntents apart (review w16-4).
        val open = Intent(this, MainActivity::class.java)
            .setAction(ACTION_OPEN_SESSION)
            .putExtra(EXTRA_SESSION_ID, alert.sessionId)
            .putExtra(EXTRA_HUB, hub)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val tap = PendingIntent.getActivity(
            this,
            alert.sessionId.toInt(),
            open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Its own action, so the system keeps it apart from the tap's intent
        // (extras alone do not make two PendingIntents different).
        val retry = PendingIntent.getActivity(
            this,
            alert.sessionId.toInt(),
            // Only this install knows the token: the launcher activity is
            // exported, so the action alone proves nothing (review w37-2).
            Intent(open).setAction(ACTION_RETRY).putExtra(EXTRA_TAP_TOKEN, tapToken(this)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val later = PendingIntent.getForegroundService(
            this,
            alert.sessionId.toInt(),
            Intent(this, NeedsYouService::class.java).setAction(ACTION_LATER).putExtra(EXTRA_SESSION_ID, alert.sessionId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val locked = NotificationCompat.Builder(this, ALERTS)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(c.publicTitle)
            .setContentText(c.publicBody)
            .build()
        val builder = NotificationCompat.Builder(this, ALERTS)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(c.title)
            .setContentText(alert.question ?: alert.text)
            // The question first, then why and where, then what it is doing:
            // the question is half of whether to pick the phone up.
            .setStyle(NotificationCompat.BigTextStyle().bigText(c.body))
            .setGroup(GROUP)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            // The question arriving a moment after the status updates the
            // notification already up; it does not ring a second time.
            .setOnlyAlertOnce(alert.quiet)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(locked)
        for (action in c.actions) {
            val intent = when (action.kind) {
                NotifyActionKind.Open -> tap
                NotifyActionKind.Later -> later
                NotifyActionKind.Retry -> retry
            }
            button(builder, action, intent)
        }
        val n = builder.build()
        // One per session: a session that needs you again replaces its own.
        manager(this).notify(TAG_SESSION, alertId(alert.sessionId), n)
        synchronized(shown) { shown[alert.sessionId] = "${c.title} — ${alert.text}" }
        summarize()
    }

    /**
     * Quiet hours ended with [count] held sessions still waiting (review
     * w11-12): one notification of its own that opens the app.
     */
    private fun postQuietSummary(count: Int) {
        val n = NotificationCompat.Builder(this, ALERTS)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(quietSummaryTitle(count))
            .setContentText(QUIET_SUMMARY_TEXT)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
        manager(this).notify(QUIET_SUMMARY_ID, n)
    }

    /**
     * The matrix's Routine failed row (review r19, R19-5): the hub's event
     * stream signals a changed run (`run:changed`) but not which, so ask
     * `routines { failing }` on that signal, or every [ROUTINE_POLL_MS]. What it saw is kept on the phone
     * ([RoutineFailedWatch]), so a run that failed while the service was down
     * is news when it comes back; only the first look ever is the baseline. A
     * hub that answers with an error (an older hub, a token without routines)
     * is asked again less often.
     */
    private suspend fun watchRoutines(client: HubClient, container: AppContainer, changed: Channel<Unit>) {
        val watch = RoutineFailedWatch(container.prefs)
        while (true) {
            val failing = try {
                client.failingRoutines()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (failing != null) {
                val alerts = watch.look(failing)
                // A run that stopped failing takes its notification down (reviews w58-4, w85-3).
                for (id in watch.resolved) manager(this).cancel(TAG_ROUTINE, ROUTINE_BASE + (id % 100_000).toInt())
                if (!AppVisibility.foreground && container.prefs.notifyAllows(ROUTINE_FAILED_REASON)) alerts.forEach(::postRoutine)
            }
            if (failing != null) waitForChange(changed) else delay(ROUTINE_RETRY_MS)
        }
    }

    /**
     * Until the stream signals a change, or [ROUTINE_POLL_MS] at most (a hub
     * older than the `run` frames sends none); then a short pause, so a burst
     * of frames is one look.
     */
    private suspend fun waitForChange(changed: Channel<Unit>) {
        if (withTimeoutOrNull(ROUTINE_POLL_MS) { changed.receive() } != null) {
            delay(ROUTINE_SETTLE_MS)
            changed.tryReceive()
        }
    }

    /**
     * A mission that waits on a person (gap plan G5.7): the event stream
     * signals changed work but not which, so ask `work { missions }` on that
     * signal or every [ROUTINE_POLL_MS], as for routines, and kept on the phone as they are
     * ([MissionWaitWatch]); a hub that answers with an error (no missions, a
     * token without work) is asked again less often.
     */
    private suspend fun watchMissions(client: HubClient, container: AppContainer, changed: Channel<Unit>) {
        val watch = MissionWaitWatch(container.prefs)
        while (true) {
            val missions = try {
                client.workMissions(waiting = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (missions != null) {
                val (alerts, resolved) = watch.look(missions)
                // A wait that ended takes its notification down (review w21-3),
                // whichever instance of the service posted it.
                for (id in resolved) manager(this).cancel(TAG_MISSION, MISSION_BASE + (id % 100_000).toInt())
                if (!AppVisibility.foreground && container.prefs.notifyAllows(MISSION_WAITING_REASON)) alerts.forEach(::postMission)
            }
            if (missions != null) waitForChange(changed) else delay(ROUTINE_RETRY_MS)
        }
    }

    /**
     * One "a mission waits for you" notification: the tap and its one button
     * (Review grant, for a grant) open the app on that mission, its grant card
     * first, where it is answered (MobileControl).
     */
    private fun postMission(alert: MissionWaitAlert) {
        val open = PendingIntent.getActivity(
            this,
            MISSION_BASE + (alert.missionId % 100_000).toInt(),
            Intent(this, MainActivity::class.java)
                .setAction(ACTION_OPEN_MISSION)
                .putExtra(EXTRA_MISSION_ID, alert.missionId)
                .putExtra(EXTRA_HUB, hub)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, ALERTS)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(alert.title)
            .setContentText(alert.text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        for (action in missionWaitActions(alert)) button(builder, action, open)
        manager(this).notify(TAG_MISSION, MISSION_BASE + (alert.missionId % 100_000).toInt(), builder.build())
    }

    /** The one place a notification gets a button; every button comes from the shared action lists. */
    private fun button(builder: NotificationCompat.Builder, action: NotifyAction, intent: PendingIntent) {
        builder.addAction(0, action.label, intent)
    }

    /**
     * One "a routine run failed" notification; a tap opens that routine in
     * Automation, its runs and why it failed (review w16-4), under a request
     * code and action of its own so it never resolves to another tap.
     */
    private fun postRoutine(alert: RoutineFailedAlert) {
        val open = PendingIntent.getActivity(
            this,
            ROUTINE_BASE + (alert.runId % 100_000).toInt(),
            Intent(this, MainActivity::class.java)
                .setAction(ACTION_OPEN_ROUTINE)
                .putExtra(EXTRA_ROUTINE_ID, alert.routineId)
                .putExtra(EXTRA_HUB, hub)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(this, ALERTS)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(alert.title)
            .setContentText(alert.text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
        manager(this).notify(TAG_ROUTINE, ROUTINE_BASE + (alert.runId % 100_000).toInt(), n)
    }

    private fun alertId(sessionId: Long) = ALERT_BASE + (sessionId % 100_000).toInt()

    /** The ongoing notice; [trouble] is why the watch is not watching right now ([watchingNotice]). */
    private fun ongoing(trouble: String? = null): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, WATCHING)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(if (trouble == null) "Watching the fleet" else "Not watching the fleet")
            .setContentText(trouble ?: "You will be told when a session needs you. Turn it off in Settings.")
            .setStyle(trouble?.let { NotificationCompat.BigTextStyle().bigText(it) })
            .setContentIntent(open)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    companion object {
        const val EXTRA_SESSION_ID = "dev.claudefleet.mobile.SESSION_ID"
        /** The hub an alert was posted for (review w16-1). */
        const val EXTRA_HUB = "dev.claudefleet.mobile.HUB"
        /** A session alert's tap; each kind has its own action, so their PendingIntents never resolve to one (review w16-4). */
        const val ACTION_OPEN_SESSION = "dev.claudefleet.mobile.NEEDS_YOU_OPEN_SESSION"
        /** A mission alert's tap. */
        const val ACTION_OPEN_MISSION = "dev.claudefleet.mobile.NEEDS_YOU_OPEN_MISSION"
        /** The mission a mission's notification opens. */
        const val EXTRA_MISSION_ID = "dev.claudefleet.mobile.MISSION_ID"
        /** A failed routine's alert tap (review w16-4). */
        const val ACTION_OPEN_ROUTINE = "dev.claudefleet.mobile.NEEDS_YOU_OPEN_ROUTINE"
        /** The routine a failed routine's notification opens. */
        const val EXTRA_ROUTINE_ID = "dev.claudefleet.mobile.ROUTINE_ID"
        /** A failure notification's Retry: open the session and retry it in the app. */
        const val ACTION_RETRY = "dev.claudefleet.mobile.NEEDS_YOU_RETRY"
        /** What proves a Retry came from this app's own notification (review w37-2). */
        const val EXTRA_TAP_TOKEN = "dev.claudefleet.mobile.TAP_TOKEN"

        /**
         * This install's tap token: random, made once, kept in app-private
         * preferences. A PendingIntent cannot be forged, but an explicit
         * intent to the exported launcher activity can carry the same action
         * and session id; it cannot carry this.
         */
        fun tapToken(context: Context): String {
            val prefs = context.getSharedPreferences("notifications", Context.MODE_PRIVATE)
            prefs.getString(TAP_TOKEN, null)?.let { return it }
            val bytes = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
            val token = bytes.joinToString("") { "%02x".format(it) }
            prefs.edit().putString(TAP_TOKEN, token).apply()
            return token
        }

        /** Whether [intent] carries this install's token. */
        fun isOwnTap(context: Context, intent: Intent): Boolean {
            val given = intent.getStringExtra(EXTRA_TAP_TOKEN) ?: return false
            return java.security.MessageDigest.isEqual(given.toByteArray(), tapToken(context).toByteArray())
        }

        private const val TAP_TOKEN = "tap_token"

        /** The service's own intent for a notification's Later. */
        const val ACTION_LATER = "dev.claudefleet.mobile.NEEDS_YOU_LATER"
        private const val WATCHING = "watching"
        /** The alerts' channel, which a person can silence in Android settings ([AndroidBackgroundNotifier.refreshNote]). */
        internal const val ALERTS = "needs_you"
        private const val ONGOING_ID = 1
        private const val ALERT_BASE = 1_000
        private const val SUMMARY_ID = 2
        private const val QUIET_SUMMARY_ID = 3
        private const val QUIET_LOOK_MS = 60_000L
        private const val ROUTINE_BASE = 200_000
        private const val MISSION_BASE = 300_000
        /** The safety tick behind the stream's `run` and `work` signals. */
        private const val ROUTINE_POLL_MS = 5 * 60_000L
        private const val ROUTINE_SETTLE_MS = 2_000L
        private const val ROUTINE_RETRY_MS = 5 * 60_000L
        private const val GROUP = "needs_you"
        private const val SEEN = "seen"

        /**
         * Each kind's notifications under a tag of its own, so a session's id
         * never lands on a mission's, a routine's or the update notice's
         * (`UpdateNotices.ID`) (review w16-4).
         */
        private const val TAG_SESSION = "session"
        private const val TAG_MISSION = "mission"
        private const val TAG_ROUTINE = "routine"

        /**
         * Every alert this app has up — sessions, the summary, routines,
         * missions, whichever instance posted them — but not the ongoing
         * notice or another channel's (the update's). From the service, and
         * from the notifier when "Notify me" goes off or the pairing goes,
         * with no service running (review w16-1).
         */
        fun withdrawAlerts(context: Context) {
            val m = manager(context)
            m.activeNotifications.filter { it.notification.channelId == ALERTS }.forEach { m.cancel(it.tag, it.id) }
        }

        private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

        /** The two channels: the quiet ongoing one, and the one that interrupts. */
        fun channels(context: Context) {
            val m = manager(context)
            m.createNotificationChannel(
                NotificationChannel(WATCHING, "Watching the fleet", NotificationManager.IMPORTANCE_MIN).apply {
                    description = "The ongoing notice while the app keeps a connection to the hub open."
                },
            )
            m.createNotificationChannel(
                NotificationChannel(ALERTS, "A session needs you", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "A session is waiting for you, stuck, failed or needs a decision."
                },
            )
        }
    }
}

/** Whether the app is on screen — set by [MainActivity]; the service says nothing while it is. */
object AppVisibility {
    @Volatile
    var foreground: Boolean = false
}

/**
 * [BackgroundNotifier] on Android: the person's choice, kept on the device,
 * and the [NeedsYouService] started or stopped to match it.
 */
class AndroidBackgroundNotifier(private val context: Context) : BackgroundNotifier {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY, false))

    override val supported: Boolean = true
    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _note = MutableStateFlow<String?>(null)

    /**
     * Said under the switch when Android keeps the alerts from the person:
     * the app's notifications turned off, or the alerts' channel silenced,
     * after the switch went on (review w16-3). Read again whenever Settings
     * comes back on screen.
     */
    override val note: StateFlow<String?> = _note.asStateFlow()

    override fun refreshNote() {
        val appOn = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val channel = context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(NeedsYouService.ALERTS)
        _note.value = androidNotificationsNote(appOn, channel?.importance != NotificationManager.IMPORTANCE_NONE)
    }

    override fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean(KEY, on).apply()
        _enabled.value = on
        apply()
        // Stopping the service leaves its alerts up, and a later re-pair
        // would read their ids as the new hub's (review w16-1).
        if (!on) NeedsYouService.withdrawAlerts(context)
    }

    override fun withdrawAll() {
        NeedsYouService.withdrawAlerts(context)
    }

    /** Start the service if it is wanted, stop it if not — at launch, and after every change. */
    fun apply() {
        val intent = Intent(context, NeedsYouService::class.java)
        if (_enabled.value) context.startForegroundService(intent) else context.stopService(intent)
    }

    companion object {
        private const val PREFS = "notifications"
        private const val KEY = "needs_you"

        /** The stored choice, for the service to check before it watches. */
        fun isEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    }
}

/**
 * After the phone starts: Android starts nothing of this app's by itself, so
 * "Notify me" stayed silent until the app was next opened. A `specialUse`
 * foreground service may be started from BOOT_COMPLETED (Android 15 bars
 * only dataSync, camera, mediaPlayback, phoneCall, mediaProjection and
 * microphone), and the broadcast comes after the first unlock, when the
 * stored credential can be read. The service checks the credential itself.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!AndroidBackgroundNotifier.isEnabled(context)) return
        try {
            (context.applicationContext as FleetApplication).notifier.apply()
        } catch (e: RuntimeException) {
            // The system refused to start the service from here; the next
            // launch starts it.
        }
    }
}
