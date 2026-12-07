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
package com.wire.android.ui.calling

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.wire.android.appLogger
import com.wire.android.di.metro.WireViewModelDiagnostics
import com.wire.android.di.metro.wireApplicationGraph
import com.wire.android.model.LocalWireSessionImageLoader
import com.wire.android.navigation.navigation3.rememberWireViewModelStoreProvider
import com.wire.android.navigation.navigation3.rememberWireSharedViewModelStoreOwner
import com.wire.android.navigation.navigation3.clearWireViewModelStoreOwner
import com.wire.android.navigation.runtime.wireSessionGraphStoreViewModel
import com.wire.android.notification.NovaForegroundRinging
import com.wire.android.ui.AppLockActivity
import com.wire.android.ui.BaseActivity
import com.wire.android.ui.LocalActivity
import com.wire.android.ui.calling.common.ProximitySensorManager
import com.wire.android.ui.common.commonTopAppBarViewModel
import com.wire.android.ui.common.setupOrientationForDevice
import com.wire.android.ui.common.snackbar.LocalSnackbarHostState
import com.wire.android.ui.common.topappbar.CommonTopAppBarParams
import com.wire.android.ui.common.topappbar.WireTopAppBar
import com.wire.android.ui.theme.WireTheme
import com.wire.android.util.SwitchAccountObserver
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.QualifiedIdMapper
import com.wire.navigation.WireSessionId
import com.wire.navigation.WireViewModelOwner
import com.wire.navigation.stableKey
import dev.zacsweers.metro.HasMemberInjections
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Provider
import dev.zacsweers.metrox.viewmodel.LocalMetroViewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

@HasMemberInjections
abstract class CallActivity : BaseActivity() {

    @Inject
    lateinit var switchAccountObserver: SwitchAccountObserver

    @Inject
    lateinit var proximitySensorManager: ProximitySensorManager

    @Inject
    lateinit var novaForegroundRinging: NovaForegroundRinging

    @Inject
    lateinit var callActivityViewModelProvider: Provider<CallActivityViewModel>

    private val callActivityViewModel: CallActivityViewModel by viewModels {
        viewModelFactory {
            initializer { callActivityViewModelProvider() }
        }
    }

    companion object {
        const val EXTRA_CONVERSATION_ID = "conversation_id"
        const val EXTRA_USER_ID = "user_id"
        const val EXTRA_SCREEN_TYPE = "screen_type"
        const val EXTRA_SHOULD_ANSWER_CALL = "should_answer_call"

        /** Nova: one id per outgoing start request, so a new start never lands in an older attempt's screen. */
        const val EXTRA_REQUEST_ID = "nova_request_id"

        /** Nova foreground ringing: reservation token and Kalium attempt of an automatically opened ringing screen. */
        const val EXTRA_NOVA_AUTO_TOKEN = "nova_auto_ring_token"
        const val EXTRA_NOVA_AUTO_ATTEMPT_ID = "nova_auto_ring_attempt_id"
        const val TAG = "CallActivity"

        fun isIncomingCallIntent(intent: Intent?): Boolean =
            intent?.getStringExtra(EXTRA_SCREEN_TYPE) == StartingCallScreenType.Incoming.name
    }

    private var request: CallActivityRequest? by mutableStateOf(null)

    /** The request on screen (null before the first valid intent). */
    protected fun currentRequest(): CallActivityRequest? = request

    /** Nova foreground ringing: the automatic origin of this activity, kept for its whole lifetime. */
    private val novaAutoSession = NovaAutoRingSession()

    /** The account's screenshot setting once loaded (null before). */
    private var novaScreenshotSetting: Boolean? = null

    /** Resumed and its window has the input focus (the automatic content is released only then). */
    private var novaResumed = false
    private val novaInFront = MutableStateFlow(false)

    /** The automatic origin of this activity, if it was opened by the automatic path. */
    protected fun novaAutoRing(): NovaAutoRing? = novaAutoSession.origin

    /** An automatic activity closes on resume under the Nova app lock or the device lock. */
    protected fun novaAutoMustCloseOnResume(): Boolean =
        novaAutoSession.mustCloseOnResume(novaForegroundRinging.isNovaAppLocked(), novaForegroundRinging.isDeviceLocked())

