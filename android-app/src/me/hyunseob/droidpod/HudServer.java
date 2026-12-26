package me.hyunseob.droidpod;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * A tiny read-only HTTP server for the back-seat tablet: {@code GET /hud} on
 * port 18480, bound to every interface so the phone's mobile hotspot reaches
 * it. It serves only the small JSON reading from {@link Hud}; nothing is read
 * from the request and no other path or method is answered (404 / 405).
 *
 * <p>It runs on its own daemon threads so a slow or broken client can never
 * block or crash the accessibility service. If the port is busy the bind is
 * tried again every few seconds until the server is stopped.
 *
 * <p>Plain Java (no Android classes), so the JVM tests bind it on a free port
 * and speak HTTP to it.
 */
final class HudServer {
    private static final int MAX_REQUEST_HEAD_BYTES = 4096;
    private static final int READ_TIMEOUT_MS = 1500;
    private static final long RETRY_BIND_MS = 5000L;

    private final int requestedPort;
    private final Supplier<Hud.Reading> source;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile ServerSocket server;
    private volatile Thread acceptor;
    private volatile Thread binder;
    private volatile ExecutorService workers;
    private volatile int boundPort = -1;

    HudServer(int port, Supplier<Hud.Reading> source) {
        this.requestedPort = port;
        this.source = source;
    }

    /**
     * Starts serving. Returns true when the port was bound at once; false
     * when it is busy now and a background thread will keep trying (the
     * server is still running).
     */
    boolean start() {
        if (!running.compareAndSet(false, true)) return isBound();
        workers = Executors.newCachedThreadPool(new DaemonThreads("droidpod-hud-"));
        if (bindOnce()) return true;
        Thread b = new Thread(this::bindUntilRunning, "droidpod-hud-bind");
        b.setDaemon(true);
        binder = b;
        b.start();
        return false;
    }

    private boolean bindOnce() {
        try {
            ServerSocket s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress("0.0.0.0", requestedPort), 8);
            server = s;
            boundPort = s.getLocalPort();
            Thread a = new Thread(() -> acceptLoop(s), "droidpod-hud");
            a.setDaemon(true);
            acceptor = a;
            a.start();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void bindUntilRunning() {
        while (running.get()) {
            try {
                Thread.sleep(RETRY_BIND_MS);
            } catch (InterruptedException e) {
                return;
            }
            if (!running.get()) return;
            if (bindOnce()) return;
        }
    }

    /** Stops serving and closes the listening socket. Safe to call more than once. */
    void stop() {
        if (!running.compareAndSet(true, false)) return;
        closeQuietly(server);
        server = null;
        boundPort = -1;
        Thread a = acceptor;
        if (a != null) a.interrupt();
        Thread b = binder;
        if (b != null) b.interrupt();
        ExecutorService w = workers;
        workers = null;
        if (w != null) w.shutdownNow();
    }

    boolean isRunning() {
        return running.get();
    }

    boolean isBound() {
        ServerSocket s = server;
        return running.get() && s != null && !s.isClosed();
    }

    /** The port actually bound (useful with port 0 in tests), or -1. */
    int boundPort() {
        return boundPort;
    }

    private void acceptLoop(ServerSocket s) {
        while (running.get() && !s.isClosed()) {
            final Socket c;
            try {
                c = s.accept();
            } catch (IOException e) {
                break;
            }
            ExecutorService w = workers;
            if (w == null) {
                closeQuietly(c);
                break;
            }
            try {
                w.execute(() -> handle(c));
            } catch (RuntimeException e) {
                closeQuietly(c);
            }
        }
    }

    private void handle(Socket c) {
        try {
            c.setSoTimeout(READ_TIMEOUT_MS);
            String requestLine = readRequestLine(c.getInputStream());
            Hud.Reply reply = Hud.route(requestLine, source == null ? null : source.get());
            boolean head = requestLine != null && requestLine.trim().startsWith("HEAD ");
            byte[] out = Hud.toHttp(reply, head).getBytes(StandardCharsets.UTF_8);
            OutputStream os = c.getOutputStream();
            os.write(out);
            os.flush();
            try {
                c.shutdownOutput();
            } catch (IOException ignored) {
            }
        } catch (IOException | RuntimeException ignored) {
            // A broken client is dropped quietly; the service keeps serving.
        } finally {
            closeQuietly(c);
        }
    }

    /** Reads up to the blank line that ends the request headers, or the size cap. */
    private static String readRequestLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        int count = 0;
        boolean lineStarted = false;
        String firstLine = null;
        while (count < MAX_REQUEST_HEAD_BYTES) {
            b = in.read();
            if (b == -1) break;
            count++;
            if (firstLine == null) {
                // Collect the request line itself up to LF.
                if (b == '\n') {
                    firstLine = new String(buf.toByteArray(), StandardCharsets.US_ASCII).trim();
                    buf.reset();
                    lineStarted = false;
                    continue;
                }
                if (b != '\r') buf.write(b);
                continue;
            }
            if (b == '\n') {
                if (!lineStarted) break; // the blank line ends the headers
                lineStarted = false;
                continue;
            }
            if (b != '\r') lineStarted = true;
        }
        if (firstLine != null) return firstLine;
        return new String(buf.toByteArray(), StandardCharsets.US_ASCII).trim();
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (IOException ignored) {
        }
    }

    private static final class DaemonThreads implements ThreadFactory {
        private final String prefix;
        private final AtomicInteger n = new AtomicInteger();

        DaemonThreads(String prefix) {
            this.prefix = prefix;
        }

        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, prefix + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        }
    }
}
