package com.qualityverifier.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.mutableIntStateOf
import com.qualityverifier.ui.parts.BackBar
import com.qualityverifier.ui.parts.Parts
import com.qualityverifier.ui.rememberAuthLabels
import com.qualityverifier.ui.rememberKaguaLabels
import com.qualityverifier.ui.reports.DeleteReportDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AssistChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.clickable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.qualityverifier.data.chat.ChatErrorKind
import com.qualityverifier.domain.AssessmentContext
import com.qualityverifier.domain.ChatMessage
import com.qualityverifier.domain.Defect
import com.qualityverifier.domain.ItemType
import com.qualityverifier.domain.Role
import com.qualityverifier.domain.TestNavigation
import com.qualityverifier.text.AssistantContent
import com.qualityverifier.ui.capture.CaptureScreen
import com.qualityverifier.ui.photo.PhotoViewer
import com.qualityverifier.ui.photo.ViewerPhoto
import com.qualityverifier.ui.capture.captureInstruction
import com.qualityverifier.ui.plan.InspectingScreen
import com.qualityverifier.ui.plan.WorkingText
import com.qualityverifier.ui.plan.PhysicalTestsScreen
import com.qualityverifier.ui.tester.TesterReviewPrompt
import com.qualityverifier.ui.tester.TesterReviewScreen
import com.qualityverifier.ui.intake.IntakeScreen
import com.qualityverifier.ui.plan.PlanActionBar
import com.qualityverifier.ui.plan.PlanCard
import com.qualityverifier.text.ReportLabels
import com.qualityverifier.text.RetryLabels
import com.qualityverifier.text.parseAssistantContent
import com.qualityverifier.domain.Ownership
import com.qualityverifier.ui.shop.ShopDoneButton
import com.qualityverifier.ui.shop.ShopNoticeScreen
import com.qualityverifier.ui.shop.ShopSendReport
import com.qualityverifier.shop.ReportLinkState
import com.qualityverifier.shop.ShopReportLinkViewModel
import androidx.activity.compose.BackHandler
import com.qualityverifier.ui.turn.FailedTurnRow
import com.qualityverifier.ui.turn.UnansweredTurnRow
import com.qualityverifier.ui.appContainer
import com.qualityverifier.shop.keepsScreenOn
// Aliased: this screen's own `shopMode` parameter is the Boolean.
import com.qualityverifier.ui.shopMode as currentShopMode
import com.qualityverifier.ui.rememberReportLabels
import com.qualityverifier.ui.rememberTesterLabels
import androidx.compose.ui.platform.LocalConfiguration
import com.qualityverifier.data.aireports.AiReplyReports
import com.qualityverifier.text.AiReplyLabels
import com.qualityverifier.ui.aireports.AiReplyControlFor
import com.qualityverifier.ui.aireports.AiReplyLabelFor
import com.qualityverifier.ui.aireports.AiReplyMarks
import com.qualityverifier.ui.aireports.ReportProblemSheet
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    sessionId: String,
    itemType: ItemType?,
    /** Intake answers carried in from the assessment this one was started from. */
    intakePrefill: AssessmentContext? = null,
    /** The assessment this one was started from, which it can be compared against. */
    previousSessionId: String? = null,
    /** The screen Back returns to, by name (P27); null says "Back". */
    backLabel: String? = null,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    /** Starts another assessment of the same kind, carrying this one's answers. */
    onAssessAnother: (ItemType, AssessmentContext?) -> Unit = { _, _ -> },
    /** "Delete this report" chose and done (v0.7.1, row 57): the report is gone, and so is this screen. */
    onDeleted: () -> Unit = {},
    /**
     * A shop's tablet (row 12). The customer reads the notice first; the intake records
     * buying without asking; the result has one button, [onDone], instead of the next-steps
     * card; there is no Share, no gallery, and no way to Settings. False is a personal
     * account, unchanged from v0.6.1.
     */
    shopMode: Boolean = false,
    /** "Done: delete this assessment". Only called in [shopMode]. */
    onDone: () -> Unit = {},
) {
    // On the tablet, Back from anywhere in the assessment ends it as Done does: the customer
    // chose to stop, and the next one must find an empty start screen. Registered first, so
    // the intake's and the camera's own Back handlers, composed later, still come first.
    BackHandler(enabled = shopMode, onBack = onBack)
    // On the tablet the screen stays on while the assessment is open: the screen locking ends
    // the assessment, and a short timeout would end it while the customer waits for the
    // verdict. The five idle minutes are the tablet's timeout instead (row 12).
    val view = LocalView.current
    DisposableEffect(view, shopMode) {
        val keepOn = keepsScreenOn(shopMode)
        if (keepOn) view.keepScreenOn = true
        onDispose { if (keepOn) view.keepScreenOn = false }
    }
    // The on-screen keyboard's typing never reaches MainActivity's touch handler, so the text
    // field restarts the tablet's idle minutes itself. Nothing for a personal account.
    val idle = currentShopMode().idle
    val context = LocalContext.current
    val container = appContainer()
    val viewModel: ChatViewModel = viewModel(
        key = sessionId,
        factory = ChatViewModel.factory(
            container = container,
            sessionId = sessionId,
            itemType = itemType,
            intakePrefill = intakePrefill,
            previousSessionId = previousSessionId,
        ),
    )

    // The customer's report link on a shop's tablet (row 31). Scoped to this assessment's
    // screen, so every end of the assessment takes the QR code with it. None on a personal phone.
    val reportLink: ShopReportLinkViewModel? = if (shopMode) {
        viewModel(
            key = "report-link:$sessionId",
            factory = ShopReportLinkViewModel.factory(container.shopReportLinks, sessionId),
        )
    } else {
        null
    }
    val reportLinkState = reportLink?.state?.collectAsState()?.value ?: ReportLinkState.Idle

    val messages by viewModel.messages.collectAsState()
    // The photo open in the viewer, by path, or null (row 20). Saved across a rotation.
    var viewingPhoto by rememberSaveable { mutableStateOf<String?>(null) }
    val pending by viewModel.pending.collectAsState()
    val sending by viewModel.sending.collectAsState()
    val error by viewModel.error.collectAsState()
    val unansweredTurn by viewModel.unansweredTurn.collectAsState()
    val reviewDue by viewModel.reviewDue.collectAsState()
    val reviewing by viewModel.reviewing.collectAsState()
    val notice by viewModel.notice.collectAsState()
    val resolvedItemType by viewModel.itemType.collectAsState()
    val review by viewModel.review.collectAsState()
    val run by viewModel.run.collectAsState()
    val submitting by viewModel.submitting.collectAsState()
    val submittedRun by viewModel.submittedRun.collectAsState()
    val needsIntake by viewModel.needsIntake.collectAsState()
    val awaitingOpeningPhoto by viewModel.awaitingOpeningPhoto.collectAsState()
    val carryForward by viewModel.carryForward.collectAsState()
    val previousVerdict by viewModel.previousVerdict.collectAsState()
    val comparisonRequested by viewModel.comparisonRequested.collectAsState()

    var draft by remember { mutableStateOf("") }
    var capturing by remember { mutableStateOf(false) }
    // A problem's page over the report (row 57): the reply it is from, and its place among the
    // report's problems. The closing screen after the last one: the reply whose problems it ends.
    var problemReply by rememberSaveable { mutableStateOf<String?>(null) }
    var problemPosition by rememberSaveable { mutableIntStateOf(0) }
    var problemsDoneFor by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    // The shop tablet's notice (row 12), read once per assessment before the intake.
    var noticeRead by rememberSaveable(sessionId) { mutableStateOf(false) }
    // Which part of a collection run is on screen. Kept here rather than in the view
    // model because it is navigation, not state worth surviving a process death.
    var runMode by remember { mutableStateOf(RunMode.NONE) }
    // Where the physical tests are (row 40): the earlier test the customer went Back to, or
    // the first one still unanswered. Apart from the run's own progress so going back deletes
    // nothing. Remembered as runMode is, not saved: a rotation leaves the tests, and a saved
    // position would reopen the wrong test on the next way in.
    var tests by remember { mutableStateOf(TestNavigation.START) }
    val listState = rememberLazyListState()

    // Parsing is keyed on the message list so it happens once per new turn rather than
    // on every recomposition — a long assessment is a lot of text to re-scan while the
    // user is typing.
    val parsed = remember(messages) {
        messages.associate { it.id to parseAssistantContent(it.text) }
    }
    val lastAssistant = messages.lastOrNull()?.takeIf { it.role == Role.ASSISTANT }
    val replyOptions = if (sending) emptyList() else {
        parsed[lastAssistant?.id]?.options.orEmpty()
    }
    // The most recent verdict is the one worth sharing: a later one supersedes an
    // earlier one in the same conversation.
    val shareable = messages.asReversed().firstNotNullOfOrNull { message ->
        parsed[message.id]?.verdict?.let { message to it }
    }
    // Resolved here rather than in the click handler, so it reads the device language
    // in composable scope.
    val shareLabels = rememberReportLabels(shareable?.second?.language)
    // The report's own words (row 57) follow the assessment's language, as its headings do.
    val kagua = rememberKaguaLabels(shareable?.second?.language)
    val testerLabels = rememberTesterLabels(shareable?.second?.language)
    val runLabels = rememberReportLabels(run?.plan?.language)

    // Row 103's label and row 102's control on each reply Claude wrote (v0.7.4), in the language
    // the reply is shown in. Every assessment on this phone is the account's own, a shop tablet's
    // included, so the control shows wherever the label does. Screen elements only: nothing here
    // writes a message or reaches the server's conversation.
    val deviceLanguage = LocalConfiguration.current.locales[0].language
    // The report's or plan's language, else the intake's: replies before the verdict are in the
    // language chosen at the intake, whatever the phone's own.
    val conversationLanguage = shareable?.second?.language?.takeIf { it.isNotBlank() }
        ?: run?.plan?.language?.takeIf { it.isNotBlank() }
        ?: carryForward?.language?.code
    val reportedReplies by remember(sessionId) { container.aiReplyReports.reportedIn(sessionId) }
        .collectAsState(initial = emptySet())
    // Each reply's name in a report: the hash of its text, which a sync that rewrites the
    // conversation under the server's ids leaves alone. The sheet is held by it for that reason.
    val replyHashes = remember(messages) {
        messages.filter { it.role == Role.ASSISTANT }.associate { it.id to AiReplyReports.keyOf(it.text) }
    }
    var reportingHash by rememberSaveable { mutableStateOf<String?>(null) }
    val aiLabelsFor: (String) -> AiReplyLabels = { id ->
        AiReplyLabels.forLanguage(AiReplyTurn.languageOf(parsed[id], conversationLanguage) ?: deviceLanguage)
    }
    val aiMarks = AiReplyMarks(
        labelsFor = aiLabelsFor,
        isReported = { id -> replyHashes[id]?.let { it in reportedReplies } == true },
        canReport = true,
        onReport = { id -> reportingHash = replyHashes[id] },
    )
    // Drawn as the last item in the list rather than under the verdict, so follow-up
    // questions do not push it out of reach.
    val controls = ChatControls.of(
        shopMode = shopMode, hasVerdict = shareable != null, runActive = run != null, sending = sending,
    )
    val showNextSteps = controls.afterVerdict

    val requestCameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            if (viewModel.run.value != null) runMode = RunMode.CAPTURE else capturing = true
        } else {
            // Without this the camera button just does nothing, which reads as a broken
            // app. Also covers the permanently-denied case, where the system dialog
            // never appears at all.
            viewModel.showNotice(
                "Camera permission is off, so photos can't be taken. " +
                    "You can turn it on in your phone's settings, or choose a photo instead.",
            )
        }
    }

    val pickImages = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_IMAGES_PER_PICK)
    ) { uris -> viewModel.onGalleryPicked(uris) }

    // One shot, then back to the conversation: the protocol asks for the next photo
    // only after looking at this one, so staying in the camera would be misleading.
    LaunchedEffect(pending.size) {
        if (capturing && review == null && pending.isNotEmpty()) capturing = false
    }

    // Keep the newest turn in view as the conversation grows — and the card after it,
    // when there is one. Scrolling only as far as the last message left "check another"
    // just below the fold, which is how the duplicated plan buried its own camera
    // button before it.
    LaunchedEffect(messages.size, sending, showNextSteps) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex + if (showNextSteps) 1 else 0)
        }
    }

    // The QR code (row 31) opens inside the last card and pushes Done down; bring that card to
    // the top so the whole code is in view for the customer's camera.
    val qrShown = reportLinkState is ReportLinkState.Shown
    LaunchedEffect(qrShown) {
        val last = listState.layoutInfo.totalItemsCount - 1
        if (qrShown && last >= 0) listState.animateScrollToItem(last)
    }

    // The evaluator questionnaire, at the other end of the same conversation. Full screen
    // like the intake: it is five questions and a slider, and squeezing it into the message
    // list would make a research instrument feel like an afterthought.
    if (reviewing) {
        TesterReviewScreen(
            labels = testerLabels,
            onSubmit = { mistakes, detail, stars, quality, extra ->
                viewModel.submitReview(mistakes, detail, stars, quality, extra)
                viewModel.showNotice(testerLabels.saved)
            },
            onLater = viewModel::dismissReview,
        )
        return
    }

    // What the customer is told before a shop assessment starts (row 12).
    if (shopMode && needsIntake && !noticeRead) {
        ShopNoticeScreen(onStart = { noticeRead = true }, onBack = onBack)
        return
    }

    // Inspecting comes first: once submitted there is nothing else worth showing, and
    // the run has already been cleared from the view model.
    if (needsIntake) {
        IntakeScreen(
            itemType = resolvedItemType ?: ItemType.OTHER,
            prefill = viewModel.intakePrefill,
            // Inherited from the piece before it, which already settled which protocol
            // applies — so there is nothing for the upholstery question to decide.
            protocolSettled = previousSessionId != null,
            // A walk-in customer on a shop's tablet is about to buy a finished piece.
            fixedOwnership = Ownership.BUYING.takeIf { shopMode },
            onComplete = { context, resolvedItemType ->
                viewModel.submitIntake(
                    context = context,
                    labels = ReportLabels.forLanguage(context.language?.code),
                    resolvedItemType = resolvedItemType,
                )
            },
            onBack = onBack,
        )
        return
    }

    // Straight from the last intake question into one photo of the whole piece, which is
    // sent with the context so the assistant can check its protocol against the actual
    // piece before planning seven shots of it.
    awaitingOpeningPhoto?.let { context ->
        val labels = rememberReportLabels(context.language?.code)
        CaptureScreen(
            instruction = labels.openingShotInstruction,
            reviewPhotoPath = review?.path,
            warning = review?.warning,
            createFile = viewModel::newCaptureFile,
            onCaptured = { file -> viewModel.onPhotoCaptured(file, CaptureTarget.Opening) },
            onKeep = viewModel::keepReviewedPhoto,
            onRetake = viewModel::discardReviewedPhoto,
            // Backing out starts the conversation without the photo rather than trapping
            // them on a camera screen.
            onClose = viewModel::skipOpeningPhoto,
        )
        return
    }

    submittedRun?.takeIf { submitting }?.let { inFlight ->
        InspectingScreen(inFlight, rememberReportLabels(inFlight.plan.language))
        return
    }

    val active = run
    if (active != null && runMode == RunMode.TESTS) {
        val testIndex = tests.shown(active)
        if (testIndex == null) {
            tests = TestNavigation.START
            runMode = RunMode.NONE
        } else {
            PhysicalTestsScreen(
                test = active.plan.tests[testIndex],
                index = testIndex,
                total = active.plan.tests.size,
                labels = runLabels,
                // Replaces any earlier answer, then on to the first test with none.
                onAnswer = { answer -> viewModel.answerTest(testIndex, answer); tests = tests.afterAnswer() },
                onSkip = { viewModel.skipTest(testIndex); tests = tests.afterAnswer() },
                // Back opens the test before, its answer kept and selected (row 40, the
                // same as Fundi Bora's); on the first test it leaves the tests as before.
                onBack = {
                    val before = tests.back(active)
                    tests = before ?: TestNavigation.START
                    if (before == null) runMode = RunMode.NONE
                },
                selected = active.answerShown(testIndex),
            )
            return
        }
    }

    if (active != null && runMode == RunMode.CAPTURE) {
        val shotIndex = active.nextShot
        if (shotIndex == null) {
            // Straight into the tests when the shots are done, as the mockup does. The
            // plan card is the review step afterwards.
            tests = TestNavigation.START
            runMode = if (active.nextTest != null) RunMode.TESTS else RunMode.NONE
        } else {
            val shot = active.plan.photos[shotIndex]
            CaptureScreen(
                instruction = shot.instruction.ifBlank { shot.note }.ifBlank { shot.title },
                reviewPhotoPath = review?.path,
                warning = review?.warning,
                createFile = viewModel::newCaptureFile,
                onCaptured = { file ->
                    viewModel.onPhotoCaptured(file, CaptureTarget.PlanShot(shotIndex))
                },
                onKeep = viewModel::keepReviewedPhoto,
                onRetake = viewModel::discardReviewedPhoto,
                onClose = {
                    viewModel.discardReviewedPhoto()
                    runMode = RunMode.NONE
                },
                counter = runLabels.shotOf(shotIndex + 1, active.plan.photos.size),
                skipLabel = runLabels.cannotDoThis,
                onSkip = { viewModel.skipShot(shotIndex) },
                takenPaths = active.takenPaths,
            )
            return
        }
    }

    if (capturing) {
        CaptureScreen(
            // The assistant asks for one photo at a time, so its last message is the
            // shot instruction. Nothing to keep in sync.
            instruction = captureInstruction(parsed[lastAssistant?.id]?.displayProse),
            reviewPhotoPath = review?.path,
            warning = review?.warning,
            createFile = viewModel::newCaptureFile,
            onCaptured = viewModel::onPhotoCaptured,
            onKeep = {
                viewModel.keepReviewedPhoto()
                capturing = false
            },
            onRetake = viewModel::discardReviewedPhoto,
            onClose = {
                // Leaving with a photo still under review discards it: it was never
                // attached, and keeping it would mean an unexplained thumbnail appearing
                // in the composer.
                viewModel.discardReviewedPhoto()
                capturing = false
            },
        )
        return
    }

    Scaffold(
        containerColor = Parts.Page,
        topBar = {
            // The screen Back returns to, by name (P27), then the furniture type (row 57).
            // Share has moved to the report's "This report" card.
            Column(Modifier.statusBarsPadding()) {
                BackBar(backLabel ?: kagua.back, onBack)
                FurnitureKicker(shareLabels.itemName(resolvedItemType ?: ItemType.OTHER))
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding(),
        ) {
            Box(Modifier.weight(1f)) {
                if (messages.isEmpty() && !sending) {
                    Text(
                        "Starting the assessment…",
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(32.dp),
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(messages, key = { it.id }) { message ->
                            val planShown = active != null && message.id == active.sourceMessageId
                            val marks = AiReplyTurn.of(message, parsed[message.id], planShown, aiMarks.canReport)
                            if (marks.label) {
                                AiReplyLabelFor(aiMarks, message.id, Modifier.padding(bottom = 6.dp))
                            }
                            MessageBubble(
                                message = message,
                                content = parsed[message.id],
                                onAskQuestion = { question -> viewModel.send(question) },
                                onOpenPhoto = { viewingPhoto = it },
                                onOpenProblem = { position ->
                                    problemReply = message.id
                                    problemPosition = position
                                },
                            )
                            if (planShown) {
                                Spacer(Modifier.height(10.dp))
                                PlanCard(
                                    run = active!!,
                                    labels = runLabels,
                                    onRetakeShot = viewModel::retakeShot,
                                    onChangeAnswer = viewModel::changeTestAnswer,
                                )
                            }
                            if (marks.control) AiReplyControlFor(aiMarks, message.id)
                        }
                        // Pinned to the end of the conversation rather than under the
                        // verdict itself, so that follow-up questions do not push it
                        // out of reach.
                        // Above the next-steps card on purpose: an evaluator who taps
                        // "assess another" first would leave without answering, and the
                        // review is the reason they did this walkthrough.
                        if (showNextSteps && reviewDue) {
                            item(key = "tester-review") {
                                Spacer(Modifier.height(6.dp))
                                TesterReviewPrompt(
                                    labels = testerLabels,
                                    onOpen = viewModel::startReview,
                                )
                            }
                        }

                        // A shop's tablet (row 12): one customer, one finished piece, so no
                        // "check another" or "compare"; one button that deletes the tablet's copy.
                        // Above it, the customer's PDF by QR code (row 31) in place of Share.
                        if (controls.done) {
                            item(key = "shop-done") {
                                Spacer(Modifier.height(6.dp))
                                if (controls.sendReport && reportLink != null) {
                                    ShopSendReport(
                                        labels = shareLabels,
                                        state = reportLinkState,
                                        onRequest = reportLink::request,
                                        onRequestNew = reportLink::requestNew,
                                    )
                                    Spacer(Modifier.height(16.dp))
                                }
                                ShopDoneButton(labels = shareLabels, onDone = onDone)
                            }
                        }

                        // "What next?" and "This report" (row 57), a personal account's only.
                        val whatNext = WhatNext.of(
                            shopMode = shopMode,
                            afterVerdict = controls.afterVerdict,
                            startedFromAnother = viewModel.startedFromAnother,
                            previousHasVerdict = previousVerdict != null,
                            comparisonRequested = comparisonRequested,
                            hasVerdict = shareable != null,
                            hasConversation = messages.isNotEmpty(),
                        )
                        if (whatNext.checkAnother || whatNext.share || whatNext.delete) {
                            item(key = "next-steps") {
                                Spacer(Modifier.height(6.dp))
                                ReportActions(
                                    next = whatNext,
                                    itemName = shareLabels.itemName(resolvedItemType ?: ItemType.OTHER).lowercase(),
                                    words = kagua,
                                    onCheckAnother = { onAssessAnother(resolvedItemType ?: ItemType.OTHER, carryForward) },
                                    onCompare = { viewModel.compareWithPrevious(shareLabels) },
                                    onShare = {
                                        shareable?.let { (message, verdict) ->
                                            shareReport(
                                                context = context,
                                                itemType = resolvedItemType ?: ItemType.OTHER,
                                                verdict = verdict,
                                                at = message.createdAt,
                                                labels = shareLabels,
                                            )
                                        }
                                    },
                                    onDelete = { deleting = true },
                                )
                            }
                        }
                    }
                }
            }

            if (sending) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    // Two waits. The long one is straight after the intake, where the
                    // assistant is working out what to ask for; a wait with a reply
                    // already on screen is a follow-up. Either way the line keeps moving,
                    // which is the difference between a customer waiting and a customer
                    // deciding the app hung. Every phrase is true for the whole wait.
                    val waitLabels = rememberReportLabels(
                        shareable?.second?.language ?: run?.plan?.language,
                    )
                    WorkingText(
                        if (messages.none { it.role == Role.ASSISTANT }) {
                            waitLabels.workingPlan
                        } else {
                            waitLabels.workingReply
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            error?.let { chatError -> ErrorRow(chatError, viewModel, onOpenSettings.takeIf { controls.settingsOnError }) }

            // Only when there is no live error: a turn that just failed already has a row
            // with a Retry on it, and two prompts to do the same thing is worse than one.
            if (error == null && unansweredTurn) {
                UnansweredTurnRow(RetryLabels.ENGLISH, onSend = { viewModel.retry() })
            }

            notice?.let { message -> NoticeRow(message, onDismiss = viewModel::dismissNotice) }

            active?.let { plan ->
                PlanActionBar(
                    run = plan,
                    labels = runLabels,
                    onStartCamera = {
                        val granted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA,
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            runMode = RunMode.CAPTURE
                        } else {
                            requestCameraPermission.launch(Manifest.permission.CAMERA)
                        }
                    },
                    onStartTests = { tests = TestNavigation.START; runMode = RunMode.TESTS },
                    onSubmit = { viewModel.submitRun(runLabels) },
                )
            }

            if (replyOptions.isNotEmpty()) {
                // The question is in the message too, so these are a shortcut rather
                // than the only way to answer — typing something else still works.
                //
                // Wrapping rather than scrolling horizontally: on the emulator a row of
                // three Swahili options ran off the screen edge with no hint that
                // anything was there, so a third of the answers were invisible.
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    replyOptions.forEach { option ->
                        AssistChip(
                            onClick = { viewModel.send(option) },
                            label = { Text(option) },
                        )
                    }
                }
            }

            if (pending.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(pending, key = { it.id }) { image ->
                        Box {
                            AsyncImage(
                                model = File(image.path),
                                contentDescription = "Attached photo",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                            )
                            IconButton(
                                onClick = { viewModel.removePending(image.id) },
                                modifier = Modifier.align(Alignment.TopEnd),
                            ) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = "Remove photo",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .size(20.dp),
                                )
                            }
                        }
                    }
                }
            }

            Surface(tonalElevation = 3.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    IconButton(
                        onClick = {
                            val granted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.CAMERA,
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted) capturing = true else {
                                requestCameraPermission.launch(Manifest.permission.CAMERA)
                            }
                        },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.Filled.PhotoCamera, contentDescription = "Take photo")
                    }
                    // Not on a shop's tablet (row 12): its gallery is the shop's, and the
                    // picker is another app, so opening it would end the assessment as
                    // leaving the app does.
                    if (controls.gallery) IconButton(
                        onClick = {
                            pickImages.launch(
                                androidx.activity.result.PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.Filled.PhotoLibrary, contentDescription = "Choose photo")
                    }
                    OutlinedTextField(
                        value = draft,
                        onValueChange = {
                            draft = it
                            idle.touched()
                        },
                        placeholder = { Text("Ask about this furniture") },
                        maxLines = 4,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            viewModel.send(draft)
                            draft = ""
                        },
                        enabled = !sending && (draft.isNotBlank() || pending.isNotEmpty()),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                    }
                }
            }
        }
    }

    // A tapped photo, full screen (v0.6.0, row 20): the viewer Fundi Bora has used since
    // #86, from :capture. Drawn over the conversation rather than navigated to, so closing
    // it finds the chat scrolled where it was.
    val photos = remember(messages) {
        messages.filter { it.role == Role.USER }
            .flatMap { it.attachments }
            .map { ViewerPhoto(it.path) }
            .distinctBy { it.path }
    }
    val viewingIndex = photos.indexOfFirst { it.path == viewingPhoto }
    if (viewingIndex >= 0) {
        PhotoViewer(
            photos = photos,
            initialIndex = viewingIndex,
            labels = rememberReportLabels(shareable?.second?.language),
            onClose = { viewingPhoto = null },
        )
    }

    // A problem's page, over the report (row 57). Read from the stored reply, so it opens
    // offline; a reply gone from under it closes the page.
    val itemName = shareLabels.itemName(resolvedItemType ?: ItemType.OTHER)
    val pageVerdict = problemReply?.let { parsed[it]?.verdict }
    val pageRows = pageVerdict?.let(KaguaReport::problems).orEmpty()
    if (problemReply != null && problemPosition !in pageRows.indices) {
        LaunchedEffect(problemReply) { problemReply = null }
    }
    if (problemReply != null && problemPosition in pageRows.indices) {
        val replyId = problemReply
        ProblemPage(
            rows = pageRows,
            position = problemPosition,
            itemName = itemName,
            labels = rememberReportLabels(pageVerdict?.language),
            words = rememberKaguaLabels(pageVerdict?.language),
            // The question goes into the conversation, under the report, where its answer
            // comes; the page closes so the customer sees it arrive.
            onAsk = if (!sending && run == null) {
                { defect: Defect, question: String ->
                    viewModel.send(KaguaReport.questionAbout(defect, question))
                    problemReply = null
                }
            } else {
                null
            },
            onGoTo = { problemPosition = it },
            onFinish = {
                problemReply = null
                problemsDoneFor = replyId
            },
            onClose = { problemReply = null },
            // The page shows the report's own words, so it carries the report's label and control.
            aiMarks = aiMarks,
            replyId = replyId,
        )
    }

    // Row 102's sheet, over whichever page opened it. The report names the reply by its stored
    // text, which is Claude's words as sent; found again by that text, so a sync rewriting the
    // conversation under the server's ids while the sheet is open does not close it.
    reportingHash?.let { hash ->
        val reply = messages.firstOrNull { it.role == Role.ASSISTANT && replyHashes[it.id] == hash }
        if (reply == null) {
            LaunchedEffect(hash) { reportingHash = null }
        } else {
            val labels = aiLabelsFor(reply.id)
            ReportProblemSheet(
                labels = labels,
                onSubmit = { reason, note ->
                    container.aiReplyReports.report(sessionId, reply.id, reply.text, reason, labels.code, note)
                },
                onDismiss = { reportingHash = null },
                // A shop tablet's idle minutes restart while the customer writes (row 12).
                onActivity = { idle.touched() },
            )
        }
    }

    // After the last problem's "Done" (row 57, P17).
    val doneCount = problemsDoneFor?.let { parsed[it]?.verdict }?.let { KaguaReport.problems(it).size }
    if (problemsDoneFor != null && doneCount == null) {
        LaunchedEffect(problemsDoneFor) { problemsDoneFor = null }
    }
    if (problemsDoneFor != null && doneCount != null) {
        ProblemsDone(
            count = doneCount,
            itemName = itemName,
            words = kagua,
            onCheckAnother = if (shopMode) {
                null
            } else {
                { onAssessAnother(resolvedItemType ?: ItemType.OTHER, carryForward) }
            },
            onBackToReport = { problemsDoneFor = null },
        )
    }

    // "Delete this report" (row 57): on the report's page now, not on its row in My reports.
    if (deleting) {
        DeleteReportDialog(
            labels = rememberAuthLabels(),
            onKeepOnServer = {
                deleting = false
                container.deleteReport(sessionId, alsoFromServer = false)
                onDeleted()
            },
            onDeleteFromServer = {
                deleting = false
                container.deleteReport(sessionId, alsoFromServer = true)
                onDeleted()
            },
            onDismiss = { deleting = false },
        )
    }
}

