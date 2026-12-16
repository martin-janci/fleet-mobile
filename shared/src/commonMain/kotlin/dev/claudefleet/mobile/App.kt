package dev.claudefleet.mobile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.backhandler.BackHandler
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import dev.claudefleet.mobile.data.SsoSignIn
import dev.claudefleet.mobile.data.ConnectionStatus
import dev.claudefleet.mobile.data.forbiddenAccountsIn
import dev.claudefleet.mobile.data.AgentActions
import dev.claudefleet.mobile.data.ControlActions
import dev.claudefleet.mobile.data.AppSession
import dev.claudefleet.mobile.data.HubWizardDrafts
import dev.claudefleet.mobile.data.WizardDrafts
import dev.claudefleet.mobile.data.AuthState
import dev.claudefleet.mobile.model.orgOf
import dev.claudefleet.mobile.model.PrFeedback
import dev.claudefleet.mobile.model.planApprovedPrompt
import dev.claudefleet.mobile.model.planSaid
import dev.claudefleet.mobile.model.limitAt
import dev.claudefleet.mobile.model.modelLimitsAt
import dev.claudefleet.mobile.model.isSignedOut
import dev.claudefleet.mobile.ui.SessionLaterHost
import dev.claudefleet.mobile.ui.PromptTuneHost
import dev.claudefleet.mobile.ui.components.ChatHost
import dev.claudefleet.mobile.data.ChatFormActions
import dev.claudefleet.mobile.data.HubChatFormActions
import dev.claudefleet.mobile.data.DownloadActions
import dev.claudefleet.mobile.data.HubDownloadActions
import dev.claudefleet.mobile.data.FleetRepository
import dev.claudefleet.mobile.data.HubAgentActions
import dev.claudefleet.mobile.data.HubControlActions
import dev.claudefleet.mobile.data.HubNewSessionActions
import dev.claudefleet.mobile.data.FleetSettingsActions
import dev.claudefleet.mobile.data.HubFleetSettingsActions
import dev.claudefleet.mobile.data.HubQuickReplyActions
import dev.claudefleet.mobile.data.HubRepoActions
import dev.claudefleet.mobile.data.RepoActions
import dev.claudefleet.mobile.data.HostActions
import dev.claudefleet.mobile.data.HubHostActions
import dev.claudefleet.mobile.data.HubProjectActions
import dev.claudefleet.mobile.data.HubMoveActions
import dev.claudefleet.mobile.data.HubSessionExtrasActions
import dev.claudefleet.mobile.data.HubAgentInstallActions
import dev.claudefleet.mobile.data.AddHostActions
import dev.claudefleet.mobile.data.HubAddHostActions
import dev.claudefleet.mobile.ui.SignInViewModel
import dev.claudefleet.mobile.ui.SignInSheet
import dev.claudefleet.mobile.ui.LocalSignIn
import dev.claudefleet.mobile.model.LoginTarget
import dev.claudefleet.mobile.data.SignInActions
import dev.claudefleet.mobile.data.HubSignInActions
import dev.claudefleet.mobile.data.AgentInstallActions
import dev.claudefleet.mobile.data.SessionExtrasActions
import dev.claudefleet.mobile.data.HubSessionActions
import dev.claudefleet.mobile.data.MoveActions
import dev.claudefleet.mobile.data.ProjectActions
import dev.claudefleet.mobile.data.HubUsageActions
import dev.claudefleet.mobile.data.CompanyActions
import dev.claudefleet.mobile.data.HubCompanyActions
import dev.claudefleet.mobile.data.HubMemberActions
import dev.claudefleet.mobile.data.HubTrackerActions
import dev.claudefleet.mobile.data.HubShareActions
import dev.claudefleet.mobile.data.ShareActions
import dev.claudefleet.mobile.data.MemberActions
import dev.claudefleet.mobile.data.TrackerActions
import dev.claudefleet.mobile.data.UsageActions
import dev.claudefleet.mobile.data.HubSessionDetailsActions
import dev.claudefleet.mobile.data.HubWorkActions
import dev.claudefleet.mobile.data.HubSearchActions
import dev.claudefleet.mobile.data.SearchActions
import dev.claudefleet.mobile.data.HubMissionActions
import dev.claudefleet.mobile.data.BuiltInAgentActions
import dev.claudefleet.mobile.data.HubBuiltInAgentActions
import dev.claudefleet.mobile.data.HubReviewNoteActions
import dev.claudefleet.mobile.data.HubReviewRequestActions
import dev.claudefleet.mobile.data.ReviewNoteActions
import dev.claudefleet.mobile.data.ReviewRequestActions
import dev.claudefleet.mobile.data.MissionActions
import dev.claudefleet.mobile.data.HubRoutineActions
import dev.claudefleet.mobile.data.RoutineActions
import dev.claudefleet.mobile.data.DeviceActions
import dev.claudefleet.mobile.data.HubDeviceActions
import dev.claudefleet.mobile.data.AutofixActions
import dev.claudefleet.mobile.data.HubAutofixActions
import dev.claudefleet.mobile.data.WorkActions
import dev.claudefleet.mobile.data.NewSessionActions
import dev.claudefleet.mobile.data.SessionActions
import dev.claudefleet.mobile.data.SessionDetailsActions
import dev.claudefleet.mobile.data.HubVersionActions
import dev.claudefleet.mobile.update.AppInstaller
import dev.claudefleet.mobile.update.GitHubReleases
import dev.claudefleet.mobile.update.ReleaseSource
import dev.claudefleet.mobile.update.HubReleases
import dev.claudefleet.mobile.log.FleetLog
import dev.claudefleet.mobile.log.LogPoller
import dev.claudefleet.mobile.net.ClientPlatform
import dev.claudefleet.mobile.net.FleetClient
import dev.claudefleet.mobile.net.clientHeaderValue
import dev.claudefleet.mobile.update.UpdateViewModel
import dev.claudefleet.mobile.update.hubMismatch
import dev.claudefleet.mobile.update.takeWhatsNew
import dev.claudefleet.mobile.data.VersionActions
import dev.claudefleet.mobile.net.HubClient
import dev.claudefleet.mobile.net.HubEventStream
import dev.claudefleet.mobile.net.withHubTimeouts
import dev.claudefleet.mobile.store.Credentials
import dev.claudefleet.mobile.store.Prefs
import dev.claudefleet.mobile.store.Secrets
import dev.claudefleet.mobile.ui.AddProjectHandlers
import dev.claudefleet.mobile.ui.AddProjectStep
import dev.claudefleet.mobile.ui.AgentViewModel
import dev.claudefleet.mobile.ui.ConfirmCards
import dev.claudefleet.mobile.ui.ControlChrome
import dev.claudefleet.mobile.ui.EscalationCards
import dev.claudefleet.mobile.ui.EscalationLater
import dev.claudefleet.mobile.model.escalations
import dev.claudefleet.mobile.model.controlSessionIds
import dev.claudefleet.mobile.model.loginEscalations
import dev.claudefleet.mobile.ui.FormContext
import dev.claudefleet.mobile.ui.ControlForms
import dev.claudefleet.mobile.ui.ControlHeader
import dev.claudefleet.mobile.ui.ControlLoginAction
import dev.claudefleet.mobile.ui.controlSubtitle
import dev.claudefleet.mobile.ui.ControlRestartAction
import dev.claudefleet.mobile.ui.ControlViewModel
import dev.claudefleet.mobile.ui.MissionsUiState
import dev.claudefleet.mobile.ui.ControlViews
import dev.claudefleet.mobile.ui.ControlWaiting
import dev.claudefleet.mobile.ui.controlForms
import dev.claudefleet.mobile.ui.TodayLink
import dev.claudefleet.mobile.ui.asksAboutToday
import dev.claudefleet.mobile.ui.FilesHandlers
import dev.claudefleet.mobile.ui.FilesViewModel
import dev.claudefleet.mobile.ui.rememberFileHandoff
import dev.claudefleet.mobile.ui.MyWorkHandlers
import dev.claudefleet.mobile.ui.PhoneLockScreen
import dev.claudefleet.mobile.ui.PhoneTidyHandlers
import dev.claudefleet.mobile.ui.guard
import dev.claudefleet.mobile.ui.lockShown
import dev.claudefleet.mobile.ui.rememberBiometricGate
import dev.claudefleet.mobile.ui.PhoneTidySheet
import dev.claudefleet.mobile.ui.PhoneTaskHandlers
import dev.claudefleet.mobile.ui.PhoneTaskScreen
import dev.claudefleet.mobile.ui.PhoneReviewSheet
import dev.claudefleet.mobile.ui.PhoneMyWorkScreen
import dev.claudefleet.mobile.ui.MyWorkViewModel
import dev.claudefleet.mobile.ui.ReviewHandlers
import dev.claudefleet.mobile.ui.ReviewViewModel
import dev.claudefleet.mobile.ui.PhonePullRequestsSheet
import dev.claudefleet.mobile.ui.PullRequestsHandlers
import dev.claudefleet.mobile.ui.PullRequestsViewModel
import dev.claudefleet.mobile.ui.SessionTasksHandlers
import dev.claudefleet.mobile.ui.SessionTasksViewModel
import dev.claudefleet.mobile.ui.TaskHandlers
import dev.claudefleet.mobile.ui.TaskViewModel
import dev.claudefleet.mobile.model.OrgDetail
import dev.claudefleet.mobile.model.GroupRef
import dev.claudefleet.mobile.ui.OrbitFilesScreen
import dev.claudefleet.mobile.ui.OrbitHostsHandlers
import dev.claudefleet.mobile.ui.FirstRun
import dev.claudefleet.mobile.ui.NoHubScreen
import dev.claudefleet.mobile.ui.WELCOME_HINT
import dev.claudefleet.mobile.ui.WelcomeScreen
import dev.claudefleet.mobile.ui.rememberShareText
import dev.claudefleet.mobile.ui.showWelcome
import dev.claudefleet.mobile.ui.AgentInstallHandlers
import dev.claudefleet.mobile.ui.AgentInstallViewModel
import dev.claudefleet.mobile.ui.InstallAgentSheet
import dev.claudefleet.mobile.ui.InstallingScreen
import dev.claudefleet.mobile.ui.OrbitHostsScreen
import dev.claudefleet.mobile.ui.OrbitUsageScreen
import dev.claudefleet.mobile.ui.DECISIONS_PAGE
import dev.claudefleet.mobile.ui.DecisionsHead
import dev.claudefleet.mobile.ui.OrbitOrgsHandlers
import dev.claudefleet.mobile.ui.AddHostHandlers
import dev.claudefleet.mobile.ui.AddHostScreen
import dev.claudefleet.mobile.ui.AddHostViewModel
import dev.claudefleet.mobile.ui.MembersHandlers
import dev.claudefleet.mobile.ui.MembersSheet
import dev.claudefleet.mobile.ui.MembersViewModel
import dev.claudefleet.mobile.ui.ShareHandlers
import dev.claudefleet.mobile.ui.ShareSheet
import dev.claudefleet.mobile.ui.ShareViewModel
import dev.claudefleet.mobile.ui.OrbitOrgsScreen
import dev.claudefleet.mobile.ui.ProposedChangeCard
import dev.claudefleet.mobile.ui.HostsViewModel
import dev.claudefleet.mobile.ui.MultiStartHandlers
import dev.claudefleet.mobile.ui.components.ErrorBanner
import dev.claudefleet.mobile.ui.InboxRowHandlers
import dev.claudefleet.mobile.ui.InboxScreen
import dev.claudefleet.mobile.ui.InboxViewModel
import dev.claudefleet.mobile.ui.SessionInboxActions
import dev.claudefleet.mobile.ui.inboxRowActions
import dev.claudefleet.mobile.ui.missionWaits
import dev.claudefleet.mobile.ui.needYouCount
import dev.claudefleet.mobile.ui.FailedRoutinesViewModel
import dev.claudefleet.mobile.ui.TaskCommentDrafts
import dev.claudefleet.mobile.ui.errorOn
import dev.claudefleet.mobile.ui.help.GuideScreen
import dev.claudefleet.mobile.ui.help.guideMeters
import dev.claudefleet.mobile.ui.help.HelpPicker
import dev.claudefleet.mobile.ui.help.HelpSettings
import dev.claudefleet.mobile.update.UpdateState
import dev.claudefleet.mobile.model.OrgDirectory
import dev.claudefleet.mobile.net.HubCapabilities
import dev.claudefleet.mobile.ui.help.HelpState
import dev.claudefleet.mobile.ui.help.HelpSettingsSection
import dev.claudefleet.mobile.ui.help.LESSONS
import dev.claudefleet.mobile.ui.help.LearnScreen
import dev.claudefleet.mobile.ui.help.LessonBar
import dev.claudefleet.mobile.ui.help.LessonPlace
import dev.claudefleet.mobile.ui.help.PracticeFleet
import dev.claudefleet.mobile.ui.help.PracticeScreen
import dev.claudefleet.mobile.ui.help.Tip
import dev.claudefleet.mobile.ui.help.TipFor
import dev.claudefleet.mobile.ui.help.TourAnchor
import dev.claudefleet.mobile.ui.help.TourAnchors
import dev.claudefleet.mobile.ui.help.TourOverlay
import dev.claudefleet.mobile.ui.help.guidePages
import dev.claudefleet.mobile.ui.help.tourAnchor
import dev.claudefleet.mobile.ui.HubVersionBanner
import dev.claudefleet.mobile.ui.UpdateCard
import dev.claudefleet.mobile.ui.UpdateHandlers
import dev.claudefleet.mobile.ui.UpdateInboxLine
import dev.claudefleet.mobile.ui.UpdateScreen
import dev.claudefleet.mobile.ui.WhatsNewScreen
import dev.claudefleet.mobile.ui.MoreEntry
import dev.claudefleet.mobile.ui.MoreScreen
import dev.claudefleet.mobile.ui.Navigator
import dev.claudefleet.mobile.ui.openOverSheets
import dev.claudefleet.mobile.ui.hostsLine
import dev.claudefleet.mobile.ui.accountsLine
import dev.claudefleet.mobile.ui.filesLine
import dev.claudefleet.mobile.ui.moreFooter
import dev.claudefleet.mobile.ui.moreSubtitle
import dev.claudefleet.mobile.ui.inboxRows
import dev.claudefleet.mobile.ui.freshRowAfterTap
import dev.claudefleet.mobile.ui.retryTapSentNothing
import dev.claudefleet.mobile.ui.proposedRows
import dev.claudefleet.mobile.ui.pausedRows
import dev.claudefleet.mobile.ui.runningRows
import dev.claudefleet.mobile.ui.answersHere
import dev.claudefleet.mobile.ui.autofixLogin
import dev.claudefleet.mobile.ui.autofixSession
import dev.claudefleet.mobile.ui.doneTodayRows
import dev.claudefleet.mobile.model.localMidnight
import dev.claudefleet.mobile.data.NetworkSignal
import dev.claudefleet.mobile.model.buildThreads
import dev.claudefleet.mobile.model.ThreadFacts
import dev.claudefleet.mobile.model.graphFromTree
import dev.claudefleet.mobile.ui.AutonomyChip
import dev.claudefleet.mobile.ui.AutonomyViewModel
import dev.claudefleet.mobile.ui.ControlThreadsSheet
import dev.claudefleet.mobile.ui.MissionSteer
import dev.claudefleet.mobile.ui.MissionSteerUi
import dev.claudefleet.mobile.ui.ControlActivity
import dev.claudefleet.mobile.ui.ControlActivityBar
import dev.claudefleet.mobile.ui.EscalationScope
import dev.claudefleet.mobile.ui.sharedRows
import dev.claudefleet.mobile.ui.kit.Assemble
import dev.claudefleet.mobile.ui.kit.BottomBar
import dev.claudefleet.mobile.ui.kit.BottomBarBadge
import dev.claudefleet.mobile.ui.kit.BottomBarItem
import dev.claudefleet.mobile.ui.kit.OrbitIcons
import dev.claudefleet.mobile.ui.kit.rememberPhoneConnection
import dev.claudefleet.mobile.ui.kit.HubBanner
import dev.claudefleet.mobile.ui.kit.LocalHubReconnect
import dev.claudefleet.mobile.ui.kit.LocalReducedMotion
import dev.claudefleet.mobile.ui.NewSessionWizard
import dev.claudefleet.mobile.ui.NewSessionExtras
import dev.claudefleet.mobile.ui.DiscardSheet
import dev.claudefleet.mobile.ui.newSessionTyped
import dev.claudefleet.mobile.ui.worktreeGone
import dev.claudefleet.mobile.ui.NewSessionViewModel
import dev.claudefleet.mobile.ui.quickRepliesEditable
import dev.claudefleet.mobile.ui.StartFrom
import dev.claudefleet.mobile.ui.WizardStep
import dev.claudefleet.mobile.ui.PairScreen
import dev.claudefleet.mobile.ui.PairViewModel
import dev.claudefleet.mobile.ui.PairedHub
import dev.claudefleet.mobile.ui.PairedScreen
import dev.claudefleet.mobile.ui.Hints
import dev.claudefleet.mobile.ui.QuickReplies
import dev.claudefleet.mobile.ui.Screen
import dev.claudefleet.mobile.ui.SessionDetailsHandlers
import dev.claudefleet.mobile.ui.SessionDetailsSheet
import dev.claudefleet.mobile.ui.SessionDetailsList
import dev.claudefleet.mobile.ui.DetailsAction
import dev.claudefleet.mobile.ui.ForkSheet
import dev.claudefleet.mobile.ui.SwitchAccountSheet
import dev.claudefleet.mobile.ui.accountMeter
import dev.claudefleet.mobile.ui.forkTurnChoices
import dev.claudefleet.mobile.ui.forkWorktreeName
import dev.claudefleet.mobile.ui.KillConfirmDialog
import dev.claudefleet.mobile.ui.LocalKillCheck
import dev.claudefleet.mobile.model.ChangedFile
import dev.claudefleet.mobile.ui.ReviewDialog
import dev.claudefleet.mobile.ui.RepairWait
import dev.claudefleet.mobile.ui.RepairWaitScreen
import dev.claudefleet.mobile.ui.SessionTab
import dev.claudefleet.mobile.ui.SessionTabsHost
import dev.claudefleet.mobile.ui.sessionTabs
import dev.claudefleet.mobile.ui.SessionExtrasViewModel
import dev.claudefleet.mobile.ui.TerminalsHandlers
import dev.claudefleet.mobile.ui.TerminalsPane
import dev.claudefleet.mobile.ui.DEFAULT_AGENT_NAME
import dev.claudefleet.mobile.ui.agentName
import dev.claudefleet.mobile.ui.appendToDraft
import dev.claudefleet.mobile.ui.RepoBody
import dev.claudefleet.mobile.ui.RepoView
import dev.claudefleet.mobile.ui.SessionDetailsViewModel
import dev.claudefleet.mobile.ui.RepoHandlers
import dev.claudefleet.mobile.ui.RepoScreen
import dev.claudefleet.mobile.ui.RepoViewModel
import dev.claudefleet.mobile.ui.BulkViewModel
import dev.claudefleet.mobile.ui.HostDetailHandlers
import dev.claudefleet.mobile.ui.HostDetailSheet
import dev.claudefleet.mobile.ui.HostDetailViewModel
import dev.claudefleet.mobile.ui.ProjectToolsHandlers
import dev.claudefleet.mobile.ui.ProjectToolsViewModel
import dev.claudefleet.mobile.ui.MoveHandlers
import dev.claudefleet.mobile.ui.MoveSheet
import dev.claudefleet.mobile.ui.MoveViewModel
import dev.claudefleet.mobile.ui.SessionFull
import dev.claudefleet.mobile.ui.SessionScreen
import dev.claudefleet.mobile.ui.searchEverywhere
import dev.claudefleet.mobile.ui.TextSearchViewModel
import dev.claudefleet.mobile.ui.withText
import dev.claudefleet.mobile.ui.SearchHits
import dev.claudefleet.mobile.ui.SessionsUiState
import dev.claudefleet.mobile.ui.TicketsUiState
import dev.claudefleet.mobile.model.SearchHit
import dev.claudefleet.mobile.ui.TidyHandlers
import dev.claudefleet.mobile.ui.TidyViewModel
import dev.claudefleet.mobile.ui.MissionsHandlers
import dev.claudefleet.mobile.ui.MissionsSheet
import dev.claudefleet.mobile.ui.MissionReturn
import dev.claudefleet.mobile.ui.missionReturn
import dev.claudefleet.mobile.ui.AutomationHandlers
import dev.claudefleet.mobile.ui.AutomationSheet
import dev.claudefleet.mobile.ui.AutomationTab
import dev.claudefleet.mobile.ui.AutomationViewModel
import dev.claudefleet.mobile.ui.automationLine
import dev.claudefleet.mobile.ui.automationRowAction
import dev.claudefleet.mobile.ui.MoreAction
import dev.claudefleet.mobile.ui.PauseAllQuestion
import dev.claudefleet.mobile.ui.DebugDevicesHandlers
import dev.claudefleet.mobile.ui.DebugDevicesSheet
import dev.claudefleet.mobile.ui.DebugDevicesViewModel
import dev.claudefleet.mobile.ui.SessionDevicesHandlers
import dev.claudefleet.mobile.ui.SessionDevicesViewModel
import dev.claudefleet.mobile.ui.devicesLine
import dev.claudefleet.mobile.ui.AutofixHandlers
import dev.claudefleet.mobile.ui.AutofixSheet
import dev.claudefleet.mobile.ui.AutofixViewModel
import dev.claudefleet.mobile.ui.autofixLine
import dev.claudefleet.mobile.ui.OrbitMissionsHandlers
import dev.claudefleet.mobile.ui.OrbitMissionsScreen
import dev.claudefleet.mobile.ui.MissionsViewModel
import dev.claudefleet.mobile.ui.AgentActionsViewModel
import dev.claudefleet.mobile.ui.ReviewNotesUi
import dev.claudefleet.mobile.ui.ReviewNotesViewModel
import dev.claudefleet.mobile.ui.PlanReadyHost
import dev.claudefleet.mobile.ui.PlanReadyViewModel
import dev.claudefleet.mobile.ui.PlanSettled
import dev.claudefleet.mobile.ui.ReviewRequestsViewModel
import dev.claudefleet.mobile.ui.OrbitTrackersHandlers
import dev.claudefleet.mobile.ui.OrbitTrackersScreen
import dev.claudefleet.mobile.ui.TrackerWizardHandlers
import dev.claudefleet.mobile.ui.TrackersViewModel
import dev.claudefleet.mobile.ui.UsageHandlers
import dev.claudefleet.mobile.ui.CompanyViewModel
import dev.claudefleet.mobile.ui.UsageViewModel
import dev.claudefleet.mobile.ui.SessionViewModel
import dev.claudefleet.mobile.ui.SessionWorkHandlers
import dev.claudefleet.mobile.ui.SessionWorkViewModel
import dev.claudefleet.mobile.ui.ToolDetailsHost
import dev.claudefleet.mobile.ui.ToolDetailsModel
import dev.claudefleet.mobile.ui.SessionFiltersHandlers
import dev.claudefleet.mobile.ui.SessionFiltersSheet
import dev.claudefleet.mobile.model.SessionFacetId
import dev.claudefleet.mobile.ui.SessionsHandlers
import dev.claudefleet.mobile.ui.SessionsTab
import dev.claudefleet.mobile.ui.BulkHandlers
import dev.claudefleet.mobile.ui.SessionsSheet
import dev.claudefleet.mobile.ui.DraftMemory
import dev.claudefleet.mobile.ui.NoteDraftMemory
import dev.claudefleet.mobile.ui.SessionsViewModel
import dev.claudefleet.mobile.ui.FleetSettingsSection
import dev.claudefleet.mobile.ui.FleetSaveBar
import dev.claudefleet.mobile.ui.FieldBatch
import dev.claudefleet.mobile.ui.FleetSettingsViewModel
import dev.claudefleet.mobile.ui.FirstImport
import dev.claudefleet.mobile.ui.FleetCheck
import dev.claudefleet.mobile.ui.firstImportProgress
import dev.claudefleet.mobile.ui.hubLabel
import dev.claudefleet.mobile.ui.kit.FullscreenWait
import dev.claudefleet.mobile.ui.OrbitSettingsScreen
import dev.claudefleet.mobile.ui.OrbitSettingsInput
import dev.claudefleet.mobile.ui.OrbitSettingsHandlers
import dev.claudefleet.mobile.ui.SettingsPlace
import dev.claudefleet.mobile.ui.SettingsViewModel
import dev.claudefleet.mobile.ui.SystemBarsAppearance
import dev.claudefleet.mobile.ui.Tab
import dev.claudefleet.mobile.ui.TicketsHandlers
import dev.claudefleet.mobile.ui.TicketsSheet
import dev.claudefleet.mobile.ui.TicketsViewModel
import dev.claudefleet.mobile.ui.TodayHandlers
import dev.claudefleet.mobile.ui.TodaySheet
import dev.claudefleet.mobile.ui.TodayViewModel
import dev.claudefleet.mobile.ui.scan.qrScannerSupported
import dev.claudefleet.mobile.ui.theme.Fleet
import dev.claudefleet.mobile.ui.theme.FleetTheme
import dev.claudefleet.mobile.ui.theme.localClock
import dev.claudefleet.mobile.ui.PhoneSettings
import androidx.compose.foundation.isSystemInDarkTheme
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import dev.claudefleet.mobile.notify.keepSeenForHub
import dev.claudefleet.mobile.notify.writeFleetNotify
import dev.claudefleet.mobile.notify.NoBackgroundNotifier
import dev.claudefleet.mobile.notify.BackgroundNotifier
import dev.claudefleet.mobile.notify.keepSeenWhileOpen

