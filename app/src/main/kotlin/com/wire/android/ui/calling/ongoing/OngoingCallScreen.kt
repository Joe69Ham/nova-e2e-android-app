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
@file:Suppress("TooManyFunctions")
@file:OptIn(ExperimentalMaterial3Api::class)

package com.wire.android.ui.calling.ongoing

import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.BottomSheetScaffoldState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.rememberStandardBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.wire.android.ui.calling.common.LocalNovaSelfTileSwitch
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.wire.android.BuildConfig
import com.wire.android.R
import com.wire.android.ui.common.R as commonR
import com.wire.android.ui.LocalActivity
import com.wire.android.ui.calling.common.LocalNovaHaloStageFrame
import com.wire.android.ui.calling.common.NOVA_CALL_END_HANG_UP_FALLBACK_MS
import com.wire.android.ui.calling.common.LocalNovaCallEndActive
import com.wire.android.ui.calling.common.NovaCallEndHost
import com.wire.android.ui.calling.common.NovaReportCallContentDrawn
import com.wire.android.ui.calling.common.novaCallEndHangUpFallbackApplies
import com.wire.android.ui.calling.common.NovaHaloActiveIdentity
import com.wire.android.ui.calling.common.NovaHaloBackdrop
import com.wire.android.ui.calling.common.NovaHaloButton
import com.wire.android.ui.calling.common.NovaHaloButtonStyle
import com.wire.android.ui.calling.common.NovaHaloFittingControls
import com.wire.android.ui.calling.common.NovaHaloFixedControlRow
import com.wire.android.ui.calling.common.isCallWideLayout
import com.wire.android.ui.calling.common.novaHaloButtonChrome
import com.wire.android.ui.calling.common.novaHaloOngoingUsesDesignD
import com.wire.android.ui.calling.common.novaHaloPrimaryCount
import com.wire.android.ui.calling.common.NovaHaloStageFrame
import com.wire.android.ui.calling.common.ObserveRotation
import com.wire.android.ui.calling.common.callDisplayName
import com.wire.android.ui.calling.common.NOVA_HALO_CLASSIFICATION_BANNER_DP
import com.wire.android.ui.calling.common.novaHaloCameraButton
import com.wire.android.ui.calling.common.novaHaloEndButton
import com.wire.android.ui.calling.common.novaHaloMicButton
import com.wire.android.ui.calling.common.novaHaloOneToOneVideoSlots
import com.wire.android.ui.calling.common.NovaHaloOneToOneVideoAction
import com.wire.android.ui.calling.common.novaHaloOngoingAudioOnly
import com.wire.android.ui.calling.common.novaHaloOngoingViewportDp
import com.wire.android.ui.calling.common.novaHaloSelfPreviewFollowsCamera
import com.wire.android.ui.calling.common.novaHaloSpeakerButton
import com.wire.android.ui.calling.common.novaHaloSwitchButton
import com.wire.android.ui.calling.common.rememberCallingCameraClick
import com.wire.android.ui.calling.common.SharedCallingViewActions
import com.wire.android.ui.calling.common.SharedCallingViewModel
import com.wire.android.ui.calling.ongoingCallViewModel
import com.wire.android.ui.calling.sharedCallingViewModel
import com.wire.android.ui.calling.model.CallState
import com.wire.android.ui.calling.model.ConversationName
import com.wire.android.ui.calling.model.UICallParticipant
import com.wire.android.ui.calling.ongoing.details.CallDetailsBottomSheet
import com.wire.android.ui.calling.ongoing.details.CallDetailsButton
import com.wire.android.ui.calling.ongoing.details.CallDetailsSheetState
import com.wire.android.ui.calling.ongoing.details.CallQualityState
import com.wire.android.ui.calling.ongoing.fullscreen.FullScreenTile
import com.wire.android.ui.calling.ongoing.fullscreen.SelectedParticipant
import com.wire.android.ui.calling.ongoing.incallreactions.InCallReactionsPanel
import com.wire.android.ui.calling.ongoing.incallreactions.InCallReactionsState
import com.wire.android.ui.calling.ongoing.incallreactions.PreviewInCallReactionState
import com.wire.android.ui.calling.ongoing.incallreactions.drawInCallReactions
import com.wire.android.ui.calling.ongoing.incallreactions.rememberInCallReactionsState
import com.wire.android.ui.calling.ongoing.participantslist.ParticipantList
import com.wire.android.ui.calling.ongoing.participantsview.VerticalCallingPager
import com.wire.android.ui.calling.ongoing.toast.InCallToast
import com.wire.android.ui.calling.ongoing.toast.InCallToastPanel
import com.wire.android.ui.common.ConversationVerificationIcons
import com.wire.android.ui.common.HandleActions
import com.wire.android.ui.common.banner.PreviewSecurityClassificationBannerState
import com.wire.android.ui.common.banner.SecurityClassificationBannerForConversation
import com.wire.android.ui.common.bottomsheet.SheetScrimState
import com.wire.android.ui.common.bottomsheet.WireBottomSheetDefaults
import com.wire.android.ui.common.bottomsheet.WireBottomSheetScaffold
import com.wire.android.ui.common.bottomsheet.WireDragHandle
import com.wire.android.ui.common.bottomsheet.WireSheetValue
import com.wire.android.ui.common.bottomsheet.rememberWireModalSheetState
import com.wire.android.ui.common.colorsScheme
import com.wire.android.ui.common.dialogs.PermissionPermanentlyDeniedDialog
import com.wire.android.ui.common.dimensions
import com.wire.android.ui.common.progress.WireCircularProgressIndicator
import com.wire.android.ui.common.rememberTopBarElevationState
import com.wire.android.ui.common.rowitem.SectionHeader
import com.wire.android.ui.common.topappbar.NavigationIconType
import com.wire.android.ui.common.topappbar.WireCenterAlignedTopAppBar
import com.wire.android.ui.common.visbility.rememberVisibilityState
import com.wire.android.ui.emoji.EmojiPickerBottomSheet
import com.wire.android.ui.home.conversations.PermissionPermanentlyDeniedDialogState
import com.wire.android.ui.home.conversationslist.model.Membership
import com.wire.android.ui.theme.WireTheme
import com.wire.android.ui.theme.wireColorScheme
import com.wire.android.ui.theme.wireTypography
import com.wire.android.util.ui.PreviewMultipleThemes
import com.wire.android.util.ui.PreviewMultipleThemesForLandscape
import com.wire.android.util.ui.PreviewMultipleThemesForPortrait
import com.wire.android.util.ui.PreviewMultipleThemesForSquare
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.call.ConversationTypeForCall
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.QualifiedID
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.conversation.SecurityClassificationType
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalLocale

