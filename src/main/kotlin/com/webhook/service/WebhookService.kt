package com.webhook.service

import com.webhook.domain.EventStatus
import com.webhook.domain.WebhookEvent
import com.webhook.domain.WebhookPayload
import com.webhook.domain.WebhookResponse
import com.webhook.repository.EventRepository
import io.ktor.http.*
import kotlinx.serialization.json.Json

/**
 * Webhook 수신의 전체 흐름을 조율하는 서비스:
 * 1) 서명 검증 → 2) Idempotency 체크 → 3) 이벤트 저장 → 4) 동기 처리
 */
class WebhookService(
    private val signatureService: SignatureService,
    private val eventRepository: EventRepository,
    private val eventProcessorService: EventProcessorService,
    private val webhookSecret: String
) {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * @return Pair(HTTP 상태 코드, 응답 바디)
     */
    fun receive(eventId: String, signature: String, rawBody: String): Pair<HttpStatusCode, WebhookResponse> {

        // 1. 서명 검증
        if (!signatureService.verify(rawBody, signature, webhookSecret)) {
            return Pair(
                HttpStatusCode.Unauthorized,
                WebhookResponse("unauthorized", "서명 검증 실패")
            )
        }

        // 2. Idempotency 체크
        val existing = eventRepository.findById(eventId)
        if (existing != null) {
            return buildIdempotentResponse(existing)
        }

        // 3. 페이로드 파싱
        val payload = runCatching { json.decodeFromString<WebhookPayload>(rawBody) }
            .getOrElse {
                return Pair(
                    HttpStatusCode.BadRequest,
                    WebhookResponse("bad_request", "잘못된 페이로드: ${it.message}")
                )
            }

        // 4. 이벤트 저장 (RECEIVED)
        val now = System.currentTimeMillis()
        eventRepository.save(
            WebhookEvent(
                eventId = eventId,
                eventType = payload.eventType,
                accountKey = payload.accountKey,
                payload = rawBody,
                status = EventStatus.RECEIVED.name,
                createdAt = now
            )
        )

        // 5. 동기 처리 — 처리 실패해도 이벤트는 이미 저장됐으므로 200 반환
        runCatching {
            eventProcessorService.process(eventId, payload.eventType, payload.accountKey, rawBody)
        }

        return Pair(HttpStatusCode.OK, WebhookResponse("ok", "수신 완료", eventId))
    }

    private fun buildIdempotentResponse(existing: WebhookEvent): Pair<HttpStatusCode, WebhookResponse> =
        when (existing.status) {
            EventStatus.DONE.name ->
                Pair(HttpStatusCode.OK, WebhookResponse("already_processed", "이미 처리됨", existing.eventId))
            EventStatus.PROCESSING.name ->
                Pair(HttpStatusCode.OK, WebhookResponse("processing", "처리 중", existing.eventId))
            EventStatus.FAILED.name ->
                Pair(HttpStatusCode.OK, WebhookResponse("failed", "처리 실패: ${existing.errorMessage}", existing.eventId))
            else ->
                Pair(HttpStatusCode.OK, WebhookResponse("received", "수신됨", existing.eventId))
        }
}
