package ru.plantai.mobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class ApiFailure(val code: String, message: String) : IOException(message)

internal class PlantApi(private val store: LocalStore, val endpoint: String) {
    suspend fun call(path: String, method: String = "GET", body: JSONObject? = null): JSONObject =
        request(path, method, body)

    // Called from a lifecycle-bound effect. A delayed logout must never use a new user's token.
    suspend fun retryLogouts() = withContext(Dispatchers.IO) {
        var wait = 5_000L
        while (store.endpoint == endpoint) {
            val previous = store.pendingLogout(endpoint) ?: break
            try {
                request("/v1/auth/logout", "POST", null, previous)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IOException) {
                if (failure !is ApiFailure || failure.code !in setOf("UNAUTHORIZED", "SESSION_EXPIRED", "HTTP_401")) {
                    delay(wait)
                    wait = minOf(300_000L, wait * 2)
                    continue
                }
            }
            if (!store.forgetLogout(endpoint, previous)) break
        }
    }

    private suspend fun request(path: String, method: String, body: JSONObject?, logoutToken: String? = null): JSONObject =
        withContext(Dispatchers.IO) {
            if (endpoint.isBlank()) throw ApiFailure("NO_SERVER", "Укажите адрес сервера PlantAI.")
            val started = System.currentTimeMillis()
            val connection = URI(endpoint + path).toURL().openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 8_000
                val asksQuestion = method == "POST" && path.endsWith("/questions")
                connection.readTimeout = when {
                    path == "/v1/analyze" -> 75_000
                    asksQuestion -> 60_000
                    else -> 12_000
                }
                connection.setRequestProperty("Accept", "application/json")
                val session = when {
                    logoutToken != null -> logoutToken
                    path in setOf("/v1/auth/code", "/v1/auth/verify") -> null
                    else -> store.token(endpoint) ?: throw ApiFailure("UNAUTHORIZED", "Войдите в аккаунт.")
                }
                if (session != null) connection.setRequestProperty("Authorization", "Bearer $session")
                if (body != null) {
                    val bytes = body.toString().toByteArray(Charsets.UTF_8)
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(bytes.size)
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.outputStream.use { it.write(bytes) }
                }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val payload = stream?.use { it.readBounded() }
                val json = payload?.let { runCatching { JSONObject(it) }.getOrNull() }
                if (status !in 200..299) {
                    val error = json?.optJSONObject("error")
                    throw ApiFailure(
                        error?.optString("code")?.takeIf { it.isNotBlank() }
                            ?: if (status == 401) "UNAUTHORIZED" else "HTTP_$status",
                        error?.optString("message")?.takeIf { it.isNotBlank() }
                            ?: "Сервер вернул ошибку. Попробуйте ещё раз."
                    )
                }
                if (json == null || path == "/v1/state" && !json.isAccountState()) {
                    throw ApiFailure("INVALID_RESPONSE", "Сервер вернул неожиданный ответ.")
                }
                if (path == "/v1/state" && session != null) {
                    connection.getHeaderField("X-PlantAI-Session-TTL")?.toLongOrNull()?.let { ttl ->
                        store.confirmSession(endpoint, session, started, ttl)
                    }
                }
                json
            } catch (failure: ApiFailure) {
                throw failure
            } catch (failure: IOException) {
                val message = when {
                    path == "/v1/analyze" -> "Анализ не завершился. Проверьте связь и повторите попытку."
                    method == "POST" && path.endsWith("/questions") ->
                        "Ответ пока не получен. Проверьте связь и повторите отправку."
                    else -> "Не удалось связаться с сервером PlantAI. Проверьте подключение."
                }
                throw ApiFailure("NETWORK", message)
            } finally {
                connection.disconnect()
            }
        }
}

