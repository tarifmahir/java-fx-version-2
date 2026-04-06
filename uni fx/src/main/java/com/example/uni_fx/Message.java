package com.example.uni_fx;

import java.io.Serializable;

public class Message implements Serializable {

    private MessageType type;
    private String sender;
    private String receiver;
    private String content;
    private String groupId;
    private String membersCsv;

    // ── File transfer fields ──────────────────────────────────────────────────
    private String fileName;
    private long   fileSize;
    private int    totalChunks;
    private int    chunkIndex;
    private byte[] chunkData;

    // ── Existing constructors ─────────────────────────────────────────────────

    public Message(MessageType type, String sender, String content) {
        this.type    = type;
        this.sender  = sender;
        this.content = content;
    }

    public Message(MessageType type, String sender, String receiver, String content) {
        this.type     = type;
        this.sender   = sender;
        this.receiver = receiver;
        this.content  = content;
    }

    // ── FILE_META constructor ────────────────────────────────────────────────

    public static Message fileMeta(String sender, String receiver,
                                   String fileName, long fileSize, int totalChunks) {
        Message m = new Message(MessageType.FILE_META, sender, receiver, null);
        m.fileName    = fileName;
        m.fileSize    = fileSize;
        m.totalChunks = totalChunks;
        return m;
    }

    // ── FILE_CHUNK constructor ───────────────────────────────────────────────

    public static Message fileChunk(String sender, String receiver,
                                    String fileName, int chunkIndex,
                                    int totalChunks, byte[] chunkData) {
        Message m = new Message(MessageType.FILE_CHUNK, sender, receiver, null);
        m.fileName    = fileName;
        m.chunkIndex  = chunkIndex;
        m.totalChunks = totalChunks;
        m.chunkData   = chunkData;
        return m;
    }

    public static Message groupCreate(String sender, String groupId,
                                      String groupName, String membersCsv) {
        Message m = new Message(MessageType.GROUP_CREATE, sender, null, groupName);
        m.groupId = groupId;
        m.membersCsv = membersCsv;
        return m;
    }

    public static Message groupCreated(String sender, String receiver,
                                       String groupId, String groupName) {
        Message m = new Message(MessageType.GROUP_CREATED, sender, receiver, groupName);
        m.groupId = groupId;
        return m;
    }

    public static Message groupChat(String sender, String groupId, String content) {
        Message m = new Message(MessageType.GROUP_CHAT, sender, null, content);
        m.groupId = groupId;
        return m;
    }

    public static Message historyRequest(String sender, String receiver, String groupId, String kind) {
        Message m = new Message(MessageType.HISTORY_REQUEST, sender, receiver, kind);
        m.groupId = groupId;
        return m;
    }

    // ── Getters ───────────────────────────────────────────────────────────────

    public MessageType getType()      { return type; }
    public String      getSender()    { return sender; }
    public String      getReceiver()  { return receiver; }
    public String      getContent()   { return content; }
    public String      getGroupId()   { return groupId; }
    public String      getMembersCsv(){ return membersCsv; }
    public String      getFileName()  { return fileName; }
    public long        getFileSize()  { return fileSize; }
    public int         getTotalChunks(){ return totalChunks; }
    public int         getChunkIndex(){ return chunkIndex; }
    public byte[]      getChunkData() { return chunkData; }
}