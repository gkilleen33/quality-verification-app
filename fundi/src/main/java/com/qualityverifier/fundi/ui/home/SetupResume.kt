package com.qualityverifier.fundi.ui.home

import com.qualityverifier.data.fundi.ProfileOutcome

/** What Home does about an unfinished workshop setup. */
enum class SetupNudge {
    /** Open setup now: the first Home of this launch, with no workshop profile on the server. */
    OPEN_SETUP,

    /** Show the "Finish setting up your workshop" card. */
    SHOW_CARD,
    NONE,
}

/**
 * Setup comes back until it is finished (UI revamp, December 2026). Before this, a maker who
 * agreed to the terms and closed the app during setup opened on Home every time after, and
 * never saw setup again, so the assessment ran without their tools.
 *
 * "Finished" is the server's answer, as at the terms screen: the profile is saved at the end of
 * setup (Goals), so no profile means setup was not finished. An existing account with a profile
 * is never sent back. Offline or any other answer: nothing, so nobody is blocked without signal.
 */
object SetupResume {
    /** Setup was opened once this launch (from the terms or from Home); Home does not open it again. */
    @Volatile var shownThisLaunch = false

    fun onHome(outcome: ProfileOutcome?, shownThisLaunch: Boolean): SetupNudge = when {
        outcome != ProfileOutcome.NotSetUpYet -> SetupNudge.NONE
        shownThisLaunch -> SetupNudge.SHOW_CARD
        else -> SetupNudge.OPEN_SETUP
    }
}
