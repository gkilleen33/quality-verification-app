package com.qualityverifier.fundi.setup

import com.qualityverifier.domain.LocationFix
import com.qualityverifier.fundi.ui.setup.SetupViewModel.ShopLocation
import com.qualityverifier.fundi.ui.setup.WorkshopExit
import com.qualityverifier.fundi.ui.setup.WorkshopLeave
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fundi Bora's workshop page moves on by itself after Android's location box: one tap on
 * Next, not two (v0.7.2, release scope row 78).
 *
 * On 26 November 2026 Nathan chose "Yes, record it", tapped Next, answered Android's box
 * with "While using the app", and the page was still there. These tests drive the page's
 * rules ([WorkshopLeave]) through the calls the page makes: a chip, a button, Android's
 * answer. The Compose glue that makes those calls (`rememberWorkshopLeave`, the chips and
 * the two buttons in `WorkshopScreen`) needs a device and is checked on the emulator.
 */
class WorkshopLeaveTest {

    /** What the phone keeps whatever becomes of the page: the permission and the stored answer. */
    private class Phone(var permissionHeld: Boolean = false) {
        /** `LocationPreference`: null until the question is answered, then the answer. */
        var storedAnswer: Boolean? = null
        var shop = ShopLocation()
        val boxes = mutableListOf<String>()
        val left = mutableListOf<WorkshopExit>()
        val events = mutableListOf<String>()
    }

    /** What the page saves across a rotation (`rememberSaveable`). */
    private class Saved {
        var chosen: Boolean? = null
        var yesHeld = false
        var waiting: WorkshopExit? = null
    }

    /** The workshop page as built once: a rotation builds another over the same [saved]. */
    private class Page(val phone: Phone, val saved: Saved = Saved().apply { chosen = phone.storedAnswer }) {
        val leave = WorkshopLeave(
            permissionHeld = { phone.permissionHeld },
            askAndroid = { phone.boxes += "box"; phone.events += "box shown" },
            shop = { phone.shop },
            // As SetupViewModel.onPermission and locateShop do.
            onPermission = { granted ->
                phone.events += "shop told $granted"
                phone.shop = if (granted) phone.shop.copy(locating = true, problem = null)
                else phone.shop.copy(problem = ShopLocation.Problem.NO_PERMISSION)
            },
            onLocate = {
                phone.events += "shop locating"
                phone.shop = phone.shop.copy(locating = true, problem = null)
            },
            chosen = { saved.chosen },
            choose = { saved.chosen = it },
            yesHeld = { saved.yesHeld },
            holdYes = { saved.yesHeld = it },
            store = { yes -> phone.storedAnswer = yes; phone.events += "stored $yes" },
            // As the glue does: only a stored no is taken back.
            forgetStoredNo = { if (phone.storedAnswer == false) phone.storedAnswer = null },
            leave = { exit -> phone.left += exit; phone.events += "left by $exit" },
            waiting = { saved.waiting },
            setWaiting = { saved.waiting = it },
        )

        /** "Yes, I'm at my shop", then "Yes, record it" under the shop's question. */
        fun yesToShopPoint() {
            phone.shop = phone.shop.copy(atShop = true, consent = true, problem = null)
            leave.shopAsks()
        }

        /** The maker answers Android's box: "While using the app", or "Don't allow". */
        fun android(granted: Boolean) {
            phone.permissionHeld = granted
            leave.androidAnswered(granted)
        }
    }

    // ------------------------------------------------------------------ what Nathan did

    @Test
    fun `row 78 - Yes record it, one tap on Next, Android's box, and the page moves on by itself`() {
        val phone = Phone()
        val page = Page(phone)

        page.leave.answerAssessments(true)
        // The chip is drawn as chosen, and Android has not been asked yet.
        assertEquals(true, page.leave.assessmentsChosen)
        assertTrue("the chip raised Android's box", phone.boxes.isEmpty())

        page.leave.tap(WorkshopExit.NEXT)
        // Android is asked, and the page waits where it is.
        assertEquals(1, phone.boxes.size)
        assertTrue(phone.left.isEmpty())

        page.android(granted = true)

        assertEquals("one tap on Next was enough", listOf(WorkshopExit.NEXT), phone.left)
        assertEquals(true, phone.storedAnswer)
    }

    @Test
    fun `row 78 - the page moves on without the location when Android's box is refused`() {
        val phone = Phone()
        val page = Page(phone)
        page.leave.answerAssessments(true)

        page.leave.tap(WorkshopExit.NEXT)
        page.android(granted = false)

        assertEquals(listOf(WorkshopExit.NEXT), phone.left)
        // The maker's yes stands, stored before Android answered, as it is on Home. Nothing
        // is recorded until the permission is given, which the Settings menu says.
        assertEquals(listOf("stored true", "box shown", "left by NEXT"), phone.events)
    }

