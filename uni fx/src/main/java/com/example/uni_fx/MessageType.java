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

}