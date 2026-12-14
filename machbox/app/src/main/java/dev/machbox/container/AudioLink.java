// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Streams PCM audio from ikernel's speaker link (panelPort + 1).
 */
final class AudioLink {
    private volatile boolean running;
    private volatile Socket socket;
    private Thread thread;

    void start(int audioPort) {
        if (running || audioPort <= 0) return;
        running = true;
        thread = new Thread(() -> loop(audioPort), "machbox-audio");
        thread.start();
    }

    void stop() {
        running = false;
        Socket s = socket;
        if (s != null) {
            try { s.close(); } catch (IOException ignored) { }
        }
        if (thread != null) thread.interrupt();
    }

    private void loop(int port) {
        int sampleRate = 48000;
        int minBuf = AudioTrack.getMinBufferSize(
                sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build())
                .setBufferSizeInBytes(Math.max(minBuf * 2, 16384))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        byte[] buf = new byte[4096];
        try {
            track.play();
            while (running) {
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress("127.0.0.1", port), 1000);
                    socket = s;
                    DataInputStream in = new DataInputStream(s.getInputStream());
                    while (running) {
                        int n = in.read(buf);
                        if (n <= 0) break;
                        track.write(buf, 0, n);
                    }
                } catch (IOException ignored) {
                    // Retry while container boots
                } finally {
                    socket = null;
                }
                try {
                    Thread.sleep(600);
                } catch (InterruptedException e) {
                    break;
                }
            }
        } finally {
            try { track.stop(); } catch (IllegalStateException ignored) { }
            track.release();
        }
    }
}
