package me.capcom.smsgateway.modules.settings.backup

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * The settings file that Export writes and Import reads: every stored preference
 * with its type, plus the registered webhooks. With a password the content is
 * encrypted (AES-256-GCM, key from PBKDF2); without one it is plain JSON.
 *
 * No Android classes here, so it runs in plain unit tests.
 */
object SettingsBackup {
    const val FORMAT = "bwm-sms-gateway-settings"
    const val VERSION = 1

    data class Webhook(
        val id: String,
        val url: String,
        val event: String,
        val source: String,
    )

    data class Content(
        val preferences: Map<String, Any>,
        val webhooks: List<Webhook>,
        val appVersion: String = "",
        val createdAt: String = "",
    )

    enum class Problem {
        /** Not a settings file of this app. */
        NOT_A_BACKUP,

        /** Written by a newer version of the app. */
        NEWER_VERSION,

        /** Encrypted, and no password was given. */
        PASSWORD_REQUIRED,

        /** Encrypted, and the password does not open it. */
        WRONG_PASSWORD,
    }

    class BackupException(val problem: Problem, cause: Throwable? = null) :
        Exception(problem.name, cause)

    /**
     * Values that belong to one phone and must not travel to another: the push
     * token, the position in this phone's SMS and MMS lists, and scratch data.
     */
    fun isDeviceSpecific(key: String): Boolean =
        key == "gateway.fcm_token"
                || key == "gateway.push_token_type"
                || key.startsWith("receiver.state.")
                || key.startsWith("webhooks.storage.")

