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

package com.wire.kalium.logic.feature.call.usecase

import com.wire.kalium.logic.data.call.NovaCallDecline
import com.wire.kalium.logic.data.call.RejectClaim
import com.wire.kalium.logic.data.conversation.ClientId
import com.wire.kalium.logic.data.user.UserId
import kotlin.time.Instant
import dev.mokkery.matcher.any
import com.wire.kalium.logic.data.call.CallRepository
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.feature.call.CallManager
import com.wire.kalium.logic.test_util.TestKaliumDispatcher
import dev.mokkery.MockMode
import dev.mokkery.answering.returns
import dev.mokkery.verify.VerifyMode
import dev.mokkery.everySuspend
import dev.mokkery.verifySuspend
import dev.mokkery.mock
import kotlinx.coroutines.test.runTest
import kotlin.test.BeforeTest
import kotlin.test.Test

class RejectCallUseCaseTest {

        private val callManager = mock<CallManager>(mode = MockMode.autoUnit)

        private val callRepository = mock<CallRepository>(mode = MockMode.autoUnit)

    private lateinit var rejectCallUseCase: RejectCallUseCase

    @BeforeTest
    fun setup() {
        rejectCallUseCase = RejectCallUseCase(lazy { callManager }, callRepository, TestKaliumDispatcher)
    }

    @Test
    fun givenCallingParams_whenRunningUseCase_thenInvokeRejectCallOnce() = runTest(TestKaliumDispatcher.main) {
        val conversationId = ConversationId("someone", "wire.com")

        everySuspend {
            callManager.rejectCall(conversationId)
        } returns (Unit)

        everySuspend {
            callRepository.updateCallStatusById(conversationId, CallStatus.REJECTED)
        } returns (Unit)
        everySuspend { callRepository.claimRingingCallForReject(conversationId) } returns RejectClaim(claimed = false, offer = null)

        rejectCallUseCase.invoke(conversationId)

        verifySuspend(VerifyMode.exactly(1)) {
            callManager.rejectCall(conversationId)
        }

        verifySuspend(VerifyMode.exactly(1)) {
            callRepository.updateCallStatusById(conversationId, CallStatus.REJECTED)
        }
        verifySuspend(VerifyMode.not) { callManager.sendNovaDecline(any(), any()) }
    }

    @Test
    fun givenCallStillRinging_whenRejecting_thenTellTheCallerTheClaimedOfferAfterAvsOnce() = runTest(TestKaliumDispatcher.main) {
        val conversationId = ConversationId("someone", "wire.com")
        val offer = NovaCallDecline.IncomingOffer(UserId("caller", "wire.com"), ClientId("caller-client"), "caller-session", Instant.fromEpochSeconds(1))
        everySuspend { callRepository.claimRingingCallForReject(conversationId) } returns RejectClaim(claimed = true, offer = offer)

        rejectCallUseCase.invoke(conversationId)

        verifySuspend(VerifyMode.order) {
            callRepository.claimRingingCallForReject(conversationId)
            callManager.rejectCall(conversationId)
            callManager.sendNovaDecline(conversationId, offer)
        }
        verifySuspend(VerifyMode.not) { callRepository.updateCallStatusById(any(), any()) }
    }

    @Test
    fun givenRingingGroupOrUnknownOffer_whenRejecting_thenRejectWithoutNovaSignal() = runTest(TestKaliumDispatcher.main) {
        val conversationId = ConversationId("someone", "wire.com")
        everySuspend { callRepository.claimRingingCallForReject(conversationId) } returns RejectClaim(claimed = true, offer = null)

        rejectCallUseCase.invoke(conversationId)

        verifySuspend(VerifyMode.exactly(1)) { callManager.rejectCall(conversationId) }
        verifySuspend(VerifyMode.not) { callManager.sendNovaDecline(any(), any()) }
    }
}
