package snowdrop.server

import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

class ServerTimeService(
    private val clock: Clock = Clock.systemUTC(),
) {
    private val unlockLocalDateTime: LocalDateTime = LocalDateTime.of(2026, 12, 25, 9, 0, 0)
    private val replyUnlockLocalDateTime: LocalDateTime = LocalDateTime.of(2027, 1, 1, 0, 0, 0)

    fun nowInstant(): Instant = clock.instant()

    fun nowEpochMillis(): Long = clock.millis()

    fun unlockInstant(offsetMinutes: Int): Instant {
        val zoneOffset = ZoneOffset.ofTotalSeconds(offsetMinutes * 60)
        return unlockLocalDateTime.toInstant(zoneOffset)
    }

    fun unlockEpochMillis(offsetMinutes: Int): Long = unlockInstant(offsetMinutes).toEpochMilli()

    fun isUnlocked(offsetMinutes: Int): Boolean {
        return !nowInstant().isBefore(unlockInstant(offsetMinutes))
    }

    fun replyUnlockInstant(offsetMinutes: Int): Instant {
        val zoneOffset = ZoneOffset.ofTotalSeconds(offsetMinutes * 60)
        return replyUnlockLocalDateTime.toInstant(zoneOffset)
    }

    fun replyUnlockEpochMillis(offsetMinutes: Int): Long = replyUnlockInstant(offsetMinutes).toEpochMilli()

    fun isReplyUnlocked(offsetMinutes: Int): Boolean {
        return !nowInstant().isBefore(replyUnlockInstant(offsetMinutes))
    }
}
