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
                    parsed.path.startsWith(ALLOWED_PATH_PREFIX)
            } catch (e: Exception) {
                false
            }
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

    /** 검증을 통과한 캐시 데이터. 없거나 깨졌으면 null. */
    fun readCache(): GameData? {
        return try {
            val file = cacheFile()
            if (!file.isFile) return null
            val text = file.readText(Charsets.UTF_8)
            val payload = JSONObject(text)
            if (payload.opt("schema_version") != 1) return null
            if (DataValidator.validate(payload).isNotEmpty()) return null
            GameData(payload)
        } catch (e: Exception) {
            null
        }
    }

    /** 번들 vs 검증된 캐시 중 더 새 것을 고른다(같은 날짜면 캐시). */
    fun load(): Loaded {
        val bundled = loadBundled()
        val cached = readCache()
        if (cached != null && cached.schemaVersion == bundled.schemaVersion &&
            cached.dataDate >= bundled.dataDate
        ) {
            return Loaded(cached, true)
        }
        return Loaded(bundled, false)
    }

    fun sync(): SyncOutcome = syncWith { url, maxBytes -> httpGet(url, maxBytes) }

    /** 테스트에서 가짜 fetch를 넣을 수 있게 분리한 동기화 본체. 예외를 던지지 않는다. */
    fun syncWith(fetch: (String, Int) -> ByteArray): SyncOutcome {
        val manifestRaw: String
        val manifest: Pair<String, Int>
        try {
            val manifestBytes = fetch(MANIFEST_URL, MANIFEST_MAX_BYTES)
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
            bytes = fetch(DATA_URL, MAX_BYTES)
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

    private fun httpGet(url: String, maxBytes: Int): ByteArray {
        if (!isAllowedUrl(url)) throw IOException("허용되지 않은 주소")
        val conn = URL(url).openConnection() as HttpsURLConnection
        conn.connectTimeout = TIMEOUT_MS
        conn.readTimeout = TIMEOUT_MS
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "Kazena-helper-mobile (github.com/$REPO)")
        conn.setRequestProperty("Cache-Control", "no-cache")
        return conn.inputStream.use { input -> readLimited(input, maxBytes) }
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