@Suppress("ParameterWrapping", "CyclomaticComplexMethod")
@Composable
fun OngoingCallScreen(
    conversationId: ConversationId,
    ongoingCallViewModel: OngoingCallViewModel = ongoingCallViewModel(conversationId),
    sharedCallingViewModel: SharedCallingViewModel = sharedCallingViewModel(conversationId)
) {
    val scope = rememberCoroutineScope()
    val permissionPermanentlyDeniedDialogState = rememberVisibilityState<PermissionPermanentlyDeniedDialogState>()
    val inCallReactionsState = rememberInCallReactionsState()
    val callDetailsBottomSheetState = rememberWireModalSheetState<CallDetailsSheetState>()
    val activity = LocalActivity.current
    val sheetState = rememberStandardBottomSheetState(
        initialValue = SheetValue.PartiallyExpanded,
        confirmValueChange = { targetValue ->
            // do not allow to expand the sheet if there is nothing more to show in the expanded state
            !(targetValue == SheetValue.Expanded && ongoingCallViewModel.state.participants.isEmpty())
        }
    )
    val scaffoldState = rememberBottomSheetScaffoldState(bottomSheetState = sheetState)

    // Keyed on the end screen too: a new ringing call closes a shown end screen without a flow state change.
    LaunchedEffect(ongoingCallViewModel.state.flowState, ongoingCallViewModel.state.endScreen) {
        when (ongoingCallViewModel.state.flowState) {
            OngoingCallState.FlowState.CallClosed -> {
                // A connected 1:1 call shows the Nova end screen, which closes the activity itself.
                if (ongoingCallViewModel.state.endScreen == null) activity.finishAndRemoveTask()
            }

            OngoingCallState.FlowState.Default -> {
                /* do nothing */
            }
        }
    }

    LaunchedEffect(BuildConfig.CALL_REACTIONS_ENABLED) {
        if (BuildConfig.CALL_REACTIONS_ENABLED) {
            ongoingCallViewModel.inCallReactions.collectLatest { reaction ->
                inCallReactionsState.runAnimation(reaction)
            }
        }
    }

    // The call generation whose own hang-up waits for the end screen; null while nothing waits.
    var awaitingEndScreenOf by remember { mutableStateOf<Int?>(null) }
    HandleActions(sharedCallingViewModel.actions) { action ->
        when (action) {
            is SharedCallingViewActions.HungUpCall -> if (ongoingCallViewModel.endScreenFollowsHangUp()) {
                // The close of this call brings the end screen; it finishes the activity.
                awaitingEndScreenOf = ongoingCallViewModel.state.callGeneration
            } else {
                activity.finishAndRemoveTask()
            }
        }
    }
    val novaEndActive = LocalNovaCallEndActive.current
    awaitingEndScreenOf?.let { generation ->
        // Keyed on the generation: a new call in this conversation cancels the wait of the old one at once.
        LaunchedEffect(generation, ongoingCallViewModel.state.callGeneration, novaEndActive) {
            if (!novaCallEndHangUpFallbackApplies(generation, ongoingCallViewModel.state.callGeneration, novaEndActive)) {
                awaitingEndScreenOf = null
                return@LaunchedEffect
            }
            // Safety net: if the close never arrives, finish as before.
            delay(NOVA_CALL_END_HANG_UP_FALLBACK_MS)
            if (ongoingCallViewModel.state.endScreen == null &&
                novaCallEndHangUpFallbackApplies(generation, ongoingCallViewModel.state.callGeneration, novaEndActive)
            ) {
                activity.finishAndRemoveTask()
            }
        }
    }
    val onCollapse = remember {
        {
            activity.moveTaskToBack(true)
            Unit
        }
    }

    val onCameraPermissionPermanentlyDenied = remember {
        {
            permissionPermanentlyDeniedDialogState.show(
                PermissionPermanentlyDeniedDialogState.Visible(
                    title = commonR.string.app_permission_dialog_title,
                    description = R.string.camera_permission_dialog_description
                )
            )
        }
    }

    val endScreen = ongoingCallViewModel.state.endScreen
    if (endScreen != null) {
        NovaCallEndHost(
            state = endScreen,
            conversationId = conversationId,
            callState = sharedCallingViewModel.callState,
            isCurrent = { ongoingCallViewModel.state.endScreen == endScreen },
        )
    } else {
        // The call window flags come back only after this call content has drawn (never from a leaving end screen).
        NovaReportCallContentDrawn()
        BackHandler {
            when {
                scaffoldState.bottomSheetState.currentValue == SheetValue.Expanded -> scope.launch {
                    scaffoldState.bottomSheetState.partialExpand()
                }

                ongoingCallViewModel.state.selectedParticipant != null -> ongoingCallViewModel.onSelectedParticipant(null)
                else -> activity.moveTaskToBack(true)
            }
        }

        OngoingCallContent(
            callState = sharedCallingViewModel.callState,
            inCallReactionsState = inCallReactionsState,
            scaffoldState = scaffoldState,
            toggleSpeaker = sharedCallingViewModel::toggleSpeaker,
            toggleMute = sharedCallingViewModel::toggleMute,
            hangUpCall = sharedCallingViewModel::hangUpCall,
            toggleVideo = sharedCallingViewModel::toggleVideo,
            flipCamera = sharedCallingViewModel::flipCamera,
            setVideoPreview = sharedCallingViewModel::setVideoPreview,
            clearVideoPreview = sharedCallingViewModel::clearVideoPreview,
            onCollapse = onCollapse,
            requestVideoStreams = ongoingCallViewModel::requestVideoStreams,
            onSelectedParticipant = ongoingCallViewModel::onSelectedParticipant,
            selectedParticipantForFullScreen = ongoingCallViewModel.state.selectedParticipant,
            onCameraPermissionPermanentlyDenied = onCameraPermissionPermanentlyDenied,
            onReactionClick = ongoingCallViewModel::onReactionClick,
            participants = ongoingCallViewModel.state.participants,
            recentReactions = ongoingCallViewModel.recentReactions,
            callQuality = ongoingCallViewModel.state.callQuality.quality,
            onOpenCallDetails = {
                callDetailsBottomSheetState.show(CallDetailsSheetState.Details)
            },
            othersVideosDisabled = ongoingCallViewModel.state.othersVideosDisabled,
            toasts = ongoingCallViewModel.toasts.values.toSet(),
            onToastClick = ongoingCallViewModel::dismissToast,
        )
    }
    ObserveRotation(sharedCallingViewModel::setUIRotation)

    // Call dialogs and sheets belong to the active call; the end screen hides them.
    if (endScreen == null) {
        PermissionPermanentlyDeniedDialog(
            dialogState = permissionPermanentlyDeniedDialogState,
            hideDialog = permissionPermanentlyDeniedDialogState::dismiss
        )
    }

    HandleSendingVideoFeed(
        callState = sharedCallingViewModel.callState,
        pauseSendingVideoFeed = ongoingCallViewModel::pauseSendingVideoFeed,
        startSendingVideoFeed = ongoingCallViewModel::startSendingVideoFeed,
        stopSendingVideoFeed = ongoingCallViewModel::stopSendingVideoFeed,
        clearVideoPreview = sharedCallingViewModel::clearVideoPreview,
    )

    if (endScreen == null) {
        CallDetailsBottomSheet(
            sheetState = callDetailsBottomSheetState,
            callQualityState = ongoingCallViewModel.state.callQuality,
            othersVideosDisabled = ongoingCallViewModel.state.othersVideosDisabled,
            setOthersVideosDisabled = ongoingCallViewModel::setOthersVideosDisabled,
        )
    }
    HandleQualityIntervals(
        sheetValue = callDetailsBottomSheetState.currentValue,
        setQualityInterval = ongoingCallViewModel::setQualityInterval
    )
}

