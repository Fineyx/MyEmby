package tv.myemby

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.*
import org.junit.Test

class PhoneLoginTest {
    @Test fun parsesFormFields() {
        val parsed = parsePhoneForm("server=https%3A%2F%2Fmedia.example.com%2Femby&user=alice&password=p%26w%3D1")
        assertEquals(PhoneLogin("https://media.example.com/emby", "alice", "p&w=1"), parsed)
    }

    @Test fun rejectsBlankRequiredFields() {
        assertNull(parsePhoneForm("server=&user=alice&password=x"))
        assertNull(parsePhoneForm("server=https%3A%2F%2Fmedia.example.com&user=&password=x"))
        assertNull(parsePhoneForm(""))
    }

    @Test fun escapesHtmlValues() {
        assertEquals("a&amp;b&lt;c&gt;&quot;d&#39;", escapeHtml("a&b<c>\"d'"))
        val html = phoneFormHtml("tok123", "https://media.example.com/?a=1&b=2", "a\"b")
        assertTrue(html.contains("action=\"/tok123/submit\""))
        assertTrue(html.contains("value=\"https://media.example.com/?a=1&amp;b=2\""))
        assertTrue(html.contains("value=\"a&quot;b\""))
    }

    @Test fun generatesScannableQrMatrix() {
        val url = "http://192.168.1.20:43210/abcdef1234"
        val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 1, 1,
            mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.CHARACTER_SET to "UTF-8"))
        assertTrue(matrix.width >= 21)
        assertEquals(matrix.width, matrix.height)
        assertTrue(matrix.get(0, 0))
        assertFalse(matrix.get(7, 0))
    }
}
