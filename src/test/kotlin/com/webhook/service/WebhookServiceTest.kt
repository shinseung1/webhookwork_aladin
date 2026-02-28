package com.webhook.service

import com.webhook.domain.EventStatus
import com.webhook.domain.WebhookEvent
import com.webhook.repository.EventRepository
import io.ktor.http.*
import io.mockk.*
import kotlin.test.*

/**
 * WebhookService 단위 테스트 (Repository & Processor Mock 사용)
 *
 * 필수 시나리오:
 *  - 서명 검증 성공/실패
 *  - 중복 eventId 재전송 시 幂等性 응답
 *  - 처리 실패 시 이벤트 저장 보장
 */
class WebhookServiceTest {

    private val signatureService = SignatureService()
    private val eventRepo = mockk<EventRepository>(relaxed = true)
    private val processorService = mockk<EventProcessorService>(relaxed = true)
    private val secret = "unit_test_secret"
    private val service = WebhookService(signatureService, eventRepo, processorService, secret)

    private val validPayload =
        """{"eventType":"EMAIL_FORWARDING_CHANGED","accountKey":"user1","data":{"newEmail":"new@test.com"}}"""
    private val validSig get() = signatureService.sign(validPayload, secret)

    @BeforeTest
    fun setUp() {
        // 기본: 이벤트 없음(중복 아님)
        every { eventRepo.findById(any()) } returns null
    }

    // ─── 서명 검증 ───────────────────────────────────────────────────────────

    @Test
    fun `유효한 서명이면 200 OK를 반환하고 이벤트를 저장해야 한다`() {
        val (status, body) = service.receive("evt-001", validSig, validPayload)

        assertEquals(HttpStatusCode.OK, status)
        assertEquals("ok", body.status)
        assertEquals("evt-001", body.eventId)
        verify { eventRepo.save(any()) }
    }

    @Test
    fun `서명 검증 실패 시 401 Unauthorized를 반환해야 한다`() {
        val (status, body) = service.receive("evt-001", "sha256=invalidsignature", validPayload)

        assertEquals(HttpStatusCode.Unauthorized, status)
        assertEquals("unauthorized", body.status)
        verify(exactly = 0) { eventRepo.save(any()) }
    }

    @Test
    fun `서명 헤더가 빈 문자열이면 401을 반환해야 한다`() {
        val (status, _) = service.receive("evt-001", "", validPayload)
        assertEquals(HttpStatusCode.Unauthorized, status)
    }

    @Test
    fun `다른 secret으로 서명하면 401을 반환해야 한다`() {
        val wrongSig = signatureService.sign(validPayload, "other_secret")
        val (status, _) = service.receive("evt-001", wrongSig, validPayload)
        assertEquals(HttpStatusCode.Unauthorized, status)
    }

    // ─── Idempotency ─────────────────────────────────────────────────────────

    @Test
    fun `동일 eventId - DONE 상태이면 already_processed를 반환해야 한다`() {
        every { eventRepo.findById("evt-001") } returns makeEvent("evt-001", EventStatus.DONE)

        val (status, body) = service.receive("evt-001", validSig, validPayload)

        assertEquals(HttpStatusCode.OK, status)
        assertEquals("already_processed", body.status)
        verify(exactly = 0) { eventRepo.save(any()) }
        verify(exactly = 0) { processorService.process(any(), any(), any(), any()) }
    }

    @Test
    fun `동일 eventId - PROCESSING 상태이면 processing을 반환해야 한다`() {
        every { eventRepo.findById("evt-001") } returns makeEvent("evt-001", EventStatus.PROCESSING)

        val (_, body) = service.receive("evt-001", validSig, validPayload)

        assertEquals("processing", body.status)
        verify(exactly = 0) { eventRepo.save(any()) }
    }

    @Test
    fun `동일 eventId - FAILED 상태이면 failed를 반환해야 한다`() {
        every { eventRepo.findById("evt-001") } returns makeEvent("evt-001", EventStatus.FAILED, "처리 오류")

        val (_, body) = service.receive("evt-001", validSig, validPayload)

        assertEquals("failed", body.status)
        assertTrue(body.message.contains("처리 오류"))
    }

    @Test
    fun `동일 eventId - RECEIVED 상태이면 received를 반환해야 한다`() {
        every { eventRepo.findById("evt-001") } returns makeEvent("evt-001", EventStatus.RECEIVED)

        val (_, body) = service.receive("evt-001", validSig, validPayload)

        assertEquals("received", body.status)
    }

    // ─── 처리 실패 시에도 이벤트 저장 보장 ──────────────────────────────────

    @Test
    fun `처리가 실패해도 이벤트는 저장되고 200을 반환해야 한다`() {
        every { processorService.process(any(), any(), any(), any()) } throws RuntimeException("DB 장애")

        val (status, _) = service.receive("evt-001", validSig, validPayload)

        assertEquals(HttpStatusCode.OK, status)
        verify { eventRepo.save(any()) }
    }

    // ─── 잘못된 JSON ─────────────────────────────────────────────────────────

    @Test
    fun `JSON 형식이 아닌 payload는 400 Bad Request를 반환해야 한다`() {
        val badPayload = "not-json-at-all"
        val sig = signatureService.sign(badPayload, secret)

        val (status, body) = service.receive("evt-001", sig, badPayload)

        assertEquals(HttpStatusCode.BadRequest, status)
        assertEquals("bad_request", body.status)
        verify(exactly = 0) { eventRepo.save(any()) }
    }

    // ─── helpers ─────────────────────────────────────────────────────────────

    private fun makeEvent(
        eventId: String,
        status: EventStatus,
        errorMessage: String? = null
    ) = WebhookEvent(
        eventId = eventId,
        eventType = "EMAIL_FORWARDING_CHANGED",
        accountKey = "user1",
        payload = validPayload,
        status = status.name,
        errorMessage = errorMessage,
        createdAt = System.currentTimeMillis()
    )
}
