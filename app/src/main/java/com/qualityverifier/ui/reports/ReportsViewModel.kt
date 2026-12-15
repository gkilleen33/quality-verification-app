package com.qualityverifier.ui.reports

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.qualityverifier.data.session.SessionRepository
import com.qualityverifier.data.sync.AssessmentSync
import com.qualityverifier.data.sync.FirstDownload
import com.qualityverifier.di.AppContainer
import com.qualityverifier.domain.SessionSummary
import com.qualityverifier.ui.home.HomeOffline
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ReportsViewModel(
    private val repository: SessionRepository,
    private val sync: AssessmentSync,
) : ViewModel() {

    val sessions: StateFlow<List<SessionSummary>> = repository.observeSummaries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    /**
     * "Getting your reports. More may appear." above the list (v0.7.2, row 81): from a
     * sign-in until its first download has finished, unless the last sync could not reach
     * the server and none is running. Never on an ordinary sync.
     */
    val gettingReports: StateFlow<Boolean> =
        combine(sync.firstDownloadPending, sync.status, _syncing) { pending, status, running ->
            FirstDownload.shows(pending, status, running)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /**
     * Home's red "Kagua can't reach the server" box, here too, while a sign-in's first
     * download is unfinished and the last sync could not read from the server (row 81).
     * Without it this screen would show a short or empty list, and "Check your first piece",
     * with nothing to say the rest had not arrived. Only then: on any other day this screen
     * is as it was.
     */
    val downloadStopped: StateFlow<Boolean> =
        combine(sync.firstDownloadPending, sync.status, _syncing) { pending, status, running ->
            pending && HomeOffline.shows(status, running)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    init {
        // Reports is always reached before or after a chat, so this is a reliable place
        // to clean up photos from conversations the user abandoned before sending.
        viewModelScope.launch { repository.pruneOrphanImages() }
        refresh()
    }

    /**
     * Pulls anything this phone has not seen, and flushes deletions the server has not
     * been told about.
     *
     * Runs on open rather than on a pull gesture: the case it exists for is a reinstall or
     * a new handset, where the customer has no reason to suspect there is anything to pull
     * and an empty list looks like lost data.
     */
    fun refresh() {
        if (_syncing.value) return
        viewModelScope.launch {
            _syncing.value = true
            try {
                // "Try again" in the red box calls this too (row 81): a sync that cannot
                // reach the server is the box again, never a crash, as on Home.
                runCatching { sync.run() }
            } finally {
                _syncing.value = false
            }
        }
    }

    /**
     * Removes the assessment from this phone and tells the server it was deleted.
     *
     * Local first, and the local delete is not conditional on the server answering: a
     * customer who taps delete must see it gone whether or not they have signal. The
     * server is told through a pending record that survives being offline, so the
     * retention window we promise starts even when the delete happened on a bus.
     */
    /**
     * Removes a report from this phone, and optionally from the server.
     *
     * The choice is the customer's and is made in the dialog. Both paths delete locally
     * first and unconditionally: somebody who tapped delete must see it gone whether or not
     * they have signal.
     *
     * [alsoFromServer] false records only that this phone dropped it, so the next sync does
     * not fetch it back. True records a pending remote delete, which outlives the local row
     * and is retried until the server confirms — so a deletion made on a bus still reaches
     * us, and the seven days we promise start from when they asked rather than from when
     * they next had signal.
     */
    fun delete(sessionId: String, alsoFromServer: Boolean) {
        viewModelScope.launch {
            if (alsoFromServer) {
                repository.recordPendingRemoteDelete(sessionId)
            } else {
                repository.dismissLocally(sessionId)
            }
            repository.deleteSession(sessionId)
            sync.run()
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { ReportsViewModel(container.sessionRepository, container.assessmentSync) }
        }
    }
}
