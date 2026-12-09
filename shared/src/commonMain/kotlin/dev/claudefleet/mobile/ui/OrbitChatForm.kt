package dev.claudefleet.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.claudefleet.mobile.data.ChatFormActions
import dev.claudefleet.mobile.model.FieldProblem
import dev.claudefleet.mobile.model.FormView
import dev.claudefleet.mobile.model.PendingForm
import dev.claudefleet.mobile.model.ReplyField
import dev.claudefleet.mobile.model.ReplyForm
import dev.claudefleet.mobile.model.ReplyStep
import dev.claudefleet.mobile.model.SessionRow
import dev.claudefleet.mobile.model.SuggestedHost
import dev.claudefleet.mobile.model.answerLines
import dev.claudefleet.mobile.model.answerSummary
import dev.claudefleet.mobile.model.fieldMissing
import dev.claudefleet.mobile.model.reviewLines
import dev.claudefleet.mobile.model.startedByForm
import dev.claudefleet.mobile.model.startedWorkLine
import dev.claudefleet.mobile.model.visibleFields
import dev.claudefleet.mobile.ui.components.FieldView
import dev.claudefleet.mobile.ui.components.Note
import dev.claudefleet.mobile.ui.components.ReviewLines
import dev.claudefleet.mobile.ui.components.parseNumber
import dev.claudefleet.mobile.ui.kit.Atom
import dev.claudefleet.mobile.ui.kit.Comet
import dev.claudefleet.mobile.ui.kit.PhoneRow
import dev.claudefleet.mobile.ui.kit.PulseSequence
import dev.claudefleet.mobile.ui.kit.StatusWord
import dev.claudefleet.mobile.ui.kit.StepBars
import dev.claudefleet.mobile.ui.kit.rememberLoaderVisible
import dev.claudefleet.mobile.ui.theme.Fleet
import dev.claudefleet.mobile.ui.theme.OrbitTokens
import dev.claudefleet.mobile.ui.theme.StatusTone
import kotlinx.serialization.json.JsonElement

/*
 * A chat form on the New bar (redesign 14.7, the MobileChatForms board).
 * Nothing runs until the last button. How much room it takes follows its
 * size: one step is a card in the conversation, two or three short steps a
 * sheet, anything longer (or anything holding a secret) the whole screen,
 * one step at a time with "Step x of y" and Back. Once decided it folds to
 * one line: answered, declined with the note, or expired with Ask again.
 * While the form is read it shows Building: the Atom over a skeleton.
 */

/** How much of the screen a form takes. */
enum class FormSize { Inline, Sheet, Full }

/** Fields a step may hold and still count as short, for a sheet. */
private const val SHORT_STEP_FIELDS = 3

fun formSize(spec: ReplyForm): FormSize {
    val fields = spec.steps.flatMap { it.fields }
    return when {
        fields.any { it.type == "secret" } -> FormSize.Full
        spec.steps.size <= 1 -> FormSize.Inline
        spec.steps.size <= 3 && spec.steps.all { it.fields.size <= SHORT_STEP_FIELDS } -> FormSize.Sheet
        else -> FormSize.Full
    }
}

/** The pages a paged form walks: its shown steps, given the answers so far. */
fun formPages(spec: ReplyForm, values: Map<String, JsonElement>): List<Pair<ReplyStep, List<ReplyField>>> =
    visibleFields(spec, values).filter { (step, fields) -> fields.isNotEmpty() || step.intro != null || step.review }

/** The first field on a page that still needs an answer. */
fun firstMissing(fields: List<ReplyField>, values: Map<String, JsonElement>): ReplyField? =
    fields.firstOrNull { fieldMissing(it, values[it.name]) }

/** The page's forward button: what is missing, Next, or the form's own last word. */
fun pageButton(missing: ReplyField?, last: Boolean, submit: String?): String = when {
    missing != null -> "Fill in ${missing.label}"
    last -> submit ?: "Send answers"
    else -> "Next"
}

/** The page holding the first field the hub refused, so the answer goes back where it is wrong. */
fun pageOfProblem(pages: List<Pair<ReplyStep, List<ReplyField>>>, problems: List<FieldProblem>): Int? {
    val names = problems.map { it.field }.toSet()
    return pages.indexOfFirst { (_, fields) -> fields.any { it.name in names } }.takeIf { it >= 0 }
}