internal class LocalStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("plantai-session", Context.MODE_PRIVATE)
    private val legacySnapshot = AtomicFile(File(app.noBackupFilesDir, "garden.json"))
    private val snapshot = AtomicFile(File(app.noBackupFilesDir, "garden.enc"))

    val fixedEndpoint = !BuildConfig.DEBUG && BuildConfig.PLANTAI_API_URL.startsWith("https://")

    var endpoint: String
        get() = if (fixedEndpoint) BuildConfig.PLANTAI_API_URL
            else prefs.getString("endpoint", null) ?: BuildConfig.PLANTAI_API_URL
        set(value) {
            check(!fixedEndpoint)
            val parsed = URI(value.trim().trimEnd('/'))
            val host = parsed.host?.lowercase()
            val loopback = host in setOf("127.0.0.1", "10.0.2.2", "localhost")
            require(parsed.userInfo == null && parsed.rawQuery == null && parsed.rawFragment == null &&
                host != null && parsed.rawPath.isNullOrEmpty() && parsed.port in -1..65535 &&
                (parsed.scheme == "https" || (parsed.scheme == "http" && loopback))) {
                "Укажите адрес HTTPS или локальный адрес для тестирования по USB."
            }
            if (endpoint != parsed.toString()) synchronized(snapshotLock) {
                check(clear(revoke = true)) { "Не удалось завершить предыдущий сеанс." }
                check(prefs.edit().putString("endpoint", parsed.toString()).commit()) {
                    "Не удалось сохранить адрес сервера."
                }
            }
        }

    private data class Session(val token: String, val expiresAt: Long?)

    // Untimed v1 tokens can authenticate to the original server, but cannot unlock offline data.
    private fun session(forEndpoint: String): Session? = runCatching {
        val stored = prefs.getString("session", null) ?: return null
        val origin = prefs.getString("session-origin", null)
            ?: prefs.getString("endpoint", "http://127.0.0.1:8787")
        if (origin != forEndpoint) return null
        if (!stored.startsWith("v2:")) {
            Session(decrypt(Base64.decode(stored, Base64.NO_WRAP), null), null)
        } else {
            val value = JSONObject(decrypt(Base64.decode(stored.drop(3), Base64.NO_WRAP), "session:$origin"))
            val expiry = value.getLong("expiresAt")
            if (expiry - System.currentTimeMillis() !in 1L..SESSION_MS) return null
            Session(value.getString("token"), expiry)
        }
    }.getOrNull()

    fun token(forEndpoint: String = endpoint): String? = synchronized(snapshotLock) { session(forEndpoint)?.token }

    fun remainingSessionMillis(): Long = synchronized(snapshotLock) {
        val active = session(endpoint) ?: return@synchronized 0L
        active.expiresAt?.let { (it - System.currentTimeMillis()).coerceAtLeast(0L) } ?: SESSION_MS
    }

    fun saveToken(token: String, origin: String) = synchronized(snapshotLock) {
        require(origin == endpoint) { "Адрес сервера изменился. Войдите повторно." }
        check(deleteSnapshots()) { "Не удалось удалить предыдущую копию сада." }
        persistSession(origin, token, System.currentTimeMillis() + SESSION_MS)
    }

    fun confirmSession(origin: String, token: String, started: Long, ttl: Long) = synchronized(snapshotLock) {
        val active = session(origin) ?: return@synchronized
        if (origin != endpoint || token != active.token) return@synchronized
        // The server returns a duration. Count network latency against it, never renew on read.
        val expiry = minOf(active.expiresAt ?: Long.MAX_VALUE, started + ttl.coerceIn(0L, SESSION_MS))
        if (expiry <= System.currentTimeMillis()) throw ApiFailure("SESSION_EXPIRED", "Войдите в аккаунт.")
        if (active.expiresAt == null || active.expiresAt - expiry > 1_000L) {
            persistSession(origin, token, expiry)
        }
    }

    private fun persistSession(origin: String, token: String, expiry: Long) {
        val value = JSONObject().put("token", token).put("expiresAt", expiry)
        val encoded = try {
            Base64.encodeToString(encrypt(value.toString(), "session:$origin"), Base64.NO_WRAP)
        } catch (_: Exception) {
            throw ApiFailure("LOCAL_STORAGE", "Не удалось защитить вход на устройстве.")
        }
        if (!prefs.edit().putString("session", "v2:$encoded").putString("session-origin", origin).commit()) {
            throw ApiFailure("LOCAL_STORAGE", "Не удалось сохранить вход на устройстве.")
        }
    }

    private fun encrypt(value: String, context: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(context.toByteArray(Charsets.UTF_8))
        return cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
    }

    private fun decrypt(value: ByteArray, context: String?): String {
        require(value.size >= IV_SIZE + 16)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, value, 0, IV_SIZE))
        if (context != null) cipher.updateAAD(context.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(value, IV_SIZE, value.size - IV_SIZE).toString(Charsets.UTF_8)
    }

    private fun key(): SecretKey {
        val alias = "plantai-session-v1"
        val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keystore.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(
                alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    fun readState(): JSONObject? = synchronized(snapshotLock) {
        // The old cache has no authenticated owner. Refresh from /state instead of trusting it.
        legacySnapshot.delete()
        val active = session(endpoint)
        if (active?.expiresAt == null) {
            snapshot.delete()
            return@synchronized null
        }
        runCatching { JSONObject(decrypt(snapshot.readFully(), "garden:$endpoint:${active.token}")) }.getOrNull()
            ?.takeIf { it.isAccountState() }
    }

    fun saveState(state: JSONObject, expectedToken: String): Boolean = synchronized(snapshotLock) {
        val active = session(endpoint)
        if (active?.expiresAt == null || active.token != expectedToken) return@synchronized false
        val encrypted = try {
            encrypt(state.toString(), "garden:$endpoint:$expectedToken")
        } catch (failure: Exception) {
            throw IOException("Не удалось защитить копию сада.", failure)
        }
        val stream = snapshot.startWrite()
        try {
            stream.write(encrypted)
            snapshot.finishWrite(stream)
        } catch (failure: Exception) {
            snapshot.failWrite(stream)
            throw failure
        }
        true
    }

    private fun deleteSnapshots(): Boolean {
        legacySnapshot.delete()
        snapshot.delete()
        return listOf(legacySnapshot, snapshot).all { file ->
            listOf("", ".bak", ".new").none { suffix -> File(file.baseFile.path + suffix).exists() }
        }
    }

    private data class Revocation(val encoded: String, val origin: String, val token: String, val expiresAt: Long)

    private fun revocations(): List<Revocation> {
        val now = System.currentTimeMillis()
        return prefs.getStringSet(LOGOUTS, emptySet()).orEmpty().mapNotNull { encoded ->
            runCatching {
                val item = JSONObject(decrypt(Base64.decode(encoded, Base64.NO_WRAP), LOGOUTS))
                Revocation(encoded, item.getString("origin"), item.getString("token"), item.getLong("expiresAt"))
            }.getOrNull()?.takeIf { it.expiresAt > now }
        }
    }

    fun pendingLogout(origin: String): String? = synchronized(snapshotLock) {
        val pending = revocations()
        if (pending.size != prefs.getStringSet(LOGOUTS, emptySet()).orEmpty().size) {
            prefs.edit().putStringSet(LOGOUTS, pending.map { it.encoded }.toSet()).apply()
        }
        pending.firstOrNull { it.origin == origin }?.token
    }

    fun forgetLogout(origin: String, token: String): Boolean = synchronized(snapshotLock) {
        val remaining = revocations().filterNot { it.origin == origin && it.token == token }.map { it.encoded }
        prefs.edit().putStringSet(LOGOUTS, remaining.toSet()).commit()
    }

    // Remove local access and persist the encrypted, logout-only retry in one commit.
    @android.annotation.SuppressLint("ApplySharedPref")
    fun clear(revoke: Boolean = false): Boolean = synchronized(snapshotLock) {
        val editor = prefs.edit().remove("session").remove("session-origin")
        val active = if (revoke) session(endpoint) else null
        val queued = active == null || runCatching {
            val pending = revocations().sortedByDescending { it.expiresAt }.take(4).map { it.encoded }
            val item = JSONObject().put("origin", endpoint).put("token", active.token)
                .put("expiresAt", active.expiresAt ?: (System.currentTimeMillis() + SESSION_MS))
            val encoded = Base64.encodeToString(encrypt(item.toString(), LOGOUTS), Base64.NO_WRAP)
            editor.putStringSet(LOGOUTS, (pending + encoded).toSet())
        }.isSuccess
        val committed = editor.commit()
        val deleted = deleteSnapshots()
        val directory = File(app.cacheDir, "photos")
        var cleaned = true
        if (directory.exists()) {
            val photos = directory.listFiles()
            if (photos == null) cleaned = false
            else for (file in photos) if (file.isFile && !file.delete()) cleaned = false
        }
        queued && committed && deleted && cleaned
    }

    companion object {
        private val snapshotLock = Any()
        private const val SESSION_MS = 30L * 24 * 60 * 60 * 1000
        private const val IV_SIZE = 12
        private const val LOGOUTS = "pending-logouts-v1"
    }
}

internal fun JSONObject.isAccountState() = optJSONObject("profile") != null &&
    optJSONArray("plants") != null && optJSONArray("tasks") != null && optJSONObject("plan") != null

private fun InputStream.readBounded(): String {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count == -1) return output.toString("UTF-8")
        if (output.size() + count > 16 * 1024 * 1024) {
            throw ApiFailure("RESPONSE_TOO_LARGE", "Ответ сервера слишком большой.")
        }
        output.write(buffer, 0, count)
    }
}

internal fun JSONObject.objects(name: String): List<JSONObject> {
    val source = optJSONArray(name) ?: return emptyList()
    return List(source.length()) { source.optJSONObject(it) }.filterNotNull()
}
