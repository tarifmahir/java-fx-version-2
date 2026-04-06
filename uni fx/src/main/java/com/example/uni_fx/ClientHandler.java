package com.example.uni_fx;

import java.io.*;
import java.net.*;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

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
    private String  password;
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

            // ── Authentication (login/register) ─────────────────────────────
            while (true) {
                Message loginMsg = (Message) in.readObject();
                if (loginMsg.getType() != MessageType.LOGIN) continue;

                String requested = loginMsg.getSender();
                String suppliedPassword = loginMsg.getContent();

                String userErr = validateUsername(requested);
                if (userErr != null) {
                    send(new Message(MessageType.LOGIN_FAILED, "SERVER", null, userErr));
                    continue;
                }

                String passErr = validatePassword(suppliedPassword);
                if (passErr != null) {
                    send(new Message(MessageType.LOGIN_FAILED, "SERVER", null, passErr));
                    continue;
                }

                if (ServerMain.onlineUsers.containsKey(requested)) {
                    send(new Message(MessageType.LOGIN_FAILED, "SERVER", null,
                            "User already online"));
                    continue;
                }

                String existingPassword = ServerMain.passwords.get(requested);
                if (existingPassword == null) {
                    // First login for this username creates the account in-memory.
                    ServerMain.passwords.put(requested, suppliedPassword);
                } else if (!existingPassword.equals(suppliedPassword)) {
                    send(new Message(MessageType.LOGIN_FAILED, "SERVER", null,
                            "Wrong password"));
                    continue;
                }

                username   = requested;
                password   = suppliedPassword;
                registered = true;
                ServerMain.onlineUsers.put(username, this);
                send(new Message(MessageType.LOGIN_OK, "SERVER", null,
                        "Welcome " + username));
                sendExistingGroupsToUser();
                broadcast(new Message(MessageType.JOIN, "SERVER", null,
                        username + " joined the chat"));
                sendUserListToAll();
                System.out.println(username + " joined.");
                break;
            }

            // ── Message loop ─────────────────────────────────────────────────
            while (true) {
                Message msg = (Message) in.readObject();
                switch (msg.getType()) {

                    case CHAT:
                        ServerMain.appendChatHistory("PUBLIC", username, "PUBLIC", msg.getContent());
                        broadcast(new Message(MessageType.CHAT,
                                username, null, msg.getContent()));
                        break;

                    case PRIVATE:
                        ServerMain.appendChatHistory("PRIVATE", username, msg.getReceiver(), msg.getContent());
                        sendPrivate(msg.getReceiver(), msg.getContent());
                        break;

                    case GROUP_CREATE:
                        handleGroupCreate(msg);
                        break;

                    case GROUP_CHAT:
                        handleGroupChat(msg);
                        break;

                    case HISTORY_REQUEST:
                        handleHistoryRequest(msg);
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
            String roomName = content.substring(6);
            Set<String> members = ServerMain.groupMembers.get(roomName);
            if (members == null || !members.contains(username)) {
                send(new Message(MessageType.CALL_REJECT, "SERVER", username,
                        "Group action denied"));
                return;
            }

            for (String member : members) {
                if (member.equals(username)) continue;
                ClientHandler client = ServerMain.onlineUsers.get(member);
                if (client != null) {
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
            String roomName = callType.substring(6);
            Set<String> members = ServerMain.groupMembers.get(roomName);
            if (members != null) {
                for (String member : members) {
                    if (member.equals(username)) continue;
                    ClientHandler client = ServerMain.onlineUsers.get(member);
                    if (client != null) {
                        client.send(new Message(MessageType.CALL_END,
                                username, client.username, callType));
                    }
                }
            }
        }
    }

    private void handleGroupCreate(Message msg) {
        String groupId = msg.getGroupId();
        if (groupId == null || groupId.isBlank()) {
            return;
        }

        Set<String> members = ConcurrentHashMap.newKeySet();
        members.add(username);

        String csv = msg.getMembersCsv();
        if (csv != null && !csv.isBlank()) {
            for (String raw : csv.split(",")) {
                String member = raw == null ? "" : raw.trim();
                if (member.isEmpty()) continue;
                if (ServerMain.passwords.containsKey(member) || ServerMain.onlineUsers.containsKey(member)) {
                    members.add(member);
                }
            }
        }

        if (members.size() < 2) return;

        ServerMain.groupMembers.put(groupId, members);
        String groupName = msg.getContent() == null || msg.getContent().isBlank()
                ? groupId
                : msg.getContent().trim();
        ServerMain.groupNames.put(groupId, groupName);
        for (String member : members) {
            ServerMain.userGroups
                    .computeIfAbsent(member, k -> ConcurrentHashMap.newKeySet())
                    .add(groupId);

            ClientHandler target = ServerMain.onlineUsers.get(member);
            if (target != null) {
                target.send(Message.groupCreated("SERVER", member, groupId, groupName));
            }
        }
        ServerMain.saveGroupsToFile();
    }

    private void handleGroupChat(Message msg) {
        String groupId = msg.getGroupId();
        if (groupId == null || groupId.isBlank()) return;

        Set<String> members = ServerMain.groupMembers.get(groupId);
        if (members == null || !members.contains(username)) {
            send(new Message(MessageType.PRIVATE, "SERVER", username,
                    "Group action denied"));
            return;
        }

        ServerMain.appendChatHistory("GROUP", username, groupId, msg.getContent());

        for (String member : members) {
            ClientHandler target = ServerMain.onlineUsers.get(member);
            if (target != null) {
                target.send(Message.groupChat(username, groupId, msg.getContent()));
            }
        }
    }

    private void handleHistoryRequest(Message msg) {
        String kind = msg.getContent();
        if (kind == null) return;

        if ("PUBLIC".equals(kind)) {
            ServerMain.replayChatHistory(this, username, "PUBLIC", null);
            return;
        }

        if ("PRIVATE".equals(kind)) {
            String target = msg.getReceiver();
            if (target == null || target.isBlank()) return;
            ServerMain.replayChatHistory(this, username, "PRIVATE", target);
            return;
        }

        if ("GROUP".equals(kind)) {
            String groupId = msg.getGroupId();
            if (groupId == null || groupId.isBlank()) return;
            Set<String> members = ServerMain.groupMembers.get(groupId);
            if (members == null || !members.contains(username)) return;
            ServerMain.replayChatHistory(this, username, "GROUP", groupId);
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

    private String validatePassword(String value) {
        if (value == null || value.isBlank()) return "Password cannot be empty";
        if (value.length() < 4) return "Password must be at least 4 characters";
        if (value.length() > 64) return "Password must be 64 characters or fewer";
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

    private void sendExistingGroupsToUser() {
        Set<String> groups = ServerMain.userGroups.get(username);
        if (groups == null) return;

        for (String groupId : groups) {
            String groupName = ServerMain.groupNames.getOrDefault(groupId, groupId);
            send(Message.groupCreated("SERVER", username, groupId, groupName));
        }
    }
}