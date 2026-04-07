package com.example.uni_fx;

import java.io.*;
import java.net.*;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ClientHandler runs per connected client and handles all TCP messages.
 */
public class ClientHandler implements Runnable {

    private Socket socket;
    private ObjectInputStream  in;
    private ObjectOutputStream out;

    private String  username;
    private String  password;
    private boolean registered = false;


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