/**
 * The things a platform has to supply, in one object the shared UI can hold.
 *
 * The secure store needs a `Context` on Android and nothing on iOS, and the
 * Ktor engine differs per platform, so both are constructed by the host and
 * handed in. Everything downstream of them is shared.
 */
/** The prefs key an older version kept the Classic / New layout choice under. */
internal const val LEGACY_LAYOUT_KEY = "ui.layout"

/** The hub the per-hub stores record once the pairing is forgotten: none, so any real address differs. */
internal const val NO_HUB = ""

/** Clear [LEGACY_LAYOUT_KEY] when it still holds a choice; a no-op once it is empty. */
internal fun forgetLayoutChoice(prefs: Prefs) {
    if (prefs.getStringList(LEGACY_LAYOUT_KEY).isNotEmpty()) prefs.putStringList(LEGACY_LAYOUT_KEY, emptyList())
}

class AppContainer(
    secrets: Secrets,
    val prefs: Prefs,
    http: HttpClient,
    val appVersion: String,
    /**
     * Whether a `claudefleet:` link may pair without somebody tapping.
     *
     * Wired to the **build** — `BuildConfig.DEBUG` on Android, `#if DEBUG` on
     * iOS — and never to anything in the link itself. A release build fills the
     * Pair screen's fields and stops, because a link is something anyone can
     * send and a silent pair would re-point the app at a hub of the sender's
     * choosing. A debug build submits, because the reason a debug build is on a
     * dev machine is that something other than a person is driving it.
     */
    val autoPairFromLink: Boolean = false,
    /** Notifications while the app is away — Android's foreground service, or nothing. */
    val notifier: BackgroundNotifier = NoBackgroundNotifier,
    /**
     * The app's own updates (redesign 14.18): Android downloads and installs
     * the signed APK from GitHub releases; null where the app is updated
     * elsewhere (iOS, through TestFlight), and then no update card shows.
     */
    val installer: AppInstaller? = null,
    /**
     * What this build is, for `X-Fleet-Client` and `/update/check`
     * (claude-fleet update design S8); null where the platform does not say,
     * and then the hub learns nothing and GitHub releases are asked instead.
     */
    clientPlatform: ClientPlatform? = null,
    /** Ages a [noteForSession] line; a test hands in its own. */
    private val noteClock: TimeSource = TimeSource.Monotonic,
) {
    init {
        clientPlatform?.let { p -> clientHeaderValue(p, appVersion)?.let { FleetClient.header = it } }
        // The Classic layout's choice is gone (14.13): forget it, as the desktop
        // does at load, so a later reader of the key revives nothing (review w08-8).
        forgetLayoutChoice(prefs)
    }

    /**
     * A session a notification asked to open, until the paired screens take
     * it — held for the same reason [pairLink] is: the tap can start the app
     * cold, before the screens exist.
     */
    private val _openSession = MutableStateFlow<Long?>(null)
    val openSession: StateFlow<Long?> = _openSession.asStateFlow()

    /**
     * The session a notification asked to show its question for (redesign
     * 14.8). Kept apart from [openSession], which the navigator takes at once:
     * the session screen takes this one, so a tap lands on the conversation
     * and its question card even when that session was already open on
     * another tab.
     */
    private val _questionFocus = MutableStateFlow<Long?>(null)
    val questionFocus: StateFlow<Long?> = _questionFocus.asStateFlow()

    /**
     * The platform's entry point for a tapped "needs you" notification.
     * [hub] is the hub the notification was posted for, when it says: a
     * notification left up from an earlier pairing names a session of that
     * hub, and the same id here is another session (review w16-1).
     */
    fun onOpenSession(sessionId: Long, hub: String? = null) {
        sessionTapHub = hub
        _questionFocus.value = sessionId
        _openSession.value = sessionId
    }

    /** The hub the parked session (or retry) tap was posted for; null when it did not say. */
    private var sessionTapHub: String? = null

    /** The hub the parked mission tap was posted for; null when it did not say. */
    private var missionTapHub: String? = null
    private var routineTapHub: String? = null

    /**
     * Whether a tap posted for [hub] may act here: it said no hub, or it is
     * the hub this phone is paired with now. Asked when the paired screens
     * take the tap, not when it lands: a cold start delivers the tap before
     * the stored credential has been read.
     */
    private fun tapIsForThisHub(hub: String?): Boolean {
        val paired = session.credentials()?.hub ?: return hub == null
        return hub == null || hub == paired
    }

    /** True once for [sessionId] after a notification asked for its question; then false. */
    fun consumeQuestionFocus(sessionId: Long): Boolean {
        var taken = false
        _questionFocus.update { if (it == sessionId) { taken = true; null } else it }
        return taken
    }

    /**
     * A search hit in what was said: the session to open on its conversation
     * with Find on the query, taken by that session's screen exactly once.
     */
    private val _conversationFind = MutableStateFlow<Pair<Long, String>?>(null)
    val conversationFind: StateFlow<Pair<Long, String>?> = _conversationFind.asStateFlow()

    fun requestConversationFind(sessionId: Long, query: String) {
        _conversationFind.value = sessionId to query
    }

    /**
     * A line for a session's screen from outside it (a notification's Retry
     * that sent nothing, review w39-1), taken by that screen exactly once.
     */
    private val _sessionNote = MutableStateFlow<Pair<Long, dev.claudefleet.mobile.ui.Friendly>?>(null)
    val sessionNote: StateFlow<Pair<Long, dev.claudefleet.mobile.ui.Friendly>?> = _sessionNote.asStateFlow()
    private var sessionNoteAt: TimeMark? = null

    fun noteForSession(sessionId: Long, note: dev.claudefleet.mobile.ui.Friendly) {
        sessionNoteAt = noteClock.markNow()
        _sessionNote.value = sessionId to note
    }

    /**
     * [sessionId]'s pending note, once; then null. A note older than
     * [SESSION_NOTE_TTL] is dropped instead: the person left the session
     * before it was written, and "Nothing was sent" hours later reads out of
     * context (review w46-1).
     */
    fun consumeSessionNote(sessionId: Long): dev.claudefleet.mobile.ui.Friendly? {
        var taken: dev.claudefleet.mobile.ui.Friendly? = null
        _sessionNote.update { if (it?.first == sessionId) { taken = it.second; null } else it }
        val fresh = sessionNoteAt?.let { it.elapsedNow() <= SESSION_NOTE_TTL } ?: false
        return taken?.takeIf { fresh }
    }

    /** [sessionId]'s pending Find query, once; then null. */
    fun consumeConversationFind(sessionId: Long): String? {
        var taken: String? = null
        _conversationFind.update { if (it?.first == sessionId) { taken = it.second; null } else it }
        return taken
    }

    /** Taken exactly once; null when the tap was posted for another hub. */
    fun consumeOpenSession(): Long? {
        val id = _openSession.getAndUpdate { null } ?: return null
        if (tapIsForThisHub(sessionTapHub)) return id
        // Another hub's id: its question focus and Retry go with it.
        _questionFocus.value = null
        _retrySession.value = null
        return null
    }

    /**
     * A failed session's notification Retry (MobileControl): parked like
     * [openSession], and taken by the paired screens, which open the session
     * and send its last prompt again through the Inbox's own Retry — the
     * same checks, on a device that may write, once the app is up.
     */
    private val _retrySession = MutableStateFlow<Long?>(null)
    val retrySession: StateFlow<Long?> = _retrySession.asStateFlow()

    /** The platform's entry point for a failure notification's Retry: open the session, then retry it there. */
    fun onRetrySession(sessionId: Long, hub: String? = null) {
        onOpenSession(sessionId, hub)
        _retrySession.value = sessionId
    }

    /** Taken exactly once; null when the tap was posted for another hub, which must never retry here. */
    fun consumeRetrySession(): Long? = _retrySession.getAndUpdate { null }?.takeIf { tapIsForThisHub(sessionTapHub) }

    /**
     * Run [retry] for each parked notification Retry, each taken once. The
     * work is never keyed on the value it consumes: an effect keyed on
     * [retrySession] is cancelled by its own [consumeRetrySession] at the next
     * recomposition, before the suspending re-read lets it send (review w46-1).
     */
    suspend fun takeRetryTaps(retry: suspend (Long) -> Unit) {
        retrySession.filterNotNull().collect { consumeRetrySession()?.let { id -> retry(id) } }
    }

    /** A mission's notification (its tap or Review grant): open that mission, its grant card first. Parked like [openSession]. */
    private val _openMission = MutableStateFlow<Long?>(null)
    val openMission: StateFlow<Long?> = _openMission.asStateFlow()

    fun onOpenMission(missionId: Long, hub: String? = null) {
        missionTapHub = hub
        _openMission.value = missionId
    }

    /** Taken exactly once; null when the tap was posted for another hub. */
    fun consumeOpenMission(): Long? = _openMission.getAndUpdate { null }?.takeIf { tapIsForThisHub(missionTapHub) }

    /**
     * A failed routine's notification: open that routine in Automation, its
     * runs and why it failed (review w16-4). Parked like [openSession].
     */
    private val _openRoutine = MutableStateFlow<Long?>(null)
    val openRoutine: StateFlow<Long?> = _openRoutine.asStateFlow()

    fun onOpenRoutine(routineId: Long, hub: String? = null) {
        routineTapHub = hub
        _openRoutine.value = routineId
    }

    /** Taken exactly once; null when the tap was posted for another hub. */
    fun consumeOpenRoutine(): Long? = _openRoutine.getAndUpdate { null }?.takeIf { tapIsForThisHub(routineTapHub) }

    /** Forget a parked notification tap: a new pairing may be another hub, where its id is another session. */
    fun dropOpenRequests() {
        _openSession.value = null
        _questionFocus.value = null
        _retrySession.value = null
        _openMission.value = null
        _openRoutine.value = null
    }

    /**
     * The last `claudefleet:` link the platform handed over, if the Pair screen
     * has not consumed it yet.
     *
     * A flow rather than a call, because the link can arrive before the screen
     * exists: a cold start from `adb shell am start -d …` delivers the URL in
     * `onCreate`, well before Compose has built a `PairViewModel`. Holding it
     * here means the screen picks it up whenever it appears, and a link that
     * arrives while the app is already paired is dropped there (review w18-7) —
     * pairing again is not something a link may decide.
     */
    private val _pairLink = MutableStateFlow<String?>(null)
    val pairLink: StateFlow<String?> = _pairLink.asStateFlow()

    /**
     * Whether the waiting [pairLink] came from a web page — on Android, an
     * intent carrying `CATEGORY_BROWSABLE`, which is what a browser adds. Such
     * a link is accepted only as the answer to a sign-in this phone started
     * ([sso]); iOS cannot tell, and leaves it false.
     */
    private var pairLinkFromBrowser = false

    /** The platform's entry point for an incoming URL. */
    fun onPairLink(uri: String, fromBrowser: Boolean = false) {
        pairLinkFromBrowser = fromBrowser
        _pairLink.value = uri
    }

    /** Taken exactly once, so a link cannot be re-applied on every recomposition. */
    fun consumePairLink(): String? = consumeIncomingPairLink()?.uri

    /** [consumePairLink], with where the link came from. */
    fun consumeIncomingPairLink(): IncomingPairLink? {
        val fromBrowser = pairLinkFromBrowser
        pairLinkFromBrowser = false
        return _pairLink.getAndUpdate { null }?.let { IncomingPairLink(it, fromBrowser) }
    }

    /**
     * The single-sign-on sign-in in flight, if any. Here rather than in the
     * Pair screen's view model, which is rebuilt each time the app lands back
     * on Pair — and coming back from the browser is exactly such a landing.
     */
    val sso: SsoSignIn = SsoSignIn()

    // The platform hands in a bare engine (`HttpClient(OkHttp)` on Android,
    // `HttpClient(Darwin)` on iOS); this is the one shared place that gives
    // every call the app's timeout policy so both platforms get it the same
    // way. See `withHubTimeouts()`.
    private val http: HttpClient = http.withHubTimeouts()

    val session: AppSession = AppSession(secrets, http, prefs, onUnpaired = { forgetTyped() })

    /** The two calls a session screen may make, through the 401 rule. */
    val sessionActions: SessionActions = HubSessionActions(session)
    val sessionDetailsActions: SessionDetailsActions = HubSessionDetailsActions(session)
    val repoActions: RepoActions = HubRepoActions(session)
    val usageActions: UsageActions = HubUsageActions(session)
    val companyActions: CompanyActions = HubCompanyActions(session)
    val memberActions: MemberActions = HubMemberActions(session)
    val trackerActions: TrackerActions = HubTrackerActions(session)
    val shareActions: ShareActions = HubShareActions(session)
    val hostActions: HostActions = HubHostActions(session)
    val projectActions: ProjectActions = HubProjectActions(session)
    val moveActions: MoveActions = HubMoveActions(session)

    /** A session's Terminals tab and its ⋮ Archive (redesign 14.14). */
    val sessionExtrasActions: SessionExtrasActions = HubSessionExtrasActions(session)

    /** The fleet-agent install job, from Hosts (redesign 14.19). */
    val agentInstallActions: AgentInstallActions = HubAgentInstallActions(session)
    val addHostActions: AddHostActions = HubAddHostActions(session)
    /** Sign in again (reviews w02-8 / w12-6): `add_account`'s login actions with `again`. */
    val signInActions: SignInActions = HubSignInActions(session)

    /** The hub's own version, for the Settings screen to show beside this app's. */
    val versionActions: VersionActions = HubVersionActions(session)

    /**
     * Where a newer release of this app is found: the paired hub's decision
     * (`/update/check`), and fleet-mobile's GitHub releases only for a hub too
     * old to decide.
     */
    val releases: ReleaseSource = HubReleases(
        platform = clientPlatform,
        appVersion = appVersion,
        check = { body -> session.withClient { it.updateCheck(body) } },
        fallback = GitHubReleases(this.http),
        hubBase = { session.credentials()?.hub },
    )

    /**
     * The app's own update (redesign 14.18), held by the process rather than
     * a screen: it downloads and installs while the app is away, and the
     * platform's background job ([UpdateViewModel.runInBackground]) drives
     * the same one.
     */
    val updates: UpdateViewModel by lazy {
        UpdateViewModel(releases, installer, prefs, appVersion, CoroutineScope(SupervisorJob() + Dispatchers.Default))
    }

    /** The New session form's one call, through the same 401 rule. */
    val newSessionActions: NewSessionActions = HubNewSessionActions(session)

    /** The work graph's calls, through the same `withClient` as every other. */
    val workActions: WorkActions = HubWorkActions(session)

    /** The hub's full-text `search`, through the same `withClient`. */
    val searchActions: SearchActions = HubSearchActions(session)

    /** Missions (claude-fleet orchestration), through the same `withClient`. */
    val missionActions: MissionActions = HubMissionActions(session)

    /** The agents' waiting actions (claude-fleet agents step 5), through the same `withClient`. */
    val builtInAgentActions: BuiltInAgentActions = HubBuiltInAgentActions(session)

    /** Reviews colleagues asked of this person ("Ask for review…"), through the same `withClient`. */
    val reviewRequestActions: ReviewRequestActions = HubReviewRequestActions(session)
    val reviewNoteActions: ReviewNoteActions = HubReviewNoteActions(session)

    /** Routines and Pause all (redesign 8.9), through the same `withClient`. */
    val routineActions: RoutineActions = HubRoutineActions(session)

    /** Debug devices (redesign 11.10), through the same `withClient`. */
    val deviceActions: DeviceActions = HubDeviceActions(session)
    val autofixActions: AutofixActions = HubAutofixActions(session)

    /** The way into the hub's agent, through the same `withClient`. */
    val agentActions: AgentActions = HubAgentActions(session)

    /** Control's status and the confirms it waits on (redesign 9.8), through the same `withClient`. */
    val controlActions: ControlActions = HubControlActions(session)

    /**
     * This app's log, sent to the hub only when its self debug agent asks
     * (`POST /log`); held per process, so a hub that said stop is not asked
     * again this run, while this pairing lasts.
     */
    val logPoller: LogPoller = LogPoller(
        ring = FleetLog.ring,
        app = "fleet-mobile $appVersion",
        post = { body -> session.withClient { it.postLog(body) } },
        secret = { session.credentials()?.token },
        pairing = { session.credentials()?.let { it.hub to it.token } },
    )

    /**
     * The chip row and the draft history — one instance for the whole app,
     * not one per session screen, so a chip added on one session's screen is
     * there the next time any session's screen opens, and so is the shared
     * history. Handed to every [SessionViewModel] this container builds; see
     * [SessionRoute].
     *
     * The chips themselves live on the hub (`quick_replies`), so the list is
     * the same one the desktop composer draws; the device keeps only a cache
     * of it and the draft history, which is this phone's alone.
     */
    val quickReplies: QuickReplies = QuickReplies(prefs, HubQuickReplyActions(session))

    /** Unsent text per session, across visits to it and across a killed process. */
    val drafts: DraftMemory = DraftMemory(prefs)

    /** A task's comment box across visits (review w16-5). */
    val taskCommentDrafts: TaskCommentDrafts = TaskCommentDrafts()

    /** Review-note drafts and the pending send's id per session, beside [drafts]. */
    val noteDrafts: NoteDraftMemory = NoteDraftMemory(prefs)
    /** The "Plan ready" cards answered on this phone (claude-fleet docs/plan-first.md). */
    val planSettled: PlanSettled = PlanSettled(prefs)
    val hints: Hints = Hints(prefs)

    /** This phone's own settings: notification kinds and the theme (redesign 14.11). */
    val phone: PhoneSettings = PhoneSettings(prefs)

    /** The escalation cards in Control's chat put off with Later, kept across restarts (Control review F18). */
    val escalationLater: EscalationLater = EscalationLater(prefs)

    /**
     * Forget this hub (or a revoked credential) also forgets what was typed
     * under it: the stores are keyed on the hub's address alone, so the next
     * pairing with the same hub got the last 20 prompts and the drafts (review
     * 12-08 w11-3). Recorded as no hub, so the next `forHub` starts empty.
     */
    private fun forgetTyped() {
        drafts.forHub(NO_HUB)
        noteDrafts.forHub(NO_HUB)
        planSettled.forHub(NO_HUB)
        taskCommentDrafts.forHub(NO_HUB)
        quickReplies.forHub(NO_HUB)
        escalationLater.forHub(NO_HUB)
    }

    /** The fleet's settings pages' calls (claude-fleet declarative pages P6). */
    val fleetSettingsActions: FleetSettingsActions = HubFleetSettingsActions(session)
    val wizardDrafts: WizardDrafts = HubWizardDrafts(session)

    /** A session's chat form (`ask`): read, answer, decline. */
    val chatFormActions: ChatFormActions = HubChatFormActions(session)

    /** The Files tab's calls (claude-fleet file downloads), through the same `withClient`. */
    val downloadActions: DownloadActions = HubDownloadActions(session)

    /**
     * The live fleet picture for one credential.
     *
     * Built per credential rather than once, because the base URL and the token
     * are baked into both the client and the stream: re-pairing against a
     * different hub has to produce a different repository, not a mutated one.
     */
    fun repository(credentials: Credentials, scope: CoroutineScope): FleetRepository {
        // Another hub's session ids are not this one's: its drafts go (review w22-5).
        drafts.forHub(credentials.hub)
        noteDrafts.forHub(credentials.hub)
        planSettled.forHub(credentials.hub)
        taskCommentDrafts.forHub(credentials.hub)
        // So are its chip cache, composer history and Later list (review w41-4).
        quickReplies.forHub(credentials.hub)
        escalationLater.forHub(credentials.hub)
        return FleetRepository(
            client = HubClient(http, credentials.hub, credentials.token),
            events = HubEventStream(http, credentials.hub, credentials.token),
            scope = scope,
            // The repository is the one caller holding a raw `HubClient` rather
            // than going through `AppSession.withClient`, so a 401 there has to
            // be routed back to the same rule by hand. Without this the app sat
            // on a revoked token behind a banner, while the identical 401
            // through `HubSessionActions` returned it to Pair. `revoke()`, not
            // `forget()`, so the Pair screen can say why. Only while this is
            // still the stored credential: a stream of an older pairing (the
            // background watcher's, a moment behind a re-pair) must not
            // delete the new one.
            onRevoked = { session.revoke(refused = credentials) },
            // The notifier's matrix and quiet hours, kept for the watcher
            // whether or not a screen is up (reviews w11-4, w13-1).
            onFleetSettings = { prefs.writeFleetNotify(it) },
            // Which fleet this address answers for, for a later Hub address change (review w18-9).
            onFleetId = { id -> session.fleetSeen(credentials.hub, id) },
            // An operator changed this device's mode since it paired (review w18-2).
            onMode = { mode -> session.modeListed(mode, held = credentials) },
        )
    }
}

