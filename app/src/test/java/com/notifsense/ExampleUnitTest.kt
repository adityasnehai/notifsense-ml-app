package com.notifsense

import com.notifsense.core.ContextPrediction
import org.junit.Test
import org.junit.Assert.*

class ExampleUnitTest {
    @Test
    fun contextPrediction_outOfRangeDefaultsToUnknown() {
        assertEquals(ContextPrediction.UNKNOWN, ContextPrediction.fromIndex(999))
    }
}
