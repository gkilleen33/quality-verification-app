package com.qualityverifier.fundi.home

import com.qualityverifier.data.fundi.ProfileOutcome
import com.qualityverifier.fundi.ui.home.SetupNudge
import com.qualityverifier.fundi.ui.home.SetupResume
import org.junit.Assert.assertEquals
import org.junit.Test

/** Setup comes back until it is finished; nobody with a profile, or offline, is sent there. */
class SetupResumeTest {
    @Test fun noProfileFirstHomeOfLaunchOpensSetup() =
        assertEquals(SetupNudge.OPEN_SETUP, SetupResume.onHome(ProfileOutcome.NotSetUpYet, shownThisLaunch = false))

    @Test fun noProfileAfterSetupWasShownShowsTheCard() =
        assertEquals(SetupNudge.SHOW_CARD, SetupResume.onHome(ProfileOutcome.NotSetUpYet, shownThisLaunch = true))

    @Test fun offlineOrUnknownDoesNothing() {
        for (outcome in listOf(ProfileOutcome.Unavailable, ProfileOutcome.NotAFundi, ProfileOutcome.TermsRequired, null)) {
            assertEquals(SetupNudge.NONE, SetupResume.onHome(outcome, shownThisLaunch = false))
        }
    }
}
