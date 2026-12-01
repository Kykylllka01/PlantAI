package ru.plantai.mobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import kotlinx.coroutines.Dispatchers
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
        withContext(Dispatchers.IO) {
            if (endpoint.isBlank()) throw ApiFailure("NO_SERVER", "Укажите адрес сервера PlantAI.")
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
                if (path !in setOf("/v1/auth/code", "/v1/auth/verify")) {
                    val session = store.token(endpoint) ?: throw ApiFailure("UNAUTHORIZED", "Войдите в аккаунт.")
                    connection.setRequestProperty("Authorization", "Bearer $session")
                }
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
    private val snapshot = AtomicFile(File(app.noBackupFilesDir, "garden.json"))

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
                clear()
                check(prefs.edit().putString("endpoint", parsed.toString()).commit()) {
                    "Не удалось сохранить адрес сервера."
                }
            }
        }

    fun token(forEndpoint: String = endpoint): String? = runCatching {
        val stored = prefs.getString("session", null) ?: return null
        // Sessions from the first APK used its explicit host or the original USB default.
        val origin = prefs.getString("session-origin", null)
            ?: prefs.getString("endpoint", "http://127.0.0.1:8787")
        if (origin != forEndpoint) return null
        val packed = Base64.decode(stored, Base64.NO_WRAP)
        require(packed.size > 12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, packed.copyOfRange(0, 12)))
        cipher.doFinal(packed.copyOfRange(12, packed.size)).toString(Charsets.UTF_8)
    }.getOrNull()

    fun saveToken(token: String, origin: String) = synchronized(snapshotLock) {
        require(origin == endpoint) { "Адрес сервера изменился. Войдите повторно." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.iv + cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        snapshot.delete()
        check(prefs.edit().putString("session", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString("session-origin", origin).commit()) { "Не удалось сохранить вход на устройстве." }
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
        if (token() == null) return@synchronized null
        runCatching { JSONObject(snapshot.readFully().toString(Charsets.UTF_8)) }.getOrNull()
            ?.takeIf { it.isAccountState() }
    }

    fun saveState(state: JSONObject, expectedToken: String): Boolean = synchronized(snapshotLock) {
        if (token() != expectedToken) return@synchronized false
        val stream = snapshot.startWrite()
        try {
            stream.write(state.toString().toByteArray(Charsets.UTF_8))
            snapshot.finishWrite(stream)
        } catch (failure: Exception) {
            snapshot.failWrite(stream)
            throw failure
        }
        true
    }

    // Persist session removal before returning from sign-out.
    @android.annotation.SuppressLint("ApplySharedPref")
    fun clear() = synchronized(snapshotLock) {
        prefs.edit().remove("session").remove("session-origin").commit()
        snapshot.delete()
        File(app.cacheDir, "photos").listFiles()?.forEach { if (it.isFile) it.delete() }
    }

    companion object {
        private val snapshotLock = Any()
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
