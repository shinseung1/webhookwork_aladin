package com.webhook.database

import java.sql.Connection
import java.sql.DriverManager

/**
 * SQLite 연결 및 스키마 초기화를 담당합니다.
 * 각 호출마다 새 Connection을 반환하므로 use { } 블록 안에서 사용하세요.
 */
class DatabaseConfig(val url: String = System.getenv("DB_URL") ?: "jdbc:sqlite:webhook.db") {

    init {
        Class.forName("org.sqlite.JDBC")
        initSchema()
    }

    fun getConnection(): Connection = DriverManager.getConnection(url)

    private fun initSchema() {
        getConnection().use { conn ->
            conn.createStatement().use { stmt ->
                // 계정 테이블
                stmt.executeUpdate(
                    """
                    CREATE TABLE IF NOT EXISTS accounts (
                        account_key TEXT PRIMARY KEY,
                        email       TEXT,
                        status      TEXT NOT NULL DEFAULT 'ACTIVE',
                        created_at  INTEGER NOT NULL,
                        updated_at  INTEGER NOT NULL
                    )
                    """.trimIndent()
                )

                // 이벤트 테이블 (event_id UNIQUE → Idempotency 보장)
                stmt.executeUpdate(
                    """
                    CREATE TABLE IF NOT EXISTS webhook_events (
                        event_id      TEXT PRIMARY KEY,
                        event_type    TEXT NOT NULL,
                        account_key   TEXT NOT NULL,
                        payload       TEXT NOT NULL,
                        status        TEXT NOT NULL DEFAULT 'RECEIVED',
                        error_message TEXT,
                        created_at    INTEGER NOT NULL,
                        processed_at  INTEGER
                    )
                    """.trimIndent()
                )
            }
        }
    }
}
