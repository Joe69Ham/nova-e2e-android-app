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

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import com.wire.android.appLogger
import com.wire.android.util.dispatchers.DispatcherProvider
import com.wire.android.util.fileDateTime
import com.wire.kalium.logic.data.asset.KaliumFileSystem
import com.wire.kalium.logic.feature.asset.GetAssetSizeLimitUseCase.AssetSizeLimits.ASSET_SIZE_DEFAULT_LIMIT_BYTES
import com.wire.kalium.util.DateTimeUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path
import okio.buffer
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import dev.zacsweers.metro.Inject
class AudioMediaRecorder @Inject constructor(
    private val kaliumFileSystem: KaliumFileSystem,
    private val dispatcherProvider: DispatcherProvider
) {

    private val scope by lazy {
        CoroutineScope(SupervisorJob() + dispatcherProvider.io())
    }

    private var audioRecorder: AudioRecord? = null
    private var recordingJob: Job? = null
    private var isRecording = false
    private var assetLimitInMB: Long = ASSET_SIZE_DEFAULT_LIMIT_BYTES

    var originalOutputPath: Path? = null
    var m4aOutputPath: Path? = null

    private val _maxFileSizeReached = MutableSharedFlow<RecordAudioDialogState>()
    fun getMaxFileSizeReached(): Flow<RecordAudioDialogState> =
        _maxFileSizeReached.asSharedFlow()

    @SuppressLint("MissingPermission")
    fun setUp(assetLimitInMegabyte: Long) {
        assetLimitInMB = assetLimitInMegabyte
        if (audioRecorder == null) {
            val bufferSize = AudioRecord.getMinBufferSize(
                SAMPLING_RATE,
                AUDIO_CHANNELS,
                AUDIO_ENCODING
            )

            audioRecorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLING_RATE,
                AUDIO_CHANNELS,
                AUDIO_ENCODING,
                bufferSize
            )

            originalOutputPath = kaliumFileSystem
                .tempFilePath(getRecordingAudioFileName())

            m4aOutputPath = kaliumFileSystem
                .tempFilePath(getRecordingM4aAudioFileName())
        }
    }

    fun startRecording(): Boolean = try {
        val recorder = audioRecorder?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
            ?: throw IllegalStateException("AudioRecord not initialized")
        recorder.startRecording()
        isRecording = true
        recordingJob = scope.launch { writeAudioDataToFile() }
        true
    } catch (e: IllegalStateException) {
        e.printStackTrace()
        appLogger.e("[RecordAudio] startRecording: IllegalStateException - ${e.message}")
        false
    } catch (e: IOException) {
        e.printStackTrace()
        appLogger.e("[RecordAudio] startRecording: IOException - ${e.message}")
        false
    }

    private fun writeWavHeader(bufferedSink: okio.BufferedSink, sampleRate: Int, channels: Int, bitsPerSample: Int) {
        val byteRate = sampleRate * channels * (bitsPerSample / BITS_PER_BYTE)
        val blockAlign = channels * (bitsPerSample / BITS_PER_BYTE)

        // We use buffer() to correctly write the string values.
        with(bufferedSink) {
            writeUtf8(CHUNK_ID_RIFF) // Chunk ID
            writeIntLe(PLACEHOLDER_SIZE) // Placeholder for Chunk Size (will be updated later)
            writeUtf8(FORMAT_WAVE) // Format
            writeUtf8(SUBCHUNK1_ID_FMT) // Subchunk1 ID
            writeIntLe(SUBCHUNK1_SIZE_PCM) // Subchunk1 Size (PCM)
            writeShortLe(AUDIO_FORMAT_PCM) // Audio Format (PCM)
            writeShortLe(channels) // Number of Channels
            writeIntLe(sampleRate) // Sample Rate
            writeIntLe(byteRate) // Byte Rate
            writeShortLe(blockAlign) // Block Align
            writeShortLe(bitsPerSample) // Bits Per Sample
            writeUtf8(SUBCHUNK2_ID_DATA) // Subchunk2 ID
            writeIntLe(PLACEHOLDER_SIZE) // Placeholder for Subchunk2 Size (will be updated later)
        }
    }

    private fun updateWavHeader(filePath: Path) {
        val file = filePath.toFile()
        val fileSize = file.length().toInt()
        val dataSize = fileSize - HEADER_SIZE

        val chunkSizeBuffer = ByteBuffer.allocate(INT_SIZE)
        chunkSizeBuffer.order(ByteOrder.LITTLE_ENDIAN)
        chunkSizeBuffer.putInt(fileSize - CHUNK_ID_SIZE)

        val dataSizeBuffer = ByteBuffer.allocate(INT_SIZE)
        dataSizeBuffer.order(ByteOrder.LITTLE_ENDIAN)
        dataSizeBuffer.putInt(dataSize)

        RandomAccessFile(file, "rw").use { randomAccessFile ->
            // Update Chunk Size
            randomAccessFile.seek(CHUNK_SIZE_OFFSET.toLong())
            randomAccessFile.write(chunkSizeBuffer.array())
            // Update Subchunk2 Size
            randomAccessFile.seek(SUBCHUNK2_SIZE_OFFSET.toLong())
            randomAccessFile.write(dataSizeBuffer.array())
        }

        appLogger.i("Updated WAV Header: Chunk Size = ${fileSize - CHUNK_ID_SIZE}, Data Size = $dataSize")
    }

    suspend fun stop() {
        isRecording = false
        try {
            audioRecorder?.takeIf { it.recordingState == AudioRecord.RECORDSTATE_RECORDING }?.stop()
        } catch (e: IllegalStateException) {
            appLogger.e("[RecordAudio] stop: IllegalStateException - ${e.message}")
        }
        recordingJob?.cancelAndJoin()
        recordingJob = null
    }

    fun release() {
        audioRecorder?.release()
        audioRecorder = null
    }

    @Suppress("NestedBlockDepth")
    private suspend fun writeAudioDataToFile() {
        withContext(dispatcherProvider.io()) {
            val data = ByteArray(BUFFER_SIZE)

            try {
                kaliumFileSystem.sink(originalOutputPath!!).use { sink ->
                    sink.buffer()
                        .use {
                            writeWavHeader(it, SAMPLING_RATE, AUDIO_CHANNELS, BITS_PER_SAMPLE)
                            while (isRecording && isActive) {
                                val read = audioRecorder?.read(data, 0, BUFFER_SIZE) ?: AudioRecord.ERROR_INVALID_OPERATION
                                if (read < 0) {
                                    // recorder released or failed: end the recording instead of spinning
                                    appLogger.e("[RecordAudio] writeAudioDataToFile: read failed ($read)")
                                    break
                                }
                                if (read > 0) {
                                    it.write(data, 0, read)
                                }

                                // Check if the file size exceeds the limit
                                val currentSize = originalOutputPath!!.toFile().length()
                                if (currentSize > (assetLimitInMB * SIZE_OF_1MB)) {
                                    isRecording = false
                                    _maxFileSizeReached.emit(
                                        RecordAudioDialogState.MaxFileSizeReached(
                                            maxSize = assetLimitInMB / SIZE_OF_1MB
                                        )
                                    )
                                    break
                                }
                            }
                        }
                }
                // Header only after the buffered sink is closed, so the sizes match the bytes on disk
                updateWavHeader(originalOutputPath!!)
            } catch (e: IOException) {
                e.printStackTrace()
                appLogger.e("[RecordAudio] writeAudioDataToFile: IOException - ${e.message}")
            }
        }
    }

    /**
     * Encodes the PCM payload of [inputFilePath] (a WAV written by this recorder) into [m4aOutputPath].
     * Returns true only if the encoder finished (end of stream), a track was written and the muxer was
     * stopped cleanly. Cancellation is propagated. The input file is never touched.
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod", "TooGenericExceptionCaught", "NestedBlockDepth")
    suspend fun convertWavToM4a(inputFilePath: String): Boolean = withContext(Dispatchers.IO) {
        val outputFile = m4aOutputPath?.toFile()
        if (outputFile == null) {
            appLogger.e("[RecordAudio] convertWavToM4a: m4aOutputPath is null")
            return@withContext false
        }
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1
        var sawOutputEOS = false
        var failed = false
        val startedAt = System.currentTimeMillis()

        try {
            FileInputStream(File(inputFilePath)).use { fileInputStream ->
                ParcelFileDescriptor.open(
                    outputFile,
                    ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
                ).use { parcelFileDescriptor ->
                    // The WAV header is not audio; feed only the PCM payload to the encoder
                    fileInputStream.channel.position(HEADER_SIZE.toLong())

                    val format = MediaFormat.createAudioFormat(
                        MediaFormat.MIMETYPE_AUDIO_AAC,
                        SAMPLING_RATE,
                        AUDIO_CHANNELS
                    )
                    format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                    format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)

                    val mediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                    codec = mediaCodec
                    mediaCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    mediaCodec.start()

                    val bufferInfo = MediaCodec.BufferInfo()
                    val mediaMuxer = MediaMuxer(parcelFileDescriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    muxer = mediaMuxer

                    var sawInputEOS = false
                    var idleAfterInputEOS = 0
                    var presentationTimeUs = 0L
                    val bytesPerSample = (BITS_PER_SAMPLE / BITS_PER_BYTE) * AUDIO_CHANNELS

                    while (!sawOutputEOS) {
                        ensureActive()
                        if (System.currentTimeMillis() - startedAt > MAX_ENCODING_DURATION_MS) {
                            appLogger.e("[RecordAudio] convertWavToM4a: encoding took too long, giving up")
                            failed = true
                            break
                        }
                        if (!sawInputEOS) {
                            val inputBufferIndex = mediaCodec.dequeueInputBuffer(TIMEOUT_US)
                            if (inputBufferIndex >= 0) {
                                val inputBuffer = mediaCodec.getInputBuffer(inputBufferIndex)
                                if (inputBuffer == null) {
                                    failed = true
                                    break
                                }
                                inputBuffer.clear()
                                // only whole samples
                                inputBuffer.limit(inputBuffer.capacity() - inputBuffer.capacity() % bytesPerSample)
                                val sampleSize = fileInputStream.channel.read(inputBuffer)
                                if (sampleSize <= 0) {
                                    mediaCodec.queueInputBuffer(inputBufferIndex, 0, 0, presentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    sawInputEOS = true
                                } else {
                                    val numSamples = sampleSize / bytesPerSample
                                    mediaCodec.queueInputBuffer(inputBufferIndex, 0, sampleSize, presentationTimeUs, 0)
                                    presentationTimeUs += (numSamples * MICROSECONDS_PER_SECOND) / SAMPLING_RATE
                                }
                            }
                        }

                        val outputBufferIndex = mediaCodec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                        when {
                            outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                if (muxerStarted) {
                                    appLogger.e("[RecordAudio] convertWavToM4a: output format changed twice")
                                    failed = true
                                    break
                                }
                                trackIndex = mediaMuxer.addTrack(mediaCodec.outputFormat)
                                mediaMuxer.start()
                                muxerStarted = true
                            }

                            outputBufferIndex >= 0 -> {
                                val outputBuffer = mediaCodec.getOutputBuffer(outputBufferIndex)
                                if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                                    bufferInfo.size = 0
                                }
                                if (bufferInfo.size != 0 && outputBuffer != null) {
                                    if (!muxerStarted) {
                                        appLogger.e("[RecordAudio] convertWavToM4a: data before output format")
                                        mediaCodec.releaseOutputBuffer(outputBufferIndex, false)
                                        failed = true
                                        break
                                    }
                                    outputBuffer.position(bufferInfo.offset)
                                    outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                                    mediaMuxer.writeSampleData(trackIndex, outputBuffer, bufferInfo)
                                }
                                mediaCodec.releaseOutputBuffer(outputBufferIndex, false)
                                idleAfterInputEOS = 0
                                if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                    sawOutputEOS = true
                                }
                            }

                            outputBufferIndex == MediaCodec.INFO_TRY_AGAIN_LATER && sawInputEOS -> {
                                // Only wait once all input is queued; before that, keep feeding the encoder
                                if (++idleAfterInputEOS >= MAX_RETRY_COUNT) {
                                    appLogger.e("Reached maximum retries without receiving output from codec.")
                                    failed = true
                                    break
                                }
                                delay(RETRY_DELAY_IN_MILLIS)
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appLogger.e("Could not convert wav to m4a: ${e.message}", throwable = e)
            failed = true
        } finally {
            muxer?.let { safeMuxer ->
                if (muxerStarted) {
                    try {
                        safeMuxer.stop()
                    } catch (e: Exception) {
                        appLogger.e("Could not stop MediaMuxer: ${e.message}", throwable = e)
                        failed = true
                    }
                }
                try {
                    safeMuxer.release()
                } catch (e: Exception) {
                    appLogger.e("Could not release MediaMuxer: ${e.message}", throwable = e)
                }
            }
            codec?.let { safeCodec ->
                try {
                    safeCodec.stop()
                } catch (e: Exception) {
                    appLogger.e("Could not stop MediaCodec: ${e.message}", throwable = e)
                }
                try {
                    safeCodec.release()
                } catch (e: Exception) {
                    appLogger.e("Could not release MediaCodec: ${e.message}", throwable = e)
                }
            }
        }
        val success = !failed && sawOutputEOS && muxerStarted && outputFile.length() > 0
        appLogger.i("[RecordAudio] convertWavToM4a: success=$success in ${System.currentTimeMillis() - startedAt} ms")
        success
    }

    companion object {
        fun getRecordingAudioFileName(): String = "wire-audio-${DateTimeUtil.currentInstant().fileDateTime()}.wav"
        fun getRecordingM4aAudioFileName(): String = "wire-audio-${DateTimeUtil.currentInstant().fileDateTime()}.m4a"

        const val SIZE_OF_1MB = 1024 * 1024
        const val AUDIO_CHANNELS = 1 // Mono
        const val SAMPLING_RATE = 16000
        const val BUFFER_SIZE = 1024
        const val AUDIO_ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val BITS_PER_SAMPLE = 16
        const val BITS_PER_BYTE = 8
        const val HEADER_SIZE = 44
        const val CHUNK_ID_SIZE = 8
        const val INT_SIZE = 4
        const val PLACEHOLDER_SIZE = 0
        const val CHUNK_SIZE_OFFSET = 4
        const val SUBCHUNK2_SIZE_OFFSET = 40
        const val AUDIO_FORMAT_PCM = 1
        const val SUBCHUNK1_SIZE_PCM = 16

        const val CHUNK_ID_RIFF = "RIFF"
        const val FORMAT_WAVE = "WAVE"
        const val SUBCHUNK1_ID_FMT = "fmt "
        const val SUBCHUNK2_ID_DATA = "data"

        private const val BIT_RATE = 64000
        private const val TIMEOUT_US: Long = 10000
        const val MICROSECONDS_PER_SECOND = 1_000_000L
        const val MAX_RETRY_COUNT = 300
        const val RETRY_DELAY_IN_MILLIS = 10L
        const val MAX_ENCODING_DURATION_MS = 120_000L
    }
}
