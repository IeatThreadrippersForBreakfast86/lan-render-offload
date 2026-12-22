package dev.lanrender.protocol;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Wire protocol shared by the mod and the receiver app. The receiver has a Go
 * implementation of the same format in receiver/protocol.go.
 */
public final class Protocol {
    public static final int VERSION = 2;
    public static final int DEFAULT_PORT = 25570;

    public static final byte T_HELLO = 1;
    public static final byte T_WELCOME = 2;
    public static final byte T_DRAW_REQUEST = 3;
    public static final byte T_DRAW_RESPONSE = 4;
    public static final byte T_PING = 5;
    public static final byte T_PONG = 6;
    public static final byte T_DRAW_BATCH_REQUEST = 7;
    public static final byte T_DRAW_BATCH_RESPONSE = 8;

    /** Bit 0 of BatchRequest flags: return 16-byte untextured records. */
    public static final int FLAG_OUTPUT_UNTEXTURED = 1;
    /** Bit 1 of Draw/BatchRequest flags: send the response frame uncompressed. */
    public static final int FLAG_RESPONSE_UNCOMPRESSED = 2;
    /** Bit 0 of BatchEntry flags: inline mesh fields follow the entry header. */
    public static final int FLAG_BATCH_ENTRY_INLINE = 1;
    public static final Element[] NO_ELEMENTS = new Element[0];
    public static final byte[] NO_BYTES = new byte[0];

    // VertexFormatElement.Usage categories used on the wire.
    public static final int USAGE_POSITION = 0;
    public static final int USAGE_NORMAL = 1;
    public static final int USAGE_COLOR = 2;
    public static final int USAGE_UV = 3;
    public static final int USAGE_GENERIC = 4;

    // Component types used on the wire.
    public static final int TYPE_FLOAT = 0;
    public static final int TYPE_UBYTE = 1;
    public static final int TYPE_BYTE = 2;
    public static final int TYPE_USHORT = 3;
    public static final int TYPE_SHORT = 4;
    public static final int TYPE_UINT = 5;
    public static final int TYPE_INT = 6;

    // Output primitive modes.
    public static final int OUT_TRIANGLES = 0;
    public static final int OUT_LINES = 1;

    public static final int OUTPUT_VERTEX_BYTES = 24;
    public static final int OUTPUT_VERTEX_BYTES_TEXTURED = 24;
    public static final int OUTPUT_VERTEX_BYTES_UNTEXTURED = 16;

    private Protocol() {
    }

    public record Element(int offset, int type, int usage, int uvIndex, int count) {
    }

    public static final class DrawRequest {
        public long drawId;
        public int flags;
        public int viewportWidth;
        public int viewportHeight;
        public float skyDarken = 1.0F;
        public float gamma;
        public float[] colorModulator = {1.0F, 1.0F, 1.0F, 1.0F};
        public float[] modelView = identity();
        public float[] projection = identity();
        public float chunkOffsetX;
        public float chunkOffsetY;
        public float chunkOffsetZ;
        public String texture = "";
        public String renderType = "";
        public String primitiveMode = "TRIANGLES";
        /** "NONE", "SHORT" or "INT". "NONE" means vertices are used in order. */
        public String indexMode = "NONE";
        public int vertexCount;
        public int vertexStride;
        public int explicitIndexCount;
        public Element[] elements = new Element[0];
        public byte[] vertexData = new byte[0];
        public byte[] indexData = new byte[0];
    }

    public static final class DrawResult {
        public long drawId;
        public boolean error;
        public int outputMode = OUT_TRIANGLES;
        public int recordBytes = OUTPUT_VERTEX_BYTES_TEXTURED;
        public int vertexCount;
        public byte[] vertexData = new byte[0];
        public String message = "";

        public static DrawResult error(long drawId, String message) {
            DrawResult r = new DrawResult();
            r.drawId = drawId;
            r.error = true;
            r.message = message == null ? "receiver error" : message;
            return r;
        }
    }

