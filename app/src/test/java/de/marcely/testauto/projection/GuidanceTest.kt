package de.marcely.testauto.projection

import org.junit.Assert.assertEquals
import org.junit.Test

class GuidanceTest {
    @Test
    fun saysTheRestAsTheDriverSeesIt() {
        assertEquals(RestOfTheWay(5072, "122.7", 2), RestOfTheWay.of(5072, 122_707, 1))
        assertEquals(RestOfTheWay(60, "850", 1), RestOfTheWay.of(60, 850, 1))
        assertEquals(RestOfTheWay(600, "10.0", 4), RestOfTheWay.of(600, 16_093, 6))
        assertEquals(RestOfTheWay(0, "", 0), RestOfTheWay.of(null, null, null))
    }
}
