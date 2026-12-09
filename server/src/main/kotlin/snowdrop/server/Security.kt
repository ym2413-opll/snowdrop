package snowdrop.server

import io.ktor.http.*
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.random.Random

object Security {
    private val secureRandom = SecureRandom()

    private val loginIdAlphabet = "abcdefghjkmnpqrstuvwxyz23456789".toCharArray()
    private val upperChars = "ABCDEFGHJKLMNPQRSTUVWXYZ".toCharArray()
    private val lowerChars = "abcdefghjkmnpqrstuvwxyz".toCharArray()
    private val digitChars = "23456789".toCharArray()
    private val symbolChars = "!@#%^&*-_".toCharArray()
    private val allPasswordChars = (upperChars + lowerChars + digitChars + symbolChars)

    private const val PBKDF2_ITERATIONS = 120_000
    private const val KEY_LENGTH_BITS = 256

    val DUMMY_SALT: String = generateSalt()
    val DUMMY_HASH: String = hashPassword("dummy-timing-guard-value", DUMMY_SALT)

    fun asKotlinRandom(): Random = object : Random() {
        override fun nextBits(bitCount: Int): Int {
            return secureRandom.nextInt() ushr (32 - bitCount)
        }
    }

    fun generateLoginId(): String {
        val raw = CharArray(12) { loginIdAlphabet[secureRandom.nextInt(loginIdAlphabet.size)] }
        val s = String(raw)
        return "${s.substring(0, 4)}-${s.substring(4, 8)}-${s.substring(8, 12)}"
    }

    fun generatePassword(length: Int = 14): String {
        require(length >= 12)
        val chars = mutableListOf(
            upperChars[secureRandom.nextInt(upperChars.size)],
            lowerChars[secureRandom.nextInt(lowerChars.size)],
            digitChars[secureRandom.nextInt(digitChars.size)],
            symbolChars[secureRandom.nextInt(symbolChars.size)],
        )
        while (chars.size < length) {
            chars.add(allPasswordChars[secureRandom.nextInt(allPasswordChars.size)])
        }
        for (i in chars.lastIndex downTo 1) {
            val j = secureRandom.nextInt(i + 1)
            val tmp = chars[i]
            chars[i] = chars[j]
            chars[j] = tmp
        }
        return String(chars.toCharArray())
    }

