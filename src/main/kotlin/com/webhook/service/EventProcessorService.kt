package com.webhook.service

import com.webhook.domain.AccountStatus
import com.webhook.domain.EventStatus
import com.webhook.domain.WebhookPayload
import com.webhook.repository.AccountRepository
import com.webhook.repository.EventRepository
import kotlinx.serialization.json.Json

/**
 * 이벤트 타입에 따라 계정 상태를 갱신하는 비즈니스 로직 서비스.
 *
 * 처리 흐름: RECEIVED → PROCESSING → DONE | FAILED
 */
class EventProcessorService(
    private val accountRepository: AccountRepository,
    private val eventRepository: EventRepository
) {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * @throws IllegalArgumentException 처리 불가 이벤트이거나 필수 데이터 누락 시
     */
    fun process(eventId: String, eventType: String, accountKey: String, payload: String) {
        // 1. PROCESSING 상태로 전환
        eventRepository.updateStatus(eventId, EventStatus.PROCESSING)

        try {
            handleEvent(eventType, accountKey, payload)
            eventRepository.updateStatus(eventId, EventStatus.DONE)
        } catch (e: Exception) {
            eventRepository.updateStatus(eventId, EventStatus.FAILED, e.message)
            throw e
        }
    }

    private fun handleEvent(eventType: String, accountKey: String, payload: String) {
        when {
            eventType == "EMAIL_FORWARDING_CHANGED" -> {
                val wp = json.decodeFromString<WebhookPayload>(payload)
                val newEmail = wp.data["newEmail"]
                    ?: throw IllegalArgumentException("EMAIL_FORWARDING_CHANGED: 'newEmail' 필드가 없습니다")
                accountRepository.updateEmail(accountKey, newEmail)
            }

            eventType == "ACCOUNT_DELETED" -> {
                accountRepository.updateStatus(accountKey, AccountStatus.DELETED)
            }

            // {PREFIX}_ACCOUNT_DELETED 패턴: e.g. APPLE_ACCOUNT_DELETED → APPLE_DELETED
            eventType.endsWith("_ACCOUNT_DELETED") -> {
                val prefix = eventType.removeSuffix("_ACCOUNT_DELETED")
                val targetStatus = runCatching { AccountStatus.valueOf("${prefix}_DELETED") }
                    .getOrElse { AccountStatus.APPLE_DELETED }
                accountRepository.updateStatus(accountKey, targetStatus)
            }

            else -> throw IllegalArgumentException("알 수 없는 이벤트 타입: $eventType")
        }
    }
}
