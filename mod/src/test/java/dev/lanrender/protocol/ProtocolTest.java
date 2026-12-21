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
        assertEquals(res.vertexCount, decoded.vertexCount);
        assertFalse(decoded.error);
        assertEquals("ok", decoded.message);

        Protocol.DrawResult bad = new Protocol.DrawResult();
        bad.vertexCount = 2;
        bad.vertexData = new byte[5];
        IOException error = assertThrows(IOException.class, () ->
                Protocol.decodeDrawResponse(Protocol.encodeDrawResponse(bad)));
        assertTrue(error.getMessage().contains("length"));
    }
}
