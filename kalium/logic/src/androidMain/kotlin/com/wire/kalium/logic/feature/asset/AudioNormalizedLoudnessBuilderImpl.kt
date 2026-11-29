/*
 * Wire
 * Copyright (C) 2025 Wire Swiss GmbH
 * Nova E2E changes: Copyright (C) 2026 Avegando AI Labs LLC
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
package com.wire.kalium.logic.feature.asset

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.wire.kalium.common.logger.kaliumLogger
import com.wire.kalium.logic.feature.asset.AudioNormalizedLoudnessBuilder.Companion.MAX_SIZE
import com.wire.kalium.logic.feature.asset.AudioNormalizedLoudnessBuilder.Companion.MAX_VALUE
import com.wire.kalium.logic.feature.asset.AudioNormalizedLoudnessBuilder.Companion.TAG
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext

/**
 * Nova E2E: decodes the audio file with the platform decoder (MediaExtractor + MediaCodec) and builds the waveform in
 * Kotlin ([NormalizedLoudnessAccumulator]). AVS `AudioEffect.amplitudeGenerate` is no longer used here: it crashed the app
 * process (SIGFPE, integer division by zero) for silent or very quiet audio – both when sending a recording and in the
 * background worker when receiving an audio message. Any decoding problem now just means "no waveform" (null).
 */
internal actual class AudioNormalizedLoudnessBuilderImpl(
    private val dispatcher: CoroutineDispatcher,
) : AudioNormalizedLoudnessBuilder {

    actual override suspend operator fun invoke(filePath: String): ByteArray? = withContext(dispatcher) {
        kaliumLogger.i("[$TAG] -> Start generating audio waves mask")
        val result = try {
            val accumulator = NormalizedLoudnessAccumulator()
            if (decodeInto(filePath, accumulator)) {
                accumulator.build(MAX_SIZE, MAX_VALUE)?.let { values -> ByteArray(values.size) { values[it].toByte() } }
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            kaliumLogger.w("[$TAG] -> Decoding failed: ${e.javaClass.simpleName}")
            null
        }
        if (result == null) {
            kaliumLogger.w("[$TAG] -> There was an issue with generating audio normalized loudness.")
        } else {
            kaliumLogger.i("[$TAG] -> Audio normalized loudness generated successfully.")
        }
        result
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth", "ReturnCount")
    private suspend fun decodeInto(filePath: String, accumulator: NormalizedLoudnessAccumulator): Boolean {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(filePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return false
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return false
            if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) return readRawPcm(extractor, format, accumulator)
            val codec = MediaCodec.createDecoderByType(mime)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                var encoding = format.pcmEncoding()
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var idleRounds = 0
                while (true) {
                    coroutineContext.ensureActive()
                    var progressed = false
                    if (!inputDone) {
                        val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (inIndex >= 0) {
                            progressed = true
                            val inBuffer = codec.getInputBuffer(inIndex) ?: return false
                            val size = extractor.readSampleData(inBuffer, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                    when {
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            progressed = true
                            encoding = codec.outputFormat.pcmEncoding()
                        }
                        outIndex >= 0 -> {
                            progressed = true
                            val outBuffer = codec.getOutputBuffer(outIndex)
                            if (outBuffer != null && info.size > 0) {
                                outBuffer.position(info.offset)
                                outBuffer.limit(info.offset + info.size)
                                if (!addSamples(outBuffer.slice().order(ByteOrder.LITTLE_ENDIAN), encoding, accumulator)) {
                                    codec.releaseOutputBuffer(outIndex, false)
                                    return false
                                }
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return accumulator.sampleCount > 0
                        }
                    }
                    idleRounds = if (progressed) 0 else idleRounds + 1
                    if (idleRounds > MAX_IDLE_ROUNDS) {
                        // some decoders never signal EOS on the output side; all input was decoded -> use what we have
                        kaliumLogger.w("[$TAG] -> Decoder stalled (inputDone=$inputDone)")
                        return inputDone && accumulator.sampleCount > 0
                    }
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
        } finally {
            extractor.release()
        }
    }

    /**
     * WAV (our own recordings: PCM 16 bit, 16 kHz, mono) is reported as audio/raw. Not every device has a raw "decoder"
     * (createDecoderByType would throw -> no waveform for every recording), so the PCM samples are read directly.
     */
    private suspend fun readRawPcm(
        extractor: MediaExtractor,
        format: MediaFormat,
        accumulator: NormalizedLoudnessAccumulator,
    ): Boolean {
        val encoding = format.pcmEncoding()
        val capacity = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceIn(MIN_RAW_BUFFER, MAX_RAW_BUFFER)
        } else {
            DEFAULT_RAW_BUFFER
        }
        val buffer = ByteBuffer.allocate(capacity)
        while (true) {
            coroutineContext.ensureActive()
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            buffer.position(0)
            buffer.limit(size)
            if (!addSamples(buffer.slice().order(ByteOrder.LITTLE_ENDIAN), encoding, accumulator)) return false
            if (!extractor.advance()) break
        }
        return accumulator.sampleCount > 0
    }

    private fun addSamples(buffer: ByteBuffer, encoding: Int, accumulator: NormalizedLoudnessAccumulator): Boolean {
        when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> {
                val shorts = buffer.asShortBuffer()
                while (shorts.hasRemaining()) accumulator.add(shorts.get().toInt())
            }
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floats = buffer.asFloatBuffer()
                while (floats.hasRemaining()) accumulator.add((floats.get().coerceIn(-1f, 1f) * PCM_16_MAX).toInt())
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                while (buffer.hasRemaining()) accumulator.add(((buffer.get().toInt() and BYTE_MASK) - PCM_8_ZERO) shl PCM_8_TO_16_SHIFT)
            }
            else -> {
                kaliumLogger.w("[$TAG] -> Unsupported PCM encoding $encoding")
                return false
            }
        }
        return true
    }

    private fun MediaFormat.pcmEncoding(): Int =
        if (containsKey(MediaFormat.KEY_PCM_ENCODING)) getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT

    private companion object {
        const val TIMEOUT_US = 10_000L
        const val MIN_RAW_BUFFER = 4_096
        const val DEFAULT_RAW_BUFFER = 65_536
        const val MAX_RAW_BUFFER = 1_048_576
        const val MAX_IDLE_ROUNDS = 300 // ~3-6 s without any decoder progress
        const val PCM_16_MAX = 32767f
        const val BYTE_MASK = 0xFF
        const val PCM_8_ZERO = 128
        const val PCM_8_TO_16_SHIFT = 8
    }
}