@Composable
private fun HandleQualityIntervals(
    sheetValue: WireSheetValue<CallDetailsSheetState>,
    setQualityInterval: (OngoingCallViewModel.QualityInterval) -> Unit
) {
    val interval = when (sheetValue) { // calculate the quality interval based on the current call details sheet content
        is WireSheetValue.Expanded if sheetValue.value == CallDetailsSheetState.Quality -> OngoingCallViewModel.QualityInterval.SHORT
        else -> OngoingCallViewModel.QualityInterval.NORMAL
    }
    LaunchedEffect(interval) { // update the quality interval each time it needs to be changed
        setQualityInterval(interval)
    }
    DisposableEffect(Unit) { // reset the quality interval to normal when this OngoingCallScreen composable is disposed
        onDispose {
            setQualityInterval(OngoingCallViewModel.QualityInterval.NORMAL)
        }
    }
}

@Composable
private fun HandleSendingVideoFeed(
    callState: CallState,
    pauseSendingVideoFeed: () -> Unit,
    startSendingVideoFeed: () -> Unit,
    stopSendingVideoFeed: () -> Unit,
    clearVideoPreview: () -> Unit,
) {
    // Pause the video feed when the lifecycle is paused and resume it when the lifecycle is resumed.
    val lifecycleOwner: LifecycleOwner = LocalLifecycleOwner.current
    val currentCallState by rememberUpdatedState(callState)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            with(currentCallState) {
                when {
                    event == Lifecycle.Event.ON_PAUSE && callStatus == CallStatus.ESTABLISHED && isCameraOn -> pauseSendingVideoFeed()
                    event == Lifecycle.Event.ON_RESUME && callStatus == CallStatus.ESTABLISHED && isCameraOn -> startSendingVideoFeed()
                    event == Lifecycle.Event.ON_DESTROY -> clearVideoPreview()
                }
            }
        }

        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Start/stop sending video feed based on the camera state when the call is established.
    LaunchedEffect(callState.callStatus, callState.isCameraOn) {
        if (callState.callStatus == CallStatus.ESTABLISHED) {
            when (callState.isCameraOn) {
                true -> startSendingVideoFeed()
                false -> stopSendingVideoFeed()
            }
        }
    }
}

