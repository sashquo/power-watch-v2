package com.example.powerwatch
import org.junit.Test
import org.junit.Assert.*
class PowerDetectorTest {
    @Test fun startupHasNoTransitionAlert() { assertEquals("startup",PowerDetector().observe(false,0,10)?.kind) }
    @Test fun shortBounceIsIgnored() { val d=PowerDetector();d.observe(true,0,0);assertNull(d.observe(false,1,1));assertNull(d.observe(true,3000,3000));assertNull(d.observe(true,15000,15000));assertEquals(true,d.confirmed) }
    @Test fun transitionUsesFirstObservationAndMonotonicDebounce() {
        val d=PowerDetector();d.observe(true,0,0);d.observe(false,100,50000)
        assertNull(d.observe(false,11000,-10000));val e=d.observe(false,12100,-10000)
        assertEquals("transition",e?.kind);assertEquals(50000L,e?.observedAt);assertEquals(false,e?.on)
        assertNull(d.observe(false,25000,1000))
    }
    @Test fun returningFromReserveStartsANewBaselineInsteadOfPublishingAnOldTransition() {
        val detector = PowerDetector()
        detector.observe(true, 0, 0)
        assertNull(detector.observe(false, 100, 100))

        detector.reset()
        assertEquals(PowerDetector.Event("startup", false, 20_000), detector.observe(false, 20_000, 20_000))
        assertNull(detector.observe(false, 25_000, 25_000))
    }
}
