package app.reader404;

import app.reader404.library.LibraryStore;
import app.reader404.storage.DirectoryIndex;
import app.reader404.storage.DocRef;
import app.reader404.storage.FileOperations;
import app.reader404.storage.SafePaths;

import android.app.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Native file-manager actions shared by folders and the current document. */
public final class FileActions implements AutoCloseable {
  public record Destination(String tree, String path, Uri uri) {}

  public final MainActivity a;
  public final ExecutorService worker = Executors.newSingleThreadExecutor();
  public CancellationSignal cancel;
  public volatile boolean closed;
  public boolean busy;
  public AlertDialog destinationDialog, collisionDialog;
  public ProgressDialog progressDialog;
  public DirectoryAdapter destinationAdapter;
  public CancellationSignal destinationCancel;
  public int destinationEpoch;

  public FileActions(MainActivity activity) {
    a = activity;
  }

  public boolean alive() {
    return !closed && !a.isDestroyed();
  }

  public void error(Throwable e) {
    int message =
        e instanceof SecurityException
            ? R.string.file_access_error
            : switch (e.getMessage() == null ? "" : e.getMessage()) {
              case "file_same" -> R.string.file_same_error;
              case "file_name_invalid" -> R.string.file_name_error;
              case "file_source_changed" -> R.string.file_changed_error;
              case "file_verify_failed" -> R.string.file_verify_error;
              default -> R.string.file_operation_failed;
            };
    if (alive())
      new AlertDialog.Builder(a)
          .setTitle(R.string.file_actions)
          .setMessage(message)
          .setPositiveButton(android.R.string.ok, null)
          .show();
  }

  public void folderMenu(View anchor) {
    if (busy) {
      a.toast(R.string.file_busy);
      return;
    }
    DirectoryAdapter adapter = a.directoryAdapter;
    if (adapter == null) return;
    DirectoryIndex index = adapter.index;
    PopupMenu menu = new PopupMenu(a, anchor);
    int count = index.selectedCount();
    menu.getMenu().add(0, 1, 0, a.s(R.string.file_create_folder));
    menu.getMenu().add(0, 2, 1, a.s(R.string.file_select_all));
    menu.getMenu()
        .add(0, 3, 2, a.getString(R.string.file_selection_clear, count))
        .setEnabled(count > 0);
    menu.getMenu().add(0, 4, 3, a.s(R.string.file_copy)).setEnabled(count > 0);
    menu.getMenu().add(0, 5, 4, a.s(R.string.file_move)).setEnabled(count > 0);
    menu.getMenu().add(0, 6, 5, a.s(R.string.file_rename)).setEnabled(count == 1);
    menu.setOnMenuItemClickListener(
        item -> {
          switch (item.getItemId()) {
            case 1 -> createDirectory();
            case 2 -> {
              index.selectAll(adapter.filter);
              adapter.notifyDataSetChanged();
            }
            case 3 -> {
              index.clearSelection();
              adapter.notifyDataSetChanged();
            }
            case 4, 5 -> {
              index.owners.incrementAndGet();
              chooseCollision(
                  policy ->
                      chooseDestination(
                          dest -> transfer(index, null, dest, item.getItemId() == 5, policy),
                          index::close),
                  index::close);
            }
            case 6 -> {
              try (Cursor c = index.selectedRows()) {
                if (c.moveToFirst()) {
                  DirectoryIndex.Row r = DirectoryIndex.row(c);
                  rename(ref(r));
                }
              }
            }
          }
          return true;
        });
    menu.show();
  }

  public DocRef ref(DirectoryIndex.Row row) {
    DocRef r = new DocRef(row.uri());
    r.name = row.name();
    r.mime = row.mime();
    r.tree = a.folderTree;
    r.path = a.folderPath.isEmpty() ? r.name : a.folderPath + "/" + r.name;
    return r;
  }

  public void documentMenu(View anchor) {
    if (busy) {
      a.toast(R.string.file_busy);
      return;
    }
    if (a.current == null) return;
    a.savePosition();
    DocRef source = a.current.copy();
    PopupMenu menu = new PopupMenu(a, anchor);
    menu.getMenu().add(0, 1, 0, a.s(R.string.file_copy));
    menu.getMenu().add(0, 2, 1, a.s(R.string.file_move));
    menu.getMenu().add(0, 3, 2, a.s(R.string.file_rename));
    menu.setOnMenuItemClickListener(
        item -> {
          if (item.getItemId() == 3) rename(source);
          else
            chooseCollision(
                policy ->
                    chooseDestination(
                        dest -> transfer(null, source, dest, item.getItemId() == 2, policy),
                        () -> {}),
                () -> {});
          return true;
        });
    menu.show();
  }