@Suppress("CyclomaticComplexMethod", "NestedBlockDepth")
@Composable
private fun OngoingCallContent(
    callState: CallState,
    inCallReactionsState: InCallReactionsState,
    scaffoldState: BottomSheetScaffoldState,
    toggleSpeaker: () -> Unit,
    toggleMute: () -> Unit,
    hangUpCall: () -> Unit,
    toggleVideo: () -> Unit,
    flipCamera: () -> Unit,
    setVideoPreview: (view: View) -> Unit,
    clearVideoPreview: () -> Unit,
    onCollapse: () -> Unit,
    onOpenCallDetails: () -> Unit,
    onCameraPermissionPermanentlyDenied: () -> Unit,
    onReactionClick: (String) -> Unit,
    requestVideoStreams: (participants: List<UICallParticipant>) -> Unit,
    onSelectedParticipant: (selectedParticipant: SelectedParticipant?) -> Unit,
    selectedParticipantForFullScreen: SelectedParticipant?,
    participants: PersistentList<UICallParticipant>,
    recentReactions: Map<UserId, String>,
    callQuality: CallQualityState.Quality,
    othersVideosDisabled: Boolean,
    toasts: Set<InCallToast>,
    onToastClick: (toastKey: InCallToast.Key) -> Unit,
    inCallReactionsEnabled: Boolean = BuildConfig.CALL_REACTIONS_ENABLED,
    initialShowInCallReactionsPanel: Boolean = false, // for preview purposes
    startedAsVideo: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    var sheetPeekHeight by remember { mutableStateOf(0f) }
    var topBarHeight by remember { mutableStateOf(0f) }
    var showInCallReactionsPanel by remember { mutableStateOf(initialShowInCallReactionsPanel && inCallReactionsEnabled) }
    val emojiPickerState = rememberWireModalSheetState<Unit>(skipPartiallyExpanded = false)
    val isConnecting = participants.isEmpty()
    val isGroupCall = callState.conversationTypeForCall == ConversationTypeForCall.Conference
    val anyLiveVideo = callState.isCameraOn || participants.any { it.isCameraOn || it.isSharingScreen }
    // A 1:1 call that has been on video in this call screen stays on the video screen with both cameras off
    // (Joe 05.12.). Saveable, so rotation keeps it; every new call opens a new screen and starts without it.
    // Screen sharing alone shows video but does not make it a video call.
    val anyCamera = callState.isCameraOn || participants.any { it.isCameraOn }
    var videoLatched by rememberSaveable { mutableStateOf(startedAsVideo) }
    if (!isGroupCall && anyCamera && !videoLatched) {
        SideEffect { videoLatched = true }
    }
    val audioOnly = novaHaloOngoingAudioOnly(
        groupCall = isGroupCall,
        anyLiveVideo = anyLiveVideo,
        videoLatched = videoLatched,
    )
    // screen sharing alone keeps the 58761 row; the 1:1 video row needs a video call
    val oneToOneVideoRow = !isGroupCall && !audioOnly && (videoLatched || anyCamera)
    // the 1:1 video row has no reactions button, so an open panel would lose its toggle: close it
    if (oneToOneVideoRow && showInCallReactionsPanel) {
        SideEffect { showInCallReactionsPanel = false }
    }
    var stageInWindow by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { stageInWindow = it.positionInWindow() }
    ) {
        val callViewHeight = maxHeight
        CompositionLocalProvider(
            LocalNovaHaloStageFrame provides NovaHaloStageFrame(maxWidth, callViewHeight, stageInWindow)
        ) {
        if (audioOnly) {
            NovaHaloBackdrop()
        }
    WireBottomSheetScaffold(
        topBar = {
            OngoingCallTopBar(
                conversationName = callDisplayName(callState.conversationName),
                isCbrEnabled = callState.isCbrEnabled,
                onCollapse = onCollapse,
                protocolInfo = callState.protocolInfo,
                mlsVerificationStatus = callState.mlsVerificationStatus,
                proteusVerificationStatus = callState.proteusVerificationStatus,
                callQuality = callQuality,
                onOpenCallDetails = onOpenCallDetails,
                modifier = Modifier.onGloballyPositioned {
                    topBarHeight = it.size.height.toFloat()
                }
            )
        },
        sheetDragHandle = {
            val dragHandleContentDescription = when (scaffoldState.bottomSheetState.targetValue) {
                SheetValue.Expanded -> stringResource(id = R.string.content_description_calling_expanded_participants_list)
                else -> stringResource(id = R.string.content_description_calling_collapsed_participants_list)
            }
            val dragHandleClickContentDescription = when (scaffoldState.bottomSheetState.targetValue) {
                SheetValue.Expanded -> stringResource(id = R.string.content_description_calling_collapse)
                else -> stringResource(id = R.string.content_description_calling_expand)
            }
            WireDragHandle(
                progress = if (scaffoldState.bottomSheetState.targetValue == SheetValue.Expanded) 0f else 1f,
                modifier = Modifier.semantics {
                    this.contentDescription = dragHandleContentDescription
                    this.onClick(label = dragHandleClickContentDescription, action = null)
                }
            )
        },
        sheetPeekHeight = with(LocalDensity.current) { sheetPeekHeight.toDp() },
        scaffoldState = scaffoldState,
        sheetContainerColor = if (audioOnly) Color.Transparent else WireBottomSheetDefaults.WireSheetContainerColor,
        containerColor = if (audioOnly) Color.Transparent else WireBottomSheetDefaults.WireContainerColor,
        sheetShadowElevation = dimensions().spacing0x,
        sheetMaxWidth = LocalConfiguration.current.screenWidthDp.dp,
        sheetScrim = SheetScrimState.Visible {
            scope.launch {
                scaffoldState.bottomSheetState.partialExpand()
            }
        },
        sheetContent = {
            CallingControls(
                conversationId = callState.conversationId,
                isMuted = callState.isMuted ?: true,
                isCameraOn = callState.isCameraOn,
                isSpeakerOn = callState.isSpeakerOn,
                isShowingCallReactions = showInCallReactionsPanel,
                isConnecting = isConnecting,
                inCallReactionsEnabled = inCallReactionsEnabled,
                designDSheet = novaHaloOngoingUsesDesignD(audioOnly = audioOnly, groupCall = isGroupCall),
                oneToOneVideo = oneToOneVideoRow,
                groupCall = isGroupCall,
                topBarHeightPx = topBarHeight,
                flipCamera = flipCamera,
                toggleSpeaker = toggleSpeaker,
                toggleMute = toggleMute,
                onHangUpCall = hangUpCall,
                onToggleVideo = toggleVideo,
                onCallReactionsClick = {
                    scope.launch {
                        scaffoldState.bottomSheetState.partialExpand()
                    }.invokeOnCompletion {
                        showInCallReactionsPanel = !showInCallReactionsPanel
                    }
                },
                onCameraPermissionPermanentlyDenied = onCameraPermissionPermanentlyDenied,
                onReactionsButtonHidden = { showInCallReactionsPanel = false },
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .widthIn(max = dimensions().callingControlPanelMaxWidth)
                    .onGloballyPositioned {
                        sheetPeekHeight = it.positionInParent().y + it.size.height.toFloat()
                    }
            )
            BoxWithConstraints {
                val navBarHeight = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                Column(
                    modifier = Modifier
                        .heightIn(max = with(LocalDensity.current) { (constraints.maxHeight - topBarHeight).toDp() })
                        .padding(top = max(dimensions().spacing8x, navBarHeight))
                        .background(colorsScheme().background)
                ) {
                    val lazyListState = rememberLazyListState()
                    Surface(
                        shadowElevation = lazyListState.rememberTopBarElevationState().value,
                        color = MaterialTheme.wireColorScheme.background,
                        modifier = Modifier
                            .fillMaxWidth()
                            .zIndex(1f) // ensure the section header is above the participant items when scrolled
                    ) {
                        SectionHeader(name = stringResource(R.string.calling_details_participants_header, participants.size))
                    }
                    ParticipantList(
                        lazyListState = lazyListState,
                        participants = participants.sortedBy { it.name }.toPersistentList(),
                    )
                }
            }
        },
    ) { internalPadding ->
        Box(
            modifier = Modifier
                .padding(internalPadding)
                .fillMaxSize()
        ) {
            if (audioOnly) {
                NovaHaloActiveIdentity(
                    name = callDisplayName(callState.conversationName),
                    status = if (isConnecting) {
                        stringResource(id = R.string.calling_screen_connecting_until_call_established)
                    } else {
                        null
                    },
                    liveDot = false,
                    avatarAsset = callState.avatarAssetId,
                    accentId = callState.accentId,
                    viewHeight = callViewHeight,
                    topInset = internalPadding.calculateTopPadding(),
                )
                InCallToastPanel(
                    items = toasts,
                    onToastClick = onToastClick,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(dimensions().spacing4x)
                )
            }
            if (!audioOnly) BoxWithConstraints(
                modifier = Modifier.fillMaxSize()
            ) {
                LaunchedEffect(this.maxHeight.value) {
                    inCallReactionsState.updateHeight(this@BoxWithConstraints.maxHeight.value)
                }

                if (isConnecting) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        WireCircularProgressIndicator(
                            progressColor = MaterialTheme.wireColorScheme.onSurface,
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                            size = dimensions().spacing32x
                        )
                        Text(
                            text = stringResource(id = R.string.calling_screen_connecting_until_call_established),
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawInCallReactions(
                                state = inCallReactionsState,
                                enabled = inCallReactionsEnabled,
                            )
                    ) {
                        val uiCallParticipantToShowOnFullScreen by remember(participants, selectedParticipantForFullScreen) {
                            derivedStateOf {
                                participants
                                    .takeIf { it.size > 1 } // if there is only one in the call, do not allow full screen
                                    ?.find { participant ->
                                        participant.id == selectedParticipantForFullScreen?.userId
                                                && participant.clientId == selectedParticipantForFullScreen.clientId
                                    }
                            }
                        }

                        LaunchedEffect(selectedParticipantForFullScreen, uiCallParticipantToShowOnFullScreen) {
                            // if we have user for full screen selected, but that user left the call, then we leave the full screen
                            if (selectedParticipantForFullScreen != null && uiCallParticipantToShowOnFullScreen == null) {
                                onSelectedParticipant(null)
                            }
                        }

                        // "Switch" sits in the button row (1:1 and group, as iOS), so the self tile shows no second switch.
                        CompositionLocalProvider(LocalNovaSelfTileSwitch provides false) {
                            uiCallParticipantToShowOnFullScreen?.let { uiCallParticipantToShowOnFullScreen ->
                                FullScreenTile(
                                    callState = callState,
                                    selectedParticipant = uiCallParticipantToShowOnFullScreen,
                                    height = this@BoxWithConstraints.maxHeight,
                                    onDoubleTap = {
                                        onSelectedParticipant(null)
                                    },
                                    requestVideoStreams = requestVideoStreams,
                                    setVideoPreview = setVideoPreview,
                                    clearVideoPreview = clearVideoPreview,
                                    isOnFrontCamera = callState.isOnFrontCamera,
                                    flipCamera = flipCamera,
                                    othersVideosDisabled = othersVideosDisabled,
                                )
                            } ?: run {
                                VerticalCallingPager(
                                    participants = participants,
                                    isSelfUserCameraOn = novaHaloSelfPreviewFollowsCamera(callState.isCameraOn),
                                    isSelfUserMuted = callState.isMuted ?: true,
                                    isOnFrontCamera = callState.isOnFrontCamera,
                                    contentHeight = this@BoxWithConstraints.maxHeight,
                                    contentWidth = this@BoxWithConstraints.maxWidth,
                                    onSelfVideoPreviewCreated = setVideoPreview,
                                    onSelfClearVideoPreview = clearVideoPreview,
                                    requestVideoStreams = requestVideoStreams,
                                    recentReactions = recentReactions,
                                    onDoubleTap = onSelectedParticipant,
                                    flipCamera = flipCamera,
                                    othersVideosDisabled = othersVideosDisabled,
                                )
                            }
                        }
                        InCallToastPanel(
                            items = toasts,
                            onToastClick = onToastClick,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(dimensions().spacing4x)
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = showInCallReactionsPanel && inCallReactionsEnabled,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(
                    animationSpec = tween(IN_CALL_REACTIONS_PANEL_ANIMATION_DURATION_MILLIS)
                ) + slideInVertically(
                    animationSpec = tween(IN_CALL_REACTIONS_PANEL_ANIMATION_DURATION_MILLIS),
                    initialOffsetY = { panelHeight -> panelHeight / 4 }
                ),
                exit = fadeOut(
                    animationSpec = tween(IN_CALL_REACTIONS_PANEL_ANIMATION_DURATION_MILLIS)
                ) + slideOutVertically(
                    animationSpec = tween(IN_CALL_REACTIONS_PANEL_ANIMATION_DURATION_MILLIS),
                    targetOffsetY = { panelHeight -> panelHeight / 4 }
                )
            ) {
                InCallReactionsPanel(
                    onReactionClick = onReactionClick,
                    onMoreClick = { emojiPickerState.show(Unit) },
                )
            }
            EmojiPickerBottomSheet(
                sheetState = emojiPickerState,
                onEmojiSelected = { emoji, _ ->
                    emojiPickerState.hide()
                    onReactionClick(emoji)
                },
            )
        }
    }
        }
    }
}

@Composable
private fun OngoingCallTopBar(
    conversationName: String,
    isCbrEnabled: Boolean,
    protocolInfo: Conversation.ProtocolInfo?,
    mlsVerificationStatus: Conversation.VerificationStatus?,
    proteusVerificationStatus: Conversation.VerificationStatus?,
    callQuality: CallQualityState.Quality,
    onCollapse: () -> Unit,
    onOpenCallDetails: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        WireCenterAlignedTopAppBar(
            onNavigationPressed = onCollapse,
            titleContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = dimensions().spacing6x,
                            end = dimensions().spacing6x
                        )
                ) {
                    Text(
                        text = conversationName,
                        style = MaterialTheme.wireTypography.title02,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .semantics { heading() }
                    )
                    ConversationVerificationIcons(
                        protocolInfo,
                        mlsVerificationStatus,
                        proteusVerificationStatus
                    )
                }
            },
            navigationIconType = NavigationIconType.Collapse,
            elevation = 0.dp,
            actions = {
                if (BuildConfig.CALL_QUALITY_MENU_ENABLED) {
                    CallDetailsButton(callQuality = callQuality, onClick = onOpenCallDetails)
                }
            }
        )
        if (isCbrEnabled) {
            Text(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset(y = -(5).dp),
                textAlign = TextAlign.Center,
                text = stringResource(id = R.string.calling_constant_bit_rate_indication).uppercase(
                    LocalLocale.current.platformLocale
                ),
                color = colorsScheme().secondaryText,
                style = MaterialTheme.wireTypography.title03,
            )
        }
    }
}

