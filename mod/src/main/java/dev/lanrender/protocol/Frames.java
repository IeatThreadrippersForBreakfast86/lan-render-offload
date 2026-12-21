package dev.lanrender.protocol;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * TCP framing. Frame layout (big-endian):
 * int32 totalLength, uint8 type, uint8 compressed, int32 uncompressedLength, data.
 */
public final class Frames {
    public static final int MAX_FRAME_BYTES = 160 * 1024 * 1024;
    public static final int MAX_UNCOMPRESSED_BYTES = 160 * 1024 * 1024;
    private static final int COMPRESS_THRESHOLD = 256;

    private Frames() {
    }

    public static void write(OutputStream output, byte type, byte[] payload, boolean compress) throws IOException {
        byte flag = 0;
        byte[] data = payload;
        if (compress && payload.length >= COMPRESS_THRESHOLD) {
            ByteArrayOutputStream compressed = new ByteArrayOutputStream(payload.length / 2 + 64);
            Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION);
            try (DeflaterOutputStream dos = new DeflaterOutputStream(compressed, deflater)) {
                dos.write(payload);
            } finally {
                deflater.end();
            }
            byte[] candidate = compressed.toByteArray();
            if (candidate.length < payload.length) {
                flag = 1;
                data = candidate;
            }
        }
        int total = 1 + 1 + 4 + data.length;
        DataOutputStream frame = new DataOutputStream(output);
        frame.writeInt(total);
        frame.writeByte(type);
        frame.writeByte(flag);
        frame.writeInt(payload.length);
        frame.write(data);
        frame.flush();
    }

    public static Protocol.Frame read(InputStream input) throws IOException {
        DataInputStream frame = new DataInputStream(input);
        int total;
        try {
            total = frame.readInt();
        } catch (EOFException e) {
            return null;
        }
        if (total < 6 || total > MAX_FRAME_BYTES + 6) {
            throw new IOException("invalid frame length: " + total);
        }
        byte type = frame.readByte();
        int flag = frame.readUnsignedByte();
        int uncompressedLength = frame.readInt();
        if (uncompressedLength < 0 || uncompressedLength > MAX_UNCOMPRESSED_BYTES) {
            throw new IOException("invalid uncompressed length: " + uncompressedLength);
        }
        byte[] data = new byte[total - 6];
        frame.readFully(data);
        if (flag == 1) {
            byte[] payload = new byte[uncompressedLength];
            try (InflaterInputStream inflater = new InflaterInputStream(new ByteArrayInputStream(data))) {
                int offset = 0;
                while (offset < payload.length) {
                    int read = inflater.read(payload, offset, payload.length - offset);
                    if (read < 0) {
                        throw new IOException("compressed payload is shorter than declared");
                    }
                    offset += read;
                }
                if (inflater.read() != -1) {
                    throw new IOException("compressed payload is larger than declared");
                }
            }
            return new Protocol.Frame(type, payload);
        }
        if (flag != 0) {
            throw new IOException("unknown compression flag: " + flag);
        }
        if (data.length != uncompressedLength) {
            throw new IOException("uncompressed frame length mismatch");
        }
        return new Protocol.Frame(type, data);
    }
}
