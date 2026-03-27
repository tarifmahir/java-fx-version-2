package com.example.uni_fx;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ConcurrentHashMap;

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

    // Thread-safe map of online users: username → their ClientHandler
    public static ConcurrentHashMap<String, ClientHandler> onlineUsers
            = new ConcurrentHashMap<>();

    // The global audio mixer instance (used by ClientHandler for call signaling)
    public static AudioMixer audioMixer = new AudioMixer();

    public static void main(String[] args) {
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