/**
 * The whole app: Pair when there is no credential, the three tabs when there
 * is, and one session's screen pushed over the first of them.
 *
 * Pairing is not a tab and is not navigated to — the app is on the Pair screen
 * exactly when [AuthState] says it holds nothing, which is also what puts it
 * back there when the hub answers 401 (`AppSession.withClient`).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun App(container: AppContainer) {
    val theme by container.phone.theme.collectAsState()
    val contrast by container.phone.contrast.collectAsState()
    val accent by container.phone.accent.collectAsState()
    // The dynamic theme follows the sun: re-read the clock once a minute.
    var clock by remember { mutableStateOf(localClock()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            clock = localClock()
        }
    }
    // `delay` runs on uptime, which stops in deep sleep: a phone unlocked in
    // the morning would show the night palette until the minute ran out, so
    // coming back to the foreground re-reads the clock at once (review w20-6).
    LifecycleResumeEffect(Unit) {
        clock = localClock()
        onPauseOrDispose { }
    }
    val sun = theme.sun(isSystemInDarkTheme()) { clock }
    val dark = sun < 0
    // This phone's Motion choice (review r11); System leaves the OS setting in charge.
    val motion by container.phone.motion.collectAsState()
    CompositionLocalProvider(LocalReducedMotion provides motion.reduced) {
    FleetTheme(sun = sun, contrast = contrast.level, accent = accent) {
        // The phone's clock and battery in the app's colours, not the system's.
        SystemBarsAppearance(dark = dark)
        Surface(modifier = Modifier.fillMaxSize()) {
            // Every screen is inset once, here, rather than each one insetting
            // itself. An app targeting SDK 35 is drawn edge to edge by the
            // system whether or not it asked to be, so without this the Pair
            // screen's heading sits under the status bar and the prompt box
            // under the gesture handle. `windowInsetsPadding` *consumes* what it
            // applies, so the `Scaffold` further down adds nothing a second
            // time.
            Box(
                modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
            ) {
                val auth by container.session.state.collectAsState()

                LaunchedEffect(container) { container.session.restore() }
                val restoreScope = rememberWorkScope()
                // Whether the app is on screen, for the automatic update: it
                // installs only once the app has left (14.18).
                LifecycleStartEffect(container) {
                    // A store that refused at start-up (the iOS Keychain on a
                    // launch before the first unlock) left the splash up: read
                    // again now the person is here (review w38-3).
                    if (container.session.state.value == AuthState.Unknown) restoreScope.launch { container.session.restore() }
                    container.updates.setForeground(true)
                    onStopOrDispose { container.updates.setForeground(false) }
                }

                // What the hub answered on the pair that just happened, held so
                // the confirmation can be read rather than flashed past. Null on
                // a cold start with a stored credential, which is why that case
                // goes straight in.
                // Read from the session, in the Paired branch below: it is set
                // before the state turns Paired, and `PairRoute` has left the
                // composition by the frame that could have reported it (review
                // w41-1).
                // The first look at the fleet after a pair (14.11): the Hex
                // field until the first connection lands. Not on a cold start.
                var fleetCheck by remember(container) { mutableStateOf(false) }

                when (val state = auth) {
                    AuthState.Unknown -> Splash()
                    AuthState.Unpaired -> {
                        // Not `justPaired = null` in the composable body. Writing
                        // Compose state during composition happens to converge
                        // here, because the write is idempotent once it has
                        // landed — but it is the shape that produces endless
                        // recomposition the moment someone makes it conditional,
                        // and it costs nothing to say it in an effect instead.
                        LaunchedEffect(state) {
                            fleetCheck = false
                            // Forgotten or revoked: the alerts still up name the
                            // old fleet's ids, which a next pairing reads as its
                            // own sessions (review w16-1).
                            container.notifier.withdrawAll()
                        }
                        // The first run (14.19): a welcome once
                        // per phone, and the "no hub yet" steps, before Pair.
                        val unpairReason by container.session.unpairReason.collectAsState()
                        val pairLinkPending by container.pairLink.collectAsState()
                        var firstRun by remember(container) {
                            val welcome = showWelcome(
                                welcomed = container.hints.shown(WELCOME_HINT),
                                signedOut = unpairReason != null,
                                pairLink = pairLinkPending != null,
                            )
                            mutableStateOf(if (welcome) FirstRun.Welcome else FirstRun.Pair)
                        }
                        // A pair link that lands on the welcome goes straight to Pair, filled.
                        LaunchedEffect(pairLinkPending) {
                            if (pairLinkPending != null) firstRun = FirstRun.Pair
                        }
                        val share = rememberShareText()
                        val toPair = {
                            container.hints.markShown(WELCOME_HINT)
                            firstRun = FirstRun.Pair
                        }
                        when (firstRun) {
                            FirstRun.Welcome -> WelcomeScreen(onPair = toPair, onNoHub = { firstRun = FirstRun.NoHub })
                            FirstRun.NoHub -> NoHubScreen(onBack = { firstRun = FirstRun.Welcome }, onPair = toPair, onShare = share)
                            FirstRun.Pair -> PairRoute(container)
                        }
                    }
                    is AuthState.Paired -> {
                        // A pair link opened while paired cannot be used now,
                        // and must not wait for the next time the Pair screen
                        // appears (a revoke, Forget this hub): it would fill
                        // in someone else's hub there (review w18-7).
                        LaunchedEffect(Unit) { container.pairLink.collect { if (it != null) container.consumePairLink() } }
                        // Collected here, so the first Paired frame starts from
                        // the flow's value and waits on no other collector.
                        val justPaired by container.session.justPaired.collectAsState()
                        val paired = justPaired?.let { PairedHub(it.hub, it.name, it.mode) }
                        LaunchedEffect(paired != null) {
                            if (paired != null) {
                                // A notification tapped while unpaired names a
                                // session of the old pairing (review r09 F7).
                                container.dropOpenRequests()
                                fleetCheck = true
                            }
                        }
                        if (paired != null) {
                            PairedScreen(paired, onContinue = container.session::pairedSeen, notifier = container.notifier, unreached = container.session.unreachedEcho)
                        } else {
                            // This phone's lock (redesign 14.11): instead of the
                            // fleet until the check passes, once per start of the
                            // app. The fleet is not composed under it: a sheet is
                            // a window of its own, so a mission or routine tap
                            // would open above the lock and take presses there
                            // (review w36-1). The tap's request waits in the
                            // container and is taken once the fleet composes.
                            val gate = rememberBiometricGate()
                            val lockOn by container.phone.lock.collectAsState()
                            val unlocked by container.phone.unlocked.collectAsState()
                            val locked = lockShown(lockOn, unlocked, gate.available)
                            // No BackHandler here: the fleet is not composed
                            // under the lock, so Back leaves the app as it
                            // does from any first screen (review 12-08 w05-5).
                            if (locked) {
                                PhoneLockScreen(gate, onUnlocked = container.phone::unlock)
                            } else {
                                FleetRoute(container, state.credentials, fleetCheck = fleetCheck, onFleetCheckDone = { fleetCheck = false })
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

/**
 * The cold start (manual: Startup; MobileInstall's first launch): Assemble
 * while the pairing is read, the particles flying into the orbit, and the
 * name under it. Reduced motion holds them on the ring.
 */
@Composable
private fun Splash() {
    Box(modifier = Modifier.fillMaxSize().background(Fleet.colors.bg), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Assemble(count = SPLASH_PARTICLES, size = 160.dp)
            Spacer(Modifier.height(16.dp))
            Text("Orbit Fleet", style = MaterialTheme.typography.titleLarge, color = Fleet.colors.fg)
        }
    }
}

/** The splash knows no fleet yet: a fixed swarm, the manual's "22 sessions" board. */
private const val SPLASH_PARTICLES = 22

/** How long a notification's Retry waits for its session's row (a cold start connects first) before it gives up. */
private const val RETRY_WAIT_MS = 30_000L

/** How long a [AppContainer.noteForSession] line waits for its session's screen. */
private val SESSION_NOTE_TTL = 2.minutes

/**
 * A scope for view models and the repository: composition-lived, but **not**
 * the UI dispatcher.
 *
 * `rememberCoroutineScope()` inherits the composition's context, and on Android
 * that is `AndroidUiDispatcher.Main` — the main thread, resumed on a frame
 * callback. Every view model here was built with one, so the SSE stream, every
 * `tools/call`, every JSON parse and every re-derivation of the session list
 * ran on the thread that also has to draw: work measured in frames, plus a
 * frame of latency at each suspension point even when the work is trivial.
 *
 * `Dispatchers.Default` replaces only the dispatcher. The scope is still
 * cancelled when the composition leaves, which is the property the call sites
 * rely on — a background scope held by the container would outlive the screen
 * and leak the stream.
 *
 * Safe because nothing reached from these scopes touches Compose state: the
 * view models publish `StateFlow`s and the screens collect them with
 * `collectAsState`, which hops back to the composition on its own. A scope used
 * for UI work — a scroll animation, a snackbar — must stay the plain
 * `rememberCoroutineScope()`; see `SessionScreen`.
 */
@Composable
private fun rememberWorkScope(): CoroutineScope = rememberCoroutineScope { Dispatchers.Default }

@Composable
private fun PairRoute(container: AppContainer) {
    val scope = rememberWorkScope()
    val vm = remember(container, scope) {
        PairViewModel(container.session, scope, cameraAvailable = qrScannerSupported(), sso = container.sso)
    }
    val uriHandler = LocalUriHandler.current
    val state by vm.state.collectAsState()

    // A `claudefleet:` link, if one is waiting. Keyed on the flow's value so a
    // link delivered while this screen is already up is picked up too, not only
    // one that arrived before it existed. `consumePairLink` takes it once.
    val pending by container.pairLink.collectAsState()
    LaunchedEffect(pending) {
        container.consumeIncomingPairLink()?.let {
            vm.onPairLink(it.uri, container.autoPairFromLink, fromBrowser = it.fromBrowser)
        }
    }

    PairScreen(
        state = state,
        onAddressChange = vm::onAddressChange,
        onCodeChange = vm::onCodeChange,
        onSubmit = { vm.submit() },
        onScanningChange = vm::setScanning,
        onScanned = vm::onScanned,
        onScannerUnavailable = vm::onScannerUnavailable,
        onDismissError = vm::dismissError,
        onDismissReason = vm::dismissReason,
        onManualChange = vm::setManual,
        onPaste = vm::paste,
        onCancel = vm::cancel,
        onSignInWithSso = {
            vm.signInWithSso()?.let { url ->
                // No browser to hand it to is the one way this fails; the
                // screen says so rather than the tap doing nothing.
                runCatching { uriHandler.openUri(url) }.onFailure { vm.onSsoBrowserUnavailable() }
            }
        },
    )
}

/**
 * The Control tab (redesign 9.8, 14.7), out of [FleetRoute]'s body: that one
 * lambda had grown past the JVM's 64 KB method limit ("Method too large"),
 * which broke the JVM and Android builds. Nothing here differs from when it
 * sat inline.
 */
@Composable
private fun ControlTab(
    control: ControlViewModel,
    sessions: SessionsViewModel,
    repository: FleetRepository,
    pullRequests: PullRequestsViewModel,
    today: TodayViewModel,
    settingsCaps: HubCapabilities,
    container: AppContainer,
    credentials: Credentials,
    nav: Navigator,
    missionsState: MissionsUiState,
    missions: MissionsViewModel,
    scope: CoroutineScope,
    help: HelpState,
    helpSettings: HelpSettings,
    /** The hub lets this device apply a fix (`autofix list`'s `can_apply`), for a chat `fix` card's wording. */
    autofixCanApply: Boolean = false,
    /** Missions, agent actions, review asks and failed routines waiting on the person: the badge's other half. */
    othersNeedYou: Int = 0,
) {
    // The Control tab is Control's conversation (redesign 9.8,
    // 14.7).
    val controlState by control.state.collectAsState()
    val attention by sessions.state.collectAsState()
    // A confirm is an answer to a permission: with This phone's lock on it
    // waits for the fingerprint, as a session's dialog does (review 12-08 w11-1).
    val confirmGate = rememberBiometricGate()
    val confirmLock by container.phone.lock.collectAsState()
    val answerConfirm: (String, Boolean) -> Unit = { nonce, ok ->
        confirmGate.guard(confirmLock, if (ok) "Approve Control's request" else "Deny Control's request") { control.answer(nonce, ok) }
    }
    // The lifecycle, not the composition: a pocketed phone on
    // this tab must not poll every 4 s (review r16).
    LifecycleStartEffect(control) {
        control.attach()
        onStopOrDispose { control.detach() }
    }
    val controlRows by repository.sessions.collectAsState()
    val controlAccess by repository.access.collectAsState()
    // The badge's and the Inbox's number, with their plural rule (review 12-08 w52-7).
    val needYou = remember(controlRows, controlAccess) { inboxRows(controlRows, controlAccess).size } + othersNeedYou
    val subtitle = "$needYou need${if (needYou == 1) "s" else ""} you"
    val controlPrs by pullRequests.state.collectAsState()
    val controlStatus by repository.status.collectAsState()
    val controlToday by today.state.collectAsState()
    // Other sessions' waiting forms, answered from Control's chat (G5.2).
    val otherForms: @Composable () -> Unit = {
        if (settingsCaps.ask) {
            ControlForms(
                rows = remember(controlRows, controlState.sessionId) { controlForms(controlRows, controlState.sessionId) },
                actions = container.chatFormActions,
                canAnswer = credentials.canAnswer && controlStatus is ConnectionStatus.Connected,
                onOpenSession = nav::open,
            )
        }
    }
    val views: @Composable () -> Unit = {
        ControlViews(
            sessions = attention.total,
            missions = missionsState.missions.size.takeIf { missionsState.available },
            onSessions = { nav.select(Tab.Sessions) },
            // The New layout's Missions screen (14.16).
            onMissions = { nav.openMissions() }.takeIf { missionsState.available },
            // The list lives on Work; the pill opens it there.
            pullRequests = controlPrs.total.takeIf { controlPrs.loaded },
            onPullRequests = { nav.select(Tab.Work); pullRequests.open(); Unit }.takeIf { controlPrs.available },
        )
    }
    // Control as a Thread room on the phone (claude-fleet #914): what it handed out, and the newest tree.
    val missionList = missionsState.missions
    // Control's thread strip and Missions pill read the missions too, not only Inbox and Missions (review w21-2).
    LaunchedEffect(missionsState.available) { if (missionsState.available) missions.refresh() }
    // A Blocked thread names its account and its login, as the desktop's strip does (review w04-5).
    val threadAccountNames by repository.accountNames.collectAsState()
    val threadUsage by repository.accountUsage.collectAsState()
    val threadHosts by repository.hosts.collectAsState()
    val threads = remember(controlRows, controlState.receipts, missionList, controlState.sessionId, controlState.follows, threadAccountNames, threadUsage, threadHosts) {
        val now = epochSeconds()
        val facts = ThreadFacts(
            accountNames = threadAccountNames,
            limits = buildMap { for ((uuid, snap) in threadUsage) snap.limitAt(now)?.let { put(uuid, it) } },
            limitedModels = buildMap { for ((uuid, snap) in threadUsage) snap.modelLimitsAt(now).takeIf { it.isNotEmpty() }?.let { put(uuid, it) } },
            hosts = threadHosts,
        )
        buildThreads(controlRows, controlState.receipts, missionList, controlState.sessionId, localMidnight(now, utcOffsetSeconds(now)), controlState.follows, facts)
    }
    val treeGraph = remember(controlState.receipts) {
        controlState.receipts.lastOrNull { it.kind == "tree" && it.items.isNotEmpty() }?.let(::graphFromTree)
    }
    // The autonomy dial (claude-fleet #914), for a device the hub lets set fleet settings.
    val autonomyOn = settingsCaps.fleetSettings && settingsCaps.setSetting && credentials.canWrite
    val autonomy = remember(container, scope) { AutonomyViewModel(container.fleetSettingsActions, scope) }
    val autonomyState by autonomy.state.collectAsState()
    // Read again each time the app comes back: the desktop may have moved
    // the dial meanwhile (review phone-flows-3).
    if (autonomyOn) {
        LifecycleResumeEffect(autonomy) {
            autonomy.load()
            onPauseOrDispose { }
        }
    }
    // The escalation cards: the rows Needs you reads (a shared-in session asks this person at Answer or Steer, review w52-8).
    val laterKeys by container.escalationLater.later.collectAsState()
    // A host that answers again ends its Later at FleetRoute, whichever tab is on screen (review w21-1, w24).
    val controlHosts by repository.hosts.collectAsState()
    val fleetWide by container.escalationLater.fleetWide.collectAsState()
    // By default only Control's own threads raise a card, with an All fleet switch for the rest (review w21-10);
    // before Control has a session there are no threads of its own, so the whole fleet does.
    val escalationScope = remember(controlRows, controlState.receipts, controlState.follows, controlState.sessionId) {
        if (controlState.sessionId == null) null else controlSessionIds(controlRows, controlState.receipts, controlState.follows)
    }
    val (escalationCards, escalationsOutside) = remember(controlRows, controlAccess, controlState.sessionId, laterKeys, settingsCaps.ask, controlHosts, escalationScope, fleetWide) {
        val later = laterKeys.toSet()
        // The Inbox's own rule (review w52-8): a session shared at Answer or Steer
        // that asks is a card too, so a card and Needs you never disagree.
        val answerable = controlRows.filter { controlAccess.waitsOnMe(it) && answersHere(controlAccess.levelFor(it), it) }
        val all = escalations(answerable, controlState.sessionId, later, formsShown = settingsCaps.ask)
        val ours = if (escalationScope == null) all else escalations(answerable, controlState.sessionId, later, formsShown = settingsCaps.ask, scope = escalationScope)
        // A signed-out login is a card even with no session on it yet (review M3), after the sessions' own cards, whatever the scope.
        val logins = loginEscalations(controlHosts, later) { utcOffsetSeconds(it) }
        (if (fleetWide) all else ours) + logins to all.size - ours.size
    }
    var threadsOpen by remember { mutableStateOf(false) }
    // Control's activity row (needs you, handed off, threads): which count's sheet is open.
    var activityOpen by remember { mutableStateOf<ControlActivity?>(null) }
    if (threadsOpen) {
        ControlThreadsSheet(
            threads = threads,
            nowSeconds = epochSeconds(),
            onOpen = { t ->
                threadsOpen = false
                if (t.mission) missions.openOne(t.id) else nav.open(t.id)
            },
            onClose = { threadsOpen = false },
        )
    }
    val sessionId = controlState.sessionId
    if (sessionId != null) {
        key(sessionId) {
            SessionRoute(
                sessionId = sessionId,
                container = container,
                repository = repository,
                credentials = credentials,
                onBack = { nav.back() },
                onOpenTask = nav::openTask,
                onOpenSession = nav::open,
                onOpenRepo = nav::openRepo,
                callScope = scope,
                autofixCanApply = autofixCanApply,
                control = ControlChrome(
                    header = {
                        ControlHeader(controlSubtitle(subtitle, controlState), views, actions = {
                            // The dial is a setting, not news: it sits in the header (2026-11-11).
                            if (autonomyOn) AutonomyChip(autonomyState, onSet = { autonomy.set(it); Unit }, onDismissError = autonomy::dismissError, short = true)
                            ControlLoginAction(controlState, onOpen = { control.loadLogins(); Unit }, onChoose = { control.chooseLogin(it); Unit })
                            ControlRestartAction(controlState, onRestart = { control.restart(); Unit })
                        })
                        ErrorBanner(controlState.error, onDismiss = control::dismissError)
                        // What needs the person, what Control handed out (with its newest plan, claude-fleet #914)
                        // and its threads, as one row of counts; each opens its list in a sheet, so the
                        // conversation keeps the screen (Martin, 2026-11-11: "cannot see chat").
                        ControlActivityBar(
                            escalations = escalationCards,
                            handoffs = controlState.handoffs,
                            watching = controlState.watchingCi,
                            plan = treeGraph,
                            threads = threads,
                            open = activityOpen,
                            onToggle = { s -> if (s == ControlActivity.Threads) threadsOpen = true else activityOpen = s },
                            onOpenSession = nav::open,
                            onLater = container.escalationLater::putOff,
                            onInbox = { nav.select(Tab.Inbox) },
                            scope = EscalationScope(fleetWide, escalationsOutside, container.escalationLater::setFleetWide),
                        )
                    },
                    aboveComposer = {
                        // Only what the chat waits on, or answers the line just sent, stays above the composer.
                        // Asked about the day ("what did I ship today?"): the answer offers Today.
                        val asked = controlRows.firstOrNull { it.id == sessionId }?.lastPrompt
                        if (controlToday.available && asksAboutToday(asked)) TodayLink { today.open() }
                        otherForms()
                        ConfirmCards(controlState, onAnswer = answerConfirm, onHide = control::hide)
                    },
                    formContext = FormContext(
                        rows = controlRows,
                        onOpenSession = nav::open,
                        proposeHost = (container.chatFormActions::proposeHost).takeIf { settingsCaps.proposeHost },
                    ),
                ),
            )
        }
    } else {
        ControlWaiting(
            state = controlState,
            subtitle = subtitle,
            views = views,
            onWake = { control.wake() },
            onAnswer = answerConfirm,
            onDismissError = control::dismissError,
            onHide = control::hide,
            onOpenLogins = { control.loadLogins(); Unit },
            onChooseLogin = { control.chooseLogin(it); Unit },
            below = {
                EscalationCards(
                    all = escalationCards,
                    onOpen = nav::open,
                    onLater = container.escalationLater::putOff,
                    onMore = { nav.select(Tab.Inbox) },
                )
                otherForms()
                TipFor(Tip.CONTROL, help, helpSettings)
            },
            onRetry = { control.refresh() },
        )
    }
}

/** A `claudefleet:` link as the platform delivered it. */
data class IncomingPairLink(val uri: String, val fromBrowser: Boolean)

/**
 * The paired app: three tabs, and a session pushed over the first.
 *
 * The event stream follows the **lifecycle**, not the composition. A
 * backgrounded Android activity keeps its composition, so a `DisposableEffect`
 * here — which is what this was — held the SSE connection open for as long as
 * the app was installed and had been opened once: a phone in a pocket keeping a
 * socket alive, spending battery and data, while the hub counted a subscriber
 * that nobody was watching. The design says subscribe on resume and drop on
 * background, and `LifecycleStartEffect` is that sentence.
 *
 * `start()` is idempotent and `stop()` leaves the snapshot alone, so coming back
 * to the foreground re-subscribes and redraws the fleet as it was last seen,
 * with the refetch on `ready` filling in what changed while the app was away.
 */
