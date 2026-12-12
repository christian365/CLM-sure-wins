package com.example

import com.example.data.VipCodeManager
import com.example.data.VipCodeValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class VipCodeManagerTest {

    private val testSecret = "TEST_SECRET_2026"

    private fun futureYyMmDd(daysAhead: Int): Pair<String, Long> {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            add(Calendar.DAY_OF_YEAR, daysAhead)
        }
        val yy = String.format("%02d", cal.get(Calendar.YEAR) % 100)
        val mm = String.format("%02d", cal.get(Calendar.MONTH) + 1)
        val dd = String.format("%02d", cal.get(Calendar.DAY_OF_MONTH))
        return "$yy$mm$dd" to System.currentTimeMillis()
    }

    @Test
    fun validCode_forMatchingMalawiPhoneFormats_succeeds() {
        val (expiryDate, now) = futureYyMmDd(30)
        val code = VipCodeManager.generateCode("0992848737", expiryDate, testSecret)

        val resLocal = VipCodeManager.verifyCode(code, "0992848737", now, testSecret)
        val resIntl = VipCodeManager.verifyCode(code.lowercase().replace("-", ""), "+265992848737", now, testSecret)

        assertTrue(resLocal is VipCodeValidationResult.Valid)
        assertTrue(resIntl is VipCodeValidationResult.Valid)
    }

    @Test
    fun validCode_usedByDifferentPhone_isRejected() {
        val (expiryDate, now) = futureYyMmDd(30)
        val code = VipCodeManager.generateCode("0992848737", expiryDate, testSecret)

        val result = VipCodeManager.verifyCode(code, "0886818338", now, testSecret)
        assertTrue(result is VipCodeValidationResult.Invalid)
    }

    @Test
    fun expiredCode_isRejected() {
        val (expiredDate, now) = futureYyMmDd(-2)
        val code = VipCodeManager.generateCode("0992848737", expiredDate, testSecret)

        val result = VipCodeManager.verifyCode(code, "0992848737", now, testSecret)
        assertTrue(result is VipCodeValidationResult.Invalid)
    }

    @Test
    fun tamperedCode_isRejected() {
        val (expiryDate, now) = futureYyMmDd(30)
        val code = VipCodeManager.generateCode("0992848737", expiryDate, testSecret)
        val tampered = code.dropLast(1) + if (code.last() == 'A') 'B' else 'A'

        val result = VipCodeManager.verifyCode(tampered, "0992848737", now, testSecret)
        assertTrue(result is VipCodeValidationResult.Invalid)
    }

    @Test
    fun normalizePhone_matchesLocalAndInternational() {
        assertEquals("992848737", VipCodeManager.normalizePhone("0992848737"))
        assertEquals("992848737", VipCodeManager.normalizePhone("+265 992 848 737"))
        assertEquals("992848737", VipCodeManager.normalizePhone("265992848737"))
    }
}
