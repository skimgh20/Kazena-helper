package com.skimgh.kazenahelper

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.security.MessageDigest
import java.time.LocalDate

/**
 * 공용 데이터 소스. PC(`skimgh20/Kazena-helper`)와 똑같은
 * `kazena_helper/data/game_data.json` 한 파일을 번들(assets)에 넣고,
 * 원격(sync_manifest.json + game_data.json)에서 크기·SHA-256·스키마 검사를 통과한
 * 새 데이터를 받으면 filesDir 캐시에 원자적으로 저장해 그것을 쓴다.
 * 실패·오프라인은 번들 데이터로 조용히 폴백한다.
 */
class DataRepository(private val context: Context) {

    data class Loaded(
        val data: GameData,
        val fromCache: Boolean
    )

    data class SyncOutcome(
        val status: String, // "updated" | "error" | "invalid"
        val message: String,
        val data: GameData? = null,
        val sha256: String? = null,
        val size: Int? = null
    )

    companion object {
        const val REPO = "skimgh20/Kazena-helper"
        const val RAW_BASE = "https://raw.githubusercontent.com/$REPO/main/kazena_helper/data"
        const val MANIFEST_URL = "$RAW_BASE/sync_manifest.json"
        const val DATA_URL = "$RAW_BASE/game_data.json"
        const val ALLOWED_HOST = "raw.githubusercontent.com"
        const val ALLOWED_PATH_PREFIX = "/$REPO/"
        const val MAX_BYTES = 2 * 1024 * 1024
        const val MANIFEST_MAX_BYTES = 64 * 1024
        const val ASSET_DATA = "game_data.json"
        const val ASSET_MANIFEST = "sync_manifest.json"
        const val CACHE_NAME = "kazena-helper-game-data.json"
        const val MAX_REDIRECTS = 5

        /** 기준일이 오늘(또는 번들)보다 이만큼까지 앞선 것은 시간대 차이로 봐준다. 그보다 먼 미래는 거절. */
        const val FUTURE_GRACE_DAYS = 1L
        private val SHA_RE = Regex("^[0-9a-f]{64}$")
        private const val TIMEOUT_MS = 8000

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) sb.append(String.format("%02x", b.toInt() and 0xff))
            return sb.toString()
        }

        fun isAllowedUrl(url: String): Boolean {
            return try {
                val parsed = URL(url)
                parsed.protocol.equals("https", ignoreCase = true) &&
                    parsed.host.equals(ALLOWED_HOST, ignoreCase = true) &&
                    parsed.path.startsWith(ALLOWED_PATH_PREFIX) &&
                    parsed.userInfo == null &&
                    (parsed.port == -1 || parsed.port == 443)
            } catch (e: Exception) {
                false
            }
        }

        /**
         * 리다이렉트 Location 을 현재 주소 기준으로 풀고, 최종 주소도 허용 목록을
         * 통과할 때만 돌려준다. 다른 호스트로 튀는 리다이렉트는 여기서 막힌다.
         */
        fun resolveRedirect(currentUrl: String, location: String): String? {
            return try {
                val resolved = URL(URL(currentUrl), location).toString()
                if (isAllowedUrl(resolved)) resolved else null
            } catch (e: Exception) {
                null
            }
        }

        fun parseDataDate(value: String?): LocalDate? {
            if (value.isNullOrBlank()) return null
            return try {
                LocalDate.parse(value)
            } catch (e: Exception) {
                null
            }
        }

        /** 기준일이 허용 범위보다 먼 미래인가. 먼 미래 캐시가 번들을 영구히 덮는 것을 막는다. */
        fun isFutureDataDate(candidate: LocalDate, bundled: LocalDate, today: LocalDate): Boolean {
            val limit = maxOf(today, bundled).plusDays(FUTURE_GRACE_DAYS)
            return candidate.isAfter(limit)
        }

        /**
         * 원격 기준일 단조성 검사: 번들보다 오래된 다운그레이드, 이미 가진 (정상) 캐시보다
         * 오래된 데이터, 먼 미래 날짜는 받지 않는다. 먼 미래 캐시는 없는 것으로 취급해
         * 정상 원격 데이터로 덮어쓸 수 있게 한다.
         */
        fun isAcceptableRemoteDate(
            candidate: LocalDate,
            bundled: LocalDate,
            existingCache: LocalDate?,
            today: LocalDate
        ): Boolean {
            if (candidate.isBefore(bundled)) return false
            if (isFutureDataDate(candidate, bundled, today)) return false
            if (existingCache != null &&
                !isFutureDataDate(existingCache, bundled, today) &&
                candidate.isBefore(existingCache)
            ) {
                return false
            }
            return true
        }

        /** sync_manifest.json 검사. 잘못되면 null. */
        fun parseManifest(raw: String): Pair<String, Int>? {
            return try {
                val manifest = JSONObject(raw)
                if (manifest.opt("schema_version") != 1) return null
                if (manifest.optString("file", "") != "game_data.json") return null
                val sha = manifest.optString("sha256", "").lowercase()
                if (!SHA_RE.matches(sha)) return null
                val size = manifest.opt("size")
                if (size !is Int || size <= 0 || size > MAX_BYTES) return null
                Pair(sha, size)
            } catch (e: Exception) {
                null
            }
        }

        /** LF 줄바꿈 기준 SHA-256 (PC `validation.file_bytes_lf` 와 같은 규칙). */
        fun lfBytes(bytes: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(bytes.size)
            var i = 0
            while (i < bytes.size) {
                if (bytes[i] == '\r'.code.toByte() && i + 1 < bytes.size && bytes[i + 1] == '\n'.code.toByte()) {
                    i++
                    continue
                }
                out.write(bytes[i].toInt())
                i++
            }
            return out.toByteArray()
        }
    }

    private fun readAsset(name: String): ByteArray =
        context.assets.open(name).use { it.readBytes() }

    /** 번들 데이터(검증 포함). 문제가 있으면 예외. */
    fun loadBundled(): GameData {
        val payload = JSONObject(String(readAsset(ASSET_DATA), Charsets.UTF_8))
        val errors = DataValidator.validate(payload)
        require(errors.isEmpty()) { "번들 데이터 검사 실패: ${errors.first()}" }
        return GameData(payload)
    }

    fun cacheFile(): File = File(context.filesDir, CACHE_NAME)

    /** 검증을 통과한 캐시 데이터. 없거나 깨졌거나 크기 상한을 넘으면 null. */
    fun readCache(): GameData? {
        return try {
            val file = cacheFile()
            if (!file.isFile) return null
            val length = file.length()
            if (length <= 0 || length > MAX_BYTES) return null
            val text = file.readText(Charsets.UTF_8)
            val payload = JSONObject(text)
            if (payload.opt("schema_version") != 1) return null
            if (DataValidator.validate(payload).isNotEmpty()) return null
            GameData(payload)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 번들 vs 검증된 캐시 중 더 새 것을 고른다(같은 날짜면 캐시).
     * 먼 미래 기준일 캐시는 무시한다 — 잘못 들어간 미래 날짜가 이후 번들 업데이트를
     * 영구히 덮지 않게. 날짜가 실제로 그만큼 지나면 다시 정상 캐시로 취급된다.
     */
    fun load(today: LocalDate = LocalDate.now(Schedule.KST)): Loaded {
        val bundled = loadBundled()
        val cached = readCache()
        if (cached != null && cached.schemaVersion == bundled.schemaVersion) {
            val cachedDate = parseDataDate(cached.dataDate)
            val bundledDate = parseDataDate(bundled.dataDate)
            if (cachedDate != null && bundledDate != null &&
                !cachedDate.isBefore(bundledDate) &&
                !isFutureDataDate(cachedDate, bundledDate, today)
            ) {
                return Loaded(cached, true)
            }
        }
        return Loaded(bundled, false)
    }

    fun sync(): SyncOutcome = syncWith(fetch = { url, maxBytes -> httpGet(url, maxBytes) })

    /** 테스트에서 가짜 fetch를 넣을 수 있게 분리한 동기화 본체. 예외를 던지지 않는다. */
    fun syncWith(
        fetch: (String, Int) -> ByteArray,
        today: LocalDate = LocalDate.now(Schedule.KST)
    ): SyncOutcome {
        val manifestRaw: String
        val manifest: Pair<String, Int>
        try {
            // 매니페스트의 크기·SHA-256은 LF 기준이라, 받은 바이트를 LF로 정규화한 뒤 비교한다.
            // (CRLF로 커밋돼도 동기화가 조용히 영구 실패하지 않게)
            val manifestBytes = lfBytes(fetch(MANIFEST_URL, MANIFEST_MAX_BYTES))
            if (manifestBytes.size > MANIFEST_MAX_BYTES) {
                return SyncOutcome("error", "매니페스트가 너무 커서 반영하지 않았어.")
            }
            manifestRaw = String(manifestBytes, Charsets.UTF_8)
            manifest = parseManifest(manifestRaw)
                ?: return SyncOutcome("error", "매니페스트 형식이 올바르지 않아 반영하지 않았어.")
        } catch (e: Exception) {
            return SyncOutcome("error", "원격 데이터 확인 실패 — 번들 데이터를 그대로 써. (${e.javaClass.simpleName})")
        }

        val bytes: ByteArray
        try {
            bytes = lfBytes(fetch(DATA_URL, MAX_BYTES))
        } catch (e: Exception) {
            return SyncOutcome("error", "원격 데이터 확인 실패 — 번들 데이터를 그대로 써. (${e.javaClass.simpleName})")
        }
        if (bytes.size != manifest.second) {
            return SyncOutcome("error", "원격 데이터 크기가 매니페스트와 달라 반영하지 않았어.")
        }
        val digest = sha256Hex(bytes)
        if (!digest.equals(manifest.first, ignoreCase = true)) {
            return SyncOutcome("error", "원격 데이터 SHA-256이 매니페스트와 달라 반영하지 않았어.")
        }
        val payload: JSONObject
        try {
            payload = JSONObject(String(bytes, Charsets.UTF_8))
        } catch (e: Exception) {
            return SyncOutcome("invalid", "원격 데이터가 JSON이 아니야.")
        }
        val errors = DataValidator.validate(payload)
        if (errors.isNotEmpty()) {
            return SyncOutcome("invalid", "원격 데이터가 스키마 검사를 통과하지 못했어: ${errors.first()}")
        }
        val data = GameData(payload)
        // 기준일 단조성: 다운그레이드·먼 미래 날짜는 캐시에 넣지 않는다.
        val candidateDate = parseDataDate(data.dataDate)
            ?: return SyncOutcome("invalid", "원격 데이터 기준일을 읽을 수 없어 반영하지 않았어.")
        val bundledDate = try {
            parseDataDate(loadBundled().dataDate)
        } catch (e: Exception) {
            null
        }
        val existingCacheDate = readCache()?.let { parseDataDate(it.dataDate) }
        val acceptable = if (bundledDate != null) {
            isAcceptableRemoteDate(candidateDate, bundledDate, existingCacheDate, today)
        } else {
            !candidateDate.isAfter(today.plusDays(FUTURE_GRACE_DAYS))
        }
        if (!acceptable) {
            val future = if (bundledDate != null) {
                isFutureDataDate(candidateDate, bundledDate, today)
            } else {
                candidateDate.isAfter(today.plusDays(FUTURE_GRACE_DAYS))
            }
            return SyncOutcome(
                "error",
                if (future) {
                    "원격 데이터 기준일(${data.dataDate})이 미래라 반영하지 않았어."
                } else {
                    "원격 데이터(${data.dataDate})가 지금 데이터보다 오래돼 반영하지 않았어."
                }
            )
        }
        return try {
            writeAtomic(cacheFile(), bytes)
            SyncOutcome(
                status = "updated",
                message = "원격 데이터(${data.dataDate})를 받았어. 기준일 ${data.dataDate}",
                data = data,
                sha256 = digest,
                size = bytes.size
            )
        } catch (e: IOException) {
            SyncOutcome("error", "원격 데이터를 저장하지 못했어. (${e.javaClass.simpleName})")
        }
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) throw IOException("rename failed")
            }
        } catch (e: Exception) {
            tmp.delete()
            throw if (e is IOException) e else IOException(e)
        }
    }

    /**
     * 허용 호스트(https://raw.githubusercontent.com/skimgh20/Kazena-helper/…)에서만 받는다.
     * 자동 리다이렉트는 끄고 직접 따라가며, 매 홉마다 최종 주소를 다시 검사한다.
     * 다른 호스트로 튀는 리다이렉트는 실패로 처리해 번들 데이터로 폴백한다.
     * (SHA-256은 데이터와 같은 출처의 매니페스트와 비교하는 손상 검사일 뿐 진위 보증이 아니다.
     *  신뢰 경계는 https + 이 호스트·경로 제한이다.)
     */
    private fun httpGet(url: String, maxBytes: Int): ByteArray {
        var current = url
        var redirects = 0
        while (true) {
            if (!isAllowedUrl(current)) throw IOException("허용되지 않은 주소")
            val conn = URL(current).openConnection() as HttpsURLConnection
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "Kazena-helper-mobile (github.com/$REPO)")
            conn.setRequestProperty("Cache-Control", "no-cache")
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IOException("리다이렉트 주소가 없음")
                    redirects++
                    if (redirects > MAX_REDIRECTS) throw IOException("리다이렉트가 너무 많음")
                    current = resolveRedirect(current, location)
                        ?: throw IOException("허용되지 않은 리다이렉트 주소")
                    continue
                }
                if (code != HttpsURLConnection.HTTP_OK) throw IOException("HTTP $code")
                return conn.inputStream.use { input -> readLimited(input, maxBytes) }
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun readLimited(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > maxBytes) throw IOException("응답이 너무 큼")
        }
        return out.toByteArray()
    }
}