// `BackHandler` is `@ExperimentalComposeUiApi` in Compose Multiplatform 1.12.
// Opted in here, on the one function that uses it, rather than repo-wide: the
// opt-in is a promise to re-read this call when Compose changes the API, and a
// module-level `freeCompilerArgs` entry is a promise nobody is reminded of.
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun FleetRoute(
    container: AppContainer,
    credentials: Credentials,
    fleetCheck: Boolean = false,
    onFleetCheckDone: () -> Unit = {},
) {
    val scope = rememberWorkScope()
    val repository = remember(credentials) { container.repository(credentials, scope) }
    // Approvals made outside a session's dialog wait for the fingerprint too
    // when This phone's lock is on (review 12-08 w11-1). Denials do not.
    val approveGate = rememberBiometricGate()
    val approveLock by container.phone.lock.collectAsState()
    LifecycleStartEffect(repository) {
        repository.start()
        onStopOrDispose { repository.stop() }
    }
    // This app's log, for the hub's self debug agent: asked for every 30 s
    // while on screen and connected, sent only when wanted.
    LifecycleStartEffect(repository) {
        val job = scope.launch { container.logPoller.run { repository.status.value is ConnectionStatus.Connected } }
        onStopOrDispose { job.cancel() }
    }

    // The network back (Android's callback, NetworkSignal): reconnect now
    // rather than wait out the backoff's sleep.
    LaunchedEffect(repository) {
        NetworkSignal.available.collect {
            if (repository.status.value !is ConnectionStatus.Connected) repository.reconnectNow()
        }
    }

    // A host that answers again ends its Later, so its next outage is a card
    // (review w21-1). Here, not in the Control tab: on the phone Control is
    // one tab of several, and a host that came back and went down again
    // while another tab was on screen stayed put off (review w24).
    LaunchedEffect(repository) {
        repository.hosts.collect { container.escalationLater.forgetRecoveredHosts(it) }
    }

    // A platform with no always-on watcher (iOS): while the app is open, keep
    // the seen set the background check reads, so the first check after
    // closing the app does not announce what the person just looked at.
    val poster = container.notifier.poster
    val alertsOn by container.notifier.enabled.collectAsState()
    // There, the seen sets are this hub's alone, and another hub's alerts go
    // (review w16-1); Android's service does this for itself.
    if (poster != null) {
        LaunchedEffect(credentials.hub) {
            if (container.prefs.keepSeenForHub(credentials.hub)) container.notifier.withdrawAll()
        }
    }
    if (poster != null && alertsOn) {
        LifecycleStartEffect(repository, poster) {
            val job = scope.launch { keepSeenWhileOpen(repository, container.prefs, poster) }
            onStopOrDispose { job.cancel() }
        }
    }

    // The Orbit Fleet bar (redesign 14.2), the only one since the 14.13
    // sign-off. A `ui.layout` an older version stored is cleared by AppContainer.
    // Keyed on the pairing, not the whole credential: a mode the hub changed
    // (written back from `tools/list`) must not drop the person to the root
    // tab (review r5-08-6). The repository and the view models stay keyed on
    // the credential, so the new mode reaches them.
    // The screen comes back after Android killed the process in the
    // background (review w17-7): the platform's saved state, so a fresh
    // launch still starts on the first tab. No secret is in it.
    // On the token alone: a new pairing always brings a new one, while the
    // hub's address changed in Settings (the same fleet) keeps the person on
    // the Settings screen they saved it from (review w05-6).
    var savedNav by rememberSaveable(credentials.token.hashCode()) { mutableStateOf("") }
    val nav = remember(credentials.token) { Navigator().also { if (savedNav.isNotEmpty()) it.restore(savedNav) } }
    LaunchedEffect(nav) { nav.screen.collect { savedNav = nav.saved() } }
    val screen by nav.screen.collectAsState()
    val tab by nav.tab.collectAsState()
    // The first import after a pair (14.12): set as the fleet check ends, on the New bar only.
    var importing by remember(credentials.hub, credentials.token) { mutableStateOf(false) }

    // `Navigator.back()` returns false on a tab specifically so the
    // platform can have the gesture instead, `NavigatorTest` pins that, and a
    // mutation guards it — and until now the only caller was the Back *button*
    // on the session bar, which discards the Boolean. There was no `BackHandler`
    // anywhere in the repository, so the system back gesture out of an open
    // session did not return to the list: it finished the activity and left the
    // app. A designed, documented, tested contract wired to nothing.
    //
    // `enabled` is the whole of the contract in one expression: on a session the
    // app handles back, and on a tab it does not, which lets Android close the
    // app and iOS do whatever it does with an unclaimed swipe. That is why the
    // return value still does not need reading here.
    BackHandler(enabled = nav.isPushed(screen)) { nav.back() }

    val sessions = remember(repository, scope) { SessionsViewModel(repository, scope, prefs = container.prefs) }
    val bulk = remember(repository, scope) {
        BulkViewModel(
            repository, container.sessionActions, scope, credentials.canWrite,
            archiveOne = { id -> container.sessionExtrasActions.archive(id) },
        )
    }
    val hostDetail = remember(repository, scope) { HostDetailViewModel(repository, container.hostActions, scope, credentials.canWrite) }
    // A host joining from the phone (14.19): held here so leaving Hosts and
    // coming back finds the install where it was.
    val installs = remember(repository, scope) {
        AgentInstallViewModel(repository, container.agentInstallActions, scope, credentials.canWrite)
    }
    val addHost = remember(repository, scope) { AddHostViewModel(repository, container.addHostActions, scope, credentials.canWrite) }
    // Sign in again (w02-8 / w12-6): one sheet for Control's login card, the host sheet and Accounts.
    val signIn = remember(repository, scope) { SignInViewModel(repository, container.signInActions, scope, credentials.canWrite) }
    val signInState by signIn.state.collectAsState()
    // The fleet's scope, like the New session form's `callScope`: a resume
    // started from the sheet must not be cancelled by closing it.
    val tickets = remember(repository, scope) {
        TicketsViewModel(
            fleet = repository,
            actions = container.workActions,
            scope = scope,
            canWrite = credentials.canWrite,
            onOpenSession = { nav.openFrom(it, SessionsSheet.Tickets) },
            onStartHere = { nav.newSession(ticketKey = it) },
            prefs = container.prefs,
        )
    }
    val textSearch = remember(repository, scope) { TextSearchViewModel(repository.capabilities, container.searchActions, scope) }
    val tidy = remember(repository, scope) { TidyViewModel(repository, container.workActions, scope, credentials.canWrite) }
    val tidyState by tidy.state.collectAsState()
    val missions = remember(repository, scope) { MissionsViewModel(repository, container.missionActions, scope, credentials.canWrite) }
    val agentActionsVm = remember(repository, scope) { AgentActionsViewModel(repository, container.builtInAgentActions, scope, credentials.canWrite) }
    val agentActionsState by agentActionsVm.state.collectAsState()
    val reviewRequestsVm = remember(repository, scope) { ReviewRequestsViewModel(container.reviewRequestActions, scope, repository.capabilities) }
    val reviewRequestsState by reviewRequestsVm.state.collectAsState()
    // Review asks count on the Inbox badge, so they are read on every
    // connect (and once the hub's tools are known), not only on opening Inbox.
    val reviewAsksLive = repository.status.collectAsState().value is ConnectionStatus.Connected
    val reviewAsksServed = repository.capabilities.collectAsState().value.has("review_request", "list")
    LaunchedEffect(reviewRequestsVm, reviewAsksLive, reviewAsksServed) {
        if (reviewAsksLive && reviewAsksServed) reviewRequestsVm.refresh()
    }
    // An agent's action waiting for an answer is an Inbox row and counts on
    // its badge (agents step 5), and no frame says one arrived: read on every
    // connect, as the review asks are, not only when the Inbox shows (review w39-5).
    LaunchedEffect(agentActionsVm, reviewAsksLive, agentActionsState.available) {
        if (reviewAsksLive) agentActionsVm.refresh()
    }
    val missionsState by missions.state.collectAsState()
    // The Inbox rows' inline answers (G5.4): the session screen's own calls.
    // Here, not under the Inbox, so a Not waiting outlives a tab switch.
    val inboxActions = remember(repository, scope) {
        InboxViewModel(
            SessionInboxActions(container.sessionActions),
            scope,
            credentials.canWrite,
            accountName = { uuid -> repository.accountNames.value[uuid] },
            signedOut = { alias, profile -> repository.hosts.value.firstOrNull { it.alias == alias }?.isSignedOut(profile) == true },
            forbidden = { projectId, orgId -> repository.forbiddenAccountsIn(projectId, orgId) },
            level = { repository.access.value.levelFor(it) },
            refused = { repository.status.value is ConnectionStatus.Refused },
        )
    }
    // A row that leaves Needs you takes its notice and Switch proposal with it (review w17-5).
    LaunchedEffect(inboxActions) {
        repository.sessions.collect { rows -> inboxActions.keepOnly(inboxRows(rows, repository.access.value).map { it.id }.toSet()) }
    }
    val trackers = remember(repository, scope) { TrackersViewModel(repository, container.trackerActions, scope, credentials.canWrite) }
    val trackersState by trackers.state.collectAsState()
    val automation = remember(repository, scope) { AutomationViewModel(repository, container.routineActions, scope, credentials.canWrite) }
    val automationState by automation.state.collectAsState()
    // Routines that failed are Inbox rows and count on its badge (review w09-7):
    // read on every connect, as the review asks are.
    val failedRoutinesVm = remember(repository, scope) { FailedRoutinesViewModel(container.routineActions, scope, repository.capabilities) }
    val failedRoutines by failedRoutinesVm.state.collectAsState()
    val failedRoutinesServed = repository.capabilities.collectAsState().value.has(HubCapabilities.ROUTINES, "failing")
    LaunchedEffect(failedRoutinesVm, reviewAsksLive, failedRoutinesServed) {
        if (reviewAsksLive && failedRoutinesServed) failedRoutinesVm.refresh()
        // And as runs move (`run:changed`, each connection) and on a slow
        // tick, as the desktop re-reads (review w05-7).
        if (reviewAsksLive && failedRoutinesServed) failedRoutinesVm.follow(repository.routineRunChanges)
    }
    // Turned off or paused in the Automation sheet a Failed row opened: no
    // run moved, so the row is read again when the sheet closes.
    LaunchedEffect(failedRoutinesVm, automationState.open) {
        if (!automationState.open && reviewAsksLive && failedRoutinesServed) failedRoutinesVm.refresh()
    }
    val debugDevices = remember(repository, scope) { DebugDevicesViewModel(repository, container.deviceActions, scope, credentials.canWrite) }
    val debugDevicesState by debugDevices.state.collectAsState()
    val autofix = remember(repository, scope) { AutofixViewModel(repository, container.autofixActions, scope, credentials.canWrite) }
    val autofixState by autofix.state.collectAsState()
    // Read once the hub serves it, whichever screen is first: a chat `fix`
    // card's wording keys on its `can_apply`, and a trusted phone that went
    // straight to a session or Control was told someone else applies the
    // fix until More was opened (review w24).
    LaunchedEffect(autofix, autofixState.available) { if (autofixState.available) autofix.refresh() }
    val today = remember(repository, scope) {
        TodayViewModel(
            fleet = repository,
            actions = container.workActions,
            scope = scope,
            orgFilter = sessions.orgFilter,
            onOpenSession = { nav.openFrom(it, SessionsSheet.Today) },
        )
    }
    val control = remember(repository, scope) {
        ControlViewModel(repository, container.controlActions, container.agentActions, scope, credentials.canWrite)
    }
    // "Steer this mission" (claude-fleet #921): through Control's own session.
    val steer = remember(repository, scope) {
        MissionSteer(repository, container.sessionActions, scope, credentials.canWrite) { control.state.value.sessionId }
    }
    val steerState by steer.state.collectAsState()
    val agent = remember(repository, scope) {
        AgentViewModel(
            fleet = repository,
            actions = container.agentActions,
            scope = scope,
            canWrite = credentials.canWrite,
            drafts = container.drafts,
            // Control is its own tab, with its queue, escalations and activity:
            // never a second, plain copy of its session (review w08-2).
            onOpenSession = { nav.select(Tab.Control) },
        )
    }
    // The Work view (claude-fleet M14): the My work tab and its Review sheet.
    // Built once per repository like the sheets above; the tab follows the
    // fleet only while it is showing (`attach` / `detach` below).
    val myWork = remember(repository, scope) {
        MyWorkViewModel(
            fleet = repository,
            actions = container.workActions,
            scope = scope,
            canWrite = credentials.canWrite,
            prefs = container.prefs,
        )
    }
    val review = remember(repository, scope) {
        ReviewViewModel(
            fleet = repository,
            actions = container.workActions,
            scope = scope,
            canWrite = credentials.canWrite,
            onChanged = { myWork.reload() },
        )
    }
    // Work's Pull requests sheet (redesign 6.7): drawn on a hub that serves `prs`.
    val pullRequests = remember(repository, scope) {
        PullRequestsViewModel(fleet = repository, actions = container.workActions, scope = scope)
    }
    // A tapped "needs you" notification: open its session over nothing. A
    // sheet left open (Today, Tidy, …) would sit on top of the question the
    // tap was for, as the in-app paths already know (review r09 F5).
    val openRequest by container.openSession.collectAsState()
    LaunchedEffect(openRequest) {
        if (openRequest != null) {
            container.consumeOpenSession()?.let { id ->
                openOverSheets(
                    id,
                    closers = listOf(
                        { today.close() }, { tidy.close() }, { tickets.close() }, { missions.close() },
                        { automation.close() }, { debugDevices.close() }, { pullRequests.close() }, { autofix.close() },
                    ),
                    open = nav::open,
                )
            }
        }
    }
    // A failure notification's Retry: the session is opened above; once its
    // row is here, the Inbox's own Retry sends its last prompt again (it
    // checks the row still failed and this device may write).
    LaunchedEffect(repository, inboxActions) {
        container.takeRetryTaps { id ->
            // Judged on a read made after the tap, never on the rows kept
            // from before the app went to the background (review w39-1).
            val row = withTimeoutOrNull(RETRY_WAIT_MS) { freshRowAfterTap(repository, id) }
            val sent = row?.let { inboxActions.retry(it, repository.capabilities.value.switchAccount) }
            if (sent == null) container.noteForSession(id, retryTapSentNothing(row))
        }
    }
    // A mission's notification: the mission's detail, its grant card first, over nothing else.
    val missionRequest by container.openMission.collectAsState()
    LaunchedEffect(missionRequest) {
        if (missionRequest != null) {
            container.consumeOpenMission()?.let { id ->
                openOverSheets(
                    id,
                    closers = listOf({ today.close() }, { tidy.close() }, { tickets.close() }, { automation.close() }, { debugDevices.close() }, { pullRequests.close() }, { autofix.close() }),
                    open = { missions.openOne(it) },
                )
            }
        }
    }
    // A failed routine's notification: that routine in Automation, over nothing else (review w16-4).
    val routineRequest by container.openRoutine.collectAsState()
    LaunchedEffect(routineRequest) {
        if (routineRequest != null) {
            container.consumeOpenRoutine()?.let { id ->
                openOverSheets(
                    id,
                    closers = listOf({ today.close() }, { tidy.close() }, { tickets.close() }, { missions.close() }, { debugDevices.close() }, { pullRequests.close() }, { autofix.close() }),
                    open = { automation.openRoutine(it) },
                )
            }
        }
    }
    val workState by myWork.state.collectAsState()
    // A task or a session opened from a mission's detail: the screen under
    // the sheet, and the mission to put back up when back returns there.
    var missionUnder by remember(credentials.hub, credentials.token) { mutableStateOf<Pair<Screen, Long>?>(null) }
    LaunchedEffect(screen) {
        val (under, id) = missionUnder ?: return@LaunchedEffect
        when (missionReturn(screen, under)) {
            MissionReturn.REOPEN -> { missionUnder = null; missions.openOne(id) }
            MissionReturn.KEEP -> Unit
            MissionReturn.FORGET -> missionUnder = null
        }
    }
    val leaveMission: () -> Unit = {
        missionsState.detail?.mission?.id?.let { missionUnder = screen to it }
        missions.close()
    }
    // The hub stopped serving the Work view (or a reconnect found an older
    // hub): the tab leaves the bar, and the app leaves the tab.
    // Only once this connection's catalog is read: at a cold start it is empty,
    // and a restored Work screen would be dropped on the first frame (w05-1).
    // One snapshot decides (review w05-3): the view models' own `available`
    // lands a beat after the catalog, and a frame between them dropped a restored screen.
    val servedCaps by repository.capabilities.collectAsState()
    val catalogRead = servedCaps.tools.isNotEmpty()
    LaunchedEffect(servedCaps) {
        nav.served(catalogRead, work = servedCaps.lists(HubCapabilities.WORK, MyWorkViewModel.TREE), files = servedCaps.downloads)
    }
    // The Files tab (claude-fleet file downloads): drawn when the hub keeps
    // downloads, following `download:changed` only while it is showing.
    val fileHandoff = rememberFileHandoff()
    val files = remember(repository, scope, fileHandoff) {
        FilesViewModel(
            fleet = repository,
            actions = container.downloadActions,
            scope = scope,
            // `remove_download` is not readonly; the view model checks the
            // hub's `tools/list` as well.
            canWrite = credentials.canWrite,
            handoff = fileHandoff,
        )
    }
    val filesState by files.state.collectAsState()
    // Files is decided with Work above, from the same capabilities (review w05-3).
    val hosts = remember(repository, scope) { HostsViewModel(repository, scope, container.hostActions) }
    val settings = remember(container, scope) {
        SettingsViewModel(container.session, scope, container.appVersion, container.versionActions)
    }
    // The app's own update (redesign 14.18): looked for at every return to
    // the screen, offered on More and in the Inbox; installed on its own,
    // once the app leaves the screen, unless the person chose Tell me.
    val updates = container.updates
    // The hub says an update decision moved (`update:decision`): ask again,
    // a moment later, so a burst of frames is one check.
    LaunchedEffect(updates, repository) {
        repository.updateDecisions.collectLatest {
            delay(2_000)
            updates.check()
        }
    }
    // Back from Android's "install unknown apps" page: Install works now.
    LifecycleStartEffect(updates) {
        updates.recheckPermission()
        val checking = scope.launch { updates.check() }
        onStopOrDispose { checking.cancel() }
    }
    val updateState by updates.state.collectAsState()
    // Once, on the first launch after an update: the wordmark and what changed.
    var whatsNew by remember(container) { mutableStateOf(takeWhatsNew(container.prefs, container.appVersion)) }
    // Help (redesign 14.22): the mode picked after pairing, tips, the tour,
    // lessons. On this phone only; nothing in it reaches the hub.
    val helpSettings = remember(container) { HelpSettings(container.prefs) }
    val help by helpSettings.state.collectAsState()
    val practice = remember(container) { PracticeFleet() }
    val practiceState by practice.state.collectAsState()
    val tourAnchors = remember(credentials.hub, credentials.token) { TourAnchors() }
    // A lesson step only says where to look: going there is the one thing it does.
    val lessonPlace = help.lesson?.let { (lesson, step) -> lesson.steps.getOrNull(step)?.place }
    LaunchedEffect(lessonPlace) {
        when (lessonPlace) {
            null -> Unit
            LessonPlace.Practice -> nav.openPractice()
            LessonPlace.Inbox -> nav.select(Tab.Inbox)
            LessonPlace.Sessions -> nav.select(Tab.Sessions)
            LessonPlace.Control -> nav.select(Tab.Control)
            LessonPlace.Settings -> nav.openFromMore(Screen.Settings)
        }
    }
    // The fleet's settings (claude-fleet declarative pages P6): offered when
    // the hub serves this token the page specs and the settings, read again
    // on every connection that does.
    val fleetSettings = remember(repository, scope) {
        FleetSettingsViewModel(
            container.fleetSettingsActions,
            scope,
            credentials.canWrite,
            onValues = { container.prefs.writeFleetNotify(it) },
        )
    }
    val settingsCaps by repository.capabilities.collectAsState()
    // The Company entry shows once the hub has listed an org to this device.
    val orgDirectory by repository.orgs.collectAsState()
    LaunchedEffect(settingsCaps) { fleetSettings.setHistoryAvailable(settingsCaps.settingHistory) }
    // On every connection and each `settings:changed`, not once per
    // composition: a change made on another device shows here (review w13-1).
    LaunchedEffect(repository, fleetSettings, settingsCaps.fleetSettings) {
        if (settingsCaps.fleetSettings) {
            fleetSettings.load()
            repository.settingsChanges.collect { fleetSettings.load() }
        }
    }

    // Every HubBanner's Retry wakes the reconnect loop, not only its screen's refresh (review r13).
    val reconnect: () -> Unit = remember(repository) { { repository.reconnectNow() } }
    // The Kill sheet names the uncommitted files it would throw away (review w22-2).
    val killCheck: (suspend (Long) -> List<ChangedFile>)? = if (settingsCaps.repo) container.repoActions::changes else null
    // Each place that shows a signed-out login offers Sign in again only while the hub does.
    val openSignIn: ((LoginTarget) -> Unit)? = if (signInState.available) ({ t -> signIn.open(t); Unit }) else null
    CompositionLocalProvider(LocalHubReconnect provides reconnect, LocalKillCheck provides killCheck, LocalSignIn provides openSignIn) {
    Scaffold(
        bottomBar = {
            // Not on a session: it is a detail screen with its own Back, and
            // on a phone the bar's 80 dp were the conversation's to lose —
            // see `SessionChrome.kt`. Not on the New session form either: a
            // tab tapped by mistake there threw away a half-filled form.
            AnimatedVisibility(
                visible = screen !is Screen.Session && screen !is Screen.Repo && screen !is Screen.NewSession,
                enter = expandVertically(expandFrom = Alignment.Top),
                exit = shrinkVertically(shrinkTowards = Alignment.Top),
            ) {
                val barRows by repository.sessions.collectAsState()
                val barAccess by repository.access.collectAsState()
                // The Inbox's own rows, so the badge, the Inbox and Today agree (review r09 B1).
                // A mission waiting on a person counts too (G5.4), as the Inbox's header does.
                // And a review a colleague asked of this person, as the Inbox's header counts it.
                // And a failed routine this person may change (review w09-7).
                val needYou = remember(barRows, barAccess, missionsState.missions, missionsState.available, agentActionsState.pending, reviewRequestsState.asks, failedRoutines) {
                    needYouCount(
                        inboxRows(barRows, barAccess).size,
                        if (missionsState.available) missionWaits(missionsState.missions).size else 0,
                        agentActionsState.pending.size,
                        reviewRequestsState.asks.size,
                        failedRoutines.size,
                    )
                }
                // The Orbit Fleet bar: one badge, the Needs you count, on
                // Inbox. Work's To review count stays on the Work screen.
                val items = Tab.entries
                    .filter { it != Tab.Work || workState.available }
                    .map { newBarItem(it) }
                BottomBar(
                    modifier = Modifier.tourAnchor(tourAnchors, TourAnchor.Bar),
                    items = items,
                    selected = tab.name,
                    onSelect = { key -> nav.select(Tab.valueOf(key)) },
                    badge = BottomBarBadge(Tab.Inbox.name, needYou),
                )
            }
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when (val current = screen) {
                is Screen.Sessions -> {
                    // The screen's own filter drives the view model, not the
                    // other way round: `Navigator.showSessionsFor` (a host
                    // tap), the plain tab tap, and `back()` restoring a
                    // filtered screen all change `current`, and this is what
                    // applies whichever one just happened. A structurally
                    // equal `Screen.Sessions` — the clear chip below calling
                    // `setHostFilter` directly, with no navigation involved —
                    // does NOT re-fire this effect, which is fine: the view
                    // model already holds the filter the chip just set.
                    LaunchedEffect(current) { sessions.setHostFilter(current.hostAlias) }
                    // Back from a session opened out of a sheet: that sheet again.
                    LaunchedEffect(current.reopen) {
                        when (current.reopen) {
                            SessionsSheet.Today -> today.open()
                            // The same visit: its ticks and results stay (review w53-4).
                            SessionsSheet.Tidy -> tidy.reopen()
                            SessionsSheet.Tickets -> tickets.open()
                            null -> return@LaunchedEffect
                        }
                        nav.sheetReopened()
                    }
                    val state by sessions.state.collectAsState()
                    val ticketsState by tickets.state.collectAsState()
                    val todayState by today.state.collectAsState()
                    val bulkState by bulk.state.collectAsState()
                    val hits = rememberSearchHits(state.filters.query, state.searchOpen, ticketsState.available, repository, textSearch)
                    // Remembered: a fresh set on every emission gave every
                    // visible row a new onClick, so no row ever skipped a
                    // recomposition (perf MB-5). The search answer is read
                    // through `latestHits` so the set need not follow it.
                    val latestHits by rememberUpdatedState(hits)
                    val canWrite = credentials.canWrite
                    val ticketsAvailable = ticketsState.available
                    val todayAvailable = todayState.available
                    val missionsAvailable = missionsState.available
                    val sessionsHandlers = remember(sessions, nav, bulk, tickets, today, container, canWrite, ticketsAvailable, todayAvailable, missionsAvailable) { SessionsHandlers(
                        onOpenSession = nav::open,
                        onToggleNeedsAttention = sessions::toggleNeedsAttentionOnly,
                        onRefresh = { sessions.refresh() },
                        onDismissError = sessions::dismissError,
                        onToggleSearch = sessions::toggleSearch,
                        onSetQuery = sessions::setQuery,
                        onOpenFilters = { sessions.setFiltersOpen(true) },
                        onToggleHost = sessions::toggleHost,
                        // Both, in this order, and this is the only place
                        // that knows to: `clearFilters` deliberately leaves
                        // the host alone because `Screen.Sessions.hostAlias`
                        // owns it (see `onSetHost` below), so a *clear all*
                        // that called only the view model would leave the
                        // one filter a person most often wants gone.
                        onClearAll = {
                            sessions.clearFilters()
                            nav.clearHostFilter()
                        },
                        onClearFacet = { id ->
                            sessions.clearFacet(id)
                            if (id == SessionFacetId.HOST) nav.clearHostFilter()
                        },
                        onSetShowArchived = sessions::setShowArchived,
                        // `new_session` is not a readonly tool: a readonly
                        // pairing is not offered a form the hub would refuse.
                        onNewSession = if (canWrite) ({ nav.newSession() }) else null,
                        onOpenTickets = if (ticketsAvailable) ({ tickets.open() }) else null,
                        onOpenToday = if (todayAvailable) ({ today.open() }) else null,
                        onOpenMissions = if (missionsAvailable) ({ nav.openMissions() }) else null,
                        onToggleSelect = bulk::toggle,
                        onClearSelection = bulk::clear,
                        onStartSelect = bulk::start,
                        onBulkSend = { bulk.send(it) },
                        onBulkKill = { ids -> bulk.kill(ids) },
                        onDismissBulkOutcome = bulk::dismissOutcome,
                        onSearchHost = { nav.showSessionsFor(it) },
                        onSearchProject = { nav.newSessionIn(it) },
                        onSearchTicket = { q -> tickets.open(); tickets.onQuery(q); tickets.search() },
                        onSearchFound = { openSearchHit(it, latestHits.query, nav, container) },
                    ) }
                    val bulkHandlers = remember(bulk) {
                        BulkHandlers(
                            onSelectAll = bulk::selectAll,
                            onRetry = { bulk.retry(it) },
                            onRetryAll = { bulk.retryFailed() },
                            onArchive = { bulk.archive(); Unit },
                        )
                    }
                    // The Sessions tab (redesign 14.3).
                    SessionsTab(
                        state = state,
                        handlers = sessionsHandlers,
                        bulk = bulkState,
                        hits = hits,
                        bulkHandlers = bulkHandlers,
                        hub = hubLabel(credentials.hub),
                    )
                    SessionsSheets(state, sessions, ticketsState, tickets, nav, repository)
                }
                is Screen.NewSession -> key(current) {
                    val ticketsAvailable = tickets.state.collectAsState().value.available
                    NewSessionRoute(
                        initialHost = current.hostAlias,
                        ticketKey = current.ticketKey,
                        initialProject = current.projectId,
                        container = container,
                        repository = repository,
                        credentials = credentials,
                        // The fleet's scope, not the form's: see
                        // `NewSessionViewModel.callScope`.
                        callScope = scope,
                        onCreated = nav::created,
                        onBack = { nav.back() },
                        // r09 B14: the tickets list lives on Sessions; its Start comes back here.
                        onFromTicket = { nav.select(Tab.Sessions); tickets.open(); Unit }
                            .takeIf { ticketsAvailable },
                    )
                }
                is Screen.Session -> key(current.id) {
                    SessionRoute(
                        sessionId = current.id,
                        container = container,
                        repository = repository,
                        credentials = credentials,
                        onBack = { nav.back() },
                        onOpenTask = nav::openTask,
                        onOpenSession = nav::open,
                        onOpenRepo = nav::openRepo,
                        // The fleet's scope: a change to the session's tasks
                        // is not cancelled by leaving the session.
                        callScope = scope,
                        // A session opened from a list draws as tabs (redesign 14.4).
                        workspace = true,
                        autofixCanApply = autofixState.canApply,
                    )
                }
                Screen.Work -> {
                    DisposableEffect(myWork) {
                        myWork.attach()
                        onDispose { myWork.detach() }
                    }
                    val reviewState by review.state.collectAsState()
                    val prState by pullRequests.state.collectAsState()
                    val workHandlers = MyWorkHandlers(
                        onOpenTask = nav::openTask,
                        onOpenSession = nav::open,
                        onRefresh = { myWork.refresh() },
                        onReload = { myWork.reload() },
                        onToggleSection = myWork::toggleSection,
                        onLoadMore = { myWork.loadMore(it) },
                        onToggleSearch = myWork::toggleSearch,
                        onSetQuery = myWork::setQuery,
                        onOpenFilters = { myWork.setFiltersOpen(true) },
                        onCloseFilters = { myWork.setFiltersOpen(false) },
                        onSetOrg = myWork::setOrg,
                        onSetTracker = myWork::setTracker,
                        onSetStatus = myWork::setStatus,
                        onSetHas = myWork::setHas,
                        onSetIteration = myWork::setIteration,
                        onSetEpic = myWork::setEpic,
                        onSetItemType = myWork::setItemType,
                        onSetSort = myWork::setSort,
                        onSetPriority = myWork::setPriority,
                        onSetLabel = myWork::setLabel,
                        onToggleMine = myWork::toggleMine,
                        onToggleReview = myWork::toggleReview,
                        onClearFilters = myWork::clearFilters,
                        onClearFacet = myWork::clearFacet,
                        onSetArchived = { myWork.setArchived(it) },
                        onApplyView = myWork::applyView,
                        onSaveView = { myWork.saveView(it) },
                        onUpdateView = { myWork.updateView(it) },
                        onDeleteView = { myWork.deleteView(it) },
                        onOpenReview = if (reviewState.available) ({ review.open() }) else null,
                        onOpenPullRequests = if (prState.available) ({ pullRequests.open() }) else null,
                        onOpenRules = if (workState.rulesAvailable) ({ myWork.openRules() }) else null,
                        onCloseRules = myWork::closeRules,
                        onDismissError = myWork::dismissError,
                        onOpenNewTask = myWork::openNewTask,
                        onCloseNewTask = myWork::closeNewTask,
                        onCreateTask = { title, notes, due -> myWork.createTask(title, notes, due, onCreated = nav::openTask) },
                        onDismissNewTaskError = myWork::dismissNewTaskError,
                    )
                    // The New bar's Work (redesign 14.9): rows say what their
                    // sessions are doing, and To review sits beside Mine.
                    val workRows by repository.sessions.collectAsState()
                    val workRowOf: (Long) -> dev.claudefleet.mobile.model.SessionRow? = { id -> workRows.firstOrNull { it.id == id } }
                    // What a row's tap opens (This phone): its ticket, or its live session.
                    val workTap by container.phone.workTap.collectAsState()
                    val workStatus by repository.status.collectAsState()
                    PhoneMyWorkScreen(
                        state = workState,
                        status = workStatus,
                        nowSeconds = epochSeconds(),
                        rowOf = workRowOf,
                        handlers = workHandlers,
                        reviewCount = if (reviewState.loaded) reviewState.total else workState.reviewCount,
                        // A read-only pairing cannot create: no dead-end form (review 12-08 w53-2).
                        onStart = if (credentials.canWrite) ({ key: String -> nav.newSession(ticketKey = key) }) else null,
                        tapOpens = workTap,
                    )
                    if (prState.open) {
                        PhonePullRequestsSheet(
                            state = prState,
                            handlers = PullRequestsHandlers(
                                onClose = pullRequests::close,
                                onSetFilter = { pullRequests.setFilter(it) },
                                onReload = { pullRequests.reload() },
                                onOpenSession = { id -> pullRequests.close(); nav.open(id) },
                                onDismissError = pullRequests::dismissError,
                            ),
                            nowSeconds = epochSeconds(),
                            sessionLive = { id -> workRows.any { it.id == id } },
                        )
                    }
                    if (reviewState.open) {
                        val reviewHandlers = ReviewHandlers(
                            onClose = review::close,
                            onReload = { review.reload() },
                            onLoadMore = { review.loadMore() },
                            onConfirm = { review.confirm(it) },
                            onReject = { review.reject(it) },
                            onKeep = { review.keep(it) },
                            onRemove = { review.remove(it) },
                            onMakePrimary = { review.makePrimary(it) },
                            onToggleChange = review::toggleChange,
                            onChange = { item, alt -> review.change(item, alt) },
                            onConfirmAll = { review.confirmAllShown() },
                            onUndo = { review.undo() },
                            onDismissUndo = review::dismissUndo,
                            onDismissError = review::dismissError,
                        )
                        PhoneReviewSheet(state = reviewState, handlers = reviewHandlers, rowOf = workRowOf)
                    }
                }
                Screen.Usage -> {
                    val usage = remember(repository, scope) { UsageViewModel(repository, container.usageActions, scope, credentials.canWrite) }
                    DisposableEffect(usage) {
                        usage.attach()
                        onDispose { usage.detach() }
                    }
                    val usageState by usage.state.collectAsState()
                    val usageHandlers = UsageHandlers(
                        onBack = { nav.back() },
                        onRefresh = { usage.refresh() },
                        onSelect = { usage.select(it) },
                        onOpenSession = nav::open,
                        onDismissError = usage::dismissError,
                        onRename = { uuid, name -> usage.rename(uuid, name); Unit },
                        onSetBlocks = { uuid, projects, orgs -> usage.setAccountBlocks(uuid, projects, orgs); Unit },
                        onAutoSwitch = { usage.setAutoSwitch(enabled = it); Unit },
                        onAutoSwitchContinue = { usage.setAutoSwitch(continueAfter = it); Unit },
                    )
                    OrbitUsageScreen(state = usageState, nowSeconds = epochSeconds(), handlers = usageHandlers)
                }
                Screen.Company -> {
                    val company = remember(repository, scope) { CompanyViewModel(repository, container.companyActions, scope) }
                    LaunchedEffect(company) { company.load() }
                    val companyState by company.state.collectAsState()
                    // An org's detail is drawn inside this screen: back closes it first.
                    BackHandler(enabled = companyState.openId != null) { company.close() }
                    val members = remember(repository, scope) { MembersViewModel(repository, container.memberActions, scope, credentials.canWrite) }
                    val membersState by members.state.collectAsState()
                    OrbitOrgsScreen(
                        state = companyState,
                        nowSeconds = epochSeconds(),
                        handlers = OrbitOrgsHandlers(
                            onBack = { if (!company.close()) nav.back() },
                            onRefresh = { company.refresh() },
                            onOpen = company::open,
                            onDismissError = company::dismissError,
                            onOpenSessions = { org -> sessions.showOrg(org); nav.select(Tab.Sessions) },
                            onOpenHosts = { nav.openFromMore(Screen.Hosts) },
                            onOpenMembers = { org: OrgDetail -> members.open(org); Unit }.takeIf { membersState.available },
                            onOpenAutomation = { automation.open(); Unit }.takeIf { automationState.available },
                            automationLine = automationLine(automationState.routines, automationState.paused),
                        ),
                    )
                    if (membersState.open) {
                        MembersSheet(
                            state = membersState,
                            nowSeconds = epochSeconds(),
                            handlers = MembersHandlers(
                                onClose = { members.close(); company.refresh() },
                                onSetRole = { m, role -> members.setRole(m, role) },
                                onRemove = { members.askRemove(it) },
                                onConfirmRemove = { members.remove(it) },
                                onCancelRemove = members::cancelRemove,
                                onDismissError = members::dismissError,
                            ),
                        )
                    }
                }
                is Screen.Repo -> key(current.sessionId) {
                    RepoRoute(
                        sessionId = current.sessionId,
                        container = container,
                        repository = repository,
                        credentials = credentials,
                        onBack = { nav.back() },
                    )
                }
                is Screen.Task -> key(current.taskId) {
                    TaskRoute(
                        taskId = current.taskId,
                        container = container,
                        repository = repository,
                        credentials = credentials,
                        knownGroups = myWork::knownGroups,
                        groupCounts = myWork::groupCounts,
                        knownEpics = myWork::knownEpics,
                        // The fleet's scope: a placement or a resume is not
                        // cancelled by backing out of the task.
                        callScope = scope,
                        onOpenSession = nav::open,
                        onStartHere = { nav.newSession(ticketKey = it) },
                        onOpenTask = nav::openTask,
                        onBack = { nav.back() },
                    )
                }
                Screen.Files -> {
                    DisposableEffect(files) {
                        files.attach()
                        onDispose { files.detach() }
                    }
                    val status by repository.status.collectAsState()
                    val filesHandlers = FilesHandlers(
                        onRefresh = { files.refresh() },
                        onTap = { files.tap(it) },
                        onCancelTransfer = files::cancelTransfer,
                        onHandOff = { files.handOff(it) },
                        onCloseOpened = files::closeOpened,
                        onRemove = if (filesState.canRemove) files::askRemove else null,
                        onConfirmRemove = { files.confirmRemove() },
                        onCancelRemove = files::cancelRemove,
                        onDismissError = files::dismissError,
                        onDismissNotice = files::dismissNotice,
                        onRetry = if (filesState.canRetry) ({ id: Long -> files.retry(id); Unit }) else null,
                        onOpenSession = nav::open,
                    )
                    val fileHosts by repository.hosts.collectAsState()
                    val reachable = remember(fileHosts) { fileHosts.associate { it.alias to it.reachable } }
                    OrbitFilesScreen(
                        state = filesState,
                        status = status,
                        handlers = filesHandlers,
                        // A host the hub does not list is not known to be gone.
                        hostReachable = { alias -> reachable[alias] ?: true },
                    )
                }
                Screen.Hosts -> {
                    val state by hosts.state.collectAsState()
                    val addHostState by addHost.state.collectAsState()
                    val hostCaps by repository.capabilities.collectAsState()
                    val hostSheet by hostDetail.state.collectAsState()
                    val onHostDetails = { alias: String -> hostDetail.open(alias); Unit }
                        .takeIf { hostCaps.probeHost || hostCaps.restoreSessions || hostCaps.discoverLost }
                    OrbitHostsScreen(
                        state = state,
                        nowSeconds = epochSeconds(),
                        handlers = OrbitHostsHandlers(
                            onRefresh = { hosts.refresh() },
                            onDismissError = hosts::dismissError,
                            onOpen = onHostDetails ?: { alias: String -> nav.showSessionsFor(alias); Unit },
                            onCheck = { alias: String -> hosts.check(alias); Unit }.takeIf { hostCaps.probeHost },
                            // The host's sheet runs the reboot plan's dry run and the lost-conversation scan on opening.
                            onRecovery = { alias: String -> hostDetail.open(alias); Unit }
                                .takeIf { (credentials.canWrite && hostCaps.restoreSessions) || hostCaps.discoverLost },
                            onAddHost = { addHost.open(); Unit }.takeIf { addHostState.available },
                        ),
                    )
                    if (hostSheet.alias != null) {
                        HostDetailSheet(
                            state = hostSheet,
                            nowSeconds = epochSeconds(),
                            handlers = HostDetailHandlers(
                                onClose = hostDetail::close,
                                onProbe = { hostDetail.probe() },
                                onCheck = { hostDetail.check() },
                                onShowSessions = { hostSheet.alias?.let { alias -> hostDetail.close(); nav.showSessionsFor(alias) } },
                                onCheckLost = { hostDetail.checkLost() },
                                onRestore = { hostDetail.restore() },
                                onResume = { c -> hostDetail.resume(c) { id -> hostDetail.close(); nav.open(id) } },
                                onResumeAnyway = { c -> hostDetail.resume(c, overLimitOk = true) { id -> hostDetail.close(); nav.open(id) } },
                                onDismissError = hostDetail::dismissError,
                                onRunWhenBack = hostDetail::runWhenBack,
                                onCancelWhenBack = hostDetail::cancelWhenBack,
                                onInstallAgent = { hostSheet.alias?.let { alias -> hostDetail.close(); installs.open(alias) }; Unit }
                                    .takeIf { credentials.canWrite && hostCaps.installAgent },
                            ),
                        )
                    }
                    // Back leaves the Radar first; a host being added is the hub's either way.
                    BackHandler(enabled = addHostState.open) { addHost.close() }
                    if (addHostState.open) {
                        AddHostScreen(
                            addHostState,
                            AddHostHandlers(
                                onClose = addHost::close,
                                onAdd = { addHost.add(it) },
                                onDismissError = addHost::dismissError,
                                onRescan = { addHost.rescan() },
                                // "tmux is missing" → Install agent (MobileInstall): the Radar gives way to the review.
                                onInstallAgent = { alias -> addHost.close(); installs.open(alias) },
                                onAddAddress = { addHost.addAddress(it) },
                            ),
                        )
                    }
                    val installState by installs.state.collectAsState()
                    val installHandlers = remember(installs) {
                        AgentInstallHandlers(onInstall = { installs.install() }, onClose = installs::close, onDismissError = installs::dismissError)
                    }
                    if (installState.reviewing) InstallAgentSheet(installState, installHandlers)
                    if (installState.installing) {
                        // Back leaves the install's screen first; the job runs on the hub either way.
                        BackHandler(enabled = installState.installing) { installs.close() }
                        InstallingScreen(installState, installHandlers)
                    }
                }
                Screen.Inbox -> {
                    val all by repository.sessions.collectAsState()
                    val access by repository.access.collectAsState()
                    val rows = remember(all, access) { inboxRows(all, access) }
                    val shared = remember(all, access) { sharedRows(all, access) }
                    val todayInbox by today.state.collectAsState()
                    val inboxList by sessions.state.collectAsState()
                    // The hub's version from its last `ready`: every reconnect
                    // names it, so an owner's upgrade under a running app shows
                    // without a fleet_health call each time Inbox opens (review r16).
                    val hubVersion by repository.hubVersion.collectAsState()
                    val mismatch = remember(hubVersion) { hubMismatch(container.appVersion, hubVersion) }
                    val inboxConnection = rememberPhoneConnection(inboxList.status)
                    val inboxState by inboxActions.state.collectAsState()
                    val inboxCaps by repository.capabilities.collectAsState()
                    val proposedList = remember(all, access, inboxState.setAside) { proposedRows(all, access, inboxState.setAside) }
                    // A mission that waits on a person is an Inbox row (G5.4): read the missions when the Inbox shows.
                    LaunchedEffect(missionsState.available) { if (missionsState.available) missions.refresh() }
                    // Whether Pause all holds an approved action (review w52-4): read once while one waits.
                    val actionsWait = agentActionsState.pending.isNotEmpty()
                    LaunchedEffect(actionsWait, automationState.available) {
                        if (actionsWait && automationState.available && automationState.paused == null) automation.refresh()
                    }
                    // So is a review a colleague asked of this person ("Ask for review…").
                    LaunchedEffect(Unit) { reviewRequestsVm.refresh() }
                    // And an agent's action: no frame says one arrived, so opening the
                    // Inbox reads them too, as well as each connect (review w46-4).
                    LaunchedEffect(agentActionsState.available) { agentActionsVm.refresh() }
                    // And a routine that failed (review w09-7).
                    LaunchedEffect(Unit) { failedRoutinesVm.refresh() }
                    val missionRows = remember(missionsState.missions, missionsState.available) {
                        if (missionsState.available) missionWaits(missionsState.missions) else emptyList()
                    }
                    InboxScreen(
                        rows = rows,
                        // The Working chip's own count: a stuck turn is under Needs you, not working (review w52-11).
                        running = remember(all) { runningRows(all).size },
                        proposed = proposedList.size,
                        paused = remember(all, access) { pausedRows(all, access).size },
                        proposedList = proposedList,
                        missionRows = missionRows,
                        onOpenMission = { missions.openOne(it) },
                        failedRoutines = failedRoutines,
                        onOpenRoutine = { automation.openRoutine(it) },
                        reviews = reviewRequestsState,
                        onReviewDone = { reviewRequestsVm.done(it) },
                        sessionTitle = { id -> all.firstOrNull { it.id == id }?.let { it.friendlyName ?: it.tmuxName } },
                        agentActions = agentActionsState,
                        onApproveAction = { a ->
                            approveGate.guard(approveLock, "Approve the agent's action") { agentActionsVm.approve(a, automationState.paused == true) }
                        },
                        onRejectAction = { agentActionsVm.reject(it) },
                        onApproveActions = { g ->
                            approveGate.guard(approveLock, "Approve all ${g.items.size}") { agentActionsVm.approveAll(g, automationState.paused == true) }
                        },
                        onRejectActions = { agentActionsVm.rejectAll(it) },
                        onDismissActionNotice = agentActionsVm::dismissNotice,
                        automationPaused = automationState.paused == true,
                        inbox = inboxState,
                        rowActions = { row ->
                            inboxRowActions(
                                row,
                                // A refused hub takes no write from here (review w89-3).
                                credentials.canWrite && inboxList.status !is ConnectionStatus.Refused,
                                inboxCaps.switchAccount,
                                row.accountUuid?.let(inboxList.accountUsage::get)?.limitAt(inboxList.nowSeconds, row.launchModel),
                                access.levelFor(row),
                            )
                        },
                        rowHandlers = InboxRowHandlers(
                            onRetry = { inboxActions.retry(it, inboxCaps.switchAccount) },
                            onProposeSwitch = { inboxActions.proposeSwitch(it, inboxCaps.switchAccount) },
                            onConfirmSwitch = { inboxActions.confirmSwitch(it, inboxCaps.switchAccount) },
                            onCancelSwitch = inboxActions::cancelSwitch,
                            onWait = inboxActions::waitForReset,
                            onNotWaiting = inboxActions::notWaiting,
                            onDismissNotice = inboxActions::dismissNotice,
                        ),
                        runningList = remember(all) { runningRows(all) },
                        doneTodayList = remember(all, inboxList.nowSeconds / 60) {
                            doneTodayRows(all, localMidnight(inboxList.nowSeconds, utcOffsetSeconds(inboxList.nowSeconds)))
                        },
                        nowSeconds = inboxList.nowSeconds,
                        live = inboxList.status is ConnectionStatus.Connected,
                        connection = inboxConnection,
                        refreshing = inboxList.refreshing,
                        onRefresh = {
                            sessions.refresh()
                            if (missionsState.available) missions.refresh()
                            reviewRequestsVm.refresh()
                            failedRoutinesVm.refresh()
                            // An action answered on another device leaves on a pull too (review w52-1).
                            agentActionsVm.refresh()
                        },
                        onOpenSession = nav::open,
                        // Today opens here, and from Control when asked about the day (TodayLink).
                        onOpenToday = if (todayInbox.available) ({ today.open() }) else null,
                        anchors = tourAnchors,
                        accountNames = inboxList.accountNames,
                        accountUsage = inboxList.accountUsage,
                        shared = shared,
                        topItems = fleetSettings.state.collectAsState().value.proposals.isNotEmpty(),
                        top = {
                            // Like every other tab (14.12): the hub's state once, at the top, and a failed pull with its Retry.
                            HubBanner(inboxConnection, asOf = inboxList.staleAt, onRetry = { sessions.refresh() })
                            ErrorBanner(inboxList.error, onDismiss = sessions::dismissError, onRetry = { sessions.refresh() })
                            mismatch?.let { m -> HubVersionBanner(m, onUpdate = nav::openUpdate.takeIf { updateState.available != null }) }
                            updateState.available?.let { UpdateInboxLine(it, onOpen = nav::openUpdate) }
                            // A change an agent proposed for the hub is an Inbox item, not a row 14 deep in Settings (14.17).
                            val proposed by fleetSettings.state.collectAsState()
                            for (p in proposed.proposals) {
                                ProposedChangeCard(
                                    p = p,
                                    descriptor = proposed.descriptors[p.key],
                                    canDecide = proposed.canWrite,
                                    busy = "#${p.id}" in proposed.busy,
                                    nowSeconds = inboxList.nowSeconds,
                                    onDecide = { id, apply -> fleetSettings.decide(id, apply) },
                                    error = proposed.proposalErrors[p.id],
                                )
                            }
                            TipFor(Tip.INBOX, help, helpSettings)
                        },
                    )
                }
                Screen.Control -> ControlTab(
                    control = control,
                    sessions = sessions,
                    repository = repository,
                    pullRequests = pullRequests,
                    today = today,
                    settingsCaps = settingsCaps,
                    container = container,
                    credentials = credentials,
                    nav = nav,
                    missionsState = missionsState,
                    missions = missions,
                    scope = scope,
                    help = help,
                    helpSettings = helpSettings,
                    autofixCanApply = autofixState.canApply,
                    // What the Inbox and the badge count beyond sessions (review 12-08 w52-7).
                    othersNeedYou = needYouCount(
                        0,
                        if (missionsState.available) missionWaits(missionsState.missions).size else 0,
                        agentActionsState.pending.size,
                        reviewRequestsState.asks.size,
                        failedRoutines.size,
                    ),
                )
                Screen.More -> {
                    val hostRows by repository.hosts.collectAsState()
                    val moreList by sessions.state.collectAsState()
                    val moreHubVersion by repository.hubVersion.collectAsState()
                    val moreStatus by repository.status.collectAsState()
                    LaunchedEffect(automationState.available) { if (automationState.available) automation.refresh() }
                    LaunchedEffect(debugDevicesState.available) { if (debugDevicesState.available) debugDevices.refresh() }
                    LaunchedEffect(autofixState.available) { if (autofixState.available) autofix.refresh() }
                    var askPauseAll by remember { mutableStateOf(false) }
                    if (askPauseAll) {
                        PauseAllQuestion(onPause = { askPauseAll = false; automation.setPaused(true) }, onDismiss = { askPauseAll = false })
                    }
                    MoreScreen(
                        subtitle = moreSubtitle(hubLabel(credentials.hub), credentials.canWrite, credentials.canAnswer),
                        footer = moreFooter(container.appVersion, moreHubVersion, hostRows, moreStatus is ConnectionStatus.Connected),
                        top = { updateState.available?.let { UpdateCard(it, container.appVersion, onOpen = nav::openUpdate) } },
                        entries = buildList {
                            add(MoreEntry("Hosts", hostsLine(hostRows)) { nav.openFromMore(Screen.Hosts) })
                            if (autofixState.available) {
                                // What fleet found broken, its fixes, and the fixes run today (autofix).
                                add(MoreEntry("Problems & fixes", autofixLine(autofixState)) { autofix.open() })
                            }
                            if (settingsCaps.usage || settingsCaps.accounts) {
                                val usageLine = accountsLine(moreList.accountUsage.values, moreList.nowSeconds) { uuid -> moreList.accountNames[uuid] }
                                add(MoreEntry("Accounts and usage", usageLine ?: "Quotas, and estimated spend by host and day") { nav.openUsage() })
                            }
                            if (automationState.available) {
                                // Routines, their runs and Pause all (8.9); Missions open from inside.
                                // Pause all is the row's own button (MobileNav), and asks first.
                                val pauseWord = automationRowAction(automationState)
                                add(
                                    MoreEntry(
                                        "Automation",
                                        automationLine(automationState.routines, automationState.paused, automationState.spentToday),
                                        action = pauseWord?.let { word ->
                                            MoreAction(word) {
                                                if (automationState.paused == true) {
                                                    automation.setPaused(false)
                                                } else {
                                                    askPauseAll = true
                                                }
                                                Unit
                                            }
                                        },
                                    ) { automation.open() },
                                )
                            } else if (missionsState.available) {
                                add(MoreEntry("Automation", "Missions, and Pause all") { nav.openMissions() })
                            }
                            if (trackersState.available) {
                                // The owner's trusted phone manages the hub's trackers (14.20, contract 13).
                                add(MoreEntry("Trackers", "Jira, GitHub, Linear, Asana") { nav.openTrackers() })
                            }
                            if (debugDevicesState.available) {
                                // Test phones on the hosts (11.10), not the people's own devices.
                                add(MoreEntry("Debug devices", devicesLine(debugDevicesState.devices)) { debugDevices.open() })
                            }
                            if (filesState.available) {
                                val line = if (filesState.loaded) filesLine(filesState.files.size, filesState.transfer) else "Files sessions sent to the hub"
                                add(MoreEntry("Files", line) { nav.openFromMore(Screen.Files) })
                            }
                            if (orgDirectory.orgs.isNotEmpty()) {
                                add(MoreEntry("Organisations", orgDirectory.orgs.values.joinToString(" · ") { it.name }) { nav.openCompany() })
                            }
                            add(
                                MoreEntry(
                                    "Learn",
                                    "${help.lessonsDone.count { id -> LESSONS.any { it.id == id } }} of ${LESSONS.size} lessons · practice fleet",
                                ) { nav.openLearn() },
                            )
                            add(MoreEntry("Settings", "This phone, the hub, fleet settings") { nav.openFromMore(Screen.Settings) })
                        },
                    )
                }
                Screen.Learn -> {
                    val fleet by fleetSettings.state.collectAsState()
                    LearnScreen(
                        help = help,
                        guides = if (settingsCaps.fleetSettings) guidePages(fleet.pages) else emptyList(),
                        onBack = { nav.back() },
                        onPractice = { practice.reset(); nav.openPractice() },
                        onLesson = helpSettings::startLesson,
                        onGuide = nav::openGuide,
                        tip = { TipFor(Tip.LEARN, help, helpSettings) },
                    )
                }
                Screen.Missions -> {
                    val agentState by agent.state.collectAsState()
                    LaunchedEffect(Unit) { missions.refresh() }
                    OrbitMissionsScreen(
                        state = missionsState,
                        nowSeconds = epochSeconds(),
                        handlers = OrbitMissionsHandlers(
                            onBack = { nav.back() },
                            onRefresh = { missions.refresh() },
                            onOpen = { missions.openOne(it) },
                            onPauseAll = if (missionsState.canPauseAll) ({ missions.pauseAll(); Unit }) else null,
                            onNewInControl = if (agentState.available) ({ agent.open(); Unit }) else null,
                            onDismissError = missions::dismissError,
                            onDismissControlError = agent::dismissError,
                        ),
                        controlWaking = agentState.waking,
                        controlError = agentState.error,
                    )
                }
                Screen.Trackers -> {
                    LaunchedEffect(trackersState.available) { trackers.load() }
                    // Back walks the wizard a step at a time, then out of it, before leaving Trackers.
                    BackHandler(enabled = trackersState.wizard != null) { trackers.back() }
                    OrbitTrackersScreen(
                        state = trackersState,
                        nowSeconds = epochSeconds(),
                        handlers = OrbitTrackersHandlers(
                            onBack = { nav.back() },
                            onRefresh = { trackers.load() },
                            onConnect = trackers::startConnect,
                            onTest = { trackers.test(it) },
                            onSignInAgain = trackers::signInAgain,
                            onRemove = trackers::askRemove,
                            onConfirmRemove = { trackers.confirmRemove() },
                            onCancelRemove = trackers::cancelRemove,
                            onDismissError = trackers::dismissError,
                            onDismissNotice = trackers::dismissNotice,
                            wizard = TrackerWizardHandlers(
                                onSite = trackers::editSite,
                                onProvider = trackers::chooseProvider,
                                onEmail = trackers::editEmail,
                                onSecret = trackers::editSecret,
                                onNext = trackers::next,
                                onConnect = { trackers.connect() },
                                onBack = trackers::back,
                                onClose = trackers::requestClose,
                                onKeepEditing = trackers::keepEditing,
                                onDiscard = trackers::closeWizard,
                            ),
                        ),
                    )
                }
                Screen.Practice -> {
                    // Back closes the sample session first, then leaves the practice fleet.
                    BackHandler(enabled = practiceState.open != null) { practice.back() }
                    PracticeScreen(
                        practice = practice,
                        state = practiceState,
                        onLeave = { nav.back() },
                        tip = { TipFor(Tip.QUESTION, help, helpSettings) },
                    )
                }
                is Screen.Guide -> {
                    val fleet by fleetSettings.state.collectAsState()
                    val guideNames by repository.accountNames.collectAsState()
                    val guideUsage by repository.accountUsage.collectAsState()
                    val page = fleet.pages.firstOrNull { it.id == current.pageId }
                    if (page == null) {
                        // A restored Guide waits for the pages read; only a
                        // read that lacks the page backs out (review w05-1).
                        if (fleet.loaded) LaunchedEffect(current) { nav.back() }
                    } else {
                        GuideScreen(
                            page = page,
                            state = fleet,
                            onBack = { nav.back() },
                            onSet = fleetSettings::set,
                            onRefuse = fleetSettings::refuse,
                            onDecide = { id, apply -> fleetSettings.decide(id, apply) },
                            onConfirm = fleetSettings::confirm,
                            onCancelConfirm = fleetSettings::cancelConfirm,
                            usage = guideMeters(guideNames, guideUsage, epochSeconds()),
                        )
                    }
                }
                Screen.Update -> UpdateScreen(
                    state = updateState,
                    appVersion = container.appVersion,
                    handlers = UpdateHandlers(
                        onBack = { nav.back() },
                        onDownload = updates::download,
                        onPause = updates::pause,
                        onCancel = updates::cancel,
                        onInstall = updates::install,
                        onRetry = updates::retry,
                        onReset = updates::reset,
                    ),
                )
                // Its own function: inline, it pushed FleetRoute's content lambda
                // past the JVM's 64 KB method limit ("Method too large").
                Screen.Settings -> SettingsRoute(
                    container = container,
                    repository = repository,
                    scope = scope,
                    nav = nav,
                    settings = settings,
                    fleetSettings = fleetSettings,
                    settingsCaps = settingsCaps,
                    orgDirectory = orgDirectory,
                    updates = updates,
                    updateState = updateState,
                    help = help,
                    helpSettings = helpSettings,
                    practice = practice,
                )
            }
            help.lesson?.let { (lesson, step) ->
                val lessonAgent by agent.state.collectAsState()
                LessonBar(
                    lesson = lesson,
                    step = step,
                    onNext = helpSettings::nextStep,
                    onEnd = helpSettings::endLesson,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    // On the New bar a Control step's prompts open the coordinator
                    // with the prompt in its composer; nothing is sent (14.22).
                    onPrompt = if (lessonAgent.available) ({ prompt: String -> agent.open(fill = prompt); Unit }) else null,
                    promptWaking = lessonAgent.waking,
                    promptError = lessonAgent.error,
                    onDismissPromptError = agent::dismissError,
                )
            }
            BackHandler(enabled = whatsNew != null) { whatsNew = null }
            whatsNew?.let { news ->
                WhatsNewScreen(
                    whatsNew = news,
                    backLabel = "Back to Inbox",
                    onBack = { whatsNew = null },
                )
            }
            // Today (with its Tidy) and Missions open from Inbox, Control and More on the New bar
            // as well as from the Sessions header, so they are drawn over any tab.
            val todayOverlay by today.state.collectAsState()
            val todaySessions by repository.sessions.collectAsState()
            val todayAccess by repository.access.collectAsState()
            val todayOrg by sessions.orgFilter.collectAsState()
            if (todayOverlay.open) {
                TodaySheet(
                    state = todayOverlay,
                    handlers = TodayHandlers(
                        onClose = today::close,
                        onRefresh = { today.refresh() },
                        onOpenSession = today::openSession,
                        onDismissError = today::dismissError,
                        onToggleSection = today::toggleSection,
                        onSetHost = today::setHost,
                        onToggleTicketsOnly = today::toggleTicketsOnly,
                        onClearFilters = today::clearFilters,
                        onOpenTidy = { today.close(); tidy.open(); Unit }.takeIf { tidyState.available },
                        onOpenMission = { id: Long -> today.close(); missions.openOne(id); Unit }.takeIf { missionsState.available },
                    ),
                    // Waiting on me is the Inbox's own list, so the counts agree.
                    // Cut to the Sessions list's org filter, as the digest
                    // beside it is (review w40-3).
                    waitingNow = inboxRows(todaySessions, todayAccess).let { rows -> todayOrg?.let { org -> rows.filter { it.orgOf == org } } ?: rows },
                    nowSeconds = epochSeconds(),
                    // The header's count is the badge's own (review w09-6).
                    needYou = needYouCount(
                        inboxRows(todaySessions, todayAccess).size,
                        if (missionsState.available) missionWaits(missionsState.missions).size else 0,
                        agentActionsState.pending.size,
                        reviewRequestsState.asks.size,
                        failedRoutines.size,
                    ),
                )
            }
            if (tidyState.open) {
                val tidyHandlers = TidyHandlers(
                    onClose = tidy::close,
                    onToggle = tidy::toggle,
                    onChoose = tidy::choose,
                    onApply = { tidy.apply() },
                    onOpenSession = { id -> tidy.close(); nav.openFrom(id, SessionsSheet.Tidy) },
                    onDismissReopened = { tidy.dismissReopened(it) },
                    onDismissError = tidy::dismissError,
                    onRetry = { tidy.refresh() },
                )
                // New (redesign 14.15): nothing ticked, the outcome per session with Undo and Retry.
                PhoneTidySheet(
                    state = tidyState,
                    handlers = PhoneTidyHandlers(tidy = tidyHandlers, onUndo = { tidy.undo(it) }, onRetry = { tidy.retry(it) }),
                )
            }
            if (automationState.open) {
                AutomationSheet(
                    state = automationState,
                    nowSeconds = epochSeconds(),
                    agents = agentActionsState,
                    handlers = AutomationHandlers(
                        onClose = automation::close,
                        onTab = { tab ->
                            automation.show(tab)
                            // The agents' rules come with the Inbox's status read.
                            if (tab == AutomationTab.Agents) agentActionsVm.refresh()
                        },
                        onRevokeRule = { agentActionsVm.revoke(it) },
                        onRunRule = { rule, form -> agentActionsVm.run(rule, form) },
                        onRefreshAgents = { agentActionsVm.refresh() },
                        onSelect = { automation.select(it) },
                        onBack = automation::back,
                        onOpenRun = { automation.openRun(it) },
                        onCloseRun = automation::closeRun,
                        onRefreshRun = { automation.refreshRun() },
                        onToggle = { automation.toggle(it) },
                        onSaveMemory = { notebook, text, done -> automation.saveMemory(notebook, text, done) },
                        onSetPaused = { automation.setPaused(it) },
                        onOpenSession = { id -> automation.close(); nav.open(id) },
                        onOpenMissions = if (missionsState.available) {
                            {
                                automation.close()
                                // The Missions screen (14.16).
                                nav.openMissions()
                                Unit
                            }
                        } else {
                            null
                        },
                        onDismissError = automation::dismissError,
                    ),
                )
            }
            if (autofixState.open) {
                AutofixSheet(
                    state = autofixState,
                    nowSeconds = epochSeconds(),
                    handlers = AutofixHandlers(
                        onClose = autofix::close,
                        onScan = { autofix.scan() },
                        onApply = { autofix.apply(it) },
                        onLater = { autofix.later(it) },
                        onDismissError = autofix::dismissError,
                        loginFor = { f -> autofixLogin(f, repository.sessions.value, repository.hosts.value) },
                        sessionFor = { f -> autofixSession(f, repository.sessions.value) },
                        onOpenSession = { id ->
                            autofix.close()
                            nav.open(id)
                        },
                    ),
                )
            }
            if (debugDevicesState.open) {
                DebugDevicesSheet(
                    state = debugDevicesState,
                    nowSeconds = epochSeconds(),
                    handlers = DebugDevicesHandlers(
                        onClose = debugDevices::close,
                        onScan = { debugDevices.scan() },
                        onPress = { d, move -> debugDevices.press(d, move) },
                        onCloseLogs = debugDevices::closeLogs,
                        onDismissError = debugDevices::dismissError,
                    ),
                )
            }
            if (missionsState.open) {
                MissionsSheet(
                    state = missionsState,
                    handlers = MissionsHandlers(
                        onClose = missions::close,
                        onRefresh = { missions.refresh() },
                        // "‹ Missions" goes to the Missions screen, never
                        // the sheet's own list (review w21-12).
                        onBack = {
                            missions.close()
                            if (screen != Screen.Missions) nav.openMissions()
                        },
                        onStart = { missions.start(it) },
                        onDecide = { card, ok, note ->
                            if (ok) approveGate.guard(approveLock, "Approve the mission's request") { missions.decide(card, true, note) } else missions.decide(card, false, note)
                        },
                        onTogglePause = { missions.togglePause() },
                        onDiscardDraft = { missions.discardDraft() },
                        onDismissError = missions::dismissError,
                        onApproveSpend = { ask -> approveGate.guard(approveLock, "Approve the mission's spend") { missions.approveSpend(ask, epochSeconds()) } },
                        onDenySpend = { missions.denySpend(it) },
                        onSignGrant = { level, hours, budget -> approveGate.guard(approveLock, "Sign the mission's grant") { missions.signGrant(level, hours, budget) } },
                        onRetryItem = { missions.retryItem(it) },
                        // A task opens as the Work view opens one; only where the hub serves it.
                        onOpenItem = if (workState.available) {
                            { id: Long -> leaveMission(); nav.openTask("item:$id") }
                        } else {
                            null
                        },
                        onOpenSession = { id -> leaveMission(); nav.open(id) },
                        steer = missionsState.detail?.mission?.let { m ->
                            val steerRows by repository.sessions.collectAsState()
                            val steerStatus by repository.status.collectAsState()
                            val controlNow by control.state.collectAsState()
                            LaunchedEffect(Unit) { control.ensureKnown() }
                            MissionSteerUi(
                                blocked = remember(steerRows, steerStatus, controlNow.sessionId) { steer.blocked(steerRows, steerStatus) },
                                sending = steerState.sending == m.id,
                                sent = steerState.receipts.filter { it.missionId == m.id },
                                error = steerState.errorOn(m.id),
                                onSend = { text -> steer.send(m, text); Unit },
                                onDismissError = steer::dismissError,
                                delivered = steerState.delivered[m.id] ?: 0,
                                busy = steer.busy(steerRows),
                            )
                        },
                    ),
                )
            }
        }
    }
    }
    SignInSheet(signInState, signIn)
    // The tour runs on the real Inbox, over the bar as well, and stops for nothing else.
    val stop = help.tourStop
    if (stop != null && screen == Screen.Inbox && !fleetCheck && !importing) {
        TourOverlay(stop, tourAnchors, onNext = helpSettings::nextStop, onSkip = helpSettings::skipTour)
    }
    // Once, after pairing and the fleet check: how much help.
    if (help.mode == null && !fleetCheck && !importing && whatsNew == null) {
        HelpPicker(
            onPick = { mode -> helpSettings.pick(mode, tourHere = screen == Screen.Inbox) },
            onPracticeFirst = { mode ->
                helpSettings.pick(mode, tourHere = false)
                practice.reset()
                nav.openPractice()
            },
        )
    }
    // Over the whole fleet, in App's Box: the first connection after a pair.
    if (fleetCheck) {
        val status by repository.status.collectAsState()
        val checkHosts by repository.hosts.collectAsState()
        FleetCheck(
            status = status,
            hub = hubLabel(credentials.hub),
            clientName = credentials.name,
            exitLabel = FullscreenWait.FleetCheck.exitLabel,
            onDone = {
                // A connected check is followed by the first import while
                // the hub still has hosts it never read.
                importing = status is ConnectionStatus.Connected &&
                    firstImportProgress(checkHosts) != null
                onFleetCheckDone()
            },
        )
    }
    // Then, once after a pair, the Galaxy while the hub reads the fleet for the first time.
    if (importing && !fleetCheck) {
        val importHosts by repository.hosts.collectAsState()
        val importSessions by repository.sessions.collectAsState()
        FirstImport(hosts = importHosts, sessions = importSessions.size, onDone = { importing = false })
    }
    // The help picker, the fleet check and the first import cover the whole
    // fleet and close only through their own buttons: back under them would
    // pop a screen nobody can see (review r09 F8).
    BackHandler(enabled = fleetCheck || importing || (help.mode == null && whatsNew == null)) {}
}

