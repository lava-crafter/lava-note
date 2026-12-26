// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaTooltip
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val SOURCE_URL = "https://github.com/lava-crafter/lava-note"

/** An entry of assets/licenses/components.json. The build checks that it covers every shipped module. */
@Serializable
internal data class LicensedComponent(
    val name: String,
    val license: String,
    val url: String,
    val modules: List<String>,
    val files: List<String>,
)

/** The app itself: its license and its NOTICE. */
private val AppComponent =
    LicensedComponent("Lava Note", "Apache-2.0", SOURCE_URL, emptyList(), listOf("NOTICE.txt", "Apache-2.0.txt"))

private fun Context.licenseAsset(name: String): String =
    assets.open("licenses/$name").bufferedReader().use { it.readText() }

internal fun licensedComponents(context: Context): List<LicensedComponent> =
    listOf(AppComponent) + Json.decodeFromString<List<LicensedComponent>>(context.licenseAsset("components.json"))

/** The component's texts in pieces small enough to lay out one at a time: PDFium's are very long. */
internal fun licenseParagraphs(context: Context, component: LicensedComponent): List<String> =
    component.files.flatMap { context.licenseAsset(it).trim('\n').split(Regex("\n{2,}")) }

@Composable
internal fun AboutSettingsGroup(onNavigateToLicenses: () -> Unit) {
    val context = LocalContext.current
    SettingsGroup(stringResource(R.string.settings_about)) {
        ListItem(
            headlineContent = { Text(stringResource(R.string.app_name)) },
            supportingContent = {
                Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
            },
            leadingContent = { Icon(Icons.Default.Info, null) },
        )
        SettingsClickableItem(
            title = stringResource(R.string.about_source_code),
            description = SOURCE_URL,
            icon = Icons.Default.Code,
            // Without a browser nothing opens; the address is on the screen.
            onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, SOURCE_URL.toUri())) } },
        )
        SettingsClickableItem(
            title = stringResource(R.string.about_licenses),
            description = stringResource(R.string.about_licenses_description),
            icon = Icons.Default.Description,
            onClick = onNavigateToLicenses,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LicensesScreen(onNavigateBack: () -> Unit) {
    val context = LocalContext.current
    val components by produceState(emptyList<LicensedComponent>(), context) {
        value = withContext(Dispatchers.IO) { licensedComponents(context) }
    }
    var openName by rememberSaveable { mutableStateOf<String?>(null) }
    val open = components.firstOrNull { it.name == openName }
    BackHandler(enabled = openName != null) { openName = null }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(openName ?: stringResource(R.string.about_licenses)) },
                navigationIcon = {
                    LavaTooltip(text = stringResource(R.string.common_back)) {
                        LavaIconButton(
                            onClick = { if (openName != null) openName = null else onNavigateBack() },
                            contentDescription = stringResource(R.string.common_back),
                            modifier = Modifier.automationTag(AutomationTags.settingsBack),
                        ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            if (openName == null) {
                LazyColumn(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                    items(components, key = { it.name }) { component ->
                        ListItem(
                            headlineContent = { Text(component.name) },
                            supportingContent = { Text(component.license) },
                            modifier = Modifier
                                .lavaFocusIndicator()
                                .clickable(role = Role.Button) { openName = component.name },
                        )
                    }
                }
            } else if (open != null) {
                LicenseText(open)
            }
        }
    }
}

@Composable
private fun LicenseText(component: LicensedComponent) {
    val context = LocalContext.current
    val paragraphs by produceState(emptyList<String>(), context, component) {
        value = withContext(Dispatchers.IO) { licenseParagraphs(context, component) }
    }
    LazyColumn(
        modifier = Modifier.widthIn(max = 760.dp).fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
    ) {
        item {
            Text(component.url, Modifier.padding(bottom = 16.dp), style = MaterialTheme.typography.bodyMedium)
        }
        items(paragraphs) { paragraph ->
            Text(paragraph, Modifier.fillMaxWidth().padding(bottom = 12.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
}