    fun generateSessionToken(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun sha256Base64(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(StandardCharsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    fun generateSalt(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        return Base64.getEncoder().encodeToString(bytes)
    }

    fun hashPassword(password: String, saltBase64: String): String {
        val salt = Base64.getDecoder().decode(saltBase64)
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val derived = factory.generateSecret(spec).encoded
        return Base64.getEncoder().encodeToString(derived)
    }

    fun verifyPassword(password: String, saltBase64: String, expectedHashBase64: String): Boolean {
        val actual = Base64.getDecoder().decode(hashPassword(password, saltBase64))
        val expected = Base64.getDecoder().decode(expectedHashBase64)
        return MessageDigest.isEqual(actual, expected)
    }
}

class LoginRateLimiter(
    private val maxIpAttemptsPerMinute: Int = 10,
    private val ipWindowMillis: Long = 60_000L,
    private val maxLoginIdFailuresPerWindow: Int = 5,
    private val loginIdWindowMillis: Long = 300_000L,
    private val maxPasswordChangeFailuresPerWindow: Int = 5,
    private val passwordChangeWindowMillis: Long = 300_000L,
    private val maxNoteCreatesPerMinute: Int = 20,
    private val noteCreateWindowMillis: Long = 60_000L,
) {
    private val ipBuckets = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val loginIdFailures = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val passwordChangeFailures = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val noteCreateBuckets = ConcurrentHashMap<String, ArrayDeque<Long>>()

    fun checkAndRecordIpAttempt(clientIp: String, nowMillis: Long) {
        val key = clientIp.ifBlank { "unknown" }
        val deque = ipBuckets.computeIfAbsent(key) { ArrayDeque() }
        synchronized(deque) {
            prune(deque, nowMillis - ipWindowMillis)
            if (deque.size >= maxIpAttemptsPerMinute) {
                throw ApiException(
                    HttpStatusCode.TooManyRequests,
                    "로그인 시도가 너무 많아요. 잠시 뒤에 다시 시도해 주세요.",
                )
            }
            deque.addLast(nowMillis)
        }
        if (ipBuckets.size > 1000) {
            pruneMap(ipBuckets, nowMillis - ipWindowMillis)
        }
    }

    fun checkLoginIdAllowed(loginId: String, nowMillis: Long) {
        val deque = loginIdFailures[loginId] ?: return
        synchronized(deque) {
            prune(deque, nowMillis - loginIdWindowMillis)
            if (deque.size >= maxLoginIdFailuresPerWindow) {
                throw ApiException(
                    HttpStatusCode.TooManyRequests,
                    "비밀번호를 여러 번 틀려서 잠시 잠겼어요. 조금 뒤에 다시 시도해 주세요.",
                )
            }
        }
    }

    fun recordLoginIdFailure(loginId: String, nowMillis: Long) {
        val deque = loginIdFailures.computeIfAbsent(loginId) { ArrayDeque() }
        synchronized(deque) {
            prune(deque, nowMillis - loginIdWindowMillis)
            deque.addLast(nowMillis)
        }
        if (loginIdFailures.size > 1000) {
            pruneMap(loginIdFailures, nowMillis - loginIdWindowMillis)
        }
    }

    fun clearLoginIdFailures(loginId: String) {
        loginIdFailures.remove(loginId)
    }

    fun checkPasswordChangeAllowed(userId: String, nowMillis: Long) {
        val deque = passwordChangeFailures[userId] ?: return
        synchronized(deque) {
            prune(deque, nowMillis - passwordChangeWindowMillis)
            if (deque.size >= maxPasswordChangeFailuresPerWindow) {
                throw ApiException(
                    HttpStatusCode.TooManyRequests,
                    "비밀번호 변경 시도가 너무 많아요. 잠시 뒤에 다시 시도해 주세요.",
                )
            }
        }
    }

    fun recordPasswordChangeFailure(userId: String, nowMillis: Long) {
        val deque = passwordChangeFailures.computeIfAbsent(userId) { ArrayDeque() }
        synchronized(deque) {
            prune(deque, nowMillis - passwordChangeWindowMillis)
            deque.addLast(nowMillis)
        }
        if (passwordChangeFailures.size > 1000) {
            pruneMap(passwordChangeFailures, nowMillis - passwordChangeWindowMillis)
        }
    }

    fun clearPasswordChangeFailures(userId: String) {
        passwordChangeFailures.remove(userId)
    }

    fun checkAndRecordNoteCreate(userId: String, nowMillis: Long) {
        val deque = noteCreateBuckets.computeIfAbsent(userId) { ArrayDeque() }
        synchronized(deque) {
            prune(deque, nowMillis - noteCreateWindowMillis)
            if (deque.size >= maxNoteCreatesPerMinute) {
                throw ApiException(
                    HttpStatusCode.TooManyRequests,
                    "편지를 너무 빠르게 작성하고 있어요. 잠시 뒤에 다시 시도해 주세요.",
                )
            }
            deque.addLast(nowMillis)
        }
        if (noteCreateBuckets.size > 1000) {
            pruneMap(noteCreateBuckets, nowMillis - noteCreateWindowMillis)
        }
    }

    private fun prune(deque: ArrayDeque<Long>, cutoff: Long) {
        while (deque.isNotEmpty() && deque.first() < cutoff) {
            deque.removeFirst()
        }
    }

    private fun pruneMap(map: ConcurrentHashMap<String, ArrayDeque<Long>>, cutoff: Long) {
        val iterator = map.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            synchronized(entry.value) {
                prune(entry.value, cutoff)
                if (entry.value.isEmpty()) {
                    iterator.remove()
                }
            }
        }
    }
}
