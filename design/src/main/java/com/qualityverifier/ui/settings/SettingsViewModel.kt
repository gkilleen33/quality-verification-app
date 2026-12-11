package com.qualityverifier.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.qualityverifier.data.sync.PasswordOutcome
import com.qualityverifier.di.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The two account calls behind [SettingsScreen], for both apps.
 *
 * Takes the calls as functions rather than [com.qualityverifier.data.sync.AccountActions]
 * itself, so the tests can answer them without an HTTP client. The factory passes the
 * container's, which is the only production wiring.
 */
class SettingsViewModel(
    private val changePasswordOnServer: suspend (current: String, new: String) -> PasswordOutcome,
    private val deleteAccountOnServer: suspend () -> Boolean,
) : ViewModel() {

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** Set when the password changed, so the screen can say every other device signed out. */
    private val _passwordChanged = MutableStateFlow(false)
    val passwordChanged: StateFlow<Boolean> = _passwordChanged.asStateFlow()

    /** Set when the account is gone, so the caller signs out and returns to sign-in. */
    private val _accountDeleted = MutableStateFlow(false)
    val accountDeleted: StateFlow<Boolean> = _accountDeleted.asStateFlow()

    fun dismissMessage() {
        _message.value = null
    }

    fun changePassword(current: String, new: String, repeat: String) {
        if (_busy.value) return
        // Checked here rather than only on the server: a typo in the confirmation should
        // not cost a round trip, and should certainly not change the password.
        if (new != repeat) {
            _message.value = "The two new passwords don't match."
            return
        }
        if (new.length < 8) {
            _message.value = "The new password must be at least 8 characters."
            return
        }
        viewModelScope.launch {
            _busy.value = true
            _message.value = null
            try {
                _message.value = when (changePasswordOnServer(current, new)) {
                    PasswordOutcome.Changed -> {
                        _passwordChanged.value = true
                        null
                    }
                    PasswordOutcome.WrongPassword -> "That current password isn't right."
                    PasswordOutcome.TooShort -> "The new password must be at least 8 characters."
                    PasswordOutcome.OnFundiBora -> PASSWORD_ON_FUNDI_BORA
                    PasswordOutcome.Unavailable ->
                        "Could not reach our server. Please try again shortly."
                }
            } finally {
                _busy.value = false
            }
        }
    }

    fun deleteAccount() {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            try {
                if (deleteAccountOnServer()) {
                    _accountDeleted.value = true
                } else {
                    // Not signed out locally on failure: doing so would leave somebody
                    // believing their account was deleted when it was not.
                    _message.value = "Could not reach our server. Your account was not deleted."
                }
            } finally {
                _busy.value = false
            }
        }
    }

    companion object {
        /**
         * Kagua's shop signed in with Fundi Bora details (row 53): the server refuses a password
         * change there, because only Fundi Bora changes that password. English only, as every
         * message on this screen is.
         */
        const val PASSWORD_ON_FUNDI_BORA =
            "This shop signs in with your Fundi Bora password. Change it in the Fundi Bora app."

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                // The container's own deleteAccount, not the account call alone: it also notes
                // that the phone's copy is owed a clear once the server confirms (row 76).
                SettingsViewModel(container.account::changePassword, container::deleteAccount)
            }
        }
    }
}
