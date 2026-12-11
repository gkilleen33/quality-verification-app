package com.qualityverifier.fundi.setup

import com.qualityverifier.domain.LocationFix
import com.qualityverifier.fundi.ui.setup.SetupViewModel.ShopLocation
import com.qualityverifier.fundi.ui.setup.WorkshopExit
import com.qualityverifier.fundi.ui.setup.WorkshopLeave
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fundi Bora's workshop page moves on by itself after Android's location box: one tap on
 * Next, not two (v0.7.2, release scope row 78).
 *
 * On 26 November 2026 Nathan chose "Yes, record it", tapped Next, answered Android's box
 * with "While using the app", and the page was still there. These tests drive the page's
 * rules ([WorkshopLeave]) as the page does: its chips, its two buttons, and Android's answer.
 */
class WorkshopLeaveTest {

    /** The workshop page, with the phone's permission and the maker's answers as they stand. */
    private class Page(var permissionHeld: Boolean = false) {
        var shop = ShopLocation()
        var assessmentsRecord = false
        var asked = false
        val boxes = mutableListOf<String>()
        val left = mutableListOf<WorkshopExit>()
        val events = mutableListOf<String>()

        val leave = WorkshopLeave(
            permissionHeld = { permissionHeld },
            askAndroid = { boxes += "box"; events += "box shown" },
            shop = { shop },
            assessmentsRecord = { assessmentsRecord },
            // As SetupViewModel.onPermission and locateShop do.
            onPermission = { granted ->
                events += "shop told $granted"
                shop = if (granted) shop.copy(locating = true, problem = null)
                else shop.copy(problem = ShopLocation.Problem.NO_PERMISSION)
            },
            onLocate = {
                events += "shop locating"
                shop = shop.copy(locating = true, problem = null)
            },
            leave = { exit -> left += exit; events += "left by $exit" },
            askedOnThisVisit = { asked },
            markAsked = { asked = true },
        )

        /** "Yes, record it" under "Can we record your phone's location each time…": stored, and no box. */
        fun yesToEachAssessment() {
            assessmentsRecord = true
        }

        /** "Yes, I'm at my shop", then "Yes, record it" under the shop's question. */
        fun yesToShopPoint() {
            shop = shop.copy(atShop = true, consent = true, problem = null)
            leave.shopAsks()
        }

        /** The maker answers Android's box: "While using the app", or "Don't allow". */
        fun android(granted: Boolean) {
            permissionHeld = granted
            leave.androidAnswered(granted)
        }
    }

    // ------------------------------------------------------------------ what Nathan did

    @Test
    fun `row 78 - Yes record it, one tap on Next, Android's box, and the page moves on by itself`() {
        val page = Page()
        page.yesToEachAssessment()
        assertTrue("the chip raised Android's box", page.boxes.isEmpty())

        page.leave.tap(WorkshopExit.NEXT)
        // Android is asked first, and the page waits where it is.
        assertEquals(1, page.boxes.size)
        assertTrue(page.left.isEmpty())

        page.android(granted = true)

        assertEquals("one tap on Next was enough", listOf(WorkshopExit.NEXT), page.left)
    }

    @Test
    fun `row 78 - the page moves on without the location when Android's box is refused`() {
        val page = Page()
        page.yesToEachAssessment()

        page.leave.tap(WorkshopExit.NEXT)
        page.android(granted = false)

        assertEquals(listOf(WorkshopExit.NEXT), page.left)
        // The maker's yes stands; nothing is recorded until the permission is given, which
        // the Settings menu says beside the switch, as before.
        assertTrue(page.assessmentsRecord)
    }

    @Test
    fun `row 78 - Skip for now asks Android too, then skips`() {
        // A yes with no box at all would leave a maker who skips never asked by Android.
        val page = Page()
        page.yesToEachAssessment()

        page.leave.tap(WorkshopExit.SKIP)
        assertEquals(1, page.boxes.size)
        page.android(granted = true)

        assertEquals(listOf(WorkshopExit.SKIP), page.left)
    }

    // ------------------------------------------------------------------ the shop's question

    @Test
    fun `row 78 - the shop's Yes record it still asks Android at once, and its answer starts the fix`() {
        // Its point is taken while the maker watches, and a failure offers Try again here.
        val page = Page()

        page.yesToShopPoint()
        assertEquals(1, page.boxes.size)
        page.android(granted = true)

        assertTrue(page.shop.locating)
        assertTrue("the page left without a tap on Next", page.left.isEmpty())
    }

