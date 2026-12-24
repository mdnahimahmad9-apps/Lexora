package com.lexora.app

import com.lexora.app.voice.zonos.RamSnapshot
import com.lexora.app.voice.zonos.ZonosFallbackReason
import com.lexora.app.voice.zonos.ZonosNotificationEngine
import com.lexora.app.voice.zonos.ZonosRamGuardPolicy
import com.lexora.app.voice.zonos.ZonosRoutingPolicy
import com.lexora.app.voice.zonos.ZonosSpeechQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ZonosNotificationEnginePolicyTest {

    private val mb = ZonosRamGuardPolicy.MB

    // --- RAM Guard Policy ---

    @Test
    fun ramGuardAllowsColdLoadAtOrAboveThreshold() {
        val snap = RamSnapshot(
            availMemBytes = ZonosRamGuardPolicy.MIN_AVAILABLE_RAM_TO_LOAD_BYTES,
            totalMemBytes = 8_192L * mb,
            thresholdBytes = 256L * mb,
            lowMemory = false
        )
        assertTrue(ZonosRamGuardPolicy.canLoadEngine(snap, alreadyLoaded = false).allowed)
    }

    @Test
    fun ramGuardDeniesColdLoadBelowThreshold() {
        val snap = RamSnapshot(
            availMemBytes = ZonosRamGuardPolicy.MIN_AVAILABLE_RAM_TO_LOAD_BYTES - mb,
            totalMemBytes = 6_144L * mb,
            thresholdBytes = 256L * mb,
            lowMemory = false
        )
        val decision = ZonosRamGuardPolicy.canLoadEngine(snap, alreadyLoaded = false)
        assertFalse(decision.allowed)
        assertTrue(decision.reason.contains("Insufficient free RAM"))
    }

    @Test
    fun ramGuardUsesLowerFloorWhenAlreadyLoaded() {
        val snap = RamSnapshot(
            availMemBytes = 900L * mb,
            totalMemBytes = 4_096L * mb,
            thresholdBytes = 256L * mb,
            lowMemory = false
        )
        assertFalse(ZonosRamGuardPolicy.canLoadEngine(snap, alreadyLoaded = false).allowed)
        assertTrue(ZonosRamGuardPolicy.canLoadEngine(snap, alreadyLoaded = true).allowed)
    }

    @Test
    fun ramGuardDeniesWhenSystemReportsLowMemory() {
        val snap = RamSnapshot(
            availMemBytes = 4_096L * mb,
            totalMemBytes = 8_192L * mb,
            thresholdBytes = 256L * mb,
            lowMemory = true
        )
        assertFalse(ZonosRamGuardPolicy.canLoadEngine(snap, alreadyLoaded = false).allowed)
        assertFalse(ZonosRamGuardPolicy.canLoadEngine(snap, alreadyLoaded = true).allowed)
        assertFalse(ZonosRamGuardPolicy.canRunEmbeddingExtraction(snap).allowed)
    }

    @Test
    fun ramGuardDeniesWhenAtOrBelowSystemThreshold() {
        val snap = RamSnapshot(
            availMemBytes = 1_800L * mb,
            totalMemBytes = 8_192L * mb,
            thresholdBytes = 1_800L * mb,
            lowMemory = false
        )
        assertFalse(ZonosRamGuardPolicy.canLoadEngine(snap, alreadyLoaded = false).allowed)
        assertFalse(ZonosRamGuardPolicy.canRunEmbeddingExtraction(snap).allowed)
    }

    @Test
    fun ramGuardAllowsEmbeddingExtractionWithEnoughFreeRam() {
        val okSnap = RamSnapshot(availMemBytes = 600L * mb, thresholdBytes = 200L * mb)
        val lowSnap = RamSnapshot(availMemBytes = 400L * mb, thresholdBytes = 200L * mb)
        assertTrue(ZonosRamGuardPolicy.canRunEmbeddingExtraction(okSnap).allowed)
        assertFalse(ZonosRamGuardPolicy.canRunEmbeddingExtraction(lowSnap).allowed)
    }

    @Test
    fun trimMemoryIgnoresUiHiddenAndTrimsOnRealPressure() {
        assertFalse(ZonosRamGuardPolicy.shouldTrimMemory(5)) // TRIM_MEMORY_RUNNING_MODERATE
        assertFalse(ZonosRamGuardPolicy.shouldTrimMemory(ZonosRamGuardPolicy.TRIM_UI_HIDDEN))

        assertTrue(ZonosRamGuardPolicy.shouldTrimMemory(ZonosRamGuardPolicy.TRIM_RUNNING_LOW))
        assertTrue(ZonosRamGuardPolicy.shouldTrimMemory(ZonosRamGuardPolicy.TRIM_RUNNING_CRITICAL))
        assertTrue(ZonosRamGuardPolicy.shouldTrimMemory(ZonosRamGuardPolicy.TRIM_BACKGROUND))
        assertTrue(ZonosRamGuardPolicy.shouldTrimMemory(ZonosRamGuardPolicy.TRIM_MODERATE))
        assertTrue(ZonosRamGuardPolicy.shouldTrimMemory(ZonosRamGuardPolicy.TRIM_COMPLETE))
    }

    @Test
    fun idleUnloadTimerIsThreeMinutes() {
        assertEquals(180_000L, ZonosRamGuardPolicy.IDLE_UNLOAD_DELAY_MS)
    }

    // --- Routing & Fallback Policy ---

    @Test
    fun routingEvaluatesEligibilityInOrder() {
        assertEquals(
            ZonosFallbackReason.DISABLED_BY_USER,
            ZonosRoutingPolicy.evaluateEligibility(zonosEnabled = false, modelsReady = false, ramAllowed = false)
        )
        assertEquals(
            ZonosFallbackReason.MODELS_NOT_READY,
            ZonosRoutingPolicy.evaluateEligibility(zonosEnabled = true, modelsReady = false, ramAllowed = false)
        )
        assertEquals(
            ZonosFallbackReason.LOW_RAM,
            ZonosRoutingPolicy.evaluateEligibility(zonosEnabled = true, modelsReady = true, ramAllowed = false)
        )
        assertNull(
            ZonosRoutingPolicy.evaluateEligibility(zonosEnabled = true, modelsReady = true, ramAllowed = true)
        )
    }

    @Test
    fun fallbackTriggersOnErrorsButNotOnCancelOrEmpty() {
        assertFalse(ZonosRoutingPolicy.shouldFallbackToSystemTts(null))
        assertFalse(ZonosRoutingPolicy.shouldFallbackToSystemTts(ZonosFallbackReason.CANCELLED))
        assertFalse(ZonosRoutingPolicy.shouldFallbackToSystemTts(ZonosFallbackReason.EMPTY_TEXT))

        val errorReasons = listOf(
            ZonosFallbackReason.DISABLED_BY_USER,
            ZonosFallbackReason.MODELS_NOT_READY,
            ZonosFallbackReason.LOW_RAM,
            ZonosFallbackReason.VOICE_SAMPLING_FAILED,
            ZonosFallbackReason.EMBEDDING_EXTRACTION_FAILED,
            ZonosFallbackReason.NATIVE_LOAD_OR_INIT_FAILED,
            ZonosFallbackReason.SYNTHESIS_FAILED,
            ZonosFallbackReason.PLAYBACK_FAILED
        )
        for (reason in errorReasons) {
            assertTrue("Expected fallback for $reason", ZonosRoutingPolicy.shouldFallbackToSystemTts(reason))
        }
    }

    @Test
    fun urgentInterruptMatchesThresholdOrExplicitFlag() {
        assertFalse(ZonosRoutingPolicy.isUrgentInterrupt(50, explicitInterrupt = false))
        assertFalse(ZonosRoutingPolicy.isUrgentInterrupt(94, explicitInterrupt = false))
        assertTrue(ZonosRoutingPolicy.isUrgentInterrupt(95, explicitInterrupt = false))
        assertTrue(ZonosRoutingPolicy.isUrgentInterrupt(100, explicitInterrupt = false))
        assertTrue(ZonosRoutingPolicy.isUrgentInterrupt(10, explicitInterrupt = true))
    }

    @Test
    fun mixedTestSentenceContainsEnglishBanglaAndArabic() {
        val text = ZonosNotificationEngine.MIXED_TEST_SENTENCE
        assertTrue(text.any { it in 'A'..'Z' || it in 'a'..'z' })
        assertTrue(text.any { it in '\u0980'..'\u09FF' })
        assertTrue(text.any { it in '\u0600'..'\u06FF' })
    }

    // --- Priority Queue ---

    @Test
    fun queueOrdersByPriorityThenFifo() {
        val q = ZonosSpeechQueue<String>(maxCapacity = 8)
        q.enqueue("normal-1", priority = 50)
        q.enqueue("low-1", priority = 20)
        q.enqueue("urgent-1", priority = 100)
        q.enqueue("normal-2", priority = 50)
        q.enqueue("urgent-2", priority = 100)

        assertEquals("urgent-1", q.poll())
        assertEquals("urgent-2", q.poll())
        assertEquals("normal-1", q.poll())
        assertEquals("normal-2", q.poll())
        assertEquals("low-1", q.poll())
        assertNull(q.poll())
    }

    @Test
    fun queueInterruptDropsOnlyLowerPriorityEntries() {
        val q = ZonosSpeechQueue<String>(maxCapacity = 8)
        q.enqueue("low", priority = 20)
        q.enqueue("normal", priority = 50)
        q.enqueue("urgent-existing", priority = 95)

        val dropped = q.enqueue("urgent-new", priority = 95, interrupt = true)
        assertEquals(setOf("low", "normal"), dropped.toSet())
        assertEquals("urgent-existing", q.poll())
        assertEquals("urgent-new", q.poll())
        assertNull(q.poll())
    }

    @Test
    fun queueEnforcesBoundedCapacityByPriority() {
        val q = ZonosSpeechQueue<String>(maxCapacity = 2)
        assertTrue(q.enqueue("low", priority = 20).isEmpty())
        assertTrue(q.enqueue("normal", priority = 50).isEmpty())

        // Incoming lower/equal priority is dropped.
        assertEquals(listOf("low-2"), q.enqueue("low-2", priority = 20))
        // Incoming higher priority evicts the lowest queued entry.
        assertEquals(listOf("low"), q.enqueue("urgent", priority = 100))

        assertEquals("urgent", q.poll())
        assertEquals("normal", q.poll())
        assertNull(q.poll())
    }

    @Test
    fun queueClearReturnsAndRemovesAllEntries() {
        val q = ZonosSpeechQueue<String>(maxCapacity = 8)
        q.enqueue("a", priority = 50)
        q.enqueue("b", priority = 80)
        val removed = q.clear()
        assertEquals(2, removed.size)
        assertEquals(setOf("a", "b"), removed.toSet())
        assertTrue(q.isEmpty())
        assertEquals(0, q.size)
    }

    @Test
    fun queueIsThreadSafeUnderConcurrentAccess() {
        val q = ZonosSpeechQueue<Int>(maxCapacity = 1_000)
        val producers = 4
        val perProducer = 100
        val pool = Executors.newFixedThreadPool(producers)
        val done = CountDownLatch(producers)
        val droppedCount = AtomicInteger(0)

        for (p in 0 until producers) {
            pool.execute {
                try {
                    for (i in 0 until perProducer) {
                        val dropped = q.enqueue(p * perProducer + i, priority = 50)
                        droppedCount.addAndGet(dropped.size)
                    }
                } finally {
                    done.countDown()
                }
            }
        }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        pool.shutdown()

        var polled = 0
        while (q.poll() != null) polled++
        assertEquals(producers * perProducer, polled + droppedCount.get())
    }
}
