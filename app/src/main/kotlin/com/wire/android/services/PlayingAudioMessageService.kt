/*
 * Wire
 * Copyright (C) 2024 Wire Swiss GmbH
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

package com.wire.android.services

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.wire.android.R
import com.wire.android.appLogger
import com.wire.android.di.metro.wireApplicationGraph
import com.wire.android.media.audiomessage.ConversationAudioMessagePlayer
import com.wire.android.media.audiomessage.PlayingAudioMessage
import com.wire.android.notification.NotificationConstants.PLAYING_AUDIO_CHANNEL_ID
import com.wire.android.notification.NotificationIds
import com.wire.android.notification.openAppPendingIntent
import com.wire.android.notification.playPauseAudioPendingIntent
import com.wire.android.notification.stopAudioPendingIntent
import com.wire.android.util.dispatchers.DispatcherProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import dev.zacsweers.metro.Inject

internal enum class PlayingAudioServiceCommand {
    ShowCurrent,
    KeepWaiting,
    StopAndRemoveNotification,
}

/**
 * Playback lives only in memory. A process restart therefore has nothing to show, and a stopped
 * message must not be replaced by the generic notification with a stop button.
 *
 * [PlayingAudioServiceCommand.KeepWaiting] only delays the update. The service has already posted
 * a neutral foreground notification, so a slow sender lookup cannot miss Android's start limit.
 * A stop read from an older sample must be confirmed with [playingAudioStopStillApplies].
 */
internal fun playingAudioServiceCommand(
    hasActivePlayback: Boolean,
    shownMessageId: String?,
    activeMessageId: String?,
): PlayingAudioServiceCommand = when {
    !hasActivePlayback -> PlayingAudioServiceCommand.StopAndRemoveNotification
    shownMessageId != null && shownMessageId == activeMessageId -> PlayingAudioServiceCommand.ShowCurrent
    else -> PlayingAudioServiceCommand.KeepWaiting
}

internal fun playingAudioStopStillApplies(hasActivePlayback: Boolean): Boolean = !hasActivePlayback

internal const val PLAYING_AUDIO_SERVICE_START_MODE = Service.START_NOT_STICKY

class PlayingAudioMessageService : Service() {

    @Inject
    lateinit var dispatcherProvider: DispatcherProvider

    private val scope by lazy {
        CoroutineScope(SupervisorJob() + dispatcherProvider.io())
    }

    @Inject
    lateinit var audioMessagePlayer: ConversationAudioMessagePlayer

    private var showedPlaybackNotification = false
    private var latestStartId = 0
    private var observeJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onCreate() {
        ensureInjected()
        super.onCreate()
        appLogger.i("$TAG: starting foreground")
        isServiceStarted = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        /**
         * When service is restarted by system onCreate lifecycle method is not guaranteed to be called
         * so we need to check if service is already started and if not generate notification and call startForeground()
         * https://issuetracker.google.com/issues/307329994#comment100
         */
        ensureInjected()
        isServiceStarted = true
        latestStartId = startId
        // Android drops the process if a foreground start waits. Sender data is not available yet.
        ensureForegroundStarted()
        observePlayback(startId)
        if (!audioMessagePlayer.hasActivePlayback()) {
            stopWithoutLeavingNotification(startId)
        }
        return PLAYING_AUDIO_SERVICE_START_MODE
    }

    private fun observePlayback(startId: Int) {
        observeJob?.cancel()
        observeJob = scope.launch {
            audioMessagePlayer.playingAudioMessageFlow
                .distinctUntilChanged { old, new -> old.isSameAs(new) }
                .collectLatest { playingAudioMessage ->
                    when (
                        playingAudioServiceCommand(
                            hasActivePlayback = audioMessagePlayer.hasActivePlayback(),
                            shownMessageId = (playingAudioMessage as? PlayingAudioMessage.Some)?.messageId,
                            activeMessageId = audioMessagePlayer.foregroundMessageId(),
                        )
                    ) {
                        PlayingAudioServiceCommand.ShowCurrent ->
                            generateForegroundNotification(playingAudioMessage as PlayingAudioMessage.Some)
                        PlayingAudioServiceCommand.KeepWaiting -> Unit
                        PlayingAudioServiceCommand.StopAndRemoveNotification ->
                            stopWithoutLeavingNotification(startId)
                    }
                }
        }
    }

    /**
     * Posts a notification before any sender lookup. The real title replaces it once the player
     * publishes the message.
     */
    private fun ensureForegroundStarted() {
        if (showedPlaybackNotification) return
        val notification = NotificationCompat.Builder(this, PLAYING_AUDIO_CHANNEL_ID)
            .setSmallIcon(com.wire.android.feature.notification.R.drawable.notification_icon_small)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        if (!startForegroundSafely(notification)) return
        showedPlaybackNotification = true
    }

    private fun ensureInjected() {
        if (!this::audioMessagePlayer.isInitialized) {
            wireApplicationGraph.inject(this)
        }
    }