/** Settings, over More: This phone and the hub's pages. */
// Opted in here for BackHandler, as FleetRoute is.
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SettingsRoute(
    container: AppContainer,
    repository: FleetRepository,
    scope: CoroutineScope,
    nav: Navigator,
    settings: SettingsViewModel,
    fleetSettings: FleetSettingsViewModel,
    settingsCaps: HubCapabilities,
    orgDirectory: OrgDirectory,
    updates: UpdateViewModel,
    updateState: UpdateState,
    help: HelpState,
    helpSettings: HelpSettings,
    practice: PracticeFleet,
) {
    val state by settings.state.collectAsState()
    val fleet by fleetSettings.state.collectAsState()
    // On opening, not at construction: this view model lives
    // as long as the paired UI does, and a hub upgraded in
    // the meantime would otherwise be reported at whatever
    // version it ran when the app started.
    LaunchedEffect(settings) { settings.load() }
    val fleetPageOpen = settingsCaps.fleetSettings && fleet.openPage != null
    val fleetSection: @Composable () -> Unit = {
        if (settingsCaps.fleetSettings) {
            FleetSettingsSection(
                state = fleet,
                clientName = state.clientName,
                onOpen = fleetSettings::open,
                onBack = { fleetSettings.back() },
                onSet = fleetSettings::set,
                onRefuse = fleetSettings::refuse,
                onDecide = { id, apply -> fleetSettings.decide(id, apply) },
                onConfirm = fleetSettings::confirm,
                onCancelConfirm = fleetSettings::cancelConfirm,
                onHistory = { fleetSettings.showHistory(it) },
                onCloseHistory = fleetSettings::closeHistory,
                onRetry = { fleetSettings.load() },
                onDismissError = fleetSettings::dismissLoadError,
                batch = FieldBatch(
                    onStage = fleetSettings::stage,
                    onType = fleetSettings::type,
                    onReset = fleetSettings::reset,
                ),
                pageHead = { pageId ->
                    // Decisions (Jev) opens with who opted in and what Jev may do (14.17).
                    if (pageId == DECISIONS_PAGE) {
                        val jevOrgs = remember(repository, scope) { CompanyViewModel(repository, container.companyActions, scope) }
                        LaunchedEffect(jevOrgs) { jevOrgs.load() }
                        val orgsState by jevOrgs.state.collectAsState()
                        DecisionsHead(orgsState.orgs, fleet.decideWeek)
                    }
                },
            )
        }
    }
    val fleetSaveBar: @Composable () -> Unit = {
        if (settingsCaps.fleetSettings) {
            FleetSaveBar(
                state = fleet,
                onSave = { fleetSettings.save() },
                onDiscard = fleetSettings::discard,
                onUndo = fleetSettings::undo,
                onDismissUndo = fleetSettings::dismissUndo,
            )
        }
    }
    val onOpenUsage = nav::openUsage.takeIf { settingsCaps.usage || settingsCaps.accounts }
    val onOpenCompany = nav::openCompany.takeIf { orgDirectory.orgs.isNotEmpty() }
    // The Orbit settings (redesign 14.11): This phone and the
    // desktop's groups over the hub's pages. Back closes an
    // open page first, then the group, then leaves Settings.
    val place by settings.place.collectAsState()
    val theme by container.phone.theme.collectAsState()
    val motion by container.phone.motion.collectAsState()
    val notifyKinds by container.phone.notifyKinds.collectAsState()
    val quiet by container.phone.quiet.collectAsState()
    val lockOn by container.phone.lock.collectAsState()
    val workTap by container.phone.workTap.collectAsState()
    val contrast by container.phone.contrast.collectAsState()
    val accent by container.phone.accent.collectAsState()
    val gate = rememberBiometricGate()
    BackHandler(enabled = fleetPageOpen || place != SettingsPlace.Home) {
        if (!fleetSettings.back()) settings.back()
    }
    OrbitSettingsScreen(
        place = place,
        input = OrbitSettingsInput(
            settings = state,
            fleet = fleet.takeIf { settingsCaps.fleetSettings },
            theme = theme,
            notifyKinds = notifyKinds,
            updateMode = updateState.mode.takeIf { updateState.supported },
            updateCheck = updateState.manual,
            lock = lockOn,
            motion = motion,
            quiet = quiet,
            workTap = workTap,
            contrast = contrast,
            accent = accent,
        ),
        handlers = OrbitSettingsHandlers(
            onOpen = settings::open,
            onBack = { if (!fleetSettings.back()) settings.back() },
            onOpenPage = fleetSettings::open,
            onSetTheme = container.phone::setTheme,
            onSetMotion = container.phone::setMotion,
            onSetContrast = container.phone::setContrast,
            onSetAccent = container.phone::setAccent,
            onSetWorkTap = container.phone::setWorkTap,
            onSetNotify = container.phone::setNotify,
            onSetQuiet = container.phone::setQuiet,
            onSetUpdateMode = updates::setMode,
            onCheckUpdates = { updates.checkNow() },
            // Either way, only once the check has passed.
            onSetLock = if (gate.available) {
                { on: Boolean -> gate.ask(if (on) "Turn on the lock" else "Turn off the lock") { ok -> if (ok) container.phone.setLock(on) } }
            } else {
                null
            },
            onForget = { settings.forget() },
            onMoveHub = settings::moveHub,
            onDismissMoveError = settings::dismissMoveError,
            onDismissError = settings::dismissError,
            onOpenUsage = onOpenUsage,
            onOpenCompany = onOpenCompany,
            onRetryFleet = { fleetSettings.load() },
            onDismissFleetError = fleetSettings::dismissLoadError,
        ),
        fleetPageOpen = fleetPageOpen,
        fleetPage = fleetSection,
        notifier = container.notifier,
        fleetSaveBar = fleetSaveBar,
        thisPhoneExtras = {
            HelpSettingsSection(
                help = help,
                settings = helpSettings,
                tourAvailable = true,
                onTour = { helpSettings.startTour(); nav.select(Tab.Inbox) },
                onPractice = { practice.reset(); nav.openPractice() },
            )
        },
    )
}

