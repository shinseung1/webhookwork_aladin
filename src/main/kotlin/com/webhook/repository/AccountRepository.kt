package com.webhook.repository

import com.webhook.database.DatabaseConfig
import com.webhook.domain.Account
import com.webhook.domain.AccountStatus
import java.sql.Types

class AccountRepository(private val db: DatabaseConfig) {

    fun findByKey(accountKey: String): Account? {
        db.getConnection().use { conn ->
            conn.prepareStatement("SELECT * FROM accounts WHERE account_key = ?").use { stmt ->
                stmt.setString(1, accountKey)
                stmt.executeQuery().use { rs ->
                    if (rs.next()) {
                        return Account(
                            accountKey = rs.getString("account_key"),
                            email = rs.getString("email"),
                            status = rs.getString("status"),
                            createdAt = rs.getLong("created_at"),
                            updatedAt = rs.getLong("updated_at")
                        )
                    }
                }
            }
        }
        return null
    }

    /** 계정이 없으면 INSERT, 있으면 UPDATE (upsert) */
    fun upsert(account: Account) {
        db.getConnection().use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO accounts (account_key, email, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(account_key) DO UPDATE SET
                    email      = excluded.email,
                    status     = excluded.status,
                    updated_at = excluded.updated_at
                """.trimIndent()
            ).use { stmt ->
                stmt.setString(1, account.accountKey)
                if (account.email != null) stmt.setString(2, account.email)
                else stmt.setNull(2, Types.VARCHAR)
                stmt.setString(3, account.status)
                stmt.setLong(4, account.createdAt)
                stmt.setLong(5, account.updatedAt)
                stmt.executeUpdate()
            }
        }
    }

    /** 이메일 변경 — 계정이 없으면 자동 생성 */
    fun updateEmail(accountKey: String, email: String) {
        val now = System.currentTimeMillis()
        val existing = findByKey(accountKey)
        if (existing == null) {
            upsert(Account(accountKey = accountKey, email = email, createdAt = now, updatedAt = now))
        } else {
            db.getConnection().use { conn ->
                conn.prepareStatement(
                    "UPDATE accounts SET email = ?, updated_at = ? WHERE account_key = ?"
                ).use { stmt ->
                    stmt.setString(1, email)
                    stmt.setLong(2, now)
                    stmt.setString(3, accountKey)
                    stmt.executeUpdate()
                }
            }
        }
    }

    /** 계정 상태 변경 — 계정이 없으면 자동 생성 */
    fun updateStatus(accountKey: String, status: AccountStatus) {
        val now = System.currentTimeMillis()
        val existing = findByKey(accountKey)
        if (existing == null) {
            upsert(Account(accountKey = accountKey, status = status.name, createdAt = now, updatedAt = now))
        } else {
            db.getConnection().use { conn ->
                conn.prepareStatement(
                    "UPDATE accounts SET status = ?, updated_at = ? WHERE account_key = ?"
                ).use { stmt ->
                    stmt.setString(1, status.name)
                    stmt.setLong(2, now)
                    stmt.setString(3, accountKey)
                    stmt.executeUpdate()
                }
            }
        }
    }
}
