package com.example.uni_fx;

import java.io.*;
import java.net.Socket;

public class ClientConnection {

    private Socket socket;
    private ObjectInputStream in;
    private ObjectOutputStream out;

    // Stores the rejection reason from the server (validation error or taken)
    private String lastError = null;

    public String getLastError() {
        return lastError;
    }

    public boolean connect(String username, String password) {
        try {
            lastError = null;
            socket = new Socket("localhost", 5000);

            out = new ObjectOutputStream(socket.getOutputStream());
            in  = new ObjectInputStream(socket.getInputStream());

            out.writeObject(new Message(
                    MessageType.LOGIN, username, null, password));
            out.flush();

            Message response = (Message) in.readObject();

            if (response.getType() == MessageType.LOGIN_OK) {
                return true;
            } else {
                // Store whatever the server sent back (validation error or "taken")
                lastError = response.getContent();
                socket.close();
                return false;
            }

        } catch (Exception e) {
            lastError = null; // null = server unreachable
            return false;
        }
    }

    public void send(Message message) {
        try {
            out.writeObject(message);
            out.flush();
        } catch (IOException ignored) {}
    }

    public Message receive() throws Exception {
        return (Message) in.readObject();
    }
}