package pl.virtualexchange.data

/**
 * Czy adres serwera to nieszyfrowane HTTP do internetu. W sieci domowej (192.168.x, 10.x, emulator) albo przez
 * Tailscale (100.64–127.x, *.ts.net – ruch i tak jest szyfrowany) to nie problem; do serwera w internecie
 * (np. Oracle) hasło i klucz API szłyby jawnym tekstem – wtedy trzeba https://.
 */
fun insecureRemote(url: String): Boolean {
    val u = url.trim().lowercase()
    if (u.isEmpty() || u.startsWith("https://")) return false
    val host = u.removePrefix("http://").substringBefore('/').substringBefore('?').let { h ->
        if (h.startsWith("[")) h.substringAfter('[').substringBefore(']') else h.substringBeforeLast(':', h)
    }
    if (host.isEmpty() || host == "localhost" || host.endsWith(".local") || host.endsWith(".lan") ||
        host.endsWith(".home.arpa") || host.endsWith(".ts.net")) return false
    // Adresy IPv6 (zawsze z dwukropkiem): pętla zwrotna, link-local i prywatne fc00::/7.
    if (':' in host && (host == "::1" || host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd"))) return false
    val p = host.split('.').map { it.toIntOrNull() }
    if (p.size == 4 && p.all { it != null && it in 0..255 }) {
        val (a, b) = p[0]!! to p[1]!!
        return !(a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) ||
            (a == 100 && b in 64..127) || (a == 169 && b == 254))
    }
    return true   // nazwa domeny przez http:// – publiczny serwer bez szyfrowania
}
