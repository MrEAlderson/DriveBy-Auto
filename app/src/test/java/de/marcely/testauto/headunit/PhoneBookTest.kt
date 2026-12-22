package de.marcely.testauto.headunit

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneBookTest {
    @Test
    fun readsEntriesWithAndWithoutThePhoneBeforeThem() {
        for (texts in listOf(listOf("a1b2", "Anna", "+49170"), listOf("Anna", "+49170"))) {
            val entry = FytEntries.contact(texts)!!
            assertEquals("Anna" to "+49170", entry.name to entry.number)
        }
        val call = FytEntries.call(listOf("a1b2", "Anna", "+49170", "2026/12/21 23:19:48"))!!
        assertEquals(call, FytEntries.call(listOf("Anna", "+49170", "2026/12/21 23:19:48")))
        assertEquals("Anna" to "+49170", call.name to call.number)
        assertEquals(null, FytEntries.call(listOf("a1b2", "Anna", "+49170", "")))
    }

    @Test
    fun gathersNumbersByName() {
        val people = PhoneBook.byName(listOf(
            PhoneBook.Entry("Anna ", "+49 170 1"), PhoneBook.Entry("Ben", "030/22"),
            PhoneBook.Entry("Anna", "+491701"), PhoneBook.Entry("Anna", "5"),
            PhoneBook.Entry("", "7"), PhoneBook.Entry("Nobody", " "),
        ))
        assertEquals(mapOf("Anna" to setOf("+491701", "5"), "Ben" to setOf("03022")), people)
    }
}
