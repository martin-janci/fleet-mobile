package dev.claudefleet.mobile.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * What the Android host does across a recreation, a killed process, a
 * notification action and the app going to the background (review R09).
 *
 * Source scans, because every one of these lives in a host file no JVM test
 * runs, and each was found by reading rather than by a failing test: a
 * container built per activity, a notification intent replayed on every
 * `onCreate`, a Later that did nothing, and two polls that went on from a
 * phone in a pocket.
 */
class AppLifecycleTest {
    private val manifest by lazy { Repo.file("androidApp/src/main/AndroidManifest.xml").readText() }
    private val activity by lazy {
        Repo.file("androidApp/src/main/kotlin/dev/claudefleet/mobile/android/MainActivity.kt").readText()
    }
    private val application by lazy {
        Repo.file("androidApp/src/main/kotlin/dev/claudefleet/mobile/android/FleetApplication.kt").readText()
    }
    private val service by lazy {
        Repo.file("androidApp/src/main/kotlin/dev/claudefleet/mobile/android/NeedsYouService.kt").readText()
    }
    private val app by lazy { Repo.file("shared/src/commonMain/kotlin/dev/claudefleet/mobile/App.kt").readText() }
    private val terminals by lazy { Repo.file("shared/src/commonMain/kotlin/dev/claudefleet/mobile/ui/Terminals.kt").readText() }
    private val sessionScreen by lazy { Repo.file("shared/src/commonMain/kotlin/dev/claudefleet/mobile/ui/SessionScreen.kt").readText() }
    private val bars by lazy {
        Repo.file("shared/src/androidMain/kotlin/dev/claudefleet/mobile/ui/SystemBars.android.kt").readText()
    }

