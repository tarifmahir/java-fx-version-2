package com.example.uni_fx;

import java.io.*;
import java.net.*;

/**
 * ClientHandler runs per connected client and handles all TCP messages.
 *
 * CALL SIGNALING FLOW:
 * ────────────────────
 * 1-to-1 call:
 *   Alice sends CALL_REQUEST  → server forwards to Bob
 *   Bob   sends CALL_ACCEPT   → server forwards to Alice
 *                               server also tells both their peer's UDP address
 *   Either sends CALL_END     → server forwards to other, closes call
 *
 * Group call:
 *   Alice sends CALL_REQUEST (content="GROUP:roomName") → server broadcasts to all
 *   Each member sends CALL_ACCEPT (content=their UDP port)
 *   Server registers them in the AudioMixer for that room
 *   Server sends back mixer's UDP address so clients stream to mixer
 *   Either sends CALL_END → server removes from mixer, notifies room
 */
public class ClientHandler implements Runnable {

    private Socket socket;
    private ObjectInputStream  in;
    private ObjectOutputStream out;

    private String  username;
    private boolean registered = false;

    // UDP port this client is using for audio (set when CALL_ACCEPT received)
    private int audioPort = -1;

    public ClientHandler(Socket socket) {
        this.socket = socket;
    }

    @Override
    public void run() {
        try {
            out = new ObjectOutputStream(socket.getOutputStream());
            in  = new ObjectInputStream(socket.getInputStream());

            // ── Registration ─────────────────────────────────────────────────
            while (true) {
                Message joinMsg = (Message) in.readObject();
                if (joinMsg.getType() != MessageType.JOIN) continue;

                String requested = joinMsg.getSender();
                String err       = validateUsername(requested);

                if (err != null) {
                    send(new Message(MessageType.USERNAME_TAKEN, "SERVER", null, err));
                    continue;
                }

                if (ServerMain.onlineUsers.containsKey(requested)) {
                    send(new Message(MessageType.USERNAME_TAKEN, "SERVER", null,
                            "Username already taken"));
                } else {
                    username   = requested;
                    registered = true;
                    ServerMain.onlineUsers.put(username, this);
                    send(new Message(MessageType.JOIN_OK, "SERVER", null,
                            "Welcome " + username));
                    broadcast(new Message(MessageType.JOIN, "SERVER", null,
                            username + " joined the chat"));
                    sendUserListToAll();
                    System.out.println(username + " joined.");
                    break;
                }
            }

            // ── Message loop ─────────────────────────────────────────────────
            while (true) {
                Message msg = (Message) in.readObject();
                switch (msg.getType()) {

                    case CHAT:
                        broadcast(new Message(MessageType.CHAT,
                                username, null, msg.getContent()));
                        break;

                    case PRIVATE:
                        sendPrivate(msg.getReceiver(), msg.getContent());
                        break;

                    case FILE_META:
                    case FILE_CHUNK:
                    case FILE_CANCEL:
                        forwardToUser(msg.getReceiver(), msg);
                        break;

                    // ── Call signaling ────────────────────────────────────────

                    case CALL_REQUEST:
                        handleCallRequest(msg);
                        break;

                    case CALL_ACCEPT:
                        handleCallAccept(msg);
                        break;

                    case CALL_REJECT:
                        handleCallReject(msg);
                        break;

                    case CALL_END:
                        handleCallEnd(msg);
                        break;

                    case LEAVE:
                        cleanup();
                        return;
                }
            }

        } catch (Exception ignored) {
        } finally {
            cleanup();
        }
    }

    // ── Call Signaling Handlers ───────────────────────────────────────────────

    /**
     * CALL_REQUEST:
     * - For 1-to-1: forward to the named receiver.
     *   content = "1TO1"
     * - For group: broadcast to everyone except caller.
     *   content = "GROUP:roomName"
     */
    private void handleCallRequest(Message msg) {
        String content = msg.getContent();

        if (content.startsWith("GROUP:")) {
            // Broadcast call invitation to everyone else
            for (ClientHandler client : ServerMain.onlineUsers.values()) {
                if (!client.username.equals(username)) {
                    client.send(new Message(MessageType.CALL_REQUEST,
                            username, client.username, content));
                }
            }
        } else {
            // 1-to-1: forward to named receiver
            forwardToUser(msg.getReceiver(), new Message(
                    MessageType.CALL_REQUEST, username, msg.getReceiver(), content));
        }
    }