/**
 * A sign-in failure offers Settings instead of Retry: sending again cannot fix it. No
 * Settings when [onOpenSettings] is null, on a shop's tablet, where the account is the
 * owner's and behind the password (row 12).
 */
@Composable
private fun ErrorRow(
    chatError: ChatError,
    viewModel: ChatViewModel,
    onOpenSettings: (() -> Unit)?,
) {
    val auth = chatError.kind == ChatErrorKind.AUTH
    FailedTurnRow(
        message = chatError.message,
        labels = RetryLabels.ENGLISH,
        onRetry = if (auth) null else viewModel::retry,
        onDismiss = viewModel::dismissError,
        alternative = {
            if (onOpenSettings != null) TextButton(onClick = onOpenSettings) { Text("Open Settings") }
        },
    )
}

/** Advisory banner with no retry — the action failed for a reason retrying won't fix. */
@Composable
private fun NoticeRow(message: String, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessage,
    content: AssistantContent?,
    onAskQuestion: (String) -> Unit,
    /** A tap on a photo, by its path: opens it full screen. */
    onOpenPhoto: (String) -> Unit,
    /** A tap on a problem of the report, by its place: opens its page (row 57). */
    onOpenProblem: (Int) -> Unit,
) {
    val fromUser = message.role == Role.USER
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (fromUser) Alignment.End else Alignment.Start,
    ) {
        if (message.attachments.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(message.attachments, key = { it.id }) { attachment ->
                    AsyncImage(
                        model = File(attachment.path),
                        contentDescription = "Photo of the furniture",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(140.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onOpenPhoto(attachment.path) },
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        // An assistant turn is shown as the report when it carries a verdict (v0.7.1, row 57),
        // and as a bubble otherwise. The prose duplicate the prompt also produced is only
        // used when the structured block failed to parse — see AssistantContent.
        val verdict = if (fromUser) null else content?.verdict
        if (verdict != null) {
            ReportView(
                verdict = verdict,
                labels = rememberReportLabels(verdict.language),
                words = rememberKaguaLabels(verdict.language),
                onOpenProblem = onOpenProblem,
                onAskQuestion = onAskQuestion,
            )
            return@Column
        }

        val body = if (fromUser) message.text else content?.displayProse ?: message.text
        if (body.isNotBlank()) {
            Surface(
                color = if (fromUser) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surface
                },
                shape = RoundedCornerShape(16.dp),
                tonalElevation = if (fromUser) 0.dp else 2.dp,
                modifier = Modifier.fillMaxWidth(0.92f),
            ) {
                if (fromUser) {
                    Text(
                        body,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                } else {
                    MarkdownText(
                        text = body,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

private const val MAX_IMAGES_PER_PICK = 5

/**
 * Which of the conversation's controls show, apart from the screen so a test can hold them.
 * A personal account gets exactly what v0.6.1 showed. A shop's tablet (row 12) gets one
 * button after the verdict, Done, and none of Share, the next-steps card, the gallery, or the
 * way to Settings from a failed turn.
 */
internal data class ChatControls(
    /** A verdict is on screen and nothing is under way: the moment for what comes next. */
    val afterVerdict: Boolean,
    val share: Boolean,
    val nextSteps: Boolean,
    val done: Boolean,
    /** "Send this report to my phone" and its QR code (row 31): the tablet's Share. */
    val sendReport: Boolean,
    val gallery: Boolean,
    val settingsOnError: Boolean,
) {
    companion object {
        fun of(shopMode: Boolean, hasVerdict: Boolean, runActive: Boolean, sending: Boolean): ChatControls {
            val afterVerdict = hasVerdict && !runActive && !sending
            return ChatControls(
                afterVerdict = afterVerdict,
                share = hasVerdict && !shopMode,
                nextSteps = afterVerdict && !shopMode,
                done = afterVerdict && shopMode,
                sendReport = afterVerdict && shopMode,
                gallery = !shopMode,
                settingsOnError = !shopMode,
            )
        }
    }
}

/** Which screen of a collection run is showing. */
private enum class RunMode { NONE, CAPTURE, TESTS }
