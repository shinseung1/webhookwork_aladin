package com.webhook.service

import kotlin.test.*

/**
 * SignatureService 단위 테스트
 *
 * 필수 시나리오: 서명 검증 성공/실패 케이스
 */
class SignatureServiceTest {

    private val service = SignatureService()
    private val secret = "test_webhook_secret_key"
    private val payload = """{"eventType":"EMAIL_FORWARDING_CHANGED","accountKey":"user1","data":{"newEmail":"new@test.com"}}"""

    // ─── sign() ─────────────────────────────────────────────────────────────

    @Test
    fun `sign - sha256 접두어를 포함한 서명을 반환해야 한다`() {
        val sig = service.sign(payload, secret)
        assertTrue(sig.startsWith("sha256="), "서명은 'sha256='으로 시작해야 합니다")
    }

    @Test
    fun `sign - 동일 입력에 대해 항상 같은 서명을 반환해야 한다`() {
        val sig1 = service.sign(payload, secret)
        val sig2 = service.sign(payload, secret)
        assertEquals(sig1, sig2)
    }

    @Test
    fun `sign - secret이 다르면 다른 서명을 반환해야 한다`() {
        val sig1 = service.sign(payload, "secret_a")
        val sig2 = service.sign(payload, "secret_b")
        assertNotEquals(sig1, sig2)
    }

    @Test
    fun `sign - 서명 길이는 정확히 71자여야 한다 (sha256= 7자 + hex 64자)`() {
        val sig = service.sign(payload, secret)
        assertEquals(71, sig.length)
    }

    // ─── verify() ───────────────────────────────────────────────────────────

    @Test
    fun `verify - 유효한 서명 검증 성공`() {
        val sig = service.sign(payload, secret)
        assertTrue(service.verify(payload, sig, secret))
    }

    @Test
    fun `verify - 잘못된 secret으로 서명하면 검증 실패`() {
        val sig = service.sign(payload, "wrong_secret")
        assertFalse(service.verify(payload, sig, secret))
    }

    @Test
    fun `verify - 페이로드가 변조되면 검증 실패`() {
        val sig = service.sign(payload, secret)
        val tamperedPayload = """{"eventType":"ACCOUNT_DELETED","accountKey":"attacker"}"""
        assertFalse(service.verify(tamperedPayload, sig, secret))
    }

    @Test
    fun `verify - 빈 서명이면 검증 실패`() {
        assertFalse(service.verify(payload, "", secret))
    }

    @Test
    fun `verify - 공백만 있는 서명이면 검증 실패`() {
        assertFalse(service.verify(payload, "   ", secret))
    }

    @Test
    fun `verify - sha256 접두어 없는 서명이면 검증 실패`() {
        val hexOnly = service.sign(payload, secret).removePrefix("sha256=")
        assertFalse(service.verify(payload, hexOnly, secret))
    }

    @Test
    fun `verify - 완전히 다른 문자열이면 검증 실패`() {
        assertFalse(service.verify(payload, "sha256=aaabbbccc", secret))
    }

    @Test
    fun `verify - 빈 payload도 서명 생성 및 검증이 가능해야 한다`() {
        val sig = service.sign("", secret)
        assertTrue(service.verify("", sig, secret))
    }
}