/** A decided form in one line, as the board folds it. */
fun formOutcomeLine(form: FormView): String {
    val title = form.title.ifBlank { "Form" }
    val by = form.answeredBy?.let { " by $it" }.orEmpty()
    return when (form.state) {
        "answered" -> "✓ $title · answered$by"
        "declined" -> "✕ $title · declined$by"
        "expired" -> "◷ $title · expired"
        "cancelled" -> "✕ $title · withdrawn by the agent"
        else -> "$title · ${form.state}"
    }
}

/** The paged form's first Back: the whole screen goes back to the chat, a sheet closes. */
fun firstBackLabel(index: Int, full: Boolean): String = when {
    index > 0 -> "Back"
    full -> "Chat"
    else -> "Close"
}

internal const val FORM_SUMMARY = "form-summary"
internal const val FORM_VIEW = "form-view"
internal const val FORM_CHAT = "form-chat"
internal const val FORM_ASKED_BY = "form-asked-by"
internal const val FORM_SENDING = "form-sending"
internal const val FORM_OPEN = "form-open"
internal const val FORM_BUILDING = "form-building"
internal const val FORM_PAGE = "form-page"
internal const val FORM_NEXT = "form-next"
internal const val FORM_BACK = "form-back"
internal const val FORM_ASK_AGAIN = "form-ask-again"
internal const val FORM_FULL = "form-full"
internal const val FORM_STARTED = "form-started"
internal const val FORM_DISMISS = "form-dismiss"
internal const val FORM_STALE = "form-stale"

/**
 * What Control's chat lends its forms. Answered, a form shows the session
 * its answer started ([startedByForm], from [rows]) and opens it with
 * [onOpenSession]. Waiting, a form that asks for a host for a project asks
 * Jev for one through [proposeHost] (`propose_host_placement`; null where
 * the hub does not list it to this device) and shows it as "Proposed by
 * Jev" with Change. Elsewhere a form has none of this.
 */
