package com.github.dropguard.summer.tck.web.server;

import static org.junit.jupiter.api.Assertions.*;

import com.github.dropguard.summer.core.BeanContainer;
import com.github.dropguard.summer.tck.web.RoutingFixtureController;
import com.github.dropguard.summer.tck.web.fixtures.BackpressureWsRouteProvider;
import com.github.dropguard.summer.test.annotation.DualEngine;
import com.github.dropguard.summer.test.annotation.SummerTest;
import com.github.dropguard.summer.test.annotation.TestProfile;
import com.github.dropguard.summer.web.server.NettyServerRunner;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Transport-level contract for outbound backpressure: stalled peers close without client reads,
 * while readers keep streaming. The watchdog's precise timing is covered by
 * OutboundStallHandlerTest; these tests wait for server-side closure before draining to EOF so
 * reads cannot relieve the stall.
 */
@SummerTest
@TestProfile(OutboundStallProfile.class)
class OutboundBackpressureIntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @DualEngine
    void broadcastKeepsFlowingToReadersWhileStalledMemberIsClosed(BeanContainer container)
            throws Exception {
        int port = container.getBean(NettyServerRunner.class).getPort();
        try (var flood = BackpressureWsRouteProvider.armFlood();
                Socket staller = openRawWebSocket(port, "/ws-flood")) {
            HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
            try {
                CountDownLatch messagesAfterClose = new CountDownLatch(100);
                var handshake =
                        client.newWebSocketBuilder()
                                .connectTimeout(TIMEOUT)
                                .buildAsync(
                                        URI.create("ws://localhost:" + port + "/ws-flood"),
                                        new WebSocket.Listener() {
                                            @Override
                                            public CompletionStage<?> onText(
                                                    WebSocket ws, CharSequence data, boolean last) {
                                                if (flood.isStallerClosed()) {
                                                    messagesAfterClose.countDown();
                                                }
                                                ws.request(1);
                                                return null;
                                            }
                                        });
                try {
                    WebSocket reader = handshake.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                    try {
                        reader.sendText("flood", true).get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                        assertTrue(
                                flood.awaitStallerClosed(),
                                "stalled broadcast member was not closed");
                        assertTrue(
                                messagesAfterClose.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS),
                                "reader must keep receiving after the stalled member closes");
                        assertEof(staller);
                    } finally {
                        reader.abort();
                    }
                } finally {
                    handshake.cancel(true);
                }
            } finally {
                client.shutdownNow();
                assertTrue(client.awaitTermination(TIMEOUT), "WebSocket client did not terminate");
            }
        }
    }

    @DualEngine
    void stalledSseClientIsClosedAtTheStallBudget(BeanContainer container) throws Exception {
        int port = container.getBean(NettyServerRunner.class).getPort();
        CountDownLatch closed = RoutingFixtureController.observeSseFlood();
        try (Socket staller = openRawGet(port, "/rt/sse/flood", true)) {
            assertTrue(
                    closed.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS),
                    "stalled SSE stream was not closed without reads");
            assertEof(staller);
        }
    }

    @DualEngine
    void readingClientStreamsUnaffected(BeanContainer container) throws Exception {
        int port = container.getBean(NettyServerRunner.class).getPort();
        CountDownLatch closed = RoutingFixtureController.observeSseFlood();
        try (Socket reader = openRawGet(port, "/rt/sse/flood", false)) {
            byte[] buf = new byte[16 * 1024];
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            int received = 0;
            // Count wire bytes rather than read calls: TCP may split or combine chunks.
            while (received < 200 * buf.length) {
                int n = readBeforeDeadline(reader, buf, deadline);
                assertTrue(n >= 0, "a reading client must receive the stream without stalls");
                received += n;
            }
        }
        assertTrue(
                closed.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS),
                "SSE sender must finish when its client disconnects");
    }

    private static Socket openRawGet(int port, String path, boolean stalled) throws IOException {
        return openRaw(port, "GET " + path + " HTTP/1.1\r\nHost: localhost\r\n\r\n", 200, stalled);
    }

    /** Completes the RFC 6455 handshake; subsequent reads wait for server-side closure. */
    private static Socket openRawWebSocket(int port, String path) throws IOException {
        return openRaw(
                port,
                "GET "
                        + path
                        + " HTTP/1.1\r\n"
                        + "Host: localhost\r\n"
                        + "Upgrade: websocket\r\n"
                        + "Connection: Upgrade\r\n"
                        + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
                        + "Sec-WebSocket-Version: 13\r\n"
                        + "X-Stalled-Client: true\r\n\r\n",
                101,
                true);
    }

    private static Socket openRaw(int port, String request, int status, boolean stalled)
            throws IOException {
        Socket socket = new Socket();
        boolean connected = false;
        try {
            // Set before connect so TCP cannot negotiate a large receive window for the staller.
            if (stalled) {
                socket.setReceiveBufferSize(8 * 1024);
            }
            socket.connect(new InetSocketAddress("localhost", port), (int) TIMEOUT.toMillis());
            socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
            readHead(socket, status);
            connected = true;
            return socket;
        } finally {
            if (!connected) {
                socket.close();
            }
        }
    }

    private static void readHead(Socket socket, int expectedStatus) throws IOException {
        StringBuilder head = new StringBuilder();
        byte[] oneByte = new byte[1];
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (!head.toString().endsWith("\r\n\r\n")) {
            assertTrue(
                    readBeforeDeadline(socket, oneByte, deadline) >= 0, "incomplete response head");
            head.append((char) oneByte[0]);
            assertTrue(head.length() <= 16 * 1024, "response head is too large");
        }
        assertTrue(
                head.toString().startsWith("HTTP/1.1 " + expectedStatus + " "),
                "unexpected handshake response: " + head);
    }

    /** Drain only after closure has been observed, with one deadline across all reads. */
    private static void assertEof(Socket socket) throws IOException {
        byte[] buf = new byte[8192];
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        try {
            while (readBeforeDeadline(socket, buf, deadline) >= 0) {
                // Discard data already queued before the server closed.
            }
        } catch (SocketTimeoutException e) {
            fail("server closed, but no EOF arrived within the 5 s total drain deadline", e);
        }
    }

    private static int readBeforeDeadline(Socket socket, byte[] buf, long deadline)
            throws IOException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new SocketTimeoutException("stream exceeded its total read deadline");
        }
        socket.setSoTimeout((int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)));
        return socket.getInputStream().read(buf);
    }
}
