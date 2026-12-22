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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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
    void batchCachesChunkMeshAndReusesIt() throws Exception {
        int port = freePort();
        Process receiver = startReceiver(port);
        try {
            ReceiverClient client = ReceiverClient.connect("127.0.0.1", port, TOKEN, "junit-batch",
                    2000, 2000, true);
            try {
                Protocol.BatchRequest first = quadBatchRequest(true, 0);
                Protocol.BatchResult result = client.drawBatch(first);
                assertFalse(result.error, result.message);
                assertEquals(Protocol.OUTPUT_VERTEX_BYTES_TEXTURED, result.recordBytes);
                assertEquals(1, result.entries.length);
                assertEquals(Protocol.BatchEntryResult.STATUS_OK, result.entries[0].status);
                assertEquals(6, result.entries[0].vertexCount);
                assertEquals(6 * 24, result.vertexData.length);
                ByteBuffer data = ByteBuffer.wrap(result.vertexData).order(ByteOrder.LITTLE_ENDIAN);
                assertEquals(-1.0F, data.getFloat(0), 1e-6);
                assertEquals(-1.0F, data.getFloat(4), 1e-6);
                assertEquals((byte) 255, data.get(20));
                assertEquals((byte) 200, data.get(21));

                // Second request has no inline mesh; receiver uses its cached copy.
                Protocol.BatchRequest second = quadBatchRequest(false, 0);
                Protocol.BatchResult cached = client.drawBatch(second);
                assertEquals(Protocol.BatchEntryResult.STATUS_OK, cached.entries[0].status);
                assertEquals(6, cached.entries[0].vertexCount);
                assertArrayEquals(result.vertexData, cached.vertexData);

                // Untextured batch output is compact (16-byte records).
                Protocol.BatchRequest compactReq = quadBatchRequest(false,
                        Protocol.FLAG_OUTPUT_UNTEXTURED | Protocol.FLAG_RESPONSE_UNCOMPRESSED);
                Protocol.BatchResult compact = client.drawBatch(compactReq);
                assertEquals(16, compact.recordBytes);
                assertEquals(6, compact.entries[0].vertexCount);
                assertEquals(6 * 16, compact.vertexData.length);
                ByteBuffer compactData = ByteBuffer.wrap(compact.vertexData).order(ByteOrder.LITTLE_ENDIAN);
                assertEquals(-1.0F, compactData.getFloat(0), 1e-6);
                assertEquals((byte) 255, compactData.get(12));
                assertEquals((byte) 200, compactData.get(13));
                assertEquals((byte) 100, compactData.get(14));
                assertEquals((byte) 255, compactData.get(15));

                // Unknown mesh revisions report missing instead of failing the batch.
                Protocol.BatchRequest missingReq = quadBatchRequest(false, 0);
                missingReq.entries.get(0).meshRevision = 99;
                Protocol.BatchResult missing = client.drawBatch(missingReq);
                assertEquals(Protocol.BatchEntryResult.STATUS_MESH_MISSING, missing.entries[0].status);
                assertEquals(0, missing.vertexData.length);
            } finally {
                client.close();
            }
        } finally {
            receiver.destroyForcibly();
            receiver.waitFor();
        }
    }

    private static Protocol.BatchRequest quadBatchRequest(boolean inlineMesh, int flags) {
        Protocol.BatchRequest req = new Protocol.BatchRequest();
        req.flags = flags;
        req.viewportWidth = 1280;
        req.viewportHeight = 720;
        req.skyDarken = 1.0F;
        req.colorModulator = new float[]{1, 1, 1, 1};
        req.modelView = Protocol.identity();
        req.projection = Protocol.identity();
        req.texture = "minecraft:textures/atlas/blocks.png";
        req.renderType = "solid";

        Protocol.BatchEntry entry = new Protocol.BatchEntry();
        entry.meshId = 42;
        entry.meshRevision = 1;
        if (inlineMesh) {
            entry.flags = Protocol.FLAG_BATCH_ENTRY_INLINE;
            entry.primitiveMode = "QUADS";
            entry.indexMode = "NONE";
            entry.vertexCount = 4;
            entry.vertexStride = 16;
            entry.elements = new Protocol.Element[]{
                    new Protocol.Element(0, Protocol.TYPE_FLOAT, Protocol.USAGE_POSITION, 0, 3),
                    new Protocol.Element(12, Protocol.TYPE_UBYTE, Protocol.USAGE_COLOR, 0, 4)
            };
            entry.vertexData = new byte[4 * 16];
            ByteBuffer data = ByteBuffer.wrap(entry.vertexData).order(ByteOrder.LITTLE_ENDIAN);
            float[][] positions = {{-1, -1, 0}, {1, -1, 0}, {1, 1, 0}, {-1, 1, 0}};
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
        }
        req.entries.add(entry);
        return req;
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
