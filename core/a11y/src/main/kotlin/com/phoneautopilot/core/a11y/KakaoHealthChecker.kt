package com.phoneautopilot.core.a11y

import com.phoneautopilot.core.model.KakaoHealthStatus

/**
 * Abstraction for verifying KakaoTalk UI selector compatibility without tight feature coupling.
 */
interface KakaoHealthChecker {
    suspend fun runSelfTest(): KakaoHealthStatus
}
