/*
 * Nova E²E
 * Copyright (C) 2026 Avegando AI Labs LLC
 * based on Wire, Copyright (C) 2024 Wire Swiss GmbH
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see http://www.gnu.org/licenses/.
 */
package com.wire.android.ui.settings.about

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import com.wire.android.R
import com.wire.android.appLogger
import com.wire.android.model.Clickable
import com.wire.android.ui.common.R as commonR
import com.wire.android.ui.common.dimensions
import com.wire.android.ui.common.rowitem.SectionHeader
import com.wire.android.ui.common.scaffold.WireScaffold
import com.wire.android.ui.common.topappbar.NavigationIconType
import com.wire.android.ui.common.topappbar.WireCenterAlignedTopAppBar
import com.wire.android.ui.home.settings.SettingsItem
import com.wire.android.ui.theme.WireTheme
import com.wire.android.ui.theme.wireColorScheme
import com.wire.android.ui.theme.wireTypography
import com.wire.android.util.CustomTabsHelper
import com.wire.android.util.ui.PreviewMultipleThemes

/**
 * Nova E²E: „Über Nova E²E“ und Unterseite „Open-Source-Lizenzen“ wie freigegebener Text (Joe, 15.11.2026;
 * docs/TEXT-UEBER-NOVA-E2E-FUER-WEB.md, Texte identisch mit iOS). Quellcode-Link auf das öffentliche Repo (Joe, 01.12.2026, GPL).
 * Mit [USE_NOVA_ABOUT_LAYOUT] = false wieder das Wire-Layout (Website, Legal, Datenschutz, Lizenzen,
 * Abhängigkeiten, Commit-ID, Version, Copyright) – abgeschaltet, nicht gelöscht.
 */
object NovaAboutThisApp {
    const val USE_NOVA_ABOUT_LAYOUT = true

    const val SUPPORT_EMAIL = "e2e@novaos.cloud"

    const val SOURCE_CODE_URL = "https://github.com/Joe69Ham/nova-e2e-android-app"

    /** Öffnet nur die Mail-App des Nutzers (mailto:, ACTION_SENDTO); kein Netz, keine Dritten. */
    fun openSupportEmail(context: Context) {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$SUPPORT_EMAIL"))
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            appLogger.w("Nova E2E: no mail app found for support contact")
        }
    }
}

@Composable
internal fun NovaAboutThisAppContent(
    state: AboutThisAppState,
    onBackPressed: () -> Unit,
    onItemClicked: (SettingsItem.DirectionItem) -> Unit,
    onOpenSourceLicensesClicked: () -> Unit,
) {
    val aboutThisAppContentState: AboutThisAppContentState = rememberAboutThisAppContentState()
    val context = LocalContext.current

    WireScaffold(
        topBar = {
            WireCenterAlignedTopAppBar(
                title = stringResource(id = R.string.nova_about_title),
                elevation = dimensions().spacing0x,
                navigationIconType = NavigationIconType.Back(),
                onNavigationPressed = onBackPressed
            )
        }
    ) { internalPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(aboutThisAppContentState.scrollState)
                .padding(internalPadding)
        ) {
            SectionHeader(name = stringResource(id = R.string.nova_about_section_support))
            NovaArrowItem(R.string.nova_about_support_website) { onItemClicked(SettingsItem.Support) }
            NovaArrowItem(R.string.nova_about_contact_support) { NovaAboutThisApp.openSupportEmail(context) }

            SectionHeader(name = stringResource(id = R.string.nova_about_section_nova))
            NovaArrowItem(R.string.nova_about_terms_of_use) { onItemClicked(SettingsItem.TermsOfUse) }
            NovaArrowItem(R.string.nova_about_privacy_policy) { onItemClicked(SettingsItem.PrivacyPolicy) }
            NovaArrowItem(R.string.nova_about_website) { onItemClicked(SettingsItem.WireWebsite) }

            NovaArrowItem(R.string.nova_about_open_source_licenses, onClick = onOpenSourceLicensesClicked)
            NovaArrowItem(R.string.nova_about_source_code) {
                CustomTabsHelper.launchUrl(context, NovaAboutThisApp.SOURCE_CODE_URL)
            }

            SettingsItem(
                title = stringResource(R.string.app_version),
                text = state.appName,
                trailingIcon = commonR.drawable.ic_copy,
                onIconPressed = Clickable(
                    enabled = true,
                    onClick = {
                        aboutThisAppContentState.copyToClipboard(state.appName)
                    }
                )
            )
            SettingsItem(text = stringResource(id = R.string.nova_about_copyright))
        }
    }
}

