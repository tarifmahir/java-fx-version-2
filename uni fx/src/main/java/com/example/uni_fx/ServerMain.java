package com.example.uni_fx;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Base64;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * ServerMain starts two things:
 *
 * 1. TCP ServerSocket on port 5000 — handles all chat/file/signaling messages
 *    Each connected client gets its own ClientHandler thread.
 *
 * 2. AudioMixer on UDP port 5001 — handles group voice call audio mixing.
 *    The mixer runs in its own thread alongside the TCP server.
 *    For 1-to-1 calls, the mixer is bypassed — clients talk directly.
 */
public class ServerMain {

    public static final int TCP_PORT   = 5000;
    public static final int MIXER_PORT = 5001;
    public static final Path GROUPS_FILE = Path.of("groups.txt");
    public static final Path CHAT_HISTORY_FILE = Path.of("chat_history.txt");

    // Thread-safe map of online users: username → their ClientHandler
    public static ConcurrentHashMap<String, ClientHandler> onlineUsers
            = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, String> passwords = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, Set<String>> groupMembers = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, Set<String>> userGroups = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, String> groupNames = new ConcurrentHashMap<>();
    // The global audio mixer instance (used by ClientHandler for call signaling)
    public static AudioMixer audioMixer = new AudioMixer();
    private static final DateTimeFormatter HISTORY_TIME = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
    static{
        passwords.put("Abid", "Esha");
    }

    public static synchronized void loadGroupsFromFile() {
        groupMembers.clear();
        userGroups.clear();
        groupNames.clear();

        try {
            if (!Files.exists(GROUPS_FILE)) {
                Files.createFile(GROUPS_FILE);
                return;
            }

            try (BufferedReader reader = Files.newBufferedReader(GROUPS_FILE, StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty()) continue;

                    String[] parts = trimmed.split("\\|", 3);
                    if (parts.length < 3) continue;

                    String groupId = parts[0].trim();
                    String groupName = parts[1].trim();
                    if (groupId.isEmpty()) continue;

                    Set<String> members = ConcurrentHashMap.newKeySet();
                    Arrays.stream(parts[2].split(","))
                            .map(String::trim)
                            .filter(s -> !s.isEmpty())
                            .forEach(members::add);

                    if (members.isEmpty()) continue;

                    groupMembers.put(groupId, members);
                    groupNames.put(groupId, groupName.isEmpty() ? groupId : groupName);

                    for (String member : members) {
                        userGroups.computeIfAbsent(member, k -> ConcurrentHashMap.newKeySet()).add(groupId);
                    }
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public static synchronized void saveGroupsToFile() {
        try {
            if (!Files.exists(GROUPS_FILE)) {
                Files.createFile(GROUPS_FILE);
            }

            try (BufferedWriter writer = Files.newBufferedWriter(
                    GROUPS_FILE,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE)) {
                for (String groupId : groupMembers.keySet()) {
                    Set<String> members = new HashSet<>(groupMembers.getOrDefault(groupId, Set.of()));
                    if (members.isEmpty()) continue;

                    String groupName = groupNames.getOrDefault(groupId, groupId);
                    String membersCsv = String.join(",", members);
                    writer.write(groupId + "|" + groupName + "|" + membersCsv);
                    writer.newLine();
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public static synchronized void appendChatHistory(String kind, String sender, String target, String content) {
        try {
            if (!Files.exists(CHAT_HISTORY_FILE)) {
                Files.createFile(CHAT_HISTORY_FILE);
            }

            try (BufferedWriter writer = Files.newBufferedWriter(
                    CHAT_HISTORY_FILE,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.APPEND)) {
                String safeKind = kind == null ? "" : kind.trim();
                String safeSender = sender == null ? "" : sender.trim();
                String safeTarget = target == null ? "" : target.trim();
                String encodedContent = Base64.getEncoder().encodeToString(
                        (content == null ? "" : content).getBytes(StandardCharsets.UTF_8));

                writer.write(LocalDateTime.now().format(HISTORY_TIME)
                        + "|" + safeKind
                        + "|" + safeSender
                        + "|" + safeTarget
                        + "|" + encodedContent);
                writer.newLine();
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public static synchronized void replayChatHistory(ClientHandler client, String requester,
                                                      String kind, String target) {
        try {
            if (!Files.exists(CHAT_HISTORY_FILE)) {
                Files.createFile(CHAT_HISTORY_FILE);
            }

            try (BufferedReader reader = Files.newBufferedReader(CHAT_HISTORY_FILE, StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    HistoryEntry entry = parseHistoryEntry(line);
                    if (entry == null || !entry.kind().equals(kind)) {
                        continue;
                    }

                    if ("PUBLIC".equals(kind)) {
                        client.send(new Message(MessageType.CHAT, entry.sender(), null, entry.content()));
                    } else if ("PRIVATE".equals(kind)) {
                        if (!matchesPrivateHistory(entry, requester, target)) continue;
                        client.send(new Message(MessageType.PRIVATE, entry.sender(), target, entry.content()));
                    } else if ("GROUP".equals(kind)) {
                        if (!matchesGroupHistory(entry, requester, target)) continue;
                        client.send(Message.groupChat(entry.sender(), target, entry.content()));
                    }
                }
            }

            client.send(new Message(MessageType.HISTORY_END, "SERVER", null, buildHistoryKey(kind, target)));
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private static boolean matchesPrivateHistory(HistoryEntry entry, String requester, String target) {
        return (entry.sender().equals(requester) && entry.target().equals(target))
                || (entry.sender().equals(target) && entry.target().equals(requester));
    }

    private static boolean matchesGroupHistory(HistoryEntry entry, String requester, String groupId) {
        Set<String> members = groupMembers.get(groupId);
        return members != null && members.contains(requester) && entry.target().equals(groupId);
    }

    private static String buildHistoryKey(String kind, String target) {
        return target == null || target.isBlank() ? kind : kind + ":" + target;
    }

    private static HistoryEntry parseHistoryEntry(String line) {
        String trimmed = line == null ? "" : line.trim();
        if (trimmed.isEmpty()) return null;

        String[] parts = trimmed.split("\\|", 5);
        if (parts.length < 5) return null;

        try {
            String kind = parts[1].trim();
            String sender = parts[2].trim();
            String target = parts[3].trim();
            String content = new String(Base64.getDecoder().decode(parts[4].trim()), StandardCharsets.UTF_8);
            return new HistoryEntry(kind, sender, target, content);
        } catch (Exception e) {
            return null;
        }
    }

    private record HistoryEntry(String kind, String sender, String target, String content) {}

    public static void main(String[] args) {
        loadGroupsFromFile();

        // Start the audio mixer on a background thread
        Thread mixerThread = new Thread(audioMixer);
        mixerThread.setDaemon(true);
        mixerThread.setName("audio-mixer");
        mixerThread.start();

        System.out.println("Server started on TCP port " + TCP_PORT);
        System.out.println("Audio mixer started on UDP port " + MIXER_PORT);

        // Start TCP server for chat/signaling
        try (ServerSocket serverSocket = new ServerSocket(TCP_PORT)) {
            while (true) {
                Socket socket = serverSocket.accept();
                System.out.println("New client: " + socket.getInetAddress());
                ClientHandler handler = new ClientHandler(socket);
                new Thread(handler).start();
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}