/** A destination on the New bar, keyed by its [Tab] name so `Navigator.select` can take it back. */
private fun newBarItem(tab: Tab): BottomBarItem = when (tab) {
    Tab.Inbox -> BottomBarItem(tab.name, "Inbox", OrbitIcons.Inbox)
    Tab.Sessions -> BottomBarItem(tab.name, "Sessions", OrbitIcons.Sessions)
    Tab.Control -> BottomBarItem(tab.name, "Control", OrbitIcons.Control)
    Tab.Work -> BottomBarItem(tab.name, "Work", OrbitIcons.Work)
    Tab.More -> BottomBarItem(tab.name, "More", OrbitIcons.More)
}

// The wizard's `BackHandler`; see the opt-in note on `FleetRoute`.
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun NewSessionRoute(
    initialHost: String?,
    ticketKey: String?,
    initialProject: Long? = null,
    container: AppContainer,
    repository: FleetRepository,
    credentials: Credentials,
    callScope: CoroutineScope,
    onCreated: (Long) -> Unit,
    onBack: () -> Unit,
    onFromTicket: (() -> Unit)? = null,
) {
    val scope = rememberWorkScope()
    val vm = remember(repository, scope) {
        NewSessionViewModel(
            fleet = repository,
            actions = container.newSessionActions,
            scope = scope,
            canWrite = credentials.canWrite,
            initialHost = initialHost,
            onCreated = onCreated,
            callScope = callScope,
            ticketKey = ticketKey,
            workActions = container.workActions,
            // A first message the hub would not keep waits in the new session's box.
            drafts = container.drafts,
        )
    }
    val state by vm.state.collectAsState()
    LaunchedEffect(vm, initialProject) { initialProject?.let(vm::selectProject) }
    // What was typed comes back after Android killed the process (review
    // w17-7): read before the first SideEffect below writes this form's own.
    var typedMessage by rememberSaveable { mutableStateOf("") }
    var typedBranch by rememberSaveable { mutableStateOf("") }
    var typedName by rememberSaveable { mutableStateOf("") }
    // The branch's switches with it, or it comes back into a hidden field (review w05-7).
    var typedNewWorktree by rememberSaveable { mutableStateOf(false) }
    var typedStartFrom by rememberSaveable { mutableStateOf("") }
    val restored = remember(vm) { Triple(typedMessage, typedBranch, typedName) }
    val restoredSwitches = remember(vm) { typedNewWorktree to StartFrom.entries.firstOrNull { it.name == typedStartFrom } }
    LaunchedEffect(vm) { vm.restoreTyped(restored.first, restored.second, restored.third, restoredSwitches.first, restoredSwitches.second) }
    SideEffect {
        typedNewWorktree = state.newWorktree
        typedStartFrom = state.startFrom.name
        // A saved state has a size limit; a paste past this is not kept.
        typedMessage = state.firstMessage.takeIf { it.length <= 16_000 }.orEmpty()
        typedBranch = state.branch
        typedName = state.friendlyName
    }
    // The wizard step lives here so its back gesture is one of
    // `App`'s handlers: on Project or Review it goes one step back; on Where
    // (and while a start runs, which is safe to leave) `nav.back()` leaves.
    var wizardStep by remember { mutableStateOf(WizardStep.Where) }
    BackHandler(enabled = wizardStep.previous != null && !state.creating) { wizardStep.previous?.let { wizardStep = it } }
    // Leaving from the first step asks first when something was typed (review r09 B5).
    var askDiscard by remember { mutableStateOf(false) }
    BackHandler(enabled = wizardStep.previous == null && !state.creating && newSessionTyped(state)) { askDiscard = true }
    val leave: () -> Unit = { if (!state.creating && newSessionTyped(state)) askDiscard = true else onBack() }
    // "A ticket" leaves the form as Cancel does: the same question first (review w17-8).
    var askDiscardForTicket by remember { mutableStateOf(false) }
    val toTicket: (() -> Unit)? = onFromTicket?.let { go -> { if (!state.creating && newSessionTyped(state)) askDiscardForTicket = true else go() } }
    val tools = remember(repository, scope) { ProjectToolsViewModel(repository, container.projectActions, scope, credentials.canWrite) }
    val toolsState by tools.state.collectAsState()
    LaunchedEffect(tools, state.host, state.projectId) { tools.loadWorktrees(state.host, state.projectId) }
    // A picked worktree that is no longer in the list (deleted here or elsewhere) is not sent (review w17-4).
    LaunchedEffect(toolsState.worktrees, state.worktreeId) {
        if (worktreeGone(state.worktreeId, toolsState.worktrees)) vm.selectWorktree(null)
    }
    // Add a project resumes on the person's other device where the hub keeps wizards.
    val addDraftsListed = repository.capabilities.collectAsState().value.wizardState
    // Add a project's own steps (redesign 14.20), over the wizard: back on
    // Where goes to Source, on Source closes it, and while a clone runs it
    // leaves the clone running in the background.
    var addStep by remember { mutableStateOf(AddProjectStep.Source) }
    var addTyped by remember { mutableStateOf(false) }
    var askDiscardAdd by remember { mutableStateOf(false) }
    val closeAdd: () -> Unit = { if (!toolsState.adding && addTyped) askDiscardAdd = true else tools.closeAdd() }
    BackHandler(enabled = toolsState.addingOn != null) {
        if (!toolsState.adding && addStep == AddProjectStep.Where) addStep = AddProjectStep.Source else closeAdd()
    }
    NewSessionWizard(
        state = state,
        onBack = leave,
        onSelectHost = vm::selectHost,
        onProjectQuery = vm::onProjectQuery,
        onSelectProject = vm::selectProject,
        onNewWorktree = vm::setNewWorktree,
        onBranchChange = vm::onBranchChange,
        onBaseBranchChange = vm::onBaseBranchChange,
        onFriendlyNameChange = vm::onFriendlyNameChange,
        onCreate = { vm.create() },
        onDismissError = vm::dismissError,
        // An agent the hub could not match to a row yet has no screen to
        // open: back to the list, where it appears with the next pass.
        onStartBackground = { name, prompt, options -> vm.startBackground(name, prompt, options) { onBack() } },
        tools = toolsState,
        toolHandlers = ProjectToolsHandlers(
            onOpenAdd = {
                addStep = AddProjectStep.Source
                tools.openAdd(it)
            },
            onCloseAdd = tools::closeAdd,
            onClone = { url -> tools.clone(url, vm::selectProject) },
            onCreate = { owner, repo, onGithub -> tools.create(owner, repo, onGithub, vm::selectProject) },
            onConfirmCreate = { tools.confirmCreate(vm::selectProject) },
            onCancelCreate = tools::cancelCreate,
            onDeleteWorktree = { tools.deleteWorktree(it) },
            onDismissError = tools::dismissError,
        ),
        onSelectWorktree = vm::selectWorktree,
        multiStart = MultiStartHandlers(
            onToggle = vm::toggleAlsoIn,
            onConfirm = { vm.confirmMultiStart() },
            onCancel = vm::cancelMultiStart,
            onOpen = vm::openStarted,
            onDone = vm::dismissResult,
        ),
        step = wizardStep,
        onStep = { wizardStep = it },
        addStep = addStep,
        addHandlers = AddProjectHandlers(
            onStep = { addStep = it },
            onChooseHost = tools::chooseHost,
            onClone = { url -> tools.clone(url, vm::selectProject) },
            onAdopt = { path -> tools.adopt(path, vm::selectProject) },
            onCreate = { owner, repo, onGithub -> tools.create(owner, repo, onGithub, vm::selectProject) },
            onClose = closeAdd,
            onDismissError = tools::dismissError,
            onTyped = { addTyped = it },
            drafts = container.wizardDrafts.takeIf { addDraftsListed },
        ),
        onFromTicket = toTicket,
        extras = NewSessionExtras(
            onStartFrom = vm::setStartFrom,
            onFirstMessage = vm::onFirstMessageChange,
            onPlanFirst = vm::onPlanFirstChange,
            onPickLogin = vm::pickLogin,
            onTicketBranch = vm::onTicketBranchChange,
            onClearDraft = vm::clearBranchDraft,
            onRegenerateDraft = { vm.regenerateBranchDraft() },
            onChangeProposedHost = vm::changeProposedHost,
        ),
    )
    if (askDiscard) {
        DiscardSheet(onKeep = { askDiscard = false }, onDiscard = { askDiscard = false; onBack() })
    }
    if (askDiscardForTicket) {
        DiscardSheet(onKeep = { askDiscardForTicket = false }, onDiscard = { askDiscardForTicket = false; onFromTicket?.invoke() })
    }
    if (askDiscardAdd) {
        DiscardSheet(onKeep = { askDiscardAdd = false }, onDiscard = { askDiscardAdd = false; addTyped = false; tools.closeAdd() })
    }
}

