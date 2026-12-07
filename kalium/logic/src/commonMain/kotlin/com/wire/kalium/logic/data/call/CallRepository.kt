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

package com.wire.kalium.logic.data.call

import co.touchlab.stately.collections.ConcurrentMutableMap
import com.wire.kalium.common.error.CoreFailure
import com.wire.kalium.common.error.wrapApiRequest
import com.wire.kalium.common.error.wrapMLSRequest
import com.wire.kalium.common.error.wrapStorageRequest
import com.wire.kalium.common.functional.Either
import com.wire.kalium.common.functional.flatMap
import com.wire.kalium.common.functional.fold
import com.wire.kalium.common.functional.getOrElse
import com.wire.kalium.common.functional.getOrNull
import com.wire.kalium.common.functional.map
import com.wire.kalium.common.functional.onFailure
import com.wire.kalium.common.functional.onSuccess
import com.wire.kalium.common.functional.right
import com.wire.kalium.common.logger.callingLogger
import com.wire.kalium.common.logger.logStructuredJson
import com.wire.kalium.cryptography.CryptoTransactionContext
import com.wire.kalium.cryptography.MlsCoreCryptoContext
import com.wire.kalium.logger.KaliumLogLevel
import com.wire.kalium.logger.obfuscateDomain
import com.wire.kalium.logger.obfuscateId
import com.wire.kalium.logic.data.call.mapper.CallMapper
import com.wire.kalium.logic.data.client.CryptoTransactionProvider
import com.wire.kalium.logic.data.client.wrapInMLSContext
import com.wire.kalium.logic.data.conversation.ClientId
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.conversation.ConversationRepository
import com.wire.kalium.logic.data.conversation.EpochChangesObserver
import com.wire.kalium.logic.data.conversation.JoinSubconversationUseCase
import com.wire.kalium.logic.data.conversation.LeaveSubconversationUseCase
import com.wire.kalium.logic.data.conversation.MLSConversationRepository
import com.wire.kalium.logic.data.conversation.SubconversationRepository
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.FederatedIdMapper
import com.wire.kalium.logic.data.id.GroupID
import com.wire.kalium.logic.data.id.QualifiedClientID
import com.wire.kalium.logic.data.id.QualifiedID
import com.wire.kalium.logic.data.id.QualifiedIdMapper
import com.wire.kalium.logic.data.id.SubconversationId
import com.wire.kalium.logic.data.id.toCrypto
import com.wire.kalium.logic.data.id.toDao
import com.wire.kalium.logic.data.message.Message
import com.wire.kalium.logic.data.message.MessageContent
import com.wire.kalium.logic.data.message.PersistMessageUseCase
import com.wire.kalium.logic.data.notification.NotificationEventsManager
import com.wire.kalium.logic.data.message.PendingSubconversationProposals
import com.wire.kalium.logic.data.team.TeamRepository
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.data.user.UserRepository
import com.wire.kalium.logic.util.MutexProvider
import com.wire.kalium.network.api.base.authenticated.CallApi
import com.wire.kalium.network.api.base.authenticated.SFTApi
import com.wire.kalium.network.api.base.authenticated.ServerTimeApi
import com.wire.kalium.network.utils.isSuccessful
import com.wire.kalium.persistence.dao.call.CallDAO
import com.wire.kalium.persistence.dao.call.CallEntity
import com.wire.kalium.persistence.dao.conversation.ConversationEntity
import com.wire.kalium.persistence.dao.message.MessageDAO
import com.wire.kalium.persistence.dao.message.MessageEntity
import com.wire.kalium.util.DateTimeUtil
import com.wire.kalium.util.KaliumDispatcher
import com.wire.kalium.util.KaliumDispatcherImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flattenConcat
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.math.max
import kotlin.time.toDuration
import kotlin.uuid.Uuid

internal val CALL_SUBCONVERSATION_ID = SubconversationId("conference")

/** How many replaced call attempts the Nova end screen can still read by id. */
private const val NOVA_REPLACED_ATTEMPTS = 8

@Suppress("TooManyFunctions")
internal interface CallRepository {
    suspend fun getCallConfigResponse(limit: Int?): Either<CoreFailure, String>
    suspend fun connectToSFT(url: String, data: String): Either<CoreFailure, ByteArray>
    fun getCallMetadata(conversationId: ConversationId): CallMetadata?

    /**
     * Nova end screen: the metadata of exactly the attempt [attemptId] in [conversationId], also after a newer attempt
     * replaced it (a few replaced attempts are kept in memory); null if unknown.
     */
    fun getCallMetadataForAttempt(conversationId: ConversationId, attemptId: String): CallMetadata?

    /** The call metadata of [conversationId] as it changes (null while there is none). */
    fun observeCallMetadata(conversationId: ConversationId): Flow<CallMetadata?>

    /** Returns whether this atomic snapshot confirms the requested hand state for the participation. */
    fun updateHand(
        conversationId: ConversationId,
        identity: CallHandIdentity,
        isRaised: Boolean,
        date: Instant,
        messageId: String,
        generation: String? = null
    ): Boolean

    fun callsFlow(): Flow<List<Call>>
    fun incomingCallsFlow(): Flow<List<Call>>
    fun outgoingCallsFlow(): Flow<List<Call>>
    fun ongoingCallsFlow(): Flow<List<Call>>
    fun joinableCallsFlow(): Flow<List<Call>>
    fun joinableCallsByConversationIdFlow(): Flow<Map<ConversationId, Call>>
    fun establishedCallsFlow(): Flow<List<Call>>
    fun activeCallsFlow(): Flow<List<Call>>
    suspend fun establishedCallConversationId(): ConversationId?
    fun observeLastActiveCallByConversationId(conversationId: ConversationId): Flow<Call?>

    @Suppress("LongParameterList")
    suspend fun createCall(
        conversationId: ConversationId,
        type: ConversationTypeForCall,
        status: CallStatus,
        callerId: UserId,
        isMuted: Boolean,
        isCameraOn: Boolean,
        isCbrEnabled: Boolean
    )

    suspend fun updateCallStatusById(conversationId: ConversationId, status: CallStatus)

    /**
     * Callee side of the Nova decline. Under the call's lock (the one every status change and createCall take):
     * if the call is still INCOMING, moves it to REJECTED and takes the offer to answer, but only for a 1:1 call
     * from that offer's caller. [RejectClaim.claimed] is false if the call was no longer ringing.
     */
    suspend fun claimRingingCallForReject(conversationId: ConversationId): RejectClaim