    public record Welcome(int status, String message) {
        public boolean ok() {
            return status == 0;
        }
    }

    public record Frame(byte type, byte[] payload) {
    }

    /** One cached chunk mesh reference or inline upload inside a batch request. */
    public static final class BatchEntry {
        public long meshId;
        public int meshRevision;
        public int flags;
        public float chunkOffsetX;
        public float chunkOffsetY;
        public float chunkOffsetZ;
        /** Empty when the receiver already has this mesh revision. */
        public String primitiveMode = "";
        public String indexMode = "";
        public int vertexCount;
        public int vertexStride;
        public int explicitIndexCount;
        public Element[] elements = NO_ELEMENTS;
        public byte[] vertexData = NO_BYTES;
        public byte[] indexData = NO_BYTES;

        public boolean hasInlineMesh() {
            return (flags & FLAG_BATCH_ENTRY_INLINE) != 0;
        }

        public void reset() {
            meshId = 0L;
            meshRevision = 0;
            flags = 0;
            chunkOffsetX = 0.0F;
            chunkOffsetY = 0.0F;
            chunkOffsetZ = 0.0F;
            primitiveMode = "";
            indexMode = "";
            vertexCount = 0;
            vertexStride = 0;
            explicitIndexCount = 0;
            elements = NO_ELEMENTS;
            vertexData = NO_BYTES;
            indexData = NO_BYTES;
        }
    }

    /** Several static chunk meshes drawn with one shared matrix/lighting state. */
    public static final class BatchRequest {
        public long drawId;
        public int flags;
        public int viewportWidth;
        public int viewportHeight;
        public float skyDarken = 1.0F;
        public float gamma;
        public float[] colorModulator = {1.0F, 1.0F, 1.0F, 1.0F};
        public float[] modelView = identity();
        public float[] projection = identity();
        public String texture = "";
        public String renderType = "";
        public List<BatchEntry> entries = new ArrayList<>();
    }

    public static final class BatchEntryResult {
        public static final int STATUS_OK = 0;
        public static final int STATUS_MESH_MISSING = 1;
        public static final int STATUS_ERROR = 2;

        public int status;
        public int vertexStart;
        public int vertexCount;
        public String message = "";
    }

    public static final class BatchResult {
        public long drawId;
        public boolean error;
        public int recordBytes = OUTPUT_VERTEX_BYTES_TEXTURED;
        public BatchEntryResult[] entries = new BatchEntryResult[0];
        public byte[] vertexData = new byte[0];
        public String message = "";
    }

    public static float[] identity() {
        return new float[]{
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                0, 0, 0, 1
        };
    }

