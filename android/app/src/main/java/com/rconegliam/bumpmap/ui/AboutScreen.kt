package com.rconegliam.bumpmap.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rconegliam.bumpmap.BuildConfig
import com.rconegliam.bumpmap.R

private const val WEBSITE_URL = "https://bumpmap.coneglis.com"

@Composable
internal fun AboutScreen(modifier: Modifier = Modifier) {
    val uriHandler = LocalUriHandler.current
    var websiteError by remember { mutableStateOf(false) }
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME))
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text(stringResource(R.string.about_developer), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.about_developer_name))
        Text(stringResource(R.string.about_developer_email))
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text(stringResource(R.string.about_website), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.about_website_description))
        TextButton(onClick = { websiteError = runCatching { uriHandler.openUri(WEBSITE_URL) }.isFailure }) {
            Text(WEBSITE_URL)
        }
        if (websiteError) {
            Text(stringResource(R.string.about_website_error), color = MaterialTheme.colorScheme.error)
        }
        Text(stringResource(R.string.about_map_data), style = MaterialTheme.typography.bodySmall)
    }
}
