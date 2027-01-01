package app.reader404.ui

import android.Manifest
import android.net.Uri
import android.os.Build
import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.WebAccess
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [ActivityTest.Workers::class])
internal class LocalNetworkPermissionTest {
    init {
        ShadowEnvironment.addExternalDir("primary")
    }

    @get:Rule val readerUi = ReaderUiRule()

    // The local Robolectric runtime predates Android 17. Exercise the version gate and
    // ActivityResult callbacks with simulated grants, without relying on a system dialog.
    private fun withAndroid17Permission(run: (MainActivity, Int, () -> Unit) -> Unit) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val app = controller.get()
        val original = Build.VERSION.SDK_INT
        try {
            shadowOf(app.application).denyPermissions(permission)
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 37)
            app.openFormatSettings()
            app.setBooleanPreference(WebAccess.INTERNET, true, true)
            assertNull(shadowOf(app).lastRequestedPermission)
            app.setBooleanPreference(WebAccess.LOCAL, true, true)
            val request = requireNotNull(shadowOf(app).lastRequestedPermission)
            assertArrayEquals(arrayOf(permission), request.requestedPermissions)
            assertFalse(app.prefs.getBoolean(WebAccess.LOCAL, false))
            run(app, request.requestCode) { controller.pause().resume() }
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", original)
            controller.pause().stop().destroy()
        }
    }

    private val permission = Manifest.permission.ACCESS_LOCAL_NETWORK

    @Test fun denialKeepsInternetAndGrantInSystemSettingsStillRequiresOptIn() {
        withAndroid17Permission { app, code, _ ->
            assertTrue(app.activityResultRegistry.dispatchResult(code, false))
            assertEquals(WebAccess(internet = true), app.webAccess)
            assertEquals(app.s(R.string.local_network_denied), (app.prompt as ReaderModal.Message).message)
            app.dismissPrompt()
            shadowOf(app.application).grantPermissions(permission)
            assertEquals(WebAccess(internet = true), app.webAccess)
            app.setBooleanPreference(WebAccess.LOCAL, true, true)
            assertEquals(WebAccess(true, true), app.server.access)
        }
    }

    @Test fun grantEnablesLocalAccessAndRevokingItClosesAccessOnResume() {
        withAndroid17Permission { app, code, resume ->
            val system = shadowOf(app.application)
            system.grantPermissions(permission)
            assertTrue(app.activityResultRegistry.dispatchResult(code, true))
            assertEquals(WebAccess(true, true), app.server.access)
            assertNull(app.server.intercept(Uri.parse("http://nas.local/")))
            app.setBooleanPreference(WebAccess.INTERNET, false, true)
            assertEquals(WebAccess(local = true), app.webAccess)
            system.denyPermissions(permission)
            assertFalse(app.webAccess.local)
            resume()
            assertFalse(app.server.access.enabled)
            assertFalse(app.prefs.getBoolean(WebAccess.LOCAL, false))
            assertEquals(403, app.server.intercept(Uri.parse("http://nas.local/"))?.statusCode)
        }
    }

    @Test fun documentDownloadsRecheckTheHostAfterALocalRedirect() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val app = controller.get()
        val target = app.cacheDir.resolve("loopback-test.epub")
        try {
            ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 5000
                val uri = Uri.parse("http://127.0.0.1:${server.localPort}/book.epub")
                app.setBooleanPreference(WebAccess.INTERNET, true, true)
                assertEquals("network", assertThrows(IOException::class.java) {
                    app.loader.copyBook(uri, target)
                }.message)
                app.setBooleanPreference(WebAccess.INTERNET, false, true)
                app.setBooleanPreference(WebAccess.LOCAL, true, true)
                val serve = FutureTask {
                    for (header in listOf("200 OK", "302 Found\r\nLocation: https://example.invalid/book.epub")) {
                        server.accept().use { socket ->
                            socket.soTimeout = 5000
                            val input = socket.getInputStream().bufferedReader()
                            assertTrue(input.readLine().startsWith("GET /book.epub "))
                            while (!input.readLine().isNullOrEmpty()) { /* consume HTTP headers */ }
                            socket.getOutputStream().write(
                                "HTTP/1.1 $header\r\nContent-Length: 4\r\nConnection: close\r\n\r\nbook".toByteArray()
                            )
                        }
                    }
                }
                Thread(serve, "reader-loopback-test").start()
                app.loader.copyBook(uri, target)
                assertEquals("book", target.readText())
                assertEquals("network", assertThrows(IOException::class.java) {
                    app.loader.copyBook(uri, target)
                }.message)
                serve.get(6, TimeUnit.SECONDS)
            }
        } finally {
            target.delete()
            controller.pause().stop().destroy()
        }
    }

    @Test fun oldAndroidNeedsNoRuntimeGrantAndRecreationKeepsIndependentSwitches() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val app = controller.get()
            app.setBooleanPreference(WebAccess.LOCAL, true, true)
            assertNull(shadowOf(app).lastRequestedPermission)
            controller.recreate()
            assertEquals(WebAccess(local = true), controller.get().server.access)
            controller.get().setBooleanPreference(WebAccess.LOCAL, false, true)
            assertEquals(WebAccess(), controller.get().webAccess)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