    public static byte[] encodeHello(String token, String clientName) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(VERSION);
            writeString(out, token == null ? "" : token);
            writeString(out, clientName == null ? "" : clientName);
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Welcome decodeWelcome(byte[] payload) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
        int status = in.readUnsignedByte();
        String message = readString(in);
        return new Welcome(status, message);
    }

    public static byte[] encodeWelcome(Welcome welcome) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeByte(welcome.status());
            writeString(out, welcome.message());
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] encodePing(long nonce) {
        byte[] out = new byte[8];
        for (int i = 0; i < 8; i++) {
            out[i] = (byte) (nonce >>> (56 - i * 8));
        }
        return out;
    }

    public static byte[] encodeDrawRequest(DrawRequest req) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(256 + req.vertexData.length);
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeLong(req.drawId);
            out.writeInt(req.flags);
            out.writeInt(req.viewportWidth);
            out.writeInt(req.viewportHeight);
            out.writeFloat(req.skyDarken);
            out.writeFloat(req.gamma);
            writeFloats(out, req.colorModulator, 4);
            writeFloats(out, req.modelView, 16);
            writeFloats(out, req.projection, 16);
            out.writeFloat(req.chunkOffsetX);
            out.writeFloat(req.chunkOffsetY);
            out.writeFloat(req.chunkOffsetZ);
            writeString(out, req.texture == null ? "" : req.texture);
            writeString(out, req.renderType == null ? "" : req.renderType);
            writeString(out, req.primitiveMode == null ? "TRIANGLES" : req.primitiveMode);
            writeString(out, req.indexMode == null ? "NONE" : req.indexMode);
            out.writeInt(req.vertexCount);
            out.writeInt(req.vertexStride);
            out.writeInt(req.explicitIndexCount);
            out.writeInt(req.elements.length);
            for (Element e : req.elements) {
                out.writeByte(e.offset());
                out.writeByte(e.type());
                out.writeByte(e.usage());
                out.writeByte(e.uvIndex());
                out.writeByte(e.count());
            }
            out.writeInt(req.vertexData.length);
            out.write(req.vertexData);
            out.writeInt(req.indexData.length);
            out.write(req.indexData);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static DrawRequest decodeDrawRequest(byte[] payload) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
        DrawRequest req = new DrawRequest();
        req.drawId = in.readLong();
        req.flags = in.readInt();
        req.viewportWidth = in.readInt();
        req.viewportHeight = in.readInt();
        req.skyDarken = in.readFloat();
        req.gamma = in.readFloat();
        req.colorModulator = readFloats(in, 4);
        req.modelView = readFloats(in, 16);
        req.projection = readFloats(in, 16);
        req.chunkOffsetX = in.readFloat();
        req.chunkOffsetY = in.readFloat();
        req.chunkOffsetZ = in.readFloat();
        req.texture = readString(in);
        req.renderType = readString(in);
        req.primitiveMode = readString(in);
        req.indexMode = readString(in);
        req.vertexCount = in.readInt();
        req.vertexStride = in.readInt();
        req.explicitIndexCount = in.readInt();
        int elementCount = in.readInt();
        if (elementCount < 0 || elementCount > 32) {
            throw new IOException("invalid element count: " + elementCount);
        }
        req.elements = new Element[elementCount];
        for (int i = 0; i < elementCount; i++) {
            req.elements[i] = new Element(
                    in.readUnsignedByte(),
                    in.readUnsignedByte(),
                    in.readUnsignedByte(),
                    in.readUnsignedByte(),
                    in.readUnsignedByte());
        }
        req.vertexData = readBytes(in, 96 * 1024 * 1024);
        req.indexData = readBytes(in, 32 * 1024 * 1024);
        if (in.available() != 0) {
            throw new IOException("trailing bytes in draw request");
        }
        return req;
    }

    public static byte[] encodeDrawResponse(DrawResult res) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(64 + res.vertexData.length);
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeLong(res.drawId);
            out.writeByte(res.error ? 1 : 0);
            out.writeByte(res.outputMode);
            out.writeByte(res.recordBytes);
            out.writeInt(res.vertexCount);
            out.writeInt(res.vertexData.length);
            out.write(res.vertexData);
            writeString(out, res.message == null ? "" : res.message);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static DrawResult decodeDrawResponse(byte[] payload) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
        DrawResult res = new DrawResult();
        res.drawId = in.readLong();
        res.error = in.readUnsignedByte() != 0;
        res.outputMode = in.readUnsignedByte();
        res.recordBytes = in.readUnsignedByte();
        if (res.recordBytes != OUTPUT_VERTEX_BYTES_TEXTURED && res.recordBytes != OUTPUT_VERTEX_BYTES_UNTEXTURED) {
            throw new IOException("bad vertex record size: " + res.recordBytes);
        }
        res.vertexCount = in.readInt();
        res.vertexData = readBytes(in, 128 * 1024 * 1024);
        res.message = readString(in);
        if (!res.error) {
            if (res.vertexCount < 0 || res.vertexData.length != res.vertexCount * res.recordBytes) {
                throw new IOException("bad vertex data length in draw response");
            }
        }
        return res;
    }

    public static byte[] encodeBatchRequest(BatchRequest req) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(512 + req.entries.size() * 64);
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeLong(req.drawId);
            out.writeInt(req.flags);
            out.writeInt(req.viewportWidth);
            out.writeInt(req.viewportHeight);
            out.writeFloat(req.skyDarken);
            out.writeFloat(req.gamma);
            writeFloats(out, req.colorModulator, 4);
            writeFloats(out, req.modelView, 16);
            writeFloats(out, req.projection, 16);
            writeString(out, req.texture == null ? "" : req.texture);
            writeString(out, req.renderType == null ? "" : req.renderType);
            out.writeInt(req.entries.size());
            for (BatchEntry e : req.entries) {
                out.writeLong(e.meshId);
                out.writeInt(e.meshRevision);
                out.writeInt(e.flags);
                out.writeFloat(e.chunkOffsetX);
                out.writeFloat(e.chunkOffsetY);
                out.writeFloat(e.chunkOffsetZ);
                if ((e.flags & FLAG_BATCH_ENTRY_INLINE) != 0) {
                    writeString(out, e.primitiveMode == null ? "" : e.primitiveMode);
                    writeString(out, e.indexMode == null ? "" : e.indexMode);
                    out.writeInt(e.vertexCount);
                    out.writeInt(e.vertexStride);
                    out.writeInt(e.explicitIndexCount);
                    out.writeInt(e.elements.length);
                    for (Element element : e.elements) {
                        out.writeByte(element.offset());
                        out.writeByte(element.type());
                        out.writeByte(element.usage());
                        out.writeByte(element.uvIndex());
                        out.writeByte(element.count());
                    }
                    out.writeInt(e.vertexData.length);
                    out.write(e.vertexData);
                    out.writeInt(e.indexData.length);
                    out.write(e.indexData);
                }
            }
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static BatchRequest decodeBatchRequest(byte[] payload) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
        BatchRequest req = new BatchRequest();
        req.drawId = in.readLong();
        req.flags = in.readInt();
        req.viewportWidth = in.readInt();
        req.viewportHeight = in.readInt();
        req.skyDarken = in.readFloat();
        req.gamma = in.readFloat();
        req.colorModulator = readFloats(in, 4);
        req.modelView = readFloats(in, 16);
        req.projection = readFloats(in, 16);
        req.texture = readString(in);
        req.renderType = readString(in);
        int entryCount = in.readInt();
        if (entryCount < 0 || entryCount > 100_000) {
            throw new IOException("invalid batch entry count: " + entryCount);
        }
        for (int i = 0; i < entryCount; i++) {
            BatchEntry e = new BatchEntry();
            e.meshId = in.readLong();
            e.meshRevision = in.readInt();
            e.flags = in.readInt();
            e.chunkOffsetX = in.readFloat();
            e.chunkOffsetY = in.readFloat();
            e.chunkOffsetZ = in.readFloat();
            if (e.hasInlineMesh()) {
                e.primitiveMode = readString(in);
                e.indexMode = readString(in);
                e.vertexCount = in.readInt();
                e.vertexStride = in.readInt();
                e.explicitIndexCount = in.readInt();
                int elementCount = in.readInt();
                if (elementCount < 0 || elementCount > 32) {
                    throw new IOException("invalid element count: " + elementCount);
                }
                e.elements = new Element[elementCount];
                for (int j = 0; j < elementCount; j++) {
                    e.elements[j] = new Element(
                            in.readUnsignedByte(), in.readUnsignedByte(), in.readUnsignedByte(),
                            in.readUnsignedByte(), in.readUnsignedByte());
                }
                e.vertexData = readBytes(in, 32 * 1024 * 1024);
                e.indexData = readBytes(in, 16 * 1024 * 1024);
            } else {
                e.primitiveMode = "";
                e.indexMode = "";
                e.elements = NO_ELEMENTS;
                e.vertexData = NO_BYTES;
                e.indexData = NO_BYTES;
            }
            req.entries.add(e);
        }
        if (in.available() != 0) {
            throw new IOException("trailing bytes in batch request");
        }
        return req;
    }

    public static byte[] encodeBatchResponse(BatchResult res) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(128 + res.vertexData.length);
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeLong(res.drawId);
            out.writeByte(res.error ? 1 : 0);
            writeString(out, res.message == null ? "" : res.message);
            out.writeByte(res.recordBytes);
            out.writeInt(res.entries.length);
            for (BatchEntryResult entry : res.entries) {
                out.writeByte(entry.status);
                out.writeInt(entry.vertexStart);
                out.writeInt(entry.vertexCount);
                writeString(out, entry.message == null ? "" : entry.message);
            }
            out.writeInt(res.vertexData.length);
            out.write(res.vertexData);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static BatchResult decodeBatchResponse(byte[] payload) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
        BatchResult res = new BatchResult();
        res.drawId = in.readLong();
        res.error = in.readUnsignedByte() != 0;
        res.message = readString(in);
        res.recordBytes = in.readUnsignedByte();
        if (res.recordBytes != OUTPUT_VERTEX_BYTES_TEXTURED && res.recordBytes != OUTPUT_VERTEX_BYTES_UNTEXTURED) {
            throw new IOException("bad batch vertex record size: " + res.recordBytes);
        }
        int entryCount = in.readInt();
        if (entryCount < 0 || entryCount > 100_000) {
            throw new IOException("invalid batch result entry count: " + entryCount);
        }
        res.entries = new BatchEntryResult[entryCount];
        for (int i = 0; i < entryCount; i++) {
            BatchEntryResult entry = new BatchEntryResult();
            entry.status = in.readUnsignedByte();
            if (entry.status > BatchEntryResult.STATUS_ERROR) {
                throw new IOException("invalid batch entry status: " + entry.status);
            }
            entry.vertexStart = in.readInt();
            entry.vertexCount = in.readInt();
            entry.message = readString(in);
            res.entries[i] = entry;
        }
        res.vertexData = readBytes(in, 160 * 1024 * 1024);
        if (in.available() != 0) {
            throw new IOException("trailing bytes in batch response");
        }
        if (!res.error) {
            int totalVertices = res.vertexData.length / res.recordBytes;
            if (res.vertexData.length % res.recordBytes != 0) {
                throw new IOException("bad batch vertex data length");
            }
            for (BatchEntryResult entry : res.entries) {
                if (entry.vertexStart < 0 || entry.vertexCount < 0
                        || entry.vertexStart + entry.vertexCount > totalVertices) {
                    throw new IOException("batch entry range outside vertex data");
                }
            }
        }
        return res;
    }

    public static long decodeDrawId(byte[] payload) throws IOException {
        if (payload.length < 8) {
            throw new EOFException("expected at least 8 bytes");
        }
        return new DataInputStream(new ByteArrayInputStream(payload)).readLong();
    }

    public static long decodeLong(byte[] payload) throws IOException {
        if (payload.length != 8) {
            throw new EOFException("expected 8 bytes");
        }
        long value = 0;
        for (byte b : payload) {
            value = (value << 8) | (b & 0xFFL);
        }
        return value;
    }

    private static void writeFloats(DataOutputStream out, float[] values, int expected) throws IOException {
        if (values == null || values.length != expected) {
            throw new IllegalArgumentException("expected " + expected + " floats");
        }
        for (float value : values) {
            out.writeFloat(value);
        }
    }

    private static float[] readFloats(DataInputStream in, int count) throws IOException {
        float[] values = new float[count];
        for (int i = 0; i < count; i++) {
            values[i] = in.readFloat();
        }
        return values;
    }

    public static void writeString(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    public static String readString(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > 1024 * 1024) {
            throw new IOException("invalid string length: " + length);
        }
        if (length == 0) {
            return "";
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public static byte[] readBytes(DataInputStream in, int max) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > max) {
            throw new IOException("invalid length: " + length);
        }
        byte[] data = new byte[length];
        in.readFully(data);
        return data;
    }

    public static boolean arraysEqual(float[] a, float[] b) {
        return Arrays.equals(a, b);
    }
}
