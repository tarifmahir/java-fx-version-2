package com.example.uni_fx;

import javax.sound.sampled.*;
import java.net.*;
import java.util.*;

/**
 * AudioCall — UDP voice streaming engine.
 *
 * KEY FIX: added startWithSocket() so CallManager can pass in
 * the pre-reserved DatagramSocket. This ensures the UDP port we
 * told the server about is the same port we actually listen on.
 *
 * Without this, we'd open a NEW socket in start() and get a
 * different port — the peer would send audio to the wrong port
 * and we'd hear nothing.
 */
public class AudioCall {

    private static final AudioFormat FORMAT = new AudioFormat(
            16000, 16, 1, true, false);

    // 20ms of audio at 16kHz 16-bit mono
    private static final int PACKET_BYTES = 640;

    private DatagramSocket  udpSocket;
    private TargetDataLine  mic;
    private SourceDataLine  speaker;

    private volatile boolean running = false;
    private volatile boolean muted   = false;

    private final List<InetSocketAddress> targets = new ArrayList<>();

    private Thread captureThread;
    private Thread playbackThread;

    // ── Start with a fresh socket ─────────────────────────────────────────────

    public void start(List<InetSocketAddress> targets) throws Exception {
        udpSocket = new DatagramSocket();
        startInternal(targets);
    }

    // ── Start with pre-reserved socket (CORRECT for P2P) ─────────────────────

    /**
     * Use the socket that was already opened to claim a port.
     * This guarantees the port we stream on = port we told the peer about.
     */
    public void startWithSocket(DatagramSocket socket,
                                List<InetSocketAddress> targets) throws Exception {
        this.udpSocket = socket;
        startInternal(targets);
    }

    private void startInternal(List<InetSocketAddress> targets) throws Exception {
        this.targets.clear();
        this.targets.addAll(targets);

        // Open microphone
        DataLine.Info micInfo = new DataLine.Info(TargetDataLine.class, FORMAT);
        if (!AudioSystem.isLineSupported(micInfo))
            throw new Exception("Microphone not supported");
        mic = (TargetDataLine) AudioSystem.getLine(micInfo);
        mic.open(FORMAT, PACKET_BYTES * 4); // buffer = 4 packets
        mic.start();

        // Open speaker
        DataLine.Info spkInfo = new DataLine.Info(SourceDataLine.class, FORMAT);
        speaker = (SourceDataLine) AudioSystem.getLine(spkInfo);
        speaker.open(FORMAT, PACKET_BYTES * 4);
        speaker.start();

        running = true;
        startCaptureThread();
        startPlaybackThread();
    }

    // ── Capture: mic → UDP ────────────────────────────────────────────────────

    private void startCaptureThread() {
        captureThread = new Thread(() -> {
            byte[] buffer = new byte[PACKET_BYTES];
            while (running) {
                int read = mic.read(buffer, 0, buffer.length);
                if (read <= 0) continue;

                // Send silence when muted so stream stays alive
                byte[] payload = muted ? new byte[read] : Arrays.copyOf(buffer, read);

                for (InetSocketAddress target : targets) {
                    try {
                        udpSocket.send(new DatagramPacket(
                                payload, payload.length,
                                target.getAddress(), target.getPort()));
                    } catch (Exception ignored) {}
                }
            }
        });
        captureThread.setDaemon(true);
        captureThread.setName("audio-capture");
        captureThread.start();
    }

    // ── Playback: UDP → speaker ───────────────────────────────────────────────

    private void startPlaybackThread() {
        playbackThread = new Thread(() -> {
            byte[] buffer = new byte[PACKET_BYTES * 2];
            while (running) {
                try {
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    udpSocket.receive(packet);
                    speaker.write(packet.getData(), 0, packet.getLength());
                } catch (Exception ignored) {}
            }
        });
        playbackThread.setDaemon(true);
        playbackThread.setName("audio-playback");
        playbackThread.start();
    }

    // ── Controls ─────────────────────────────────────────────────────────────

    public void setMuted(boolean muted) { this.muted = muted; }
    public boolean isMuted()            { return muted; }
    public int getLocalPort()           { return udpSocket != null ? udpSocket.getLocalPort() : -1; }

    public void addTarget(InetSocketAddress address)    { targets.add(address); }
    public void removeTarget(InetSocketAddress address) { targets.remove(address); }

    // ── Stop ─────────────────────────────────────────────────────────────────

    public void stop() {
        running = false;

        if (udpSocket != null && !udpSocket.isClosed())
            udpSocket.close();

        if (mic != null)     { mic.stop();     mic.close(); }
        if (speaker != null) { speaker.drain(); speaker.stop(); speaker.close(); }
    }

    public boolean isRunning() { return running; }
}