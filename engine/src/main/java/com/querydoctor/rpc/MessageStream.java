package com.querydoctor.rpc;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/** Messages on a byte stream. Each one starts with its length: {@code Content-Length: 52\r\n\r\n}. */
final class MessageStream {

    /** Enough for the longest statement with a saved plan. */
    static final int MAX_BODY = 8 * 1024 * 1024;
    private static final int MAX_HEADER = 4096;

    /** The message was skipped, and the next one can be read. */
    static final class TooLargeException extends Exception {
    }

    private final InputStream in;
    private final OutputStream out;

    MessageStream(InputStream in, OutputStream out) {
        this.in = new BufferedInputStream(in);
        this.out = out;
    }

    /**
     * The next message, or empty when the other side has closed the stream.
     *
     * @throws IOException when no further message can be found in the stream
     */
    Optional<byte[]> read() throws IOException, TooLargeException {
        try {
            long length = readLength();
            if (length > MAX_BODY) {
                in.skipNBytes(length); // Never held in memory.
                throw new TooLargeException();
            }
            byte[] body = in.readNBytes((int) length);
            return body.length < length ? Optional.empty() : Optional.of(body);
        } catch (EOFException e) {
            return Optional.empty();
        }
    }

    private long readLength() throws IOException {
        long length = -1;
        int left = MAX_HEADER;
        while (true) {
            StringBuilder line = new StringBuilder();
            int next;
            while ((next = in.read()) != '\n') {
                if (next < 0) {
                    throw new EOFException();
                }
                if (--left < 0) {
                    throw new IOException("header too long");
                }
                line.append((char) next);
            }
            String header = line.toString().strip();
            if (header.isEmpty()) {
                if (length < 0) {
                    throw new IOException("no Content-Length");
                }
                return length;
            }
            String[] parts = header.split(":", 2);
            if (parts[0].strip().equalsIgnoreCase("Content-Length")) {
                if (parts.length < 2 || !parts[1].strip().matches("\\d{1,18}")) {
                    throw new IOException("wrong Content-Length");
                }
                length = Long.parseLong(parts[1].strip());
            }
        }
    }

    /** May be called from any thread. */
    synchronized void write(byte[] body) throws IOException {
        out.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }
}
