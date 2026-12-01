package app.reader404.formats

import app.reader404.R

internal enum class PdfReadMode(@JvmField val id: String, @JvmField val label: Int) {
    CONTINUOUS("continuous", R.string.pdf_mode_continuous),
    PAGED("paged", R.string.pdf_mode_paged);

    companion object {
        @JvmStatic fun from(id: String?): PdfReadMode = if (id == "paged") PAGED else CONTINUOUS
    }
}
