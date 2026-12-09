package com.rconegliam.bumpmap.map

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.rconegliam.bumpmap.R

@Composable
internal fun MapOrientationButton(orientation: MapOrientation, onChange: (MapOrientation) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val stateLabel = stringResource(orientation.label)
    Box {
        SmallFloatingActionButton(
            onClick = { expanded = true },
            modifier = Modifier.semantics { stateDescription = stateLabel },
        ) {
            Icon(
                painterResource(R.drawable.map_orientation_compass),
                contentDescription = stringResource(R.string.map_orientation),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            MapOrientation.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(option.label)) },
                    onClick = {
                        onChange(option)
                        expanded = false
                    },
                    modifier = Modifier.semantics { selected = option == orientation },
                    trailingIcon = if (option == orientation) {
                        { Icon(Icons.Filled.Check, contentDescription = null) }
                    } else null,
                )
            }
        }
    }
}
