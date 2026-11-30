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
package com.wire.android.ui.home.messagecomposer.recordaudio

import android.content.Context
import com.waz.audioeffect.AudioEffect
import com.wire.android.appLogger
import com.wire.android.util.dispatchers.DispatcherProvider
import kotlinx.coroutines.withContext
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.SingleIn
import java.io.File

@SingleIn(AppScope::class)
class GenerateAudioFileWithEffectsUseCase @Inject constructor(
    private val dispatchers: DispatcherProvider,
) {
    /**
     * Note: This UseCase can't be tested as we cannot mock `AudioEffect` from AVS.
     * Generates audio file with effects on received path from the original file path.
     *
     * @return true if the effects file was written; on failure it is removed and false is returned.
     */
    suspend operator fun invoke(
        context: Context,
        originalFilePath: String,
        effectsFilePath: String
    ): Boolean = withContext(dispatchers.io()) {
        appLogger.i("[$TAG] -> Start generating audio file with effects")

        val audioEffect = AudioEffect(context)
        val effectType = AudioEffect.AVS_AUDIO_EFFECT_VOCODER_MED
        val reduceNoise = true

        val audioEffectsResult = audioEffect.applyEffectWav(
            originalFilePath,
            effectsFilePath,
            effectType,
            reduceNoise
        )

        if (audioEffectsResult > -1) {
            appLogger.i("[$TAG] -> Audio file with effects generated successfully.")
            true
        } else {
            appLogger.w("[$TAG] -> There was an issue with generating audio file with effects.")
            // Nova E2E: never keep a partial effects file, the unfiltered recording is used instead
            File(effectsFilePath).delete()
            false
        }
    }

    private companion object {
        const val TAG = "GenerateAudioFileWithEffectsUseCase"
    }
}
