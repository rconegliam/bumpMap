package com.rconegliam.bumpmap.report

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.google.gson.JsonParseException
import com.rconegliam.bumpmap.R
import com.rconegliam.bumpmap.sync.PilotMapApi
import com.rconegliam.bumpmap.ui.currentLocale
import java.io.IOException
import java.text.Collator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Brazil has 5,571 municipalities, so each state's list is loaded only when it is chosen. */
@Composable
internal fun CityPicker(city: ReportCity, places: MunicipalReport, onCitySelected: (ReportCity) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val states = places.states.orEmpty()
    OutlinedButton(onClick = { open = true }, enabled = places.cities.size > 1 || states.size > 1) {
        Text(stringResource(R.string.report_municipality, city.name))
    }
    if (open) {
        CityDialog(city, places, states, onDismiss = { open = false }) { option ->
            open = false
            if (option.id != city.id) onCitySelected(option)
        }
    }
}

@Composable
private fun CityDialog(
    city: ReportCity,
    places: MunicipalReport,
    states: List<ReportCity>,
    onDismiss: () -> Unit,
    onCitySelected: (ReportCity) -> Unit,
) {
    var stateId by rememberSaveable { mutableStateOf(city.stateId ?: places.city.stateId) }
    var query by rememberSaveable { mutableStateOf("") }
    var retry by remember { mutableStateOf(0) }
    var failed by remember(stateId, retry) { mutableStateOf(false) }
    var cities by remember(stateId, retry) {
        mutableStateOf(places.cities.takeIf { stateId == places.city.stateId })
    }
    val locale = currentLocale()
    LaunchedEffect(stateId, retry) {
        val state = stateId
        if (cities != null || state == null) return@LaunchedEffect
        try {
            val names = Collator.getInstance(locale)
            cities = withContext(Dispatchers.IO) { PilotMapApi.readCities(state) }
                .sortedWith { left, right -> names.compare(left.name, right.name) }
        } catch (_: IOException) {
            failed = true
        } catch (_: JsonParseException) {
            failed = true
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.report_close)) } },
        title = { Text(stringResource(R.string.report_choose_city)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (states.size > 1) {
                    StateMenu(states, stateId) {
                        stateId = it
                        query = ""
                    }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.report_search_city)) },
                    singleLine = true,
                )
                val options = cities
                when {
                    options != null -> CityList(options.matching(query), city) { onCitySelected(it.copy(stateId = stateId)) }
                    failed -> {
                        Text(stringResource(R.string.report_cities_failure))
                        TextButton(onClick = { retry++ }) { Text(stringResource(R.string.report_retry)) }
                    }
                    else -> CircularProgressIndicator(Modifier.size(24.dp))
                }
            }
        },
    )
}

@Composable
private fun CityList(options: List<ReportCity>, city: ReportCity, onSelect: (ReportCity) -> Unit) {
    if (options.isEmpty()) Text(stringResource(R.string.report_no_city))
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
        items(options, key = { it.id }) { option ->
            val current = option.id == city.id
            Text(
                option.name,
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { onSelect(option) }
                    .semantics { selected = current }
                    .padding(vertical = 14.dp),
                color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StateMenu(states: List<ReportCity>, stateId: String?, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = states.firstOrNull { it.id == stateId }?.name.orEmpty(),
            onValueChange = {},
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
            readOnly = true,
            singleLine = true,
            label = { Text(stringResource(R.string.report_state)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
        )
        ExposedDropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            states.forEach { state ->
                DropdownMenuItem(
                    text = { Text(state.name) },
                    onClick = {
                        expanded = false
                        if (state.id != stateId) onSelect(state.id)
                    },
                )
            }
        }
    }
}
