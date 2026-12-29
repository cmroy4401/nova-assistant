package com.nova.assistant

object SafetyGuard {

    // 1. Banking aur UPI apps ki list (khulte hi Nova Grey Lock ho jayega)
    private val bankingPackages = setOf(
        "com.phonepe.app",
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "net.one97.paytm",
        "in.org.npci.upiapp", // BHIM
        "com.sbi.lotusintouch", // YONO SBI
        "com.csam.icici.bank.imobile",
        "com.snapwork.hdfc",
        "com.axis.mobile",
        "com.kotak.mobile.banking",
        "com.dreamplug.androidapp" // CRED
    )

    // 2. Games ki list (sirf khulenge, andar control nahi hoga)
    private val gamePackages = setOf(
        "com.supercell.clashofclans",
        "com.pubg.imobile",
        "com.dts.freefireth",
        "com.dts.freefiremax"
    )

    // 3. Ad band karne wale common button texts
    val adCloseKeywords = listOf(
        "skip ad", "skip", "close", "close ad", "no thanks", "dismiss", "✕", "✖", "×"
    )

    fun isBankingOrSensitiveScreen(packageName: String, screenText: String): Boolean {
        if (bankingPackages.contains(packageName.lowercase())) return true
        val lowerText = screenText.lowercase()
        return lowerText.contains("enter upi pin") ||
               lowerText.contains("upi pin") ||
               lowerText.contains("netbanking") ||
               lowerText.contains("enter password") ||
               lowerText.contains("cvv")
    }

    fun isGameApp(packageName: String): Boolean {
        return gamePackages.contains(packageName.lowercase())
    }
}
