package dev.lanrender.net;

import dev.lanrender.protocol.Frames;
import dev.lanrender.protocol.Protocol;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Blocking TCP client for the receiver. All calls are synchronous because the
 * renderer needs the receiver's result before the frame is presented.
 */
public final class ReceiverClient implements Closeable {
    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    private final boolean compression;
    private long nextId;
    private volatile boolean closed;

    private ReceiverClient(Socket socket, DataInputStream in, DataOutputStream out, boolean compression) {
        this.socket = socket;
        this.in = in;
        this.out = out;
        this.compression = compression;
    }

    public static ReceiverClient connect(String host, int port, String token, String clientName,
                                         int connectTimeoutMs, int requestTimeoutMs, boolean compression) throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), Math.max(50, connectTimeoutMs));
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            socket.setSoTimeout(Math.max(100, requestTimeoutMs));
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());

            Frames.write(out, Protocol.T_HELLO, Protocol.encodeHello(token, clientName), false);
            Protocol.Frame response = Frames.read(in);
            if (response == null) {
                throw new IOException("receiver closed the connection during handshake");
            }
            if (response.type() != Protocol.T_WELCOME) {
                throw new IOException("unexpected handshake response type: " + response.type());
            }
            Protocol.Welcome welcome = Protocol.decodeWelcome(response.payload());
            if (!welcome.ok()) {
                throw new IOException("receiver rejected the client: " + welcome.message());
            }
            return new ReceiverClient(socket, in, out, compression);
        } catch (IOException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
    }

    public synchronized Protocol.DrawResult draw(Protocol.DrawRequest request) throws IOException {
        long id = ++nextId;
        request.drawId = id;
        Frames.write(out, Protocol.T_DRAW_REQUEST, Protocol.encodeDrawRequest(request), compression);
        Protocol.Frame frame = Frames.read(in);
        if (frame == null) {
            throw new IOException("receiver closed the connection");
        }
        if (frame.type() != Protocol.T_DRAW_RESPONSE) {
            throw new IOException("unexpected response type: " + frame.type());
        }
        Protocol.DrawResult result = Protocol.decodeDrawResponse(frame.payload());
        if (result.drawId != id) {
            throw new IOException("response id mismatch: expected " + id + ", got " + result.drawId);
        }
        return result;
    }

    public synchronized Protocol.BatchResult drawBatch(Protocol.BatchRequest request) throws IOException {
        long id = ++nextId;
        request.drawId = id;
        Frames.write(out, Protocol.T_DRAW_BATCH_REQUEST, Protocol.encodeBatchRequest(request), compression);
        Protocol.Frame frame = Frames.read(in);
        if (frame == null) {
            throw new IOException("receiver closed the connection");
        }
        if (frame.type() != Protocol.T_DRAW_BATCH_RESPONSE) {
            throw new IOException("unexpected batch response type: " + frame.type());
        }
        Protocol.BatchResult result = Protocol.decodeBatchResponse(frame.payload());
        if (result.drawId != id) {
            throw new IOException("batch response id mismatch: expected " + id + ", got " + result.drawId);
        }
        if (!result.error && result.entries.length != request.entries.size()) {
            throw new IOException("batch entry count mismatch: expected " + request.entries.size()
                    + ", got " + result.entries.length);
        }
        return result;
    }

    public synchronized long ping(long nonce) throws IOException {
        Frames.write(out, Protocol.T_PING, Protocol.encodePing(nonce), false);
        Protocol.Frame frame = Frames.read(in);
        if (frame == null || frame.type() != Protocol.T_PONG) {
            throw new IOException("receiver did not answer ping");
        }
        return Protocol.decodeLong(frame.payload());
    }

    public boolean isClosed() {
        return closed || socket.isClosed();
    }

    @Override
    public void close() {
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
