package dev.claudefleet.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.launch
import dev.claudefleet.mobile.model.Page
import dev.claudefleet.mobile.model.inWords
import dev.claudefleet.mobile.notify.NOTIFY_PHONE
import dev.claudefleet.mobile.notify.NOTIFY_QUIET_EXCEPT
import dev.claudefleet.mobile.notify.NOTIFY_QUIET_HOURS
import dev.claudefleet.mobile.notify.parseQuietHours
import dev.claudefleet.mobile.notify.BackgroundNotifier
import dev.claudefleet.mobile.notify.NoBackgroundNotifier
import dev.claudefleet.mobile.notify.NotifyKind
import dev.claudefleet.mobile.notify.NotifyKinds
import dev.claudefleet.mobile.notify.PhoneQuiet
import dev.claudefleet.mobile.notify.clockText
import dev.claudefleet.mobile.notify.parseClock
import dev.claudefleet.mobile.notify.rememberNotificationPermission
import dev.claudefleet.mobile.ui.components.DangerTextButton
import dev.claudefleet.mobile.ui.components.ErrorBanner
import dev.claudefleet.mobile.ui.components.ScreenHeader
import dev.claudefleet.mobile.ui.theme.Fleet
import dev.claudefleet.mobile.update.ManualCheck
import dev.claudefleet.mobile.update.UpdateMode
import dev.claudefleet.mobile.ui.theme.FleetIcons
import dev.claudefleet.mobile.ui.theme.OrbitAccent
import dev.claudefleet.mobile.ui.theme.OrbitTokens

/**
 * Everything the New layout's Settings draws besides the hub's own pages,
 * which stay [FleetSettingsSection]'s.
 */
data class OrbitSettingsInput(
    val settings: SettingsUiState,
    /** The hub's settings pages; null where the hub serves none to this device. */
    val fleet: FleetSettingsUiState?,
    val theme: ThemeChoice,
    val notifyKinds: NotifyKinds,
    /** The app's own updates (14.18); null where the platform updates elsewhere (iOS: TestFlight). */
    val updateMode: UpdateMode? = null,
    /** Where the last "Check now" stands, for its row under Updates. */
    val updateCheck: ManualCheck = ManualCheck.Idle,
    /** This phone's fingerprint lock is on (14.11). */
    val lock: Boolean = false,
    /** How much the app moves (review r11). */
    val motion: MotionChoice = MotionChoice.SYSTEM,
    /** This phone's own quiet hours (MobileSettings · This phone). */
    val quiet: PhoneQuiet = PhoneQuiet(),
    /** What tapping a Work row opens. */
    val workTap: WorkTapChoice = WorkTapChoice.TICKET,
    /** The theme's contrast level and accent (dynamic theme). */
    val contrast: ContrastChoice = ContrastChoice.STANDARD,
    val accent: OrbitAccent = OrbitAccent.CYAN,
)

/** Every tap the New layout's Settings reports. */
class OrbitSettingsHandlers(
    val onOpen: (SettingsPlace) -> Unit = {},
    val onBack: () -> Unit = {},
    val onOpenPage: (String) -> Unit = {},
    val onSetTheme: (ThemeChoice) -> Unit = {},
    val onSetMotion: (MotionChoice) -> Unit = {},
    val onSetContrast: (ContrastChoice) -> Unit = {},
    val onSetAccent: (OrbitAccent) -> Unit = {},
    val onSetWorkTap: (WorkTapChoice) -> Unit = {},
    val onSetNotify: (NotifyKind, Boolean) -> Unit = { _, _ -> },
    val onSetQuiet: (PhoneQuiet) -> Unit = {},
    val onSetUpdateMode: (UpdateMode) -> Unit = {},
    /** "Check now" under Updates: the hub re-reads its release channel, then decides. */
    val onCheckUpdates: () -> Unit = {},
    /** The fingerprint lock's switch; null where the phone cannot ask for one, and the row is not drawn. */
    val onSetLock: ((Boolean) -> Unit)? = null,
    val onForget: () -> Unit = {},
    /** Hub address: check the new address and keep it; true when kept (review w18-9). Null: no row. */
    val onMoveHub: (suspend (String) -> Boolean)? = null,
    val onDismissMoveError: () -> Unit = {},
    val onDismissError: () -> Unit = {},
    /** The Usage screen; null where the hub reports neither usage nor accounts. */
    val onOpenUsage: (() -> Unit)? = null,
    /** The Company screen; null where the hub lists no organisation to this device. */
    val onOpenCompany: (() -> Unit)? = null,
    /** Read the hub's settings again after a failed read. */
    val onRetryFleet: () -> Unit = {},
    val onDismissFleetError: () -> Unit = {},
)

