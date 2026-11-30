package app.reader404;

import android.net.Uri;
import org.json.JSONObject;

final class DocRef {
  String uri, tree = "", path = "", name = "", title = "", mime = "", fragment = "";
  String chmPath = "", bookAnchor = "", author = "", cover = "";
  float bookOffset, bookProgress;
  float x, y, codeY;
  int pdfPage;
  long videoPosition;
  float pdfZoom = 1, pdfOffset, pdfX;
  String pageZoomMode = "legacy";

  DocRef(String uri) {
    this.uri = uri;
  }

  String id() {
    Uri parsed = Uri.parse(uri).buildUpon().fragment(null).build();
    if ("content".equals(parsed.getScheme()))
      try {
        String document = android.provider.DocumentsContract.getDocumentId(parsed);
        return new Uri.Builder()
            .scheme("content")
            .authority(parsed.getAuthority())
            .appendPath("document")
            .appendPath(document)
            .build()
            .toString();
      } catch (IllegalArgumentException ignored) {
      }
    return parsed.toString();
  }

  String label() {
    return title.isEmpty() ? name.isEmpty() ? uri : name : title;
  }

  void clearProgress() {
    fragment = chmPath = bookAnchor = "";
    bookOffset = bookProgress = x = y = codeY = pdfOffset = pdfX = 0;
    pdfPage = 0;
    videoPosition = 0;
  }

  boolean readingDocument() {
    return !VideoKinds.gallery(name, mime) || ComicArchive.supported(name, mime);
  }

  DocRef copy() {
    return fromJson(json());
  }

  JSONObject json() {
    JSONObject j = new JSONObject();
    try {
      j.put("uri", uri);
      j.put("tree", tree);
      j.put("path", path);
      j.put("name", name);
      j.put("title", title);
      j.put("mime", mime);
      j.put("fragment", fragment);
      j.put("x", x);
      j.put("y", y);
      j.put("codeY", codeY);
      j.put("chmPath", chmPath);
      j.put("bookAnchor", bookAnchor);
      j.put("bookOffset", bookOffset);
      j.put("bookProgress", bookProgress);
      j.put("author", author);
      j.put("cover", cover);
      j.put("videoPosition", videoPosition);
      j.put("pdfPage", pdfPage);
      j.put("pdfZoom", pdfZoom);
      j.put("pageZoomMode", pageZoomMode);
      j.put("pdfOffset", pdfOffset);
      j.put("pdfX", pdfX);
    } catch (Exception ignored) {
    }
    return j;
  }

  static DocRef fromJson(JSONObject j) {
    DocRef r = new DocRef(j.optString("uri"));
    r.tree = j.optString("tree");
    r.path = j.optString("path");
    r.name = j.optString("name");
    r.title = j.optString("title");
    r.mime = j.optString("mime");
    r.fragment = j.optString("fragment");
    r.x = (float) j.optDouble("x", 0);
    r.y = (float) j.optDouble("y", 0);
    r.codeY = (float) j.optDouble("codeY", 0);
    r.chmPath = j.optString("chmPath");
    r.bookAnchor = j.optString("bookAnchor");
    r.bookOffset = ReaderPosition.clamp(j.optDouble("bookOffset"));
    r.bookProgress = ReaderPosition.clamp(j.optDouble("bookProgress"));
    r.author = j.optString("author");
    r.cover = j.optString("cover");
    r.videoPosition = Math.max(0, j.optLong("videoPosition", 0));
    r.pdfPage = j.optInt("pdfPage", 0);
    r.pdfZoom = (float) j.optDouble("pdfZoom", 1);
    r.pageZoomMode = j.optString("pageZoomMode", "legacy");
    r.pdfOffset = (float) j.optDouble("pdfOffset", 0);
    r.pdfX = (float) j.optDouble("pdfX", 0);
    return r;
  }
}