    /** Split screen, a fold, a font or display size, a language: none recreates the activity. */
    @Test
    fun the_activity_handles_every_configuration_change_compose_reads_itself() {
        val declared = Regex("""android:configChanges="([^"]+)"""").find(manifest)?.groupValues?.get(1)
            ?: fail("MainActivity declares no configChanges")
        val handled = declared.split('|').toSet()
        val needed = setOf(
            "orientation", "screenSize", "smallestScreenSize", "screenLayout", "density", "fontScale",
            "locale", "layoutDirection", "keyboard", "keyboardHidden", "navigation", "uiMode",
        )
        assertEquals(emptySet(), needed - handled, "configChanges is missing these; each one recreates the activity")
    }

    /** One container per process, as on iOS: a recreated activity picks the same one back up. */
    @Test
    fun the_container_belongs_to_the_process_not_the_activity() {
        assertTrue("""android:name=".FleetApplication"""" in manifest, "the Application subclass is not registered")
        assertTrue("class FleetApplication : Application()" in application)
        assertTrue("AppContainer(" in application, "FleetApplication builds the container")
        assertTrue("AppContainer(" !in activity, "MainActivity must not build its own AppContainer")
        assertTrue("HttpClient(" !in activity, "a client per activity is leaked on every recreation")
    }

    /** Drafts are written through the container's prefs, so a killed process keeps them. */
    @Test
    fun drafts_are_kept_in_the_prefs() {
        assertTrue("val drafts: DraftMemory = DraftMemory(prefs)" in app)
    }

    /** A recreation or a return from Recents does not open the last notification's session again. */
    @Test
    fun the_launch_intent_is_delivered_only_on_a_fresh_launch_and_only_once() {
        assertTrue("savedInstanceState == null" in activity, "onCreate must not re-deliver after a recreation")
        assertTrue("FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY" in activity, "nor on a return from Recents")
        assertTrue(Regex("""if \(fresh\) deliver\(intent\)""").containsMatchIn(activity))
        val deliver = activity.substringAfter("private fun deliver(", "").substringBefore("override fun")
        assertTrue("setIntent(consumed(intent))" in deliver, "a delivered intent must be marked spent")
        assertTrue("EXTRA_DELIVERED, false)) return" in deliver, "a spent intent must not be delivered again")
        assertTrue("removeExtra(NeedsYouService.EXTRA_SESSION_ID)" in activity)
    }

    /** Later cancels by id, whichever instance of the service posted the alert. */
    @Test
    fun later_withdraws_the_alert_unconditionally() {
        val withdraw = service.substringAfter("private fun withdraw(", "").substringBefore("\n    }")
        assertTrue("cancel(TAG_SESSION, alertId(sessionId))" in withdraw)
        assertTrue("return" !in withdraw, "withdraw must not return early on the in-memory map")
    }

    /** A Later or a sticky restart with "Notify me" off stops, rather than watching again. */
    @Test
    fun the_service_checks_the_stored_choice_before_it_watches() {
        val start = service.substringAfter("override fun onStartCommand(", "").substringBefore("override fun onDestroy")
        val check = start.indexOf("AndroidBackgroundNotifier.isEnabled(this)")
        val watch = start.indexOf("scope.launch { watch() }")
        assertTrue(check in 0 until watch, "the stored setting must be read before the watcher starts")
        assertTrue("START_NOT_STICKY" in start && "stopSelf()" in start)
    }

    /**
     * The watcher follows the app's own credential rather than a copy read
     * once: a re-pair restarts it, a Forget or a revoke stops it, and its own
     * 401 goes through the app's session, which clears only the credential
     * that was refused.
     */
    @Test
    fun the_service_follows_the_stored_credential() {
        assertTrue("AppContainer(" !in service, "a second container reads the credential once and never again")
        val watch = service.substringAfter("private suspend fun watch()", "").substringBefore("private suspend fun watchHub(")
        assertTrue("(application as FleetApplication).container" in watch)
        assertTrue(Regex("""session\.state\s*\.map \{[^}]*Paired[^}]*\}\s*\.distinctUntilChanged\(\)\s*\.collectLatest""").containsMatchIn(watch))
        val none = watch.substringAfter("if (credentials == null) {", "").substringBefore("} else {")
        assertTrue("withdrawAll()" in none && "stopSelf()" in none, "no credential: its alerts come down and the service stops")
        assertTrue("watchHub(container, http, credentials)" in watch)
        // The stream and both polls live in the credential's scope, so a change ends all three.
        val hub = service.substringAfter("private suspend fun watchHub(", "").substringBefore("\n    }\n")
        assertTrue("= coroutineScope {" in hub)
        assertTrue("container.repository(credentials, this)" in hub)
        assertTrue("scope.launch" !in hub, "a poll launched in the service's scope outlives its credential")
        assertTrue("onRevoked = { session.revoke(refused = credentials) }" in app)
        // A pair after a revoke or a Forget, which stopped the service, starts it again.
        val pair = application.substringAfter("private fun notifyAfterEveryPair(", "").substringBefore("\n    }\n")
        assertTrue(".also(::notifyAfterEveryPair)" in application)
        assertTrue(Regex("""\.filterNotNull\(\)\s*\.collect \{\s*try \{\s*notifier\.apply\(\)""").containsMatchIn(pair))
    }

    /** Another hub's ids name other sessions: its seen sets and its alerts go when the hub changes. */
    @Test
    fun a_new_hub_starts_the_watch_with_nothing_seen() {
        val hub = service.substringAfter("private suspend fun watchHub(", "").substringBefore("\n    }\n")
        val forget = hub.substringAfter("if (container.prefs.keepSeenForHub(credentials.hub)) {", "").substringBefore("}")
        assertTrue("memory.edit().remove(SEEN).apply()" in forget && "withdrawAll()" in forget)
        assertTrue(hub.indexOf("keepSeenForHub") in 0 until hub.indexOf("memory.getStringSet(SEEN"), "cleared before it is read")
        val all = service.substringAfter("fun withdrawAlerts(context: Context)", "").substringBefore("\n        }")
        assertTrue("channelId == ALERTS" in all, "only the alerts' channel: not the ongoing notice, not the update's")
        assertTrue("m.cancel(it.tag, it.id)" in all, "a tagged alert is cancelled under its tag")
    }

    /** Failed runs and mission waits are remembered across a restart of the service, as the sessions are. */
    @Test
    fun the_routine_and_mission_polls_keep_what_they_saw() {
        val routines = service.substringAfter("private suspend fun watchRoutines(", "").substringBefore("\n    }\n")
        val missions = service.substringAfter("private suspend fun watchMissions(", "").substringBefore("\n    }\n")
        assertTrue("RoutineFailedWatch(container.prefs)" in routines)
        assertTrue("MissionWaitWatch(container.prefs)" in missions)
        assertTrue("var seen" !in routines && "var seen" !in missions, "a seen set in memory is the baseline again after every restart")
        assertTrue("for (id in resolved) manager(this).cancel(TAG_MISSION, MISSION_BASE" in missions)
    }

    /** After a reboot, "Notify me" comes back without the app being opened. */
    @Test
    fun the_watch_starts_again_after_the_phone_restarts() {
        val receiver = Regex("""<receiver\s+android:name="\.BootReceiver"[\s\S]*?</receiver>""").find(manifest)?.value
            ?: fail("no BootReceiver in the manifest")
        assertTrue("android.intent.action.BOOT_COMPLETED" in receiver)
        assertTrue("""android:exported="false"""" in receiver)
        val boot = service.substringAfter("class BootReceiver : BroadcastReceiver()", "")
        assertTrue("intent.action != Intent.ACTION_BOOT_COMPLETED) return" in boot)
        assertTrue("AndroidBackgroundNotifier.isEnabled(context)) return" in boot)
        assertTrue(Regex("""try \{\s*\(context\.applicationContext as FleetApplication\)\.notifier\.apply\(\)\s*\} catch \(e: RuntimeException\)""").containsMatchIn(boot))
    }

    /** The two polls stop when the app leaves the screen, and resume when it comes back. */
    @Test
    fun the_terminals_and_control_polls_are_bound_to_the_lifecycle() {
        val pane = terminals.substringAfter("fun TerminalsPane(", "").substringBefore("Column(")
        assertTrue(Regex("""LifecycleStartEffect\([^)]*\)\s*\{\s*handlers\.onShow\(\)""").containsMatchIn(pane))
        assertTrue("DisposableEffect" !in pane)
        assertTrue(Regex("""LifecycleStartEffect\(control\)\s*\{\s*control\.attach\(\)""").containsMatchIn(app))
        assertTrue("DisposableEffect(control)" !in app)
    }

    /** The bar icons follow the app's theme. */
    @Test
    fun the_status_bar_follows_the_app_theme() {
        assertTrue("SystemBarsAppearance(dark = dark)" in app)
        assertTrue("isAppearanceLightStatusBars = !dark" in bars)
        assertTrue("isAppearanceLightNavigationBars = !dark" in bars)
    }

    /** The group summary counts the alerts still showing, not every one posted (r09 F11). */
    @Test
    fun the_summary_counts_only_the_alerts_still_showing() {
        val summarize = service.substringAfter("private fun summarize(", "").substringBefore("\n    }")
        val prune = summarize.indexOf("activeNotifications")
        val count = summarize.indexOf("shown.size < 2")
        assertTrue(prune in 0 until count, "the summary must prune tapped alerts before it counts")
        assertTrue("retainAll" in summarize)
    }

    /** A tap parked while unpaired is dropped by the next pair: its id names a session of the old pairing (r09 F7). */
    @Test
    fun a_new_pair_forgets_a_parked_notification_tap() {
        // Read from the session's `justPaired` in the Paired branch, not
        // reported by the Pair screen, which has left by then (review w41-1).
        val pair = app.substringAfter("LaunchedEffect(paired != null) {", "").substringBefore("}")
        assertTrue("container.dropOpenRequests()" in pair)
        assertTrue("fleetCheck = true" in pair)
        assertTrue("container.session.justPaired.collectAsState()" in app.substringAfter("is AuthState.Paired -> {").substringBefore("PairedScreen("))
        val drop = app.substringAfter("fun dropOpenRequests()", "").substringBefore("\n    }")
        assertTrue("_openSession.value = null" in drop && "_questionFocus.value = null" in drop)
    }

    /** Before the stream's first list, a missing row reads as loading, not gone (r09 F9). */
    @Test
    fun a_cold_start_does_not_call_the_session_gone() {
        assertTrue("state.session == null && !state.streaming -> \"Reading the fleet…\"" in sessionScreen)
        assertTrue("if (state.streaming) \"This session is gone.\" else \"Reading the fleet…\"" in sessionScreen)
    }

    /**
     * Quiet hours end at no event (review w11-12): the service holds what they
     * held back and looks each minute whether to say it in one summary.
     */
    @Test
    fun the_service_holds_quiet_alerts_and_sums_them_up_after() {
        val collect = service.substringAfter("is NeedsYouAlert ->", "").substringBefore("is NeedsYouResolved")
        assertTrue("heldByQuietHours(event.reason, minute) -> container.prefs.holdForQuiet(event.sessionId)" in collect)
        assertTrue("container.prefs.quietSummaryDue(seen)" in service && "postQuietSummary(count)" in service)
    }

    /**
     * A notification left up from an earlier pairing must not open, or
     * retry, the same id on another hub (review w16-1): every tap carries its
     * hub, the activity hands it on, and turning "Notify me" off or losing
     * the pairing takes the alerts down even with no service running.
     */
    @Test
    fun every_alert_tap_names_its_hub_and_the_alerts_go_with_the_pairing() {
        val post = service.substringAfter("private fun post(alert: NeedsYouAlert)", "").substringBefore("\n    }\n")
        assertTrue(".putExtra(EXTRA_HUB, hub)" in post)
        val mission = service.substringAfter("private fun postMission(", "").substringBefore("\n    }\n")
        assertTrue(".putExtra(EXTRA_HUB, hub)" in mission)
        val deliver = activity.substringAfter("private fun deliver(", "").substringBefore("override fun")
        assertTrue("getStringExtra(NeedsYouService.EXTRA_HUB)" in deliver)
        assertTrue("container.onOpenSession(id, hub)" in deliver && "container.onRetrySession(id, hub)" in deliver)
        assertTrue("container.onOpenMission(it, hub)" in deliver)
        val notifier = service.substringAfter("class AndroidBackgroundNotifier(", "").substringBefore("companion object")
        assertTrue("if (!on) NeedsYouService.withdrawAlerts(context)" in notifier)
        assertTrue("override fun withdrawAll()" in notifier)
        val unpaired = app.substringAfter("AuthState.Unpaired -> {", "").substringBefore("FirstRun.Welcome ->")
        assertTrue("container.notifier.withdrawAll()" in unpaired)
    }

    /**
     * Each kind's notification under a tag of its own and each tap under an
     * action of its own: a session's id never replaces the update notice or
     * a mission's, and its tap never resolves to theirs (review w16-4).
     */
    @Test
    fun the_kinds_never_share_a_notification_or_a_tap() {
        assertTrue("notify(TAG_SESSION, alertId(alert.sessionId), n)" in service)
        assertTrue("notify(TAG_MISSION, MISSION_BASE" in service)
        assertTrue("notify(TAG_ROUTINE, ROUTINE_BASE" in service)
        assertTrue(".setAction(ACTION_OPEN_SESSION)" in service && ".setAction(ACTION_OPEN_MISSION)" in service)
        // A failed routine's tap opens that routine, for its hub (review w16-4).
        val routine = service.substringAfter("private fun postRoutine(", "").substringBefore("\n    }\n")
        assertTrue(".setAction(ACTION_OPEN_ROUTINE)" in routine && ".putExtra(EXTRA_ROUTINE_ID, alert.routineId)" in routine)
        assertTrue(".putExtra(EXTRA_HUB, hub)" in routine)
        val deliver = activity.substringAfter("private fun deliver(", "").substringBefore("override fun")
        assertTrue("container.onOpenRoutine(it, hub)" in deliver)
    }

    /**
     * Reviews w36-1, w37-1..5, held by the source since no device runs here:
     * the fleet is not composed under the lock (a sheet is a window above
     * it), the scanner unbinds the camera when it leaves, a Retry needs this
     * install's token, a refused `startForeground` does not crash the
     * restart, the ongoing notice keeps its trouble line, and `shown` is
     * touched under its lock only.
     */
    @Test
    fun the_lock_the_camera_and_the_service_hold_their_fixes() {
        val paired = app.substringAfter("val locked = lockShown(lockOn, unlocked, gate.available)", "").substringBefore("@Composable")
        assertTrue(Regex("""if \(locked\) \{\s+PhoneLockScreen\(gate, onUnlocked = container\.phone::unlock\)\s+\} else \{\s+FleetRoute\(""").containsMatchIn(paired))
        val before = app.substringBefore("val locked = lockShown(lockOn, unlocked, gate.available)").takeLast(1_500)
        assertTrue("FleetRoute(" !in before, "the fleet composed before the lock decides would sit under it")

        val scanner = Repo.file("shared/src/androidMain/kotlin/dev/claudefleet/mobile/ui/scan/QrScanner.android.kt").readText()
        assertTrue(Regex("""onDispose \{\s+val future = ProcessCameraProvider\.getInstance\(context\)\s+future\.addListener\(\{ runCatching \{ future\.get\(\)\.unbindAll\(\) \} \}""").containsMatchIn(scanner))

        val deliver = activity.substringAfter("private fun deliver(", "").substringBefore("override fun")
        assertTrue("intent.action == NeedsYouService.ACTION_RETRY && NeedsYouService.isOwnTap(this, intent)" in deliver)
        assertTrue("setAction(ACTION_RETRY).putExtra(EXTRA_TAP_TOKEN, tapToken(this))" in service)

        val start = service.substringAfter("override fun onStartCommand(", "").substringBefore("override fun onDestroy")
        assertTrue(Regex("""try \{\s+ServiceCompat\.startForeground\(""").containsMatchIn(start))
        assertTrue("catch (_: RuntimeException)" in start && "return START_NOT_STICKY" in start)
        assertTrue("ongoing(trouble)" in start)

        val uses = service.lines().filter { Regex("""\bshown\b""").containsMatchIn(it) && "private val shown" !in it && !it.trim().startsWith("*") && !it.trim().startsWith("//") }
        val summarize = service.substringAfter("private fun summarize() = synchronized(shown) {", "").substringBefore("\n    }\n")
        assertTrue(summarize.isNotEmpty())
        for (line in uses) assertTrue("synchronized(shown)" in line || line in summarize, "outside the lock: $line")
    }
}
