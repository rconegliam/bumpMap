package com.rconegliam.bumpmap.report

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.rconegliam.bumpmap.R
import com.rconegliam.bumpmap.detection.RoadQuality
import com.rconegliam.bumpmap.detection.color
import com.rconegliam.bumpmap.detection.labelRes
import com.rconegliam.bumpmap.sync.PilotMapApi
import com.rconegliam.bumpmap.ui.currentLocale
import com.google.gson.JsonParseException
import java.io.IOException
import java.math.RoundingMode
import java.text.NumberFormat
import java.text.Normalizer
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun MunicipalReportScreen(
    selectedCity: String?,
    onCitySelected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var retry by remember { mutableStateOf(0) }
    var cities by remember { mutableStateOf(emptyList<ReportCity>()) }
    var defaultCity by remember { mutableStateOf<ReportCity?>(null) }
    var report by remember(selectedCity, retry) { mutableStateOf<MunicipalReport?>(null) }
    var failed by remember(selectedCity, retry) { mutableStateOf(false) }
    var showStreets by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(selectedCity, retry) {
        try {
            val loaded = withContext(Dispatchers.IO) { PilotMapApi.readMunicipalReport(selectedCity) }
            cities = loaded.cities
            if (selectedCity == null) defaultCity = loaded.city
            report = loaded
        } catch (_: IOException) {
            failed = true
        } catch (_: JsonParseException) {
            failed = true
        }
    }

    val locale = currentLocale()
    val number = remember(locale) {
        NumberFormat.getNumberInstance(locale).apply {
            maximumFractionDigits = 2
            roundingMode = RoundingMode.HALF_UP
        }
    }
    val percent = remember(locale) {
        NumberFormat.getPercentInstance(locale).apply {
            maximumFractionDigits = 1
            roundingMode = RoundingMode.HALF_UP
        }
    }
    val dateFormat = remember(locale) {
        val localizedDate = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        val municipalTimeZone = ZoneId.of("America/Sao_Paulo")
        localizedDate.withLocale(locale).withZone(municipalTimeZone)
    }
    val loaded = report
    val city = loaded?.city ?: cities.firstOrNull { it.id == selectedCity } ?: defaultCity

    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            ReportHeading(stringResource(R.string.report_title))
            if (city != null) CityPicker(city, cities, onCitySelected)
        }
        if (loaded == null) {
            item {
                if (failed) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.report_failure))
                        Button(onClick = { retry++ }) { Text(stringResource(R.string.report_retry)) }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                        Text(stringResource(R.string.report_loading))
                    }
                }
            }
        } else {
            item {
                val updated = loaded.summary.lastUpdate?.let {
                    try {
                        dateFormat.format(OffsetDateTime.parse(it))
                    } catch (_: DateTimeParseException) {
                        null
                    }
                }
                ReportHeading(stringResource(R.string.report_summary))
                Text(stringResource(R.string.report_period), style = MaterialTheme.typography.bodySmall)
                Text(
                    stringResource(R.string.report_updated, updated ?: stringResource(R.string.report_no_date)),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            item { SummaryMetrics(loaded.summary, number) }
            item {
                ReportHeading(stringResource(R.string.report_quality))
                QualityBreakdown(loaded.summary.quality, number, percent)
            }
            item {
                Text(stringResource(R.string.report_method), style = MaterialTheme.typography.bodySmall)
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !showStreets,
                        onClick = { showStreets = false },
                        label = { Text(stringResource(R.string.report_segments)) },
                    )
                    FilterChip(
                        selected = showStreets,
                        onClick = { showStreets = true },
                        label = { Text(stringResource(R.string.report_streets)) },
                    )
                }
                ReportHeading(stringResource(if (showStreets) R.string.report_top_streets else R.string.report_top_segments))
            }
            if (showStreets) {
                if (loaded.streets.isEmpty()) item { Text(stringResource(R.string.report_empty)) }
                itemsIndexed(loaded.streets) { index, street ->
                    RankingCard(index, street.name, number.format(street.penalty), street.potholes, street.speedBumps) {
                        Text(stringResource(R.string.report_segment_count, number.format(street.segments)))
                    }
                }
            } else {
                if (loaded.segments.isEmpty()) item { Text(stringResource(R.string.report_empty)) }
                itemsIndexed(loaded.segments) { index, segment ->
                    val uriHandler = LocalUriHandler.current
                    RankingCard(index, segment.name, number.format(segment.penalty), segment.potholes, segment.speedBumps) {
                        RoadQuality.entries.firstOrNull { it.code == segment.quality }?.let { quality ->
                            Text(stringResource(quality.labelRes))
                        }
                        Text(stringResource(R.string.report_segment_passages, number.format(segment.passages)))
                        TextButton(onClick = {
                            val latitude = segment.latitude
                            val longitude = segment.longitude
                            val url = "https://www.openstreetmap.org/?mlat=$latitude&mlon=$longitude" +
                                "#map=18/$latitude/$longitude"
                            runCatching {
                                uriHandler.openUri(url)
                            }
                        }) {
                            Text(stringResource(R.string.report_segment_location))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportHeading(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun CityPicker(city: ReportCity, cities: List<ReportCity>, onCitySelected: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(onClick = { expanded = true }) {
        Text(stringResource(R.string.report_municipality, city.displayName()))
    }
    if (!expanded) return

    var query by rememberSaveable { mutableStateOf("") }
    val search = query.trim()
    val language = currentLocale().language
    var remoteMatches by remember(search, language) { mutableStateOf<List<ReportCity>?>(null) }
    var searching by remember(search, language) { mutableStateOf(search.length >= 2) }
    LaunchedEffect(search, language) {
        if (search.length < 2) return@LaunchedEffect
        delay(300)
        try {
            remoteMatches = withContext(Dispatchers.IO) { PilotMapApi.searchMunicipalities(search, language) }
        } catch (_: IOException) {
            // Older servers and offline devices can still search the loaded reports.
        } catch (_: JsonParseException) {
            // Use the loaded reports if the place response cannot be decoded.
        } finally {
            searching = false
        }
    }
    val options = remember(cities) {
        cities.map { option -> option to "${option.displayName()} ${option.id}".searchText() }
    }
    val matches = remember(options, query) {
        val words = query.searchText().split(Regex("\\s+")).filter(String::isNotEmpty)
        options.filter { (_, searchLabel) -> words.all { it in searchLabel } }.map { it.first }
    }
    AlertDialog(
        onDismissRequest = { expanded = false },
        title = { Text(stringResource(R.string.report_city_search)) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.take(80) },
                    label = { Text(stringResource(R.string.report_city_search_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                val visible = remoteMatches ?: matches
                if (searching && visible.isEmpty()) {
                    CircularProgressIndicator(Modifier.padding(top = 12.dp).size(24.dp))
                } else if (visible.isEmpty()) {
                    Text(stringResource(R.string.report_city_search_empty), Modifier.padding(top = 12.dp))
                }
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(visible, key = { it.id }) { option ->
                        DropdownMenuItem(
                            text = { Text(option.displayName()) },
                            onClick = {
                                expanded = false
                                if (option.id != city.id) onCitySelected(option.id)
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { expanded = false }) {
                Text(stringResource(R.string.report_city_search_close))
            }
        },
    )
}

private val accents = Regex("\\p{M}+")
private fun String.searchText(): String =
    Normalizer.normalize(this, Normalizer.Form.NFD).replace(accents, "").lowercase(Locale.ROOT)

private fun ReportCity.displayName(): String {
    val state = id.substringAfter("BR-", "").substringBefore('-')
    return if (state.length == 2) "$name ($state)" else name
}

@Composable
private fun SummaryMetrics(summary: MunicipalSummary, number: NumberFormat) {
    val metrics = listOf(
        R.string.report_km to number.format(summary.km),
        R.string.report_trips to number.format(summary.passages),
        R.string.map_filter_potholes to number.format(summary.potholes),
        R.string.map_filter_bumps to number.format(summary.speedBumps),
        R.string.report_bumps_per_km to summary.speedBumpsPerKm(number),
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        metrics.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (label, value) ->
                    Card(Modifier.weight(1f)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(value, style = MaterialTheme.typography.headlineSmall)
                            Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QualityBreakdown(counts: Map<String, Long>, number: NumberFormat, percent: NumberFormat) {
    val total = RoadQuality.entries.sumOf { counts[it.code] ?: 0 }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        RoadQuality.entries.forEach { quality ->
            val count = counts[quality.code] ?: 0
            val share = if (total > 0) count.toDouble() / total else 0.0
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(10.dp).background(Color(quality.color), CircleShape))
                Text(stringResource(quality.labelRes), Modifier.weight(1f))
                Text(stringResource(R.string.report_quality_share, number.format(count), percent.format(share)))
            }
        }
    }
}

@Composable
private fun RankingCard(
    index: Int,
    name: String,
    penalty: String,
    potholes: Long,
    speedBumps: Long,
    details: @Composable () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.report_rank, index + 1, name), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.report_penalty, penalty))
            Text(stringResource(R.string.map_obstacle_counts, potholes, speedBumps))
            details()
        }
    }
}
