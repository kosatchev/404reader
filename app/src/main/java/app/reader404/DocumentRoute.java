package app.reader404;

import app.reader404.storage.DocRef;

import android.os.Bundle;
import java.util.*;
import org.json.*;

public final class DocumentRoute {
  public final List<DocRef> entries = new ArrayList<>();
  public int index = -1;

  public void accept(DocRef ref, boolean append) {
    if (append) {
      while (entries.size() > index + 1) entries.remove(entries.size() - 1);
      entries.add(ref.copy());
      index = entries.size() - 1;
    } else if (index < 0) {
      entries.add(ref.copy());
      index = 0;
    } else update(ref);
  }

  public void update(DocRef ref) {
    if (index >= 0 && index < entries.size()) entries.set(index, ref.copy());
  }

  public boolean canMove(int delta) {
    return index + delta >= 0 && index + delta < entries.size();
  }

  public void restore(Bundle state) {
    entries.clear();
    index = -1;
    try {
      JSONArray a = new JSONArray(state.getString("route", "[]"));
      for (int i = 0; i < a.length(); i++) entries.add(DocRef.fromJson(a.getJSONObject(i)));
      index = state.getInt("routeIndex", -1);
    } catch (JSONException ignored) {
      entries.clear();
    }
    if (index < -1 || index >= entries.size()) index = entries.isEmpty() ? -1 : entries.size() - 1;
  }

  public void save(Bundle state) {
    JSONArray a = new JSONArray();
    for (DocRef r : entries) a.put(r.json());
    state.putString("route", a.toString());
    state.putInt("routeIndex", index);
  }
}
