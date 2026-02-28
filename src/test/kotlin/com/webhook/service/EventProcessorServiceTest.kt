package com.webhook.service

import com.webhook.domain.AccountStatus
import com.webhook.domain.EventStatus
import com.webhook.repository.AccountRepository
import com.webhook.repository.EventRepository
import io.mockk.*
import kotlin.test.*

/**
 * EventProcessorService 단위 테스트 (Repository Mock 사용)
 *
 * 필수 시나리오:
 *  - EMAIL_FORWARDING_CHANGED 처리
 *  - ACCOUNT_DELETED 처리
 *  - {APPLE}_ACCOUNT_DELETED 처리
 *  - 실패 케이스 FAILED 기록 및 error_message
 */
class EventProcessorServiceTest {

    private val accountRepo = mockk<AccountRepository>(relaxed = true)
    private val eventRepo = mockk<EventRepository>(relaxed = true)
    private val service = EventProcessorService(accountRepo, eventRepo)

    // ─── EMAIL_FORWARDING_CHANGED ────────────────────────────────────────────

    @Test
    fun `EMAIL_FORWARDING_CHANGED - 이메일이 갱신되고 DONE 상태가 되어야 한다`() {
        val payload = """{"eventType":"EMAIL_FORWARDING_CHANGED","accountKey":"user1","data":{"newEmail":"new@test.com"}}"""

        service.process("evt-001", "EMAIL_FORWARDING_CHANGED", "user1", payload)

        verify { accountRepo.updateEmail("user1", "new@test.com") }
        verify { eventRepo.updateStatus("evt-001", EventStatus.DONE, null) }
    }

    @Test
    fun `EMAIL_FORWARDING_CHANGED - newEmail 없으면 FAILED 처리`() {
        val payload = """{"eventType":"EMAIL_FORWARDING_CHANGED","accountKey":"user1","data":{}}"""

        assertFailsWith<IllegalArgumentException> {
            service.process("evt-002", "EMAIL_FORWARDING_CHANGED", "user1", payload)
        }

        verify { eventRepo.updateStatus("evt-002", EventStatus.FAILED, any()) }
        verify(exactly = 0) { accountRepo.updateEmail(any(), any()) }
    }

    // ─── ACCOUNT_DELETED ─────────────────────────────────────────────────────

    @Test
    fun `ACCOUNT_DELETED - 계정 상태가 DELETED로 변경되어야 한다`() {
        val payload = """{"eventType":"ACCOUNT_DELETED","accountKey":"user2","data":{}}"""

        service.process("evt-003", "ACCOUNT_DELETED", "user2", payload)

        verify { accountRepo.updateStatus("user2", AccountStatus.DELETED) }
        verify { eventRepo.updateStatus("evt-003", EventStatus.DONE, null) }
    }

    // ─── APPLE_ACCOUNT_DELETED ───────────────────────────────────────────────

    @Test
    fun `APPLE_ACCOUNT_DELETED - 계정 상태가 APPLE_DELETED로 변경되어야 한다`() {
        val payload = """{"eventType":"APPLE_ACCOUNT_DELETED","accountKey":"user3","data":{}}"""

        service.process("evt-004", "APPLE_ACCOUNT_DELETED", "user3", payload)

        verify { accountRepo.updateStatus("user3", AccountStatus.APPLE_DELETED) }
        verify { eventRepo.updateStatus("evt-004", EventStatus.DONE, null) }
    }

    // ─── 처리 상태 순서 ──────────────────────────────────────────────────────

    @Test
    fun `처리 중에는 PROCESSING을 먼저 설정 후 DONE으로 전환해야 한다`() {
        val payload = """{"eventType":"ACCOUNT_DELETED","accountKey":"user4","data":{}}"""

        service.process("evt-005", "ACCOUNT_DELETED", "user4", payload)

        verifyOrder {
            eventRepo.updateStatus("evt-005", EventStatus.PROCESSING)
            eventRepo.updateStatus("evt-005", EventStatus.DONE, null)
        }
    }

    @Test
    fun `실패 시에도 PROCESSING → FAILED 순서여야 한다`() {
        val payload = """{"eventType":"UNKNOWN","accountKey":"user5","data":{}}"""

        runCatching { service.process("evt-006", "UNKNOWN", "user5", payload) }

        verifyOrder {
            eventRepo.updateStatus("evt-006", EventStatus.PROCESSING)
            eventRepo.updateStatus("evt-006", EventStatus.FAILED, any())
        }
    }

    // ─── 알 수 없는 이벤트 타입 ──────────────────────────────────────────────

    @Test
    fun `알 수 없는 이벤트 타입은 FAILED + error_message를 저장해야 한다`() {
        val payload = """{"eventType":"UNKNOWN_EVENT","accountKey":"user6","data":{}}"""

        val ex = assertFailsWith<IllegalArgumentException> {
            service.process("evt-007", "UNKNOWN_EVENT", "user6", payload)
        }

        assertTrue(ex.message!!.contains("UNKNOWN_EVENT"))
        verify { eventRepo.updateStatus("evt-007", EventStatus.FAILED, any()) }
    }

    // ─── 추가: 다양한 PREFIX_ACCOUNT_DELETED 패턴 ───────────────────────────

    @Test
    fun `GOOGLE_ACCOUNT_DELETED - APPLE_DELETED(폴백) 상태로 변경`() {
        val payload = """{"eventType":"GOOGLE_ACCOUNT_DELETED","accountKey":"user7","data":{}}"""

        service.process("evt-008", "GOOGLE_ACCOUNT_DELETED", "user7", payload)

        // AccountStatus에 GOOGLE_DELETED가 없으므로 APPLE_DELETED(기본값)로 설정
        verify { accountRepo.updateStatus("user7", AccountStatus.APPLE_DELETED) }
        verify { eventRepo.updateStatus("evt-008", EventStatus.DONE, null) }
    }

    @Test
    fun `잘못된 JSON payload는 FAILED 처리`() {
        assertFailsWith<Exception> {
            service.process("evt-009", "EMAIL_FORWARDING_CHANGED", "user8", "not json at all")
        }

        verify { eventRepo.updateStatus("evt-009", EventStatus.FAILED, any()) }
    }
}