  public void chooseCollision(Consumer<FileOperations.Collision> action, Runnable dismissed) {
    boolean[] chosen = {false};
    collisionDialog =
        new AlertDialog.Builder(a)
            .setTitle(R.string.file_collision)
            .setItems(
                new String[] {
                  a.s(R.string.file_keep_both), a.s(R.string.file_replace), a.s(R.string.file_skip)
                },
                (d, w) -> {
                  chosen[0] = true;
                  action.accept(FileOperations.Collision.values()[w]);
                })
            .setOnDismissListener(
                d -> {
                  if (!chosen[0]) dismissed.run();
                })
            .show();
  }

  public void chooseDestination(Consumer<Destination> selected, Runnable dismissed) {
    List<LibraryStore.Folder> roots = a.store.folders();
    if (DeviceStorage.granted(a))
      for (File f : DeviceStorage.volumes(a))
        roots.add(new LibraryStore.Folder(Uri.fromFile(f).toString(), f.getAbsolutePath()));
    if (roots.isEmpty()) {
      a.toast(R.string.file_need_folder);
      dismissed.run();
      return;
    }
    LinearLayout content = a.column();
    TextView crumb = a.text("", 14, a.muted);
    content.addView(crumb);
    ListView list = new ListView(a);
    list.setFastScrollEnabled(true);
    content.addView(list, new LinearLayout.LayoutParams(-1, a.dp(360)));
    boolean[] chosen = {false};
    String[] tree = {""}, path = {""};
    AlertDialog dialog =
        new AlertDialog.Builder(a)
            .setTitle(R.string.file_destination)
            .setView(content)
            .setPositiveButton(R.string.file_choose_folder, null)
            .setNeutralButton(R.string.up_folder, null)
            .setNegativeButton(R.string.cancel, null)
            .create();
    destinationDialog = dialog;
    Runnable root =
        () -> {
          ++destinationEpoch;
          if (destinationCancel != null) destinationCancel.cancel();
          if (destinationAdapter != null) {
            destinationAdapter.close();
            destinationAdapter = null;
          }
          tree[0] = "";
          path[0] = "";
          crumb.setText(a.s(R.string.folders));
          list.setAdapter(
              new ArrayAdapter<>(
                  a,
                  android.R.layout.simple_list_item_1,
                  roots.stream().map(LibraryStore.Folder::name).toArray(String[]::new)));
          dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        };
    Runnable[] browse = {null};
    browse[0] =
        () -> {
          int epoch = ++destinationEpoch;
          if (destinationCancel != null) destinationCancel.cancel();
          if (destinationAdapter != null) {
            destinationAdapter.close();
            destinationAdapter = null;
          }
          String t = tree[0], p = path[0];
          crumb.setText(a.folderLabel(t) + (p.isEmpty() ? "" : " / " + p));
          list.setAdapter(null);
          dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
          CancellationSignal signal = new CancellationSignal();
          destinationCancel = signal;
          a.io.execute(
              () -> {
                try {
                  DirectoryIndex index = DirectoryIndex.build(a, a.storage, t, p, signal, n -> {});
                  int dirs;
                  try (Cursor c =
                      index.db.rawQuery("SELECT COUNT(*) FROM entries WHERE dir=1", null)) {
                    c.moveToFirst();
                    dirs = c.getInt(0);
                  }
                  final int n = dirs;
                  a.main.post(
                      () -> {
                        if (!alive() || epoch != destinationEpoch || !dialog.isShowing()) {
                          index.close();
                          return;
                        }
                        destinationAdapter =
                            new DirectoryAdapter(
                                a,
                                index,
                                row -> {
                                  path[0] = p.isEmpty() ? row.name() : p + "/" + row.name();
                                  a.storage.remember(t, path[0], Uri.parse(row.uri()));
                                  browse[0].run();
                                },
                                null);
                        destinationAdapter.count = n;
                        list.setAdapter(destinationAdapter);
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                      });
                } catch (Exception e) {
                  a.main.post(
                      () -> {
                        if (epoch == destinationEpoch && !signal.isCanceled()) error(e);
                      });
                }
              });
        };
    list.setOnItemClickListener(
        (parent, v, pos, id) -> {
          if (tree[0].isEmpty()) {
            tree[0] = roots.get(pos).uri();
            path[0] = "";
            browse[0].run();
          }
        });
    dialog.setOnDismissListener(
        d -> {
          ++destinationEpoch;
          if (destinationCancel != null) destinationCancel.cancel();
          if (destinationAdapter != null) {
            destinationAdapter.close();
            destinationAdapter = null;
          }
          if (destinationDialog == dialog) destinationDialog = null;
          if (!chosen[0]) dismissed.run();
        });
    dialog.setOnShowListener(
        d -> {
          root.run();
          dialog
              .getButton(AlertDialog.BUTTON_NEUTRAL)
              .setOnClickListener(
                  v -> {
                    if (path[0].isEmpty()) root.run();
                    else {
                      path[0] = SafePaths.parent(path[0]);
                      browse[0].run();
                    }
                  });
          dialog
              .getButton(AlertDialog.BUTTON_POSITIVE)
              .setOnClickListener(
                  v -> {
                    if (tree[0].isEmpty()) return;
                    try {
                      Destination dest =
                          new Destination(tree[0], path[0], a.storage.resolve(tree[0], path[0]));
                      chosen[0] = true;
                      dialog.dismiss();
                      selected.accept(dest);
                    } catch (IOException e) {
                      error(e);
                    }
                  });
        });
    dialog.show();
  }

