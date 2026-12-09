package org.jwildfire.electricsheep.ipfs;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * Contract tests for {@link IpfsFrameArchive} — phase 3 of the IPFS migration.
 * The load-bearing properties: the manifest CID addresses the whole sequence,
 * and every fetch is verified against the CID that names it (manifest first,
 * then each frame), so a poisoned mirror cannot reorder, swap, or substitute
 * a frame without the mismatch failing loudly. All headless: an in-memory
 * fake transport, real mirror verification.
 */
public class IpfsFrameArchiveTest {

  /** In-memory transport: put stores under the true CID, fetch serves it back. */
  private static final class FakeIpfs implements IpfsTransport {
    final Map<String, byte[]> store = new HashMap<>();

    @Override
    public byte[] fetch(IpfsCid cid) {
      byte[] b = store.get(cid.toString());
      return b == null ? null : b.clone();
    }

    @Override
    public IpfsCid put(byte[] content) {
      IpfsCid cid = IpfsCid.of(content);
      store.put(cid.toString(), content.clone());
      return cid;
    }
  }

  private static final byte[] F1 = "frame-one".getBytes(StandardCharsets.UTF_8);
  private static final byte[] F2 = "frame-two".getBytes(StandardCharsets.UTF_8);
  private static final byte[] F3 = "frame-three".getBytes(StandardCharsets.UTF_8);

  private static List<byte[]> threeFrames() {
    return Arrays.asList(F1.clone(), F2.clone(), F3.clone());
  }

  @Test
  public void roundTripPreservesOrderAndBytes() throws Exception {
    FakeIpfs ipfs = new FakeIpfs();
    IpfsFrameArchive archive = new IpfsFrameArchive(new IpfsGenomeMirror(ipfs));
    String manifestCid = archive.publish("sheep-1", threeFrames());
    List<byte[]> got = archive.fetch(manifestCid);
    assertEquals(3, got.size(), "all frames come back");
    assertArrayEquals(F1, got.get(0), "frame 0 intact, in order");
    assertArrayEquals(F2, got.get(1), "frame 1 intact, in order");
    assertArrayEquals(F3, got.get(2), "frame 2 intact, in order");
  }

  @Test
  public void manifestCidIsTheContentAddressOfTheManifest() throws Exception {
    FakeIpfs ipfs = new FakeIpfs();
    IpfsFrameArchive archive = new IpfsFrameArchive(new IpfsGenomeMirror(ipfs));
    String manifestCid = archive.publish("sheep-1", threeFrames());
    // The manifest CID must equal the CID of the exact bytes publish writes —
    // that is what makes one addressable name cover the whole sequence.
    byte[] manifest = IpfsFrameArchive.manifestBytes("sheep-1", Arrays.asList(
        IpfsCid.of(F1).toString(), IpfsCid.of(F2).toString(), IpfsCid.of(F3).toString()));
    assertEquals(IpfsCid.of(manifest).toString(), manifestCid,
        "manifest CID is the manifest's content address");
  }

  @Test
  public void tamperedFrameIsRejectedNotReturned() throws Exception {
    FakeIpfs ipfs = new FakeIpfs();
    IpfsFrameArchive archive = new IpfsFrameArchive(new IpfsGenomeMirror(ipfs));
    String manifestCid = archive.publish("sheep-1", threeFrames());
    // Poisoned mirror: the block named by frame 1's CID now holds other bytes.
    // Fetch through a FRESH mirror: the publisher's mirror legitimately serves
    // its verified cache, and transport tampering is only visible cold.
    String frameCid = IpfsCid.of(F2).toString();
    ipfs.store.put(frameCid, "evil".getBytes(StandardCharsets.UTF_8));
    IpfsFrameArchive coldReader = new IpfsFrameArchive(new IpfsGenomeMirror(ipfs));
    IOException e = assertThrows(IOException.class, () -> coldReader.fetch(manifestCid));
    assertTrue(e.getMessage().contains("content mismatch"), e.getMessage());
  }

