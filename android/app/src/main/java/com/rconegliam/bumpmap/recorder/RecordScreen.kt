package com.rconegliam.bumpmap.recorder

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.ExistingWorkPolicy
import com.rconegliam.bumpmap.R
import com.rconegliam.bumpmap.detection.labelRes
import com.rconegliam.bumpmap.sync.RecordingSync
import com.rconegliam.bumpmap.sync.SyncUiState
import com.rconegliam.bumpmap.sync.rememberSyncState
import com.rconegliam.bumpmap.ui.currentLocale
import kotlinx.coroutines.delay

@Composable
fun RecordScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val status by RecorderState.status.collectAsStateWithLifecycle()
    val sync = rememberSyncState()

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(stringResource(R.string.record_title), style = MaterialTheme.typography.headlineSmall)
            Text(
                stringResource(R.string.record_description),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        item { StatusCard(status) }
        item { RecordingButton(status.isRecording, Modifier.fillMaxWidth()) }
        item {
            UploadCard(sync, onRetry = { RecordingSync.enqueue(context, ExistingWorkPolicy.REPLACE) })
        }
    }
}

@Composable
private fun UploadCard(sync: SyncUiState, onRetry: () -> Unit) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.uploads_title), style = MaterialTheme.typography.titleMedium)
            Text(
                if (sync.pending.groups == 0) {
                    stringResource(R.string.uploads_done)
                } else {
                    pluralStringResource(
                        R.plurals.uploads_pending,
                        sync.pending.groups,
                        sync.pending.groups,
                        Formatter.formatShortFileSize(context, sync.pending.bytes),
                    )
                },
            )
            sync.message?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
            Text(stringResource(R.string.uploads_note), style = MaterialTheme.typography.bodySmall)
            if (sync.pending.groups > 0 && !sync.running) {
                FilledTonalButton(onClick = onRetry) { Text(stringResource(R.string.uploads_retry)) }
            }
        }
    }
}

@Composable
private fun StatusCard(status: RecorderStatus) {
    val locale = currentLocale()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(status.isRecording) {
        while (status.isRecording) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(if (status.isRecording) R.string.record_status_recording else R.string.record_status_idle),
                style = MaterialTheme.typography.titleMedium,
                color = if (status.isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            if (status.isRecording) {
                val elapsedSeconds = ((now - status.startedAtMs) / 1000).coerceAtLeast(0)
                Text(stringResource(R.string.record_elapsed, DateUtils.formatElapsedTime(elapsedSeconds)))
                val speed = status.speedKmh
                Text(
                    if (speed == null) {
                        stringResource(R.string.record_speed_unknown)
                    } else {
                        stringResource(R.string.record_speed, String.format(locale, "%.0f", speed))
                    },
                )
                status.accuracyM?.let {
                    Text(stringResource(R.string.record_gps_accuracy, String.format(locale, "%.0f", it)))
                }
                val quality = status.roadQuality
                val score = status.roadScore
                Text(
                    if (quality == null || score == null) {
                        stringResource(R.string.record_quality_waiting)
                    } else {
                        stringResource(R.string.record_quality, stringResource(quality.labelRes), score)
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(stringResource(R.string.record_potholes, status.potholes))
                Text(stringResource(R.string.record_bumps, status.speedBumps))
                Text(stringResource(R.string.record_shake, String.format(locale, "%.2f", status.shakeRms)))
                Text(stringResource(R.string.record_samples, status.sensorSamples))
            }
        }
    }
}
