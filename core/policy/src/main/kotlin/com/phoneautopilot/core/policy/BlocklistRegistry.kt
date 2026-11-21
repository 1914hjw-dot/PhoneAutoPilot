package com.phoneautopilot.core.policy

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Maintains the hard-coded blocklist of sensitive financial, banking, stock, payment,
 * and authentication apps whose screens/packages must never be read or automated (§11.2, §11.5).
 */
@Singleton
class BlocklistRegistry @Inject constructor() {

    private val blockedPackages: Set<String> = setOf(
        // Payment & Fintech
        "com.kakaopay.app",
        "viva.republica.toss",
        "com.samsung.android.spay",
        "com.naverfin.payapp",
        "com.kftc.bankpay.android",
        "com.mobiletoong.travelwallet",
        // Major Korean Banks
        "com.kbstar.kbbank",
        "com.shinhan.sbanking",
        "com.wooribank.smart.npib",
        "com.hanabank.ebk.channel.android.hananbank",
        "nh.smart.banking",
        "com.ibk.android.ionebank",
        "com.kakaobank.channel",
        "com.kbankwith.smartbank",
        // Securities & Crypto
        "com.nhqv.mts",
        "com.kiwoom.heromts",
        "com.truefriend.neosmart",
        "com.miraeasset.trade",
        "com.samsungpop.android.mpop",
        "com.dunamu.exchange",
        "com.btckorea.bithumb",
        // Auth & OTP
        "com.sktelecom.tauth",
        "com.kt.ktauth",
        "com.lguplus.smartotp",
        "com.google.android.apps.authenticator2",
    )

    private val blockedPackagePrefixes: List<String> = listOf(
        "com.kbstar.",
        "com.shinhan.",
        "com.wooribank.",
        "com.hanabank.",
        "nh.smart.",
        "com.kakaopay.",
        "com.kakaobank.",
    )

    private val forbiddenActionKeywords: List<String> = listOf(
        "송금",
        "계좌이체",
        "이체해",
        "카카오페이 송금",
        "결제해",
    )

    fun isBlockedPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        if (packageName in blockedPackages) return true
        return blockedPackagePrefixes.any { packageName.startsWith(it) }
    }

    fun containsForbiddenFinancialIntent(text: String): Boolean {
        val compact = text.replace(" ", "")
        return forbiddenActionKeywords.any { compact.contains(it.replace(" ", "")) }
    }
}
