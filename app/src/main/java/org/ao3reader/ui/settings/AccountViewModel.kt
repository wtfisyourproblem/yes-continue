package org.ao3reader.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.ao3reader.VerificationCoordinator
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.OnlineChallenge
import org.ao3reader.core.data.online.SiteEndpoint
import org.ao3reader.core.data.repository.OnlineRepository
import org.ao3reader.core.model.SyncStatus

data class AccountUiState(
    val signedIn: Boolean = false,
    val username: String? = null,
    val sync: SyncStatus = SyncStatus(),
)

class AccountViewModel(
    private val repository: OnlineRepository,
    private val syncRevision: MutableStateFlow<Int>,
    private val verification: VerificationCoordinator,
) : ViewModel() {
    private val _state = MutableStateFlow(
        AccountUiState(signedIn = repository.signedIn, username = repository.username),
    )
    val state: StateFlow<AccountUiState> = _state

    val challenge: StateFlow<OnlineChallenge?> = repository.challenge

    private val _syncAdultConsentUrl = MutableStateFlow<String?>(null)
    val syncAdultConsentUrl: StateFlow<String?> = _syncAdultConsentUrl

    private var rememberConsentOnSyncSuccess = false

    init {
        viewModelScope.launch {
            SiteEndpoint.originFlow.drop(1).collect { onSiteSwitched() }
        }
    }

    private fun onSiteSwitched() {
        rememberConsentOnSyncSuccess = false
        _syncAdultConsentUrl.value = null
        _state.value = AccountUiState(signedIn = false, username = null)
        verification.remove("account:sync")
    }

    fun refreshSession() {
        _state.update { it.copy(signedIn = repository.signedIn, username = repository.username) }
    }

    fun sync(): Job = viewModelScope.launch {
        if (_state.value.sync.running) return@launch
        val startGeneration = SiteEndpoint.generation
        refreshSession()
        if (!_state.value.signedIn) {
            _state.update { it.copy(sync = SyncStatus(error = "尚未登录。")) }
            return@launch
        }
        verification.await("account:sync") { sync() }
        _state.update { it.copy(sync = SyncStatus(running = true, message = "正在验证会话…")) }
        val valid = try {
            repository.verifySession()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Ao3ChallengeRequiredException) {
            _state.update { it.copy(sync = SyncStatus()) }
            return@launch
        } catch (failure: Exception) {
            _state.update {
                it.copy(sync = SyncStatus(error = failure.message ?: "同步失败，请稍后重试。"))
            }
            return@launch
        }
        if (!valid) {
            repository.logout()
            _state.value = AccountUiState(
                sync = SyncStatus(error = "AO3 会话已失效，请重新登录后再同步。"),
            )
            verification.remove("account:sync")
            return@launch
        }
        _state.update {
            it.copy(sync = SyncStatus(running = true, message = "正在同步订阅与 Marked for Later…"))
        }
        if (SiteEndpoint.generation != startGeneration) return@launch
        val result = repository.syncAll { progress ->
            if (SiteEndpoint.generation == startGeneration) {
                _state.update { it.copy(sync = it.sync.copy(running = true, message = progress)) }
            }
        }
        if (SiteEndpoint.generation != startGeneration) return@launch
        if (result.needsAdultConsent) {
            _state.update { it.copy(sync = result) }
            verification.remove("account:sync")
            _syncAdultConsentUrl.value = result.adultConsentUrl
            return@launch
        }
        _state.update { it.copy(sync = result) }
        if (result.error == null) {
            syncRevision.value += 1
            verification.remove("account:sync")
            if (rememberConsentOnSyncSuccess) {
                rememberConsentOnSyncSuccess = false
                repository.rememberAdultConsent()
            }
        } else if (!result.needsVerification) {
            verification.remove("account:sync")
        }
    }

    fun confirmSyncAdultConsent() {
        _syncAdultConsentUrl.value = null
        repository.grantAdultConsent()
        rememberConsentOnSyncSuccess = true
        sync()
    }

    fun dismissSyncAdultConsent() {
        _syncAdultConsentUrl.value = null
        rememberConsentOnSyncSuccess = false
    }

    fun saveSession(username: String, session: String) {
        repository.saveSession(username, session)
        refreshSession()
    }

    fun logout() {
        viewModelScope.launch {
            repository.logout()
            _state.value = AccountUiState()
        }
    }

    fun clearChallenge() = repository.clearChallenge()

    fun onLocalSubscriptionsCleared() {
        _state.update {
            it.copy(sync = it.sync.copy(subscriptionsCount = 0, warning = null))
        }
    }

    fun confirmChallenge() = repository.confirmChallengeManually()

    fun retryPending() = verification.retryAll()
}

internal fun syncSummary(subscriptions: Int, later: Int, lastSuccessAt: Long?): String {
    if (lastSuccessAt == null) return "还没有同步过"
    val time = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(lastSuccessAt))
    return "订阅 $subscriptions · 待阅读 $later · 上次同步 $time"
}
