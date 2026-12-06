/*
 * Wire
 * Copyright (C) 2026 Wire Swiss GmbH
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
package com.wire.kalium.logic.sync.receiver.handler

import com.wire.kalium.common.functional.getOrNull
import com.wire.kalium.common.functional.right
import com.wire.kalium.logic.data.call.CallModerationAction
import com.wire.kalium.logic.data.call.CallModerationActionsRepository
import com.wire.kalium.logic.data.call.CallMetadata
import com.wire.kalium.logic.data.call.CallRepository
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.call.NovaCallDecline
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.conversation.ClientId
import com.wire.kalium.logic.data.conversation.ConversationRepository
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.CurrentClientIdProvider
import com.wire.kalium.logic.data.message.Message
import com.wire.kalium.logic.data.message.MessageContent
import com.wire.kalium.logic.data.message.decodeCallingValue
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.call.CallManager
import com.wire.kalium.logic.feature.call.ShouldRemoteMuteChecker
import com.wire.kalium.logic.feature.call.usecase.EndCallUseCase
import com.wire.kalium.logic.feature.call.usecase.MuteCallUseCase
import com.wire.kalium.logic.framework.TestCall
import com.wire.kalium.logic.framework.TestClient
import com.wire.kalium.logic.framework.TestUser
import dev.mokkery.MockMode
import dev.mokkery.answering.returns
import dev.mokkery.answering.throws
import dev.mokkery.every
import dev.mokkery.everySuspend
import dev.mokkery.matcher.any
import dev.mokkery.mock
import dev.mokkery.verify
import dev.mokkery.verify.VerifyMode
import dev.mokkery.verifySuspend
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.test.Test

class CallingMessageHandlerTest {

    @Test
    fun givenMalformedCallingJson_whenHandling_thenSkipItAndHandleTheFollowingMessage() = runTest {
        val (arrangement, handler) = Arrangement().arrange()
        handler.handle(CALLING_MESSAGE, CALLING_CONTENT.copy(value = "{"))
        verifySuspend(VerifyMode.not) {
            arrangement.callManager.onCallingMessageReceived(any(), any())
            arrangement.muteCallUseCase.invoke(any(), any())
        }

        handler.handle(CALLING_MESSAGE, CALLING_CONTENT)
        verifySuspend(VerifyMode.exactly(1)) {
            arrangement.callManager.onCallingMessageReceived(CALLING_MESSAGE, CALLING_CONTENT)
        }
    }

    @Test
    fun givenCallingMessage_whenHandling_thenHandleInCallManager_andDoNotCallMute() = runTest {
        // given
        val content = CALLING_CONTENT
        val message = CALLING_MESSAGE.copy(content = content)
        val (arrangement, callingMessageHandler) = Arrangement().arrange()
        // when
        callingMessageHandler.handle(message, content)
        // then
        verifySuspend(VerifyMode.exactly(1)) {
            arrangement.callManager.onCallingMessageReceived(message, content)
        }
        verifySuspend(VerifyMode.exactly(0)) {
            arrangement.muteCallUseCase.invoke(message.conversationId, any())
        }
    }

    @Test
    fun givenCallingMessage_whenHandling_andShouldRemoteMuteReturnsTrue_thenCallMute_butDoNotPassMessageToCallManager() = runTest {
        // given
        val content = REMOTE_MUTE_CONTENT
        val message = CALLING_MESSAGE.copy(content = content)
        val (arrangement, callingMessageHandler) = Arrangement()
            .withShouldRemoteMuteCheckerReturning(true)
            .arrange()
        // when
        callingMessageHandler.handle(message, content)
        // then
        verifySuspend(VerifyMode.exactly(1)) {
            arrangement.muteCallUseCase.invoke(message.conversationId, true)
            arrangement.callModerationActionsRepository.addAction(
                message.conversationId, CallModerationAction(message.id, message.senderUserId, CallModerationAction.Type.MUTED)
            )
        }
        verifySuspend(VerifyMode.exactly(0)) {
            arrangement.callManager.onCallingMessageReceived(message, content)
        }
    }

    @Test
    fun givenCallingMessage_whenHandling_andShouldRemoteMuteReturnsFalse_thenDoNotCallMute_andDoNotPassMessageToCallManager() = runTest {
        // given
        val content = REMOTE_MUTE_CONTENT
        val message = CALLING_MESSAGE.copy(content = content)
        val (arrangement, callingMessageHandler) = Arrangement()
            .withShouldRemoteMuteCheckerReturning(false)
            .arrange()
        // when
        callingMessageHandler.handle(message, content)
        // then
        verifySuspend(VerifyMode.exactly(0)) {
            arrangement.muteCallUseCase.invoke(message.conversationId, true)
        }
        verifySuspend(VerifyMode.exactly(0)) {
            arrangement.callManager.onCallingMessageReceived(message, content)
        }
    }

    @Test
    fun givenSelfRemoteMuteWithTargetConversation_whenHandling_thenContentConversationIsUsed() = runTest {
        val targetConversationId = ConversationId("target-conversation", "wire.com")
        val content = REMOTE_MUTE_CONTENT.copy(conversationId = targetConversationId)
        val message = CALLING_MESSAGE.copy(content = content, isSelfMessage = true)
        val (arrangement, callingMessageHandler) = Arrangement()
            .withShouldRemoteMuteCheckerReturning(true)
            .arrange()

        callingMessageHandler.handle(message, content)

        verifySuspend(VerifyMode.exactly(1)) {
            arrangement.muteCallUseCase.invoke(targetConversationId, true)
            arrangement.callModerationActionsRepository.addAction(
                targetConversationId,
                CallModerationAction(message.id, message.senderUserId, CallModerationAction.Type.MUTED)
            )
        }
    }

    @Test
    fun givenSelfRemoteMuteWithoutTargetConversation_whenHandling_thenMessageConversationIsUsed() = runTest {
        val content = REMOTE_MUTE_CONTENT.copy(conversationId = null)
        val message = CALLING_MESSAGE.copy(content = content, isSelfMessage = true)
        val (arrangement, callingMessageHandler) = Arrangement()
            .withShouldRemoteMuteCheckerReturning(true)
            .arrange()

        callingMessageHandler.handle(message, content)

        verifySuspend(VerifyMode.exactly(1)) {
            arrangement.muteCallUseCase.invoke(message.conversationId, true)
        }
    }

    @Test
    fun givenIncomingSetupFromCaller_whenHandling_thenForwardToAvsAndRememberTheSetup() = runTest {
        val content = callingContent(SETUP_OFFER)
        val message = CALLER_MESSAGE.copy(content = content)
        val (arrangement, handler) = Arrangement().arrange()

        handler.handle(message, content)

        verifySuspend(VerifyMode.exactly(1)) { arrangement.callManager.onCallingMessageReceived(message, content) }
        verify(VerifyMode.exactly(1)) {
            arrangement.callRepository.noteIncomingCallSetup(TestCall.CONVERSATION_ID, TestUser.OTHER_USER_ID, message.date)
        }
        verify(VerifyMode.not) { arrangement.callRepository.noteCallHandledOnAnotherSelfClient(any(), any()) }
    }

    @Test
    fun givenAnswerFromAnotherOwnClient_whenHandling_thenMarkTheCallAsHandledElsewhere() = runTest {
        val content = callingContent(SETUP_ANSWER)
        val message = OWN_OTHER_CLIENT_MESSAGE.copy(content = content)
        val (arrangement, handler) = Arrangement().arrange()

        handler.handle(message, content)

        verifySuspend(VerifyMode.exactly(1)) { arrangement.callManager.onCallingMessageReceived(message, content) }
        verify(VerifyMode.exactly(1)) {
            arrangement.callRepository.noteCallHandledOnAnotherSelfClient(TestCall.CONVERSATION_ID, message.date)
        }
        verify(VerifyMode.not) { arrangement.callRepository.noteIncomingCallSetup(any(), any(), any()) }
    }

    @Test
    fun givenRejectFromAnotherOwnClientInSelfConversation_whenHandling_thenMarkTheTargetCallAsHandledElsewhere() = runTest {
        val target = ConversationId("one-to-one", "wire.com")
        val content = callingContent(REJECT).copy(conversationId = target)
        val message = OWN_OTHER_CLIENT_MESSAGE.copy(content = content, isSelfMessage = true)
        val (arrangement, handler) = Arrangement().arrange()

        handler.handle(message, content)

        verifySuspend(VerifyMode.exactly(1)) { arrangement.callManager.onCallingMessageReceived(message, content) }
        verify(VerifyMode.exactly(1)) {
            arrangement.callRepository.noteCallHandledOnAnotherSelfClient(target, message.date)
        }
    }

    @Test
    fun givenRejectOrAnswerFromThisSameClient_whenHandling_thenItDoesNotCount() = runTest {
        val (arrangement, handler) = Arrangement().arrange()
        listOf(REJECT, SETUP_ANSWER).forEach { value ->
            val content = callingContent(value)
            handler.handle(OWN_OTHER_CLIENT_MESSAGE.copy(content = content, senderClientId = TestClient.CLIENT_ID), content)
        }

        verifySuspend(VerifyMode.exactly(2)) { arrangement.callManager.onCallingMessageReceived(any(), any()) }
        verify(VerifyMode.not) { arrangement.callRepository.noteCallHandledOnAnotherSelfClient(any(), any()) }
    }

    @Test
    fun givenRejectOrAnswerFromAnotherUser_whenHandling_thenItDoesNotCount() = runTest {
        val (arrangement, handler) = Arrangement().arrange()
        listOf(REJECT, SETUP_ANSWER).forEach { value ->
            val content = callingContent(value)
            handler.handle(CALLER_MESSAGE.copy(content = content, senderClientId = OTHER_OWN_CLIENT), content)
        }

        verifySuspend(VerifyMode.exactly(2)) { arrangement.callManager.onCallingMessageReceived(any(), any()) }
        verify(VerifyMode.not) {
            arrangement.callRepository.noteCallHandledOnAnotherSelfClient(any(), any())
            arrangement.callRepository.noteIncomingCallSetup(any(), any(), any())
        }
    }

    @Test
    fun givenOwnOutgoingSetupOffer_whenHandling_thenItIsNeitherAnIncomingSetupNorAnAnswer() = runTest {
        val content = callingContent(SETUP_OFFER)
        val (arrangement, handler) = Arrangement().arrange()

        handler.handle(OWN_OTHER_CLIENT_MESSAGE.copy(content = content), content)

        verify(VerifyMode.not) {
            arrangement.callRepository.noteCallHandledOnAnotherSelfClient(any(), any())
            arrangement.callRepository.noteIncomingCallSetup(any(), any(), any())
        }
    }

    @Test
    fun givenRespNullMissingOrUnexpected_whenHandling_thenStillForwardToAvsAndNeverCountAsAnswer() = runTest {
        val (arrangement, handler) = Arrangement().arrange()
        val values = listOf(
            """{"version":"3.0","type":"SETUP","resp":null,"sessid":"s"}""",
            """{"version":"3.0","type":"SETUP","sessid":"s"}""",
            """{"version":"3.0","type":"SETUP","resp":"yes","sessid":"s"}""",
            """{"version":"3.0","type":"SETUP","resp":{"nested":true},"sessid":"s"}""",
        )
        values.forEach { value ->
            val content = callingContent(value)
            handler.handle(OWN_OTHER_CLIENT_MESSAGE.copy(content = content), content)
        }
        values.forEach { value ->
            val content = callingContent(value)
            handler.handle(CALLER_MESSAGE.copy(content = content), content)
        }

        verifySuspend(VerifyMode.exactly(values.size * 2)) { arrangement.callManager.onCallingMessageReceived(any(), any()) }
        verify(VerifyMode.not) { arrangement.callRepository.noteCallHandledOnAnotherSelfClient(any(), any()) }
        verify(VerifyMode.exactly(values.size)) {
            arrangement.callRepository.noteIncomingCallSetup(TestCall.CONVERSATION_ID, TestUser.OTHER_USER_ID, any())
        }
    }

    @Test
    fun givenRespNullOrMissing_whenDecodingCallingValue_thenDecodingSucceeds() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        listOf(
            """{"type":"SETUP","resp":null}""",
            """{"type":"SETUP"}""",
            """{"type":"SETUP","resp":"yes"}""",
        ).forEach { value ->
            val decoded = callingContent(value).decodeCallingValue(json)
            kotlin.test.assertEquals("SETUP", decoded.getOrNull()?.type, value)
        }
    }

    @Test
    fun givenRealisticSessionIds_whenTheAnswerCarriesTheAnsweringClientsOwnSession_thenItStillCounts() = runTest {
        // AVS: the caller's SETUP carries the caller's session, the answer the answering client's own one.
        val offer = callingContent("""{"version":"3.0","type":"SETUP","resp":false,"sessid":"caller-session"}""")
        val answer = callingContent("""{"version":"3.0","type":"SETUP","resp":true,"sessid":"answering-client-session"}""")
        val offerMessage = CALLER_MESSAGE.copy(content = offer)
        val answerMessage = OWN_OTHER_CLIENT_MESSAGE.copy(content = answer)
        val (arrangement, handler) = Arrangement().arrange()

        handler.handle(offerMessage, offer)
        handler.handle(answerMessage, answer)

        verifySuspend(VerifyMode.exactly(2)) { arrangement.callManager.onCallingMessageReceived(any(), any()) }
        verify(VerifyMode.exactly(1)) {
            arrangement.callRepository.noteIncomingCallSetup(TestCall.CONVERSATION_ID, TestUser.OTHER_USER_ID, offerMessage.date)
            arrangement.callRepository.noteCallHandledOnAnotherSelfClient(TestCall.CONVERSATION_ID, answerMessage.date)
        }
    }

    @Test
    fun givenRememberingFails_whenHandling_thenAvsStillGetsThisAndTheNextMessage() = runTest {
        val (arrangement, handler) = Arrangement().arrange()
        every { arrangement.callRepository.noteIncomingCallSetup(any(), any(), any()) } throws IllegalStateException("boom")
        every { arrangement.callRepository.noteCallHandledOnAnotherSelfClient(any(), any()) } throws IllegalStateException("boom")
        val offer = callingContent(SETUP_OFFER)
        val answer = callingContent(SETUP_ANSWER)

        handler.handle(CALLER_MESSAGE.copy(content = offer), offer)
        handler.handle(OWN_OTHER_CLIENT_MESSAGE.copy(content = answer), answer)

        verifySuspend(VerifyMode.exactly(2)) { arrangement.callManager.onCallingMessageReceived(any(), any()) }
    }

    @Test
    fun givenClientIdLookupFails_whenHandlingAnOwnAnswer_thenAvsStillGetsItAndNothingIsSuppressed() = runTest {
        val (arrangement, handler) = Arrangement().arrange()
        everySuspend { arrangement.currentClientIdProvider() } throws IllegalStateException("no client")
        val answer = callingContent(SETUP_ANSWER)

        handler.handle(OWN_OTHER_CLIENT_MESSAGE.copy(content = answer), answer)

        verifySuspend(VerifyMode.exactly(1)) { arrangement.callManager.onCallingMessageReceived(any(), any()) }
        verify(VerifyMode.not) { arrangement.callRepository.noteCallHandledOnAnotherSelfClient(any(), any()) }
    }

    @Test
    fun givenIncomingOfferFromCaller_whenHandling_thenRememberItForANovaDecline() = runTest {
        val content = callingContent(SETUP_OFFER)
        val (arrangement, handler) = Arrangement().arrange()

        val message = CALLER_MESSAGE.copy(content = content)
        handler.handle(message, content)

        assertEquals(
            NovaCallDecline.IncomingOffer(TestUser.OTHER_USER_ID, TestClient.CLIENT_ID, "caller-session", message.date),
            arrangement.novaCallDecline.takeIncomingOffer(TestCall.CONVERSATION_ID)
        )
    }

    @Test
    fun givenOwnOrAnswerSetup_whenHandling_thenNoOfferIsRememberedForANovaDecline() = runTest {
        val (arrangement, handler) = Arrangement().arrange()

        callingContent(SETUP_ANSWER).let { handler.handle(CALLER_MESSAGE.copy(content = it), it) }
        callingContent(SETUP_OFFER).let { handler.handle(OWN_OTHER_CLIENT_MESSAGE.copy(content = it), it) }

        assertNull(arrangement.novaCallDecline.takeIncomingOffer(TestCall.CONVERSATION_ID))
    }

    @Test
    fun givenValidNovaDecline_whenOwnOneOnOneCallRings_thenEndItExactlyOnceAndNeverPassItToAvs() = runTest {
        val (arrangement, handler) = Arrangement().withCall(ringingOwnCall()).withMembers(TestUser.SELF.id, TestUser.OTHER_USER_ID)
            .withClaim(true).arrange()
        arrangement.novaCallDecline.onOwnOffer(TestCall.CONVERSATION_ID, "caller-session")
        val content = callingContent(NOVA_REJECT_V1)

        handler.handle(CALLER_MESSAGE.copy(content = content), content)
        handler.handle(CALLER_MESSAGE.copy(content = content), content) // duplicate or replay
        arrangement.novaCallDecline.onOwnOffer(TestCall.CONVERSATION_ID, "caller-session") // AVS re-sends the same offer
        handler.handle(CALLER_MESSAGE.copy(content = content), content)

        verifySuspend(VerifyMode.exactly(1)) {
            arrangement.callRepository.claimCallStatus(TestCall.CONVERSATION_ID, CallStatus.STARTED, CallStatus.CLOSED)
        }
        verifySuspend(VerifyMode.exactly(1)) { arrangement.endCall(TestCall.CONVERSATION_ID) }
        verifySuspend(VerifyMode.not) { arrangement.callManager.onCallingMessageReceived(any(), any()) }
        assertEquals(setOf(TestCall.CONVERSATION_ID), arrangement.novaCallDecline.declinedByCallee.value)
    }

    @Test
    fun givenAnswerWinsTheCallLockFirst_whenNovaDeclineArrives_thenTheCallKeepsRunning() = runTest {
        // The answer took the per-call lock first (STARTED -> ANSWERED), so the claim fails.
        val (arrangement, handler) = Arrangement().withCall(ringingOwnCall()).withMembers(TestUser.SELF.id, TestUser.OTHER_USER_ID)
            .withClaim(false).arrange()
        arrangement.novaCallDecline.onOwnOffer(TestCall.CONVERSATION_ID, "caller-session")
        val content = callingContent(NOVA_REJECT_V1)

        handler.handle(CALLER_MESSAGE.copy(content = content), content)

        verifySuspend(VerifyMode.not) { arrangement.endCall(any()) }
        assertTrue(arrangement.novaCallDecline.declinedByCallee.value.isEmpty())
    }

    @Test
    fun givenNovaDeclineThatDoesNotQualify_whenHandling_thenIgnoreItAndKeepTheOffer() = runTest {
        val cases = listOf(
            "other attempt" to Triple(ringingOwnCall(), NOVA_REJECT_V1.replace("caller-session", "older-session"), CALLER_MESSAGE),
            "incoming, not own" to Triple(
                ringingOwnCall().copy(callStatus = CallStatus.INCOMING, callerId = TestUser.OTHER_USER_ID), NOVA_REJECT_V1, CALLER_MESSAGE
            ),
            "group" to Triple(ringingOwnCall().copy(conversationType = Conversation.Type.Group.Regular), NOVA_REJECT_V1, CALLER_MESSAGE),
            "no call" to Triple(null, NOVA_REJECT_V1, CALLER_MESSAGE),
            "newer version" to Triple(ringingOwnCall(), NOVA_REJECT_V1.replace("\"nova_v\":1", "\"nova_v\":2"), CALLER_MESSAGE),
            "version as text" to Triple(ringingOwnCall(), NOVA_REJECT_V1.replace("\"nova_v\":1", "\"nova_v\":\"x\""), CALLER_MESSAGE),
            "from own client" to Triple(ringingOwnCall(), NOVA_REJECT_V1, OWN_OTHER_CLIENT_MESSAGE),
            "third user" to Triple(ringingOwnCall(), NOVA_REJECT_V1, CALLER_MESSAGE.copy(senderUserId = THIRD_USER)),
        )
        cases.forEach { (name, case) ->
            val (call, payload, message) = case
            val (arrangement, handler) = Arrangement().withCall(call).withMembers(TestUser.SELF.id, TestUser.OTHER_USER_ID)
                .withClaim(true).arrange()
            arrangement.novaCallDecline.onOwnOffer(TestCall.CONVERSATION_ID, "caller-session")
            val content = callingContent(payload)

            handler.handle(message.copy(content = content), content)

            verifySuspend(VerifyMode.not) { arrangement.endCall(any()) }
            verifySuspend(VerifyMode.not) { arrangement.callManager.onCallingMessageReceived(any(), any()) }
            assertTrue(arrangement.novaCallDecline.consumeOwnOffer(TestCall.CONVERSATION_ID, "caller-session"), name)
        }
    }

    private fun ringingOwnCall() = TestCall.oneOnOneCallMetadata().copy(callStatus = CallStatus.STARTED, callerId = TestUser.SELF.id)

    private inner class Arrangement {

        val currentClientIdProvider: CurrentClientIdProvider = mock(MockMode.autoUnit)
        val callManager: CallManager = mock(MockMode.autoUnit)
        val conversationRepository: ConversationRepository = mock(MockMode.autoUnit)
        val callModerationActionsRepository: CallModerationActionsRepository = mock(MockMode.autoUnit)
        val muteCallUseCase: MuteCallUseCase = mock(MockMode.autoUnit)
        val shouldRemoteMuteChecker: ShouldRemoteMuteChecker = mock(MockMode.autoUnit)
        val callRepository: CallRepository = mock(MockMode.autoUnit)
        val endCall: EndCallUseCase = mock(MockMode.autoUnit)
        val novaCallDecline = NovaCallDecline()

        fun withCall(call: CallMetadata?) = apply {
            every { callRepository.getCallMetadata(any()) } returns call
        }

        fun withClaim(result: Boolean) = apply {
            everySuspend { callRepository.claimCallStatus(any(), any(), any()) } returns result
        }

        fun withMembers(vararg members: UserId) = apply {
            everySuspend { conversationRepository.getConversationMembers(any()) } returns members.toList().right()
        }

        fun withShouldRemoteMuteCheckerReturning(shouldRemoteMute: Boolean) = apply {
            everySuspend {
                shouldRemoteMuteChecker.check(any(), any(), any(), any())
            } returns shouldRemoteMute
        }

        fun withCurrentClientIdProviderReturning(clientId: ClientId) = apply {
            everySuspend {
                currentClientIdProvider()
            } returns clientId.right()
        }

        fun withIsConversationMemberAdminReturning(isAdmin: Boolean) = apply {
            everySuspend {
                conversationRepository.isConversationMemberAdmin(any(), any())
            } returns isAdmin.right()
        }

        init {
            withCurrentClientIdProviderReturning(TestClient.CLIENT_ID)
            withIsConversationMemberAdminReturning(false)
            every { callRepository.novaCallDecline } returns novaCallDecline
        }

        fun arrange() = this to CallingMessageHandlerImpl(
            selfUserId = TestUser.SELF.id,
            currentClientIdProvider = currentClientIdProvider,
            callManager = lazy { callManager },
            conversationRepository = conversationRepository,
            callModerationActionsRepository = callModerationActionsRepository,
            muteCall = muteCallUseCase,
            callRepository = callRepository,
            endCall = endCall,
            shouldRemoteMuteChecker = shouldRemoteMuteChecker,
        )
    }

    companion object {
        // Realistic econn ids: answer and REJECT carry the answering client's own session, not the caller's.
        const val SETUP_OFFER = """{"version":"3.0","type":"SETUP","resp":false,"sessid":"caller-session"}"""
        const val SETUP_ANSWER = """{"version":"3.0","type":"SETUP","resp":true,"sessid":"answering-client-session"}"""
        /** Identical to nova-reject-v1-beispiel.json, which iOS tests against too. */
        const val NOVA_REJECT_V1 = """{"type":"NOVA_REJECT","nova_v":1,"sessid":"caller-session"}"""
        val THIRD_USER = TestUser.USER_ID.copy(value = "thirdValue")
        const val REJECT = """{"version":"3.0","type":"REJECT","resp":false,"sessid":"answering-client-session"}"""
        val OTHER_OWN_CLIENT = ClientId("other-own-client")

        fun callingContent(value: String) = MessageContent.Calling(value = value, conversationId = null)

        val CALLING_CONTENT = MessageContent.Calling(
            value = """{"type":"TYPE","conversationId":"${TestCall.CONVERSATION_ID}"}""",
            conversationId = null
        )
        val REMOTE_MUTE_CONTENT = MessageContent.Calling(
            value = """{"type":"REMOTEMUTE","conversationId":"${TestCall.CONVERSATION_ID}"}""",
            conversationId = null
        )
        val CALLING_MESSAGE = Message.Signaling(
            id = "message-id",
            content = CALLING_CONTENT,
            conversationId = TestCall.CONVERSATION_ID,
            date = Clock.System.now(),
            senderUserId = TestUser.USER_ID,
            senderClientId = TestClient.CLIENT_ID,
            status = Message.Status.Read(0),
            isSelfMessage = false,
            expirationData = null,
        )
        /** TestUser.USER_ID is the self user, so the caller must be another user. */
        val CALLER_MESSAGE = CALLING_MESSAGE.copy(senderUserId = TestUser.OTHER_USER_ID)
        val OWN_OTHER_CLIENT_MESSAGE = CALLING_MESSAGE.copy(
            senderUserId = TestUser.SELF.id,
            senderClientId = OTHER_OWN_CLIENT,
        )
    }
}