  @Test
  public void tamperedManifestIsRejectedNotParsed() throws Exception {
    FakeIpfs ipfs = new FakeIpfs();
    IpfsFrameArchive archive = new IpfsFrameArchive(new IpfsGenomeMirror(ipfs));
    String manifestCid = archive.publish("sheep-1", threeFrames());
    ipfs.store.put(manifestCid, "{\"type\":\"evil\"}".getBytes(StandardCharsets.UTF_8));
    IpfsFrameArchive coldReader = new IpfsFrameArchive(new IpfsGenomeMirror(ipfs));
    IOException e = assertThrows(IOException.class, () -> coldReader.fetch(manifestCid));
    assertTrue(e.getMessage().contains("content mismatch"), e.getMessage());
  }

  @Test
  public void foreignManifestTypeIsRejectedLoudly() throws Exception {
    FakeIpfs ipfs = new FakeIpfs();
    IpfsFrameArchive archive = new IpfsFrameArchive(new IpfsGenomeMirror(ipfs));
    // Correctly content-addressed but not written by this class: refuse to
    // trust the CIDs inside a document we do not recognize.
    byte[] foreign = "{\"type\":\"something-else\",\"version\":1,\"name\":\"x\",\"frames\":[\"a\"]}"
        .getBytes(StandardCharsets.UTF_8);
    ipfs.put(foreign);
    IOException e = assertThrows(IOException.class,
        () -> archive.fetch(IpfsCid.of(foreign).toString()));
    assertTrue(e.getMessage().contains("not a frame manifest"), e.getMessage());
  }

  @Test
  public void unsupportedManifestVersionIsRejected() throws Exception {
    FakeIpfs ipfs = new FakeIpfs();
    IpfsFrameArchive archive = new IpfsFrameArchive(new IpfsGenomeMirror(ipfs));
    byte[] future = ("{\"type\":\"" + IpfsFrameArchive.MANIFEST_TYPE
        + "\",\"version\":99,\"name\":\"x\",\"frames\":[\"a\"]}").getBytes(StandardCharsets.UTF_8);
    ipfs.put(future);
    IOException e = assertThrows(IOException.class,
        () -> archive.fetch(IpfsCid.of(future).toString()));
    assertTrue(e.getMessage().contains("unsupported"), e.getMessage());
  }

  @Test
  public void missingFrameBlockFailsLoudly() throws Exception {
    FakeIpfs ipfs = new FakeIpfs();
    IpfsFrameArchive archive = new IpfsFrameArchive(new IpfsGenomeMirror(ipfs));
    String manifestCid = archive.publish("sheep-1", threeFrames());
    ipfs.store.remove(IpfsCid.of(F3).toString()); // lost block, not corrupted
    IpfsFrameArchive coldReader = new IpfsFrameArchive(new IpfsGenomeMirror(ipfs));
    IOException e = assertThrows(IOException.class, () -> coldReader.fetch(manifestCid));
    assertTrue(e.getMessage().contains("no content"), e.getMessage());
  }

  @Test
  public void publishValidationRejectsEmptyInput() {
    FakeIpfs ipfs = new FakeIpfs();
    IpfsFrameArchive archive = new IpfsFrameArchive(new IpfsGenomeMirror(ipfs));
    assertThrows(IllegalArgumentException.class, () -> archive.publish(null, threeFrames()));
    assertThrows(IllegalArgumentException.class, () -> archive.publish("x", null));
    assertThrows(IllegalArgumentException.class, () -> archive.publish("x", List.of()));
    assertThrows(IllegalArgumentException.class,
        () -> archive.publish("x", Arrays.asList(F1, new byte[0])));
    assertEquals(0, ipfs.store.size(), "invalid input never reaches the transport");
  }

  @Test
  public void emptyManifestFrameListIsRejected() throws Exception {
    FakeIpfs ipfs = new FakeIpfs();
    IpfsFrameArchive archive = new IpfsFrameArchive(new IpfsGenomeMirror(ipfs));
    byte[] empty = ("{\"type\":\"" + IpfsFrameArchive.MANIFEST_TYPE
        + "\",\"version\":1,\"name\":\"x\",\"frames\":[]}").getBytes(StandardCharsets.UTF_8);
    ipfs.put(empty);
    IOException e = assertThrows(IOException.class,
        () -> archive.fetch(IpfsCid.of(empty).toString()));
    assertTrue(e.getMessage().contains("no frames"), e.getMessage());
  }
}
