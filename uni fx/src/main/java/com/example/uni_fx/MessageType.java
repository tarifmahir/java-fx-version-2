package com.example.uni_fx;

import java.io.Serializable;

public enum MessageType implements Serializable {

    // ── Auth ──────────────────────────────────────────────
    JOIN,
    JOIN_OK,
    USERNAME_TAKEN,
    LOGIN,
    LOGIN_OK,
    LOGIN_FAILED,

    // ── Chat ─────────────────────────────────────────────
    CHAT,
    PRIVATE,
    GROUP_CREATE,
    GROUP_CREATED,
    GROUP_CHAT,
    HISTORY_REQUEST,
    HISTORY_END,
    USER_LIST,
    LEAVE,

    // ── File transfer ─────────────────────────────────────
    FILE_META,
    FILE_CHUNK,
    FILE_CANCEL,

    // ── Voice call signaling (sent over existing TCP) ─────
    //
    // Flow for 1-to-1:
    //   Caller  → CALL_REQUEST  → Callee
    //   Callee  → CALL_ACCEPT   → Caller   (both open UDP)
    //           OR CALL_REJECT  → Caller
    //   Either  → CALL_END      → Other    (both close UDP)
    //
    // Flow for group:
    //   Initiator → CALL_REQUEST (receiver = "GROUP:roomName") → Server
    //   Server broadcasts CALL_REQUEST to everyone in room
    //   Each member → CALL_ACCEPT → Server
    //   Server registers them in the mixer for that room
    //
    CALL_REQUEST,   // content = "1TO1" or "GROUP:roomName"
    CALL_ACCEPT,    // content = callee's UDP port
    CALL_REJECT,    // content = reason
    CALL_END        // content = roomName or "1TO1"
}