class FormContext(
    val rows: List<SessionRow>,
    val onOpenSession: (Long) -> Unit,
    val proposeHost: (suspend (Long) -> SuggestedHost?)? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OrbitChatFormCard(
    pending: PendingForm,
    sessionName: String,
    actions: ChatFormActions,
    canAnswer: Boolean,
    open: Boolean,
    onDismiss: () -> Unit,
    /** Ask the agent for an expired form again; null offers nothing. */
    onAskAgain: (() -> Unit)?,
    modifier: Modifier = Modifier,
    /** The answers filled in while the form was written; see [ChatFormCard]. */
    seed: Map<String, JsonElement> = emptyMap(),
    /** Control's help for its forms ([FormContext]): the work an answer started, Jev's host; null lends none. */
    formContext: FormContext? = null,
    /** Runs a submit, through This phone's lock where the caller has one; see [ChatFormCard]. */
    gate: (() -> Unit) -> Unit = { it() },
) {
    val o = Fleet.colors
    val scope = rememberCoroutineScope()
    val proposeHost = formContext?.proposeHost
    val model = remember(pending.formId, actions, proposeHost != null) { AskFormModel(actions, pending.formId, scope, seed, proposeHost) }
    LaunchedEffect(model, open) { model.load() }
    val s by model.state.collectAsState()
    var numberText by remember(pending.formId) { mutableStateOf(mapOf<String, String>()) }
    var paging by remember(pending.formId) { mutableStateOf(false) }
    var viewing by remember(pending.formId) { mutableStateOf(false) }
    val form = s.form
    val spec = s.spec

    Surface(
        color = o.bgPane,
        border = BorderStroke(1.dp, if (s.pending) o.accent else o.controlBorder),
        shape = RoundedCornerShape(OrbitTokens.radius("radius-phone-card").dp),
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag(FORM_CARD),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                form == null -> {
                    if (s.loading) {
                        FormBuilding(pending.title, sessionName)
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(pending.title.ifBlank { "A form" }, style = Fleet.type.textMd, color = o.fg, modifier = Modifier.weight(1f))
                            // Closed, the card can always be put away, even when it cannot be read.
                            if (!open) TextButton(onClick = onDismiss, modifier = Modifier.testTag(FORM_DISMISS)) { Text("Dismiss") }
                        }
                        s.loadFailure?.let { f ->
                            Text(f.title, style = Fleet.type.textSm, color = o.danger)
                            Text(f.body, style = Fleet.type.textSm, color = o.fg2)
                            TextButton(onClick = { model.load() }) { Text("Try again") }
                        }
                    }
                }
                !open && s.pending -> {
                    // Closed but still waiting on the hub: nothing here answers it any more
                    // (the session moved on), so the card says so and only goes away.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(form.title.ifBlank { pending.title.ifBlank { "A form" } }, style = Fleet.type.textMd, color = o.fg, modifier = Modifier.weight(1f))
                        TextButton(onClick = onDismiss, modifier = Modifier.testTag(FORM_DISMISS)) { Text("Dismiss") }
                    }
                    Text("No longer waiting here", style = Fleet.type.textSm, color = o.fgMuted, modifier = Modifier.testTag(FORM_STALE))
                }
                !s.pending -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(formOutcomeLine(form), style = Fleet.type.textSm, color = o.fg2, modifier = Modifier.weight(1f).testTag(FORM_OUTCOME))
                        if (form.state == "expired" && onAskAgain != null) {
                            TextButton(onClick = onAskAgain, modifier = Modifier.testTag(FORM_ASK_AGAIN)) { Text("Ask again") }
                        }
                        if (!open) TextButton(onClick = onDismiss, modifier = Modifier.testTag(FORM_DISMISS)) { Text("Dismiss") }
                    }
                    form.note?.takeIf { form.state == "declined" }?.let { Note("“$it”") }
                    // Answered: what was answered in a few words, and View for all of it (MobileChatForms).
                    if (form.state == "answered" && spec != null) {
                        val summary = answerSummary(spec, form)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(summary.orEmpty(), style = Fleet.type.textSm, color = o.fgMuted, modifier = Modifier.weight(1f).testTag(FORM_SUMMARY))
                            TextButton(onClick = { viewing = !viewing }, modifier = Modifier.testTag(FORM_VIEW)) { Text(if (viewing) "Hide" else "View") }
                        }
                        if (viewing) ReviewLines(answerLines(spec, form))
                    }
                    // The work the answer started follows the line: its session's row, Pulse while it starts.
                    if (formContext != null) {
                        startedByForm(form, formContext.rows)?.let { row -> StartedWorkRow(row) { formContext.onOpenSession(row.id) } }
                    }
                }
                else -> {
                    Text(form.title.ifBlank { pending.title }, style = Fleet.type.textMd, color = o.fg)
                    Text("asked by $sessionName", style = Fleet.type.textSm, color = o.fgMuted)
                    form.why?.let { Text(it, style = Fleet.type.textSm, color = o.fg2) }
                    if (spec != null) {
                        val size = formSize(spec)
                        if (size == FormSize.Inline) {
                            val enabled = canAnswer && !s.busy
                            spec.intro?.let { Note(it) }
                            for ((step, fields) in visibleFields(spec, s.values)) {
                                step.intro?.let { Note(it) }
                                FormFields(fields, s, numberText, enabled, onNumberText = { n, t -> numberText = numberText + (n to t) }, model = model)
                            }
                            FormActions(s, canAnswer, model) {
                                Button(
                                    onClick = { gate { model.answer() } },
                                    enabled = !s.busy && s.ready,
                                    modifier = Modifier.heightIn(min = OrbitTokens.spacing("touch-min").dp).testTag(FORM_ANSWER),
                                ) { if (s.busy) SendingLabel() else Text(spec.submit ?: "Send answers") }
                            }
                        } else {
                            val count = formPages(spec, s.values).size
                            Note(if (count == 1) "One step" else "$count steps")
                            FormActions(s, canAnswer, model) {
                                Button(
                                    onClick = { paging = true },
                                    enabled = canAnswer && !s.busy,
                                    modifier = Modifier.heightIn(min = OrbitTokens.spacing("touch-min").dp).testTag(FORM_OPEN),
                                ) { Text("Open form") }
                            }
                            if (paging && s.pending) {
                                val full = size == FormSize.Full
                                val paged: @Composable () -> Unit = {
                                    PagedForm(
                                        spec = spec,
                                        s = s,
                                        model = model,
                                        numberText = numberText,
                                        onNumberText = { n, t -> numberText = numberText + (n to t) },
                                        full = full,
                                        askedBy = sessionName,
                                        why = form.why,
                                        onClose = { paging = false },
                                        gate = gate,
                                    )
                                }
                                if (full) {
                                    // A long form, or one holding a secret, is a screen of its own
                                    // (MobileChatForms "Full screen"), not a tall sheet: no grip to
                                    // drag it half away, the whole window. Chat and the system back
                                    // close it; the answers stay in the model, so it reopens where it was.
                                    Dialog(
                                        onDismissRequest = { paging = false },
                                        properties = DialogProperties(usePlatformDefaultWidth = false),
                                    ) {
                                        Surface(color = o.bg, contentColor = o.fg, modifier = Modifier.fillMaxSize().testTag(FORM_FULL)) {
                                            paged()
                                        }
                                    }
                                } else {
                                    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                                    ModalBottomSheet(onDismissRequest = { paging = false }, sheetState = sheetState) { paged() }
                                }
                            }
                        }
                    }
                }
            }
            s.error?.let { Text(it, style = Fleet.type.textSm, color = o.danger) }
        }
    }
}