/**
 * Settings in the New layout (redesign 14.11, board MobileSettings): one home
 * with This phone and the desktop's five groups, and a page per group listing
 * the hub's pages under it. Nothing the Classic screen had is gone:
 *
 * - hub, client name, access and both versions: the summary at the top, and
 *   in full under General;
 * - Usage under General, Company under Organisations;
 * - every hub page under its group ([groupPages]), proposed changes also as
 *   a row at the top while any wait;
 * - background notifications under This phone;
 * - Forget this hub at the foot, still asked first.
 *
 * A hub page opened from here takes the screen ([fleetPage]) and back returns
 * to where it was opened. Stateless: [place] says which page is up.
 */
@Composable
fun OrbitSettingsScreen(
    place: SettingsPlace,
    input: OrbitSettingsInput,
    handlers: OrbitSettingsHandlers,
    modifier: Modifier = Modifier,
    /** A hub page is open: it takes the screen, under [place]'s header. */
    fleetPageOpen: Boolean = false,
    fleetPage: @Composable () -> Unit = {},
    notifier: BackgroundNotifier = NoBackgroundNotifier,
    /** Extra rows at the foot of the home page (the layout switch, 14.2). */
    homeExtras: @Composable ColumnScope.() -> Unit = {},
    /** Under This phone, after the rest: Help (14.22). */
    thisPhoneExtras: @Composable ColumnScope.() -> Unit = {},
    /** The hub settings' Save bar ([FleetSaveBar]), under the fields so it stays in view. */
    fleetSaveBar: @Composable () -> Unit = {},
) {
    val o = Fleet.colors
    Column(modifier = modifier.fillMaxSize().background(o.bg)) {
        val title = when (place) {
            SettingsPlace.Home -> "Settings"
            SettingsPlace.ThisPhone -> "This phone"
            is SettingsPlace.Group -> place.group.title
        }
        val subtitle = if (place == SettingsPlace.ThisPhone) "Only this device" else null
        if (place != SettingsPlace.Home || fleetPageOpen) {
            ScreenHeader(
                title = title,
                subtitle = subtitle,
                navigation = { IconButton(onClick = handlers.onBack) { Icon(FleetIcons.ArrowBack, contentDescription = "Back") } },
            )
        } else {
            ScreenHeader(title = title, subtitle = subtitle)
        }
        val errorAsFriendly = input.settings.error?.asGenericFriendly()
        ErrorBanner(errorAsFriendly, onDismiss = handlers.onDismissError)
        Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (fleetPageOpen) {
                fleetPage()
                return@Column
            }
            when (place) {
                SettingsPlace.Home -> SettingsHome(input, handlers, homeExtras)
                SettingsPlace.ThisPhone -> {
                    ThisPhone(input, handlers, notifier)
                    thisPhoneExtras()
                }
                is SettingsPlace.Group -> SettingsGroupPage(place.group, input, handlers)
            }
        }
        fleetSaveBar()
    }
}

