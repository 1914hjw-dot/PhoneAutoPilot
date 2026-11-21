package com.phoneautopilot.core.common

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.inject.Inject

/**
 * Injectable clock defaulting to Asia/Seoul for deterministic NLU, policy, and TTL tests.
 */
interface AppClock {
    val zoneId: ZoneId

    fun nowMillis(): Long

    fun nowInstant(): Instant = Instant.ofEpochMilli(nowMillis())

    fun nowZoned(): ZonedDateTime = ZonedDateTime.ofInstant(nowInstant(), zoneId)

    fun asJavaClock(): Clock
}

/**
 * System clock implementation fixed to Asia/Seoul unless overridden.
 */
class SystemAppClock
@Inject
constructor() : AppClock {
    override val zoneId: ZoneId = ZoneId.of("Asia/Seoul")

    override fun nowMillis(): Long = System.currentTimeMillis()

    override fun asJavaClock(): Clock = Clock.system(zoneId)
}