@Composable
private fun CallingControls(
    conversationId: ConversationId,
    isMuted: Boolean,
    isCameraOn: Boolean,
    isSpeakerOn: Boolean,
    isShowingCallReactions: Boolean,
    isConnecting: Boolean,
    inCallReactionsEnabled: Boolean,
    designDSheet: Boolean,
    oneToOneVideo: Boolean,
    groupCall: Boolean,
    flipCamera: () -> Unit,
    toggleSpeaker: () -> Unit,
    toggleMute: () -> Unit,
    onHangUpCall: () -> Unit,
    onToggleVideo: () -> Unit,
    onCallReactionsClick: () -> Unit,
    onCameraPermissionPermanentlyDenied: () -> Unit,
    onReactionsButtonHidden: () -> Unit = {},
    topBarHeightPx: Float = 0f,
    modifier: Modifier = Modifier
) {
    val cameraClick = rememberCallingCameraClick(
        onCameraButtonClicked = onToggleVideo,
        onPermissionPermanentlyDenied = onCameraPermissionPermanentlyDenied,
    )
    // 1:1 audio keeps microphone, camera, speaker, reactions, hang up.
    // 1:1 video: mute, camera, switch, speaker, hang up. Switch stays put and goes gray
    // when the self camera is off, including when both cameras are off.
    // Group (as iOS, Joe 06.12.): microphone, speaker, camera, switch only while the self camera is on,
    // reactions, leave. Reactions is the first to go when a narrow window cannot hold all of them.
    val mic = novaHaloMicButton(isMuted = isMuted, onClick = toggleMute, muteLabel = true)
    val speaker = novaHaloSpeakerButton(isSpeakerOn = isSpeakerOn, onClick = toggleSpeaker)
    val camera = novaHaloCameraButton(isCameraOn = isCameraOn, onClick = cameraClick)
    val end = novaHaloEndButton(onClick = onHangUpCall, leave = groupCall)
    val reactions = if (inCallReactionsEnabled && !oneToOneVideo) {
        NovaHaloButton(
            icon = R.drawable.ic_incall_reactions,
            label = stringResource(R.string.calling_halo_reactions),
            contentDescription = stringResource(
                if (isShowingCallReactions) {
                    R.string.content_description_calling_in_call_reactions_hide
                } else {
                    R.string.content_description_calling_in_call_reactions_show
                }
            ),
            style = if (isShowingCallReactions) NovaHaloButtonStyle.Active else NovaHaloButtonStyle.Neutral,
            onClick = onCallReactionsClick,
            enabled = !isConnecting,
        )
    } else {
        null
    }
    val buttons = if (oneToOneVideo) {
        oneToOneVideoButtons(
            mic = mic,
            camera = camera,
            speaker = speaker,
            end = end,
            selfCameraOn = isCameraOn,
            flipCamera = flipCamera,
        )
    } else if (groupCall) {
        val switch = if (isCameraOn) novaHaloSwitchButton(enabled = true, onClick = flipCamera) else null
        listOfNotNull(mic, speaker, camera, switch, reactions, end)
    } else {
        listOfNotNull(mic, camera, speaker, reactions, end)
    }
    if (!designDSheet) {
        // Video and group calls: one row of glass circles. No scroll, no Design D card.
        Column(modifier = modifier) {
            NovaHaloFixedControlRow(
                buttons = buttons,
                droppableWhenNarrow = reactions,
                onDroppableHidden = onReactionsButtonHidden,
            )
            SecurityClassificationBannerForConversation(conversationId = conversationId)
        }
        return
    }
    val density = LocalDensity.current
    val topBarDp = with(density) { topBarHeightPx.toDp().value }
    val navigationDp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding().value
    var bannerHeightDp by remember { mutableStateOf(NOVA_HALO_CLASSIFICATION_BANNER_DP) }
    val available = novaHaloOngoingViewportDp(
        screenHeightDp = LocalConfiguration.current.screenHeightDp.toFloat(),
        topBarDp = topBarDp,
        navigationBarDp = navigationDp,
        bannerDp = bannerHeightDp,
    ).coerceAtLeast(1f)
    BoxWithConstraints(modifier = modifier) {
        val chrome = novaHaloButtonChrome(
            windowWidthDp = maxWidth.value,
            buttonCount = buttons.size,
            primaryCount = novaHaloPrimaryCount(buttons),
            wide = isCallWideLayout(),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = chrome.outerInsetDp.dp),
        ) {
            NovaHaloFittingControls(
                buttons = buttons,
                availableHeightDp = available,
                requireEncryption = true,
                cardPadHDp = chrome.cardPadHDp,
                forceHideLabels = chrome.fit.hideLabels,
            )
            // The banner emits nothing when classification is NONE. The box still measures,
            // so the card plan drops the reserve instead of keeping the first-frame guess.
            Box(
                modifier = Modifier.onSizeChanged { size ->
                    bannerHeightDp = with(density) { size.height.toDp().value }
                }
            ) {
                SecurityClassificationBannerForConversation(conversationId = conversationId)
            }
        }
    }
}

