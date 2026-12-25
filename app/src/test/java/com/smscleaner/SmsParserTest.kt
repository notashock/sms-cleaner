package com.smscleaner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Made-up texts in the wording Indian banks, couriers and travel services use. */
class SmsParserTest {
    private fun p(body: String, sender: String = "VM-HDFCBK-S") = SmsParser.parse(sender, body)
    private fun money(body: String) = p(body) as Parsed.Money
    private fun otp(body: String, sender: String = "VM-HDFCBK-S") = p(body, sender) as Parsed.Otp

    private fun checkMoney(body: String, paise: Long, credit: Boolean, party: String?, account: String?) {
        val m = money(body)
        assertEquals(body, listOf(paise, credit, party, account), listOf(m.paise, m.credit, m.party, m.account))
    }

    @Test fun formatsRupeesTheIndianWay() {
        assertEquals("₹0.50", rupees(50))
        assertEquals("₹999", rupees(99900))
        assertEquals("₹1,000", rupees(100000))
        assertEquals("₹12,34,567.05", rupees(123456705))
    }

    @Test fun otps() {
        assertEquals(Parsed.Otp("482913", null, 10), otp("482913 is your OTP. Valid for 10 minutes. Do not share it."))
        assertEquals(Parsed.Otp("482913", "₹1,499 at AMAZON", null),
            otp("OTP for txn of Rs 1,499.00 at AMAZON on card XX1234 is 482913. Do not share OTP."))
        assertEquals("7731", otp("Your Flipkart delivery: share OTP 7731 with the agent").code)
        assertEquals("123456", otp("Your WhatsApp code: 123-456. Don't share this code").code)
        assertEquals("904417", otp("G-904417 is your Google verification code.", "+919812345678").code)
        assertEquals("551200", otp("Use 551200 to verify your number").code)
        assertEquals("4821", otp("Your One Time Password is: 4821").code)
        assertEquals(1440, otp("123456 is your verification code, valid for 24 hours").validMinutes)
    }

    @Test fun mentionsOfOtpAreNotOtps() {
        val m = money("Rs.500.00 debited from A/c XX1234 on 12-12-25 to VPA shop@ybl. UPI Ref 534512345678. Never share OTP or PIN. Call 18001234")
        assertEquals(50000, m.paise)
        assertNull(p("We never ask for your OTP. Report fraud to 1930."))
        assertNull(p("Bank will never ask OTP for card 1234"))
    }

    @Test fun debits() {
        checkMoney("Sent Rs.500.00\nFrom HDFC Bank A/C *1234\nTo SWIGGY\nOn 12/12/25\nRef 534512345678\nNot You? Call 18002586161", 50000, false, "SWIGGY", "1234")
        checkMoney("Spent Rs.1,249.50 On HDFC Bank Card 4321 At AMAZON On 2025-12-12:10:20:30.Not You? To Block call 1800", 124950, false, "AMAZON", "4321")
        checkMoney("ICICI Bank Acct XX123 debited for Rs 240.00 on 12-Dec-25; ZOMATO credited. UPI:534512345678. Call 18002662 for dispute.", 24000, false, "ZOMATO", "123")
        checkMoney("INR 899.00 spent using ICICI Bank Card XX9001 on 12-Dec-25 on MYNTRA. Avl Limit: INR 1,00,000.00.", 89900, false, null, "9001")
        checkMoney("Dear UPI user A/C X4321 debited by 20.0 on date 12Dec25 trf to RAJU TEA STALL Refno 534512345678. If not u? call 1800111109. -SBI", 2000, false, "RAJU TEA STALL", "4321")
        checkMoney("INR 320.00 debited\nA/c no. XX7788\n12-12-25, 10:20:30\nUPI/P2M/534512345678/BLINKIT\nNot you? SMS BLOCKUPI", 32000, false, "BLINKIT", "7788")
        checkMoney("Sent Rs.75.00 from Kotak Bank AC X5566 to metro@ybl on 12-12-25.UPI Ref 534512345678.", 7500, false, "metro@ybl", "5566")
        checkMoney("INR 2000 debited from A/c no. XX3423 on 05-02-19 07:27:11 IST at ECS PAY. Avl Bal- INR 2343.23.", 200000, false, "ECS PAY", "3423")
        checkMoney("Rs.5000 withdrawn from A/c XX1234 at ATM MG ROAD on 12-12-25. Avl Bal Rs.8,200.10", 500000, false, "ATM MG ROAD", "1234")
        assertEquals(820010L, money("Rs.5000 withdrawn from A/c XX1234 at ATM MG ROAD on 12-12-25. Avl Bal Rs.8,200.10").balancePaise)
    }

