package pl.virtualexchange

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.virtualexchange.data.ServerDirectory
import pl.virtualexchange.data.ServerEntry
import java.io.File

class ServerDirectoryTest {
    @Test fun onlyHttpsAddressesAreAccepted() {
        assertEquals("https://gra.example.dpdns.org/", ServerDirectory.normalize(" https://gra.example.dpdns.org "))
        assertEquals("https://gra.example.org:8443/api/", ServerDirectory.normalize("HTTPS://Gra.Example.org:8443/api"))
        listOf(
            "http://gra.example.org/", "gra.example.org", "ftp://x.org", "https://", "https://user@x.org/",
            "https://x.org/?a=1", "https://x.org/#f", "https://x.org/../admin", "https://x.org//a", "https://-x.org/",
            "https://x.org:99999/", "https://x .org/", "javascript:alert(1)", "https://" + "a".repeat(200) + ".org/",
        ).forEach { assertNull(it, ServerDirectory.normalize(it)) }
    }

    @Test fun parseSkipsBadEntriesAndDuplicates() {
        val list = ServerDirectory.parse("""
            {"format": 1, "servers": [
              {"name": "Główny", "url": "https://gra.example.org", "note": "Europa"},
              {"name": "Duplikat", "url": "https://gra.example.org/"},
              {"name": "Bez szyfrowania", "url": "http://1.2.3.4:8000/"},
              "tekst zamiast obiektu",
              {"url": "https://zapas.example.org/"}
            ]}""".trimIndent())!!
        assertEquals(listOf(
            ServerEntry("Główny", "https://gra.example.org/", "Europa"),
            ServerEntry("zapas.example.org", "https://zapas.example.org/"),
        ), list)
        assertNull(ServerDirectory.parse("to nie JSON"))
        assertNull(ServerDirectory.parse("""{"format": 1}"""))
        assertEquals(emptyList<ServerEntry>(), ServerDirectory.parse("""{"servers": []}"""))
        // Nowszy format pliku: aplikacja czyta, co rozumie.
        assertEquals(1, ServerDirectory.parse("""{"format": 9, "servers": [{"url": "https://a.org", "extra": true}]}""")!!.size)
    }

    @Test fun statusAndNotice() {
        val text = """{"notice": " Serwer działa 16–23 ", "servers": [
            {"url": "https://a.org", "status": "OFF", "note": "wraca jutro"},
            {"url": "https://b.org", "status": "zepsuty"}]}"""
        val list = ServerDirectory.parse(text)!!
        assertEquals("off", list[0].status)
        assertEquals("", list[1].status)
        assertEquals("Serwer działa 16–23", ServerDirectory.notice(text))
        assertEquals("", ServerDirectory.notice("""{"servers": []}"""))
        assertEquals("", ServerDirectory.notice("zły"))
    }

    @Test fun orderPutsChosenAndLastWorkingFirst() {
        val a = ServerEntry("A", "https://a.org/"); val b = ServerEntry("B", "https://b.org/"); val c = ServerEntry("C", "https://c.org/")
        assertEquals(listOf(a, b, c), ServerDirectory.order(listOf(a, b, c), null, null))
        assertEquals(listOf(c, b, a), ServerDirectory.order(listOf(a, b, c), "https://c.org/", "https://b.org/"))
        // Adres, którego już nie ma na liście, jest pomijany.
        assertEquals(listOf(a, b, c), ServerDirectory.order(listOf(a, b, c), "https://stary.org/", null))
    }

    @Test fun repositoryListIsValid() {
        val file = listOf("../../public/servers.json", "public/servers.json").map(::File).first { it.exists() }
        val list = ServerDirectory.parse(file.readText())!!
        // Każdy wpis w pliku musi przejść walidację – inaczej aplikacja po cichu by go pominęła.
        val raw = org.json.JSONObject(file.readText()).getJSONArray("servers")
        assertEquals(raw.length(), list.size)
    }
}
