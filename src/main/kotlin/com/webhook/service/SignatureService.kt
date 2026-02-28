package com.webhook.service

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * HMAC-SHA256 서명 생성 및 검증 서비스.
 *
 * 서명 형식: "sha256=<hex-digest>"
 */
class SignatureService {

    /**
     * payload 를 secret 으로 HMAC-SHA256 서명하여 반환.
     */
    fun sign(payload: String, secret: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val hash = mac.doFinal(payload.toByteArray(Charsets.UTF_8))
        val hex = hash.joinToString("") { "%02x".format(it) }
        return "sha256=$hex"
    }

    /**
     * 수신된 signature 가 서버 secret 으로 계산한 값과 일치하는지 검증.
     * timing-safe 비교(MessageDigest.isEqual)를 사용합니다.
     */
    fun verify(payload: String, signature: String, secret: String): Boolean {
        if (signature.isBlank()) return false
        val expected = sign(payload, secret)
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            signature.toByteArray(Charsets.UTF_8)
        )
    }
}
