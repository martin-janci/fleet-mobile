package dev.claudefleet.mobile.android

import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import dev.claudefleet.mobile.App
import dev.claudefleet.mobile.AppContainer
import dev.claudefleet.mobile.data.NetworkSignal

/**
 * Thin Android host: all UI lives in `:shared`.
 *
 * The two things the shared code cannot build for itself — the secure store,
 * which needs a `Context`, and the Ktor engine, which is per-platform — are
 * constructed once per process, in [FleetApplication].
 *
 * It asks for nothing. The camera permission belongs to the scanner and is
 * requested when the scanner opens; an activity that asked for it here would be
 * asking every time the app started, including for the people who never scan
 * anything.
 */
class MainActivity : ComponentActivity() {
    /** The process's container, not the activity's: see [FleetApplication]. */
    private val container: AppContainer get() = (application as FleetApplication).container

    private val notifier: AndroidBackgroundNotifier get() = (application as FleetApplication).notifier

    /**
     * A `claudefleet:` URL, from a cold start or from an already-running app.
     *
     * Both are needed and they are different callbacks: `am start` on a dead
     * process delivers the URL to `onCreate`'s intent, and on a live one to
     * `onNewIntent`. Handling only the first works right up until somebody
     * pairs a second time.
     *
     * Delivered once. The activity's own intent is marked delivered (and loses
     * its session id) afterwards, because `getIntent()` is what a later look
     * at it reads, and an intent still carrying them re-opened that old
     * session (or refilled the Pair screen with a spent code) on top of
     * wherever the person had gone since. The URL itself stays on the intent,
     * marked: `PairLinkRoutingTest` reads it to see that a link arrived.
     */
    private fun deliver(intent: Intent?) {
        if (intent == null || intent.getBooleanExtra(EXTRA_DELIVERED, false)) return
        // A tapped "needs you" notification: open that session; its Retry
        // opens it and retries there; a mission's opens that mission.
        // The hub it was posted for: one left up from an earlier pairing must
        // not open the same id on another hub (review w16-1).
        val hub = intent.getStringExtra(NeedsYouService.EXTRA_HUB)
        intent.getLongExtra(NeedsYouService.EXTRA_SESSION_ID, -1L).takeIf { it >= 0 }?.let { id ->
            // Retry sends a prompt: only for this app's own notification. Any
            // app can start this exported activity with the same action and
            // id; without the token that is a plain open (review w37-2).
            val retry = intent.action == NeedsYouService.ACTION_RETRY && NeedsYouService.isOwnTap(this, intent)
            if (retry) container.onRetrySession(id, hub) else container.onOpenSession(id, hub)
        }
        intent.getLongExtra(NeedsYouService.EXTRA_MISSION_ID, -1L).takeIf { it >= 0 }?.let { container.onOpenMission(it, hub) }
        intent.getLongExtra(NeedsYouService.EXTRA_ROUTINE_ID, -1L).takeIf { it >= 0 }?.let { container.onOpenRoutine(it, hub) }
        intent.takeIf { it.action == Intent.ACTION_VIEW }?.data?.let {
            // A browser adds BROWSABLE to every intent it fires: such a link is
            // only accepted as the answer to this phone's own sign-in.
            container.onPairLink(it.toString(), fromBrowser = intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        }
        setIntent(consumed(intent))
    }

    /** [intent] with what [deliver] reads spent, so it cannot be delivered twice. */
    private fun consumed(intent: Intent): Intent = Intent(intent).apply {
        removeExtra(NeedsYouService.EXTRA_SESSION_ID)
        removeExtra(NeedsYouService.EXTRA_TAP_TOKEN)
        removeExtra(NeedsYouService.EXTRA_MISSION_ID)
        removeExtra(NeedsYouService.EXTRA_ROUTINE_ID)
        putExtra(EXTRA_DELIVERED, true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        deliver(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Android 15 draws an app targeting SDK 35 edge to edge whether or not
        // it asked to be, so asking makes the layout the same on every release
        // the app supports rather than changing shape at API 35. The insets are
        // then applied once, in `App`.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Started again at every launch while the person has it on: the
        // system may have stopped it, or the phone restarted.
        notifier.apply()
        // Only a fresh launch carries news. A recreation (savedInstanceState)
        // or a return from Recents (LAUNCHED_FROM_HISTORY) hands back the
        // intent the task started with, which was delivered long ago.
        val fresh = savedInstanceState == null &&
            (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0
        if (fresh) deliver(intent)
        setContent {
            // With This phone's lock on, Recents shows no thumbnail of the
            // last screen (review 12-08 w11-2); screenshots stay allowed on 33+.
            val lockOn by container.phone.lock.collectAsState()
            LaunchedEffect(lockOn) { hideFromRecents(lockOn) }
            App(container)
        }
    }

    private fun hideFromRecents(on: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(!on)
        } else if (on) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /**
     * The network coming back reconnects the hub's stream at once
     * ([NetworkSignal]) rather than after the backoff's sleep. Registered
     * only while the app is in front, which is when the stream runs.
     */
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            NetworkSignal.networkAvailable()
        }
    }

    override fun onStart() {
        super.onStart()
        AppVisibility.foreground = true
        runCatching { getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(network) }
    }

    override fun onStop() {
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(network) }
        AppVisibility.foreground = false
        super.onStop()
    }

    private companion object {
        /** Set on the activity's intent once [deliver] has handed it over. */
        const val EXTRA_DELIVERED = "dev.claudefleet.mobile.DELIVERED"
    }
}
