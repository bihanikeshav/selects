package app.selects.mobile.cleanup

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoNotesTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val taken = LocalDate.of(2026, 3, 10)
    private val takenMs = taken.atStartOfDay(zone).toInstant().toEpochMilli()
    private fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    @Test
    fun readsDatesTheIndianWay() {
        assertEquals(listOf(LocalDate.of(2026, 3, 12)), PhotoNotes.dates("Journey date 12/03/2026", taken))
        assertEquals(listOf(LocalDate.of(2026, 3, 25)), PhotoNotes.dates("valid on 03/25/26", taken))
        assertEquals(listOf(LocalDate.of(2026, 4, 2)), PhotoNotes.dates("Departs 2 Apr 2026, 06:10", taken))
        assertEquals(listOf(LocalDate.of(2026, 4, 2)), PhotoNotes.dates("Thu, Apr 2", taken))
        // A birth date or a far expiry says nothing about this photo.
        assertTrue(PhotoNotes.dates("DOB 14/08/1995", taken).isEmpty())
    }

    @Test
    fun aTicketIsDoneTwoDaysAfterTheTrip() {
        val u = PhotoNotes.useful("BOARDING PASS  PNR X7Y2  Flight 6E 213  14 Mar 2026  Gate 22", emptyMap(), takenMs, zone)!!
        assertEquals("Ticket", u.what)
        assertEquals(LocalDate.of(2026, 3, 16), day(u.until))
    }

    @Test
    fun codesPaymentsAndReceiptsHaveTheirOwnLife() {
        assertEquals(LocalDate.of(2026, 3, 11), day(PhotoNotes.useful("Your OTP is 482913", emptyMap(), takenMs, zone)!!.until))
        assertEquals("Payment", PhotoNotes.useful("Paid to Ravi ₹450 UPI transaction ID 6112", emptyMap(), takenMs, zone)!!.what)
        assertEquals("Receipt", PhotoNotes.useful("TAX INVOICE  Subtotal 820  GST 41", emptyMap(), takenMs, zone)!!.what)
        assertNull(PhotoNotes.useful("Lovely evening at the beach", emptyMap(), takenMs, zone))
    }

    @Test
    fun idsAndCardsAreSensitiveAndNeverExpire() {
        assertEquals(listOf("Aadhaar"), PhotoNotes.sensitive("Government of India  2341 2341 2346"))
        assertTrue(PhotoNotes.sensitive("2341 2341 2345").isEmpty())
        assertEquals(listOf("PAN"), PhotoNotes.sensitive("Permanent Account Number ABCPE1234F"))
        assertEquals(listOf("Card"), PhotoNotes.sensitive("VISA DEBIT 4111 1111 1111 1111 VALID THRU 08/29"))
        assertTrue(PhotoNotes.sensitive("Order 4111 1111 1111 1111").isEmpty())
        assertEquals(listOf("Passport"), PhotoNotes.sensitive("P<INDSHARMA<<RAVI<<<<<<<<<<"))
        assertEquals(listOf("Bank details"), PhotoNotes.sensitive("A/c No 123456789012 IFSC HDFC0001234"))
        assertNull(PhotoNotes.useful("Aadhaar 2341 2341 2346 issued 12/03/2026", emptyMap(), takenMs, zone))
    }

    @Test
    fun aChecksumAloneIsNotAnAadhaar() {
        // A UPI reference can pass the check digit; without the card's words it is a payment.
        assertTrue(PhotoNotes.sensitive("Paid to Ravi UPI transaction ID 2341 2341 2346").isEmpty())
        assertEquals(listOf("Aadhaar"), PhotoNotes.sensitive("Unique ldentification Authority of India  Enrolment No.: 1207/03651  S/O: Rohit"))
        assertTrue(PhotoNotes.sensitive("Documents needed: PAN card, Aadhaar, cancelled cheque").isEmpty())
        assertEquals(listOf("PAN"), PhotoNotes.sensitive("PAN CARD : RAVI : 04-06-2000 : EFUPB3811 M"))
        assertEquals(listOf("Driving licence"), PhotoNotes.sensitive("Driving License  License No.  DOB 04/06/2000  Aadhaar linked"))
    }

    @Test
    fun theTextMustSayWhatItIs() {
        // The image model calls scoreboards and job posts "payment"; the words decide.
        assertNull(PhotoNotes.useful("Player ZywOo K/D 1.31 Rating 1.22", mapOf("payment" to 0.9f), takenMs, zone))
        assertNull(PhotoNotes.useful("AI Engineer 787 applicants Remote", mapOf("receipt" to 0.9f), takenMs, zone))
        assertNull(PhotoNotes.useful("Paid to Ravi UPI transaction ID 6112", mapOf("chatshot" to 0.9f), takenMs, zone))
        assertEquals("Menu", PhotoNotes.useful("Paneer Paratha 80  Onion Kulcha 150  Gulab Jamun 70", mapOf("menu" to 0.9f), takenMs, zone)!!.what)
    }

    @Test
    fun recordsAreNeverDone() {
        assertNull(PhotoNotes.useful("Apollo  Patient: R  Investigation required  Total amount 1200", emptyMap(), takenMs, zone))
        assertNull(PhotoNotes.useful("Online Nonimmigrant Visa Application  Application ID AA00BV  invoice", emptyMap(), takenMs, zone))
        assertNull(PhotoNotes.useful("Account statement  Cheque  Balance 4,10,000  GST", emptyMap(), takenMs, zone))
        assertNull(PhotoNotes.useful("Total CTC 7,50,000  Fixed CTC  Subtotal", emptyMap(), takenMs, zone))
    }
}
