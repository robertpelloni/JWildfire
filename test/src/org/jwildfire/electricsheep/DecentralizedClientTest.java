package org.jwildfire.electricsheep;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.jwildfire.electricsheep.ipfs.IpfsCid;
import org.jwildfire.electricsheep.ipfs.IpfsGenomeMirror;
import org.jwildfire.electricsheep.ipfs.IpfsTransport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * DecentralizedClient against an in-process mock tracking server — headless,
 * no network beyond loopback. Verifies the poll/result protocol end to end,
 * plus the phase-2 IPFS paths (ipfs: payload resolution through the verified
 * mirror, and CID-referenced frame submission) with an in-memory fake IPFS
 * transport so no daemon is involved.
 */
public class DecentralizedClientTest {

  /** In-memory IPFS transport: put stores under the true CID, fetch serves it back. */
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

  private ServerSocket serverSocket;
  private Thread serverThread;
  private int port;
  private final List<String> receivedLines = new ArrayList<>();
  private final AtomicReference<String> pollResponse = new AtomicReference<>();
  private final AtomicReference<String> ackResponse = new AtomicReference<>();
  private volatile boolean respondGarbage;

  @BeforeEach
  public void setUp() throws IOException {
    serverSocket = new ServerSocket(0);
    port = serverSocket.getLocalPort();
    pollResponse.set("{\"type\":\"job\",\"jobId\":\"sheep-1\",\"frames\":300,\"payload\":\"flame-params\"}");
    ackResponse.set("{\"type\":\"ack\",\"jobId\":\"sheep-1\"}");
    respondGarbage = false;

    serverThread = new Thread(() -> {
      try (Socket socket = serverSocket.accept();
          BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
          PrintWriter out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)) {
        String line;
        while ((line = in.readLine()) != null) {
          synchronized (receivedLines) {
            receivedLines.add(line);
          }
          if (respondGarbage) {
            out.println("this is not json");
          }
          else if (line.contains("\"poll\"")) {
            out.println(pollResponse.get());
          }
          else if (line.contains("\"result-cid\"")) {
            // CID-referenced frame submissions get the same ack handshake
            out.println(ackResponse.get());
          }
          else if (line.contains("\"result\"")) {
            out.println(ackResponse.get());
          }
        }
      }
      catch (IOException ignored) {
        // server teardown
      }
    });
    serverThread.setDaemon(true);
    serverThread.start();
  }

  @AfterEach
  public void tearDown() throws IOException {
    serverSocket.close();
    serverThread.interrupt();
  }

  @Test
  public void testPollReturnsJob() throws Exception {
    try (DecentralizedClient client = new DecentralizedClient("127.0.0.1", port, 5000)) {
      Optional<DecentralizedClient.RenderJob> job = client.pollJob();
      assertTrue(job.isPresent());
      assertEquals("sheep-1", job.get().jobId());
      assertEquals(300, job.get().frames());
      assertEquals("flame-params", job.get().payload());
    }
    synchronized (receivedLines) {
      assertTrue(receivedLines.get(0).contains("\"type\":\"poll\""), "wire: " + receivedLines.get(0));
    }
  }

  @Test
  public void testPollIdleReturnsEmpty() throws Exception {
    pollResponse.set("{\"type\":\"idle\"}");
    try (DecentralizedClient client = new DecentralizedClient("127.0.0.1", port, 5000)) {
      assertFalse(client.pollJob().isPresent());
    }
  }

  @Test
  public void testSubmitFrameRoundTripsBase64AndAcks() throws Exception {
    byte[] frame = new byte[] { 1, 2, 3, (byte) 250, 0, 42 };
    try (DecentralizedClient client = new DecentralizedClient("127.0.0.1", port, 5000)) {
      DecentralizedClient.RenderJob job = client.pollJob().orElseThrow();
      client.submitFrame(job, 7, frame);
    }
    synchronized (receivedLines) {
      String resultLine = receivedLines.get(1);
      assertTrue(resultLine.contains("\"type\":\"result\""), "wire: " + resultLine);
      assertTrue(resultLine.contains("\"jobId\":\"sheep-1\""), "wire: " + resultLine);
      assertTrue(resultLine.contains("\"frame\":7"), "wire: " + resultLine);
      String data = DecentralizedClient.Protocol.stringField(resultLine, "data");
      assertArrayEquals(frame, Base64.getDecoder().decode(data), "frame bytes round-trip");
    }
  }

  @Test
  public void testFrameIndexBoundsEnforced() throws Exception {
    try (DecentralizedClient client = new DecentralizedClient("127.0.0.1", port, 5000)) {
      DecentralizedClient.RenderJob job = client.pollJob().orElseThrow();
      assertThrows(IllegalArgumentException.class, () -> client.submitFrame(job, 300, new byte[] { 1 }));
      assertThrows(IllegalArgumentException.class, () -> client.submitFrame(job, -1, new byte[] { 1 }));
    }
  }

  @Test
  public void testProtocolViolationSurfacesAsIOException() throws Exception {
    respondGarbage = true;
    try (DecentralizedClient client = new DecentralizedClient("127.0.0.1", port, 5000)) {
      assertThrows(IOException.class, client::pollJob);
    }
  }

  @Test
  public void testConnectionRefusedIsGraceful() throws Exception {
    try (DecentralizedClient client = new DecentralizedClient("127.0.0.1", 1, 500)) {
      assertThrows(IOException.class, client::pollJob);
    }
    // close() on a never-connected client is safe
    try (DecentralizedClient client = new DecentralizedClient("127.0.0.1", 1, 500)) {
      // closing without connecting: no exception
    }
    catch (IOException e) {
      throw new AssertionError("close() must not require a connection", e);
    }
  }

  @Test
  public void testCloseIsIdempotent() throws Exception {
    DecentralizedClient client = new DecentralizedClient("127.0.0.1", port, 5000);
    client.pollJob();
    client.close();
    client.close();
  }

  @Test
  public void testConstructorValidation() {
    assertThrows(IllegalArgumentException.class, () -> new DecentralizedClient("", 8080));
    assertThrows(IllegalArgumentException.class, () -> new DecentralizedClient("localhost", 0));
    assertThrows(IllegalArgumentException.class, () -> new DecentralizedClient("localhost", 70000));
    assertThrows(IllegalArgumentException.class, () -> new DecentralizedClient("localhost", 8080, -1));
    assertThrows(IllegalArgumentException.class, () -> new DecentralizedClient.RenderJob("x", 0, "p"));
  }

  // ------------------------------------------------------------------
  // Phase 2: IPFS genome/frame exchange (verified mirror, legacy fallback)
  // ------------------------------------------------------------------

  private static final byte[] IPFS_GENOME = "<flame name=\"ipfs-sheep\"/>".getBytes(StandardCharsets.UTF_8);

  @Test
  public void testIpfsPayloadResolvesThroughVerifiedMirror() throws Exception {
    FakeIpfs ipfs = new FakeIpfs();
    ipfs.put(IPFS_GENOME);
    String cid = IpfsCid.of(IPFS_GENOME).toString();
    pollResponse.set("{\"type\":\"job\",\"jobId\":\"sheep-1\",\"frames\":300,\"payload\":\"ipfs:" + cid + "\"}");
    try (DecentralizedClient client = new DecentralizedClient("127.0.0.1", port, 5000)
        .withIpfsMirror(new IpfsGenomeMirror(ipfs))) {
      DecentralizedClient.RenderJob job = client.pollJob().orElseThrow();
      // Callers see plain genome XML regardless of the transport underneath.
      assertEquals(new String(IPFS_GENOME, StandardCharsets.UTF_8), job.payload());
    }
  }

  @Test
  public void testIpfsPayloadWithoutMirrorFailsLoudly() {
    String cid = IpfsCid.of(IPFS_GENOME).toString();
    pollResponse.set("{\"type\":\"job\",\"jobId\":\"sheep-1\",\"frames\":300,\"payload\":\"ipfs:" + cid + "\"}");
    try (DecentralizedClient client = new DecentralizedClient("127.0.0.1", port, 5000)) {
      IOException e = assertThrows(IOException.class, client::pollJob);
      assertTrue(e.getMessage().contains("no IPFS mirror"), e.getMessage());
    }
    catch (IOException e) {
      throw new AssertionError("client close failed", e);
    }
  }

  @Test
  public void testIpfsPayloadWithTamperedMirrorGenomeIsRejected() {
    FakeIpfs ipfs = new FakeIpfs();
    String cid = IpfsCid.of(IPFS_GENOME).toString(); // job promises the good genome
    // Poisoned mirror: answers that CID with different bytes. (Storing the
    // evil genome under its own CID would be a plain "missing block" instead.)
    ipfs.store.put(cid, "<flame name=\"evil\"/>".getBytes(StandardCharsets.UTF_8));
    pollResponse.set("{\"type\":\"job\",\"jobId\":\"sheep-1\",\"frames\":300,\"payload\":\"ipfs:" + cid + "\"}");
    try (DecentralizedClient client = new DecentralizedClient("127.0.0.1", port, 5000)
        .withIpfsMirror(new IpfsGenomeMirror(ipfs))) {
      IOException e = assertThrows(IOException.class, client::pollJob);
      assertTrue(e.getMessage().contains("content mismatch"), e.getMessage());
    }
    catch (IOException e) {
      throw new AssertionError("client close failed", e);
    }
  }

  @Test
  public void testSubmitFrameByCidPublishesAndAcks() throws Exception {
    FakeIpfs ipfs = new FakeIpfs();
    byte[] frame = new byte[] { 9, 8, 7, 6 };
    try (DecentralizedClient client = new DecentralizedClient("127.0.0.1", port, 5000)
        .withIpfsMirror(new IpfsGenomeMirror(ipfs))) {
      DecentralizedClient.RenderJob job = client.pollJob().orElseThrow();
      String cid = client.submitFrameByCid(job, 3, frame);
      assertEquals(IpfsCid.of(frame).toString(), cid, "returned CID is the frame's content address");
      assertArrayEquals(frame, ipfs.fetch(IpfsCid.parse(cid)), "frame is retrievable by its CID");
    }
    synchronized (receivedLines) {
      String resultLine = receivedLines.get(1);
      assertTrue(resultLine.contains("\"type\":\"result-cid\""), "wire: " + resultLine);
      assertTrue(resultLine.contains("\"jobId\":\"sheep-1\""), "wire: " + resultLine);
      assertTrue(resultLine.contains("\"frame\":3"), "wire: " + resultLine);
      assertTrue(resultLine.contains(IpfsCid.of(frame).toString()), "wire carries the CID: " + resultLine);
    }
  }

  @Test
  public void testSubmitFrameByCidWithoutMirrorIsRejected() throws Exception {
    try (DecentralizedClient client = new DecentralizedClient("127.0.0.1", port, 5000)) {
      DecentralizedClient.RenderJob job = client.pollJob().orElseThrow();
      assertThrows(IllegalStateException.class,
          () -> client.submitFrameByCid(job, 0, new byte[] { 1 }));
    }
  }
}
