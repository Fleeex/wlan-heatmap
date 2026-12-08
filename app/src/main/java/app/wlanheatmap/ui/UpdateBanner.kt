package app.wlanheatmap.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.wlanheatmap.update.UpdateState

/** Zeigt den Update-Status oberhalb der Tabs an; bei Idle wird nichts gezeichnet. */
@Composable
fun UpdateBanner(
    state: UpdateState,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (state is UpdateState.Idle) return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    modifier = Modifier.weight(1f),
                    text = when (state) {
                        is UpdateState.Checking -> "Suche nach Updates …"
                        is UpdateState.UpToDate -> "Die App ist aktuell (Build ${state.build})."
                        is UpdateState.Available -> "Update verfügbar: Build ${state.info.build} (installiert: Build ${state.installed})."
                        is UpdateState.Downloading -> "Lade Update … ${(state.progress * 100).toInt()} %"
                        is UpdateState.Ready ->
                            if (state.needsPermission) {
                                "Bitte „Installation erlauben“ aktivieren, zurückkehren und erneut tippen."
                            } else {
                                "Update geladen."
                            }
                        is UpdateState.Error -> state.message
                        UpdateState.Idle -> ""
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                when (state) {
                    is UpdateState.Available -> Button(onClick = onDownload) { Text("Laden") }
                    is UpdateState.Ready -> Button(onClick = onInstall) { Text("Installieren") }
                    is UpdateState.UpToDate, is UpdateState.Error -> TextButton(onClick = onDismiss) { Text("OK") }
                    else -> Unit
                }
            }
            if (state is UpdateState.Downloading) {
                LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            }
        }
    }
}
