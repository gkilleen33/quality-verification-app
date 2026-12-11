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
 *    from its chip. Next asks (and so does Skip), and the page moves on by itself when
 *    Android answers, with the permission if it was given and without it if it was refused.
 *    One tap on Next.
 *  - The question about the shop still asks from its chip, at once: its point is taken while
 *    the maker watches, and a failure offers "Try again" on this page. While that box is up,
 *    a tap on Next or Skip that reaches the page is held, and the page moves on when Android
 *    answers, after the answer has reached the shop's question.
 *  - Android is asked once per visit by Next or Skip. A maker who has just refused is not
 *    asked again by the next button they press.
 *
 * What it cannot do: a tap that Android's box itself takes never reaches the app. After the
 * shop's chip that can still happen; after the other question it cannot, because the box
 * now comes from Next.
 *
 * The rules are here, apart from Compose, so they are tested without a device;
 * [rememberWorkshopLeave] is the glue.
 */
class WorkshopLeave(
    private val permissionHeld: () -> Boolean,
    /** Shows Android's box. Its answer comes back through [androidAnswered]. */
    private val askAndroid: () -> Unit,
    private val shop: () -> SetupViewModel.ShopLocation,
    /** Whether the maker has said yes to a point for each assessment. */
    private val assessmentsRecord: () -> Boolean,
    /** Tells the shop's question what Android said: it starts the fix, or says location is off. */
    private val onPermission: (Boolean) -> Unit,
    /** Starts the shop's fix without asking, for a phone that already holds the permission. */
    private val onLocate: () -> Unit,
    private val leave: (WorkshopExit) -> Unit,
    private val askedOnThisVisit: () -> Boolean,
    private val markAsked: () -> Unit,
) {
    /** True from the moment Android is asked until it answers. */
    var boxUp: Boolean = false
        private set

    /** The button pressed while the box was up, or that brought it up: honoured at the answer. */
    private var waiting: WorkshopExit? = null

    /**
     * The shop's "Yes, record it", and its "Try again": the fix at once on a phone that holds
     * the permission, and otherwise Android's box, now.
     */
    fun shopAsks() {
        if (permissionHeld()) {
            onLocate()
        } else if (!boxUp) {
            show()
        }
    }

    /** A tap on Next or Skip. */
    fun tap(exit: WorkshopExit) {
        when {
            // The box is on its way or showing. Leaving now would strand its answer.
            boxUp -> waiting = exit
            !permissionHeld() && !askedOnThisVisit() && assessmentsRecord() -> {
                waiting = exit
                show()
            }
            else -> leave(exit)
        }
    }

    /** Android's answer to the box, granted or refused. */
    fun androidAnswered(granted: Boolean) {
        boxUp = false
        // The shop's question hears it only while it is waiting for a point: both answers
        // yes, and no point taken or being taken.
        if (shopWaits(shop())) onPermission(granted)
        val exit = waiting
        waiting = null
        if (exit != null) leave(exit)
    }

    private fun show() {
        boxUp = true
        markAsked()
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
 * Whether Android has been asked on this visit is saved with the page, so coming back from
 * the next screen does not ask again. Whether a box is up is not: a page rebuilt while one
 * shows (a rotation) simply waits for Next, and can never be left holding a tap for an
 * answer that will not come.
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
    var asked by rememberSaveable { mutableStateOf(false) }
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
            assessmentsRecord = { currentAssess?.records == true },
            onPermission = { currentOnPermission(it) },
            onLocate = { currentOnLocate() },
            leave = { exit -> if (exit == WorkshopExit.NEXT) currentOnNext() else currentOnSkip() },
            askedOnThisVisit = { asked },
            markAsked = { asked = true },
        ).also { holder[0] = it }
    }
}

private fun Context.hasLocationPermission(): Boolean = listOf(
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.ACCESS_COARSE_LOCATION,
).any { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
