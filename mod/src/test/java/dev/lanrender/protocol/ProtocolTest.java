package dev.lanrender.protocol;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProtocolTest {
    @Test
    void framesRoundTripWithAndWithoutCompression() throws Exception {
        byte[] small = {1, 2, 3};
        byte[] large = new byte[50_000];
        Arrays.fill(large, (byte) 0x5A);

        for (boolean compress : new boolean[]{false, true}) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Frames.write(out, Protocol.T_DRAW_REQUEST, small, compress);
            Protocol.Frame first = Frames.read(new ByteArrayInputStream(out.toByteArray()));
            assertEquals(Protocol.T_DRAW_REQUEST, first.type());
            assertArrayEquals(small, first.payload());

            out.reset();
            Frames.write(out, Protocol.T_DRAW_RESPONSE, large, compress);
            Protocol.Frame second = Frames.read(new ByteArrayInputStream(out.toByteArray()));
            assertEquals(Protocol.T_DRAW_RESPONSE, second.type());
            assertArrayEquals(large, second.payload());
        }
    }

    @Test
    void drawRequestRoundTrip() throws Exception {
        Protocol.DrawRequest req = new Protocol.DrawRequest();
        req.drawId = 77;
        req.viewportWidth = 1920;
        req.viewportHeight = 1080;
        req.skyDarken = 0.5F;
        req.gamma = 0.25F;
        req.colorModulator = new float[]{1, 0.5F, 0.25F, 1};
        req.modelView = Protocol.identity();
        req.projection = Protocol.identity();
        req.chunkOffsetX = 3;
        req.chunkOffsetY = 4;
        req.chunkOffsetZ = 5;
        req.texture = "minecraft:textures/atlas/blocks.png";
        req.renderType = "solid";
        req.primitiveMode = "QUADS";
        req.indexMode = "SHORT";
        req.vertexCount = 4;
        req.vertexStride = 32;
        req.explicitIndexCount = 6;
        req.elements = new Protocol.Element[]{
                new Protocol.Element(0, Protocol.TYPE_FLOAT, Protocol.USAGE_POSITION, 0, 3)
        };
        req.vertexData = new byte[128];
        req.indexData = new byte[12];
        Arrays.fill(req.indexData, (byte) 1);

        Protocol.DrawRequest decoded = Protocol.decodeDrawRequest(Protocol.encodeDrawRequest(req));
        assertEquals(req.drawId, decoded.drawId);
        assertEquals(req.texture, decoded.texture);
        assertEquals(req.primitiveMode, decoded.primitiveMode);
        assertEquals(req.indexMode, decoded.indexMode);
        assertEquals(req.vertexCount, decoded.vertexCount);
        assertEquals(req.explicitIndexCount, decoded.explicitIndexCount);
        assertEquals(req.elements[0], decoded.elements[0]);
        assertArrayEquals(req.vertexData, decoded.vertexData);
        assertArrayEquals(req.indexData, decoded.indexData);
        assertEquals(req.modelView.length, decoded.modelView.length);
    }

    @Test
    void drawResponseRoundTripAndLengthValidation() throws Exception {
        Protocol.DrawResult res = new Protocol.DrawResult();
        res.drawId = 99;
        res.outputMode = Protocol.OUT_LINES;
        res.vertexCount = 2;
        res.vertexData = new byte[2 * Protocol.OUTPUT_VERTEX_BYTES];
        res.message = "ok";
        Protocol.DrawResult decoded = Protocol.decodeDrawResponse(Protocol.encodeDrawResponse(res));
        assertEquals(res.drawId, decoded.drawId);
        assertEquals(res.outputMode, decoded.outputMode);
        assertEquals(res.recordBytes, decoded.recordBytes);
        assertEquals(res.vertexCount, decoded.vertexCount);
        assertFalse(decoded.error);
        assertEquals("ok", decoded.message);

        Protocol.DrawResult compact = new Protocol.DrawResult();
        compact.drawId = 100;
        compact.recordBytes = Protocol.OUTPUT_VERTEX_BYTES_UNTEXTURED;
        compact.vertexCount = 2;
        compact.vertexData = new byte[2 * Protocol.OUTPUT_VERTEX_BYTES_UNTEXTURED];
        Protocol.DrawResult compactDecoded = Protocol.decodeDrawResponse(Protocol.encodeDrawResponse(compact));
        assertEquals(16, compactDecoded.recordBytes);
        assertEquals(2, compactDecoded.vertexCount);

        Protocol.DrawResult bad = new Protocol.DrawResult();
        bad.vertexCount = 2;
        bad.vertexData = new byte[5];
        IOException error = assertThrows(IOException.class, () ->
                Protocol.decodeDrawResponse(Protocol.encodeDrawResponse(bad)));
        assertTrue(error.getMessage().contains("length"));
    }

    @Test
    void batchRequestRoundTrip() throws Exception {
        Protocol.BatchRequest req = new Protocol.BatchRequest();
        req.drawId = 1234;
        req.flags = Protocol.FLAG_OUTPUT_UNTEXTURED;
        req.viewportWidth = 1920;
        req.viewportHeight = 1080;
        req.skyDarken = 0.75F;
        req.gamma = 0.5F;
        req.colorModulator = new float[]{0.9F, 1.0F, 0.8F, 1.0F};
        req.texture = "minecraft:textures/atlas/blocks.png";
        req.renderType = "solid";

        Protocol.BatchEntry inline = new Protocol.BatchEntry();
        inline.flags = Protocol.FLAG_BATCH_ENTRY_INLINE;
        inline.meshId = 7;
        inline.meshRevision = 3;
        inline.chunkOffsetX = 1.5F;
        inline.chunkOffsetY = -2.0F;
        inline.chunkOffsetZ = 8.0F;
        inline.primitiveMode = "QUADS";
        inline.indexMode = "SHORT";
        inline.vertexCount = 4;
        inline.vertexStride = 24;
        inline.explicitIndexCount = 6;
        inline.elements = new Protocol.Element[]{
                new Protocol.Element(0, Protocol.TYPE_FLOAT, Protocol.USAGE_POSITION, 0, 3),
                new Protocol.Element(12, Protocol.TYPE_FLOAT, Protocol.USAGE_UV, 0, 2),
                new Protocol.Element(20, Protocol.TYPE_UBYTE, Protocol.USAGE_COLOR, 0, 4)
        };
        inline.vertexData = new byte[4 * 24];
        Arrays.fill(inline.vertexData, (byte) 7);
        inline.indexData = new byte[]{0, 0, 1, 0, 2, 0, 0, 0, 2, 0, 3, 0};
        req.entries.add(inline);

        Protocol.BatchEntry cached = new Protocol.BatchEntry();
        cached.meshId = 8;
        cached.meshRevision = 1;
        cached.chunkOffsetX = 4.0F;
        req.entries.add(cached);

        Protocol.BatchRequest decoded = Protocol.decodeBatchRequest(Protocol.encodeBatchRequest(req));
        assertEquals(req.drawId, decoded.drawId);
        assertEquals(req.flags, decoded.flags);
        assertEquals(req.viewportWidth, decoded.viewportWidth);
        assertEquals(req.skyDarken, decoded.skyDarken);
        assertArrayEquals(req.colorModulator, decoded.colorModulator, 0.0F);
        assertArrayEquals(req.modelView, decoded.modelView, 0.0F);
        assertArrayEquals(req.projection, decoded.projection, 0.0F);
        assertEquals(req.texture, decoded.texture);
        assertEquals(2, decoded.entries.size());
        Protocol.BatchEntry d0 = decoded.entries.get(0);
        assertEquals(inline.meshId, d0.meshId);
        assertEquals(inline.meshRevision, d0.meshRevision);
        assertEquals(inline.chunkOffsetY, d0.chunkOffsetY);
        assertEquals(inline.primitiveMode, d0.primitiveMode);
        assertEquals(inline.indexMode, d0.indexMode);
        assertEquals(inline.vertexCount, d0.vertexCount);
        assertEquals(inline.vertexStride, d0.vertexStride);
        assertEquals(inline.explicitIndexCount, d0.explicitIndexCount);
        assertEquals(3, d0.elements.length);
        assertEquals(inline.elements[1], d0.elements[1]);
        assertArrayEquals(inline.vertexData, d0.vertexData);
        assertArrayEquals(inline.indexData, d0.indexData);
        Protocol.BatchEntry d1 = decoded.entries.get(1);
        assertFalse(d1.hasInlineMesh());
        assertEquals(cached.meshId, d1.meshId);
        assertEquals(cached.chunkOffsetX, d1.chunkOffsetX);
        assertEquals(0, d1.vertexCount);
        assertEquals(0, d1.vertexData.length);
        assertEquals(0, d1.elements.length);
    }

    @Test
    void batchResponseRoundTripAndRangeValidation() throws Exception {
        Protocol.BatchResult res = new Protocol.BatchResult();
        res.drawId = 4321;
        res.recordBytes = Protocol.OUTPUT_VERTEX_BYTES_UNTEXTURED;
        res.vertexData = new byte[6 * 16];
        Arrays.fill(res.vertexData, (byte) 3);
        Protocol.BatchEntryResult ok = new Protocol.BatchEntryResult();
        ok.status = Protocol.BatchEntryResult.STATUS_OK;
        ok.vertexStart = 0;
        ok.vertexCount = 6;
        Protocol.BatchEntryResult missing = new Protocol.BatchEntryResult();
        missing.status = Protocol.BatchEntryResult.STATUS_MESH_MISSING;
        missing.message = "missing mesh";
        res.entries = new Protocol.BatchEntryResult[]{ok, missing};

        Protocol.BatchResult decoded = Protocol.decodeBatchResponse(Protocol.encodeBatchResponse(res));
        assertEquals(res.drawId, decoded.drawId);
        assertFalse(decoded.error);
        assertEquals(16, decoded.recordBytes);
        assertEquals(2, decoded.entries.length);
        assertEquals(Protocol.BatchEntryResult.STATUS_OK, decoded.entries[0].status);
        assertEquals(6, decoded.entries[0].vertexCount);
        assertEquals(Protocol.BatchEntryResult.STATUS_MESH_MISSING, decoded.entries[1].status);
        assertEquals("missing mesh", decoded.entries[1].message);
        assertArrayEquals(res.vertexData, decoded.vertexData);

        Protocol.BatchResult bad = new Protocol.BatchResult();
        bad.recordBytes = 16;
        bad.vertexData = new byte[16];
        Protocol.BatchEntryResult outOfRange = new Protocol.BatchEntryResult();
        outOfRange.vertexStart = 1;
        outOfRange.vertexCount = 2;
        bad.entries = new Protocol.BatchEntryResult[]{outOfRange};
        assertThrows(IOException.class, () ->
                Protocol.decodeBatchResponse(Protocol.encodeBatchResponse(bad)));
    }
}
