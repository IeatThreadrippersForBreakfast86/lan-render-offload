package dev.lanrender.protocol;

import dev.lanrender.net.ReceiverClient;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Starts the compiled Go receiver and talks to it with the mod's production
 * client and protocol classes. Skipped when the receiver binary has not been
 * built yet (see receiver/build.sh or build-windows.bat).
 */
class ReceiverIntegrationTest {
    private static final String TOKEN = "integration-secret";

    @Test
    void clientHandshakesAndReceivesProjectedGeometry() throws Exception {
        int port = freePort();
        Process receiver = startReceiver(port);
        try {
            ReceiverClient client = ReceiverClient.connect("127.0.0.1", port, TOKEN, "junit",
                    2000, 2000, true);
            try {
                long nonce = 0x1122334455667788L;
                assertEquals(nonce, client.ping(nonce));

                Protocol.DrawRequest request = triangleRequest();
                Protocol.DrawResult result = client.draw(request);
                assertFalse(result.error, result.message);
                assertEquals(result.drawId, request.drawId);
                assertEquals(Protocol.OUT_TRIANGLES, result.outputMode);
                assertEquals(3, result.vertexCount);
                assertEquals(3 * Protocol.OUTPUT_VERTEX_BYTES, result.vertexData.length);

                ByteBuffer data = ByteBuffer.wrap(result.vertexData).order(ByteOrder.LITTLE_ENDIAN);
                // Vertex 0 of the input triangle is (-1,-1,0) and the color is white.
                assertEquals(-1.0F, data.getFloat(0), 1e-6);
                assertEquals(-1.0F, data.getFloat(4), 1e-6);
                assertEquals(0.0F, data.getFloat(8), 1e-6);
                assertEquals((byte) 255, data.get(20));
                // Vertex 2 is (0,1,0).
                assertEquals(0.0F, data.getFloat(48), 1e-6);
                assertEquals(1.0F, data.getFloat(52), 1e-6);

                // A second draw checks that the connection remains usable.
                Protocol.DrawResult second = client.draw(triangleRequest());
                assertEquals(3, second.vertexCount);
            } finally {
                client.close();
            }
        } finally {
            receiver.destroyForcibly();
            receiver.waitFor();
        }
    }

    @Test
    void wrongTokenIsRejected() throws Exception {
        int port = freePort();
        Process receiver = startReceiver(port);
        try {
            IOException error = assertThrows(IOException.class, () ->
                    ReceiverClient.connect("127.0.0.1", port, "wrong-token", "junit", 2000, 2000, true));
            assertTrue(error.getMessage().contains("rejected"), error.getMessage());
        } finally {
            receiver.destroyForcibly();
            receiver.waitFor();
        }
    }

    private static Protocol.DrawRequest triangleRequest() {
        Protocol.DrawRequest req = new Protocol.DrawRequest();
        req.viewportWidth = 1280;
        req.viewportHeight = 720;
        req.skyDarken = 1.0F;
        req.gamma = 0.0F;
        req.primitiveMode = "TRIANGLES";
        req.indexMode = "NONE";
        req.vertexCount = 3;
        req.vertexStride = 16;
        req.elements = new Protocol.Element[]{
                new Protocol.Element(0, Protocol.TYPE_FLOAT, Protocol.USAGE_POSITION, 0, 3),
                new Protocol.Element(12, Protocol.TYPE_UBYTE, Protocol.USAGE_COLOR, 0, 4)
        };
        req.vertexData = new byte[3 * 16];
        ByteBuffer data = ByteBuffer.wrap(req.vertexData).order(ByteOrder.LITTLE_ENDIAN);
        float[][] positions = {{-1, -1, 0}, {1, -1, 0}, {0, 1, 0}};
        for (int i = 0; i < positions.length; i++) {
            int base = i * 16;
            data.putFloat(base, positions[i][0]);
            data.putFloat(base + 4, positions[i][1]);
            data.putFloat(base + 8, positions[i][2]);
            data.put(base + 12, (byte) 255);
            data.put(base + 13, (byte) 200);
            data.put(base + 14, (byte) 100);
            data.put(base + 15, (byte) 255);
        }
        return req;
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static Process startReceiver(int port) throws Exception {
        Path binary = Path.of("..", "receiver", "dist", "lanrender-receiver").toAbsolutePath().normalize();
        Assumptions.assumeTrue(Files.isExecutable(binary),
                "receiver binary not built; run receiver/build.sh or receiver/build-windows.bat first");
        ProcessBuilder builder = new ProcessBuilder(
                binary.toString(), "-listen", "127.0.0.1:" + port, "-token", TOKEN, "-quiet");
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        Process process = builder.start();
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (!process.isAlive()) {
                throw new IllegalStateException("receiver exited early with code " + process.exitValue());
            }
            try (Socket probe = new Socket()) {
                probe.connect(new InetSocketAddress("127.0.0.1", port), 100);
                return process;
            } catch (IOException notReady) {
                Thread.sleep(25);
            }
        }
        process.destroyForcibly();
        throw new IllegalStateException("receiver did not open port " + port);
    }
}
