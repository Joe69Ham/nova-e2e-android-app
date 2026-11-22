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
package com.wire.android.screenshot

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.wire.android.ui.calling.incoming.PreviewIncomingCallTablet
import com.wire.android.ui.calling.incoming.PreviewIncomingCallWithPicture
import com.wire.android.ui.calling.incoming.PreviewIncomingOneOnOneCallScreen
import com.wire.android.ui.calling.ongoing.PreviewOngoingCallAudio
import com.wire.android.ui.calling.ongoing.PreviewOngoingCallAudioTablet

@Preview(name = "Incoming initials", widthDp = 390, heightDp = 844)
@PreviewTest
@Composable
fun IncomingCallInitialsScreenshot() = PreviewIncomingOneOnOneCallScreen()

@Preview(name = "Incoming with picture", widthDp = 390, heightDp = 844)
@PreviewTest
@Composable
fun IncomingCallPictureScreenshot() = PreviewIncomingCallWithPicture()

@Preview(name = "Incoming tablet", widthDp = 840, heightDp = 1200)
@PreviewTest
@Composable
fun IncomingCallTabletScreenshot() = PreviewIncomingCallTablet()

@Preview(name = "Ongoing audio", widthDp = 390, heightDp = 844)
@PreviewTest
@Composable
fun OngoingCallAudioScreenshot() = PreviewOngoingCallAudio()

@Preview(name = "Ongoing tablet", widthDp = 840, heightDp = 1200)
@PreviewTest
@Composable
fun OngoingCallTabletScreenshot() = PreviewOngoingCallAudioTablet()