@Composable
private fun ColumnScope.SettingsHome(
    input: OrbitSettingsInput,
    handlers: OrbitSettingsHandlers,
    extras: @Composable ColumnScope.() -> Unit,
) {
    val o = Fleet.colors
    val s = input.settings
    val gutter = OrbitTokens.spacing("phone-gutter").dp
    HubSummary(s)
    // The hub's settings could not be read: said here, with Retry, rather
    // than leaving its groups silently missing from the list below.
    ErrorBanner(input.fleet?.loadError, onDismiss = handlers.onDismissFleetError, onRetry = handlers.onRetryFleet)

    // An action item, not a setting buried in a list (analysis 90).
    val waiting = input.fleet?.proposals?.size ?: 0
    if (waiting > 0 && input.fleet?.pages.orEmpty().any { it.id == REVIEW_PAGE }) {
        Surface(
            color = o.waitingFaint,
            shape = RoundedCornerShape(OrbitTokens.radius("radius-phone-card").dp),
            border = BorderStroke(1.dp, o.waitingLine),
            modifier = Modifier.fillMaxWidth().padding(horizontal = gutter, vertical = 8.dp),
        ) {
            SettingsRow(
                title = if (waiting == 1) "1 proposed change" else "$waiting proposed changes",
                line = "Waits for a decision · Review",
                onClick = { handlers.onOpenPage(REVIEW_PAGE) },
                divider = false,
            )
        }
    }

    SectionLabel("Settings")
    val groups = input.fleet?.pages?.let(::groupPages).orEmpty()
    SettingsRow("This phone", thisPhoneLine(updates = input.updateMode != null, lock = handlers.onSetLock != null), onClick = { handlers.onOpen(SettingsPlace.ThisPhone) })
    for (group in SettingsGroup.entries) {
        // General holds the hub's details and Organisations the Company
        // screen, so those two are there even when the hub serves no pages.
        val shown = when (group) {
            SettingsGroup.GENERAL -> true
            SettingsGroup.ORGANISATIONS -> handlers.onOpenCompany != null || groups[group].orEmpty().isNotEmpty()
            else -> groups[group].orEmpty().isNotEmpty()
        }
        if (shown) {
            SettingsRow(group.title, group.line, onClick = { handlers.onOpen(SettingsPlace.Group(group)) })
        }
    }
    extras()

    Spacer(Modifier.height(16.dp))
    Text(
        "Orbit Fleet ${s.appVersion.ifBlank { "—" }}" + if (s.hubVersion.isNotBlank()) " · hub ${s.hubVersion}" else "",
        style = Fleet.type.textXs,
        color = o.fgMuted,
        modifier = Modifier.padding(horizontal = gutter),
    )
    ForgetHub(s, handlers.onForget)
}

/** "fleet.example.com", then what this device may do and its name: the More header of the board. */
@Composable
private fun HubSummary(s: SettingsUiState) {
    val o = Fleet.colors
    val gutter = OrbitTokens.spacing("phone-gutter").dp
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = gutter, vertical = 12.dp)) {
        Text(hubLabel(s.hub).ifBlank { "—" }, style = Fleet.type.textLg, color = o.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            "${accessWords(s)} · “${s.clientName.ifBlank { "—" }}”",
            style = Fleet.type.textSm,
            color = if (s.readOnly) o.statusWaiting else o.fgMuted,
        )
    }
}

/** What This phone's row on the home says it holds. */
internal fun thisPhoneLine(updates: Boolean, lock: Boolean): String =
    listOfNotNull("Notifications", "quiet hours", "theme", "updates".takeIf { updates }, "lock".takeIf { lock }).joinToString(", ")

/**
 * What the fleet's notifications matrix and quiet hours add to This phone's
 * switches (claude-fleet 11.9), in words; null on a hub without them.
 */
internal fun fleetNotifyLine(f: FleetSettingsUiState): String? {
    val phone = f.values[NOTIFY_PHONE] ?: return null
    fun words(key: String, v: String) = f.descriptors[key]?.inWords(v) ?: v.replace(",", ", ")
    val reach = if (phone.isBlank()) "nothing" else words(NOTIFY_PHONE, phone)
    val quiet = f.values[NOTIFY_QUIET_HOURS].orEmpty().trim()
    val except = f.values[NOTIFY_QUIET_EXCEPT].orEmpty()
    return buildString {
        append("The fleet sends this phone only: $reach.")
        if (parseQuietHours(quiet) != null) {
            append(" Quiet hours ${quiet.replace("-", "–")}")
            append(if (except.isBlank()) ", nothing through." else ", except ${words(NOTIFY_QUIET_EXCEPT, except)}.")
        }
        append(" Fleet settings › Notifications.")
    }
}

