package com.smscleaner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LearningTest {
    private val day = 24L * 60 * 60 * 1000

    @Test fun classifierLearnsAndRoundTrips() {
        val m = Classifier()
        assertEquals(0.0, m.pJunk(features("VM-SHOP", "sale")), 0.0)
        for (i in 0L until 20) {
            m.learn(i, features("VM-SHOPKART-S", "Flash sale ${i}0% off, click https://x.co"), "junk")
            m.learn(100 + i, features("+919876543210", "Are we meeting for dinner today"), "keep")
        }
        assertFalse(m.learn(0, setOf("x"), "junk"))
        assertTrue(m.pJunk(features("JD-SHOPKART", "Mega sale today https://y.co")) > 0.9)
        assertTrue(m.pJunk(features("+919876543210", "dinner at 8?")) < 0.1)

        val back = Classifier.parse(m.serialize())
        assertEquals(m.docs, back.docs)
        assertEquals(m.seen, back.seen)
        val t = features("VM-SHOPKART", "sale")
        assertEquals(m.pJunk(t), back.pJunk(t), 1e-9)
    }

    @Test fun learnerTurnsDeletionsIntoJunkAndSurvivorsIntoKeep() {
        val l = Learner(Classifier())
        val old = Sms(1, "AD-SPAM", "win prize")
        l.sync(listOf(old), now = 0, capped = false) // first run: pre-existing text never becomes keep
        l.sync(listOf(old), now = 30 * day, capped = false)
        assertEquals(0, l.model.docs["keep"])

        val friend = Sms(2, "+911111111111", "call me")
        val promo = Sms(3, "AD-PROMO", "offer now")
        l.sync(listOf(old, friend, promo), now = 31 * day, capped = false)
        l.sync(listOf(friend), now = 32 * day, capped = false) // user deleted old + promo elsewhere
        assertEquals(2, l.model.docs["junk"])
        l.sync(listOf(friend), now = 40 * day, capped = false) // friend survived 7+ days
        assertEquals(1, l.model.docs["keep"])
        assertTrue(l.snapshot.isEmpty())

        val restored = Learner.parseSnapshot(Learner(Classifier(), hashMapOf(5L to (9L to setOf("a", "b")))).serializeSnapshot())
        assertEquals(hashMapOf(5L to (9L to setOf("a", "b"))), restored)
    }

    @Test fun flagsOnlySendersYouDeletedFromOrPromotional() {
        val m = Classifier()
        for (i in 0L until 20) {
            m.learn(i, features("VM-SHOPKART-S", "sale offer $i"), "junk")
            m.learn(100 + i, features("+919876543210", "dinner $i"), "keep")
        }
        val seenBrand = features("JD-SHOPKART-S", "sale offer")
        val newBank = features("AD-MYBANK-S", "debited from account")
        val promo = features("AD-NEWSHOP-P", "sale offer")
        assertTrue(m.flags(seenBrand, m.pJunk(seenBrand)))
        assertFalse(m.flags(newBank, 0.99)) // never deleted from this bank: not pre-ticked
        assertTrue(m.flags(promo, 0.99))
    }

    @Test fun deletingAKeptTextRelabelsItAsJunk() {
        val m = Classifier()
        val t = features("AD-FOO-S", "hello")
        m.learn(1, t, "keep")
        assertFalse(m.learn(1, t, "junk")) // plain learning never flips a decision
        assertTrue(m.learn(1, t, "junk", relabel = true))
        assertEquals(1, m.docs["junk"]); assertEquals(0, m.docs["keep"])
        assertEquals(null, m.counts.getValue("keep")["brand:foo"])
        val back = Classifier.parse(m.serialize())
        assertEquals('j', back.labels[1L])
        assertEquals('?', Classifier.parse("seen\t7,8k\n").labels[7L])
    }

    @Test fun groupsBusinessSendersByBrand() {
        assertEquals("amazon", groupKey("VM-AMAZON-S"))
        assertEquals("amazon", groupKey("JD-AMAZON"))
        assertEquals("+919876543210", groupKey("+91 98765 43210"))
    }

    @Test fun cappedReadIsNotMistakenForDeletion() {
        val l = Learner(Classifier())
        l.sync(listOf(Sms(10, "a", "x"), Sms(5, "b", "y")), now = 0, capped = false)
        l.sync(listOf(Sms(10, "a", "x")), now = 1, capped = true) // id 5 fell outside the read window
        assertEquals(0, l.model.docs["junk"])
    }

    @Test fun sortsTextsIntoConfidenceGroups() {
        assertEquals(listOf("99%+", "90%+", "75%+", "50%+", "Under 50%"), (0..CONFIDENCE_TIERS.size).map { tierLabel(it) })
        assertEquals(0, confidenceTier(1.0))
        assertEquals(0, confidenceTier(0.99))
        assertEquals(1, confidenceTier(0.989))
        assertEquals(1, confidenceTier(0.90))
        assertEquals(2, confidenceTier(0.899))
        assertEquals(3, confidenceTier(0.5))
        assertEquals(4, confidenceTier(0.49))
        assertEquals(4, confidenceTier(0.0)) // untrained model scores everything 0
    }

    @Test fun preselectsOnlyTheNinetyPlusGroups() {
        assertTrue(preselected(0.995)); assertTrue(preselected(0.90))
        assertFalse(preselected(0.899)); assertFalse(preselected(0.0))
        // every pre-ticked text sits in a 90%+ group, and every 90%+ group is pre-ticked
        for (p in listOf(0.0, 0.3, 0.5, 0.75, 0.8999, 0.9, 0.95, 0.99, 1.0))
            assertEquals(confidenceTier(p) <= 1, preselected(p))
    }

    @Test fun selectAllWhileSearchingPicksOnlyMatches() {
        val all = listOf(1L, 2L, 3L, 4L)
        val (c, t) = selectAllTargets(searching = true, allConvos = all, matchedConvos = listOf(2L), matchedTexts = listOf(10L, 11L))
        assertEquals(setOf(2L), c)          // never the whole inbox
        assertEquals(setOf(10L, 11L), t)
        val (c2, t2) = selectAllTargets(searching = false, allConvos = all, matchedConvos = listOf(2L), matchedTexts = listOf(10L))
        assertEquals(all.toSet(), c2)
        assertTrue(t2.isEmpty())
    }

    @Test fun learningFileRoundTripsAndRejectsOtherFiles() {
        val m = Classifier()
        m.learn(1, features("AD-OTP-S", "Your OTP is 1234"), "junk")
        m.learn(2, features("+911111111111", "see you soon"), "keep")
        val l = Learner(m, hashMapOf(5L to (9L to setOf("w:hello", "kind:phone"))))
        val packed = LearningFile.pack(l.model.serialize(), l.serializeSnapshot())
        val (ms, ss) = LearningFile.unpack(packed)!!
        val back = Classifier.parse(ms)
        assertEquals(m.docs, back.docs)
        assertEquals(m.labels, back.labels)
        assertEquals(l.snapshot, Learner.parseSnapshot(ss))
        assertEquals(LearningFile.unpack(packed), LearningFile.unpack(packed.replace("\n", "\r\n"))) // edited on Windows
        assertEquals(null, LearningFile.unpack("hello"))
        assertEquals(null, LearningFile.unpack(""))
    }
}