@Composable
private fun oneToOneVideoButtons(
    mic: NovaHaloButton,
    camera: NovaHaloButton,
    speaker: NovaHaloButton,
    end: NovaHaloButton,
    selfCameraOn: Boolean,
    flipCamera: () -> Unit,
): List<NovaHaloButton> = novaHaloOneToOneVideoSlots(selfCameraOn).map { slot ->
    when (slot.action) {
        NovaHaloOneToOneVideoAction.Mute -> mic
        NovaHaloOneToOneVideoAction.Camera -> camera
        NovaHaloOneToOneVideoAction.Switch -> novaHaloSwitchButton(
            enabled = slot.enabled,
            onClick = flipCamera,
        )
        NovaHaloOneToOneVideoAction.Speaker -> speaker
        NovaHaloOneToOneVideoAction.HangUp -> end
    }
}

@Suppress("EmptyFunctionBlock")
@Composable
fun PreviewOngoingCallContent(
    participants: PersistentList<UICallParticipant>,
    inCallReactionsPanelVisible: Boolean = false,
    toasts: Set<InCallToast> = emptySet(),
    sheetValue: SheetValue = SheetValue.PartiallyExpanded,
    startedAsVideo: Boolean = false,
) {
    OngoingCallContent(
        callState = CallState(
            conversationId = ConversationId("conversationId", "domain"),
            conversationName = ConversationName.Known("Conversation Name"),
            isMuted = false,
            isCameraOn = false,
            isOnFrontCamera = false,
            isSpeakerOn = false,
            isCbrEnabled = false,
            protocolInfo = null,
            mlsVerificationStatus = Conversation.VerificationStatus.NOT_VERIFIED,
            proteusVerificationStatus = Conversation.VerificationStatus.NOT_VERIFIED,
        ),
        inCallReactionsState = PreviewInCallReactionState,
        scaffoldState = rememberBottomSheetScaffoldState(bottomSheetState = rememberStandardBottomSheetState(initialValue = sheetValue)),
        toggleSpeaker = {},
        toggleMute = {},
        hangUpCall = {},
        toggleVideo = {},
        flipCamera = {},
        setVideoPreview = {},
        clearVideoPreview = {},
        onCollapse = {},
        onCameraPermissionPermanentlyDenied = {},
        onReactionClick = {},
        requestVideoStreams = {},
        participants = participants,
        onSelectedParticipant = {},
        selectedParticipantForFullScreen = null,
        recentReactions = emptyMap(),
        inCallReactionsEnabled = true,
        initialShowInCallReactionsPanel = inCallReactionsPanelVisible,
        startedAsVideo = startedAsVideo,
        callQuality = CallQualityState.Quality.GOOD,
        onOpenCallDetails = {},
        othersVideosDisabled = true,
        toasts = toasts,
        onToastClick = {},
    )
}