private fun accessWords(s: SettingsUiState): String =
    s.accessLine

@Composable
private fun ColumnScope.ThisPhone(input: OrbitSettingsInput, handlers: OrbitSettingsHandlers, notifier: BackgroundNotifier) {
    val o = Fleet.colors
    val gutter = OrbitTokens.spacing("phone-gutter").dp
    SectionLabel("Notifications")
    // The always-on watcher, as Classic has it: the person's to turn on, with
    // the system's permission asked right then.
    if (notifier.supported) NotifyRow(notifier)
    val master by notifier.enabled.collectAsState()
    val kindsLive = !notifier.supported || master
    for (kind in NotifyKind.entries) {
        SwitchRow(
            title = kind.label,
            line = kind.line,
            on = input.notifyKinds.allows(kind),
            enabled = kindsLive,
            onChange = { handlers.onSetNotify(kind, it) },
        )
    }
    QuietHours(input.quiet, enabled = kindsLive, onSet = handlers.onSetQuiet)
    input.fleet?.let { f -> fleetNotifyLine(f) }?.let { line ->
        Text(line, color = o.fgMuted, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(horizontal = gutter, vertical = 6.dp))
    }

    SectionLabel("Theme")
    ThemePicker(input.theme, handlers.onSetTheme)
    Text(
        THEME_LINE,
        color = o.fgMuted,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        modifier = Modifier.padding(horizontal = gutter, vertical = 6.dp),
    )

    SectionLabel("Contrast")
    ChoicePicker(ContrastChoice.entries, input.contrast, { it.label }, handlers.onSetContrast)

    SectionLabel("Accent")
    ChoicePicker(OrbitAccent.entries, input.accent, { it.label }, handlers.onSetAccent)

    // The desktop's Settings → Appearance → Motion (review r11).
    SectionLabel("Motion")
    ChoicePicker(MotionChoice.entries, input.motion, { it.label }, handlers.onSetMotion)

    SectionLabel("Tapping a work row opens")
    ChoicePicker(WorkTapChoice.entries, input.workTap, { it.label }, handlers.onSetWorkTap)
    Text(
        WORK_TAP_LINE,
        color = o.fgMuted,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        modifier = Modifier.padding(horizontal = gutter, vertical = 6.dp),
    )

    handlers.onSetLock?.let { onSetLock ->
        SectionLabel("Security")
        // The switch asks for the fingerprint before it moves, either way.
        SwitchRow(
            title = "Lock with fingerprint",
            line = "Asked when the app opens and before every answer to a permission",
            on = input.lock,
            enabled = true,
            onChange = onSetLock,
        )
    }

    input.updateMode?.let { mode ->
        SectionLabel("Updates")
        SwitchRow(
            title = "Check for updates",
            line = "Asks the hub for a newer version of this app.",
            on = mode != UpdateMode.OFF,
            enabled = true,
            onChange = { handlers.onSetUpdateMode(if (it) UpdateMode.AUTO else UpdateMode.OFF) },
        )
        // On: downloaded, checked against the app's own signing key and
        // installed once the app is off screen. Off: a card in More, and a tap
        // at every step.
        SwitchRow(
            title = "Install updates on my own",
            line = "When the app is not on screen. Off: a card in More, and you install.",
            on = mode == UpdateMode.AUTO,
            enabled = mode != UpdateMode.OFF,
            onChange = { handlers.onSetUpdateMode(if (it) UpdateMode.AUTO else UpdateMode.TELL) },
        )
        // A new release otherwise reaches the phone at the next routine
        // check, after the hub's own next read of its channel. Off means
        // don't check, so there is nothing to ask for.
        if (mode != UpdateMode.OFF) {
            ActionRow(
                title = "Check now",
                line = updateCheckLine(input.updateCheck),
                action = "Check",
                enabled = input.updateCheck !is ManualCheck.Running,
                onClick = handlers.onCheckUpdates,
            )
        }
    }

    Spacer(Modifier.height(16.dp))
    Text(
        "Saved as you change it, on this phone only.",
        style = Fleet.type.textXs,
        color = o.fgMuted,
        modifier = Modifier.padding(horizontal = gutter),
    )
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun ColumnScope.SettingsGroupPage(group: SettingsGroup, input: OrbitSettingsInput, handlers: OrbitSettingsHandlers) {
    val s = input.settings
    val fleet = input.fleet
    val pages = fleet?.pages?.let(::groupPages)?.get(group).orEmpty()
    when (group) {
        SettingsGroup.GENERAL -> {
            KeyValue("Hub", s.hub)
            handlers.onMoveHub?.let { HubAddress(s, it, handlers.onDismissMoveError) }
            KeyValue("Client name", s.clientName)
            KeyValue(
                "Access",
                when {
                    s.answerOnly -> "answer only — this device answers questions but sends no prompts"
                    s.readOnly -> "read only — this device cannot send prompts"
                    else -> s.mode
                },
            )
            // Two programs, two versions, named apart.
            KeyValue("App version", s.appVersion)
            KeyValue("Hub version", s.hubVersion)
            handlers.onOpenUsage?.let {
                SettingsRow("Usage", "Estimated cost by host, day and session; the fleet's Claude accounts", onClick = it)
            }
        }
        SettingsGroup.ORGANISATIONS -> handlers.onOpenCompany?.let {
            SettingsRow("Company", "Organisations, their spend, members and devices — read only", onClick = it)
        }
        else -> Unit
    }
    if (pages.isNotEmpty()) {
        SectionLabel(if (fleet?.canWrite == true) "The hub's settings" else "The hub's settings, read only")
        for ((i, page) in pages.withIndex()) {
            PageRow(page, fleet, divider = i < pages.lastIndex, onOpen = handlers.onOpenPage)
        }
    }
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun PageRow(page: Page, fleet: FleetSettingsUiState?, divider: Boolean, onOpen: (String) -> Unit) {
    val waiting = if (page.layout == "review_apply") fleet?.proposals?.size ?: 0 else 0
    SettingsRow(
        title = page.title,
        line = when {
            waiting > 0 -> "$waiting waiting"
            else -> page.intro.orEmpty()
        },
        onClick = { onOpen(page.id) },
        divider = divider,
        lineIsNews = waiting > 0,
    )
}

/**
 * One row that opens somewhere: title, a line under it, a chevron. At least
 * `touch-min` tall; the whole row is the target.
 */
@Composable
internal fun SettingsRow(
    title: String,
    line: String,
    onClick: () -> Unit,
    divider: Boolean = true,
    lineIsNews: Boolean = false,
) {
    val o = Fleet.colors
    val gutter = OrbitTokens.spacing("phone-gutter").dp
    Column(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = OrbitTokens.spacing("touch-min").dp + 12.dp)
                .padding(horizontal = gutter, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = Fleet.type.textLg, color = o.fg)
                if (line.isNotBlank()) {
                    Text(
                        line,
                        style = Fleet.type.textSm,
                        color = if (lineIsNews) o.statusWaiting else o.fgMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(FleetIcons.ChevronRight, contentDescription = null, tint = o.fgMuted)
        }
        if (divider) HorizontalDivider(color = o.border, modifier = Modifier.padding(start = gutter))
    }
}

@Composable
private fun SwitchRow(title: String, line: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    val o = Fleet.colors
    val gutter = OrbitTokens.spacing("phone-gutter").dp
    // The whole row is the switch: a tap on its words flips it, and a screen
    // reader reads the words as the switch's own.
    Row(
        modifier = Modifier.fillMaxWidth()
            .toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .alpha(if (enabled) 1f else 0.5f)
            .heightIn(min = OrbitTokens.spacing("touch-min").dp)
            .padding(horizontal = gutter, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = Fleet.type.textLg, color = o.fg)
            Text(line, style = Fleet.type.textSm, color = o.fgMuted)
        }
        Switch(checked = on, onCheckedChange = null, enabled = enabled)
    }
}

/**
 * A row that does one thing on a tap, said by [action] at its end: a check,
 * not a place, so no chevron. The whole row is the button, as a [SwitchRow]
 * is its switch.
 */
@Composable
private fun ActionRow(title: String, line: String, action: String, enabled: Boolean, onClick: () -> Unit) {
    val o = Fleet.colors
    val gutter = OrbitTokens.spacing("phone-gutter").dp
    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = OrbitTokens.spacing("touch-min").dp)
            .padding(horizontal = gutter, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = Fleet.type.textLg, color = o.fg)
            Text(line, style = Fleet.type.textSm, color = o.fgMuted)
        }
        Text(action, style = Fleet.type.textMd, color = if (enabled) o.accent else o.fgMuted)
    }
}

