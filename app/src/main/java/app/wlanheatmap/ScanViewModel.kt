package app.wlanheatmap

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import app.wlanheatmap.ar.FrameInfo
import app.wlanheatmap.model.ScanExport
import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import app.wlanheatmap.model.WifiSample
import app.wlanheatmap.wifi.WifiSampler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.hypot

data class ScanUiState(
    val tracking: Boolean = false,
    val position: Vec2? = null,
    val rssiDbm: Int? = null,
    val ssid: String? = null,
    val samples: List<WifiSample> = emptyList(),
    val walls: List<Wall> = emptyList(),
    val arError: String? = null,
)

class ScanViewModel(app: Application) : AndroidViewModel(app) {
    private val wifi = WifiSampler(app)
    private val json = Json { prettyPrint = true }
    private val _state = MutableStateFlow(ScanUiState())
    val state: StateFlow<ScanUiState> = _state

    /** Mindestabstand zwischen zwei Messpunkten in Metern. */
    private val sampleSpacingM = 0.5f

    /** Wird pro AR-Frame (GL-Thread) aufgerufen. */
    fun onFrame(frame: FrameInfo) {
        val cur = _state.value
        val pos = frame.position
        if (!frame.tracking || pos == null) {
            _state.value = cur.copy(tracking = false)
            return
        }
        val reading = wifi.read()
        val last = cur.samples.lastOrNull()
        val moved = last == null || hypot(pos.x - last.pos.x, pos.y - last.pos.y) >= sampleSpacingM
        val samples = if (moved && reading != null) {
            cur.samples + WifiSample(pos, reading.rssiDbm, reading.linkSpeedMbps)
        } else {
            cur.samples
        }
        _state.value = cur.copy(
            tracking = true,
            position = pos,
            rssiDbm = reading?.rssiDbm ?: cur.rssiDbm,
            ssid = reading?.ssid ?: cur.ssid,
            samples = samples,
            walls = frame.walls,
        )
    }

    fun setArError(message: String?) {
        _state.value = _state.value.copy(arError = message)
    }

    fun reset() {
        _state.value = ScanUiState()
    }

    /** Speichert den Scan als JSON im app-eigenen Ordner und gibt den Dateipfad zurück. */
    fun save(): File {
        val s = _state.value
        val export = ScanExport(s.ssid, System.currentTimeMillis(), s.samples, s.walls)
        val dir = getApplication<Application>().getExternalFilesDir(null)
            ?: getApplication<Application>().filesDir
        return File(dir, "scan-${export.createdAtMs}.json").also {
            it.writeText(json.encodeToString(export))
        }
    }
}
