/*
 * Wire
 * Copyright (C) 2024 Wire Swiss GmbH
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

package com.wire.android.ui.home.settings.privacy

import com.wire.android.BuildConfig
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.wire.android.ui.home.settings.privacySettingsViewModel
import com.wire.android.R
import com.wire.android.ui.common.colorsScheme
import com.wire.android.ui.common.dimensions
import com.wire.android.ui.common.divider.WireDivider
import com.wire.android.ui.common.preview.MultipleThemePreviews
import com.wire.android.ui.common.scaffold.WireScaffold
import com.wire.android.ui.common.topappbar.WireCenterAlignedTopAppBar
import com.wire.android.ui.home.conversations.details.options.ArrowType
import com.wire.android.ui.home.conversations.details.options.GroupConversationOptionsItem
import com.wire.android.ui.home.settings.SwitchState
import com.wire.android.ui.theme.WireTheme

@Composable
fun PrivacySettingsConfigScreen(
    onBackPressed: () -> Unit,
    viewModel: PrivacySettingsViewModel = privacySettingsViewModel()
) {
    with(viewModel) {
        PrivacySettingsScreenContent(
            isAnonymousUsageDataEnabled = state.isAnalyticsUsageEnabled,
            shouldShowAnalyticsUsage = state.shouldShowAnalyticsUsage,
            areReadReceiptsEnabled = state.areReadReceiptsEnabled,
            setReadReceiptsState = ::setReadReceiptsState,
            areLinkPreviewsEnabled = state.areLinkPreviewsEnabled,
            setLinkPreviewsState = ::setLinkPreviewsState,
            isTypingIndicatorEnabled = state.isTypingIndicatorEnabled,
            setTypingIndicatorState = ::setTypingIndicatorState,
            screenshotCensoringConfig = state.screenshotCensoringConfig,
            setScreenshotCensoringConfig = ::setScreenshotCensoringConfig,
            setAnonymousUsageDataEnabled = ::setAnonymousUsageDataEnabled,
            onBackPressed = onBackPressed,
        )
    }
}

@Composable
fun PrivacySettingsScreenContent(
    isAnonymousUsageDataEnabled: Boolean,
    shouldShowAnalyticsUsage: Boolean,
    areReadReceiptsEnabled: Boolean,
    setReadReceiptsState: (Boolean) -> Unit,
    areLinkPreviewsEnabled: Boolean,
    setLinkPreviewsState: (Boolean) -> Unit,
    isTypingIndicatorEnabled: Boolean,
    setTypingIndicatorState: (Boolean) -> Unit,
    screenshotCensoringConfig: ScreenshotCensoringConfig,
    setScreenshotCensoringConfig: (Boolean) -> Unit,
    setAnonymousUsageDataEnabled: (Boolean) -> Unit,
    onBackPressed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    WireScaffold(
        modifier = modifier,
        topBar = {
            WireCenterAlignedTopAppBar(
                onNavigationPressed = onBackPressed,
                elevation = dimensions().spacing0x,
                title = stringResource(id = R.string.settings_privacy_settings_label)
            )
        }
    ) { internalPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(internalPadding)
        ) {
            if (shouldShowAnalyticsUsage) {
                GroupConversationOptionsItem(
                    title = stringResource(id = R.string.settings_send_anonymous_usage_data_title),
                    switchState = SwitchState.Enabled(value = isAnonymousUsageDataEnabled, onCheckedChange = setAnonymousUsageDataEnabled),
                    arrowType = ArrowType.NONE,
                    subtitle = stringResource(id = R.string.settings_send_anonymous_usage_data_description)
                )
            }
            WireDivider(color = colorsScheme().divider)
            NovaNotificationPreviewItem()
            WireDivider(color = colorsScheme().divider)
            NovaOpenInMapsItem()
            WireDivider(color = colorsScheme().divider)
            GroupConversationOptionsItem(
                title = stringResource(R.string.settings_send_read_receipts),
                switchState = SwitchState.Enabled(value = areReadReceiptsEnabled, onCheckedChange = setReadReceiptsState),
                arrowType = ArrowType.NONE,
                subtitle = stringResource(id = R.string.settings_send_read_receipts_description)
            )
            WireDivider(color = colorsScheme().divider)
            if (BuildConfig.LINK_PREVIEW_ENABLED) {
                GroupConversationOptionsItem(
                    title = stringResource(R.string.settings_link_previews),
                    switchState = SwitchState.Enabled(value = areLinkPreviewsEnabled, onCheckedChange = setLinkPreviewsState),
                    arrowType = ArrowType.NONE,
                    subtitle = stringResource(id = R.string.settings_link_previews_description)
                )
                WireDivider(color = colorsScheme().divider)
            }
            GroupConversationOptionsItem(
                title = stringResource(R.string.settings_censor_screenshots),
                switchState = when (screenshotCensoringConfig) {
                    ScreenshotCensoringConfig.DISABLED ->
                        SwitchState.Enabled(value = false, onCheckedChange = setScreenshotCensoringConfig)

                    ScreenshotCensoringConfig.ENABLED_BY_USER ->
                        SwitchState.Enabled(value = true, onCheckedChange = setScreenshotCensoringConfig)

                    ScreenshotCensoringConfig.ENFORCED_BY_TEAM ->
                        SwitchState.Disabled(value = true)
                },
                arrowType = ArrowType.NONE,
                subtitle = stringResource(
                    id = when (screenshotCensoringConfig) {
                        ScreenshotCensoringConfig.ENFORCED_BY_TEAM -> R.string.settings_censor_screenshots_enforced_by_team_description
                        else -> R.string.settings_censor_screenshots_description
                    }
                )
            )
            WireDivider(color = colorsScheme().divider)
            GroupConversationOptionsItem(
                title = stringResource(R.string.settings_show_typing_indicator_title),
                switchState = SwitchState.Enabled(value = isTypingIndicatorEnabled, onCheckedChange = setTypingIndicatorState),
                arrowType = ArrowType.NONE,
                subtitle = stringResource(id = R.string.settings_show_typing_indicator_description)
            )
        }
    }
}

@Composable
@MultipleThemePreviews
fun PreviewSendReadReceipts() = WireTheme {
    PrivacySettingsScreenContent(
        isAnonymousUsageDataEnabled = true,
        shouldShowAnalyticsUsage = true,
        areReadReceiptsEnabled = true,
        setReadReceiptsState = {},
        areLinkPreviewsEnabled = false,
        setLinkPreviewsState = {},
        isTypingIndicatorEnabled = true,
        setTypingIndicatorState = {},
        screenshotCensoringConfig = ScreenshotCensoringConfig.DISABLED,
        setScreenshotCensoringConfig = {},
        setAnonymousUsageDataEnabled = {},
        onBackPressed = {},
    )
}

/**
 * Nova E2E (Joe, Privatsphäre-Plan, gleich wie iOS): Nachrichtenvorschau in Mitteilungen, je Gerät, Standard aus.
 * Einschalten nur nach Warnung.
 */
