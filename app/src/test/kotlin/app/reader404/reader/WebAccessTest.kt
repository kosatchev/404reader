package app.reader404.reader

import android.net.Uri
import app.reader404.formats.SiteServer
import app.reader404.storage.StorageAccess
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class WebAccessTest {
    private val internet = WebAccess(internet = true)
    private val lan = WebAccess(local = true)

    @Test fun privateAddressesAndLocalNamesWorkWithoutInternet() {
        for (host in listOf(
                "127.0.0.1", "localhost", "docs.localhost", "server", "Nas.LocAL.", "books.lan",
                "files.home.arpa", "10.0.0.1", "172.16.0.1", "172.31.255.255", "192.168.10.2",
                "169.254.1.1", "[::1]", "[fe80::20]", "[fc00::3]", "[FD12::a:4]", "[::ffff:192.168.5.8]",
            )) {
            val url = Uri.parse("http://$host:8080/a.html")
            assertTrue(host, lan.allows(url))
            assertFalse(host, internet.allows(url))
        }
    }

    @Test fun publicAddressesRequireInternetIncludingLocalLookingSubdomainsAndPaths() {
        for (host in listOf("example.org", "nas.local.example.org", "172.15.255.255", "172.32.0.0",
                "192.169.1.1", "203.0.113.1", "[2001:db8::1]")) {
            val url = Uri.parse("https://$host/nas.local?host=192.168.1.2")
            assertTrue(host, internet.allows(url))
            assertFalse(host, lan.allows(url))
        }
    }

    @Test fun noSwitchAllowsMalformedHostsOrNonWebSchemes() {
        for (url in listOf("http:///empty", "http://127.1", "https://0x7f000001", "http://2130706433",
                "http://127.000.0.1", "http://256.0.0.1", "file:///test", "content://server/file")) {
            assertFalse(url, WebAccess(true, true).allows(Uri.parse(url)))
        }
    }

    @Test fun siteAndServiceWorkerInterceptionSeparateAllFourModes() {
        val site = SiteServer(StorageAccess(RuntimeEnvironment.getApplication()))
        val lanUrl = Uri.parse("http://nas.local/cover.png")
        val webUrl = Uri.parse("https://example.org/font.woff")
        for (policy in listOf(WebAccess(), internet, lan, WebAccess(true, true))) {
            site.access = policy
            assertEquals(policy.local, site.intercept(lanUrl) == null)
            assertEquals(policy.internet, site.intercept(webUrl) == null)
            assertEquals(403, site.intercept(Uri.parse("content://other/file"))?.statusCode)
            assertEquals(403, site.intercept(Uri.parse("https://single.site.reader404.invalid/no-file"))?.statusCode)
        }
    }
}
