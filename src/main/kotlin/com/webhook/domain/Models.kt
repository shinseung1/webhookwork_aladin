package com.webhook.domain

import kotlinx.serialization.Serializable

// ─── 상태 열거형 ─────────────────────────────────────────────────────────────

enum class EventStatus { RECEIVED, PROCESSING, DONE, FAILED }

enum class AccountStatus { ACTIVE, DELETED, APPLE_DELETED }

// ─── 도메인 엔티티 ───────────────────────────────────────────────────────────

@Serializable
data class Account(
    val accountKey: String,
    val email: String? = null,
    val status: String = AccountStatus.ACTIVE.name,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
data class WebhookEvent(
    val eventId: String,
    val eventType: String,
    val accountKey: String,
    val payload: String,
    val status: String = EventStatus.RECEIVED.name,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val processedAt: Long? = null
)

// ─── API 요청/응답 모델 ──────────────────────────────────────────────────────

/** Webhook POST body 구조 */
@Serializable
data class WebhookPayload(
    val eventType: String,
    val accountKey: String,
    val data: Map<String, String> = emptyMap()
)

/** Webhook 수신 응답 */
@Serializable
data class WebhookResponse(
    val status: String,
    val message: String,
    val eventId: String? = null
)

/** 공통 에러 응답 */
@Serializable
data class ErrorResponse(val error: String)