@Composable
private fun NovaNotificationPreviewItem() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var enabled by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(com.wire.android.notification.NovaNotificationPreview.isEnabled(context))
    }
    var showWarning by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    GroupConversationOptionsItem(
        title = stringResource(R.string.nova_settings_notification_preview),
        switchState = SwitchState.Enabled(value = enabled, onCheckedChange = { neu ->
            if (neu) {
                showWarning = true
            } else {
                com.wire.android.notification.NovaNotificationPreview.setEnabled(context, false)
                enabled = false
            }
        }),
        arrowType = ArrowType.NONE,
        subtitle = stringResource(id = R.string.nova_settings_notification_preview_description)
    )
    if (showWarning) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showWarning = false },
            title = { androidx.compose.material3.Text(stringResource(R.string.nova_preview_warning_title)) },
            text = { androidx.compose.material3.Text(stringResource(R.string.nova_preview_warning_message)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    com.wire.android.notification.NovaNotificationPreview.setEnabled(context, true)
                    enabled = true
                    showWarning = false
                }) { androidx.compose.material3.Text(stringResource(R.string.nova_preview_warning_confirm)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showWarning = false }) {
                    androidx.compose.material3.Text(stringResource(R.string.nova_preview_warning_cancel))
                }
            }
        )
    }
}

/** Nova E2E (wie iOS Aufgabe 15): Standort in Karten öffnen erlauben, je Gerät, Standard aus */
@Composable
private fun NovaOpenInMapsItem() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var allowed by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(com.wire.android.util.NovaPrivacySettings.allowsOpenInMaps(context))
    }
    GroupConversationOptionsItem(
        title = stringResource(R.string.nova_settings_allow_open_in_maps),
        switchState = SwitchState.Enabled(value = allowed, onCheckedChange = { neu ->
            com.wire.android.util.NovaPrivacySettings.setAllowsOpenInMaps(context, neu)
            allowed = neu
        }),
        arrowType = ArrowType.NONE,
        subtitle = stringResource(id = R.string.nova_settings_allow_open_in_maps_description)
    )
}
