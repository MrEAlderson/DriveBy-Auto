package de.marcely.testauto.util

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ErrandTest {
    @Test fun answersOnceDone() {
        val errand = Errand { "yes" }
        Thread(errand).start()
        assertEquals("yes", errand.await(5_000, 0))
    }

    @Test fun givenUpBeforeItBeganIsNeverDone() {
        val runs = AtomicInteger()
        val errand = Errand { runs.incrementAndGet() }
        assertNull(errand.await(10, 10))
        errand.run()
        assertEquals(0, runs.get())
    }

    @Test fun underWayItsAnswerStillCounts() {
        val begun = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val errand = Errand {
            begun.countDown()
            goOn.await()
            "late"
        }
        Thread(errand).start()
        begun.await()
        Thread { Thread.sleep(100); goOn.countDown() }.start()
        assertEquals("late", errand.await(10, 5_000))
    }

    @Test fun runsOnlyOnce() {
        val runs = AtomicInteger()
        val errand = Errand { runs.incrementAndGet() }
        errand.run()
        errand.run()
        assertEquals(1, runs.get())
        assertEquals(1, errand.await(0, 0))
    }
}