    @Test fun credits() {
        checkMoney("Credit Alert!\nRs.2500.00 credited to HDFC Bank A/c XX1234 on 12-12-25 from VPA asha@okaxis (UPI 534512345678)", 250000, true, "asha@okaxis", "1234")
        checkMoney("Received Rs.100.00 in your Kotak Bank AC X5566 from ravi@ybl on 12-12-25.UPI Ref:534512345678.", 10000, true, "ravi@ybl", "5566")
        checkMoney("Your A/c XX1234 is credited with INR 50,000.00 on 30-11-25 by NEFT. Avl Bal INR 62,540.00", 5000000, true, null, "1234")
        val refund = money("Refund of Rs 350.00 credited to your card ending 4321 from MYNTRA on 12-12-25")
        assertTrue(refund.credit && refund.counts)
    }

    @Test fun moreBankWordings() {
        val bob = money("Rs.500 Dr. from A/C XXXXXX1234 and Cr. to swiggy@ybl. Ref:534512345678. AvlBal:Rs8200.10(2025:12:12 10:20:30).")
        assertEquals(listOf(50000L, false, "swiggy@ybl", 820010L), listOf(bob.paise, bob.credit, bob.party, bob.balancePaise))
        checkMoney("Your a/c no. XXXXXXXX1234 is credited by Rs.500.00 on 12-12-25 by a/c linked to mobile 9XXXXXX999-ASHA (IMPS Ref no 534512345678).-SBI", 50000, true, null, "1234")
        checkMoney("Dear SBI User, your A/c X1234-credited by Rs.500 on 12Dec25 transfer from RAVI KUMAR Ref No 534512345678 -SBI", 50000, true, "RAVI KUMAR", "1234")
    }

    @Test fun brandNames() {
        assertEquals("HDFC Bank", brandName("VM-HDFCBK-S"))
        assertEquals("ACTGRP", brandName("JD-ACTGRP"))
    }

    @Test fun chatFilters() {
        val shown = { a: String, n: Int -> ChatFilter.values().filter { it.shows(a, n) }.map { it.name } }
        assertEquals(listOf("ALL", "PEOPLE"), shown("+91 98123 45678", 0))
        assertEquals(listOf("ALL", "UNREAD", "BUSINESS"), shown("VM-HDFCBK-S", 2))
        assertEquals(listOf("ALL", "BUSINESS"), shown("57575", 0))
    }

    @Test fun failedAndCardBillPaymentsDontCount() {
        val f = money("Your transaction of Rs 900 on card XX1234 at UBER was declined due to insufficient funds")
        assertTrue(f.failed); assertFalse(f.counts)
        assertFalse(money("Payment of Rs 5,000.00 has been received on your credit card XX4321 on 12-12-25").counts)
    }

    @Test fun promotionsAndPeopleStayPlain() {
        assertNull(p("Rs.500 credited to your game wallet! Play now and win big"))
        assertNull(p("Pre-approved loan of Rs 5,00,000 can be credited to your A/c XX1234 today. Apply now"))
        assertNull(p("Order now and get 50% off with free delivery!", "VM-ZOMATO-P"))
        assertNull(p("Rs 500 debited from A/c XX1234 on 12-12-25", "VM-HDFCBK-P"))
        assertNull(p("Rs 9000 debited from A/c XX1234. Call this number to cancel", "+919812345678"))
        assertNull(p("ravi@ybl has requested Rs 500 from you via UPI. Ref 534512345678 will be debited on approval").let { it as? Parsed.Money })
        assertNull(p("Hey, are you coming to dinner?", "+919812345678"))
    }

