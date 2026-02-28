package com.webhook.repository

import com.webhook.database.DatabaseConfig
import com.webhook.domain.EventStatus
import com.webhook.domain.WebhookEvent
import java.io.File
import kotlin.test.*

/**
 * EventRepository 통합 테스트 (실제 SQLite 파일 사용)
 *
 * 필수 시나리오:
 *  - 이벤트 저장 및 조회
 *  - 중복 eventId UNIQUE 제약 (Idempotency DB 레벨)
 *  - 상태 전환 및 error_message 저장
 */
class EventRepositoryTest {

    private lateinit var db: DatabaseConfig
    private lateinit var dbFile: File
    private lateinit var repo: EventRepository

    @BeforeTest
    fun setUp() {
        dbFile = File.createTempFile("test_event_", ".db")
        db = DatabaseConfig("jdbc:sqlite:${dbFile.absolutePath}")
        repo = EventRepository(db)
    }

    @AfterTest
    fun tearDown() {
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    // ─── findById ────────────────────────────────────────────────────────────

    @Test
    fun `존재하지 않는 eventId는 null을 반환해야 한다`() {
        assertNull(repo.findById("nonexistent-event"))
    }

    @Test
    fun `저장된 이벤트를 eventId로 조회할 수 있어야 한다`() {
        val event = makeEvent("evt-001", EventStatus.RECEIVED)
        repo.save(event)

        val found = repo.findById("evt-001")
        assertNotNull(found)
        assertEquals("evt-001", found.eventId)
        assertEquals("EMAIL_FORWARDING_CHANGED", found.eventType)
        assertEquals("test_account", found.accountKey)
        assertEquals(EventStatus.RECEIVED.name, found.status)
    }

    // ─── save ────────────────────────────────────────────────────────────────

    @Test
    fun `동일한 eventId로 두 번 저장하면 예외가 발생해야 한다 (DB Idempotency)`() {
        val event = makeEvent("evt-dup", EventStatus.RECEIVED)
        repo.save(event)

        assertFailsWith<Exception> { repo.save(event) }
    }

    @Test
    fun `errorMessage 없이 저장하면 null로 조회되어야 한다`() {
        repo.save(makeEvent("evt-002", EventStatus.RECEIVED))

        assertNull(repo.findById("evt-002")?.errorMessage)
    }

    @Test
    fun `processedAt 없이 저장하면 null로 조회되어야 한다`() {
        repo.save(makeEvent("evt-003", EventStatus.RECEIVED))

        assertNull(repo.findById("evt-003")?.processedAt)
    }

    // ─── updateStatus ────────────────────────────────────────────────────────

    @Test
    fun `PROCESSING으로 상태를 갱신할 수 있어야 한다`() {
        repo.save(makeEvent("evt-004", EventStatus.RECEIVED))
        repo.updateStatus("evt-004", EventStatus.PROCESSING)

        assertEquals(EventStatus.PROCESSING.name, repo.findById("evt-004")?.status)
    }

    @Test
    fun `DONE 상태로 갱신하면 processedAt이 설정되어야 한다`() {
        repo.save(makeEvent("evt-005", EventStatus.RECEIVED))
        repo.updateStatus("evt-005", EventStatus.DONE)

        val found = repo.findById("evt-005")!!
        assertEquals(EventStatus.DONE.name, found.status)
        assertNotNull(found.processedAt)
        assertTrue(found.processedAt!! > 0)
    }

    @Test
    fun `FAILED 상태와 error_message가 함께 저장되어야 한다`() {
        repo.save(makeEvent("evt-006", EventStatus.RECEIVED))
        repo.updateStatus("evt-006", EventStatus.FAILED, "처리 중 오류 발생")

        val found = repo.findById("evt-006")!!
        assertEquals(EventStatus.FAILED.name, found.status)
        assertEquals("처리 중 오류 발생", found.errorMessage)
        assertNotNull(found.processedAt)
    }

    @Test
    fun `PROCESSING 상태에서는 processedAt이 null이어야 한다`() {
        repo.save(makeEvent("evt-007", EventStatus.RECEIVED))
        repo.updateStatus("evt-007", EventStatus.PROCESSING)

        assertNull(repo.findById("evt-007")?.processedAt)
    }

    // ─── 상태 전환 흐름 ──────────────────────────────────────────────────────

    @Test
    fun `RECEIVED → PROCESSING → DONE 전환이 순서대로 동작해야 한다`() {
        repo.save(makeEvent("evt-008", EventStatus.RECEIVED))

        repo.updateStatus("evt-008", EventStatus.PROCESSING)
        assertEquals(EventStatus.PROCESSING.name, repo.findById("evt-008")?.status)

        repo.updateStatus("evt-008", EventStatus.DONE)
        assertEquals(EventStatus.DONE.name, repo.findById("evt-008")?.status)
    }

    @Test
    fun `RECEIVED → PROCESSING → FAILED 전환이 동작해야 한다`() {
        repo.save(makeEvent("evt-009", EventStatus.RECEIVED))
        repo.updateStatus("evt-009", EventStatus.PROCESSING)
        repo.updateStatus("evt-009", EventStatus.FAILED, "타임아웃")

        val found = repo.findById("evt-009")!!
        assertEquals(EventStatus.FAILED.name, found.status)
        assertEquals("타임아웃", found.errorMessage)
    }

    // ─── helpers ─────────────────────────────────────────────────────────────

    private fun makeEvent(eventId: String, status: EventStatus) = WebhookEvent(
        eventId = eventId,
        eventType = "EMAIL_FORWARDING_CHANGED",
        accountKey = "test_account",
        payload = """{"eventType":"EMAIL_FORWARDING_CHANGED","accountKey":"test_account","data":{"newEmail":"t@test.com"}}""",
        status = status.name,
        createdAt = System.currentTimeMillis()
    )
}
