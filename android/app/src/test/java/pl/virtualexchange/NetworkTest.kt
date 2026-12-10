package pl.virtualexchange

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.virtualexchange.data.insecureRemote

class NetworkTest {
    @Test fun localAndTailscaleAreFine() {
        listOf("http://192.168.1.20:8000/", "10.0.2.2:8000", "http://172.20.0.5", "http://100.101.5.7:8000",
            "http://moj-pc.tail1234.ts.net:8000", "http://localhost:8000", "http://[fd12::1]:8000", "https://1-2-3-4.sslip.io/", "")
            .forEach { assertFalse(it, insecureRemote(it)) }
    }

    @Test fun plainHttpToInternetIsFlagged() {
        listOf("http://130.61.10.20:8000/", "http://gra.example.com", "150.230.1.1:8000", "http://1-2-3-4.sslip.io/", "http://fdserver.pl")
            .forEach { assertTrue(it, insecureRemote(it)) }
    }
}