@Composable
private fun NovaArrowItem(textRes: Int, onClick: () -> Unit) {
    SettingsItem(
        text = stringResource(id = textRes),
        trailingIcon = commonR.drawable.ic_arrow_right,
        onRowPressed = Clickable(enabled = true, onClick = onClick)
    )
}

/** Nova E²E: Unterseite „Open-Source-Lizenzen“. */
@Composable
fun NovaOpenSourceLicensesScreen(
    onBackPressed: () -> Unit,
    onGplLicenseTextClicked: () -> Unit,
    onLicensesClicked: () -> Unit,
    onDependenciesClicked: () -> Unit,
) {
    WireScaffold(
        topBar = {
            WireCenterAlignedTopAppBar(
                title = stringResource(id = R.string.nova_about_open_source_licenses),
                elevation = dimensions().spacing0x,
                navigationIconType = NavigationIconType.Back(),
                onNavigationPressed = onBackPressed
            )
        }
    ) { internalPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(internalPadding)
        ) {
            NovaLicenseBlock(
                title = stringResource(id = R.string.nova_licenses_nova_title),
                text = stringResource(id = R.string.nova_about_copyright)
            )
            NovaLicenseBlock(
                title = stringResource(id = R.string.nova_licenses_wire_title),
                text = stringResource(id = R.string.nova_licenses_wire_text)
            )
            NovaLicenseBlock(
                title = stringResource(id = R.string.nova_licenses_license_title),
                text = stringResource(id = R.string.nova_licenses_license_text)
            )
            NovaArrowItem(R.string.nova_licenses_gpl_text_entry, onClick = onGplLicenseTextClicked)
            // Bestehende Wire-Seiten „Lizenzen“ und „Abhängigkeiten“ (Lizenzen der Fremdbibliotheken), Verhalten unverändert
            NovaArrowItem(R.string.settings_licenses_settings_label, onClick = onLicensesClicked)
            NovaArrowItem(R.string.settings_dependencies_label, onClick = onDependenciesClicked)
        }
    }
}

@Composable
private fun NovaLicenseBlock(title: String, text: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = dimensions().spacing16x, vertical = dimensions().spacing8x)
    ) {
        Text(
            text = title,
            style = MaterialTheme.wireTypography.title03,
            color = MaterialTheme.wireColorScheme.onBackground,
        )
        Text(
            text = text,
            style = MaterialTheme.wireTypography.body01,
            color = MaterialTheme.wireColorScheme.secondaryText,
            modifier = Modifier.padding(top = dimensions().spacing4x)
        )
    }
}

/** Nova E²E: vollständiger GPL-3.0-Text, offline aus res/raw/nova_gpl_3_0.txt (Kopie der Repo-Datei LICENSE). */
@Composable
fun NovaGplLicenseTextScreen(onBackPressed: () -> Unit) {
    val context = LocalContext.current
    val licenseText = remember {
        runCatching {
            context.resources.openRawResource(R.raw.nova_gpl_3_0).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
    }
    WireScaffold(
        topBar = {
            WireCenterAlignedTopAppBar(
                title = stringResource(id = R.string.nova_licenses_gpl_text_entry),
                elevation = dimensions().spacing0x,
                navigationIconType = NavigationIconType.Back(),
                onNavigationPressed = onBackPressed
            )
        }
    ) { internalPadding ->
        SelectionContainer(
            modifier = Modifier
                .fillMaxSize()
                .padding(internalPadding)
                .verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState())
        ) {
            Text(
                text = licenseText,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                color = MaterialTheme.wireColorScheme.onBackground,
                modifier = Modifier.padding(dimensions().spacing12x)
            )
        }
    }
}

@PreviewMultipleThemes
@Composable
private fun PreviewNovaAboutThisAppScreen() = WireTheme {
    NovaAboutThisAppContent(
        state = AboutThisAppState(commitish = "abcd-1234", appName = "4.1.9-1234-beta"),
        onBackPressed = { },
        onItemClicked = { },
        onOpenSourceLicensesClicked = { }
    )
}

@PreviewMultipleThemes
@Composable
private fun PreviewNovaOpenSourceLicensesScreen() = WireTheme {
    NovaOpenSourceLicensesScreen(
        onBackPressed = { },
        onGplLicenseTextClicked = { },
        onLicensesClicked = { },
        onDependenciesClicked = { }
    )
}