/** "Check now"'s line: what a tap does, then "Checking…", then what the hub answered. */
internal fun updateCheckLine(check: ManualCheck): String = when (check) {
    ManualCheck.Idle -> "Asks the hub to read its release channel again."
    ManualCheck.Running -> "Checking…"
    is ManualCheck.Done -> check.offered?.let { "v$it available" } ?: "Up to date (v${check.installed})"
    is ManualCheck.Failed -> "Could not check: ${check.reason}"
}

/** Quiet hours's line on This phone: "22:00 – 07:00 · Needs you still comes through", or what Off means. */
internal fun quietLine(q: PhoneQuiet): String {
    val (from, until) = q.range ?: return "Off. The fleet's own quiet hours still apply."
    return "${clockText(from)} – ${clockText(until)}" + if (q.needsYouThrough) " · Needs you still comes through" else " · nothing comes through"
}

/**
 * This phone's quiet hours: a switch, the two ends as times, and whether a
 * session waiting on you still comes through. Each end is kept when the
 * field is left (or Done is pressed) and reads as a time other than the other
 * end; what does not stays in the field, marked, and changes nothing. Not per
 * keystroke: "22:00" on its way to "23:00" passes through "2:00", which was
 * saved and rewritten under the cursor (review w41-7).
 */
@Composable
private fun QuietHours(quiet: PhoneQuiet, enabled: Boolean, onSet: (PhoneQuiet) -> Unit) {
    val o = Fleet.colors
    val gutter = OrbitTokens.spacing("phone-gutter").dp
    val range = quiet.range
    SwitchRow(
        title = "Quiet hours",
        line = quietLine(quiet),
        on = range != null,
        enabled = enabled,
        onChange = { on -> onSet(quiet.copy(range = if (on) PhoneQuiet.NIGHT else null)) },
    )
    if (range == null) return
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = gutter, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ClockField("From", range.first, other = range.second, enabled, Modifier.weight(1f)) { from ->
            onSet(quiet.copy(range = from to range.second))
        }
        ClockField("Until", range.second, other = range.first, enabled, Modifier.weight(1f)) { until ->
            onSet(quiet.copy(range = range.first to until))
        }
    }
    SwitchRow(
        title = "Needs you still comes through",
        line = "A session waiting for your answer is announced even in quiet hours",
        on = quiet.needsYouThrough,
        enabled = enabled,
        onChange = { onSet(quiet.copy(needsYouThrough = it)) },
    )
    Text(
        "Quiet hours here hold back this phone only, on its own clock.",
        color = o.fgMuted,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        modifier = Modifier.padding(horizontal = gutter, vertical = 4.dp),
    )
}