    /**
     * Caller side of the Nova decline. Under the call's lock: only if the own 1:1 call is still STARTED and
     * [sessid] is its current offer, records the decline, moves the call to CLOSED and runs [endNatively] while
     * still holding the lock, so neither an answer nor a new attempt can come in between. Returns whether it did.
     */
    suspend fun endOwnRingingCallForNovaDecline(conversationId: ConversationId, sessid: String, endNatively: suspend () -> Unit): Boolean
    suspend fun updateIsAnsweredElsewhere(conversationId: ConversationId)

    /**
     * Nova end screen: records why the current attempt in [conversationId] ended, before its status is written.
     * The first cause wins; [local] marks an end by this client and is never cleared for this attempt;
     * [missed] is Wire's own missed-call decision for this close (the same one that stores the missed-call entry).
     */
    fun markNovaCallEnd(conversationId: ConversationId, cause: NovaCallEndCause, local: Boolean, missed: Boolean)
    fun updateIsMutedById(conversationId: ConversationId, isMuted: Boolean)
    suspend fun updateIsCbrEnabled(isCbrEnabled: Boolean)
    fun updateIsCameraOnById(conversationId: ConversationId, isCameraOn: Boolean)
    suspend fun updateCallParticipants(conversationId: ConversationId, participants: List<ParticipantMinimized>)
    fun updateParticipantsActiveSpeaker(conversationId: ConversationId, activeSpeakers: Map<UserId, List<String>>)
    fun getLastClosedCallCreatedByConversationId(conversationId: ConversationId): Flow<String?>
    fun setStaleOpenCallsCleanupFinished()
    fun observeStaleOpenCallsCleanupFinished(): Flow<Boolean>
    suspend fun leaveStaleMlsConferenceIfNeeded(conversationId: ConversationId)
    suspend fun persistMissedCall(conversationId: ConversationId)

    /** True when this conversation already has a MISSED_CALL from [callerId] at [messageTime]. */
    suspend fun hasPersistedMissedCall(conversationId: ConversationId, callerId: UserId, messageTime: Instant): Boolean

    /**
     * Stores a missed-call system message for a caller known from AVS.
     * Does nothing when the same conversation, caller and instant are already stored, or when another own
     * client already answered or rejected exactly that call (see [noteCallHandledOnAnotherSelfClient]).
     */
    suspend fun persistMissedCall(conversationId: ConversationId, callerId: UserId, messageTime: Instant)

    /**
     * Remembers an incoming SETUP offer from [callerId] at [time], so a later own answer or reject on another
     * client can be tied to exactly this call. In-memory only; never suspends or touches the database.
     */
    fun noteIncomingCallSetup(conversationId: ConversationId, callerId: UserId, time: Instant)

    /** Offers remembered for the Nova decline signal; see [NovaCallDecline]. In-memory only. */
    val novaCallDecline: NovaCallDecline

    /**
     * Another own client answered or rejected the call ringing in [conversationId] at [time].
     * That call is then not stored as missed. If it was already stored by this process, exactly that one
     * message is deleted in the background. Never suspends and never waits for the database.
     */
    fun noteCallHandledOnAnotherSelfClient(conversationId: ConversationId, time: Instant)
    suspend fun joinMlsConference(
        conversationId: ConversationId,
        onJoined: suspend () -> Unit,
        onEpochChange: suspend (ConversationId, EpochInfo) -> Unit
    ): Either<CoreFailure, Unit>

    suspend fun leaveMlsConference(conversationId: ConversationId)
    suspend fun observeEpochInfo(conversationId: ConversationId): Either<CoreFailure, Flow<EpochInfo>>
    suspend fun advanceEpoch(conversationId: ConversationId)
    fun currentCallProtocol(conversationId: ConversationId): Conversation.ProtocolInfo?

    suspend fun updateRecentlyEndedCallMetadata(recentlyEndedCallMetadata: RecentlyEndedCallMetadata)
    suspend fun observeRecentlyEndedCallMetadata(): Flow<RecentlyEndedCallMetadata>
    suspend fun fetchServerTime(): Instant?
    fun updateCallQualityData(conversationId: ConversationId, callQualityData: CallQualityData)
    fun observeCallQualityData(conversationId: ConversationId): Flow<CallQualityData>
}

