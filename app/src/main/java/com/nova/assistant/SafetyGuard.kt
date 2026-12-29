package com.nova.assistant

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build

object SafetyGuard {

    // Banking, UPI aur Finance keywords (kisi bhi bank/UPI app ko automatic pakdega)
    private val bankingKeywords = listOf(
        "upi", "paytm", "phonepe", "paisa", "bhim", "bank", "yono", "icici", "hdfc",
        "axis", "kotak", "cred", "gpay", "wallet", "netbanking", "razorpay", "mobikwik"
    )

    // Ad band karne wale explicit button texts (taaki normal app dialogs band na hon)
    val adCloseKeywords = listOf(
        "skip ad", "skip video", "close ad", "close video"
    )

    fun isBankingOrSensitiveScreen(packageName: String, screenText: String): Boolean {
        val lowerPkg = packageName.lowercase()
        val lowerText = screenText.lowercase()

        if (bankingKeywords.any { lowerPkg.contains(it) }) return true

        return lowerText.contains("enter upi pin") ||
               lowerText.contains("upi pin") ||
               lowerText.contains("netbanking") ||
               lowerText.contains("enter password") ||
               lowerText.contains("cvv") ||
               lowerText.contains("debit card") ||
               lowerText.contains("credit card")
    }

    /**
     * Android System se directly check karta hai ki khula hua app koi GAME hai ya nahi (chahe koi bhi game ho)
     */
    fun isGameApp(context: Context, packageName: String): Boolean {
        return try {
            val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appInfo.category == ApplicationInfo.CATEGORY_GAME
            } else {
                @Suppress("DEPRECATION")
                (appInfo.flags and ApplicationInfo.FLAG_IS_GAME) != 0
            }
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }
}