/** What is wrong with one end of quiet hours as typed, against the [other] end; null when it can be kept. */
internal fun clockFieldError(text: String, other: Int): String? = when (parseClock(text)) {
    null -> "A time, like 22:00"
    other -> "Start and end are the same"
    else -> null
}

/** The minute a typed end is kept as when its field is left: null keeps what was ([clockFieldError], or no change). */
internal fun clockFieldCommit(text: String, minute: Int, other: Int): Int? =
    parseClock(text)?.takeIf { clockFieldError(text, other) == null && it != minute }

/** One end of quiet hours, typed as "22:00", kept on leaving the field or Done. */
@Composable
private fun ClockField(label: String, minute: Int, other: Int, enabled: Boolean, modifier: Modifier, onTime: (Int) -> Unit) {
    var text by remember(minute) { mutableStateOf(clockText(minute)) }
    var focused by remember { mutableStateOf(false) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val commit: () -> Unit = {
        val kept = clockFieldCommit(text, minute, other)
        if (kept != null) {
            onTime(kept)
        } else if (parseClock(text) == minute) {
            text = clockText(minute)
        }
    }
    // Leaving the screen with the field still focused keeps a finished time too.
    val latest by androidx.compose.runtime.rememberUpdatedState(commit)
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { if (focused) latest() } }
    val error = clockFieldError(text, other)
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        singleLine = true,
        enabled = enabled,
        label = { Text(label) },
        isError = error != null,
        supportingText = if (error != null && parseClock(text) != null) ({ Text(error) }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { focus.clearFocus() }),
        modifier = modifier.onFocusChanged { f ->
            if (focused && !f.isFocused) commit()
            focused = f.isFocused
        },
    )
}

