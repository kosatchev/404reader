package app.reader404;

import android.net.Uri;
import org.json.JSONObject;

final class DocRef {
  String uri, tree = "", path = "", name = "", title = "", mime = "", fragment = "";
  float x, y, codeY;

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
    return r;
  }
}
