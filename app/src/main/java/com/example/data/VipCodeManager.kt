package com.example.data

import com.example.BuildConfig
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

sealed interface VipCodeValidationResult {
    data class Valid(val expiresAtEpochMillis: Long) : VipCodeValidationResult
    data class Invalid(val reason: String) : VipCodeValidationResult
}

object VipCodeManager {
    private const val SIGNATURE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val SIGNATURE_LENGTH = 6
    private const val MAX_VALIDITY_DAYS_MS = 35L * 24L * 60L * 60L * 1000L
    private val CODE_REGEX = Regex("^CLM-?(\\d{6})-?([A-HJ-NP-Z2-9]{6})$")

    fun normalizePhone(phone: String): String {
        val digits = phone.filter { it.isDigit() }
        return if (digits.length >= 9) digits.takeLast(9) else digits
    }

    fun generateCode(
        phoneNumber: String,
        expiryYyMmDd: String,
        secret: String = BuildConfig.VIP_CODE_SECRET,
    ): String {
        val normalizedPhone = normalizePhone(phoneNumber)
        val signature = computeSignature(normalizedPhone, expiryYyMmDd, secret)
        return "CLM-$expiryYyMmDd-$signature"
    }

    fun verifyCode(
        rawCode: String,
        registeredPhoneNumber: String,
        nowMillis: Long = System.currentTimeMillis(),
        secret: String = BuildConfig.VIP_CODE_SECRET,
    ): VipCodeValidationResult {
        if (secret.isBlank()) {
            return VipCodeValidationResult.Invalid(
                "VIP code verification secret is not configured in this build."
            )
        }

        val normalizedPhone = normalizePhone(registeredPhoneNumber)
        if (normalizedPhone.length < 7) {
            return VipCodeValidationResult.Invalid(
                "Your account phone number is invalid. Please register with a valid phone number."
            )
        }

        val cleanedCode = rawCode.trim().uppercase(Locale.US).replace(" ", "")
        val match = CODE_REGEX.matchEntire(cleanedCode)
            ?: return VipCodeValidationResult.Invalid(
                "Invalid code format. Expected format: CLM-YYMMDD-XXXXXX."
            )

        val expiryYyMmDd = match.groupValues[1]
        val providedSig = match.groupValues[2]

        val expiryEndOfDayMillis = parseEndOfDayUtcMillis(expiryYyMmDd)
            ?: return VipCodeValidationResult.Invalid("Invalid expiration date inside VIP code.")

        val expectedSig = computeSignature(normalizedPhone, expiryYyMmDd, secret)
        val sigMatches = MessageDigest.isEqual(
            expectedSig.toByteArray(Charsets.UTF_8),
            providedSig.toByteArray(Charsets.UTF_8),
        )
        if (!sigMatches) {
            return VipCodeValidationResult.Invalid(
                "This code does not match your registered phone number ($registeredPhoneNumber)."
            )
        }

        if (expiryEndOfDayMillis <= nowMillis) {
            return VipCodeValidationResult.Invalid(
                "This VIP code expired on ${formatExpiryDate(expiryEndOfDayMillis)}. Please renew your MWK 10,000 monthly subscription."
            )
        }

        if (expiryEndOfDayMillis > nowMillis + MAX_VALIDITY_DAYS_MS) {
            return VipCodeValidationResult.Invalid(
                "This VIP code's expiration window is invalid for a 30-day subscription."
            )
        }

        return VipCodeValidationResult.Valid(expiryEndOfDayMillis)
    }

    fun formatExpiryDate(epochMillis: Long): String {
        if (epochMillis <= 0L) return ""
        val formatter = SimpleDateFormat("dd MMM yyyy", Locale.US)
        return formatter.format(epochMillis)
    }

    private fun computeSignature(
        normalizedPhone: String,
        expiryYyMmDd: String,
        secret: String,
    ): String {
        val payload = "$secret|$normalizedPhone|$expiryYyMmDd"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(SIGNATURE_LENGTH)
        for (i in 0 until SIGNATURE_LENGTH) {
            val unsignedByte = digest[i].toInt() and 0xFF
            sb.append(SIGNATURE_ALPHABET[unsignedByte % SIGNATURE_ALPHABET.length])
        }
        return sb.toString()
    }

    private fun parseEndOfDayUtcMillis(yyMmDd: String): Long? {
        return runCatching {
            val sdf = SimpleDateFormat("yyMMdd", Locale.US).apply {
                isLenient = false
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val parsedDate = sdf.parse(yyMmDd) ?: return null
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                time = parsedDate
                set(Calendar.HOUR_OF_DAY, 23)
                set(Calendar.MINUTE, 59)
                set(Calendar.SECOND, 59)
                set(Calendar.MILLISECOND, 999)
            }
            cal.timeInMillis
        }.getOrNull()
    }
}