private const val THEME_LINE =
    "Sun is light while the sun is up in your time zone and dark after sunset, easing through golden hour, blue hour and night."

/** Sun, System, Light, Dark as one segmented control, the desktop's order. */
@Composable
private fun ThemePicker(current: ThemeChoice, onPick: (ThemeChoice) -> Unit) =
    ChoicePicker(ThemeChoice.entries, current, { it.label }, onPick)

/** A few choices as one segmented control: Theme's and Motion's. */
@Composable
private fun <T> ChoicePicker(entries: List<T>, current: T, label: (T) -> String, onPick: (T) -> Unit) {
    val o = Fleet.colors
    val gutter = OrbitTokens.spacing("phone-gutter").dp
    val shape = RoundedCornerShape(OrbitTokens.radius("radius-md").dp)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = gutter, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (choice in entries) {
            val selected = choice == current
            Text(
                label(choice),
                style = Fleet.type.textMd,
                color = if (selected) o.fg else o.fg2,
                modifier = Modifier.weight(1f)
                    .background(if (selected) o.accentSoft else o.bgPane, shape)
                    .border(1.dp, if (selected) o.accent else o.controlBorder, shape)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onPick(choice) })
                    .heightIn(min = OrbitTokens.spacing("touch-min").dp)
                    .padding(vertical = 13.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) = dev.claudefleet.mobile.ui.components.SectionLabel(
    text,
    Modifier.padding(start = OrbitTokens.spacing("phone-gutter").dp, end = 16.dp, top = 20.dp, bottom = 6.dp).semantics { heading() },
)

@Composable
private fun KeyValue(label: String, value: String) {
    val o = Fleet.colors
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = OrbitTokens.spacing("phone-gutter").dp, vertical = 8.dp)) {
        Text(label, style = Fleet.type.textSm, color = o.fgMuted)
        Text(value.ifBlank { "—" }, style = Fleet.type.textMd, color = o.fg, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Hub address (review w18-9): the hub moved — a new lease, a new domain, http
 * to https — and this phone follows it without a new pairing, so the hub's
 * row for it (trust, person, mode) carries on. Kept only once the new
 * address accepts this phone's token and names the same fleet.
 */
@Composable
private fun HubAddress(s: SettingsUiState, onMove: suspend (String) -> Boolean, onDismissError: () -> Unit) {
    val o = Fleet.colors
    var editing by remember { mutableStateOf(false) }
    var text by remember(s.hub) { mutableStateOf(s.hub) }
    val scope = rememberCoroutineScope()
    ActionRow(
        title = "Hub address",
        line = "The hub moved? Point this phone at its new address. Its token and access stay.",
        action = "Change",
        enabled = s.hub.isNotBlank() && !s.moving,
        onClick = { text = s.hub; onDismissError(); editing = true },
    )
    if (editing) {
        AlertDialog(
            onDismissRequest = { if (!s.moving) editing = false },
            title = { Text("Hub address") },
            text = {
                Column {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it; if (s.moveError != null) onDismissError() },
                        singleLine = true,
                        enabled = !s.moving,
                        label = { Text("New address") },
                        isError = s.moveError != null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                    Text(
                        s.moveError ?: "Checked with this phone's token before it is kept: it must be the same fleet.",
                        style = Fleet.type.textSm,
                        color = if (s.moveError != null) o.danger else o.fgMuted,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { scope.launch { if (onMove(text)) editing = false } },
                    enabled = !s.moving && text.isNotBlank() && text.trim() != s.hub,
                ) { Text(if (s.moving) "Checking…" else "Save") }
            },
            dismissButton = { TextButton(onClick = { editing = false }, enabled = !s.moving) { Text("Cancel") } },
        )
    }
}

/**
 * Forget this hub, asked first: getting back means a new pairing code. The
 * words keep "forgotten" apart from "cancelled", which differ by exactly the
 * thing that matters when a phone is lost.
 */
@Composable
private fun ForgetHub(s: SettingsUiState, onForget: () -> Unit) {
    val o = Fleet.colors
    val gutter = OrbitTokens.spacing("phone-gutter").dp
    var asking by remember { mutableStateOf(false) }
    Row(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
        DangerTextButton(onClick = { asking = true }, enabled = s.canForget) {
            Text(if (s.forgetting) "Forgetting…" else "Forget this hub…")
        }
    }
    Text(
        "Removes the credential from this phone. It does not cancel it: the token stays good on the hub " +
            "until the operator cancels it there, which is what to do if this phone is lost.",
        style = Fleet.type.textXs,
        color = o.fgMuted,
        modifier = Modifier.padding(start = gutter, end = gutter, bottom = 24.dp),
    )
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Forget ${hubLabel(s.hub)}?") },
            text = { Text("This phone stops seeing the fleet. To come back you need a new pairing code from the hub's operator.") },
            confirmButton = { DangerTextButton(onClick = { asking = false; onForget() }) { Text("Forget") } },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
        )
    }
}

