package com.qualityverifier.fundi.ui.setup

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.qualityverifier.data.location.LocationPreference
import com.qualityverifier.domain.FundiGoal
import com.qualityverifier.domain.ToolKind
import com.qualityverifier.domain.ToolOwnership
import com.qualityverifier.domain.Workshop
import com.qualityverifier.fundi.ui.location.AssessmentLocationQuestion
import com.qualityverifier.text.FundiLabels
import com.qualityverifier.ui.plan.WorkingText
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

/**
 * The three setup screens, in the order the mockup asks them: workshop, tools, goals.
 *
 * They collect the block that goes into the opening turn of every assessment — see
 * `buildFundiContextMessage`. The tools screen is the one that matters most: the coaching
 * is explicitly "with your tools", and a fix built around four sash cramps for somebody
 * who owns none is the failure `prompts/fundi-master.txt` names outright.
 */

@Composable
fun WorkshopScreen(
    labels: FundiLabels,
    workshop: Workshop,
    onChange: ((Workshop) -> Workshop) -> Unit,
    onNext: () -> Unit,
    onSkip: () -> Unit,
    shop: SetupViewModel.ShopLocation = SetupViewModel.ShopLocation(),
    onAtShop: (Boolean) -> Unit = {},
    onConsent: (Boolean) -> Unit = {},
    onLocate: () -> Unit = {},
    onPermission: (Boolean) -> Unit = {},
    /** Where the answer to the per-assessment question goes. Null leaves it out. */
    assessLocation: LocationPreference? = null,
) = SetupScaffold(
    title = labels.setupWorkshopTitle,
    blurb = labels.setupWorkshopBlurb,
    primary = labels.setupNext,
    // Every field optional, so Next is never disabled. A maker who will not say how many
    // pieces a month they finish should still reach the coaching.
    primaryEnabled = true,
    onPrimary = onNext,
    secondary = labels.setupSkip,
    onSecondary = onSkip,
) {
    OutlinedTextField(
        value = workshop.worksAt.orEmpty(),
        onValueChange = { v -> onChange { it.copy(worksAt = v) } },
        label = { Text(labels.setupWorksAt) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = workshop.makes.orEmpty(),
        onValueChange = { v -> onChange { it.copy(makes = v) } },
        label = { Text(labels.setupMakes) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = workshop.usualTimber.orEmpty(),
        onValueChange = { v -> onChange { it.copy(usualTimber = v) } },
        label = { Text(labels.setupTimber) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
    CountField(labels.setupYears, workshop.yearsInTrade) { v -> onChange { it.copy(yearsInTrade = v) } }
    CountField(labels.setupWorkers, workshop.workers) { v -> onChange { it.copy(workers = v) } }
    CountField(labels.setupPiecesPerMonth, workshop.piecesPerMonth) { v ->
        onChange { it.copy(piecesPerMonth = v) }
    }
    ShopLocationSection(labels, shop, onAtShop, onConsent, onLocate, onPermission)
    // Its own question, after the shop's and not folded into it. The shop question is
    // asked only of a maker standing in the shop, and is about one point; this one is
    // about every assessment, wherever it is made, and is asked of everybody.
    if (assessLocation != null) {
        Spacer(Modifier.height(8.dp))
        AssessmentLocationQuestion(labels, assessLocation)
    }
}

/**
 * Where the shop is: "are you there?", then "may we record it?", then one fix.
 *
 * Asked in that order and never the other way round. A point taken while the maker is at
 * home would be stored as their shop, with an accuracy figure that makes it look right.
 * And the permission prompt only appears after they have said yes on our screen, so
 * Android's dialog is never the first they hear of it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShopLocationSection(
    labels: FundiLabels,
    shop: SetupViewModel.ShopLocation,
    onAtShop: (Boolean) -> Unit,
    onConsent: (Boolean) -> Unit,
    onLocate: () -> Unit,
    onPermission: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val request = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results -> onPermission(results.values.any { it }) }

    fun startLocating() {
        val granted = listOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ).any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
        if (granted) {
            onLocate()
        } else {
            request.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
        }
    }

    Spacer(Modifier.height(8.dp))
    Text(labels.setupAtShopQuestion, style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = shop.atShop == true,
            onClick = { onAtShop(true) },
            label = { Text(labels.setupAtShopYes) },
        )
        FilterChip(
            selected = shop.atShop == false,
            onClick = { onAtShop(false) },
            label = { Text(labels.setupAtShopNo) },
        )
    }
    if (shop.atShop != true) return

    Text(labels.setupGpsQuestion, style = MaterialTheme.typography.bodyMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = shop.consent == true,
            onClick = {
                onConsent(true)
                startLocating()
            },
            label = { Text(labels.setupGpsYes) },
        )
        FilterChip(
            selected = shop.consent == false,
            onClick = { onConsent(false) },
            label = { Text(labels.setupGpsNo) },
        )
    }
    if (shop.consent != true) return

    when {
        shop.locating -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            WorkingText(listOf(labels.setupLocating), style = MaterialTheme.typography.bodyMedium)
        }
        shop.fix != null -> Text(
            labels.setupLocated(shop.fix.accuracyMetres.roundToInt()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        shop.problem != null -> {
            Text(
                if (shop.problem == SetupViewModel.ShopLocation.Problem.NO_PERMISSION) {
                    labels.setupLocateNoPermission
                } else {
                    labels.setupLocateFailed
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            TextButton(onClick = { startLocating() }) { Text(labels.setupLocateRetry) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolsScreen(
    labels: FundiLabels,
    tools: Map<ToolKind, ToolOwnership>,
    onSet: (ToolKind, ToolOwnership) -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit,
) = SetupScaffold(
    title = labels.setupToolsTitle,
    blurb = labels.setupToolsBlurb,
    primary = labels.setupNext,
    // Every tool answered before the first assessment: the advice depends on it (Grady, 5 Dec 2026).
    primaryEnabled = ToolKind.entries.filter { it != ToolKind.OTHER }.all { it in tools },
    onPrimary = onNext,
    secondary = labels.setupBack,
    onSecondary = onBack,
) {
    // Declaration order, the same order the context message uses, so the list a maker
    // answered reads back to them in the order they answered it.
    ToolKind.entries.filter { it != ToolKind.OTHER }.forEach { kind ->
        Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(labels.displayNameOf(kind), style = MaterialTheme.typography.bodyLarge)
            // Wraps: four answers, one of them a whole phrase, do not fit one line on a
            // small phone.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolOwnership.entries.forEach { ownership ->
                    FilterChip(
                        // Nothing is selected until they choose. An unanswered tool must
                        // not default to "do not have": absent means nobody asked, and
                        // only a real answer licenses the coaching to work around it.
                        selected = tools[kind] == ownership,
                        onClick = { onSet(kind, ownership) },
                        label = { Text(labels.ownershipNames.getValue(ownership)) },
                    )
                }
            }
        }
    }
    if (!ToolKind.entries.filter { it != ToolKind.OTHER }.all { it in tools }) {
        Text(
            labels.setupToolsAnswerAll,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** After setup: are there workers to register? Second only to the tools (Nathan, 5 Dec 2026). */
@Composable
fun TeamScreen(
    labels: FundiLabels,
    onYes: () -> Unit,
    onNo: () -> Unit,
) = SetupScaffold(
    title = labels.setupTeamTitle,
    blurb = labels.setupTeamBlurb,
    primary = labels.setupTeamYes,
    primaryEnabled = true,
    onPrimary = onYes,
    secondary = labels.setupTeamNo,
    onSecondary = onNo,
) {}

@Composable
fun GoalsScreen(
    labels: FundiLabels,
    goals: Set<FundiGoal>,
    onToggle: (FundiGoal) -> Unit,
    busy: Boolean,
    failed: Boolean,
    onFinish: () -> Unit,
    onBack: () -> Unit,
) = SetupScaffold(
    title = labels.setupGoalsTitle,
    blurb = labels.setupGoalsBlurb,
    primary = if (busy) labels.setupSaving else labels.setupFinish,
    primaryEnabled = !busy,
    onPrimary = onFinish,
    secondary = labels.setupBack,
    onSecondary = onBack,
    busy = busy,
) {
    FundiGoal.entries.forEach { goal ->
        FilterChip(
            selected = goal in goals,
            onClick = { onToggle(goal) },
            label = { Text(labels.nameOf(goal)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (failed) {
        Text(
            labels.setupFailed,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

// ------------------------------------------------------------------ shared pieces

/** A whole number, or nothing. Blank clears it rather than reading as zero. */
@Composable
private fun CountField(label: String, value: Int?, onChange: (Int?) -> Unit) {
    OutlinedTextField(
        value = value?.toString().orEmpty(),
        onValueChange = { text ->
            val digits = text.filter { it.isDigit() }.take(4)
            onChange(digits.toIntOrNull())
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Next,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun SetupScaffold(
    title: String,
    blurb: String,
    primary: String,
    primaryEnabled: Boolean,
    onPrimary: () -> Unit,
    secondary: String,
    onSecondary: () -> Unit,
    busy: Boolean = false,
    content: @Composable () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Text(
            blurb,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        content()
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onPrimary,
            enabled = primaryEnabled,
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) {
            if (busy) CircularProgressIndicator(Modifier.height(20.dp)) else Text(primary)
        }
        TextButton(onClick = onSecondary, modifier = Modifier.fillMaxWidth()) { Text(secondary) }
    }
}
