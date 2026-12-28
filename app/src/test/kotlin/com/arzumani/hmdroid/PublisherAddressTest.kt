package com.arzumani.hmdroid

import org.junit.Assert.*
import org.junit.Test

class PublisherAddressTest {
    @Test fun onlyAPlainHttpsAddressOpensOutside() {
        assertEquals("news.invalid", publisherAddress("https://news.invalid/a?b=1#c")?.host)
        for (refused in listOf(null, "", "http://news.invalid/a", "javascript:alert(1)", "https:///a", "https://user:word@news.invalid/", "intent://x#Intent;end", "https://news invalid/"))
            assertNull(refused, publisherAddress(refused))
    }
}