/**
 * Notify me when a session needs me — on Android, a foreground service with
 * its own ongoing notification holds the hub's stream open, so it is the
 * person's to turn on, and the system's leave is asked for right then.
 */
@Composable
internal fun NotifyRow(notifier: BackgroundNotifier) {
    val on by notifier.enabled.collectAsState()
    var refused by remember { mutableStateOf(false) }
    val ask = rememberNotificationPermission()
    val note by notifier.note.collectAsState()
    LifecycleResumeEffect(notifier) {
        notifier.refreshNote()
        onPauseOrDispose { }
    }
    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
    val flip: (Boolean) -> Unit = { want ->
        if (!want) {
            notifier.setEnabled(false)
        } else {
            ask { granted ->
                refused = !granted
                if (granted) notifier.setEnabled(true)
            }
        }
    }
    // The whole row is the switch: a tap on its words flips it, and a screen
    // reader reads the words as the switch's own.
    Row(
        modifier = Modifier.fillMaxWidth()
            .toggleable(value = on, role = Role.Switch, onValueChange = flip)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Notify me when a session needs me", style = MaterialTheme.typography.titleSmall)
            Text(
                if (refused) "Notifications are turned off for this app in the system's settings."
                else note ?: "Waiting, stuck or failed — even with the app closed. Keeps a connection to the hub open, with its own notification.",
                style = MaterialTheme.typography.bodySmall,
                color = if (refused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = on,
            onCheckedChange = null,
        )
    }
}
