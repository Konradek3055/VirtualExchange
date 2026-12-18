package pl.virtualexchange

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.virtualexchange.data.UpdateCheck

class UpdateCheckTest {
    private val ok = """{"tag_name": "v0.10", "html_url": "https://github.com/Konradek3055/vxgra/releases/tag/v0.10",
        "assets": [{"browser_download_url": "https://github.com/Konradek3055/vxgra/releases/download/v0.10/VirtualExchange-0.10.apk"}]}"""

    @Test fun parsesRelease() {
        val r = UpdateCheck.parse(ok)!!
        assertEquals("0.10", r.version)
        assertEquals("https://github.com/Konradek3055/vxgra/releases/tag/v0.10", r.page)
        assertEquals("https://github.com/Konradek3055/vxgra/releases/download/v0.10/VirtualExchange-0.10.apk", r.apk)
    }

    @Test fun linksOutsideTheRepoAreIgnored() {
        val r = UpdateCheck.parse("""{"tag_name": "1.0", "html_url": "https://zly.example/x",
            "assets": [{"browser_download_url": "https://zly.example/VirtualExchange.apk"}]}""")!!
        assertEquals(UpdateCheck.RELEASES_PAGE, r.page)
        assertNull(r.apk)
        assertNull(UpdateCheck.parse("""{"tag_name": "nowa"}"""))
        assertNull(UpdateCheck.parse("""{"tag_name": "1.0", "draft": true}"""))
        assertNull(UpdateCheck.parse("""{"tag_name": "1.0", "prerelease": true}"""))
        assertNull(UpdateCheck.parse("nie json"))
    }

    @Test fun versionOrder() {
        assertTrue(UpdateCheck.newer("0.10", "0.9"))
        assertTrue(UpdateCheck.newer("1.0", "0.10"))
        assertFalse(UpdateCheck.newer("0.9", "0.9"))
        assertFalse(UpdateCheck.newer("0.9", "0.10"))
        assertTrue(UpdateCheck.newer("0.10.1", "0.10"))
    }
}