@PreviewMultipleThemesForPortrait
@PreviewMultipleThemesForLandscape
@PreviewMultipleThemesForSquare
@Composable
fun PreviewOngoingCallScreen_2Participants() = WireTheme {
    PreviewOngoingCallContent(participants = buildPreviewParticipantsList(2))
}

@PreviewMultipleThemesForPortrait
@PreviewMultipleThemesForLandscape
@Composable
fun PreviewOngoingCallScreen_8Participants() = WireTheme {
    PreviewOngoingCallContent(participants = buildPreviewParticipantsList(8))
}

@PreviewMultipleThemesForSquare
@Composable
fun PreviewOngoingCallScreen_9Participants() = WireTheme {
    PreviewOngoingCallContent(participants = buildPreviewParticipantsList(9))
}

@PreviewMultipleThemesForPortrait
@PreviewMultipleThemesForLandscape
@PreviewMultipleThemesForSquare
@Composable
fun PreviewOngoingCallScreen_WithInCallReactionsPanel() = WireTheme {
    PreviewOngoingCallContent(participants = buildPreviewParticipantsList(2), inCallReactionsPanelVisible = true)
}

@PreviewMultipleThemes
@Composable
fun PreviewOngoingCallScreenConnecting() = WireTheme {
    PreviewOngoingCallContent(participants = persistentListOf())
}

