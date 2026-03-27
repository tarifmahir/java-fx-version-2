package com.example.uni_fx;

import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.util.List;

/**
 * CallManager — client-side call state machine.
 *
 * FIXED HANDSHAKE ORDER:
 * ──────────────────────
 * The previous version started AudioCall before sending CALL_ACCEPT,
 * meaning the server never got our UDP port. Fixed flow:
 *
 * 1-to-1 call flow (fixed):
 *   Alice clicks 📞
 *     → sends CALL_REQUEST to server
 *     → server forwards to Bob
 *   Bob sees incoming call dialog, clicks Accept
 *     → opens UDP socket (to get a port)
 *     → sends CALL_ACCEPT with UDP port to server
 *     → server tells Alice: "Bob is at IP:udpPort"
 *     → server tells Bob:   "Alice is at IP:udpPort"
 *   Both receive CALL_ACCEPT with peer's address
 *     → BOTH call onCallAccepted(peerAddress)
 *     → AudioCall.start() is called with peer's address
 *     → Voice flows P2P via UDP
 *
 * The key fix: we open the UDP socket early (to claim a port),
 * send that port in CALL_ACCEPT, then only START audio streaming
 * when we receive the peer's address back via onCallAccepted().
 */
public class CallManager {

    public enum CallState { IDLE, CALLING, RINGING, IN_CALL }

    private CallState state = CallState.IDLE;

    private final ClientConnection connection;
    private final String           myUsername;

    private AudioCall      activeCall;
    private DatagramSocket reservedSocket; // holds our UDP port before call starts

    private String  currentPeer;
    private String  currentRoom;
    private boolean isGroupCall;
    private boolean muted = false;

    public CallManager(ClientConnection connection, String myUsername) {
        this.connection = connection;
        this.myUsername = myUsername;
    }

    // ── Outgoing call ─────────────────────────────────────────────────────────

    /**
     * Step 1 (caller): send CALL_REQUEST.
     * We also reserve a UDP port now so we're ready when accept comes back.
     */
    public void startOneToOneCall(String targetUsername) throws Exception {
        if (state != CallState.IDLE) return;
        currentPeer = targetUsername;
        isGroupCall = false;
        state       = CallState.CALLING;

        reservedSocket = new DatagramSocket(); // claim a random UDP port

        connection.send(new Message(
                MessageType.CALL_REQUEST, myUsername, targetUsername, "1TO1"));
    }

    public void startGroupCall(String roomName) throws Exception {
        if (state != CallState.IDLE) return;
        currentRoom = roomName;
        isGroupCall = true;
        state       = CallState.CALLING;

        reservedSocket = new DatagramSocket();

        connection.send(new Message(
                MessageType.CALL_REQUEST, myUsername, null, "GROUP:" + roomName));
    }

    // ── Incoming call ─────────────────────────────────────────────────────────

    /**
     * Called when CALL_REQUEST arrives.
     * If we're already in a call, auto-reject.
     */
    public void incomingCall(String fromUser, String callType) {
        if (state != CallState.IDLE) {
            connection.send(new Message(
                    MessageType.CALL_REJECT, myUsername, fromUser, "busy"));
            return;
        }
        currentPeer = fromUser;
        isGroupCall = callType.startsWith("GROUP:");
        if (isGroupCall) currentRoom = callType.substring(6);
        state = CallState.RINGING;
    }

    /**
     * Step 2 (callee): user clicked Accept.
     * Reserve UDP port and send CALL_ACCEPT with that port.
     * DO NOT start audio yet — we need the caller's address first.
     */
    public void acceptCall() throws Exception {
        if (state != CallState.RINGING) return;

        // Reserve UDP port
        reservedSocket = new DatagramSocket();
        int udpPort    = reservedSocket.getLocalPort();

        String callType = isGroupCall ? "GROUP:" + currentRoom : "1TO1";

        // Tell server our UDP port
        connection.send(new Message(
                MessageType.CALL_ACCEPT, myUsername, currentPeer,
                udpPort + ":" + callType));

        // Stay in RINGING — move to IN_CALL only when we get peer's address back
    }

    public void rejectCall() {
        if (state != CallState.RINGING) return;
        connection.send(new Message(
                MessageType.CALL_REJECT, myUsername, currentPeer, "declined"));
        closeReservedSocket();
        reset();
    }

    // ── Call accepted — START AUDIO HERE ─────────────────────────────────────

    /**
     * Called when we receive CALL_ACCEPT with peer's address.
     * This is where audio actually starts — for BOTH caller and callee.
     *
     * content = "ip:port" of peer (1-to-1) or mixer (group)
     *
     * We reuse the reserved socket so our port matches what we told the server.
     */
    public void onCallAccepted(String peerAddress) throws Exception {
        String[] parts = peerAddress.split(":");
        String   ip    = parts[0];
        int      port  = Integer.parseInt(parts[1]);

        InetSocketAddress target = new InetSocketAddress(ip, port);

        // If we're the CALLER, we haven't sent CALL_ACCEPT yet — do it now
        if (state == CallState.CALLING) {
            int udpPort = reservedSocket != null
                    ? reservedSocket.getLocalPort()
                    : new DatagramSocket().getLocalPort();
            String callType = isGroupCall ? "GROUP:" + currentRoom : "1TO1";
            connection.send(new Message(
                    MessageType.CALL_ACCEPT, myUsername, currentPeer,
                    udpPort + ":" + callType));
        }

        // Start the audio call using the reserved socket
        activeCall = new AudioCall();
        if (reservedSocket != null) {
            activeCall.startWithSocket(reservedSocket, List.of(target));
            reservedSocket = null; // AudioCall now owns the socket
        } else {
            activeCall.start(List.of(target));
        }

        if (muted) activeCall.setMuted(true);
        state = CallState.IN_CALL;
    }

    public void onCallRejected(String reason) {
        closeReservedSocket();
        reset();
    }

    // ── End call ─────────────────────────────────────────────────────────────

    public void endCall() {
        if (state == CallState.IDLE) return;

        stopAudio();
        closeReservedSocket();

        String callType = isGroupCall ? "GROUP:" + currentRoom : "1TO1";
        connection.send(new Message(
                MessageType.CALL_END, myUsername, currentPeer, callType));

        reset();
    }

    public void onCallEnded() {
        stopAudio();
        closeReservedSocket();
        reset();
    }

    // ── Mute — fixed ─────────────────────────────────────────────────────────

    /**
     * Toggle mute. Stores the muted state independently of AudioCall
     * so it survives before the call starts and applies correctly.
     */
    public void setMuted(boolean muted) {
        this.muted = muted;
        if (activeCall != null) activeCall.setMuted(muted);
    }

    public boolean isMuted() {
        return muted; // use our own field, not AudioCall's
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private void stopAudio() {
        if (activeCall != null) {
            activeCall.stop();
            activeCall = null;
        }
    }

    private void closeReservedSocket() {
        if (reservedSocket != null && !reservedSocket.isClosed()) {
            reservedSocket.close();
            reservedSocket = null;
        }
    }

    private void reset() {
        state       = CallState.IDLE;
        currentPeer = null;
        currentRoom = null;
        isGroupCall = false;
        muted       = false;
    }

    public CallState getState()       { return state; }
    public String    getCurrentPeer() { return currentPeer; }
    public String    getCurrentRoom() { return currentRoom; }
    public boolean   isGroupCall()    { return isGroupCall; }
    public boolean   isInCall()       { return state == CallState.IN_CALL; }
}