    @Test fun bills() {
        assertEquals(Parsed.Bill("Credit card bill", 1245000, "28-12-2025", 62300, false),
            p("Your HDFC Bank Credit Card XX4321 statement is ready. Total due Rs.12,450.00 Min due Rs.623.00 Due date 28-12-2025"))
        assertEquals(Parsed.Bill("Electricity bill", 184000, "15-Dec-25", null, false),
            p("Your electricity bill for consumer no 12345678 is Rs 1840, due on 15-Dec-25. Pay online.", "VM-BESCOM-S"))
        val auto = p("Rs 199.00 will be debited from A/c XX1234 on 15-12-25 for Netflix. UPI Mandate") as Parsed.Bill
        assertEquals(listOf("Autopay Netflix", 19900L, "15-12-25"), listOf(auto.title, auto.paise, auto.due))
        val paid = p("Payment of Rs 499 received for your broadband bill. Thank you", "VM-ACTGRP-S") as Parsed.Bill
        assertTrue(paid.paid)
        assertEquals("Plan expiry", (p("Your Jio plan expires on 14-12-25. Recharge with Rs 299", "JX-JIOINF-S") as Parsed.Bill).title)
    }

    @Test fun orders() {
        fun o(b: String) = p(b, "VM-FLPKRT-S") as Parsed.Order
        assertEquals(2, o("Out for delivery: your order of Boat Earbuds will be delivered today by 7 PM. Track fkrt.co/x").step)
        assertEquals("Boat Earbuds", o("Your order for Boat Earbuds has been shipped and will be delivered by Monday.").item)
        assertEquals(3, o("Delivered: your package with AWB 1234567890 was delivered.").step)
        assertEquals("1234567890", o("Your shipment AWB No. 1234567890 is in transit").id)
        assertEquals(1, o("Your order OD123456789012 will be delivered by 14 Dec").step)
        assertEquals(0, o("Your order OD123456789012 is confirmed").step)
        assertNull(o("Your order OD123456789012 has been cancelled").step)
    }

    @Test fun trips() {
        assertEquals(Parsed.Trip("Train", "2412345678", "MMCT", "NDLS", "12951", "12-12-25", "17:00", "B4 · 32"),
            p("PNR:2412345678,TRN:12951,DOJ:12-12-25,3A,MMCT-NDLS,DP:17:00,Passenger+1,B4 32,Fare:2000,C Fee:17.7", "VM-IRCTCi-S"))
        assertEquals(Parsed.Trip("Flight", "ABC12D", "DEL", "BLR", "6E 2134", "12 Dec", "10:20", null),
            p("Your IndiGo flight 6E-2134 DEL-BLR on 12 Dec departs 10:20. PNR ABC12D. Web check-in is open", "VM-INDIGO-S"))
        assertEquals("GNWL 12", (p("PNR 2412345678 Train 12951 GNWL/12 not confirmed", "VM-IRCTCi-S") as Parsed.Trip).seat)
        assertNull(p("Check PNR STATUS on our app"))
    }

    @Test fun totalsCountAPaymentOnce() {
        val a = money("Sent Rs.500.00 from Kotak Bank AC X5566 to metro@ybl on 12-12-25.UPI Ref 534512345678.")
        val b = money("Rs.2500.00 credited to HDFC Bank A/c XX1234 from VPA asha@okaxis (UPI 999912345678)")
        assertEquals(50000L to 250000L, moneyTotals(listOf(a, a, b)))
        val noRef = a.copy(ref = null)
        assertEquals(100000L to 0L, moneyTotals(listOf(noRef, noRef)))
    }
}
