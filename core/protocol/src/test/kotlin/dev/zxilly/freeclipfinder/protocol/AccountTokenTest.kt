package dev.zxilly.freeclipfinder.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountTokenTest {
    @Test fun derivesTheTwentyCharacterPrefixAndLowercaseSha256() {
        assertEquals(
            "abcdefghijklmnopqrst622eab7e3d8ce04020c8a82ac3aaa90772a37ab6b365ec0d9509ed1a849ec546",
            deriveServiceToken("abcdefghijklmnopqrstXYZ==", "example.service")
        )
        assertNull(deriveServiceToken("abcdefghijklmnopqrs", "example.service"))
    }
}