    @Test
    fun `row 78 - Skip for now asks Android too, then skips`() {
        val phone = Phone()
        val page = Page(phone)
        page.leave.answerAssessments(true)

        page.leave.tap(WorkshopExit.SKIP)
        assertEquals(1, phone.boxes.size)
        page.android(granted = true)

        assertEquals(listOf(WorkshopExit.SKIP), phone.left)
    }

    @Test
    fun `row 78 - a second tap on Next while Android's box is up raises no second box and leaves once`() {
        val phone = Phone()
        val page = Page(phone)
        page.leave.answerAssessments(true)

        page.leave.tap(WorkshopExit.NEXT)
        page.leave.tap(WorkshopExit.NEXT)
        assertEquals(1, phone.boxes.size)
        page.android(granted = true)

        assertEquals(listOf(WorkshopExit.NEXT), phone.left)
        // And a box answered later (the shop's Try again) does not leave a second time.
        phone.permissionHeld = false
        page.yesToShopPoint()
        page.android(granted = true)
        assertEquals(listOf(WorkshopExit.NEXT), phone.left)
    }

    @Test
    fun `row 78 - Next then Skip while the box is up leaves by the last one pressed`() {
        val phone = Phone()
        val page = Page(phone)
        page.leave.answerAssessments(true)

        page.leave.tap(WorkshopExit.NEXT)
        page.leave.tap(WorkshopExit.SKIP)
        page.android(granted = false)

        assertEquals(listOf(WorkshopExit.SKIP), phone.left)
    }

    // ------------------------------------------------------------------ a yes Android never heard

    @Test
    fun `row 78 - a yes on a phone without the permission is stored only when Android is asked`() {
        // The maker says yes and leaves by the phone's Back, or closes the app. A stored yes
        // that Android never heard would record nothing, and Home, which asks only those who
        // have not answered, would never ask. So nothing is stored, and Home asks.
        val phone = Phone()
        val page = Page(phone)

        page.leave.answerAssessments(true)

        assertNull("stored before Android was asked", phone.storedAnswer)
        assertTrue(phone.boxes.isEmpty())
    }

    @Test
    fun `row 78 - a no changed to a yes and left by the phone's Back leaves the question unanswered`() {
        // No is stored at once. Changed to yes on a phone without the permission, the yes is
        // held; if the maker then leaves by Back, a kept "no" would be an answer they took
        // back, and Home would never ask.
        val phone = Phone()
        val page = Page(phone)

        page.leave.answerAssessments(false)
        assertEquals(false, phone.storedAnswer)
        page.leave.answerAssessments(true)

        assertNull("the no they took back is still stored", phone.storedAnswer)
    }

    @Test
    fun `row 78 - a stored yes is not taken back by choosing yes again`() {
        val phone = Phone().apply { storedAnswer = true }
        val page = Page(phone)

        page.leave.answerAssessments(true)

        assertEquals(true, phone.storedAnswer)
    }

    @Test
    fun `row 78 - a yes held while the shop's box is refused is still stored when the held Next leaves`() {
        // Yes about assessments (held), then the shop's chip raises the box, then Next before
        // the box is answered. Refused, the page leaves by that Next, and the yes with it.
        val phone = Phone()
        val page = Page(phone)
        page.leave.answerAssessments(true)
        page.yesToShopPoint()
        page.leave.tap(WorkshopExit.NEXT)

        page.android(granted = false)

        assertEquals(listOf(WorkshopExit.NEXT), phone.left)
        assertEquals("the maker's yes was dropped", true, phone.storedAnswer)
    }

    @Test
    fun `row 78 - a button left waiting by a box that never answered does not fire on a later box`() {
        // Next raised a box, the page was rebuilt, and that box's answer never came. Later the
        // maker taps the shop's chip and answers Android: the page must stay, since nobody
        // has pressed Next for this box.
        val phone = Phone()
        val before = Page(phone)
        before.leave.answerAssessments(true)
        before.leave.tap(WorkshopExit.NEXT)

        val after = Page(phone, before.saved)
        after.yesToShopPoint()
        after.android(granted = true)

        assertTrue("the page left without a tap on Next", phone.left.isEmpty())
        assertTrue(phone.shop.locating)
    }

