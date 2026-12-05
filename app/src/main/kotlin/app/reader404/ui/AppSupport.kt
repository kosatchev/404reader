package app.reader404.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import app.reader404.MainActivity
import app.reader404.R

internal object AppSupport {
    fun rate(app: MainActivity) = open(app, Intent(Intent.ACTION_VIEW,
        Uri.parse("https://github.com/kosatchev/404reader")))

    fun feedback(app: MainActivity) {
        val subject = "404reader ${app.s(R.string.app_version)}"
        open(app, Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:kosatchev@yandex.com?subject=" + Uri.encode(subject)))
            .putExtra(Intent.EXTRA_SUBJECT, subject))
    }

    private fun open(app: MainActivity, intent: Intent) {
        try { app.startActivity(intent) }
        catch (_: ActivityNotFoundException) { app.toast(R.string.no_handler) }
    }
}
