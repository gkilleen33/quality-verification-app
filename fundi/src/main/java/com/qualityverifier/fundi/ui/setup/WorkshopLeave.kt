package com.qualityverifier.fundi.ui.setup

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.qualityverifier.data.location.LocationPreference

/** The workshop page's two ways on: Next, and "Skip for now". */
enum class WorkshopExit { NEXT, SKIP }

/**
 * When Android's location box is shown on the workshop page, and how the page leaves around
 * it (v0.7.2, release scope row 78).
 *
 * The defect: a maker chose "Yes, record it", tapped Next, answered Android's box, and the
 * page was still there; Next took a second tap. Each of the page's two location questions
 * asked Android from its own chip, and returned at once. Android's box arrives a moment
 * later, over a page whose Next is still live, and it is Android's box, not the page, that
 * gets a tap landing as it arrives. Next itself only ever navigated: nothing in the page
 * knew a box was on its way, and nothing was left to move the page on once it was answered.
 * A tap on Next that did reach the page left under the box, and Android's answer then had
 * nowhere to go, so the shop's point was never taken.
 *
 * So the page now owns the one request to Android, and knows when its box is up:
 *  - The question about each assessment, the last thing above Next, no longer asks Android
 *    from its chip. A yes on a phone without the permission is held by the page. Next stores
 *    it and asks Android (and so does Skip), and the page moves on by itself when Android
 *    answers, with the permission if it was given and without it if it was refused. One tap
 *    on Next. A maker who leaves some other way (the phone's Back, the app closed) has
 *    stored no answer, so Home asks the question again, as it does of anybody who has not
 *    answered, and a yes there asks Android: nobody is left with a yes Android never heard.
 *  - The question about the shop still asks from its chip, at once: its point is taken while
 *    the maker watches, and a failure offers "Try again" on this page. While that box is up,
 *    a tap on Next or Skip that reaches the page is held, and the page moves on when Android
 *    answers, after the answer has reached the shop's question.
 *
 * What it cannot do: a tap that Android's box itself takes never reaches the app. After the
 * shop's chip that can still happen; after the other question it cannot, because the box
 * now comes from Next.
 *
 * The rules are here, apart from Compose, so they are tested without a device;
 * [rememberWorkshopLeave] is the glue, and holds what has to outlive a rotation.
 */
class WorkshopLeave(
    private val permissionHeld: () -> Boolean,
    /** Shows Android's box. Its answer comes back through [androidAnswered]. */
    private val askAndroid: () -> Unit,
    private val shop: () -> SetupViewModel.ShopLocation,
    /** Tells the shop's question what Android said: it starts the fix, or says location is off. */
    private val onPermission: (Boolean) -> Unit,
    /** Starts the shop's fix without asking, for a phone that already holds the permission. */
    private val onLocate: () -> Unit,
    /** The chip chosen under the question about each assessment: yes, no, or neither yet. */
    private val chosen: () -> Boolean?,
    private val choose: (Boolean) -> Unit,
    /**
     * Whether a yes to that question is held: chosen on this page, on a phone without the
     * permission, and not yet put to Android. Saved with the page, so a rotation keeps it.
     */
    private val yesHeld: () -> Boolean,
    private val holdYes: (Boolean) -> Unit,
    /** Stores the answer (`LocationPreference.answer`), as every screen that asks does. */
    private val store: (Boolean) -> Unit,
    /**
     * Takes back a stored no, leaving the question unanswered (`LocationPreference.forget`),
     * when the maker changes it to a yes that is only held. Otherwise a maker who then left
     * by the phone's Back would keep the no, and Home, which asks only those who have not
     * answered, would never ask. A stored yes is left as it is.
     */
    private val forgetStoredNo: () -> Unit,
    private val leave: (WorkshopExit) -> Unit,
    /** The button that waits for Android's answer. Saved with the page, so a rotation keeps it. */
    private val waiting: () -> WorkshopExit?,
    private val setWaiting: (WorkshopExit?) -> Unit,
) {
    /**
     * True from the moment Android is asked until it answers, on this build of the page. Not
     * saved: a page rebuilt while a box shows starts with it false, so a box whose answer
     * were ever lost could not leave Next holding taps for good.
     */
    var boxUp: Boolean = false
        private set

    /** The chip to draw as chosen under the question about each assessment, or null for neither. */
    val assessmentsChosen: Boolean? get() = chosen()

    /**
     * The shop's "Yes, record it", and its "Try again": the fix at once on a phone that holds
     * the permission, and otherwise Android's box, now.
     */
    fun shopAsks() {
        if (permissionHeld()) {
            onLocate()
        } else if (!boxUp) {
            // A new box, raised by a chip: no button is waiting on it. One saved from a box
            // whose answer never came must not leave the page when this one is answered.
            setWaiting(null)
            show()
        }
    }

    /**
     * A chip under "Can we record your phone's location each time you assess a piece?". A no
     * is stored at once, and so is a yes on a phone that already holds the permission. A yes
     * with no permission is held for Next: it is stored when Android is asked about it.
     */
    fun answerAssessments(yes: Boolean) {
        choose(yes)
        if (!yes || permissionHeld()) {
            store(yes)
            holdYes(false)
        } else {
            forgetStoredNo()
            holdYes(true)
        }
    }

    /** A tap on Next or Skip. */
    fun tap(exit: WorkshopExit) {
        when {
            // The box is on its way or showing. Leaving now would strand its answer. The
            // last button pressed is the one honoured.
            boxUp -> setWaiting(exit)
            yesHeld() -> {
                // Stored before Android answers, as on Home: a maker who says yes here and
                // then refuses Android's box has still said yes to us.
                store(true)
                holdYes(false)
                if (permissionHeld()) {
                    go(exit)
                } else {
                    setWaiting(exit)
                    show()
                }
            }
            else -> go(exit)
        }
    }

    /** Leaves, with nothing left waiting: a later box's answer must not leave a second time. */
    private fun go(exit: WorkshopExit) {
        setWaiting(null)
        leave(exit)
    }

    /** Android's answer to the box, granted or refused. */
    fun androidAnswered(granted: Boolean) {
        boxUp = false
        // The shop's question hears it only while it is waiting for a point: both answers
        // yes, and no point taken or being taken.
        if (shopWaits(shop())) onPermission(granted)
        // A held yes about assessments needs no box of its own once the shop's has been
        // granted. Nor when Next or Skip was pressed while the shop's box was up: the page
        // is about to leave, the yes is the maker's answer, and Android has just been asked.
        // Refused with no button waiting, it stays held, and Next asks about it.
        if (yesHeld() && (granted || waiting() != null)) {
            store(true)
            holdYes(false)
        }
        waiting()?.let(::go)
    }

    private fun show() {
        boxUp = true
        try {
            askAndroid()
        } catch (e: RuntimeException) {
            // The box could not be shown at all. Never left waiting for an answer that
            // cannot come: carry on as if Android had answered with what the phone holds.
            androidAnswered(permissionHeld())
        }
    }

    companion object {
        /** Whether the shop's question is waiting on Android for its point. */
        fun shopWaits(shop: SetupViewModel.ShopLocation): Boolean =
            shop.atShop == true && shop.consent == true && shop.fix == null && !shop.locating
    }
}