@Preview(name = "Ongoing audio", widthDp = 390, heightDp = 844)
@Composable
fun PreviewOngoingCallAudio() = WireTheme {
    PreviewOngoingCallContent(participants = buildPreviewParticipantsList(1))
}

@Preview(name = "Ongoing 1:1 video, cameras off", widthDp = 390, heightDp = 844)
@Composable
fun PreviewOngoingOneToOneVideoCamerasOff() = WireTheme {
    PreviewOngoingCallContent(
        participants = buildPreviewParticipantsList(1),
        startedAsVideo = true,
    )
}

@Preview(name = "Ongoing tablet", widthDp = 840, heightDp = 1200)
@Composable
fun PreviewOngoingCallAudioTablet() = WireTheme {
    PreviewOngoingCallContent(participants = buildPreviewParticipantsList(1))
}

@PreviewMultipleThemes
@Composable
fun PreviewOngoingCallScreen_WithSecurityBanner() = WireTheme {
    PreviewSecurityClassificationBannerState(SecurityClassificationType.NOT_CLASSIFIED) {
        PreviewOngoingCallContent(participants = buildPreviewParticipantsList(2))
    }
}

@PreviewMultipleThemes
@Composable
fun PreviewOngoingCallScreen_WithParticipantsListExpanded() = WireTheme {
    PreviewOngoingCallContent(participants = buildPreviewParticipantsList(3), sheetValue = SheetValue.Expanded)
}

@PreviewMultipleThemes
@Composable
fun PreviewOngoingCallScreen_WithToasts() = WireTheme {
    PreviewOngoingCallContent(
        participants = buildPreviewParticipantsList(2),
        toasts = setOf(
            InCallToast.Fullscreen(0L, InCallToast.Fullscreen.Type.DoubleTapToOpen),
            InCallToast.ModerationAction(1L, "1", "Alice", InCallToast.ModerationAction.Type.Muted)
        ),
    )
}

@PreviewMultipleThemes
@Composable
fun PreviewOngoingCallTopBar() = WireTheme {
    OngoingCallTopBar(
        conversationName = "Default",
        isCbrEnabled = true,
        protocolInfo = null,
        mlsVerificationStatus = null,
        proteusVerificationStatus = null,
        callQuality = CallQualityState.Quality.GOOD,
        onCollapse = {},
        onOpenCallDetails = {},
    )
}

@PreviewMultipleThemes
@Composable
fun PreviewOngoingCallTopBarWithPoorQuality() = WireTheme {
    OngoingCallTopBar(
        conversationName = "Default",
        isCbrEnabled = true,
        protocolInfo = null,
        mlsVerificationStatus = null,
        proteusVerificationStatus = null,
        callQuality = CallQualityState.Quality.POOR,
        onCollapse = {},
        onOpenCallDetails = {},
    )
}

fun buildPreviewParticipantsList(count: Int = 10) = buildList {
    repeat(count) { index ->
        add(
            UICallParticipant(
                id = QualifiedID("id_$index", ""),
                clientId = "client_id_$index",
                isSelfUser = false,
                name = "Participant $index",
                isSpeaking = index % 3 == 1,
                isMuted = index % 3 == 2,
                hasEstablishedAudio = index % 3 != 2,
                isCameraOn = false,
                isSharingScreen = false,
                avatar = null,
                membership = Membership.Admin,
                accentId = -1
            )
        )
    }
}.toPersistentList()

private const val IN_CALL_REACTIONS_PANEL_ANIMATION_DURATION_MILLIS = 200
