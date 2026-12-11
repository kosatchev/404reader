package app.reader404.ui

import app.reader404.R

/** One archive-error vocabulary for document opening, page loading and page rendering. */
internal object ComicErrors {
    private val messages = mapOf(
        "comic_invalid" to R.string.comic_invalid,
        "comic_unsupported" to R.string.comic_invalid,
        "comic_limit" to R.string.comic_limit,
        "comic_password" to R.string.comic_password,
        "comic_volumes" to R.string.comic_volumes,
        "comic_empty" to R.string.comic_empty,
    )

    fun message(reason: String?): Int? = reason?.let(messages::get)
    fun reason(failure: Throwable): String? = failure.message?.takeIf(messages::containsKey)
}
