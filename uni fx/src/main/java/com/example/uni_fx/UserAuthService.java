package com.example.uni_fx;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class UserAuthService {
    private final Path usersFile;

    public UserAuthService() {
        this(Path.of("users.txt"));
    }

    public UserAuthService(Path usersFile) {
        this.usersFile = usersFile;
        ensureUsersFileExists();
    }

    public synchronized boolean registerUser(String username, String password) {
        String normalizedUsername = normalizeUsername(username);
        String normalizedPassword = normalizePassword(password);

        if (normalizedUsername == null || normalizedPassword == null) {
            return false;
        }

        ensureUsersFileExists();

        try (BufferedReader reader = Files.newBufferedReader(usersFile, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parsed = parseLine(line);
                if (parsed == null) {
                    continue;
                }

                if (parsed[0].equals(normalizedUsername)) {
                    return false;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read users file", e);
        }

        String storedPassword = normalizedPassword;
        try (BufferedWriter writer = Files.newBufferedWriter(
                usersFile, StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND)) {
            writer.write(normalizedUsername + ":" + storedPassword);
            writer.newLine();
            writer.flush();
            return true;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write users file", e);
        }
    }

    public synchronized boolean loginUser(String username, String password) {
        String normalizedUsername = normalizeUsername(username);
        String normalizedPassword = normalizePassword(password);

        if (normalizedUsername == null || normalizedPassword == null) {
            return false;
        }

        ensureUsersFileExists();

        String providedPassword = normalizedPassword;
        try (BufferedReader reader = Files.newBufferedReader(usersFile, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parsed = parseLine(line);
                if (parsed == null) {
                    continue;
                }

                if (parsed[0].equals(normalizedUsername) && parsed[1].equals(providedPassword)) {
                    return true;
                }
            }
            return false;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read users file", e);
        }
    }

    private void ensureUsersFileExists() {
        try {
            Path parent = usersFile.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            if (!Files.exists(usersFile)) {
                Files.createFile(usersFile);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to initialize users file", e);
        }
    }

    private String[] parseLine(String line) {
        if (line == null) {
            return null;
        }

        String trimmed = line.trim();
        if (trimmed.isEmpty()) {
            return null;
        }

        int separator = trimmed.indexOf(':');
        if (separator <= 0 || separator == trimmed.length() - 1) {
            return null;
        }

        String storedUsername = trimmed.substring(0, separator).trim();
        String storedPassword = trimmed.substring(separator + 1).trim();
        if (storedUsername.isEmpty() || storedPassword.isEmpty()) {
            return null;
        }

        return new String[]{storedUsername, storedPassword};
    }

    private String normalizeUsername(String username) {
        if (username == null) {
            return null;
        }

        String normalized = username.trim();
        return normalized.isEmpty() ? null : normalized;
    }

    private String normalizePassword(String password) {
        if (password == null) {
            return null;
        }

        String normalized = password.trim();
        return normalized.isEmpty() ? null : normalized;
    }

}