    /**
     * CALL_ACCEPT:
     * - content = "udpPort:callType"  e.g. "52341:1TO1" or "52341:GROUP:roomName"
     *
     * For 1-to-1:
     *   - Store this client's UDP port
     *   - Forward ACCEPT to caller with this client's IP:port
     *   - Also send caller's IP:port back to this client
     *   So both know where to send their audio directly (P2P)
     *
     * For group:
     *   - Register this client in the AudioMixer for the room
     *   - Send back the mixer's address so client streams to mixer
     */
    private void handleCallAccept(Message msg) throws UnknownHostException {
        String[] parts    = msg.getContent().split(":", 2);
        int      udpPort  = Integer.parseInt(parts[0]);
        String   callType = parts[1]; // "1TO1" or "GROUP:roomName"

        this.audioPort = udpPort;
        String clientIp = socket.getInetAddress().getHostAddress();

        if (callType.equals("1TO1")) {
            // Get the caller's handler
            ClientHandler caller = ServerMain.onlineUsers.get(msg.getReceiver());
            if (caller == null) return;

            // Tell the caller: "callee is at IP:port, open your UDP to them"
            caller.send(new Message(MessageType.CALL_ACCEPT,
                    username, caller.username,
                    clientIp + ":" + udpPort));

            // Tell this client: "caller is at IP:port, open your UDP to them"
            String callerIp = caller.socket.getInetAddress().getHostAddress();
            send(new Message(MessageType.CALL_ACCEPT,
                    caller.username, username,
                    callerIp + ":" + caller.audioPort));

        } else if (callType.startsWith("GROUP:")) {
            String roomName = callType.substring(6);

            // Register in mixer
            InetSocketAddress clientAddr =
                    new InetSocketAddress(clientIp, udpPort);
            ServerMain.audioMixer.joinRoom(roomName, username, clientAddr);

            // Tell client to stream audio to the mixer
            String mixerAddr = InetAddress.getLocalHost().getHostAddress()
                    + ":" + AudioMixer.MIXER_PORT;
            send(new Message(MessageType.CALL_ACCEPT,
                    "SERVER", username, mixerAddr));
        }
    }

    /**
     * CALL_REJECT: forward rejection to whoever sent the call request.
     */
    private void handleCallReject(Message msg) {
        forwardToUser(msg.getReceiver(), new Message(
                MessageType.CALL_REJECT, username, msg.getReceiver(),
                msg.getContent()));
    }

    /**
     * CALL_END: clean up the call.
     * For 1-to-1: notify the other party.
     * For group: remove from mixer, notify all room members.
     */
    private void handleCallEnd(Message msg) {
        String callType = msg.getContent();

        if (callType.equals("1TO1")) {
            forwardToUser(msg.getReceiver(), new Message(
                    MessageType.CALL_END, username, msg.getReceiver(), "1TO1"));
        } else if (callType.startsWith("GROUP:")) {
            ServerMain.audioMixer.leaveRoom(username);
            // Notify all room members
            String roomName = callType.substring(6);
            for (ClientHandler client : ServerMain.onlineUsers.values()) {
                if (!client.username.equals(username)) {
                    client.send(new Message(MessageType.CALL_END,
                            username, client.username, callType));
                }
            }
        }
    }

    // ── Validation ────────────────────────────────────────────────────────────

    private String validateUsername(String name) {
        if (name == null || name.isBlank())     return "Username cannot be empty";
        if (name.length() < 2)                  return "Username must be at least 2 characters";
        if (name.length() > 20)                 return "Username must be 20 characters or fewer";
        if (!name.matches("[a-zA-Z0-9_\\-]+"))  return "Only letters, numbers, _ and - are allowed";
        return null;
    }

    // ── Messaging ─────────────────────────────────────────────────────────────

    public void send(Message message) {
        try {
            out.writeObject(message);
            out.flush();
        } catch (IOException ignored) {}
    }

    // Keep sendMessage as alias for compatibility
    public void sendMessage(Message message) { send(message); }

    private void broadcast(Message message) {
        for (ClientHandler client : ServerMain.onlineUsers.values())
            client.send(message);
    }

    private void sendUserListToAll() {
        StringBuilder users = new StringBuilder();
        for (String user : ServerMain.onlineUsers.keySet())
            users.append(user).append(",");
        broadcast(new Message(MessageType.USER_LIST, "SERVER", null, users.toString()));
    }

    private void sendPrivate(String receiver, String content) {
        ClientHandler target = ServerMain.onlineUsers.get(receiver);
        if (target != null) {
            target.send(new Message(MessageType.PRIVATE, username, receiver, content));
            send(new Message(MessageType.PRIVATE, username, receiver, content));
        } else {
            send(new Message(MessageType.PRIVATE, "SERVER", username, "User not found."));
        }
    }

    private void forwardToUser(String receiver, Message msg) {
        ClientHandler target = ServerMain.onlineUsers.get(receiver);
        if (target != null) {
            target.send(msg);
        } else {
            send(new Message(MessageType.PRIVATE, "SERVER", username,
                    "User " + receiver + " is not online."));
        }
    }

    private void cleanup() {
        try {
            if (registered) {
                // Leave any active group calls
                ServerMain.audioMixer.leaveRoom(username);
                ServerMain.onlineUsers.remove(username);
                broadcast(new Message(MessageType.LEAVE, "SERVER", null,
                        username + " left the chat"));
                sendUserListToAll();
                System.out.println(username + " left.");
            }
            socket.close();
        } catch (IOException ignored) {}
    }
}