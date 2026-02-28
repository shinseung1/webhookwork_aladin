package com.webhook.integration

import com.webhook.configureApplication
import com.webhook.service.SignatureService
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.*

/**
 * 전체 HTTP API 통합 테스트 (실제 SQLite + Ktor TestHost 사용)
 *
 * 필수 시나리오 전체 커버:
 *  1. 서명 검증 성공/실패
 *  2. 동일 eventId 중복 처리 방지
 *  3. EMAIL_FORWARDING_CHANGED → 계정 이메일 갱신 확인
 *  4. ACCOUNT_DELETED → 상태 DELETED 확인
 *  5. 실패 케이스 FAILED + error_message 저장
 */
class WebhookIntegrationTest {

    private val secret = "integration_test_secret_key"
    private val signatureService = SignatureService()

    private lateinit var dbFile: File
    private lateinit var dbUrl: String

    @BeforeTest
    fun setUp() {
        dbFile = File.createTempFile("test_integration_", ".db")
        dbUrl = "jdbc:sqlite:${dbFile.absolutePath}"
    }

    @AfterTest
    fun tearDown() {
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    // ─── 서명 검증 ───────────────────────────────────────────────────────────

    @Test
    fun `유효한 서명으로 webhook 전송 시 200을 반환해야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        val payload = emailPayload("signed_user", "valid@test.com")
        val response = postWebhook("sig-evt-001", payload)

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("ok", response.jsonBody()["status"]?.str)
    }

    @Test
    fun `잘못된 서명으로 전송 시 401을 반환해야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        val response = client.post("/webhooks/account-changes") {
            header("X-Event-Id", "sig-evt-002")
            header("X-Signature", "sha256=badsignature000000000000000000000000000000000000000000000000000000")
            setBody(emailPayload("user", "a@b.com"))
            contentType(ContentType.Application.Json)
        }

        assertEquals(HttpStatusCode.Unauthorized, response.status)
    }

    @Test
    fun `X-Event-Id 헤더 누락 시 400을 반환해야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        val payload = emailPayload("user", "a@b.com")
        val response = client.post("/webhooks/account-changes") {
            header("X-Signature", sign(payload))
            setBody(payload)
            contentType(ContentType.Application.Json)
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `X-Signature 헤더 누락 시 400을 반환해야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        val response = client.post("/webhooks/account-changes") {
            header("X-Event-Id", "sig-evt-004")
            setBody(emailPayload("user", "a@b.com"))
            contentType(ContentType.Application.Json)
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    // ─── Idempotency ─────────────────────────────────────────────────────────

    @Test
    fun `동일 eventId 재전송 시 already_processed를 반환해야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        val payload = deletedPayload("dup_user")

        // 최초 전송
        postWebhook("idem-evt-001", payload)

        // 재전송
        val second = postWebhook("idem-evt-001", payload)

        assertEquals(HttpStatusCode.OK, second.status)
        assertEquals("already_processed", second.jsonBody()["status"]?.str)
    }

    @Test
    fun `동일 eventId 재전송 시 계정 처리는 한 번만 일어나야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        val payload = emailPayload("once_user", "first@test.com")
        postWebhook("idem-evt-002", payload)

        // 다른 이메일로 같은 eventId 재전송
        val payloadB = emailPayload("once_user", "second@test.com")
        postWebhook("idem-evt-002", payloadB)

        // 이메일은 최초 값으로 유지
        val account = client.get("/accounts/once_user").jsonBody()
        assertEquals("first@test.com", account["email"]?.str)
    }

    // ─── EMAIL_FORWARDING_CHANGED ────────────────────────────────────────────

    @Test
    fun `EMAIL_FORWARDING_CHANGED 처리 후 계정 이메일이 갱신되어야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        val payload = emailPayload("email_user", "updated@test.com")
        postWebhook("email-evt-001", payload)

        val account = client.get("/accounts/email_user").jsonBody()
        assertEquals("updated@test.com", account["email"]?.str)
        assertEquals("ACTIVE", account["status"]?.str)
    }

    @Test
    fun `EMAIL_FORWARDING_CHANGED 이후 이벤트 상태가 DONE이어야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        val payload = emailPayload("email_user2", "done@test.com")
        postWebhook("email-evt-002", payload)

