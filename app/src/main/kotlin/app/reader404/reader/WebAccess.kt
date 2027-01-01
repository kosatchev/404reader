package app.reader404.reader

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Locale

/** Classify the address in the URL without DNS on the UI or WebView callback thread. */
internal data class WebAccess(val internet: Boolean = false, val local: Boolean = false) {
    val enabled: Boolean get() = internet || local

    fun allows(uri: Uri): Boolean =
        (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) && allowsHost(uri.host)

    fun allowsHost(host: String?): Boolean = when (destination(host)) {
        Destination.LOCAL -> local
        Destination.INTERNET -> internet
        null -> false
    }

    enum class Destination { INTERNET, LOCAL }

    companion object {
        const val INTERNET = "network"
        // This preference stays on this device. A folder profile must not opt in to LAN access.
        const val LOCAL = "local_network"

        fun granted(context: Context): Boolean =
            Build.VERSION.SDK_INT < 37 ||
                context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

        fun read(
            context: Context,
            prefs: SharedPreferences = context.getSharedPreferences("preferences", Context.MODE_PRIVATE),
        ): WebAccess = WebAccess(
            prefs.getBoolean(INTERNET, false),
            prefs.getBoolean(LOCAL, false) && granted(context),
        )

        private val numericLabel = Regex("(?i)(?:[0-9]+|0x[0-9a-f]+)")
        private val ipv6 = Regex("[0-9a-f:.]+")
        private val localSuffixes = listOf(".local", ".lan", ".home.arpa", ".localhost")

        fun destination(host: String?): Destination? {
            val name = host?.lowercase(Locale.ROOT)?.removeSuffix(".") ?: return null
            if (name.isEmpty() || name.length > 253 || name.any { it <= ' ' || it in "/\\@?#" }) return null
            if (':' in name) {
                val literal = name.removeSurrounding("[", "]").substringBefore('%')
                if (':' !in literal || !ipv6.matches(literal)) return null
                // Only numeric IPv6 literals reach getByName. IPv4-mapped addresses yield IPv4.
                val address = try {
                    InetAddress.getByName(literal)
                } catch (_: UnknownHostException) {
                    return null
                }
                return classify(address)
            }
            if ('[' in name || ']' in name || '%' in name) return null
            val labels = name.split('.')
            if (labels.any { it.isEmpty() }) return null
            if (labels.all(numericLabel::matches)) {
                // Refuse ambiguous abbreviated, octal and hexadecimal IPv4 spellings.
                if (labels.size != 4) return null
                val bytes = ByteArray(4)
                for ((i, part) in labels.withIndex()) {
                    val n = part.toIntOrNull() ?: return null
                    if (n !in 0..255 || n.toString() != part) return null
                    bytes[i] = n.toByte()
                }
                return classify(InetAddress.getByAddress(bytes))
            }
            return if (labels.size == 1 || localSuffixes.any(name::endsWith)) Destination.LOCAL
                else Destination.INTERNET
        }

        private fun classify(ip: InetAddress): Destination {
            val bytes = ip.address
            val uniqueLocal = bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc
            return if (uniqueLocal || ip.isSiteLocalAddress || ip.isLinkLocalAddress ||
                    ip.isLoopbackAddress || ip.isAnyLocalAddress || ip.isMulticastAddress)
                Destination.LOCAL else Destination.INTERNET
        }
    }
}
