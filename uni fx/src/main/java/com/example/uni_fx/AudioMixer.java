package com.example.uni_fx;

import java.net.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AudioMixer runs on the server and handles group voice calls.
 *
 * HOW MIXING WORKS:
 * ─────────────────
 * Each participant sends 20ms audio chunks as UDP packets to the server
 * on port 5001. The mixer:
 *
 * 1. Receives a packet and identifies who sent it (by IP:port)
 * 2. For each OTHER participant in the same room:
 *    a. Gets the most recent audio from all OTHER senders
 *    b. Mixes them by adding their 16-bit PCM samples together
 *       (with clamping to prevent overflow — this is "linear mixing")
 *    c. Sends the mixed audio back to that participant
 *
 * WHY SUBTRACT YOUR OWN VOICE?
 * ─────────────────────────────
 * If you heard yourself with 100-200ms delay, every call would feel
 * like talking into an echo chamber. So when mixing for person A,
 * we include everyone's audio EXCEPT A's own.
 *
 * ROOM SYSTEM:
 * ─────────────
 * Each group call has a "room name". Participants are registered with
 * their room name and UDP address. The mixer only mixes within rooms.
 *
 * For 1-to-1 calls, the clients talk directly to each other (P2P)
 * and the mixer is not used at all.
 */
public class AudioMixer implements Runnable {

    public static final int MIXER_PORT  = 5001;
    private static final int PACKET_SIZE = 1280; // generous buffer

    private DatagramSocket socket;
    private volatile boolean running = false;

    // room name → (participantId → their UDP address)
    private final Map<String, Map<String, InetSocketAddress>> rooms
            = new ConcurrentHashMap<>();

    // UDP address string → participantId (for reverse lookup on receive)
    private final Map<String, String> addressToId = new ConcurrentHashMap<>();

    // UDP address string → room name
    private final Map<String, String> addressToRoom = new ConcurrentHashMap<>();

    // Most recent audio buffer per participant (for mixing)
    private final Map<String, byte[]> latestAudio = new ConcurrentHashMap<>();

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    @Override
    public void run() {
        try {
            socket  = new DatagramSocket(MIXER_PORT);
            running = true;
            System.out.println("AudioMixer started on UDP port " + MIXER_PORT);

            byte[] buffer = new byte[PACKET_SIZE];

            while (running) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet); // blocks until a packet arrives

                String senderKey = packet.getAddress().getHostAddress()
                        + ":" + packet.getPort();

                String participantId = addressToId.get(senderKey);
                String roomName      = addressToRoom.get(senderKey);

                if (participantId == null || roomName == null) continue;

                // Store this participant's latest audio
                byte[] audio = Arrays.copyOf(packet.getData(), packet.getLength());
                latestAudio.put(participantId, audio);

                // Mix and forward to all other participants in the same room
                Map<String, InetSocketAddress> roomMembers = rooms.get(roomName);
                if (roomMembers == null) continue;

                for (Map.Entry<String, InetSocketAddress> entry : roomMembers.entrySet()) {
                    String receiverId    = entry.getKey();
                    InetSocketAddress addr = entry.getValue();

                    // Don't send back to the sender
                    if (receiverId.equals(participantId)) continue;

                    // Mix all audio EXCEPT the receiver's own
                    byte[] mixed = mixAudioForReceiver(roomMembers, receiverId, audio);

                    DatagramPacket outPacket = new DatagramPacket(
                            mixed, mixed.length,
                            addr.getAddress(), addr.getPort());
                    socket.send(outPacket);
                }
            }

        } catch (Exception e) {
            if (running) System.err.println("AudioMixer error: " + e.getMessage());
        }
    }

    // ── Audio Mixing ──────────────────────────────────────────────────────────

    /**
     * Mixes all participants' audio EXCEPT the receiver's own.
     *
     * PCM mixing = sum the 16-bit samples from each stream.
     * We clamp to [-32768, 32767] to prevent overflow artifacts.
     *
     * Example with 3 people (A, B, C), mixing for A:
     *   mixed[i] = clamp(B.audio[i] + C.audio[i])
     */
    private byte[] mixAudioForReceiver(Map<String, InetSocketAddress> roomMembers,
                                       String receiverId, byte[] latestPacket) {
        // Find the length from the latest packet
        int len = latestPacket.length;

        // Accumulate as int[] to avoid overflow during addition
        int[] mixed = new int[len / 2]; // 16-bit samples = 2 bytes each

        for (String memberId : roomMembers.keySet()) {
            if (memberId.equals(receiverId)) continue; // skip receiver's own audio

            byte[] memberAudio = latestAudio.get(memberId);
            if (memberAudio == null) continue;

            int sampleCount = Math.min(mixed.length, memberAudio.length / 2);
            for (int i = 0; i < sampleCount; i++) {
                // Read 16-bit little-endian sample
                int sample = (memberAudio[i * 2] & 0xFF)
                        | (memberAudio[i * 2 + 1] << 8);
                mixed[i] += sample;
            }
        }

        // Convert back to byte[] with clamping
        byte[] result = new byte[len];
        for (int i = 0; i < mixed.length; i++) {
            // Clamp to 16-bit range
            int clamped = Math.max(-32768, Math.min(32767, mixed[i]));
            // Write as little-endian 16-bit
            result[i * 2]     = (byte) (clamped & 0xFF);
            result[i * 2 + 1] = (byte) ((clamped >> 8) & 0xFF);
        }
        return result;
    }

    // ── Room Management ───────────────────────────────────────────────────────

    /**
     * Registers a participant in a room.
     * Called by the server when a CALL_ACCEPT is received.
     *
     * @param roomName      the call room identifier
     * @param participantId their username
     * @param address       their UDP IP:port
     */
    public void joinRoom(String roomName, String participantId,
                         InetSocketAddress address) {
        rooms.computeIfAbsent(roomName, k -> new ConcurrentHashMap<>())
                .put(participantId, address);

        String key = address.getAddress().getHostAddress() + ":" + address.getPort();
        addressToId.put(key, participantId);
        addressToRoom.put(key, roomName);

        System.out.println("[Mixer] " + participantId + " joined room: " + roomName);
    }

    /**
     * Removes a participant from their room.
     * Called when CALL_END is received.
     */
    public void leaveRoom(String participantId) {
        // Find and remove from room
        for (Map.Entry<String, Map<String, InetSocketAddress>> roomEntry
                : rooms.entrySet()) {
            Map<String, InetSocketAddress> members = roomEntry.getValue();
            InetSocketAddress addr = members.remove(participantId);
            if (addr != null) {
                String key = addr.getAddress().getHostAddress() + ":" + addr.getPort();
                addressToId.remove(key);
                addressToRoom.remove(key);
                latestAudio.remove(participantId);
                System.out.println("[Mixer] " + participantId
                        + " left room: " + roomEntry.getKey());

                // Clean up empty rooms
                if (members.isEmpty()) {
                    rooms.remove(roomEntry.getKey());
                    System.out.println("[Mixer] Room closed: " + roomEntry.getKey());
                }
                break;
            }
        }
    }

    public Map<String, Map<String, InetSocketAddress>> getRooms() {
        return rooms;
    }

    public void stop() {
        running = false;
        if (socket != null && !socket.isClosed()) socket.close();
    }
}