    @Test
    fun `row 78 - a no is stored at once, and Next then asks nothing`() {
        val phone = Phone()
        val page = Page(phone)

        page.leave.answerAssessments(false)
        assertEquals(false, phone.storedAnswer)
        page.leave.tap(WorkshopExit.NEXT)

        assertTrue(phone.boxes.isEmpty())
        assertEquals(listOf(WorkshopExit.NEXT), phone.left)
    }

    @Test
    fun `row 78 - a no after a yes takes the yes back, so Next asks nothing`() {
        val phone = Phone()
        val page = Page(phone)

        page.leave.answerAssessments(true)
        page.leave.answerAssessments(false)
        page.leave.tap(WorkshopExit.NEXT)

        assertEquals(false, phone.storedAnswer)
        assertTrue(phone.boxes.isEmpty())
        assertEquals(listOf(WorkshopExit.NEXT), phone.left)
    }

    @Test
    fun `row 78 - a maker who refused, came back and chose yes again is asked again by Next`() {
        val phone = Phone()
        val first = Page(phone)
        first.leave.answerAssessments(true)
        first.leave.tap(WorkshopExit.NEXT)
        first.android(granted = false)

        // Back from the next screen: the page is drawn again from what it saved.
        val again = Page(phone, first.saved)
        assertEquals(true, again.leave.assessmentsChosen)
        // Next alone asks nothing: no chip was touched on this visit.
        again.leave.tap(WorkshopExit.NEXT)
        assertEquals(1, phone.boxes.size)

        // No, then yes: a new yes is put to Android, as its chip did before v0.7.2.
        val third = Page(phone, again.saved)
        third.leave.answerAssessments(false)
        third.leave.answerAssessments(true)
        third.leave.tap(WorkshopExit.NEXT)
        assertEquals(2, phone.boxes.size)
    }

    // ------------------------------------------------------------------ the shop's question

    @Test
    fun `row 78 - the shop's Yes record it still asks Android at once, and its answer starts the fix`() {
        // Its point is taken while the maker watches, and a failure offers Try again here.
        val phone = Phone()
        val page = Page(phone)

        page.yesToShopPoint()
        assertEquals(1, phone.boxes.size)
        page.android(granted = true)

        assertTrue(phone.shop.locating)
        assertTrue("the page left without a tap on Next", phone.left.isEmpty())
    }

    @Test
    fun `row 78 - a tap on Next while the shop's box is up is held until Android answers`() {
        // Before v0.7.2 this tap left under the box, and Android's answer had nowhere to go:
        // the shop's point was never taken though the maker allowed it.
        val phone = Phone()
        val page = Page(phone)
        page.yesToShopPoint()

        page.leave.tap(WorkshopExit.NEXT)
        assertTrue("left under Android's box", phone.left.isEmpty())
        assertEquals("a second box", 1, phone.boxes.size)

        page.android(granted = true)

        // The answer reaches the shop's question first, then the page moves on by itself.
        assertEquals(listOf("box shown", "shop told true", "left by NEXT"), phone.events)
        assertTrue(phone.shop.locating)
    }

    @Test
    fun `row 78 - a refusal reaches the shop's question, the held tap still leaves, and Try again asks again`() {
        val phone = Phone()
        val page = Page(phone)
        page.yesToShopPoint()
        page.leave.tap(WorkshopExit.NEXT)

        page.android(granted = false)

        assertEquals(ShopLocation.Problem.NO_PERMISSION, phone.shop.problem)
        assertEquals(listOf(WorkshopExit.NEXT), phone.left)

        // Back on the page, "Try again" under the shop's question.
        Page(phone, page.saved).leave.shopAsks()
        assertEquals(2, phone.boxes.size)
    }

    @Test
    fun `row 78 - a yes about assessments is settled by the shop's box when that is granted`() {
        // Yes to both, the question about assessments first. The shop's chip raises the
        // box; once it is granted there is nothing left for Next to ask.
        val phone = Phone()
        val page = Page(phone)
        page.leave.answerAssessments(true)
        page.yesToShopPoint()
        page.android(granted = true)
        assertEquals(true, phone.storedAnswer)

        page.leave.tap(WorkshopExit.NEXT)

        assertEquals("a second box", 1, phone.boxes.size)
        assertEquals(listOf(WorkshopExit.NEXT), phone.left)
    }

    @Test
    fun `row 78 - the shop's chip tapped while Next's box is up raises no second box, and still hears the answer`() {
        val phone = Phone()
        val page = Page(phone)
        page.leave.answerAssessments(true)
        page.leave.tap(WorkshopExit.NEXT)

        page.yesToShopPoint()
        assertEquals(1, phone.boxes.size)
        page.android(granted = true)

        assertTrue(phone.shop.locating)
        assertEquals(listOf(WorkshopExit.NEXT), phone.left)
    }

