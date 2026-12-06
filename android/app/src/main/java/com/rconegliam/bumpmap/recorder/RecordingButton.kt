package com.rconegliam.bumpmap.recorder

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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

@Composable
internal fun RecordingButton(isRecording: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var permissionDenied by rememberSaveable { mutableStateOf(false) }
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

    Column(horizontalAlignment = Alignment.End) {
        Button(
            onClick = {
                permissionDenied = false
                when {
                    isRecording -> RecorderService.stop(context)
                    permissions.all {
                        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
                    } -> RecorderService.start(context)
                    else -> permissionLauncher.launch(permissions)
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
}
