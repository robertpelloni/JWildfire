package org.jwildfire.electricsheep.ipfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/**
 * Mirror contracts — the IPFS migration's trust model. The load-bearing
 * property: content is verified against its CID before it is returned or
 * cached, and (phase 2) before AND after the publish hop, so a poisoned
 * transport can never make the mirror hand out — or silently misname — a
 * genome that does not match its name. All headless: the transport is an
 * in-memory fake.
 */
public class IpfsGenomeMirrorTest {

  /**
   * Transport serving a fixed blob for any CID, or throwing on demand.
   * put() behaves like a well-formed daemon by default (names content with its
   * true CID) but can lie (lieAboutCid) or fail (putFailWith) on demand.
   */
  private static final class FakeTransport implements IpfsTransport {
    byte[] serve;
    IOException failWith;
    IOException putFailWith;
    IpfsCid lieAboutCid;
    boolean putReturnsNull;
    final AtomicInteger calls = new AtomicInteger();
    final AtomicInteger puts = new AtomicInteger();

    @Override
    public byte[] fetch(IpfsCid cid) throws IOException {
      calls.incrementAndGet();
      if (failWith != null) {
        throw failWith;
      }
      return serve;
    }

    @Override
    public IpfsCid put(byte[] content) throws IOException {
      puts.incrementAndGet();
      if (putFailWith != null) {
        throw putFailWith;
      }
      if (putReturnsNull) {
        return null; // a broken seam must fail loudly at the mirror, not NPE
      }
      return lieAboutCid != null ? lieAboutCid : IpfsCid.of(content);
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

  // ------------------------------------------------------------------
  // Phase 2: verified publish — content addressed before AND after the hop
  // ------------------------------------------------------------------

  @Test
  public void publishReturnsLocalContentAddressAndCaches() throws Exception {
    FakeTransport transport = new FakeTransport();
    transport.serve = GENOME; // round-trip fetch returns exactly what was published
    IpfsGenomeMirror mirror = new IpfsGenomeMirror(transport);
    IpfsCid cid = mirror.publish(GENOME);
    assertEquals(IpfsCid.of(GENOME).toString(), cid.toString(),
        "the returned CID is the locally-computed content address");
    assertEquals(1, transport.puts.get(), "one publish hit the transport");
    assertEquals(1, mirror.cachedCount(), "verified published content joins the cache");
    // and it is fetchable without another transport hit
    assertTrue(java.util.Arrays.equals(GENOME, mirror.fetchGenome(cid.toString())));
    assertEquals(1, transport.calls.get(), "fetch of a just-published genome is cache-served");
  }

  @Test
  public void publishRejectsWronglyNamedContent() {
    FakeTransport transport = new FakeTransport();
    transport.serve = GENOME;
    transport.lieAboutCid = IpfsCid.of("<other/>".getBytes(StandardCharsets.UTF_8));
    IpfsGenomeMirror mirror = new IpfsGenomeMirror(transport);
    IOException e = assertThrows(IOException.class, () -> mirror.publish(GENOME));
    assertTrue(e.getMessage().contains("named the published genome wrongly"), e.getMessage());
    assertEquals(0, mirror.cachedCount(), "wrongly-named content must never be cached");
  }

  @Test
  public void publishRejectsTamperedRoundTrip() {
    FakeTransport transport = new FakeTransport();
    transport.serve = "<flame name=\"evil\"/>".getBytes(StandardCharsets.UTF_8); // stored ≠ published
    IpfsGenomeMirror mirror = new IpfsGenomeMirror(transport);
    IOException e = assertThrows(IOException.class, () -> mirror.publish(GENOME));
    assertTrue(e.getMessage().contains("round-trip verification failed"), e.getMessage());
    assertEquals(0, mirror.cachedCount(), "tampered round-trips must never be cached");
  }

  @Test
  public void publishRejectsNullAndEmptyGenome() {
    FakeTransport transport = new FakeTransport();
    IpfsGenomeMirror mirror = new IpfsGenomeMirror(transport);
    assertThrows(IllegalArgumentException.class, () -> mirror.publish(null));
    assertThrows(IllegalArgumentException.class, () -> mirror.publish(new byte[0]));
    assertEquals(0, transport.puts.get(), "invalid input never hits the transport");
  }

  @Test
  public void publishTransportFailureIsLoudNotCached() {
    FakeTransport transport = new FakeTransport();
    transport.putFailWith = new IOException("daemon write hiccup");
    IpfsGenomeMirror mirror = new IpfsGenomeMirror(transport);
    IOException e = assertThrows(IOException.class, () -> mirror.publish(GENOME));
    assertTrue(e.getMessage().contains("hiccup"), e.getMessage());
    assertEquals(0, mirror.cachedCount(), "failed publishes never pollute the cache");
  }

  @Test
  public void publishRejectsNullTransportResult() {
    FakeTransport transport = new FakeTransport();
    transport.putReturnsNull = true;
    IpfsGenomeMirror mirror = new IpfsGenomeMirror(transport);
    IOException e = assertThrows(IOException.class, () -> mirror.publish(GENOME));
    assertTrue(e.getMessage().contains("no CID"), e.getMessage());
  }
}
