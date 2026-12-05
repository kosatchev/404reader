package app.reader404.ui

import android.content.Intent
import app.reader404.MainActivity
import app.reader404.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [ActivityTest.Workers::class])
internal class AppSupportTest {
    @get:org.junit.Rule val readerUi = ReaderUiRule()

    @Test fun ratingOpensTheProjectAndFeedbackAddressesTheAuthorWithTheCurrentVersion() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val app = controller.get()
            AppSupport.rate(app)
            val rating = shadowOf(app).nextStartedActivity
            assertEquals(Intent.ACTION_VIEW, rating.action)
            assertEquals("https://github.com/kosatchev/404reader", rating.dataString)
            AppSupport.feedback(app)
            val feedback = shadowOf(app).nextStartedActivity
            assertEquals(Intent.ACTION_SENDTO, feedback.action)
            assertTrue(feedback.dataString!!.startsWith("mailto:kosatchev@yandex.com?subject="))
            assertEquals("404reader ${app.s(R.string.app_version)}", feedback.getStringExtra(Intent.EXTRA_SUBJECT))
            assertEquals(feedback.getStringExtra(Intent.EXTRA_SUBJECT),
                android.net.Uri.decode(feedback.dataString!!.substringAfter("?subject=")))
        } finally { controller.pause().stop().destroy() }
    }
}
