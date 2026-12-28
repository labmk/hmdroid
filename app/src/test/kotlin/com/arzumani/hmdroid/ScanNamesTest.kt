package com.arzumani.hmdroid

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ScanNamesTest {
    @Test fun namesHaveOneSuffixAndEmptyUsesTheDatedFallback() {
        assertEquals("Bill.pdf", ScanNames.normalize(" Bill.pdf.PDF "))
        assertEquals("Scan 29.11.2026.pdf", ScanNames.normalize(" .pdf ", LocalDate.of(2026,11,29)))
        assertEquals("Invoice 29.11.2026.pdf", ScanNames.suggested("Invoice", LocalDate.of(2026,11,29)))
        for (name in listOf("../bill", "a\\b", "line\nbreak", "\"quote")) assertNull(ScanNames.normalize(name))
    }
}
