package tv.myemby

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateCheckTest {
    @Test
    fun comparesVersions() {
        assertEquals(0, UpdateCheck.compare("0.7.0", "0.7.0"))
        assertEquals(1, UpdateCheck.compare("0.8.0", "0.7.0"))
        assertEquals(1, UpdateCheck.compare("0.7.1", "0.7.0"))
        assertEquals(-1, UpdateCheck.compare("0.7.0", "0.7.1"))
        assertEquals(1, UpdateCheck.compare("1.0", "0.9.9"))
    }

    @Test
    fun ignoresInvalidVersions() {
        val current = "0.7.0"
        val candidates = listOf("", "v", "not-a-version", "0.7.0", "0.6.9")
        assertEquals(null, candidates.firstOrNull { UpdateCheck.compare(it.removePrefix("v"), current) > 0 })
        assertNull(candidates.firstOrNull { it.removePrefix("v").firstOrNull()?.isDigit() == true &&
            UpdateCheck.compare(it.removePrefix("v"), current) > 0 })
    }
}