    fun encode(content: Content, password: CharArray? = null): String {
        val body = JsonObject().apply {
            add("preferences", JsonObject().also { prefs ->
                content.preferences.toSortedMap().forEach { (key, value) ->
                    if (isDeviceSpecific(key)) return@forEach
                    encodeValue(value)?.let { prefs.add(key, it) }
                }
            })
            add("webhooks", JsonArray().also { list ->
                content.webhooks.forEach {
                    list.add(JsonObject().apply {
                        addProperty("id", it.id)
                        addProperty("url", it.url)
                        addProperty("event", it.event)
                        addProperty("source", it.source)
                    })
                }
            })
        }

        val root = JsonObject().apply {
            addProperty("format", FORMAT)
            addProperty("version", VERSION)
            addProperty("app_version", content.appVersion)
            addProperty("created_at", content.createdAt)
        }

        if (password == null || password.isEmpty()) {
            root.add("preferences", body.get("preferences"))
            root.add("webhooks", body.get("webhooks"))
        } else {
            root.add("encrypted", encrypt(body.toString().toByteArray(Charsets.UTF_8), password))
        }

        return GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root)
    }

    /** True when the file needs a password. Throws if it is not a settings file. */
    fun isEncrypted(text: String): Boolean = parseRoot(text).has("encrypted")

    fun decode(text: String, password: CharArray? = null): Content {
        val root = parseRoot(text)

        val body: JsonObject = if (root.has("encrypted")) {
            if (password == null || password.isEmpty()) {
                throw BackupException(Problem.PASSWORD_REQUIRED)
            }
            val plain = decrypt(root.getAsJsonObject("encrypted"), password)
            try {
                JsonParser.parseString(String(plain, Charsets.UTF_8)).asJsonObject
            } catch (e: Exception) {
                throw BackupException(Problem.NOT_A_BACKUP, e)
            }
        } else {
            root
        }

        try {
            val preferences = mutableMapOf<String, Any>()
            body.getAsJsonObject("preferences")?.entrySet()?.forEach { (key, value) ->
                if (isDeviceSpecific(key)) return@forEach
                decodeValue(value.asJsonObject)?.let { preferences[key] = it }
            }

            val webhooks = body.getAsJsonArray("webhooks")?.map {
                val item = it.asJsonObject
                Webhook(
                    id = item.get("id").asString,
                    url = item.get("url").asString,
                    event = item.get("event").asString,
                    source = item.get("source").asString,
                )
            } ?: emptyList()

            return Content(
                preferences = preferences,
                webhooks = webhooks,
                appVersion = root.get("app_version")?.asString ?: "",
                createdAt = root.get("created_at")?.asString ?: "",
            )
        } catch (e: BackupException) {
            throw e
        } catch (e: Exception) {
            throw BackupException(Problem.NOT_A_BACKUP, e)
        }
    }

    private fun parseRoot(text: String): JsonObject {
        val root = try {
            JsonParser.parseString(text).asJsonObject
        } catch (e: Exception) {
            throw BackupException(Problem.NOT_A_BACKUP, e)
        }

        val format = runCatching { root.get("format")?.asString }.getOrNull()
        val version = runCatching { root.get("version")?.asInt }.getOrNull()
        if (format != FORMAT || version == null || version < 1) {
            throw BackupException(Problem.NOT_A_BACKUP)
        }
        if (version > VERSION) {
            throw BackupException(Problem.NEWER_VERSION)
        }
        if (!root.has("encrypted") && !root.has("preferences")) {
            throw BackupException(Problem.NOT_A_BACKUP)
        }
        return root
    }

    private fun encodeValue(value: Any?): JsonObject? {
        val json = JsonObject()
        when (value) {
            is Boolean -> {
                json.addProperty("type", "boolean"); json.addProperty("value", value)
            }

            is Int -> {
                json.addProperty("type", "int"); json.addProperty("value", value)
            }

            is Long -> {
                json.addProperty("type", "long"); json.addProperty("value", value)
            }

            is Float -> {
                json.addProperty("type", "float"); json.addProperty("value", value)
            }

            is String -> {
                json.addProperty("type", "string"); json.addProperty("value", value)
            }

            is Set<*> -> {
                json.addProperty("type", "string_set")
                json.add("value", JsonArray().also { list ->
                    value.filterIsInstance<String>().sorted().forEach { list.add(it) }
                })
            }

            else -> return null
        }
        return json
    }

    private fun decodeValue(json: JsonObject): Any? {
        val value = json.get("value") ?: return null
        return when (json.get("type")?.asString) {
            "boolean" -> value.asBoolean
            "int" -> value.asInt
            "long" -> value.asLong
            "float" -> value.asFloat
            "string" -> value.asString
            "string_set" -> value.asJsonArray.map { it.asString }.toSet()
            else -> null
        }
    }

    // --- Encryption ---

    private const val KDF = "PBKDF2WithHmacSHA1" // present on every Android version the app supports
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val ITERATIONS = 150_000
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128

    private fun encrypt(plain: ByteArray, password: CharArray): JsonObject {
        val random = SecureRandom()
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }

        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key(password, salt, ITERATIONS), GCMParameterSpec(TAG_BITS, iv))

        return JsonObject().apply {
            addProperty("kdf", KDF)
            addProperty("iterations", ITERATIONS)
            addProperty("cipher", CIPHER)
            addProperty("salt", salt.toHex())
            addProperty("iv", iv.toHex())
            addProperty("data", cipher.doFinal(plain).toHex())
        }
    }

    private fun decrypt(box: JsonObject, password: CharArray): ByteArray {
        val salt: ByteArray
        val iv: ByteArray
        val data: ByteArray
        val iterations: Int
        try {
            if (box.get("kdf").asString != KDF || box.get("cipher").asString != CIPHER) {
                throw BackupException(Problem.NEWER_VERSION)
            }
            iterations = box.get("iterations").asInt
            if (iterations !in 1..5_000_000) throw BackupException(Problem.NOT_A_BACKUP)
            salt = box.get("salt").asString.fromHex()
            iv = box.get("iv").asString.fromHex()
            data = box.get("data").asString.fromHex()
        } catch (e: BackupException) {
            throw e
        } catch (e: Exception) {
            throw BackupException(Problem.NOT_A_BACKUP, e)
        }

        return try {
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key(password, salt, iterations), GCMParameterSpec(TAG_BITS, iv))
            cipher.doFinal(data)
        } catch (e: AEADBadTagException) {
            throw BackupException(Problem.WRONG_PASSWORD, e)
        } catch (e: Exception) {
            throw BackupException(Problem.NOT_A_BACKUP, e)
        }
    }

    private fun key(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        try {
            val bytes = SecretKeyFactory.getInstance(KDF).generateSecret(spec).encoded
            return SecretKeySpec(bytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { ((it.toInt() and 0xff) + 0x100).toString(16).substring(1) }

    private fun String.fromHex(): ByteArray {
        require(length % 2 == 0)
        return ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
