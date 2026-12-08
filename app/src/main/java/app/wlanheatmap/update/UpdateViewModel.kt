package app.wlanheatmap.update

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val build: Int) : UpdateState
    data class Available(val info: UpdateInfo, val installed: Int) : UpdateState
    data class Downloading(val progress: Float) : UpdateState
    data class Ready(val file: File, val needsPermission: Boolean = false) : UpdateState
    data class Error(val message: String) : UpdateState
}

class UpdateViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    /** [manual] = true zeigt auch „Aktuell“ und Fehler an; der automatische Check bleibt still. */
    fun check(manual: Boolean) {
        if (_state.value is UpdateState.Checking || _state.value is UpdateState.Downloading) return
        _state.value = UpdateState.Checking
        viewModelScope.launch(Dispatchers.IO) {
            val current = Updater.currentBuild(getApplication())
            _state.value = try {
                val latest = Updater.fetchLatest()
                when {
                    latest != null && latest.build > current -> UpdateState.Available(latest, current)
                    manual -> UpdateState.UpToDate(current)
                    else -> UpdateState.Idle
                }
            } catch (e: Exception) {
                if (manual) UpdateState.Error("Update-Suche fehlgeschlagen: ${e.message}") else UpdateState.Idle
            }
        }
    }

    fun download() {
        val available = _state.value as? UpdateState.Available ?: return
        _state.value = UpdateState.Downloading(0f)
        viewModelScope.launch(Dispatchers.IO) {
            _state.value = try {
                val file = Updater.download(getApplication(), available.info) {
                    _state.value = UpdateState.Downloading(it)
                }
                UpdateState.Ready(file)
            } catch (e: Exception) {
                UpdateState.Error("Download fehlgeschlagen: ${e.message}")
            }
        }
    }

    fun install() {
        val ready = _state.value as? UpdateState.Ready ?: return
        val started = Updater.install(getApplication(), ready.file)
        _state.value = ready.copy(needsPermission = !started)
    }

    fun dismiss() {
        _state.value = UpdateState.Idle
    }
}