    @Test
    fun `row 78 - Android's answer is not passed to a shop question that is not waiting`() {
        // The maker said they are not at the shop: the box Next raised is about assessments.
        val phone = Phone()
        phone.shop = ShopLocation(atShop = false)
        val page = Page(phone)
        page.leave.answerAssessments(true)

        page.leave.tap(WorkshopExit.NEXT)
        page.android(granted = true)

        assertEquals(ShopLocation(atShop = false), phone.shop)
        assertFalse(phone.events.any { it.startsWith("shop") })
        // Nor to one whose point is already taken.
        assertFalse(WorkshopLeave.shopWaits(ShopLocation(atShop = true, consent = true, fix = LocationFix(-1.28, 36.82, 8.0, 1L))))
        assertTrue(WorkshopLeave.shopWaits(ShopLocation(atShop = true, consent = true)))
    }

    // ------------------------------------------------------------------ when Android is not asked

    @Test
    fun `row 78 - Next leaves at once when no location was asked for`() {
        val phone = Phone()
        val page = Page(phone)

        page.leave.tap(WorkshopExit.NEXT)

        assertTrue(phone.boxes.isEmpty())
        assertEquals(listOf(WorkshopExit.NEXT), phone.left)
    }

    @Test
    fun `row 78 - a phone that already gave the permission sees no box`() {
        val phone = Phone(permissionHeld = true)
        val page = Page(phone)
        page.yesToShopPoint()
        page.leave.answerAssessments(true)

        page.leave.tap(WorkshopExit.NEXT)

        assertTrue(phone.boxes.isEmpty())
        // The shop's fix starts from its chip, and the yes is stored from its own.
        assertEquals(listOf("shop locating", "stored true", "left by NEXT"), phone.events)
    }

    @Test
    fun `row 78 - a maker who answered on Home and touches no chip is not asked by Next`() {
        // Yes on Home's dialog, Android refused there, and setup opened later.
        val phone = Phone().apply { storedAnswer = true }
        val page = Page(phone)
        assertEquals(true, page.leave.assessmentsChosen)

        page.leave.tap(WorkshopExit.NEXT)

        assertTrue(phone.boxes.isEmpty())
        assertEquals(listOf(WorkshopExit.NEXT), phone.left)
    }

    // ------------------------------------------------------------------ a page rebuilt

    @Test
    fun `row 78 - a rotation while the box is up still moves the page on when Android answers`() {
        val phone = Phone()
        val before = Page(phone)
        before.leave.answerAssessments(true)
        before.leave.tap(WorkshopExit.NEXT)

        // The phone is turned: the page is built again from what it saved, and Android's
        // answer arrives at the new one.
        val after = Page(phone, before.saved)
        after.android(granted = true)

        assertEquals(listOf(WorkshopExit.NEXT), phone.left)
    }

    @Test
    fun `row 78 - a page rebuilt while a box was up never holds Next for an answer that does not come`() {
        val phone = Phone()
        val before = Page(phone)
        before.leave.answerAssessments(true)
        before.leave.tap(WorkshopExit.NEXT)

        val after = Page(phone, before.saved)
        assertFalse(after.leave.boxUp)
        after.leave.tap(WorkshopExit.NEXT)

        assertEquals(listOf(WorkshopExit.NEXT), phone.left)
        // And the answer, if it does come later, does not leave a second time.
        after.android(granted = true)
        assertEquals(listOf(WorkshopExit.NEXT), phone.left)
    }

    @Test
    fun `row 78 - a box that cannot be shown never leaves Next waiting`() {
        val left = mutableListOf<WorkshopExit>()
        val saved = Saved().apply { chosen = true; yesHeld = true }
        val leave = WorkshopLeave(
            permissionHeld = { false },
            askAndroid = { error("the page is no longer registered with Android") },
            shop = { ShopLocation() },
            onPermission = {},
            onLocate = {},
            chosen = { saved.chosen },
            choose = { saved.chosen = it },
            yesHeld = { saved.yesHeld },
            holdYes = { saved.yesHeld = it },
            store = {},
            forgetStoredNo = {},
            leave = { left += it },
            waiting = { saved.waiting },
            setWaiting = { saved.waiting = it },
        )

        leave.tap(WorkshopExit.NEXT)

        assertEquals(listOf(WorkshopExit.NEXT), left)
        assertFalse(leave.boxUp)
    }
}