        val event = client.get("/inbox/events/email-evt-002").jsonBody()
        assertEquals("DONE", event["status"]?.str)
        assertNotNull(event["processedAt"]?.jsonPrimitive?.longOrNull)
    }

    // ─── ACCOUNT_DELETED ─────────────────────────────────────────────────────

    @Test
    fun `ACCOUNT_DELETED 처리 후 계정 상태가 DELETED가 되어야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        postWebhook("del-evt-001", deletedPayload("deleted_user"))

        val account = client.get("/accounts/deleted_user").jsonBody()
        assertEquals("DELETED", account["status"]?.str)
    }

    @Test
    fun `ACCOUNT_DELETED 이후 이벤트 상태가 DONE이어야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        postWebhook("del-evt-002", deletedPayload("del_user2"))

        val event = client.get("/inbox/events/del-evt-002").jsonBody()
        assertEquals("DONE", event["status"]?.str)
    }

    // ─── APPLE_ACCOUNT_DELETED ───────────────────────────────────────────────

    @Test
    fun `APPLE_ACCOUNT_DELETED 처리 후 계정 상태가 APPLE_DELETED가 되어야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        val payload = appleDeletedPayload("apple_user")
        postWebhook("apple-evt-001", payload)

        val account = client.get("/accounts/apple_user").jsonBody()
        assertEquals("APPLE_DELETED", account["status"]?.str)
    }

    // ─── 실패 케이스 ─────────────────────────────────────────────────────────

    @Test
    fun `EMAIL_FORWARDING_CHANGED에 newEmail 없으면 이벤트가 FAILED로 기록되어야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        // newEmail 없는 payload
        val payload = """{"eventType":"EMAIL_FORWARDING_CHANGED","accountKey":"fail_user","data":{}}"""
        postWebhook("fail-evt-001", payload)

        val event = client.get("/inbox/events/fail-evt-001").jsonBody()
        assertEquals("FAILED", event["status"]?.str)
        assertNotNull(event["errorMessage"]?.jsonPrimitive?.contentOrNull,
            "FAILED 이벤트는 errorMessage를 포함해야 합니다")
    }

    @Test
    fun `알 수 없는 이벤트 타입이면 FAILED로 기록되어야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        val payload = """{"eventType":"TOTALLY_UNKNOWN","accountKey":"fail_user2","data":{}}"""
        postWebhook("fail-evt-002", payload)

        val event = client.get("/inbox/events/fail-evt-002").jsonBody()
        assertEquals("FAILED", event["status"]?.str)
        assertNotNull(event["errorMessage"]?.jsonPrimitive?.contentOrNull)
    }

    // ─── 계정 조회 ───────────────────────────────────────────────────────────

    @Test
    fun `존재하지 않는 계정 조회 시 404를 반환해야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        val response = client.get("/accounts/nobody")
        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    // ─── 이벤트 조회 ─────────────────────────────────────────────────────────

    @Test
    fun `존재하지 않는 eventId 조회 시 404를 반환해야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        val response = client.get("/inbox/events/no-such-event")
        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `이벤트 조회 시 eventId, eventType, accountKey 필드를 포함해야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        postWebhook("query-evt-001", deletedPayload("query_user"))

        val event = client.get("/inbox/events/query-evt-001").jsonBody()
        assertEquals("query-evt-001", event["eventId"]?.str)
        assertEquals("ACCOUNT_DELETED", event["eventType"]?.str)
        assertEquals("query_user", event["accountKey"]?.str)
    }

    // ─── 추가: 연속 이벤트 처리 ─────────────────────────────────────────────

    @Test
    fun `이메일 변경 후 계정 삭제 시 최종 상태가 DELETED여야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        postWebhook("seq-evt-001", emailPayload("seq_user", "seq@test.com"))
        postWebhook("seq-evt-002", deletedPayload("seq_user"))

        val account = client.get("/accounts/seq_user").jsonBody()
        assertEquals("DELETED", account["status"]?.str)
        assertEquals("seq@test.com", account["email"]?.str) // 이메일은 그대로 유지
    }

    @Test
    fun `POST inbox process 엔드포인트는 200을 반환해야 한다`() = testApplication {
        application { configureApplication(dbUrl, secret) }

        val response = client.post("/inbox/process")
        assertEquals(HttpStatusCode.OK, response.status)
    }

    // ─── helpers ─────────────────────────────────────────────────────────────

    private fun ApplicationTestBuilder.sign(payload: String) =
        signatureService.sign(payload, secret)

    private suspend fun ApplicationTestBuilder.postWebhook(
        eventId: String,
        payload: String
    ): HttpResponse = client.post("/webhooks/account-changes") {
        header("X-Event-Id", eventId)
        header("X-Signature", sign(payload))
        setBody(payload)
        contentType(ContentType.Application.Json)
    }

    private suspend fun HttpResponse.jsonBody(): JsonObject =
        Json.parseToJsonElement(bodyAsText()).jsonObject

    private val JsonElement.str: String? get() = jsonPrimitive.contentOrNull

    private fun emailPayload(accountKey: String, newEmail: String) =
        """{"eventType":"EMAIL_FORWARDING_CHANGED","accountKey":"$accountKey","data":{"newEmail":"$newEmail"}}"""

    private fun deletedPayload(accountKey: String) =
        """{"eventType":"ACCOUNT_DELETED","accountKey":"$accountKey","data":{}}"""

    private fun appleDeletedPayload(accountKey: String) =
        """{"eventType":"APPLE_ACCOUNT_DELETED","accountKey":"$accountKey","data":{}}"""
}