@Suppress("LongParameterList", "TooManyFunctions")
internal class CallDataSource(
    private val callApi: CallApi,
    private val sftApi: SFTApi,
    private val serverTimeApi: ServerTimeApi,
    private val qualifiedIdMapper: QualifiedIdMapper,
    private val persistMessage: PersistMessageUseCase,
    private val messageDAO: MessageDAO,
    private val callDAO: CallDAO,
    private val conversationRepository: ConversationRepository,
    private val mlsConversationRepository: MLSConversationRepository,
    private val epochChangesObserver: EpochChangesObserver,
    private val subconversationRepository: SubconversationRepository,
    private val userRepository: UserRepository,
    private val teamRepository: TeamRepository,
    private val joinSubconversation: JoinSubconversationUseCase,
    private val leaveSubconversation: LeaveSubconversationUseCase,
    private val subgroupProposals: PendingSubconversationProposals,
    private val transactionProvider: CryptoTransactionProvider,
    private val callMapper: CallMapper,
    private val federatedIdMapper: FederatedIdMapper,
    kaliumDispatchers: KaliumDispatcher = KaliumDispatcherImpl,
    initialCallMetadataProfile: CallMetadataProfile = CallMetadataProfile(), // For testing purposes
    private val notificationEventsManager: NotificationEventsManager,
    private val missedCallsHandledElsewhere: MissedCallsHandledElsewhere = MissedCallsHandledElsewhere(),
    override val novaCallDecline: NovaCallDecline = NovaCallDecline(),
) : CallRepository {

    private var _callMetadataProfile: MutableStateFlow<CallMetadataProfile> = MutableStateFlow(initialCallMetadataProfile)
    private var _callQualityDataProfile: MutableStateFlow<CallQualityDataProfile> = MutableStateFlow(CallQualityDataProfile())

    private val job = SupervisorJob() // TODO(calling): clear job method
    private val scope = CoroutineScope(job + kaliumDispatchers.io)
    private val callJobs = ConcurrentMutableMap<ConversationId, Job>()
    private val staleParticipantJobs = ConcurrentMutableMap<QualifiedClientID, Job>()
    private val _recentlyEndedCallFlow = MutableSharedFlow<RecentlyEndedCallMetadata>(
        extraBufferCapacity = 1
    )
    private val staleOpenCallsCleanupFinishedFlow = MutableStateFlow(false)

    override suspend fun updateRecentlyEndedCallMetadata(recentlyEndedCallMetadata: RecentlyEndedCallMetadata) {
        _recentlyEndedCallFlow.emit(recentlyEndedCallMetadata)
    }

    override suspend fun observeRecentlyEndedCallMetadata(): Flow<RecentlyEndedCallMetadata> {
        return _recentlyEndedCallFlow
    }

    override suspend fun getCallConfigResponse(limit: Int?): Either<CoreFailure, String> = wrapApiRequest {
        callApi.getCallConfig(limit = limit)
    }

    override suspend fun connectToSFT(url: String, data: String): Either<CoreFailure, ByteArray> = wrapApiRequest {
        sftApi.connectToSFT(url = url, data = data)
    }

    override fun getCallMetadata(conversationId: ConversationId): CallMetadata? = _callMetadataProfile[conversationId]

    /** Replaced attempts by (conversation, attempt id); bounded, in memory only. */
    private val novaReplacedAttempts = MutableStateFlow<Map<Pair<ConversationId, String>, CallMetadata>>(emptyMap())

    private fun keepReplacedNovaAttempt(conversationId: ConversationId, replaced: CallMetadata) {
        val attemptId = replaced.novaAttemptId ?: return
        novaReplacedAttempts.update { kept ->
            (kept - (conversationId to attemptId) + ((conversationId to attemptId) to replaced)).entries
                .toList().takeLast(NOVA_REPLACED_ATTEMPTS).associate { it.key to it.value }
        }
    }

    override fun getCallMetadataForAttempt(conversationId: ConversationId, attemptId: String): CallMetadata? =
        _callMetadataProfile[conversationId]?.takeIf { it.novaAttemptId == attemptId }
            ?: novaReplacedAttempts.value[conversationId to attemptId]

    override fun observeCallMetadata(conversationId: ConversationId): Flow<CallMetadata?> =
        _callMetadataProfile.map { it[conversationId] }.distinctUntilChanged()

    override fun updateHand(
        conversationId: ConversationId,
        identity: CallHandIdentity,
        isRaised: Boolean,
        date: Instant,
        messageId: String,
        generation: String?
    ): Boolean {
        val updated = _callMetadataProfile.update(conversationId) { metadata ->
            val hands = metadata.handState
            val matchesGeneration = generation == null || generation == hands?.generation
            if (hands == null || metadata.callStatus != CallStatus.ESTABLISHED || !matchesGeneration) {
                metadata
            } else {
                metadata.copy(handState = hands.receive(identity, isRaised, date, messageId))
            }
        }
        val hands = updated?.handState ?: return false
        val matchesGeneration = generation == null || generation == hands.generation
        val isParticipant = updated.callStatus == CallStatus.ESTABLISHED && hands.contains(identity)
        return matchesGeneration && isParticipant && (identity in hands.raised) == isRaised
    }

    override fun callsFlow(): Flow<List<Call>> = callMetadataProfileFlow()

    override fun incomingCallsFlow(): Flow<List<Call>> = callMetadataProfileFlow(CallStatus.INCOMING)
    override fun outgoingCallsFlow(): Flow<List<Call>> = callMetadataProfileFlow(CallStatus.STARTED)

    override fun ongoingCallsFlow(): Flow<List<Call>> = callMetadataProfileFlow(CallStatus.STILL_ONGOING)

    override fun joinableCallsFlow(): Flow<List<Call>> =
        joinableCallsByConversationIdFlow().map { it.values.toList() }

    override fun joinableCallsByConversationIdFlow(): Flow<Map<ConversationId, Call>> =
        callMetadataProfileMapFlow(CallStatus.INCOMING, CallStatus.STILL_ONGOING)

    override fun establishedCallsFlow(): Flow<List<Call>> = callMetadataProfileFlow(CallStatus.ANSWERED, CallStatus.ESTABLISHED)

    override fun activeCallsFlow(): Flow<List<Call>> = callMetadataProfileFlow(
        CallStatus.STARTED,
        CallStatus.INCOMING,
        CallStatus.ANSWERED,
        CallStatus.ESTABLISHED,
        CallStatus.STILL_ONGOING
    )

    private val activePersistedCallStatuses = listOf(
        CallEntity.Status.ESTABLISHED,
        CallEntity.Status.ANSWERED,
        CallEntity.Status.STILL_ONGOING
    )
    private val mutexProvider = MutexProvider<ConversationId>()

    // TODO This method needs to be simplified and optimized
    @Suppress("LongMethod", "NestedBlockDepth")
    override suspend fun createCall(
        conversationId: ConversationId,
        type: ConversationTypeForCall,
        status: CallStatus,
        callerId: UserId,
        isMuted: Boolean,
        isCameraOn: Boolean,
        isCbrEnabled: Boolean
    ) = mutexProvider.withLock(
        key = conversationId,
        onWaitingToUnlock = {
            callingLogger.w(
                "[CallRepository][createCall] -> Trying to create the same call again at the same time for conversation: $conversationId" +
                        " - suspending action to execute it sequentially"
            )
        }
    ) {
        // A new attempt: an offer or decline of the previous attempt must never match or describe it.
        novaCallDecline.onCallCreated(conversationId, isOwnOutgoing = status == CallStatus.STARTED)
        val conversation = conversationRepository.getConversationById(conversationId).fold(
            fnL = {
                callingLogger.w("[CallRepository][createCall] -> Conversation not found: ${conversationId.toLogString()}")
                return@withLock
            },
            fnR = { it }
        )

        val caller = userRepository.getKnownUser(callerId).first()
        val team = caller?.teamId?.let { teamId -> teamRepository.getTeam(teamId).first() }

        val callEntity = callMapper.toCallEntity(
            conversationId = conversationId,
            id = Uuid.random().toString(),
            type = type,
            status = status,
            conversationType = conversation.type,
            callerId = callerId
        )

        val metadata = CallMetadata(
            callerId = callerId,
            conversationName = conversation.name,
            conversationType = conversation.type,
            callerName = caller?.name,
            callerTeamName = team?.name,
            isMuted = isMuted,
            isCameraOn = isCameraOn,
            isCbrEnabled = isCbrEnabled,
            establishedTime = null,
            callStatus = status,
            callAnsweredElsewhere = false,
            protocol = conversation.protocol,
            activeSpeakers = mapOf(),
            novaAttemptId = callEntity.id,
        ).let { created ->
            // Nova end screen: an incoming attempt is linked to the caller's offer if it was noted already
            // (otherwise noteIncomingCallSetup links it when the offer is noted).
            val setup = if (status == CallStatus.INCOMING) {
                missedCallsHandledElsewhere.newestSetupFrom(conversationId, callerId, DateTimeUtil.currentInstant())
            } else {
                null
            }
            setup?.let { created.linkedToSetup(it) } ?: created
        }

        val isCallInCurrentSession = _callMetadataProfile.value.containsKey(conversationId)
        val lastCallStatus = callDAO.getCallStatusByConversationId(conversationId = callEntity.conversationId)

        val isOneOnOneCall = callEntity.conversationType == ConversationEntity.Type.ONE_ON_ONE
        val isGroupCall = callEntity.conversationType.isGroup

        val hasStalePersistedActiveCall = !isCallInCurrentSession && lastCallStatus in activePersistedCallStatuses
        val currentSessionLastCallStatus = if (hasStalePersistedActiveCall) null else lastCallStatus

        callingLogger.i(
            "[CallRepository][createCall] -> lastCallStatus: [$lastCallStatus] |" +
                    " ConversationId: [${conversationId.toLogString()}] " +
                    "| status: [$status] | isCallInCurrentSession: [$isCallInCurrentSession]"
        )
        if (hasStalePersistedActiveCall) {
            callingLogger.i("[CallRepository][createCall] -> Closing stale persisted active call")
            leaveStaleMlsConferenceIfNeeded(conversationId, type)
            updateCallStatusInDatabaseById(
                conversationId = conversationId,
                status = CallStatus.CLOSED
            )
        }

        val currentCallStatus = _callMetadataProfile.value[conversationId]?.callStatus
        if (shouldUpdateCallMetadataFromCreateCall(currentCallStatus, currentSessionLastCallStatus, activePersistedCallStatuses, status)) {
            _callMetadataProfile.update { callMetadataProfile ->
                // Nova end screen: the attempt being replaced stays readable by its id until a screen evaluated it.
                callMetadataProfile[conversationId]?.let { replaced -> keepReplacedNovaAttempt(conversationId, replaced) }
                callMetadataProfile.plus(conversationId = conversationId, metadata = metadata)
            }
        }

        if (status == CallStatus.INCOMING && !isCallInCurrentSession) {
            if ((currentSessionLastCallStatus !in activePersistedCallStatuses && isGroupCall) || isOneOnOneCall) {
                callingLogger.i(
                    "[CallRepository][createCall] -> Update.2 | lastCallStatus: [$currentSessionLastCallStatus] " +
                            "| isGroupCall: [$isGroupCall] | isOneOnOneCall: [$isOneOnOneCall]"
                )

                // Save into database
                wrapStorageRequest {
                    callDAO.insertCall(call = callEntity)
                }
            }
        } else {
            callingLogger.i(
                "[CallRepository][createCall] -> else | lastCallStatus: [$currentSessionLastCallStatus]" +
                        " | status: [$status]"
            )
            if (currentSessionLastCallStatus == callMapper.toCallEntityStatus(status)) {
                callingLogger.i("[CallRepository][createCall] -> Update Call with same status")
            } else if (currentSessionLastCallStatus !in activePersistedCallStatuses || (status == CallStatus.STARTED)) {
                callingLogger.i("[CallRepository][createCall] -> Insert Call")
                // Save into database
                wrapStorageRequest {
                    callDAO.insertCall(call = callEntity)
                }
            }
        }
    }

    private suspend fun leaveStaleMlsConferenceIfNeeded(conversationId: ConversationId, type: ConversationTypeForCall) {
        if (type == ConversationTypeForCall.ConferenceMls) {
            leaveMlsConference(conversationId)
        }
    }

    override suspend fun updateCallStatusById(
        conversationId: ConversationId,
        status: CallStatus
    ) = mutexProvider.withLock(conversationId) {

        val currentStatus = _callMetadataProfile.value[conversationId]?.callStatus

        if (currentStatus == CallStatus.CLOSED && status != CallStatus.CLOSED) {
            return@withLock
        }

        applyCallStatus(conversationId, status)
    }

    override suspend fun claimRingingCallForReject(conversationId: ConversationId): RejectClaim =
        mutexProvider.withLock(conversationId) {
            val call = _callMetadataProfile.value[conversationId]
            if (call?.callStatus != CallStatus.INCOMING) {
                callingLogger.i("[CallRepository] no decline signal: call status at decline is ${call?.callStatus}")
                return@withLock RejectClaim(claimed = false, offer = null)
            }
            applyCallStatus(conversationId, CallStatus.REJECTED)
            val ringingOffer = novaCallDecline.takeRingingOffer(conversationId)
            val offer = ringingOffer?.takeIf { call.conversationType == Conversation.Type.OneOnOne && it.callerId == call.callerId }
            if (ringingOffer != null && offer == null) {
                callingLogger.i(
                    "[CallRepository] no decline signal: oneOnOne=${call.conversationType == Conversation.Type.OneOnOne} " +
                        "sameCaller=${ringingOffer.callerId == call.callerId}"
                )
            }
            RejectClaim(claimed = true, offer = offer)
        }

    override suspend fun endOwnRingingCallForNovaDecline(
        conversationId: ConversationId,
        sessid: String,
        endNatively: suspend () -> Unit,
    ): Boolean = mutexProvider.withLock(conversationId) {
        val call = _callMetadataProfile.value[conversationId]
        // STARTED is only ever an own outgoing call that nobody answered yet.
        val isOwnRingingOneOnOne = call != null && call.callStatus == CallStatus.STARTED &&
                call.conversationType == Conversation.Type.OneOnOne &&
                // AVS may already have reported the answer while the ANSWERED coroutine has not run yet.
                !novaCallDecline.isNativelyAnswered(conversationId)
        if (!isOwnRingingOneOnOne || !novaCallDecline.consumeOwnOffer(conversationId, sessid)) return@withLock false
        // Nothing suspends between this last look at AVS's answer flag and the native end, so the remaining window
        // is the same one a manual hang-up has at the moment of an answer. The reason is recorded first, so no
        // close can treat the call as missed; the database write follows the native end.
        if (novaCallDecline.isNativelyAnswered(conversationId)) return@withLock false
        novaCallDecline.markDeclinedByCallee(conversationId)
        markNovaCallEnd(conversationId, NovaCallEndCause.DECLINED_BY_CALLEE, local = false, missed = false)
        endNatively()
        applyCallStatus(conversationId, CallStatus.CLOSED)
        // Still under the lock, so a new video attempt cannot have switched the camera on in between.
        updateIsCameraOnById(conversationId, false)
        true
    }

    private suspend fun applyCallStatus(conversationId: ConversationId, status: CallStatus) {
        updateCallStatusInDatabaseById(conversationId, status)

        _callMetadataProfile.update(conversationId) { metadata ->
            metadata.copy(
                callStatus = status,
                handState = metadata.handStateFor(status),
                establishedTime = when (status) {
                    CallStatus.ESTABLISHED -> DateTimeUtil.currentInstant()
                    else -> metadata.establishedTime
                },
                novaFirstEstablishedTime = metadata.novaFirstEstablishedTime
                    ?: DateTimeUtil.currentInstant().takeIf { status == CallStatus.ESTABLISHED },
            )
        }
    }

    private suspend fun updateCallStatusInDatabaseById(conversationId: ConversationId, status: CallStatus) {
        // Update Call in Database
        wrapStorageRequest {
            callDAO.updateLastCallStatusByConversationId(
                status = callMapper.toCallEntityStatus(callStatus = status),
                conversationId = callMapper.fromConversationIdToQualifiedIDEntity(
                    conversationId = conversationId
                )
            )
            callingLogger.i(
                "[CallRepository][UpdateCallStatusById] ->" +
                        " ConversationId: [${conversationId.value.obfuscateId()}" +
                        "@${conversationId.domain.obfuscateDomain()}]" +
                        " " + "| status: [$status]"
            )
        }
    }

    override suspend fun persistMissedCall(conversationId: ConversationId) {
        callingLogger.i(
            "[CallRepository] -> Persisting Missed Call for conversation : conversationId: " +
                    conversationId.toLogString()
        )
        val qualifiedIDEntity = callMapper.fromConversationIdToQualifiedIDEntity(conversationId = conversationId)
        callDAO.getCallerIdByConversationId(conversationId = qualifiedIDEntity)?.let { callerId ->
            val qualifiedUserId = qualifiedIdMapper.fromStringToQualifiedID(callerId)

            val message = Message.System(
                Uuid.random().toString(),
                MessageContent.MissedCall,
                conversationId,
                Clock.System.now(),
                qualifiedUserId,
                Message.Status.Sent,
                Message.Visibility.VISIBLE,
                expirationData = null,
            )
            persistMessage(message)
        } ?: callingLogger.i("[CallRepository] -> Unable to persist Missed Call due to missing Caller ID")
    }

    override suspend fun hasPersistedMissedCall(
        conversationId: ConversationId,
        callerId: UserId,
        messageTime: Instant,
    ): Boolean = messageDAO.hasMessageFromSenderAtTime(
        conversationId = conversationId.toDao(),
        senderUserId = callerId.toDao(),
        date = messageTime,
        contentType = MessageEntity.ContentType.MISSED_CALL,
    )

    override suspend fun persistMissedCall(
        conversationId: ConversationId,
        callerId: UserId,
        messageTime: Instant,
    ) = mutexProvider.withLock(conversationId) {
        val key = MissedCallsHandledElsewhere.CallKey(conversationId, callerId, messageTime.epochSeconds)
        if (!missedCallsHandledElsewhere.tryClaimForPersisting(key)) {
            callingLogger.i("[CallRepository] -> Call was answered or rejected on another own client, not missed")
            return@withLock
        }
        if (hasPersistedMissedCall(conversationId, callerId, messageTime)) {
            callingLogger.i("[CallRepository] -> Missed call already stored, skipping")
            missedCallsHandledElsewhere.onNotStored(key)
            return@withLock
        }
        callingLogger.i("[CallRepository] -> Persisting missed call reported by AVS")
        val message = missedCallMessage(Uuid.random().toString(), conversationId, callerId, messageTime)
        persistMessage(message).onSuccess {
            if (missedCallsHandledElsewhere.onPersisted(key, message.id)) {
                scope.launch { removeMissedCallHandledElsewhere(message) }
            }
        }.onFailure {
            missedCallsHandledElsewhere.onNotStored(key)
        }
        Unit
    }

    override fun noteIncomingCallSetup(conversationId: ConversationId, callerId: UserId, time: Instant) {
        missedCallsHandledElsewhere.onIncomingSetup(conversationId, callerId, time)
        // Nova end screen: link the ringing attempt of that caller to this (newer) offer, in either order of
        // "attempt created" and "SETUP noted"; a handled-elsewhere note that came first applies now.
        val key = MissedCallsHandledElsewhere.CallKey(conversationId, callerId, time.epochSeconds)
        _callMetadataProfile.update(conversationId) { metadata -> metadata.linkedToSetup(key) }
    }

    override fun noteCallHandledOnAnotherSelfClient(conversationId: ConversationId, time: Instant) {
        // Nova end screen: only the attempt linked to exactly the SETUP this signal belongs to is marked, checked in
        // the same atomic update; a newer attempt of the same caller keeps its own state.
        missedCallsHandledElsewhere.handledSetup(conversationId, time)?.let { key ->
            _callMetadataProfile.update(conversationId) { metadata ->
                if (metadata.callerId == key.callerId && metadata.novaSetupEpochSeconds == key.setupEpochSeconds) {
                    metadata.copy(novaHandledElsewhere = true)
                } else {
                    metadata
                }
            }
        }
        missedCallsHandledElsewhere.onHandledOnAnotherSelfClient(conversationId, time)?.let { stored ->
            val message = missedCallMessage(
                id = stored.messageId,
                conversationId = stored.key.conversationId,
                callerId = stored.key.callerId,
                messageTime = Instant.fromEpochSeconds(stored.key.setupEpochSeconds),
            )
            scope.launch { removeMissedCallHandledElsewhere(message) }
        }
    }

    /**
     * Links a ringing incoming attempt of [key]'s caller to that offer if it is newer than the linked one, and takes
     * over whether another own client already handled exactly that offer.
     */
    private fun CallMetadata.linkedToSetup(key: MissedCallsHandledElsewhere.CallKey): CallMetadata {
        val ringingFromCaller = callStatus == CallStatus.INCOMING && callerId == key.callerId
        val newer = novaSetupEpochSeconds.let { it == null || key.setupEpochSeconds > it }
        return if (ringingFromCaller && newer) {
            copy(novaSetupEpochSeconds = key.setupEpochSeconds, novaHandledElsewhere = missedCallsHandledElsewhere.isHandled(key))
        } else {
            this
        }
    }

    private fun missedCallMessage(id: String, conversationId: ConversationId, callerId: UserId, messageTime: Instant) =
        Message.System(
            id = id,
            content = MessageContent.MissedCall,
            conversationId = conversationId,
            date = messageTime,
            senderUserId = callerId,
            status = Message.Status.Sent,
            visibility = Message.Visibility.VISIBLE,
            expirationData = null,
        )

    /**
     * Deletes only the one MISSED_CALL message this process stored for that call, identified by its id, and
     * withdraws its notification like a received deletion does. Always runs in the repository scope, never in
     * the event batch or under a lock; failures are logged and ignored.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun removeMissedCallHandledElsewhere(message: Message.System) {
        try {
            messageDAO.deleteMessage(message.id, message.conversationId.toDao())
            callingLogger.i("[CallRepository] -> Removed missed call answered or rejected on another own client")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            callingLogger.w("[CallRepository] -> Could not remove missed call handled elsewhere: ${e.message}")
            return
        }
        try {
            notificationEventsManager.scheduleDeleteMessageNotification(message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            callingLogger.w("[CallRepository] -> Could not withdraw the missed call notification: ${e.message}")
        }
    }

    override fun markNovaCallEnd(conversationId: ConversationId, cause: NovaCallEndCause, local: Boolean, missed: Boolean) {
        _callMetadataProfile.update(conversationId) { metadata ->
            val first = metadata.novaEndCause == null
            metadata.copy(
                novaEndCause = if (first) cause else metadata.novaEndCause,
                novaEndedTime = if (first) DateTimeUtil.currentInstant() else metadata.novaEndedTime,
                novaLocalEnd = metadata.novaLocalEnd || local,
                novaStoredAsMissed = metadata.novaStoredAsMissed || missed,
            )
        }
    }

    override suspend fun updateIsAnsweredElsewhere(conversationId: ConversationId) {
        _callMetadataProfile.update(conversationId) { currentMetadata ->
            currentMetadata.copy(callAnsweredElsewhere = true)
        }
    }

    override fun updateIsMutedById(conversationId: ConversationId, isMuted: Boolean) {
        _callMetadataProfile.update(conversationId) { callMetadata ->
            callMetadata.copy(isMuted = isMuted)
        }
    }

    override suspend fun updateIsCbrEnabled(isCbrEnabled: Boolean) {
        val conversationId = establishedCallsFlow().first().firstOrNull()?.conversationId ?: return
        _callMetadataProfile.update(conversationId) { callMetadata ->
            callMetadata.copy(isCbrEnabled = isCbrEnabled)
        }
    }

    override fun updateIsCameraOnById(conversationId: ConversationId, isCameraOn: Boolean) {
        _callMetadataProfile.update(conversationId) { callMetadata ->
            callMetadata.copy(isCameraOn = isCameraOn)
        }
    }

    @Suppress("NestedBlockDepth")
    override suspend fun updateCallParticipants(conversationId: ConversationId, participants: List<ParticipantMinimized>) {
        _callMetadataProfile.update(conversationId) { callMetadata ->
            if (callMetadata.participants != participants) {
                callingLogger.i(
                    "updateCallParticipants() -" +
                            " conversationId: ${conversationId.toLogString()}" +
                            " with size of: ${participants.size}"
                )

                val currentParticipantIds = callMetadata.participants.map { it.userId }.toSet()
                val newParticipantIds = participants.map { it.userId }.toSet()
                val sharingScreenParticipantIds = participants.filter { it.isSharingScreen }
                    .map { participant -> participant.id }

                val updatedUsers = callMetadata.users.toMutableList()

                newParticipantIds.minus(currentParticipantIds).let { missedUserIds ->
                    if (missedUserIds.isNotEmpty())
                        updatedUsers.addAll(
                            userRepository.getUsersMinimizedByQualifiedIDs(missedUserIds.toList()).getOrElse { listOf() }
                        )
                }

                callMetadata.copy(
                    participants = participants,
                    handState = callMetadata.handState?.withParticipants(
                        participants.map { CallHandIdentity(it.userId, it.clientId) }.toSet(),
                        Clock.System.now()
                    ),
                    maxParticipants = max(callMetadata.maxParticipants, participants.size),
                    users = updatedUsers,
                    screenShareMetadata = updateScreenSharingMetadata(
                        metadata = callMetadata.screenShareMetadata,
                        usersCurrentlySharingScreen = sharingScreenParticipantIds
                    )
                )
            } else {
                callMetadata
            }
        }?.let { callMetadata ->
            if (callMetadata.protocol is Conversation.ProtocolInfo.MLS && callMetadata.conversationType is Conversation.Type.Group) {
                transactionProvider.transaction("removeStaleParticipantAfterTimeout") { transactionContext ->
                    participants.forEach { participant ->
                        if (participant.hasEstablishedAudio) {
                            clearStaleParticipantTimeout(participant)
                        } else {
                            removeStaleParticipantAfterTimeout(transactionContext, participant, conversationId)
                        }
                    }
                    Unit.right()
                }
            }
        }
    }

    /**
     * Manages call sharing metadata for analytical purposes by tracking the following:
     * - **Active Screen Shares**: Maintains a record of currently active screen shares with their start times (local to the device).
     * - **Completed Screen Share Duration**: Accumulates the total duration of screen shares that have already ended.
     * - **Unique Sharing Users**: Keeps a unique list of all users who have shared their screen during the call.
     *
     * To update the metadata, the following steps are performed:
     * 1. **Calculate Ended Screen Share Time**: Determine the total time for users who stopped sharing since the last update.
     * 2. **Update Active Shares**: Filter out inactive shares and add any new ones, associating them with the current start time.
     * 3. **Track Unique Users**: Append ids to current set in order to keep track of unique users.
     */
    private fun updateScreenSharingMetadata(
        metadata: CallScreenSharingMetadata,
        usersCurrentlySharingScreen: List<QualifiedID>
    ): CallScreenSharingMetadata {
        val now = DateTimeUtil.currentInstant()

        val alreadyEndedScreenSharesTimeInMillis = metadata.activeScreenShares
            .filterKeys { id -> id !in usersCurrentlySharingScreen }
            .values
            .sumOf { startTime -> DateTimeUtil.calculateMillisDifference(startTime, now) }

        val updatedShares = metadata.activeScreenShares
            .filterKeys { id -> id in usersCurrentlySharingScreen }
            .plus(
                usersCurrentlySharingScreen
                    .filterNot { id -> metadata.activeScreenShares.containsKey(id) }
                    .associateWith { now }
            )

        return metadata.copy(
            activeScreenShares = updatedShares,
            completedScreenShareDurationInMillis = metadata.completedScreenShareDurationInMillis + alreadyEndedScreenSharesTimeInMillis,
            uniqueSharingUsers = metadata.uniqueSharingUsers.plus(usersCurrentlySharingScreen.map { id -> id.toString() })
        )
    }

    private fun clearStaleParticipantTimeout(participant: ParticipantMinimized) {
        callingLogger.i("Clear stale participant timer")
        val qualifiedClient = QualifiedClientID(ClientId(participant.clientId), participant.id)
        staleParticipantJobs.remove(qualifiedClient)?.cancel()
    }

    private fun removeStaleParticipantAfterTimeout(
        transactionContext: CryptoTransactionContext,
        participant: ParticipantMinimized,
        conversationId: ConversationId
    ) {
        val qualifiedClient = QualifiedClientID(ClientId(participant.clientId), participant.id)
        if (staleParticipantJobs.containsKey(qualifiedClient)) {
            return
        }

        staleParticipantJobs[qualifiedClient] = scope.launch {
            callingLogger.i("Start stale participant timer")
            delay(STALE_PARTICIPANT_TIMEOUT)
            callingLogger.i("Removing stale participant")
            subconversationRepository.getSubconversationInfo(conversationId, CALL_SUBCONVERSATION_ID)?.let { groupId ->
                transactionContext.wrapInMLSContext { mlsContext ->
                    mlsConversationRepository.removeClientsFromMLSGroup(
                        mlsContext,
                        groupId,
                        listOf(qualifiedClient)
                    )
                }
            }
        }
    }

    override fun updateParticipantsActiveSpeaker(conversationId: ConversationId, activeSpeakers: Map<UserId, List<String>>) {
        _callMetadataProfile.update(conversationId) { callMetadata ->
            callingLogger.i(
                "updateActiveSpeakers() -" +
                        " conversationId: ${conversationId.value.obfuscateId()}" +
                        "@${conversationId.domain.obfuscateDomain()}" +
                        "with size of: ${activeSpeakers.size}"
            )

            callMetadata.copy(activeSpeakers = activeSpeakers)
        }
    }

    override fun getLastClosedCallCreatedByConversationId(conversationId: ConversationId): Flow<String?> =
        callDAO.getLastClosedCallByConversationId(
            conversationId = callMapper.fromConversationIdToQualifiedIDEntity(
                conversationId = conversationId
            )
        )

    override fun setStaleOpenCallsCleanupFinished() {
        staleOpenCallsCleanupFinishedFlow.value = true
        callingLogger.i("Stale open calls cleanup is done")
    }
    override fun observeStaleOpenCallsCleanupFinished(): Flow<Boolean> = staleOpenCallsCleanupFinishedFlow

    override suspend fun establishedCallConversationId(): ConversationId? =
        establishedCallsFlow()
            .first()
            .firstOrNull()
            ?.conversationId

    private fun callMetadataProfileFlow(vararg statuses: CallStatus): Flow<List<Call>> =
        callMetadataProfileMapFlow(*statuses)
            .map { it.values.toList() }
            .distinctUntilChanged()

    private fun callMetadataProfileMapFlow(vararg statuses: CallStatus): Flow<Map<ConversationId, Call>> =
        _callMetadataProfile.map { callMetadataProfile ->
            val statusFilter = statuses.toSet()
            callMetadataProfile
                .filterValues { metadata -> statusFilter.isEmpty() || metadata.callStatus in statusFilter }
                .mapValues { (conversationId, metadata) -> metadata.toCall(conversationId) }
        }.distinctUntilChanged()

    override suspend fun leaveStaleMlsConferenceIfNeeded(conversationId: ConversationId) {
        if (_callMetadataProfile.value.containsKey(conversationId)) {
            callingLogger.i(
                "[CallRepository][leaveStaleMlsConferenceIfNeeded] -> Skipping current session call for " +
                        conversationId.toLogString()
            )
            return
        }

        conversationRepository.getConversationProtocolInfo(conversationId)
            .onSuccess { protocolInfo ->
                if (protocolInfo is Conversation.ProtocolInfo.MLS) {
                    callingLogger.i(
                        "[CallRepository][leaveStaleMlsConferenceIfNeeded] -> Leaving stale MLS conference for " +
                                conversationId.toLogString()
                    )
                    leaveMlsConference(conversationId)
                }
            }
            .onFailure {
                callingLogger.w(
                    "[CallRepository][leaveStaleMlsConferenceIfNeeded] -> Could not get protocol for " +
                            conversationId.toLogString()
                )
            }
    }

    override suspend fun joinMlsConference(
        conversationId: ConversationId,
        onJoined: suspend () -> Unit,
        onEpochChange: suspend (ConversationId, EpochInfo) -> Unit
    ): Either<CoreFailure, Unit> {
        callingLogger.i(
            "Joining MLS conference for conversation = " +
                    conversationId.toLogString()
        )

        return joinSubconversation(conversationId, CALL_SUBCONVERSATION_ID).onSuccess {
            onJoined()
            callJobs[conversationId] = scope.launch {
                observeEpochInfo(conversationId).onSuccess {
                    it.collectLatest { epochInfo ->
                        callingLogger.logStructuredJson(
                            level = KaliumLogLevel.DEBUG,
                            leadingMessage = "[CallRepository] Received epoch change",
                            jsonStringKeyValues = mapOf(
                                "conversationId" to conversationId.toLogString(),
                                "epoch" to epochInfo.epoch.toString()
                            )
                        )
                        onEpochChange(conversationId, epochInfo)
                    }
                }
            }
        }
    }

    override suspend fun leaveMlsConference(conversationId: ConversationId) {
        callingLogger.i(
            "Leaving MLS conference for conversation = " +
                    conversationId.toLogString()
        )

        // Cancels flow observing epoch changes
        callJobs.remove(conversationId)?.cancel()

        // Cancel all jobs for removing stale participants
        staleParticipantJobs.block { map ->
            val jobsSnapshot = map.values.toList()
            jobsSnapshot.forEach { it.cancel() }
            map.clear()
        }

        transactionProvider.mlsTransaction("leaveSubconversation") { mlsContext ->
            leaveSubconversation(mlsContext, conversationId, CALL_SUBCONVERSATION_ID)
        }
            .onSuccess { pendingProposal ->
                // Acknowledge the marked token only after the outer native transaction commits.
                pendingProposal?.let {
                    // The durable leave intent lets the scheduler retry a failed SQL acknowledgement.
                    wrapStorageRequest { subgroupProposals.acknowledge(it) }
                }
                callingLogger.i("Successfully left MLS conference")
            }
            .onFailure {
                callingLogger.e("Failed to leave MLS conference: $it")
            }
    }

    private suspend fun createEpochInfo(
        mlsContext: MlsCoreCryptoContext,
        parentGroupID: GroupID,
        subconversationGroupID: GroupID
    ): Either<CoreFailure, EpochInfo> =
        wrapMLSRequest {
            val epoch = mlsContext.conversationEpoch(subconversationGroupID.toCrypto())
            val secret = mlsContext.deriveSecret(subconversationGroupID.toCrypto(), 32u)
            val conversationMembers = mlsContext.members(parentGroupID.toCrypto())
            val subconversationMembers = mlsContext.members(subconversationGroupID.toCrypto())
            val callClients = conversationMembers.map {
                CallClient(
                    federatedIdMapper.parseToFederatedId(UserId(it.userId.value, it.userId.domain)),
                    it.value,
                    subconversationMembers.contains(it)
                )
            }

            callingLogger.logStructuredJson(
                level = KaliumLogLevel.DEBUG,
                leadingMessage = "[CallRepository] Created epoch info",
                jsonStringKeyValues = mapOf(
                    "groupId" to parentGroupID.toLogString(),
                    "subConversationGroupID" to subconversationGroupID.toLogString(),
                    "epoch" to epoch
                )
            )

            val epochInfo = EpochInfo(
                epoch,
                CallClientList(callClients),
                secret
            )
            epochInfo
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun observeEpochInfo(conversationId: ConversationId): Either<CoreFailure, Flow<EpochInfo>> =
        conversationRepository.getConversationProtocolInfo(conversationId).flatMap { protocolInfo ->
            when (protocolInfo) {
                is Conversation.ProtocolInfo.MLS -> subconversationRepository.getSubconversationInfo(
                    conversationId,
                    CALL_SUBCONVERSATION_ID
                )?.let { subconversationGroupId ->
                    transactionProvider.mlsTransaction("createEpochInfo") { mlsContext ->
                        createEpochInfo(mlsContext, protocolInfo.groupId, subconversationGroupId)
                    }.map { initialEpochInfo ->
                        flowOf(
                            flowOf(initialEpochInfo),
                            epochChangesObserver.observe()
                                .filter { it.groupId == protocolInfo.groupId || it.groupId == subconversationGroupId }
                                .mapNotNull {
                                    transactionProvider.mlsTransaction { transactionContext ->
                                        createEpochInfo(transactionContext, protocolInfo.groupId, subconversationGroupId)
                                    }.getOrNull()
                                }
                        ).flattenConcat()
                    }
                } ?: Either.Left(CoreFailure.NotSupportedByProteus)

                is Conversation.ProtocolInfo.Proteus,
                is Conversation.ProtocolInfo.Mixed -> Either.Left(CoreFailure.NotSupportedByProteus)
            }
        }

    override suspend fun advanceEpoch(conversationId: ConversationId) {
        subconversationRepository.getSubconversationInfo(conversationId, CALL_SUBCONVERSATION_ID)?.let { groupId ->
            // Advance the epoch in the subconversation by updating the key material
            transactionProvider.mlsTransaction("advanceEpoch") {
                mlsConversationRepository.updateKeyingMaterial(it, groupId)
            }
                .onSuccess { callingLogger.e("[CallRepository] -> Generated new epoch") }
                .onFailure { callingLogger.e("[CallRepository] -> Failure generating new epoch: $it") }
        } ?: callingLogger.w("[CallRepository] -> Requested new epoch but there's no conference subconversation")
    }

    override fun currentCallProtocol(conversationId: ConversationId): Conversation.ProtocolInfo? =
        _callMetadataProfile[conversationId]?.protocol

    override suspend fun fetchServerTime(): Instant? {
        val result = serverTimeApi.getServerTime()
        return if (result.isSuccessful()) {
            Instant.parse(result.value.time)
        } else {
            null
        }
    }

    override fun observeLastActiveCallByConversationId(conversationId: ConversationId): Flow<Call?> =
        _callMetadataProfile.map { callMetadataProfile ->
            callMetadataProfile[conversationId]
                ?.takeIf { metadata ->
                    metadata.callStatus in listOf(
                        CallStatus.STARTED,
                        CallStatus.INCOMING,
                        CallStatus.ANSWERED,
                        CallStatus.ESTABLISHED,
                        CallStatus.STILL_ONGOING
                    )
                }
                ?.toCall(conversationId)
        }.distinctUntilChanged()

    override fun updateCallQualityData(conversationId: ConversationId, callQualityData: CallQualityData) =
        _callQualityDataProfile.update { it.plus(conversationId, callQualityData) }

    override fun observeCallQualityData(conversationId: ConversationId) =
        _callQualityDataProfile.mapNotNull { it[conversationId] }

    companion object {
        val STALE_PARTICIPANT_TIMEOUT = 190.toDuration(kotlin.time.DurationUnit.SECONDS)
    }
}

private operator fun MutableStateFlow<CallMetadataProfile>.get(conversationId: ConversationId) = value[conversationId]

private inline fun MutableStateFlow<CallMetadataProfile>.update(conversationId: ConversationId, function: (CallMetadata) -> CallMetadata) =
    updateAndGet {
        it[conversationId]?.let { currentMetadata -> it.plus(conversationId, function(currentMetadata)) } ?: it
    }[conversationId]

private fun CallMetadata.toCall(conversationId: ConversationId): Call = Call(
    conversationId = conversationId,
    status = callStatus,
    isMuted = isMuted,
    isCameraOn = isCameraOn,
    isCbrEnabled = isCbrEnabled,
    callerId = callerId,
    conversationName = conversationName,
    conversationType = conversationType,
    callerName = callerName,
    callerTeamName = callerTeamName,
    establishedTime = establishedTime,
    participants = getFullParticipants(),
    maxParticipants = maxParticipants,
    raisedHands = handState?.raised.orEmpty(),
    handRaiseGeneration = handState?.generation
)

private fun shouldUpdateCallMetadataFromCreateCall(
    currentCallStatus: CallStatus?,
    currentSessionLastCallStatus: CallEntity.Status?,
    activeCallStatus: List<CallEntity.Status>,
    status: CallStatus
): Boolean =
    currentCallStatus !in listOf(CallStatus.ANSWERED, CallStatus.ESTABLISHED) ||
            currentSessionLastCallStatus !in activeCallStatus ||
            status == CallStatus.STARTED

private fun CallMetadata.handStateFor(status: CallStatus): CallHandState? = when {
    status in setOf(
        CallStatus.CLOSED, CallStatus.CLOSED_INTERNALLY, CallStatus.STILL_ONGOING,
        CallStatus.MISSED, CallStatus.REJECTED
    ) -> null
    status == CallStatus.ESTABLISHED && conversationType is Conversation.Type.Group ->
        handState ?: CallHandState.start(
            Uuid.random().toString(), Clock.System.now(),
            participants.map { CallHandIdentity(it.userId, it.clientId) }.toSet()
        )
    else -> handState
}