@Composable
private fun TaskRoute(
    taskId: String,
    container: AppContainer,
    repository: FleetRepository,
    credentials: Credentials,
    knownGroups: () -> List<GroupRef>,
    groupCounts: () -> Map<String, Int>,
    knownEpics: () -> List<dev.claudefleet.mobile.model.EpicFacet> = { emptyList() },
    callScope: CoroutineScope,
    onOpenSession: (Long) -> Unit,
    onStartHere: (String) -> Unit,
    onOpenTask: (String) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberWorkScope()
    val vm = remember(taskId, repository, scope) {
        TaskViewModel(
            taskId = taskId,
            fleet = repository,
            actions = container.workActions,
            scope = scope,
            // `work_link` is not readonly; the view model checks the hub's
            // list of actions as well.
            canWrite = credentials.canWrite,
            knownGroups = knownGroups,
            groupCounts = groupCounts,
            knownEpics = knownEpics,
            onOpenSession = onOpenSession,
            onStartHere = onStartHere,
            onOpenTask = onOpenTask,
            callScope = callScope,
            commentDrafts = container.taskCommentDrafts,
        )
    }
    val state by vm.state.collectAsState()
    val status by repository.status.collectAsState()
    val handlers = TaskHandlers(
        onBack = onBack,
        onRefresh = { vm.refresh() },
        onOpenSession = vm::openSession,
        onContinue = { vm.continueWork() },
        onStartHere = vm::startHere,
        onOpenPlace = vm::openPlace,
        onClosePlace = vm::closePlace,
        onPlace = { group, note -> vm.place(group, note) },
        onClearPlacement = { vm.clearPlacement() },
        onDismissError = vm::dismissError,
        onSummarize = { vm.summarize(it) },
        onDismissSummary = vm::dismissSummary,
        onOpenEdit = vm::openEdit,
        onCloseEdit = vm::closeEdit,
        onSaveEdit = { vm.saveEdit(it) },
        onSetStatus = { vm.setStatus(it) },
        onOpenParent = vm::openParent,
        onOpenChild = vm::openChild,
        onOpenSubtask = vm::openSubtask,
        onCloseSubtask = vm::closeSubtask,
        onAddSubtask = { title, notes, due -> vm.addSubtask(title, notes, due) },
        onRunCheck = { vm.runCheck() },
        onAcceptCheck = { vm.acceptCheck(it) },
        onSetCheck = { mode, command -> vm.setCheck(mode, command) },
        onOpenPromote = vm::openPromote,
        onClosePromote = vm::closePromote,
        onPromote = { target, container -> vm.promote(target, container) },
        onCommentDraft = vm::setCommentDraft,
        onComment = { vm.comment(it) },
        onDeleteComment = { vm.deleteComment(it) },
        onOpenFile = vm::openFile,
        onCloseFile = vm::closeFile,
        onFileUnder = { vm.fileUnder(it) },
        onMakeFollowup = { vm.makeFollowup(it) },
    )
    val rows by repository.sessions.collectAsState()
    PhoneTaskScreen(
        state = state,
        status = status,
        nowSeconds = epochSeconds(),
        rowOf = { id -> rows.firstOrNull { it.id == id } },
        handlers = PhoneTaskHandlers(
            task = handlers,
            onLink = { vm.confirmLink(it) },
            onNotThis = { vm.rejectLink(it) },
            onClearSummary = vm::clearSummary,
        ),
    )
}

/** The Sessions screen's sheets: filters and tickets. Its own function to keep `FleetRoute` under the JVM's method size limit. */
@Composable
private fun SessionsSheets(
    state: SessionsUiState,
    sessions: SessionsViewModel,
    ticketsState: TicketsUiState,
    tickets: TicketsViewModel,
    nav: Navigator,
    repository: FleetRepository,
) {
    if (state.filtersOpen) {
        SessionFiltersSheet(
            state = state,
            handlers = SessionFiltersHandlers(
                onClose = { sessions.setFiltersOpen(false) },
                onSetWindow = sessions::setWindow,
                onSetDirection = sessions::setDirection,
                onToggleStatus = sessions::toggleStatus,
                // Through the navigator, not
                // `sessions.setHostFilter(...)` directly:
                // `Screen.Sessions.hostAlias` is the one source of
                // truth for the filter, and `open()` reads
                // `nav.screen.value` to build `returnTo`. Setting
                // the view model alone left that screen value
                // stale, so opening a session and coming back
                // resurrected the filter the sheet had just
                // changed. See `Navigator.clearHostFilter`.
                onSetHost = { alias ->
                    if (alias == null) nav.clearHostFilter() else nav.showSessionsFor(alias)
                },
                onSetProject = sessions::setProjectFilter,
                onToggleWorkStatus = sessions::toggleWorkStatus,
                onToggleWorkStatusName = sessions::toggleWorkStatusName,
                onToggleArchived = sessions::toggleArchived,
                onToggleOrg = sessions::toggleOrg,
                onToggleMyWork = sessions::toggleMyWorkOnly,
                onToggleBackground = sessions::toggleBackground,
                onClearAll = {
                    sessions.clearFilters()
                    nav.clearHostFilter()
                },
                onClearFacet = { id ->
                    sessions.clearFacet(id)
                    if (id == SessionFacetId.HOST) nav.clearHostFilter()
                },
                // "Filters and grouping" in one sheet.
                onSetGroupMode = sessions::setGroupMode,
                onToggleNeedsAttention = sessions::toggleNeedsAttentionOnly,
            ),
        )
    }
    if (ticketsState.open) {
        val ticketRows by repository.sessions.collectAsState()
        TicketsSheet(
            state = ticketsState,
            handlers = TicketsHandlers(
                onClose = tickets::close,
                onQuery = tickets::onQuery,
                onSearch = { tickets.search() },
                onSelect = { tickets.select(it) },
                onOpenLive = tickets::openLive,
                onStartHere = tickets::startHere,
                onResumeHost = tickets::selectResumeHost,
                onResume = tickets::resume,
                onConfirmResume = { tickets.confirmResume() },
                onCancelResume = tickets::cancelResume,
                onDismissError = tickets::dismissError,
                onRefresh = { tickets.refresh() },
                onOpenFilters = tickets::openFilters,
                onCloseFilters = tickets::closeFilters,
                onToggleList = tickets::toggleList,
                onToggleStatus = tickets::toggleStatus,
                onToggleStatusName = tickets::toggleStatusName,
                onSetOrg = tickets::setOrg,
                onSetTracker = tickets::setTracker,
                onSetSession = tickets::setSession,
                onClearFacet = tickets::clearFacet,
                onClearAll = tickets::clearAll,
                onCycleSort = tickets::cycleSort,
                onToggleArchived = { tickets.toggleArchived() },
            ),
            rowOf = { id -> ticketRows.firstOrNull { it.id == id } },
        )
    }
}

/**
 * Search everywhere's hits for [query]: the hosts, projects and files the
 * phone holds, then what the hub's full-text index finds once typing pauses
 * (only while the search is open).
 */
@Composable
private fun rememberSearchHits(
    query: String,
    searchOpen: Boolean,
    ticketsAvailable: Boolean,
    repository: FleetRepository,
    textSearch: TextSearchViewModel,
): SearchHits {
    val hosts by repository.hosts.collectAsState()
    val projects by repository.projects.collectAsState()
    val files by repository.projectFiles.byProject.collectAsState()
    val caps by repository.capabilities.collectAsState()
    val text by textSearch.state.collectAsState()
    val textQuery = if (searchOpen) query else ""
    LaunchedEffect(textQuery, caps.search) { textSearch.setQuery(textQuery) }
    val local = remember(query, hosts, projects, ticketsAvailable, files) {
        searchEverywhere(query, hosts, projects, ticketsAvailable, files)
    }
    return withText(local, text, caps.search)
}

/**
 * A text hit opens its task, else its session; a hit in what was said opens
 * the conversation with Find on [query].
 */
