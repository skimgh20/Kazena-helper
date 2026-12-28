package com.skimgh.kazenahelper

import java.security.MessageDigest

/**
 * 공개 저장소에 개인 문자열을 그대로 남기지 않기 위한 금지 문자열 검사기.
 *
 * 금지 문자열 원문 대신 다음 두 가지만 둔다.
 *  - 길이별 SHA-256 해시: 본문에서 같은 길이의 모든 부분 문자열과 대조
 *  - 일반 패턴: 휴대전화 번호 · 이메일 모양
 */
object PrivacyCheck {

    /** 금지 문자열 길이 -> SHA-256(16진수) 집합. */
    private val forbiddenHashes: Map<Int, Set<String>> = mapOf(
        2 to setOf("4264b4a0f060a7b701ad1b817137149cdc2c49bdd5a9f28f7f170010eeeb79c2"),
        3 to setOf("41b584dde9b7d40715204ce31d6e1cfc33e2458f52adc633a7c1b31e6a23bd93"),
        8 to setOf("973dce7e3cf939949ec5f49581b9b4c30f2802328e124e0afc6c4751b6d23a32"),
        13 to setOf("89150cb3f905e38e7089d4a90f024f9513665326781f5d508aa7ba39ce4a751a")
    )

    /** 개인정보 모양의 일반 패턴. */
    private val forbiddenPatterns: List<Regex> = listOf(
        Regex("01[016789][-.\\s]?\\d{3,4}[-.\\s]?\\d{4}"),
        Regex("01[016789][-.\\s]?\\d{4}"),
        Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    )

    private const val HEX = "0123456789abcdef"

    private fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xff
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0x0f]
        }
        return String(out)
    }

    /** 금지 문자열을 찾으면 위치 설명을, 없으면 null 을 돌려준다. 원문은 돌려주지 않는다. */
    fun findForbidden(text: String): String? {
        for (pattern in forbiddenPatterns) {
            val match = pattern.find(text)
            if (match != null) return "패턴 일치 (길이 ${match.value.length}, 위치 ${match.range.first})"
        }
        val digest = MessageDigest.getInstance("SHA-256")
        for ((len, hashes) in forbiddenHashes) {
            if (text.length < len) continue
            for (start in 0..(text.length - len)) {
                digest.reset()
                digest.update(text.substring(start, start + len).toByteArray(Charsets.UTF_8))
                if (toHex(digest.digest()) in hashes) {
                    return "해시 일치 (길이 $len, 위치 $start)"
                }
            }
        }
        return null
    }
}
