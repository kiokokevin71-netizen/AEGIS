package com.example.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import java.util.Locale
import kotlin.math.abs

object PriceFormatters {
    private const val TAG = "PriceFormatters"

    fun priceDecimalsFor(symbol: String?, pipSize: Double? = null): Int {
        val clean = symbol.orEmpty().trim().uppercase(Locale.US).removePrefix("FRX")
        return when {
            clean.contains("XAU") || clean.contains("XAG") || clean.contains("BTC") || clean.contains("ETH") -> 2
            clean.contains("JPY") -> 3
            clean == "EURUSD" || clean == "GBPUSD" || clean == "AUDUSD" ||
                clean == "NZDUSD" || clean == "USDCAD" || clean == "USDCHF" ||
                clean == "EURGBP" || clean == "EURCHF" || clean == "GBPCHF" -> 5
            pipSize != null && pipSize > 0.0 -> when {
                pipSize <= 0.0005 -> 5
                pipSize <= 0.005 -> 3
                pipSize <= 0.05 -> 2
                else -> 2
            }
            else -> 2
        }
    }

    fun formatPrice(price: Double?, symbol: String?, pipSize: Double? = null): String {
        if (price == null || !price.isFinite()) return "--"
        val decimals = priceDecimalsFor(symbol, pipSize)
        return String.format(Locale.US, "%.${decimals}f", price)
    }

    fun formatGroupedPrice(price: Double?, symbol: String?, pipSize: Double? = null): String {
        if (price == null || !price.isFinite()) return "--"
        val decimals = priceDecimalsFor(symbol, pipSize)
        return String.format(Locale.US, "%,.${decimals}f", price)
    }

    fun formatAtr(atr: Double?, symbol: String?, pipSize: Double? = null): String {
        if (atr == null || !atr.isFinite()) return "--"
        val decimals = priceDecimalsFor(symbol, pipSize)
        return String.format(Locale.US, "%.${decimals}f", atr)
    }

    fun formatSignedMoney(amount: Double, currency: String = "USD"): String {
        val safe = if (amount.isFinite()) amount else 0.0
        val sign = if (safe >= 0.0) "+" else "-"
        val prefix = if (currency.equals("USD", ignoreCase = true) || currency.isBlank()) {
            "$"
        } else {
            "${currency.trim().uppercase(Locale.US)} "
        }
        return "$sign$prefix${String.format(Locale.US, "%,.2f", abs(safe))}"
    }

    tailrec fun findActivity(context: Context): Activity? = when (context) {
        is Activity -> context
        is ContextWrapper -> findActivity(context.baseContext)
        else -> null
    }

    fun shareTextSafe(
        context: Context,
        text: String,
        subject: String = "AEGIS Live MT5 Trading Signal",
        chooserTitle: String = "Share MT5 Trading Signal"
    ): Boolean {
        return try {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
                putExtra(Intent.EXTRA_SUBJECT, subject)
            }
            val chooser = Intent.createChooser(sendIntent, chooserTitle)
            if (findActivity(context) == null) {
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to launch share chooser", t)
            runCatching {
                Toast.makeText(context.applicationContext, "No compatible sharing app available on device.", Toast.LENGTH_SHORT).show()
            }
            false
        }
    }

    fun openAppSettingsSafe(context: Context): Boolean {
        val activity = findActivity(context)
        val detailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(detailsIntent)
            true
        }.getOrElse { firstErr ->
            Log.w(TAG, "Failed opening app details settings, trying generic settings", firstErr)
            runCatching {
                val fallback = Intent(Settings.ACTION_SETTINGS).apply {
                    if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
                true
            }.getOrElse { secondErr ->
                Log.w(TAG, "Failed opening system settings", secondErr)
                runCatching {
                    Toast.makeText(context.applicationContext, "Unable to open system settings.", Toast.LENGTH_SHORT).show()
                }
                false
            }
        }
    }
}
