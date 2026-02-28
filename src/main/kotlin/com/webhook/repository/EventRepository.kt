package com.webhook.repository

import com.webhook.database.DatabaseConfig
import com.webhook.domain.EventStatus
import com.webhook.domain.WebhookEvent
import java.sql.Types

class EventRepository(private val db: DatabaseConfig) {

    fun findById(eventId: String): WebhookEvent? {
        db.getConnection().use { conn ->
            conn.prepareStatement("SELECT * FROM webhook_events WHERE event_id = ?").use { stmt ->
                stmt.setString(1, eventId)
                stmt.executeQuery().use { rs ->
                    if (rs.next()) {
                        val processedAtRaw = rs.getLong("processed_at")
                        return WebhookEvent(
                            eventId = rs.getString("event_id"),
                            eventType = rs.getString("event_type"),
                            accountKey = rs.getString("account_key"),
                            payload = rs.getString("payload"),
                            status = rs.getString("status"),
                            errorMessage = rs.getString("error_message"),
                            createdAt = rs.getLong("created_at"),
                            processedAt = if (rs.wasNull()) null else processedAtRaw
                        )
                    }
                }
            }
        }
        return null
    }

    /** 새 이벤트 저장 (event_id 중복 시 SQLiteException 발생 → Idempotency DB 레벨 보장) */
    fun save(event: WebhookEvent) {
        db.getConnection().use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO webhook_events
                    (event_id, event_type, account_key, payload, status, error_message, created_at, processed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { stmt ->
                stmt.setString(1, event.eventId)
                stmt.setString(2, event.eventType)
                stmt.setString(3, event.accountKey)
                stmt.setString(4, event.payload)
                stmt.setString(5, event.status)
                if (event.errorMessage != null) stmt.setString(6, event.errorMessage)
                else stmt.setNull(6, Types.VARCHAR)
                stmt.setLong(7, event.createdAt)
                if (event.processedAt != null) stmt.setLong(8, event.processedAt)
                else stmt.setNull(8, Types.INTEGER)
                stmt.executeUpdate()
            }
        }
    }

    /** 이벤트 처리 상태 갱신 */
    fun updateStatus(eventId: String, status: EventStatus, errorMessage: String? = null) {
        val processedAt = when (status) {
            EventStatus.DONE, EventStatus.FAILED -> System.currentTimeMillis()
            else -> null
        }
        db.getConnection().use { conn ->
            conn.prepareStatement(
                "UPDATE webhook_events SET status = ?, error_message = ?, processed_at = ? WHERE event_id = ?"
            ).use { stmt ->
                stmt.setString(1, status.name)
                if (errorMessage != null) stmt.setString(2, errorMessage)
                else stmt.setNull(2, Types.VARCHAR)
                if (processedAt != null) stmt.setLong(3, processedAt)
                else stmt.setNull(3, Types.INTEGER)
                stmt.setString(4, eventId)
                stmt.executeUpdate()
            }
        }
    }
}