/**
 * The workshop page's [WorkshopLeave], with the one permission request the page makes.
 *
 * The chip chosen, a yes still held, and the button waiting for Android's answer are saved
 * with the page, so a rotation while the box is up still ends with the page moving on when
 * Android answers.
 */
@Composable
fun rememberWorkshopLeave(
    shop: SetupViewModel.ShopLocation,
    assessLocation: LocationPreference?,
    onPermission: (Boolean) -> Unit,
    onLocate: () -> Unit,
    onNext: () -> Unit,
    onSkip: () -> Unit,
): WorkshopLeave {
    val context = LocalContext.current
    // Neither chip is selected until the maker chooses, even though the stored switch
    // defaults to on: an answer nobody gave is not consent.
    var chosen by rememberSaveable {
        mutableStateOf(assessLocation?.takeIf { it.answered }?.records)
    }
    var yesHeld by rememberSaveable { mutableStateOf(false) }
    var waiting by rememberSaveable { mutableStateOf<WorkshopExit?>(null) }
    val currentShop by rememberUpdatedState(shop)
    val currentAssess by rememberUpdatedState(assessLocation)
    val currentOnPermission by rememberUpdatedState(onPermission)
    val currentOnLocate by rememberUpdatedState(onLocate)
    val currentOnNext by rememberUpdatedState(onNext)
    val currentOnSkip by rememberUpdatedState(onSkip)

    // Created before the launcher and filled in after it: each needs the other.
    val holder = remember { arrayOfNulls<WorkshopLeave>(1) }
    val request = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        // An empty answer is a request that was interrupted, not a refusal: read the phone.
        holder[0]?.androidAnswered(results.values.any { it } || context.hasLocationPermission())
    }
    return remember {
        WorkshopLeave(
            permissionHeld = { context.hasLocationPermission() },
            askAndroid = {
                // Both, and coarse is enough: a fix good to a city block still says which
                // trading centre.
                request.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                )
            },
            shop = { currentShop },
            onPermission = { currentOnPermission(it) },
            onLocate = { currentOnLocate() },
            chosen = { chosen },
            choose = { chosen = it },
            yesHeld = { yesHeld },
            holdYes = { yesHeld = it },
            store = { yes -> currentAssess?.answer(yes) },
            forgetStoredNo = { currentAssess?.takeIf { it.answered && !it.records }?.forget() },
            leave = { exit -> if (exit == WorkshopExit.NEXT) currentOnNext() else currentOnSkip() },
            waiting = { waiting },
            setWaiting = { waiting = it },
        ).also { holder[0] = it }
    }
}

private fun Context.hasLocationPermission(): Boolean = listOf(
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.ACCESS_COARSE_LOCATION,
).any { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