    @Test
    fun `row 78 - a tap on Next while the shop's box is up is held until Android answers`() {
        // Before v0.7.2 this tap left under the box, and Android's answer had nowhere to go:
        // the shop's point was never taken though the maker allowed it.
        val page = Page()
        page.yesToShopPoint()

        page.leave.tap(WorkshopExit.NEXT)
        assertTrue("left under Android's box", page.left.isEmpty())
        assertEquals("a second box", 1, page.boxes.size)

        page.android(granted = true)

        // The answer reaches the shop's question first, then the page moves on by itself.
        assertEquals(listOf("box shown", "shop told true", "left by NEXT"), page.events)
        assertTrue(page.shop.locating)
    }

    @Test
    fun `row 78 - a refusal reaches the shop's question, and the held tap still leaves`() {
        val page = Page()
        page.yesToShopPoint()
        page.leave.tap(WorkshopExit.NEXT)

        page.android(granted = false)

        assertEquals(ShopLocation.Problem.NO_PERMISSION, page.shop.problem)
        assertEquals(listOf(WorkshopExit.NEXT), page.left)
    }

    @Test
    fun `row 78 - Android's answer is not passed to a shop question that is not waiting`() {
        // The maker said they are not at the shop: the box Next raised is about assessments.
        val page = Page()
        page.shop = ShopLocation(atShop = false)
        page.yesToEachAssessment()

        page.leave.tap(WorkshopExit.NEXT)
        page.android(granted = true)

        assertEquals(ShopLocation(atShop = false), page.shop)
        assertFalse(page.events.any { it.startsWith("shop") })
        // Nor to one whose point is already taken.
        assertFalse(WorkshopLeave.shopWaits(ShopLocation(atShop = true, consent = true, fix = LocationFix(-1.28, 36.82, 8.0, 1L))))
        assertTrue(WorkshopLeave.shopWaits(ShopLocation(atShop = true, consent = true)))
    }

    // ------------------------------------------------------------------ when Android is not asked

    @Test
    fun `row 78 - Next leaves at once when no location was asked for`() {
        val page = Page()

        page.leave.tap(WorkshopExit.NEXT)

        assertTrue(page.boxes.isEmpty())
        assertEquals(listOf(WorkshopExit.NEXT), page.left)
    }

    @Test
    fun `row 78 - a phone that already gave the permission sees no box, and the shop's fix starts from the chip`() {
        val page = Page(permissionHeld = true)
        page.yesToShopPoint()
        page.yesToEachAssessment()

        page.leave.tap(WorkshopExit.NEXT)

        assertTrue(page.boxes.isEmpty())
        assertEquals(listOf("shop locating", "left by NEXT"), page.events)
    }

    @Test
    fun `row 78 - Android is asked once a visit, so a maker who refused is not asked again by Next`() {
        // Refused at the shop's question, then yes to the question about assessments.
        val page = Page()
        page.yesToShopPoint()
        page.android(granted = false)
        page.yesToEachAssessment()

        page.leave.tap(WorkshopExit.NEXT)

        assertEquals("asked again straight after a refusal", 1, page.boxes.size)
        assertEquals(listOf(WorkshopExit.NEXT), page.left)

        // And coming back to the page from the next screen does not ask either.
        page.leave.tap(WorkshopExit.NEXT)
        assertEquals(1, page.boxes.size)
        assertEquals(listOf(WorkshopExit.NEXT, WorkshopExit.NEXT), page.left)
    }

    @Test
    fun `row 78 - a box that cannot be shown never leaves Next waiting`() {
        val left = mutableListOf<WorkshopExit>()
        val leave = WorkshopLeave(
            permissionHeld = { false },
            askAndroid = { error("the page is no longer registered with Android") },
            shop = { ShopLocation() },
            assessmentsRecord = { true },
            onPermission = {},
            onLocate = {},
            leave = { left += it },
            askedOnThisVisit = { false },
            markAsked = {},
        )

        leave.tap(WorkshopExit.NEXT)

        assertEquals(listOf(WorkshopExit.NEXT), left)
        assertFalse(leave.boxUp)
    }
}