    /** The activity became an automatic one: capture protection and lock-screen flags follow at once. */
    private fun beginNovaAuto(auto: NovaAutoRing) {
        novaAutoSession.begin(auto)
        applyNovaCaptureProtection()
        novaCallWindow.applyNow()
    }

    private fun applyNovaCaptureProtection() =
        setScreenshotPreventionFlag(novaAutoSession.captureProtected(novaScreenshotSetting))

    override fun onResume() {
        super.onResume()
        novaResumed = true
        novaInFront.value = novaResumed && hasWindowFocus()
    }

    override fun onPause() {
        novaResumed = false
        novaInFront.value = false
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        novaInFront.value = novaResumed && hasFocus
    }
    private val qualifiedIdMapper = QualifiedIdMapper(null)

    protected abstract val destination: CallActivityDestination

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        accept(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Incoming-call UI must be interactive over the keyguard. setShowWhenLocked has to run
        // before the window is created; FLAG_ALLOW_LOCK_WHILE_SCREEN_ON would let the keyguard
        // keep consuming taps on a lockscreen full-screen incoming call.
        // Nova foreground ringing: the automatic origin is known before any window flag is written; an automatic
        // activity never shows over, wakes or dismisses the lock screen.
        val savedAuto = NovaAutoRing.readFrom(savedInstanceState, qualifiedIdMapper)
        val autoRoute = intent.hasExtra(EXTRA_NOVA_AUTO_TOKEN) || savedAuto != null
        applyIncomingCallLockScreenFlags(showWhenLocked = isIncomingCallIntent(intent) && !autoRoute, turnScreenOn = !autoRoute)
        wireApplicationGraph.inject(this)
        super.onCreate(savedInstanceState)

        if (!accept(intent)) {
            return
        }
        // A recreated automatic activity keeps its origin: protected before the first frame and checked again.
        if (novaAutoSession.origin == null && savedAuto != null) {
            if (request?.let(savedAuto::matches) == true) {
                beginNovaAuto(savedAuto)
            } else {
                finish()
                return
            }
        }

        setupOrientationForDevice()
        setUpCallingFlags(
            showWhenLocked = novaAutoSession.lockScreenFlagsAllowed(isIncomingCallIntent(intent)),
            turnScreenOn = novaAutoSession.origin == null,
        )

        enableEdgeToEdge()

        appLogger.i("$TAG Initializing proximity sensor..")
        proximitySensorManager.initialize()

        setContent {
            val shown = request ?: return@setContent
            val auto = novaAutoSession.origin
            if (auto != null && novaAutoSession.isWaitingForCheck(shown)) {
                NovaAutoRingCheck(auto)
            } else {
                CallActivityRoot(shown)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        novaAutoSession.origin?.writeTo(outState)
    }

    /**
     * Nova foreground ringing: nothing of the call is composed until the activity is resumed with window focus within
     * the reservation time, exactly the checked attempt passed the check right before showing, and it is still in
     * front with a valid reservation at the moment of release; otherwise the activity finishes without content.
     */
    @Composable
    private fun NovaAutoRingCheck(auto: NovaAutoRing) {
        LaunchedEffect(auto) {
            val waitMs = auto.token?.let(novaForegroundRinging::reservationRemainingMs)
                ?: if (auto.token == null) NovaForegroundRinging.RESERVATION_TIMEOUT_MS else 0L
            val reachedFront = waitMs > 0 && withTimeoutOrNull(waitMs) { novaInFront.first { it } } != null
            val checked = reachedFront && novaForegroundRinging.verifyAutoBeforeShowing(auto, firstShow = auto.token != null)
            val released = novaAutoReleaseAllowed(
                inFrontWithFocus = novaInFront.value,
                checkPassed = checked,
                reservationValid = auto.token == null || novaForegroundRinging.reservationRemainingMs(auto.token) != null,
            )
            if (released) {
                novaAutoSession.markVerified(auto)
            } else {
                appLogger.i("$TAG automatic ringing screen not released, closing without content")
                finishAndRemoveTask()
            }
        }
    }

    /**
     * Nova foreground ringing: the active ringing content of [conversationId] for Kalium attempt [attemptId] has drawn.
     * Only exactly the checked attempt of an automatic activity is confirmed as shown, once.
     */
    fun onNovaRingingContentDrawn(conversationId: ConversationId, attemptId: String?) {
        novaAutoSession.confirmDrawn(conversationId, attemptId)?.let(novaForegroundRinging::onAutoRingingFrameShown)
    }

    @Composable
    protected abstract fun Content(request: CallActivityRequest)

    private fun accept(intent: Intent): Boolean {
        val parsedRequest = intent.toCallActivityRequest(destination, qualifiedIdMapper)
        if (parsedRequest == null) {
            appLogger.e("$TAG invalid call intent for $destination, closing call activity")
            finish()
            return false
        }
        val autoToken = intent.getStringExtra(EXTRA_NOVA_AUTO_TOKEN)
        if (autoToken != null) {
            // Checked before anything is shown and before any account switch: a stale, late or foreign automatic
            // ringing screen is dropped. A screen already on display keeps what it shows.
            val accepted = parsedRequest.novaMayShowAutoRing {
                novaForegroundRinging.acceptAutoOpen(
                    token = autoToken,
                    userId = parsedRequest.userId,
                    conversationId = parsedRequest.conversationId,
                    attemptId = intent.getStringExtra(EXTRA_NOVA_AUTO_ATTEMPT_ID),
                )
            }
            if (!accepted) {
                if (request == null) finish()
                return false
            }
            // Caller data never reaches a frame without capture protection (applied right here, before any frame).
            beginNovaAuto(
                NovaAutoRing(
                    userId = parsedRequest.userId,
                    conversationId = parsedRequest.conversationId,
                    attemptId = intent.getStringExtra(EXTRA_NOVA_AUTO_ATTEMPT_ID),
                    token = autoToken,
                )
            )
            // Single use: a recreated activity restores its origin from the saved state, not from the intent.
            intent.removeExtra(EXTRA_NOVA_AUTO_TOKEN)
            intent.removeExtra(EXTRA_NOVA_AUTO_ATTEMPT_ID)
        } else if (novaAutoSession.onUserRequest(parsedRequest)) {
            // The user started another route in this activity: normal rules apply from now on.
            applyNovaCaptureProtection()
            novaCallWindow.applyNow()
        }
        val kept = parsedRequest.keepingRequestIdOf(request)
        // Stored in the intent too, so a recreated activity shows the same attempt.
        kept.requestId?.let { intent.putExtra(EXTRA_REQUEST_ID, it) }
        setIntent(intent)
        request = kept
        return true
    }

    @Composable
    private fun CallActivityRoot(request: CallActivityRequest) {
        val sessionId = WireSessionId(request.userId.value, request.userId.domain)
        val ownerIdentity = WireViewModelOwner.Session(sessionId)
        val ownerKey = ownerIdentity.stableKey()
        val storeProvider = rememberWireViewModelStoreProvider(this)
        val sessionGraphStore = wireSessionGraphStoreViewModel(
            appGraph = wireApplicationGraph,
            owner = this,
        )
        key(ownerKey) {
            val sessionGraphResult = remember(sessionId) {
                runCatching { sessionGraphStore.graphFor(request.userId) }
            }
            val sessionGraph = sessionGraphResult.getOrNull()
            if (sessionGraph == null) {
                LaunchedEffect(sessionId) {
                    appLogger.e(
                        "$TAG unavailable call session, closing call activity",
                        sessionGraphResult.exceptionOrNull(),
                    )
                    finish()
                }
            } else {
                val sessionOwner = rememberWireSharedViewModelStoreOwner(
                    key = ownerKey,
                    provider = storeProvider,
                )
                DisposableEffect(ownerIdentity, sessionOwner) {
                    WireViewModelDiagnostics.ownerAvailable(sessionOwner, ownerKey)
                    onDispose {
                        WireViewModelDiagnostics.ownerReleased(sessionOwner, ownerKey)
                        if (!isChangingConfigurations) {
                            clearWireViewModelStoreOwner(storeProvider, ownerKey) {
                                WireViewModelDiagnostics.ownerCleared(ownerKey)
                            }
                            sessionGraphStore.release(request.userId)
                        }
                    }
                }

                CompositionLocalProvider(
                    LocalViewModelStoreOwner provides sessionOwner,
                    LocalMetroViewModelFactory provides sessionGraph.metroViewModelFactory,
                    LocalWireSessionImageLoader provides sessionGraph.wireSessionImageLoader,
                    LocalActivity provides this,
                    LocalSnackbarHostState provides remember { SnackbarHostState() },
                ) {
                    LaunchedEffect(callActivityViewModel, request.userId) {
                        novaScreenshotSetting = callActivityViewModel.isScreenshotCensoringConfigEnabled(request.userId).await()
                        applyNovaCaptureProtection()
                        // Nova foreground ringing: an automatically opened ringing screen never switches accounts.
                        if (!novaAutoSession.shows(request)) {
                            callActivityViewModel.switchAccountIfNeeded(request.userId, switchAccountObserver)
                        }
                    }
                    // For the whole lifetime of an automatic activity (ringing, end screen, ringing again): it closes
                    // when the current account is not the call's account any more.
                    novaAutoSession.watchedAccount()?.let { watched ->
                        LaunchedEffect(watched) {
                            novaForegroundRinging.awaitAccountChange(watched)
                            appLogger.i("$TAG account changed, closing the automatic ringing screen")
                            finishAndRemoveTask()
                        }
                    }
                    val commonTopAppBarViewModel = commonTopAppBarViewModel(
                        params = CommonTopAppBarParams(
                            showNoNetwork = true,
                            showSync = false,
                            showActiveCalls = false,
                        ),
                        owner = sessionOwner,
                    )
                    WireTheme {
                        Column(modifier = Modifier.semantics { testTagsAsResourceId = true }) {
                            WireTopAppBar(
                                commonTopAppBarState = commonTopAppBarViewModel.state,
                                onRetrySyncClick = commonTopAppBarViewModel::retrySync,
                                animateContentSize = false,
                            )
                            Box(modifier = Modifier.consumeWindowInsets(WindowInsets.statusBars)) {
                                Content(request)
                            }
                        }
                    }
                }
            }
        }
    }

    fun openAppLockActivity() {
        Intent(this, AppLockActivity::class.java)
            .apply {
                flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                intent.getStringExtra(EXTRA_USER_ID)?.let {
                    putExtra(AppLockActivity.EXTRA_USER_ID, it)
                }
            }.run {
                startActivity(this)
            }
    }

    fun setUpCallingFlags(showWhenLocked: Boolean, turnScreenOn: Boolean = true) {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyIncomingCallLockScreenFlags(showWhenLocked, turnScreenOn)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
            if (turnScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
            if (showWhenLocked) {
                window.addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                )
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            }
        }
    }

    private fun applyIncomingCallLockScreenFlags(showWhenLocked: Boolean, turnScreenOn: Boolean = true) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(showWhenLocked)
            setTurnScreenOn(turnScreenOn)
        }
    }

    fun cleanUpCallingFlags() {
        window.clearFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    or WindowManager.LayoutParams.FLAG_ALLOW_LOCK_WHILE_SCREEN_ON
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(false)
            setTurnScreenOn(false)
        } else {
            window.clearFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
    }

    /** The only writer of the call window flags while Nova end screens come and go (see [NovaCallWindowController]). */
    private val novaCallWindow = NovaCallWindowController(
        ops = object : NovaCallWindowOps {
            override fun setWindowFlag(flag: Int, on: Boolean) {
                if (on) window.addFlags(flag) else window.clearFlags(flag)
            }

            override fun setShowWhenLocked(on: Boolean) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) this@CallActivity.setShowWhenLocked(on)
            }

            override fun setTurnScreenOn(on: Boolean) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) this@CallActivity.setTurnScreenOn(on)
            }
        },
        sdkInt = Build.VERSION.SDK_INT,
        isIncomingCall = { isIncomingCallIntent(intent) },
        isFinishing = { isFinishing },
        isAutoRinging = { novaAutoSession.origin != null },
    )

    /** The active Nova end screen [owner] is now the current content: the activity clears the call window flags. */
    // The automatic origin (capture protection, account watch) stays on the end screen and when it rings again.
    fun onNovaEndScreenShown(owner: Any) = novaCallWindow.onEndScreenShown(owner)

    /** The end screen [owner] left. Nothing is written here: its last frame may still be on the display. */
    fun onNovaEndScreenGone(owner: Any) = novaCallWindow.onEndScreenGone(owner)

    /** Call content has drawn a frame: only now may the call window flags come back after an end screen. */
    fun onNovaCallContentDrawn() = novaCallWindow.onCallContentDrawn()

    private fun setScreenshotPreventionFlag(enabled: Boolean) {
        if (enabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}