private fun openSearchHit(hit: SearchHit, query: String, nav: Navigator, container: AppContainer) {
    val task = hit.taskId?.takeIf { it.isNotBlank() }
    val session = hit.sessionId
    when {
        task != null -> nav.openTask(task)
        session != null -> {
            if (hit.kind == "transcript" || hit.kind == "conversation") container.requestConversationFind(session, query)
            nav.open(session)
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SessionRoute(
    sessionId: Long,
    container: AppContainer,
    repository: FleetRepository,
    credentials: Credentials,
    onBack: () -> Unit,
    onOpenTask: (String) -> Unit,
    onOpenSession: (Long) -> Unit,
    onOpenRepo: (Long) -> Unit,
    callScope: CoroutineScope,
    /**
     * The session as its tabbed workspace (redesign 14.4): what a session
     * opened from a list draws. False is the bare conversation Control
     * embeds, with the sheets in place of the tabs.
     */
    workspace: Boolean = false,
    /**
     * The hub lets this device apply a fix: `autofix list`'s `can_apply` (a
     * trusted, full-access device), not merely a write token. False until
     * the list is read, so a fix card falls back to the neutral wording.
     */
    autofixCanApply: Boolean = false,
    /** Control's header and confirms in place of the session's own bar (redesign 9.8). */
    control: ControlChrome? = null,
) {
    val scope = rememberWorkScope()
    val queuesForControl = control != null
    val vm = remember(sessionId, repository, scope, workspace, queuesForControl) {
        SessionViewModel(
            sessionId = sessionId,
            fleet = repository,
            actions = container.sessionActions,
            scope = scope,
            // `send_prompt` is not in the hub's readonly allow-list, so a
            // readonly credential disables the box rather than making a call it
            // knows would be refused.
            canSendPrompts = credentials.canWrite,
            // An answer-only device presses a dialog's keys and answers a form (review w18-1).
            canPressKeys = credentials.canAnswer,
            // The container's one instance, not a fresh one per session — see
            // `AppContainer.quickReplies`.
            quickReplies = container.quickReplies,
            drafts = container.drafts,
            // A refused prompt stays in the conversation as "Not sent" (redesign
            // 14.5), in Control's chat as in every session (review w08-9).
            keepNotSent = true,
            // ⋮ Background agent… (MobileFormsSession), on this session's host.
            background = container.newSessionActions,
            // Control's composer queues on the hub while it works (Control review F19).
            queueWhileWorking = queuesForControl,
            // A prompt on its way is not aborted by Back or a tab switch (review w17-1).
            callScope = callScope,
        )
    }
    val workVm = remember(sessionId, repository, scope) {
        SessionWorkViewModel(
            sessionId = sessionId,
            fleet = repository,
            actions = container.workActions,
            scope = scope,
            // `work_link` is not readonly; the hub hides it from such a token
            // too, and the view model checks both.
            canWrite = credentials.canWrite,
        )
    }
    val tasksVm = remember(sessionId, repository, scope) {
        SessionTasksViewModel(
            sessionId = sessionId,
            fleet = repository,
            actions = container.workActions,
            scope = scope,
            canWrite = credentials.canWrite,
            onOpenTask = onOpenTask,
            callScope = callScope,
        )
    }
    val toolDetailsModel = remember(sessionId, repository, scope) {
        ToolDetailsModel(
            sessionId = sessionId,
            fleet = repository,
            actions = container.sessionActions,
            scope = scope,
        )
    }
    LaunchedEffect(sessionId) { vm.load() }

    val state by vm.state.collectAsState()
    // Control's queued messages: read again whenever its turn moves, so one the hub typed leaves its chip.
    if (queuesForControl) {
        LaunchedEffect(sessionId, state.session?.claudeStatus, state.session?.turnSeq, state.queuesWhileWorking) {
            if (state.queuesWhileWorking) vm.loadQueued()
        }
    } else {
        // Review w22-10: what Send later keeps for this session, read with
        // the first read and again as its turns move (a delivered one leaves).
        LaunchedEffect(sessionId, state.session?.turnSeq) { vm.loadQueued() }
    }
    // The Details tab's Review… and Force kill… ask here (r09 B18); ⋮ keeps its own.
    var detailsAsk by remember { mutableStateOf<DetailsAsk?>(null) }
    // The Hex field while a repair or a recreate runs (MobileFullscreenLoaders), in the workspace only.
    var repairWait by remember(sessionId) { mutableStateOf<RepairWait?>(null) }
    fun underHex(wait: RepairWait, call: () -> Job) {
        if (!workspace) {
            call()
            return
        }
        repairWait = wait
        call().invokeOnCompletion { if (repairWait == wait) repairWait = null }
    }
    val work by workVm.state.collectAsState()
    val tasks by tasksVm.state.collectAsState()
    val status by repository.status.collectAsState()
    // Collected here, not folded into `SessionUiState`: `QuickReplies.chips`
    // is its own `StateFlow`, one per app rather than one per session, and
    // `status` right above is the same shape for the same reason — a value
    // `SessionViewModel.state`'s own `combine` does not own.
    val chips by vm.quickReplies.chips.collectAsState()
    // A hub older than the shared chip row has nowhere to put an edit, so the
    // row draws its cached chips and offers no editor. Collected here rather
    // than folded into `SessionUiState` for the same reason `chips` is: it is
    // the fleet's own value, not one this screen's view model owns.
    val caps by repository.capabilities.collectAsState()
    val toolDetailStates by toolDetailsModel.states.collectAsState()
    val detailsVm = remember(sessionId, repository, scope) {
        SessionDetailsViewModel(
            sessionId = sessionId,
            fleet = repository,
            actions = container.sessionDetailsActions,
            scope = scope,
            canWrite = credentials.canWrite,
            clock = { epochSeconds() },
        )
    }
    val details by detailsVm.state.collectAsState()
    val moveVm = remember(sessionId, repository, scope) {
        MoveViewModel(sessionId, repository, container.moveActions, scope, credentials.canWrite)
    }
    val move by moveVm.state.collectAsState()
    // Share (redesign 11.10): the owner's sheet, opened from Details.
    val shareVm = remember(repository, scope) { ShareViewModel(repository, container.shareActions, scope, credentials.canWrite) }
    val shareState by shareVm.state.collectAsState()
    val access by repository.access.collectAsState()
    val canShare = caps.share && credentials.canWrite && access.owns(state.session)
    // The shells beside the session and ⋮ Archive (redesign 14.14), New bar only.
    val extrasVm = remember(sessionId, repository, scope) {
        SessionExtrasViewModel(sessionId, repository, container.sessionExtrasActions, scope, credentials.canWrite)
    }
    val extras by extrasVm.state.collectAsState()
    // The test phones this session holds or waits for: read every 30 s while
    // this screen is up and the hub serves `debug_devices`, and nowhere else.
    val devicesVm = remember(sessionId, repository, scope) {
        SessionDevicesViewModel(sessionId, repository, container.deviceActions, scope, credentials.canWrite)
    }
    val sessionDevices by devicesVm.state.collectAsState()
    LaunchedEffect(devicesVm) { devicesVm.watch() }
    // The New bar's tabs (redesign 14.4): the conversation, the agent's own
    // screen, the worktree (instead of the worktree screen) and Details
    // (instead of the sheet). Each reads when it is opened.
    val hasWorktree = caps.repo || caps.repoLog || caps.repoFiles
    var sessionTab by remember(sessionId) { mutableStateOf(SessionTab.Conversation) }
    val repoVm = if (workspace && hasWorktree) {
        remember(sessionId, repository, scope) {
            RepoViewModel(
                sessionId = sessionId,
                fleet = repository,
                actions = container.repoActions,
                downloads = container.downloadActions,
                scope = scope,
                canWrite = credentials.canWrite,
                fileNames = repository.projectFiles,
            )
        }
    } else {
        null
    }
    val repoFiles = repoVm?.state?.collectAsState()?.value
    // Notes on the diff's lines (claude-fleet review notes), where the hub serves them.
    val notesVm = if (repoVm != null && caps.reviewNotes) {
        // Drafts and the pending send id live in the container, per hub and
        // session: this view model is made per visit (review notes 3, 7).
        remember(sessionId, scope) { ReviewNotesViewModel(sessionId, container.reviewNoteActions, scope, memory = container.noteDrafts) }
    } else {
        null
    }
    val notesState = notesVm?.state?.collectAsState()?.value
    val openDiffPath = (repoFiles?.top as? RepoView.Diff)?.path
    LaunchedEffect(notesVm, openDiffPath) { if (openDiffPath != null) notesVm?.refresh() }
    // Plan first (claude-fleet docs/plan-first.md): once the agent has said
    // "Plan ready" and stopped, the session's changes are read for the file
    // it names. Its words are the signal, so a session started on the
    // desktop shows the card here too.
    val planVm = if (workspace && caps.repo) {
        remember(sessionId, scope) { PlanReadyViewModel(sessionId, container.repoActions, container.planSettled, scope) }
    } else {
        null
    }
    val planTurns = state.conversation.turns
    val planHeard = remember(planTurns, state.viewing) { if (state.viewing == null) planSaid(planTurns) else null }
    val planWorking = state.session?.claudeStatus == "working"
    LaunchedEffect(planVm, planHeard, planWorking) { planVm?.heard(planHeard, planWorking) }
    val planReady = planVm?.plan?.collectAsState()?.value
    fun selectTab(next: SessionTab) {
        val was = sessionTab
        if (next == was) return
        sessionTab = next
        // The agent's pane is captured while its tab shows, and dropped after.
        if (was == SessionTab.Agent) vm.hideTerminal()
        when (next) {
            SessionTab.Agent -> vm.showTerminal()
            SessionTab.Files -> repoVm?.load()
            SessionTab.Details -> detailsVm.open()
            // Its pane reads the shell while it is shown (`TerminalsPane`).
            SessionTab.Terminals -> Unit
            SessionTab.Conversation -> Unit
        }
    }
    // A tapped notification lands on the conversation, where the question card is (redesign 14.8).
    val focus by container.questionFocus.collectAsState()
    LaunchedEffect(focus, sessionId) {
        if (focus == sessionId && container.consumeQuestionFocus(sessionId)) selectTab(SessionTab.Conversation)
    }
    // A search hit in what was said lands on the conversation, Find open on the query.
    val findRequest by container.conversationFind.collectAsState()
    var findOnOpen by remember(sessionId) { mutableStateOf<String?>(null) }
    LaunchedEffect(findRequest, sessionId) {
        container.consumeConversationFind(sessionId)?.let {
            findOnOpen = it
            selectTab(SessionTab.Conversation)
        }
    }
    // A line left for this screen from outside it (a notification's Retry that sent nothing).
    val sessionNote by container.sessionNote.collectAsState()
    LaunchedEffect(sessionNote, sessionId) {
        container.consumeSessionNote(sessionId)?.let(vm::showNote)
    }
    // Back closes an open diff, commit or file in the Files tab before it
    // leaves the session; composed after `App`'s handler, so asked first.
    val filesOpen = workspace && sessionTab == SessionTab.Files && repoFiles?.views?.isNotEmpty() == true
    BackHandler(enabled = filesOpen) { repoVm?.back() }
    // Full screen (redesign 14.21): composed after the Files tab's, so Back leaves it first.
    var full by remember(sessionId) { mutableStateOf(SessionFull.None) }
    BackHandler(enabled = full != SessionFull.None) { full = SessionFull.None }
    // A word for the composer from another tab ("Ask Claude Code to commit",
    // a long-pressed diff line): added to the draft, never sent, and the
    // conversation shown so the person sees it before they send it.
    val askInConversation: (String) -> Unit = { text ->
        vm.onDraftChange(appendToDraft(vm.state.value.draft, text))
        selectTab(SessionTab.Conversation)
    }
    // A tool row in an earlier conversation is looked up in that transcript.
    SideEffect { toolDetailsModel.claudeSessionId = state.viewing?.claudeSessionId }
    // Read once per visit: whether the hint is owed does not change under
    // a screen that is showing it.
    val foldHintOwed = remember(container) { !container.hints.shown(Hints.DOUBLE_TAP) }
    val answerGate = rememberBiometricGate()
    val answerLock by container.phone.lock.collectAsState()
    SessionScreen(
        sessionId = sessionId,
        state = state,
        findOnOpen = findOnOpen,
        onFindOpened = { findOnOpen = null },
        status = status,
        onDraftChange = vm::onDraftChange,
        onSend = { vm.send() },
        onRefresh = { vm.refresh() },
        onBack = onBack,
        onDismissError = vm::dismissError,
        onAtBottom = vm::onAtBottom,
        // With This phone's lock on, an answer waits for the fingerprint (14.11).
        onAnswer = { a -> answerGate.guard(answerLock, "Answer ${state.session?.displayName ?: "the session"}") { vm.answer(a) } },
        onShowTerminal = { vm.showTerminal() },
        onHideTerminal = vm::hideTerminal,
        onRestart = { vm.restart() },
        onSafeKill = { vm.safeKill() },
        onKill = { vm.kill() },
        onEdit = { vm.edit(it.name, it.tags) },
        onStartBackground = { name, prompt, options -> vm.startBackground(name, prompt, options) },
        onSendCommand = { vm.sendCommand(it) },
        onSendLine = { line, accepted -> vm.sendLine(line, accepted) },
        onRelaunchWith = { model, effort -> vm.relaunchWith(model, effort) },
        quickReplies = chips,
        // The list is the hub owner's: only a device that may write the
        // fleet's settings can replace it, and offering "+" to a teammate's
        // phone ended in a refusal for every edit (review w14-10).
        quickRepliesEditable = quickRepliesEditable(caps, credentials.canWrite),
        onSendQuick = { vm.sendQuick(it) },
        // Through the view model, not straight at the store: an edit is a hub
        // write that can fail, and the view model is what turns that into the
        // screen's error banner (and puts the row back).
        onAddQuickReply = { vm.addQuickReply(it) },
        onEditQuickReply = { original, edited -> vm.editQuickReply(original, edited) },
        onRemoveQuickReply = { vm.removeQuickReply(it) },
        onMoveQuickReply = { chip, by -> vm.moveQuickReply(chip, by) },
        onOpenHistory = { vm.quickReplies.history() },
        work = work,
        workHandlers = SessionWorkHandlers(
            onOpen = workVm::openSheet,
            onClose = workVm::closeSheet,
            onConfirm = { workVm.confirm(it) },
            onReject = { workVm.reject(it) },
            onClear = { workVm.clear() },
            onSetWork = { workVm.setWork(it) },
            onDismissError = workVm::dismissError,
            onHandover = { workVm.handover() },
            onNameWork = { title, key -> workVm.nameWork(title, key) },
            onRenameWork = { workVm.renameWork(it) },
        ),
        tasks = tasks,
        tasksHandlers = SessionTasksHandlers(
            onOpen = tasksVm::openSheet,
            onClose = tasksVm::closeSheet,
            onReload = { tasksVm.reload() },
            onOpenTask = tasksVm::openTask,
            onMakePrimary = { tasksVm.makePrimary(it) },
            onRemove = { tasksVm.remove(it) },
            onConfirm = { tasksVm.confirm(it) },
            onReject = { tasksVm.reject(it) },
            onOpenAdd = { tasksVm.openAdd() },
            onCloseAdd = tasksVm::closeAdd,
            onAddQuery = tasksVm::setAddQuery,
            onAdd = { tasksVm.add(it) },
            onAddTyped = { tasksVm.addTyped() },
            onDismissError = tasksVm::dismissError,
            onShareAcrossOrgs = { tasksVm.shareAcrossOrgs() },
            onDismissCrossOrg = tasksVm::dismissCrossOrg,
        ),
        toolDetails = ToolDetailsHost(
            available = caps.toolDetail,
            states = toolDetailStates,
            request = toolDetailsModel::request,
        ),
        chat = ChatHost(
            settings = container.fleetSettingsActions.takeIf { caps.settingProposals },
            mayDecideSettings = credentials.canWrite && caps.decideSettingProposals,
            devices = if (caps.debugDevices) devicesVm::devices else null,
            screenshot = if (caps.debugDevices && credentials.canWrite) devicesVm::takeScreenshot else null,
            autofix = caps.autofix,
            autofixCanApply = autofixCanApply,
        ),
        devices = sessionDevices,
        devicesHandlers = SessionDevicesHandlers(
            onScreenshot = { devicesVm.screenshot(it) },
            onRelease = { devicesVm.release(it) },
            onCloseShot = devicesVm::closeShot,
            onDismissError = devicesVm::dismissError,
        ),
        chatForms = container.chatFormActions.takeIf { caps.ask },
        onRewind = { anchor -> vm.rewind(anchor) },
        onRetry = { anchor, prompt -> vm.retry(anchor, prompt) },
        // A fork is a new session: open it, with this one a Back away.
        onFork = { anchor, worktree -> vm.fork(anchor, worktree, onOpenSession) },
        onOpenDetails = { if (workspace) selectTab(SessionTab.Details) else detailsVm.open() },
        onLoadOlder = { vm.loadOlder() },
        onViewConversation = { vm.view(it) },
        onBackToCurrent = vm::backToCurrent,
        onRecreate = { underHex(RepairWait.Recreate) { vm.recreate() } },
        onReview = { prompt -> vm.spawnReview(prompt, onOpenSession) },
        onRepair = { underHex(RepairWait.Repair) { vm.repair() } },
        onDismissRepair = vm::dismissRepair,
        onPressEnter = { vm.pressEnter() },
        onStop = { vm.interrupt() },
        // The New bar opens Move with no host chosen (redesign 14.5).
        onMove = { moveVm.open(fresh = workspace) }.takeIf { move.available },
        // A dismissed ghost has no screen left to show: back to where it was opened from.
        onDismissGhost = { vm.dismissGhost(onBack) },
        onSetPinned = { vm.setPinned(it) },
        onOpenRepo = (if (workspace) ({ selectTab(SessionTab.Files) }) else ({ onOpenRepo(sessionId) })).takeIf { hasWorktree },
        showFoldHint = foldHintOwed,
        onFoldHintShown = { container.hints.markShown(Hints.DOUBLE_TAP) },
        onAnswerInWords = { answerGate.guard(answerLock, "Answer ${state.session?.displayName ?: "the session"}") { vm.answerInWords() } },
        onFormSubmit = { submit -> answerGate.guard(answerLock, "Answer ${state.session?.displayName ?: "the session"}") { submit() } },
        onRetryNotSent = { vm.retryNotSent() },
        onEditNotSent = vm::editNotSent,
        onRetryLastTurn = { vm.retryLastTurn(it) },
        onDismissFailed = vm::dismissFailed,
        // ⋮ Archive leaves the session: back to where it was opened from.
        onArchive = { extrasVm.archive(onBack); Unit }.takeIf { workspace && caps.archiveSession && credentials.canWrite },
        notice = extras.archiveError.takeIf { workspace },
        onDismissNotice = extrasVm::dismissArchiveError,
        onPaneKey = { vm.pressKey(it) },
        later = run {
            val names by repository.accountNames.collectAsState()
            val hostsNow by repository.hosts.collectAsState()
            val usage by repository.accountUsage.collectAsState()
            SessionLaterHost(
                onSendLater = { text, timing, choice, accepted -> vm.sendLater(text, timing, choice, accepted) },
                onLoadQueued = { vm.loadQueued() },
                onCancelQueued = { vm.cancelQueued(it) },
                onDismissNotice = vm::dismissSendLaterNotice,
                onProposeSwitch = { vm.proposeSwitch() },
                onConfirmSwitch = { vm.confirmSwitch { uuid -> names[uuid] } },
                onCancelSwitch = vm::cancelSwitch,
                onWait = vm::waitForReset,
                limitResetsAt = state.session?.let { s -> s.accountUuid?.let(usage::get)?.limitAt(state.nowSeconds, s.launchModel) }?.resetsAt,
                accountName = { uuid -> names[uuid] },
                // The session's own login when it is signed out: Sign in again on the card (review w87-1).
                signInTarget = state.session?.let { s ->
                    hostsNow.firstOrNull { it.alias == s.hostAlias }?.takeIf { it.isSignedOut(s.claudeProfile) }
                        ?.let { h -> dev.claudefleet.mobile.model.loginTarget(h, s.claudeProfile) }
                },
            )
        },
        tune = PromptTuneHost(
            onOpen = vm::openTune,
            onAsk = vm::onTuneAskChange,
            onTune = { ask -> vm.tune(ask) },
            onRewrite = vm::onTuneRewriteChange,
            onAccept = vm::acceptTune,
            onDiscard = vm::closeTune,
        ),
        full = full,
        onFull = { full = it },
        control = control,
        plan = if (planVm != null && planReady != null && !planWorking) {
            PlanReadyHost(
                plan = planReady,
                blocked = when {
                    state.readOnly -> "This pairing only reads: it cannot answer."
                    !state.connected -> "Not connected: it cannot be sent now."
                    else -> null
                },
                sending = state.busy,
                // Rendered, in the Files tab.
                onRead = if (repoVm != null && caps.repoFiles) ({ selectTab(SessionTab.Files); repoVm.openFile(planReady.path); Unit }) else null,
                // One prompt, kept by the hub until the agent is idle; the card goes once it is taken.
                // "Approve plan" starts the agent changing code: through This phone's lock (review w98-5).
                onApprove = if (caps.sendLater) ({ answerGate.guard(answerLock, "Approve the plan") { vm.sendLater(planApprovedPrompt(planReady.path)) { planVm.settle(planReady) } } }) else null,
                onDismiss = { planVm.settle(planReady) },
            )
        } else {
            null
        },
        tabs = if (!workspace) {
            null
        } else {
            SessionTabsHost(
                tabs = sessionTabs(hasWorktree, terminals = extras.canCreate || extras.terminals.isNotEmpty()),
                terminalCount = extras.terminals.size,
                sideWhole = repoFiles?.top.let { it is RepoView.Diff || it is RepoView.CommitDiff },
                terminals = {
                    TerminalsPane(
                        state = extras,
                        handlers = TerminalsHandlers(
                            onShow = extrasVm::show,
                            onHide = extrasVm::hide,
                            onSelect = extrasVm::select,
                            onNew = { extrasVm.newTerminal() },
                            onInput = extrasVm::setInput,
                            onSubmit = { extrasVm.submit() },
                            onKey = { extrasVm.press(it) },
                            onPaneKey = { extrasVm.pressKey(it) },
                            onDismissError = extrasVm::dismissError,
                            onSplit = extrasVm::setSplit,
                        ),
                    )
                },
                selected = sessionTab,
                agent = agentName(state.session),
                onSelect = ::selectTab,
                files = {
                    if (repoVm != null && repoFiles != null) {
                        RepoBody(
                            state = repoFiles,
                            handlers = RepoHandlers(
                                onRefresh = { repoVm.refresh() },
                                onSelect = { repoVm.select(it) },
                                onQuery = repoVm::setQuery,
                                onOpenDiff = { repoVm.openDiff(it) },
                                onOpenCommit = { repoVm.openCommit(it) },
                                onOpenCommitDiff = { hash, path -> repoVm.openCommitDiff(hash, path) },
                                onOpenFile = { repoVm.openFile(it) },
                                onMoreLog = { repoVm.moreLog() },
                                onSendToDownloads = { repoVm.sendToDownloads(it) },
                                onDismissError = repoVm::dismissError,
                                onDismissNotice = repoVm::dismissNotice,
                                onAsk = askInConversation.takeIf { !state.readOnly },
                                onClose = { repoVm.back() },
                            ),
                            split = true,
                            notes = if (notesVm != null && notesState != null) {
                                ReviewNotesUi(
                                    state = notesState,
                                    agent = agentName(state.session).let { if (it == DEFAULT_AGENT_NAME) "Claude" else it },
                                    canSend = !state.readOnly && state.connected,
                                    onOpenLine = notesVm::openLine,
                                    onSave = notesVm::saveDraft,
                                    onClose = notesVm::close,
                                    onDelete = notesVm::deleteDraft,
                                    onSend = { notesVm.send() },
                                    onResolve = { notesVm.resolve(it) },
                                    onDismissError = notesVm::dismissError,
                                    onDismissNotice = notesVm::dismissNotice,
                                    onDismissResolveError = notesVm::dismissResolveError,
                                )
                            } else {
                                null
                            },
                        )
                    }
                },
                details = {
                    val rows by repository.sessions.collectAsState()
                    val names by repository.accountNames.collectAsState()
                    val usage by repository.accountUsage.collectAsState()
                    // Plan v2 R10: send the PR's failing checks or review comments
                    // to the agent. Once per PR reading: a new reading offers them again.
                    val prRow = details.session
                    var prSent by remember(prRow?.prEvidence) { mutableStateOf(setOf<String>()) }
                    val prAgent = agentName(prRow).let { if (it == DEFAULT_AGENT_NAME) "Claude" else it }
                    val prOffered = prRow != null && PrFeedback.offered(prRow) && state.connected && !state.readOnly
                    SessionDetailsList(
                        state = details,
                        sessions = rows,
                        // The Account row and its meter (MobileSession, gap plan G5.5).
                        account = details.session?.accountUuid?.let { uuid ->
                            accountMeter(uuid, names[uuid], usage[uuid], details.nowSeconds, details.session?.claudeProfile, details.session?.launchModel)
                        },
                        // What Switch account… did; the paused card says it itself.
                        notice = state.limitNotice?.takeIf { !state.canSwitchAccount } ?: state.sendLaterNotice?.takeIf { prSent.isNotEmpty() },
                        handlers = SessionDetailsHandlers(
                            onReload = { detailsVm.reload() },
                            onToggle = detailsVm::toggle,
                            onCancelTask = { detailsVm.cancel(it) },
                            onOpenSession = onOpenSession,
                            onDismissError = detailsVm::dismissError,
                            onOpenRepo = { selectTab(SessionTab.Files) }.takeIf { hasWorktree },
                        ),
                        actions = listOfNotNull(
                            prRow?.takeIf { prOffered && (it.prEvidence?.checks?.failingTotal ?: 0) > 0 }?.let { r ->
                                val checks = r.prEvidence!!.checks
                                DetailsAction(
                                    if ("checks" in prSent) "Failing checks sent ✓" else "Send failing checks to $prAgent",
                                    {
                                        if ("checks" !in prSent) {
                                            vm.sendLater(PrFeedback.failingChecksPrompt(r.prUrl!!, checks.failing, checks.failingTotal)) {
                                                prSent = prSent + "checks"
                                            }
                                        }
                                    },
                                )
                            },
                            prRow?.takeIf { prOffered }?.let { r ->
                                DetailsAction(
                                    if ("review" in prSent) "Review comments sent ✓" else "Send review comments to $prAgent",
                                    {
                                        if ("review" !in prSent) {
                                            vm.sendLater(PrFeedback.reviewCommentsPrompt(r.prUrl!!)) { prSent = prSent + "review" }
                                        }
                                    },
                                )
                            },
                            DetailsAction("Move to host…", { moveVm.open(fresh = true) }).takeIf { move.available && state.canManage },
                            DetailsAction("Share…", { shareVm.open(sessionId) }).takeIf { canShare },
                            DetailsAction(if (tasks.count > 0) "Tasks ${tasks.count}" else "Tasks", tasksVm::openSheet).takeIf { tasks.available },
                            // Gap plan G5.5, the desktop's G1.11 registry: Fork the whole
                            // conversation (or any turn, in the sheet) and Switch account.
                            DetailsAction("Fork…", { detailsAsk = DetailsAsk.Fork }).takeIf { state.canRewind && state.connected },
                            DetailsAction("Switch account…", { vm.openAccountSwitch() }).takeIf { state.canSwitchAccountAnytime && state.connected },
                            work.chip?.key?.let { key -> DetailsAction("Ticket $key", workVm::openSheet) },
                            // r09 B18: the board's Review, Archive and Force kill, as in ⋮.
                            DetailsAction("Review…", { detailsAsk = DetailsAsk.Review }).takeIf { state.canReview && state.connected },
                            DetailsAction("Archive", { extrasVm.archive(onBack); Unit }).takeIf { caps.archiveSession && credentials.canWrite },
                            DetailsAction("Force kill…", { detailsAsk = DetailsAsk.Kill }).takeIf { state.canManage && state.canKill && state.connected },
                        ),
                    )
                },
            )
        },
    )
    when (detailsAsk) {
        DetailsAsk.Review -> ReviewDialog(
            onStart = { prompt -> detailsAsk = null; vm.spawnReview(prompt, onOpenSession) },
            onDismiss = { detailsAsk = null },
        )
        DetailsAsk.Kill -> KillConfirmDialog(onConfirm = { detailsAsk = null; vm.kill() }, onDismiss = { detailsAsk = null }, sessionId = state.session?.id)
        DetailsAsk.Fork -> {
            val turns = state.conversation.turns
            ForkSheet(
                choices = remember(turns, state.conversation.truncated, state.canRewind) {
                    forkTurnChoices(turns, state.conversation.truncated, state.canRewind)
                },
                // Opened on the latest turn: the whole conversation.
                initialIndex = turns.lastIndex,
                suggestedName = forkWorktreeName(state.session?.displayName ?: "session"),
                onFork = { anchor, worktree -> detailsAsk = null; vm.fork(anchor, worktree, onOpenSession) },
                onDismiss = { detailsAsk = null },
            )
        }
        null -> Unit
    }
    state.accountSwitch?.let { sw ->
        val names by repository.accountNames.collectAsState()
        SwitchAccountSheet(
            switch = sw,
            session = state.session,
            busy = state.busy,
            connected = state.connected,
            accountName = { uuid -> names[uuid] },
            onPick = vm::pickAccountSwitch,
            onConfirm = { vm.confirmAccountSwitch { uuid -> names[uuid] } },
            onDismiss = vm::closeAccountSwitch,
        )
    }
    BackHandler(enabled = repairWait != null) { repairWait = null }
    repairWait?.let { wait ->
        RepairWaitScreen(wait, state.session?.displayName, reported = state.repairSteps) { repairWait = null }
    }
    if (shareState.open) {
        ShareSheet(
            state = shareState,
            handlers = ShareHandlers(
                onClose = shareVm::close,
                onKind = shareVm::setKind,
                onRecipient = shareVm::setRecipient,
                onLevel = shareVm::setLevel,
                onShare = { shareVm.share() },
                onNarrow = { shareVm.narrow(it) },
                onAskRevoke = { g -> g.recipient?.let(shareVm::askRevoke) },
                onRevoke = { shareVm.revoke() },
                onCancelRevoke = shareVm::cancelRevoke,
                onDismissError = shareVm::dismissError,
            ),
        )
    }
    if (move.open) {
        MoveSheet(
            state = move,
            nowSeconds = epochSeconds(),
            orbit = workspace,
            handlers = MoveHandlers(
                onClose = moveVm::close,
                onTarget = { moveVm.selectTarget(it) },
                onKeepSource = moveVm::setKeepSource,
                onWhenIdle = moveVm::setWhenIdle,
                // The moved session is another row: open it, with this one a Back away.
                onMove = { moveVm.move(onOpenSession) },
                onCancelWait = { moveVm.cancelWait() },
                onDismissError = moveVm::dismissError,
            ),
        )
    }
    // In the workspace Details is a tab, not a sheet.
    if (details.open && !workspace) {
        val rows by repository.sessions.collectAsState()
        SessionDetailsSheet(
            state = details,
            sessions = rows,
            handlers = SessionDetailsHandlers(
                onClose = detailsVm::close,
                onReload = { detailsVm.reload() },
                onToggle = detailsVm::toggle,
                onCancelTask = { detailsVm.cancel(it) },
                // Another session: close the sheet, then open it a Back away.
                onOpenSession = { id -> detailsVm.close(); onOpenSession(id) },
                onDismissError = detailsVm::dismissError,
                onOpenRepo = { detailsVm.close(); onOpenRepo(sessionId) }.takeIf { caps.repo || caps.repoLog || caps.repoFiles },
            ),
        )
    }
}

/**
 * A session's worktree (changes, history, files), read-only. Back steps out
 * of an open diff, commit or file before it leaves the screen — the inner
 * handler is composed after `App`'s, so it is asked first.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun RepoRoute(
    sessionId: Long,
    container: AppContainer,
    repository: FleetRepository,
    credentials: Credentials,
    onBack: () -> Unit,
) {
    val scope = rememberWorkScope()
    val vm = remember(sessionId, repository, scope) {
        RepoViewModel(
            sessionId = sessionId,
            fleet = repository,
            actions = container.repoActions,
            downloads = container.downloadActions,
            scope = scope,
            canWrite = credentials.canWrite,
            fileNames = repository.projectFiles,
        )
    }
    LaunchedEffect(vm) { vm.load() }
    val state by vm.state.collectAsState()
    BackHandler(enabled = state.views.isNotEmpty()) { vm.back() }
    RepoScreen(
        state = state,
        handlers = RepoHandlers(
            onBack = { if (!vm.back()) onBack() },
            onRefresh = { vm.refresh() },
            onSelect = { vm.select(it) },
            onQuery = vm::setQuery,
            onOpenDiff = { vm.openDiff(it) },
            onOpenCommit = { vm.openCommit(it) },
            onOpenCommitDiff = { hash, path -> vm.openCommitDiff(hash, path) },
            onOpenFile = { vm.openFile(it) },
            onMoreLog = { vm.moreLog() },
            onSendToDownloads = { vm.sendToDownloads(it) },
            onDismissError = vm::dismissError,
            onDismissNotice = vm::dismissNotice,
        ),
    )
}

/** What the Details tab's buttons put up over the session (r09 B18). */
private enum class DetailsAsk { Review, Kill, Fork }
