package app.reader404;

/** A zoomed-out overview temporarily shows the document grid in either reading mode. */
enum PdfReadMode {
  CONTINUOUS("continuous", R.string.pdf_mode_continuous),
  PAGED("paged", R.string.pdf_mode_paged);

  final String id;
  final int label;

  PdfReadMode(String id, int label) {
    this.id = id;
    this.label = label;
  }

  static PdfReadMode from(String id) {
    return "paged".equals(id) ? PAGED : CONTINUOUS;
  }
}
