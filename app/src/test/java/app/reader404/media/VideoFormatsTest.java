package app.reader404.media;

import app.reader404.GalleryVideo;
import app.reader404.library.LibraryStore;
import app.reader404.reader.DocumentKind;
import app.reader404.reader.DocumentLoader;
import app.reader404.storage.DocRef;
import app.reader404.storage.StorageAccess;

import static org.junit.Assert.*;

import android.net.Uri;
import androidx.media3.common.*;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.datasource.*;
import androidx.media3.extractor.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Real Media3 demuxers read generated files. Hardware decoding requires Android separately. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public class VideoFormatsTest {
  public static File fixture(String name) {
    File base = new File("../testdata/video");
    if (!base.isDirectory()) base = new File("testdata/video");
    return new File(base, name);
  }

  public static DefaultExtractorInput input(byte[] bytes, long position) throws IOException {
    ByteArrayDataSource source = new ByteArrayDataSource(bytes);
    source.open(new DataSpec.Builder().setUri(Uri.parse("memory:///clip")).setPosition(position).build());
    return new DefaultExtractorInput(source, position, bytes.length);
  }

  public static final class Output implements ExtractorOutput {
    public final Map<Integer, Format> formats = new HashMap<>();
    public final Map<Integer, TrackOutput> tracks = new HashMap<>();
    public int videoSamples, audioSamples;
    public SeekMap map;
    public TrackOutput track(int id, int type) {
      return tracks.computeIfAbsent(id, key -> new TrackOutput() {
        public final DiscardingTrackOutput sink = new DiscardingTrackOutput();
        public void format(Format format) { formats.put(id, format); }
        public int sampleData(DataReader input, int length, boolean allowEnd, int part) throws IOException {
          return sink.sampleData(input, length, allowEnd, part);
        }
        public void sampleData(ParsableByteArray bytes, int length, int part) { sink.sampleData(bytes, length, part); }
        public void sampleMetadata(long time, int flags, int size, int offset, CryptoData crypto) {
          if (type == C.TRACK_TYPE_VIDEO) videoSamples++;
          if (type == C.TRACK_TYPE_AUDIO) audioSamples++;
        }
      });
    }
    public void endTracks() {}
    public void seekMap(SeekMap map) { this.map = map; }
  }

  public void verify(String name, String videoMime) throws Exception {
    byte[] bytes = Files.readAllBytes(fixture(name).toPath());
    Extractor selected = null;
    for (Extractor candidate : new DefaultExtractorsFactory().createExtractors()) {
      try {
        if (candidate.sniff(input(bytes, 0))) { selected = candidate; break; }
      } catch (EOFException ignored) { }
      candidate.release();
    }
    assertNotNull(name, selected);
    Output output = new Output();
    selected.init(output);
    DefaultExtractorInput data = input(bytes, 0);
    PositionHolder seek = new PositionHolder();
    int steps = 0, result;
    while ((result = selected.read(data, seek)) != Extractor.RESULT_END_OF_INPUT) {
      assertTrue("Bounded parsing " + name, ++steps < 10000);
      if (result == Extractor.RESULT_SEEK) data = input(bytes, seek.position);
    }
    assertTrue(name + " video samples", output.videoSamples > 0);
    assertTrue(name + " audio samples", output.audioSamples > 0);
    assertTrue(name + " video format", output.formats.values().stream().anyMatch(f -> videoMime.equals(f.sampleMimeType)));
    assertNotNull(name + " timeline", output.map);
    assertTrue(name + " seeking", output.map.isSeekable());
    assertTrue(name + " duration", output.map.getDurationUs() >= 1000000);
    SeekPoint point = output.map.getSeekPoints(output.map.getDurationUs() / 2).first;
    int previous = output.videoSamples;
    selected.seek(point.position, point.timeUs);
    data = input(bytes, point.position);
    steps = 0;
    while ((result = selected.read(data, seek)) != Extractor.RESULT_END_OF_INPUT && output.videoSamples == previous) {
      assertTrue(++steps < 10000);
      if (result == Extractor.RESULT_SEEK) data = input(bytes, seek.position);
    }
    assertTrue(name + " reads after seek", output.videoSamples > previous);
    selected.release();
  }

  @Test public void mp4() throws Exception { verify("2.mp4", MimeTypes.VIDEO_H264); }
  @Test public void m4v() throws Exception { verify("3.m4v", MimeTypes.VIDEO_H264); }
  @Test public void quicktime() throws Exception { verify("4.mov", MimeTypes.VIDEO_H264); }
  @Test public void webm() throws Exception { verify("5.webm", MimeTypes.VIDEO_VP9); }
  @Test public void matroska() throws Exception { verify("6.mkv", MimeTypes.VIDEO_H264); }
  @Test public void threeGp() throws Exception { verify("7.3gp", MimeTypes.VIDEO_H264); }
  @Test public void fragmentedMp4() throws Exception { verify("8-fragmented.mp4", MimeTypes.VIDEO_H264); }
  @Test public void rotatedQuicktime() throws Exception { verify("9-rotated.mov", MimeTypes.VIDEO_H264); }

  @Test public void documentLoaderOpensVideoAsGalleryWithoutReadingItAsTextOrPdf() throws Exception {
    android.content.Context c = org.robolectric.RuntimeEnvironment.getApplication();
    File clip = new File(c.getCacheDir(), "clip9.mp4");
    Files.copy(fixture("2.mp4").toPath(), clip.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    LibraryStore store = new LibraryStore(c);
    try {
      DocRef ref = new DocRef(Uri.fromFile(clip).toString());
      DocumentLoader loader = new DocumentLoader(c, new StorageAccess(c), store,
          (file, password) -> { throw new AssertionError("No PDF engine for video"); });
      DocumentLoader.Prepared opened = loader.prepare(ref, 1, "");
      assertTrue(opened.image()); assertFalse(opened.text());
      assertNull(opened.pdf()); assertNull(opened.chm()); assertNull(opened.cache());
      assertEquals("video/mp4", opened.ref().mime);
      assertEquals(Uri.fromFile(clip.getParentFile()).toString(), opened.ref().tree);
      assertEquals(clip.getName(), opened.ref().path);
      opened.discard(); assertTrue(clip.isFile());
    } finally { store.close(); clip.delete(); }
  }

  @Test public void realMedia3BackendInitialisesWithoutNetworkStateOrWakeLockPermission() {
    android.content.Context c = org.robolectric.RuntimeEnvironment.getApplication();
    org.robolectric.Shadows.shadowOf((android.app.Application) c).denyPermissions(
        android.Manifest.permission.ACCESS_NETWORK_STATE, android.Manifest.permission.WAKE_LOCK);
    GalleryVideo.Backend backend = new GalleryVideo.ExoBackend(new android.view.TextureView(c),
        new GalleryVideo.Events() {
          public void changed() {}
          public void firstFrame() {}
          public void size(int width, int height) {}
          public void failed() { fail("No clip is loaded"); }
          public void interrupted() {}
        });
    backend.mute(true);
    assertFalse(backend.playing());
    backend.stop(); backend.close();
  }

  @Test public void supportedExtensionsAndMimesEnterTheGallery() {
    for (String extension : VideoKinds.EXTENSIONS) {
      assertTrue(DocumentKind.supported("2." + extension));
      assertTrue(VideoKinds.gallery("2." + extension.toUpperCase(Locale.ROOT), "application/octet-stream"));
      assertTrue(VideoKinds.MIMES.contains(DocumentKind.mime("2." + extension)));
    }
    assertTrue(DocumentKind.supported("opaque", "video/mp4"));
    assertTrue(VideoKinds.gallery("2.gif", "image/gif"));
    assertFalse(VideoKinds.supported("book.pdf", "application/pdf"));
    assertFalse(VideoKinds.supported("sound.mp3", "audio/mpeg"));
  }
}
