// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Client for ikernel's panel link (kernel/hostlink.h) for container display & touch input.
 */
final class PanelLink {
    static final int PORT = 27042;
    private static final int FRAME = 0x42464449;      // 'IDFB'
    static final int POWER = 0x57504449;              // 'IDPW'
    private static final int TOUCH = 0x43544449;      // 'IDTC'
    private static final int KEY = 0x594B4449;        // 'IDKY'
    private static final int TIME = 0x4D544449;       // 'IDTM'
    private static final int NO_PICTURES = 0x504E4449; // 'IDNP'
    private static final int SENSOR_RATE = 0x52534449; // 'IDSR'

    static final int DOWN = 0, MOVE = 1, UP = 2, CANCEL = 3;

    interface Listener {
        void onFrame(int width, int height, ByteBuffer pixels);
        void onPower(boolean on);
        void onRefreshRate(int hz);
        void onConnection(boolean connected);
    }

    private final Listener listener;
    private final boolean suppressCpuFrames;
    private final LinkedBlockingQueue<byte[]> outgoing = new LinkedBlockingQueue<>();
    private static final byte[] STOP = new byte[0];
    private volatile boolean running = true;
    private volatile Socket socket;
    private int port = PORT;
    private long touchTime;
    private Thread reader, writer;

    PanelLink(Listener listener, boolean suppressCpuFrames) {
        this.listener = listener;
        this.suppressCpuFrames = suppressCpuFrames;
    }

    synchronized void start(int port) {
        if (!running || reader != null) return;
        this.port = port > 0 ? port : PORT;
        reader = new Thread(this::readLoop, "machbox-panel-in");
        writer = new Thread(this::writeLoop, "machbox-panel-out");
        reader.start();
        writer.start();
    }

    void stop() {
        running = false;
        outgoing.offer(STOP);
        Socket s = socket;
        if (s != null) {
            try { s.close(); } catch (IOException ignored) { }
        }
        if (reader != null) reader.interrupt();
        if (writer != null) writer.interrupt();
    }

    synchronized void touch(long nanos, int finger, int phase, float x, float y) {
        if (nanos != touchTime) {
            touchTime = nanos;
            send(packet(TIME).putLong(nanos).putLong(0));
        }
        send(packet(TOUCH).putInt(finger).putInt(phase).putFloat(x).putFloat(y));
    }

    void consumerKey(int usage, boolean down) {
        send(packet(KEY).putInt(0x0C).putInt(usage).putInt(down ? 1 : 0).putInt(0));
    }

    private static ByteBuffer packet(int magic) {
        return ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).putInt(magic);
    }

    private void send(ByteBuffer pkt) {
        if (socket != null) outgoing.offer(pkt.array());
    }

    private void readLoop() {
        ByteBuffer pixels = null;
        byte[] header = new byte[16];
        while (running) {
            boolean notified = false;
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("127.0.0.1", port), 1000);
                s.setTcpNoDelay(true);
                synchronized (this) {
                    if (!running) break;
                    outgoing.clear();
                    touchTime = 0;
                    socket = s;
                }
                if (suppressCpuFrames && DisplayLink.LOADED) {
                    send(packet(NO_PICTURES).putInt(1).putInt(0).putInt(0).putInt(0));
                }
                listener.onConnection(true);
                notified = true;
                DataInputStream in = new DataInputStream(s.getInputStream());
                while (running) {
                    in.readFully(header);
                    ByteBuffer h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
                    int magic = h.getInt();
                    int a = h.getInt();
                    int b = h.getInt();
                    if (magic == POWER) {
                        if (b > 0) listener.onRefreshRate(b);
                        listener.onPower(a != 0);
                    } else if (magic == SENSOR_RATE) {
                        // Ignored in minimal container panel
                    } else if (magic == FRAME && a > 0 && b > 0 && a <= 8192 && b <= 8192) {
                        int size = a * b * 4;
                        if (pixels == null || pixels.capacity() != size) {
                            pixels = ByteBuffer.allocate(size);
                        }
                        in.readFully(pixels.array(), 0, size);
                        pixels.rewind();
                        listener.onFrame(a, b, pixels);
                    } else {
                        throw new IOException("Unexpected panel magic 0x" + Integer.toHexString(magic));
                    }
                }
            } catch (IOException ignored) {
                // Retry while ikernel boots
            } finally {
                synchronized (this) {
                    socket = null;
                }
                if (notified) listener.onConnection(false);
            }
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void writeLoop() {
        while (running) {
            try {
                byte[] pkt = outgoing.take();
                if (pkt == STOP) return;
                Socket s = socket;
                if (s == null) continue;
                OutputStream out = s.getOutputStream();
                out.write(pkt);
                out.flush();
            } catch (InterruptedException e) {
                return;
            } catch (IOException ignored) { }
        }
    }
}