/**
 * Building: the Atom and the title while the form is read, over a skeleton
 * of fields, as the desktop's `ChatForm` draws a spec still being written
 * (10.12). The phone gets the spec whole from `ask { get }`, so this is the
 * wait for that read rather than a stream.
 */
@Composable
private fun FormBuilding(title: String, from: String) {
    val o = Fleet.colors
    // A quick read draws the title alone; the loader only once the wait is long enough to see.
    if (!rememberLoaderVisible(true)) {
        Text(title.ifBlank { "A form" }, style = Fleet.type.textMd, color = o.fg)
        return
    }
    Column(modifier = Modifier.testTag(FORM_BUILDING), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Atom()
            Text("Building a form · from $from", style = Fleet.type.textSm, color = o.fgMuted)
        }
        if (title.isNotBlank()) Text(title, style = Fleet.type.textMd, color = o.fg)
        for (w in listOf(0.3f, 1f, 0.3f, 1f)) {
            Spacer(
                Modifier
                    .fillMaxWidth(w)
                    .height(if (w < 1f) 10.dp else 22.dp)
                    .background(o.fgMuted.copy(alpha = 0.14f), RoundedCornerShape(4.dp)),
            )
        }
    }
}

/**
 * The session a form's answer started, under the answered line (the board's
 * "papaya-receipts starting on mercury"): the kit's Pulse while its agent
 * has said nothing yet, then the row's status dot. A tap opens the session.
 */
@Composable
private fun StartedWorkRow(row: SessionRow, onOpen: () -> Unit) {
    val starting = row.claudeStatus.isNullOrBlank()
    PhoneRow(
        title = row.displayName,
        line = startedWorkLine(row),
        word = if (starting) null else StatusWord.of(StatusTone.of(row)),
        divider = false,
        onClick = onOpen,
        leading = if (starting) ({ PulseSequence(size = 24.dp) }) else null,
        modifier = Modifier.testTag(FORM_STARTED),
    )
}

/** A send in flight: the Comet beside "Sending…", as the board draws the button (MobileChatForms). */
@Composable
internal fun SendingLabel() {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag(FORM_SENDING)) {
        Comet(size = 14.dp)
        Spacer(Modifier.width(6.dp))
        Text("Sending…")
    }
}

