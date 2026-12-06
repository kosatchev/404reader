package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.R;
import app.reader404.library.DocumentSnapshot;
import app.reader404.storage.*;
import android.net.Uri;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;

/** Private QA files only: name collisions keep both files and allow a correction in the same dialog. */
public final class FileDialogsAcceptance {
  public static void run(AcceptanceRunner r) throws Exception {
    File folder = new File(r.a.getFilesDir(), "name-collision-" + System.nanoTime());
    r.check(folder.mkdir(), "private name-collision folder");
    File source = new File(folder, "source.txt"), occupied = new File(folder, "occupied.txt");
    Files.write(source.toPath(), "Keep the source document.".getBytes(StandardCharsets.UTF_8));
    Files.write(occupied.toPath(), "Keep the existing document.".getBytes(StandardCharsets.UTF_8));
    FileWorkflow workflow = r.a.getLibraryState().getFileWorkflow();
    r.step("Occupied rename keeps the entered name and both files, then accepts a corrected name", () -> {
      r.ui(() -> {
        DocRef ref = new DocRef(Uri.fromFile(source).toString()); ref.name = source.getName(); ref.tree = Uri.fromFile(folder).toString(); ref.path = source.getName();
        workflow.menu(DocumentSnapshot.Companion.capture(ref)); workflow.action("rename", Collections.emptySet());
      });
      r.until(() -> r.setAccessibleText(source.getName(), occupied.getName()));
      r.until(() -> r.accessibleBounds(occupied.getName()) != null);
      r.until(() -> r.clickAccessibleDescription(r.a.s(android.R.string.ok)));
      r.until(() -> r.state(() -> workflow.getChanges().getValue() instanceof FileDialog.Input &&
          ((FileDialog.Input) workflow.getChanges().getValue()).getFailure() != null));
      r.check(r.state(() -> ((FileDialog.Input) workflow.getChanges().getValue()).getValue().equals(occupied.getName())), "entered name preserved");
      r.until(() -> r.accessibleBounds(r.a.getString(R.string.file_exists_named, occupied.getName())) != null);
      r.check(source.exists() && new String(Files.readAllBytes(occupied.toPath()), StandardCharsets.UTF_8).equals("Keep the existing document."), "no file overwritten");
      r.until(() -> r.setAccessibleText(occupied.getName(), "renamed.txt"));
      r.until(() -> r.accessibleBounds("renamed.txt") != null);
      r.until(() -> r.clickAccessibleDescription(r.a.s(android.R.string.ok)));
      r.until(() -> r.state(() -> workflow.getChanges().getValue() == null));
      r.check(!source.exists() && new File(folder, "renamed.txt").exists(), "rename completes after correction");
    });
    r.step("Occupied folder creation keeps the dialog and creates the corrected folder", () -> {
      r.check(new File(folder, "Existing").mkdir(), "existing directory");
      r.ui(() -> {
        FolderBrowser.Page page = r.a.getLibraryState().getFolders().present(new FolderLocation(Uri.fromFile(folder).toString(), ""), r.a.storage, "");
        workflow.menu(page, Collections.emptyList()); workflow.action("create", Collections.emptySet());
      });
      r.until(() -> r.setAccessibleText("", "Existing"));
      r.until(() -> r.accessibleBounds("Existing") != null);
      r.until(() -> r.clickAccessibleDescription(r.a.s(android.R.string.ok)));
      r.until(() -> r.state(() -> workflow.getChanges().getValue() instanceof FileDialog.Input &&
          ((FileDialog.Input) workflow.getChanges().getValue()).getFailure() != null));
      r.until(() -> r.accessibleBounds(r.a.getString(R.string.file_exists_named, "Existing")) != null);
      r.until(() -> r.setAccessibleText("Existing", "New folder"));
      r.until(() -> r.accessibleBounds("New folder") != null);
      r.until(() -> r.clickAccessibleDescription(r.a.s(android.R.string.ok)));
      r.until(() -> r.state(() -> workflow.getChanges().getValue() == null));
      r.check(new File(folder, "Existing").isDirectory() && new File(folder, "New folder").isDirectory(), "both directories retained");
    });
  }
}
