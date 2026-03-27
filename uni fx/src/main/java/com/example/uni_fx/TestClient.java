package com.example.uni_fx;

import java.io.*;
import java.net.Socket;

public class TestClient {

    public static void main(String[] args) {

        String host = "localhost";
        int port = 5000;

        try (
                Socket socket = new Socket(host, port);
                BufferedReader keyboard = new BufferedReader(new InputStreamReader(System.in))
        ) {

            ObjectOutputStream out = new ObjectOutputStream(socket.getOutputStream());
            ObjectInputStream in = new ObjectInputStream(socket.getInputStream());

            String username;

            // USERNAME LOOP
            while (true) {

                System.out.print("Enter username: ");
                username = keyboard.readLine().trim();

                out.writeObject(new Message(
                        MessageType.JOIN,
                        username,
                        null,
                        null
                ));
                out.flush();

                Message response = (Message) in.readObject();

                if (response.getType() == MessageType.JOIN_OK) {
                    System.out.println(response.getContent());
                    break;
                }

                if (response.getType() == MessageType.USERNAME_TAKEN) {
                    System.out.println("Username already taken. Try another.");
                }
            }

            // LISTENER THREAD
            new Thread(() -> {

                try {

                    while (true) {

                        Message msg = (Message) in.readObject();

                        switch (msg.getType()) {

                            case CHAT:
                                System.out.println(
                                        msg.getSender() + ": " + msg.getContent()
                                );
                                break;

                            case PRIVATE:
                                System.out.println(
                                        "[PRIVATE] " +
                                                msg.getSender() +
                                                " -> " +
                                                msg.getReceiver() +
                                                ": " +
                                                msg.getContent()
                                );
                                break;

                            case JOIN:
                                System.out.println(msg.getContent());
                                break;

                            case LEAVE:
                                System.out.println(msg.getContent());
                                break;

                            case USER_LIST:
                                System.out.println("\nOnline Users:");
                                String[] users = msg.getContent().split(",");

                                for (String user : users) {
                                    if (!user.isEmpty())
                                        System.out.println(" - " + user);
                                }
                                System.out.println();
                                break;

                            default:
                                break;
                        }
                    }

                } catch (Exception e) {
                    System.out.println("Disconnected from server.");
                }

            }).start();


            // SENDING LOOP
            while (true) {

                String input = keyboard.readLine();

                // LEAVE COMMAND
                if (input.equalsIgnoreCase("/leave")) {

                    out.writeObject(new Message(
                            MessageType.LEAVE,
                            username,
                            null,
                            null
                    ));
                    out.flush();

                    socket.close();
                    System.out.println("You left the chat.");
                    break;
                }

                // PRIVATE MESSAGE
                if (input.startsWith("/msg")) {

                    String[] parts = input.split(" ", 3);

                    if (parts.length < 3) {
                        System.out.println("Usage: /msg username message");
                        continue;
                    }

                    String receiver = parts[1];
                    String content = parts[2];

                    out.writeObject(new Message(
                            MessageType.PRIVATE,
                            username,
                            receiver,
                            content
                    ));
                    out.flush();
                }

                // PUBLIC MESSAGE
                else {

                    out.writeObject(new Message(
                            MessageType.CHAT,
                            username,
                            null,
                            input
                    ));
                    out.flush();
                }
            }

        } catch (Exception e) {
            System.out.println("Connection failed.");
        }
    }
}