package org.jwildfire.electricsheep.ipfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/**
 * Mirror contracts — the phase-1 IPFS migration's trust model. The load-
 * bearing property: content is verified against the requested CID before it
 * is returned or cached, so a poisoned transport can never make the mirror
 * hand out a genome that does not match its name. All headless: the transport
 * is an in-memory fake.
 */
public class IpfsGenomeMirrorTest {

  /** Transport serving a fixed blob for any CID, or throwing on demand. */
  private static final class FakeTransport implements IpfsTransport {
    byte[] serve;
    IOException failWith;
    final AtomicInteger calls = new AtomicInteger();

    @Override
    public byte[] fetch(IpfsCid cid) throws IOException {
      calls.incrementAndGet();
      if (failWith != null) {
        throw failWith;
      }
      return serve;
    }
  }

  private static final byte[] GENOME = "<flame name=\"sheep\"/>".getBytes(StandardCharsets.UTF_8);

  @Test
  public void fetchReturnsVerifiedContent() throws Exception {
    FakeTransport transport = new FakeTransport();
    transport.serve = GENOME;
    IpfsGenomeMirror mirror = new IpfsGenomeMirror(transport);
    byte[] got = mirror.fetchGenome(IpfsCid.of(GENOME).toString());
    assertTrue(java.util.Arrays.equals(GENOME, got), "verified bytes come back intact");
  }

  @Test
  public void tamperedContentIsRejectedNotReturned() {
    FakeTransport transport = new FakeTransport();
    transport.serve = "<flame name=\"evil\"/>".getBytes(StandardCharsets.UTF_8); // wrong bytes
    IpfsGenomeMirror mirror = new IpfsGenomeMirror(transport);
    String cid = IpfsCid.of(GENOME).toString(); // name promises the good genome
    IOException e = assertThrows(IOException.class, () -> mirror.fetchGenome(cid));
    assertTrue(e.getMessage().contains("content mismatch"), e.getMessage());
    assertEquals(0, mirror.cachedCount(), "mismatched content must never be cached");
  }

  @Test
  public void cacheServesRepeatedReadsTransportFree() throws Exception {
    FakeTransport transport = new FakeTransport();
    transport.serve = GENOME;
    IpfsGenomeMirror mirror = new IpfsGenomeMirror(transport);
    String cid = IpfsCid.of(GENOME).toString();
    mirror.fetchGenome(cid);
    mirror.fetchGenome(cid);
    assertEquals(1, transport.calls.get(), "second read must come from the verified cache");
    assertEquals(1, mirror.cachedCount());
  }

  @Test
  public void cachedBytesAreDefendedFromCallerMutation() throws Exception {
    FakeTransport transport = new FakeTransport();
    transport.serve = GENOME;
    IpfsGenomeMirror mirror = new IpfsGenomeMirror(transport);
    String cid = IpfsCid.of(GENOME).toString();
    byte[] expected = GENOME.clone(); // the test mutates the returned copy below
    byte[] first = mirror.fetchGenome(cid);
    first[0] = 'X'; // caller mutation must not poison the cache
    byte[] second = mirror.fetchGenome(cid);
    assertTrue(java.util.Arrays.equals(expected, second), "cache stays pristine");
  }

  @Test
  public void transportFailuresAreNotCached() throws Exception {
    FakeTransport transport = new FakeTransport();
    transport.failWith = new IOException("daemon hiccup");
    IpfsGenomeMirror mirror = new IpfsGenomeMirror(transport);
    String cid = IpfsCid.of(GENOME).toString();
    assertThrows(IOException.class, () -> mirror.fetchGenome(cid));
    assertEquals(0, mirror.cachedCount(), "failures never pollute the cache");
    transport.failWith = null; // daemon recovers
    transport.serve = GENOME;
    assertTrue(java.util.Arrays.equals(GENOME, mirror.fetchGenome(cid)), "retry succeeds after recovery");
  }

  @Test
  public void nullTransportContentFailsLoudly() {
    FakeTransport transport = new FakeTransport();
    transport.serve = null;
    IpfsGenomeMirror mirror = new IpfsGenomeMirror(transport);
    IOException e = assertThrows(IOException.class,
        () -> mirror.fetchGenome(IpfsCid.of(GENOME).toString()));
    assertTrue(e.getMessage().contains("no content"), e.getMessage());
  }

  @Test
  public void malformedCidIsRejectedBeforeAnyTransportCall() {
    FakeTransport transport = new FakeTransport();
    IpfsGenomeMirror mirror = new IpfsGenomeMirror(transport);
    assertThrows(IllegalArgumentException.class, () -> mirror.fetchGenome("not-a-cid"));
    assertEquals(0, transport.calls.get(), "malformed CIDs never hit the network");
  }

  @Test
  public void offlineArchiveImportRoundTrips() throws Exception {
    // putVerified seeds from local bytes (the offline archive case) and the
    // result is fetchable by its computed CID without any transport.
    FakeTransport transport = new FakeTransport();
    IpfsGenomeMirror mirror = new IpfsGenomeMirror(transport);
    mirror.putVerified(GENOME);
    String cid = IpfsGenomeMirror.cidOf(GENOME);
    assertTrue(java.util.Arrays.equals(GENOME, mirror.fetchGenome(cid)));
    assertEquals(0, transport.calls.get(), "seeded content needs no transport");
    assertEquals(1, mirror.cachedCount());
    mirror.clearCache();
    assertEquals(0, mirror.cachedCount());
    assertThrows(IllegalArgumentException.class, () -> mirror.putVerified(null));
    assertThrows(NullPointerException.class, () -> new IpfsGenomeMirror(null));
  }
}
