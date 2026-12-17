package com.rconegliam.bumpmap.recorder

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import com.rconegliam.bumpmap.R

private const val RECORDING_DISCLOSURE_ACKNOWLEDGED = "recording-disclosure-acknowledged"

@Composable
internal fun RecordingButton(isRecording: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val recordingPreferences = remember(context) {
        context.getSharedPreferences("recording-privacy", Context.MODE_PRIVATE)
    }
    var permissionDenied by rememberSaveable { mutableStateOf(false) }
    var showDisclosure by rememberSaveable { mutableStateOf(false) }
    val permissions = remember {
        buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        permissionDenied = !RecorderService.hasLocationPermission(context)
        if (!permissionDenied) RecorderService.start(context)
    }
    val requestRecording = {
        if (permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) {
            RecorderService.start(context)
        } else {
            permissionLauncher.launch(permissions)
        }
    }

    Column(horizontalAlignment = Alignment.End) {
        Button(
            onClick = {
                permissionDenied = false
                when {
                    isRecording -> RecorderService.stop(context)
                    !recordingPreferences.getBoolean(RECORDING_DISCLOSURE_ACKNOWLEDGED, false) -> showDisclosure = true
                    else -> requestRecording()
                }
            },
            colors = if (isRecording) {
                ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            } else {
                ButtonDefaults.buttonColors()
            },
            modifier = modifier,
        ) {
            Text(stringResource(if (isRecording) R.string.record_stop else R.string.record_start))
        }
        if (permissionDenied && !isRecording) {
            Text(stringResource(R.string.permission_denied), color = MaterialTheme.colorScheme.error)
        }
    }
    if (showDisclosure) {
        AlertDialog(
            onDismissRequest = { showDisclosure = false },
            title = { Text(stringResource(R.string.record_disclosure_title)) },
            text = {
                Text(
                    stringResource(R.string.record_disclosure_body),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    recordingPreferences.edit().putBoolean(RECORDING_DISCLOSURE_ACKNOWLEDGED, true).apply()
                    showDisclosure = false
                    requestRecording()
                }) { Text(stringResource(R.string.record_disclosure_continue)) }
            },
            dismissButton = {
                TextButton(onClick = { showDisclosure = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}
