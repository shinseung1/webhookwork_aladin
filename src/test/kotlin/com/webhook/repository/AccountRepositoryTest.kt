package com.webhook.repository

import com.webhook.database.DatabaseConfig
import com.webhook.domain.Account
import com.webhook.domain.AccountStatus
import java.io.File
import kotlin.test.*

/**
 * AccountRepository 통합 테스트 (실제 SQLite 파일 사용)
 */
class AccountRepositoryTest {

    private lateinit var db: DatabaseConfig
    private lateinit var dbFile: File
    private lateinit var repo: AccountRepository

    @BeforeTest
    fun setUp() {
        dbFile = File.createTempFile("test_account_", ".db")
        db = DatabaseConfig("jdbc:sqlite:${dbFile.absolutePath}")
        repo = AccountRepository(db)
    }

    @AfterTest
    fun tearDown() {
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    // ─── findByKey ───────────────────────────────────────────────────────────

    @Test
    fun `존재하지 않는 accountKey는 null을 반환해야 한다`() {
        assertNull(repo.findByKey("nonexistent_user"))
    }

    @Test
    fun `upsert 후 findByKey로 조회할 수 있어야 한다`() {
        val now = System.currentTimeMillis()
        repo.upsert(Account("user1", "user1@test.com", AccountStatus.ACTIVE.name, now, now))

        val found = repo.findByKey("user1")
        assertNotNull(found)
        assertEquals("user1", found.accountKey)
        assertEquals("user1@test.com", found.email)
        assertEquals(AccountStatus.ACTIVE.name, found.status)
    }

    // ─── upsert ──────────────────────────────────────────────────────────────

    @Test
    fun `upsert은 기존 계정을 덮어써야 한다`() {
        val now = System.currentTimeMillis()
        repo.upsert(Account("user2", "old@test.com", AccountStatus.ACTIVE.name, now, now))
        repo.upsert(Account("user2", "new@test.com", AccountStatus.DELETED.name, now, now + 1000))

        val found = repo.findByKey("user2")
        assertEquals("new@test.com", found?.email)
        assertEquals(AccountStatus.DELETED.name, found?.status)
    }

    @Test
    fun `email이 null인 계정을 저장하고 조회할 수 있어야 한다`() {
        val now = System.currentTimeMillis()
        repo.upsert(Account("user3", null, AccountStatus.ACTIVE.name, now, now))

        val found = repo.findByKey("user3")
        assertNull(found?.email)
    }

    // ─── updateEmail ─────────────────────────────────────────────────────────

    @Test
    fun `updateEmail - 기존 계정의 이메일을 갱신해야 한다`() {
        val now = System.currentTimeMillis()
        repo.upsert(Account("user4", "old@test.com", AccountStatus.ACTIVE.name, now, now))

        repo.updateEmail("user4", "updated@test.com")

        assertEquals("updated@test.com", repo.findByKey("user4")?.email)
    }

    @Test
    fun `updateEmail - 계정이 없으면 자동 생성해야 한다`() {
        repo.updateEmail("new_user", "auto_created@test.com")

        val found = repo.findByKey("new_user")
        assertNotNull(found)
        assertEquals("auto_created@test.com", found.email)
        assertEquals(AccountStatus.ACTIVE.name, found.status)
    }

    @Test
    fun `updateEmail - updated_at이 갱신되어야 한다`() {
        val now = System.currentTimeMillis() - 10_000
        repo.upsert(Account("user5", "old@test.com", AccountStatus.ACTIVE.name, now, now))

        Thread.sleep(5) // 시간 차이 보장
        repo.updateEmail("user5", "new@test.com")

        val found = repo.findByKey("user5")!!
        assertTrue(found.updatedAt > now, "updated_at이 갱신되어야 합니다")
    }

    // ─── updateStatus ────────────────────────────────────────────────────────

    @Test
    fun `updateStatus - 계정 상태를 DELETED로 변경해야 한다`() {
        val now = System.currentTimeMillis()
        repo.upsert(Account("user6", "test@test.com", AccountStatus.ACTIVE.name, now, now))

        repo.updateStatus("user6", AccountStatus.DELETED)

        assertEquals(AccountStatus.DELETED.name, repo.findByKey("user6")?.status)
    }

    @Test
    fun `updateStatus - 계정 상태를 APPLE_DELETED로 변경해야 한다`() {
        val now = System.currentTimeMillis()
        repo.upsert(Account("user7", null, AccountStatus.ACTIVE.name, now, now))

        repo.updateStatus("user7", AccountStatus.APPLE_DELETED)

        assertEquals(AccountStatus.APPLE_DELETED.name, repo.findByKey("user7")?.status)
    }

    @Test
    fun `updateStatus - 계정이 없으면 자동 생성해야 한다`() {
        repo.updateStatus("auto_account", AccountStatus.DELETED)

        val found = repo.findByKey("auto_account")
        assertNotNull(found)
        assertEquals(AccountStatus.DELETED.name, found.status)
    }

    // ─── 다수 계정 ───────────────────────────────────────────────────────────

    @Test
    fun `서로 다른 계정은 독립적으로 관리되어야 한다`() {
        val now = System.currentTimeMillis()
        repo.upsert(Account("userA", "a@test.com", AccountStatus.ACTIVE.name, now, now))
        repo.upsert(Account("userB", "b@test.com", AccountStatus.ACTIVE.name, now, now))

        repo.updateStatus("userA", AccountStatus.DELETED)

        assertEquals(AccountStatus.DELETED.name, repo.findByKey("userA")?.status)
        assertEquals(AccountStatus.ACTIVE.name, repo.findByKey("userB")?.status)
    }
}