  public void volumes(boolean destination) {
    if (!DeviceStorage.granted(a)) return;
    a.folderTree = DeviceStorage.ROOT;
    a.folderPath = "";
    a.folderView = null;
    a.showScreen("folders");
  }

  public void input(int title, String initial, Consumer<String> action) {
    EditText input = new EditText(a);
    input.setSingleLine(true);
    input.setText(initial);
    input.selectAll();
    new AlertDialog.Builder(a)
        .setTitle(title)
        .setView(input)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, (d, w) -> action.accept(input.getText().toString()))
        .show();
  }

  public void createDirectory() {
    String tree = a.folderTree, path = a.folderPath;
    input(
        R.string.file_create_folder,
        "",
        name ->
            worker.execute(
                () -> {
                  try {
                    new FileOperations(a.storage)
                        .create(
                            a.storage.resolve(tree, path),
                            DocumentsContract.Document.MIME_TYPE_DIR,
                            name);
                    a.main.post(this::refresh);
                  } catch (Exception e) {
                    a.main.post(() -> error(e));
                  }
                }));
  }

  public void rename(DocRef source) {
    input(
        R.string.file_rename,
        source.name,
        name ->
            worker.execute(
                () -> {
                  try {
                    Uri target = new FileOperations(a.storage).rename(Uri.parse(source.uri), name);
                    DocRef next = source.copy();
                    next.uri = target.toString();
                    next.name = a.storage.name(target);
                    String parent = SafePaths.parent(source.path);
                    next.path = parent.isEmpty() ? next.name : parent + "/" + next.name;
                    try (LibraryStore library = new LibraryStore(a)) {
                      library.relocate(source.uri, next);
                    }
                    a.main.post(
                        () -> {
                          relocated(source.uri, next);
                          refresh();
                        });
                  } catch (Exception e) {
                    a.main.post(() -> error(e));
                  }
                }));
  }

  public void transfer(
      DirectoryIndex index,
      DocRef single,
      Destination dest,
      boolean move,
      FileOperations.Collision policy) {
    busy = true;
    cancel = new CancellationSignal();
    CancellationSignal signal = cancel;
    ProgressDialog dialog = new ProgressDialog(a);
    dialog.setTitle(move ? R.string.file_move : R.string.file_copy);
    dialog.setMessage(a.s(R.string.wait));
    dialog.setCancelable(false);
    progressDialog = dialog;
    dialog.setButton(AlertDialog.BUTTON_NEGATIVE, a.s(R.string.cancel), (d, w) -> signal.cancel());
    dialog.show();
    worker.execute(
        () -> {
          int done = 0, skipped = 0;
          Throwable failure = null;
          long[] last = {0};
          java.util.concurrent.atomic.AtomicBoolean progressPending =
              new java.util.concurrent.atomic.AtomicBoolean();
          try (LibraryStore library = new LibraryStore(a)) {
            FileOperations ops = new FileOperations(a.storage);
            try (Cursor rows = index == null ? null : index.selectedRows()) {
              while (single != null || rows != null && rows.moveToNext()) {
                signal.throwIfCanceled();
                DocRef source = single == null ? rowRef(index, DirectoryIndex.row(rows)) : single;
                singleLoop:
                {
                  int completed = done;
                  FileOperations.Result result =
                      ops.copy(
                          Uri.parse(source.uri),
                          dest.uri(),
                          source.name,
                          source.mime,
                          move,
                          policy,
                          signal,
                          bytes -> {
                            long now = SystemClock.uptimeMillis();
                            if (now - last[0] < 150 || !progressPending.compareAndSet(false, true))
                              return;
                            last[0] = now;
                            a.main.post(
                                () -> {
                                  progressPending.set(false);
                                  if (alive())
                                    dialog.setMessage(
                                        source.name
                                            + "\n"
                                            + completed
                                            + " · "
                                            + (bytes / 1024)
                                            + " KiB");
                                });
                          });
                  if (result.skipped()) {
                    skipped++;
                    break singleLoop;
                  }
                  done++;
                  if (result.moved()) {
                    DocRef next = source.copy();
                    next.uri = result.target().toString();
                    next.name = result.name();
                    next.tree = dest.tree();
                    next.path = dest.path().isEmpty() ? next.name : dest.path() + "/" + next.name;
                    library.relocate(source.uri, next);
                    relocatedOnUi(source.uri, next);
                  }
                }
                if (single != null) break;
              }
            }
          } catch (Throwable e) {
            failure = e;
          } finally {
            if (index != null) index.close();
          }
          int completed = done, ignored = skipped;
          Throwable problem = failure;
          a.main.post(
              () -> {
                busy = false;
                if (!alive()) return;
                dialog.dismiss();
                progressDialog = null;
                refresh();
                if (problem != null && !(problem instanceof OperationCanceledException))
                  error(problem);
                else
                  Toast.makeText(
                          a,
                          a.getString(R.string.file_completed, completed, ignored)
                              + (signal.isCanceled() ? " · " + a.s(R.string.file_cancelled) : ""),
                          Toast.LENGTH_LONG)
                      .show();
              });
        });
  }

  public DocRef rowRef(DirectoryIndex index, DirectoryIndex.Row row) {
    DocRef r = new DocRef(row.uri());
    r.name = row.name();
    r.mime = row.mime();
    r.tree = index.tree;
    r.path = index.path.isEmpty() ? r.name : index.path + "/" + r.name;
    return r;
  }

  public void relocatedOnUi(String old, DocRef next) throws InterruptedException {
    CountDownLatch done = new CountDownLatch(1);
    a.main.post(
        () -> {
          try {
            relocated(old, next);
          } finally {
            done.countDown();
          }
        });
    while (!done.await(100, TimeUnit.MILLISECONDS) && !closed) {}
  }

  public void relocated(String old, DocRef next) {
    if (!alive()) return;
    for (DocRef entry : a.navigation.entries)
      if (entry.id().equals(new DocRef(old).id())) {
        entry.uri = next.uri;
        entry.tree = next.tree;
        entry.path = next.path;
        entry.name = next.name;
      }
    if (a.prefs.getString("last", "").equals(new DocRef(old).id()))
      a.prefs.edit().putString("last", next.id()).apply();
    if (a.current != null && a.current.id().equals(new DocRef(old).id())) {
      if (a.readerSession instanceof ImageReaderSession images) images.fileRelocated(old, next);
      else {
        a.current.uri = next.uri;
        a.current.tree = next.tree;
        a.current.path = next.path;
        a.current.name = next.name;
        a.updateHeader();
      }
      a.prefs.edit().putString("last", next.id()).apply();
    }
  }

  public void refresh() {
    if (!alive()) return;
    a.storage.invalidate();
    DirectoryIndex.invalidate();
    a.folderView = null;
    if (a.readerSession instanceof ImageReaderSession images) images.refresh();
    if (a.screen.equals("folders")) a.showScreen("folders");
  }

  public void close() {
    closed = true;
    if (cancel != null) cancel.cancel();
    if (destinationCancel != null) destinationCancel.cancel();
    if (destinationDialog != null) destinationDialog.dismiss();
    if (collisionDialog != null) collisionDialog.dismiss();
    if (progressDialog != null) progressDialog.dismiss();
    worker.shutdown();
  }
}