    /**
     * Satisfies a foreground start that has no voice message, then removes the notification.
     * The stop is checked again immediately before it runs: a newer playback may have taken over
     * after the decision was read. [stopSelf] uses [startId], so an older start cannot destroy
     * the service after a newer one.
     */
    private fun stopWithoutLeavingNotification(startId: Int) {
        if (startId != latestStartId) return
        if (!playingAudioStopStillApplies(audioMessagePlayer.hasActivePlayback())) return
        if (!showedPlaybackNotification) {
            ensureForegroundStarted()
        }
        if (startId != latestStartId) return
        if (!playingAudioStopStillApplies(audioMessagePlayer.hasActivePlayback())) return
        // startForeground was refused. stopForeground would then throw, and the process is
        // already outside the foreground-start window.
        if (!showedPlaybackNotification) {
            isServiceStarted = false
            observeJob?.cancel()
            stopSelf(startId)
            return
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (!playingAudioStopStillApplies(audioMessagePlayer.hasActivePlayback())) {
            showedPlaybackNotification = false
            ensureForegroundStarted()
            observePlayback(startId)
            return
        }
        showedPlaybackNotification = false
        isServiceStarted = false
        observeJob?.cancel()
        stopSelf(startId)
    }

    private fun generateForegroundNotification(audio: PlayingAudioMessage.Some?) {
        val notification = getNotification(audio)
        if (!startForegroundSafely(notification)) {
            stopSelf(latestStartId)
            return
        }
        showedPlaybackNotification = true
    }

    private fun startForegroundSafely(notification: Notification): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                ServiceCompat.startForeground(
                    this,
                    NotificationIds.PLAYING_AUDIO_MESSAGE_ID.ordinal,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } catch (error: ForegroundServiceStartNotAllowedException) {
                // ForegroundServiceStartNotAllowedException may be thrown on restarting service from the background.
                // this is the only suggested workaround from google for now.
                // https://issuetracker.google.com/issues/307329994#comment86
                appLogger.e("$TAG: Failure while starting foreground: $error")
                return false
            }
        } else {
            ServiceCompat.startForeground(
                this,
                NotificationIds.PLAYING_AUDIO_MESSAGE_ID.ordinal,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        }
        return true
    }

    private fun getNotification(audio: PlayingAudioMessage.Some?): Notification {
        val playPauseVisibility = if (audio == null) View.GONE else View.VISIBLE
        val playPauseIconRes = if (audio?.state?.isPlaying() == true) R.drawable.ic_pause else R.drawable.ic_play
        val btnColor = this.getColor(R.color.default_icon_color)
        val playPauseIcon = Icon.createWithResource(this, playPauseIconRes).setTint(btnColor)
        val stopIcon = Icon.createWithResource(this, R.drawable.ic_stop).setTint(btnColor)
        val senderName = novaAudioNotificationTitle(this, audio?.authorName?.asString(this.resources))
        val stopAudioPendingIntent = stopAudioPendingIntent(this)
        val playPauseAudioPendingIntent = playPauseAudioPendingIntent(this)

        val notificationLayout = RemoteViews(packageName, R.layout.notification_playing_audio_message).apply {
            setTextViewText(R.id.title, senderName)
            setImageViewIcon(R.id.play_pause, playPauseIcon)
            setViewVisibility(R.id.play_pause, playPauseVisibility)
            setImageViewIcon(R.id.stop, stopIcon)
            setOnClickPendingIntent(R.id.stop, stopAudioPendingIntent)
            setOnClickPendingIntent(R.id.play_pause, playPauseAudioPendingIntent)
        }

        return NotificationCompat.Builder(this, PLAYING_AUDIO_CHANNEL_ID)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSmallIcon(com.wire.android.feature.notification.R.drawable.notification_icon_small)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(notificationLayout)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openAppPendingIntent(this))
            .build()
    }

    override fun onDestroy() {
        val restart = this::audioMessagePlayer.isInitialized && audioMessagePlayer.hasActivePlayback()
        observeJob?.cancel()
        super.onDestroy()
        scope.cancel("$TAG was destroyed")
        isServiceStarted = false
        appLogger.i("$TAG: was destroyed")
        // stopService() can destroy this instance after a newer playback already called start.
        // Bring the notification back while that playback is still current.
        if (restart) restartForActivePlayback()
    }

    private fun restartForActivePlayback() {
        val intent = newIntent(this)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (error: ForegroundServiceStartNotAllowedException) {
            appLogger.e("$TAG: playback still active but the service could not restart: $error")
        } catch (error: IllegalStateException) {
            appLogger.e("$TAG: playback still active but the service could not restart: $error")
        }
    }

    companion object {
        private const val TAG = "PlayingAudioMessageService"
        fun newIntent(context: Context?): Intent =
            Intent(context, PlayingAudioMessageService::class.java)

        var isServiceStarted = false
    }
}

/**
 * Nova E2E: without notification preview the playing-audio notification (VISIBILITY_PUBLIC, also on the lock screen) shows
 * "Nova E²E" instead of the sender's name – same rule as call notifications (903876bbf).
 */
internal fun novaAudioNotificationTitle(context: android.content.Context, senderName: String?): String? =
    if (senderName == null || com.wire.android.notification.NovaNotificationPreview.isEnabled(context)) {
        senderName
    } else {
        context.getString(R.string.nova_notification_hidden_title)
    }