/** Decline… with its note, or the row of the form's own buttons. */
@Composable
private fun FormActions(s: AskFormState, canAnswer: Boolean, model: AskFormModel, primary: @Composable () -> Unit) {
    if (!canAnswer) {
        Note("This device cannot answer for this session.")
    } else if (s.declining) {
        OutlinedTextField(
            value = s.note,
            onValueChange = model::note,
            label = { Text("Why not (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { model.decline() }, enabled = !s.busy, modifier = Modifier.testTag(FORM_DECLINE)) { Text("Decline") }
            TextButton(onClick = model::keep, enabled = !s.busy) { Text("Keep") }
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            primary()
            TextButton(onClick = model::startDecline, enabled = !s.busy) { Text("Decline…") }
        }
    }
}

@Composable
private fun FormFields(
    fields: List<ReplyField>,
    s: AskFormState,
    numberText: Map<String, String>,
    enabled: Boolean,
    onNumberText: (String, String) -> Unit,
    model: AskFormModel,
) {
    for (f in fields) {
        FieldView(
            f,
            s.values[f.name],
            numberText[f.name],
            enabled = enabled,
            onNumberText = { t ->
                onNumberText(f.name, t)
                model.set(f.name, if (t.isBlank()) null else parseNumber(f, t))
            },
            onChange = { model.set(f.name, it) },
            pick = s.picks[f.name],
            onChangePick = { model.changePick(f.name) },
        )
        s.problemFor(f.name)?.let { Text(it, style = Fleet.type.textSm, color = Fleet.colors.danger) }
    }
}

/** One step at a time: Step x of y, Back, and a forward button that names what is missing. */
@Composable
private fun PagedForm(
    spec: ReplyForm,
    s: AskFormState,
    model: AskFormModel,
    numberText: Map<String, String>,
    onNumberText: (String, String) -> Unit,
    full: Boolean,
    askedBy: String,
    why: String?,
    onClose: () -> Unit,
    gate: (() -> Unit) -> Unit = { it() },
) {
    val o = Fleet.colors
    val pages = formPages(spec, s.values)
    var at by remember(spec) { mutableIntStateOf(0) }
    // A refused answer goes back to the page that holds it.
    LaunchedEffect(s.problems) { pageOfProblem(pages, s.problems)?.let { at = it } }
    val index = at.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    val page = pages.getOrNull(index)
    val last = index >= pages.size - 1
    val missing = page?.let { firstMissing(it.second, s.values) }
    Column(
        modifier = (if (full) Modifier.fillMaxHeight() else Modifier)
            .fillMaxWidth()
            .padding(horizontal = OrbitTokens.spacing("phone-gutter").dp)
            .testTag(FORM_PAGE),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (full) {
            // The whole screen: back to the chat, who asked and why, above the steps (MobileChatForms).
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose, enabled = !s.busy, modifier = Modifier.testTag(FORM_CHAT)) { Text("‹ Chat") }
                Spacer(Modifier.weight(1f))
                Text("Step ${index + 1} of ${pages.size}", style = Fleet.type.textSm, color = o.fgMuted)
            }
            Text(spec.title, style = Fleet.type.textMd, color = o.fg)
            Text("Asked by $askedBy", style = Fleet.type.textSm, color = o.fgMuted, modifier = Modifier.testTag(FORM_ASKED_BY))
            why?.let { Text(it, style = Fleet.type.textSm, color = o.fg2) }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(spec.title, style = Fleet.type.textMd, color = o.fg, modifier = Modifier.weight(1f))
                Text("Step ${index + 1} of ${pages.size}", style = Fleet.type.textSm, color = o.fgMuted)
            }
        }
        StepBars(step = index + 1, total = pages.size, gutter = false)
        Column(
            modifier = (if (full) Modifier.weight(1f) else Modifier).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (index == 0) spec.intro?.let { Note(it) }
            if (page != null) {
                Text(page.first.title, style = Fleet.type.textSm, color = o.fg2)
                page.first.intro?.let { Note(it) }
                if (page.first.review) ReviewLines(reviewLines(spec, s.values, page.first))
                FormFields(page.second, s, numberText, enabled = !s.busy, onNumberText = onNumberText, model = model)
            }
        }
        s.error?.let { Text(it, style = Fleet.type.textSm, color = o.danger) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = { if (index == 0) onClose() else at = index - 1 },
                enabled = !s.busy,
                modifier = Modifier.testTag(FORM_BACK),
            ) { Text(firstBackLabel(index, full)) }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = { if (last) gate { model.answer() } else at = index + 1 },
                enabled = !s.busy && missing == null && (!last || s.ready),
                modifier = Modifier.heightIn(min = OrbitTokens.spacing("touch-min").dp).testTag(FORM_NEXT),
            ) { if (s.busy) SendingLabel() else Text(pageButton(missing, last, spec.submit)) }
        }
        Spacer(Modifier.padding(bottom = 12.dp))
    }
}
