package com.example.uni_fx;

import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.fxml.FXML;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;

import java.io.*;
import java.nio.file.*;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.*;

public class ChatController {

    // ── FXML ─────────────────────────────────────────────────────────────────

    @FXML private VBox       messageContainer;
    @FXML private ScrollPane messageScrollPane;
    @FXML private TextField  inputField;
    @FXML private Button     sendButton;
    @FXML private Button     fileButton;
    @FXML private Button     callButton;       // 📞 start call
    @FXML private Button     groupCallButton;  // 👥 start group call
    @FXML private Button     newGroupButton;
    @FXML private HBox       callBar;          // shown during active call
    @FXML private Label      callStatusLabel;  // "In call with alice..."
    @FXML private Button     muteButton;       // 🎤 / 🔇
    @FXML private Button     endCallButton;    // end call
    @FXML private ListView<String> userListView;
    @FXML private Label      chatTargetLabel;
    @FXML private Label      statusLabel;
    @FXML private Button     clearPrivateButton;
    @FXML private ListView<String> groupListView;
    @FXML private Button     closeBtn;
    @FXML private Button     fullscreenBtn;
    @FXML private VBox       sidebarBox;
    @FXML private Label      onlineCountLabel;
    @FXML private Label      groupCountLabel;

    // ── State ─────────────────────────────────────────────────────────────────

    private ClientConnection connection;
    private String           myUsername;
    private String           privateTarget = null;
    private String           groupTarget = null;
    private String           activeHistoryKey = "PUBLIC";
    private CallManager      callManager;

    private final Map<String, List<HBox>> chatHistory  = new ConcurrentHashMap<>();
    private final ObservableList<String>  onlineUsers  = FXCollections.observableArrayList();
    private final ObservableList<String>  myGroups     = FXCollections.observableArrayList();
    private final Map<String, Integer>    unreadCounts = new ConcurrentHashMap<>();
    private final Map<String, String>     groupNames   = new ConcurrentHashMap<>();

    // ── File transfer state ───────────────────────────────────────────────────

    private final Map<String, byte[][]>    incomingChunks   = new ConcurrentHashMap<>();
    private final Map<String, Integer>     incomingReceived = new ConcurrentHashMap<>();
    private final Map<String, ProgressBar> incomingProgress = new ConcurrentHashMap<>();
    private final Map<String, Label>       incomingStatus   = new ConcurrentHashMap<>();
    private final Map<String, VBox>        incomingBubble   = new ConcurrentHashMap<>();
    private final Map<String, Long>        incomingLastTime = new ConcurrentHashMap<>();
    private final Map<String, Integer>     incomingLastBytes= new ConcurrentHashMap<>();

    private final Map<String, Boolean> transferCancelled = new ConcurrentHashMap<>();
    private final Map<String, Boolean> transferPaused    = new ConcurrentHashMap<>();
    private final Map<String, Object>  transferLocks     = new ConcurrentHashMap<>();
    private final Map<String, Label>   outgoingStatus    = new ConcurrentHashMap<>();

    private static final int CHUNK_SIZE = 64 * 1024;

    private Stage stage;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm");

    // ── Init ──────────────────────────────────────────────────────────────────

    public void init(ClientConnection conn, String username, Stage stage) {
        this.connection  = conn;
        this.myUsername  = username;
        this.stage       = stage;
        this.callManager = new CallManager(conn, username);

        chatHistory.put("PUBLIC", new ArrayList<>());
        userListView.setItems(onlineUsers);
        userListView.setCellFactory(lv -> new UserCell());
        groupListView.setItems(myGroups);
        groupListView.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(String groupId, boolean empty) {
                super.updateItem(groupId, empty);
                if (empty || groupId == null) {
                    setText(null);
                } else {
                    setText(groupNames.getOrDefault(groupId, groupId));
                }
            }
        });

        setupUserListClickHandler();
        setupGroupListClickHandler();
        setupInputHandlers();
        setupCallHandlers();
        setupWindowCloseHandler();
        startListenerThread();

        chatTargetLabel.setText("# public");
        statusLabel.setText("connected as  " + username);
        clearPrivateButton.setVisible(false);
        callBar.setVisible(false);
        callBar.setManaged(false);

        requestPublicHistory();
    }

    // ── Window Close ─────────────────────────────────────────────────────────

    private void setupWindowCloseHandler() {
        stage.setOnCloseRequest((WindowEvent e) -> {
            if (callManager.isInCall()) callManager.endCall();
            transferCancelled.replaceAll((k, v) -> true);
            connection.send(new Message(MessageType.LEAVE, myUsername, null, null));
            try { Thread.sleep(150); } catch (InterruptedException ignored) {}
        });
    }

    // ── Input Handlers ────────────────────────────────────────────────────────

    private void setupInputHandlers() {
        inputField.setOnKeyPressed(e -> { if (e.getCode() == KeyCode.ENTER) handleSend(); });
        sendButton.setOnAction(e -> handleSend());
        fileButton.setOnAction(e -> showSendDialog());
        newGroupButton.setOnAction(e -> showCreateGroupDialog());
    }

    // ── Call Handlers ─────────────────────────────────────────────────────────

    private void setupCallHandlers() {
        callButton.setOnAction(e -> {
            if (privateTarget == null) {
                showAlert("Click a user first to start a 1-to-1 call.");
                return;
            }
            try {
                callManager.startOneToOneCall(privateTarget);
                showCallBar("Calling " + privateTarget + "…");
            } catch (Exception ex) {
                showAlert("Could not start call: " + ex.getMessage());
            }
        });

        groupCallButton.setOnAction(e -> {
            if (groupTarget == null) {
                showAlert("Select a group first, then start group call.");
                return;
            }
            try {
                callManager.startGroupCall(groupTarget);
                showCallBar("Group call started — waiting for members...");
            } catch (Exception ex) {
                showAlert("Could not start group call: " + ex.getMessage());
            }
        });

        muteButton.setOnAction(e -> {
            boolean nowMuted = !callManager.isMuted(); // what we're switching TO
            callManager.setMuted(nowMuted);
            muteButton.setText(nowMuted ? "🔇 Unmute" : "🎤 Mute");
        });

        endCallButton.setOnAction(e -> {
            callManager.endCall();
            hideCallBar();
            appendSystemNote("Call ended.");
        });
    }

    @FXML
    private void handleSend() {
        String text = inputField.getText().trim();
        if (text.isEmpty()) return;
        if (groupTarget != null) {
            connection.send(Message.groupChat(myUsername, groupTarget, text));
        } else {
            connection.send(privateTarget != null
                    ? new Message(MessageType.PRIVATE, myUsername, privateTarget, text)
                    : new Message(MessageType.CHAT,    myUsername, null,          text));
        }
        inputField.clear();
    }

    // ── Call Bar UI ───────────────────────────────────────────────────────────

    private void showCallBar(String status) {
        callStatusLabel.setText(status);
        callBar.setVisible(true);
        callBar.setManaged(true);
        muteButton.setText("🎤 Mute");
    }

    private void hideCallBar() {
        callBar.setVisible(false);
        callBar.setManaged(false);
    }

    private void appendSystemNote(String text) {
        HBox note = buildSystemNote(text);
        String key = activeHistoryKey != null ? activeHistoryKey : "PUBLIC";
        saveToHistory(key, note);
        appendNode(note);
    }

    // ── Incoming Call Dialog ──────────────────────────────────────────────────

    private void showIncomingCallDialog(String fromUser, String callType) {
        String title = callType.startsWith("GROUP:")
                ? "Group call from " + fromUser
                : fromUser + " is calling you";

        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle("Incoming Call");
        alert.setHeaderText(title);
        alert.setContentText("Do you want to answer?");

        ButtonType btnAccept = new ButtonType("📞 Answer");
        ButtonType btnReject = new ButtonType("❌ Decline");
        alert.getButtonTypes().setAll(btnAccept, btnReject);

        alert.showAndWait().ifPresent(result -> {
            if (result == btnAccept) {
                try {
                    callManager.acceptCall();
                    showCallBar("In call with " + fromUser + "…");
                } catch (Exception e) {
                    showAlert("Could not start call: " + e.getMessage());
                }
            } else {
                callManager.rejectCall();
            }
        });
    }

    // ── File Send Dialog ──────────────────────────────────────────────────────

    private void showSendDialog() {
        if (privateTarget == null) {
            showAlert("File transfer is only available in DM mode.\nClick a user first.");
            return;
        }

        Alert choice = new Alert(Alert.AlertType.CONFIRMATION);
        choice.setTitle("Send");
        choice.setHeaderText("What do you want to send?");

        ButtonType btnFile   = new ButtonType("📄 File");
        ButtonType btnFiles  = new ButtonType("📄📄 Multiple Files (auto-zip)");
        ButtonType btnFolder = new ButtonType("📁 Folder (auto-zip)");
        ButtonType btnCancel = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
        choice.getButtonTypes().setAll(btnFile, btnFiles, btnFolder, btnCancel);

        choice.showAndWait().ifPresent(result -> {
            if (result == btnFile)   pickAndSendSingleFile();
            if (result == btnFiles)  pickAndSendMultipleFiles();
            if (result == btnFolder) pickAndSendFolder();
        });
    }

    private void pickAndSendSingleFile() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Choose a file to send");
        File file = chooser.showOpenDialog(stage);
        if (file == null) return;
        sendFileBytes(file, file.getName());
    }

    private void pickAndSendMultipleFiles() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Choose files (hold Ctrl for multiple)");
        List<File> files = chooser.showOpenMultipleDialog(stage);
        if (files == null || files.isEmpty()) return;
        if (files.size() == 1) { sendFileBytes(files.get(0), files.get(0).getName()); return; }

        statusLabel.setText("zipping " + files.size() + " files...");
        new Thread(() -> {
            try {
                File zipFile = File.createTempFile("unimsg_", ".zip");
                zipFile.deleteOnExit();
                String zipName = "files_" + System.currentTimeMillis() + ".zip";

                try (ZipOutputStream zos = new ZipOutputStream(
                        new BufferedOutputStream(new FileOutputStream(zipFile)))) {
                    for (File f : files) {
                        zos.putNextEntry(new ZipEntry(f.getName()));
                        try (BufferedInputStream bis =
                                     new BufferedInputStream(new FileInputStream(f))) {
                            byte[] buf = new byte[CHUNK_SIZE]; int len;
                            while ((len = bis.read(buf)) > 0) zos.write(buf, 0, len);
                        }
                        zos.closeEntry();
                    }
                }
                Platform.runLater(() -> statusLabel.setText("connected as  " + myUsername));
                sendFileBytes(zipFile, zipName);
            } catch (IOException e) {
                Platform.runLater(() -> statusLabel.setText("⚠  zip failed: " + e.getMessage()));
            }
        }).start();
    }

    private void pickAndSendFolder() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Choose a folder to send");
        File folder = chooser.showDialog(stage);
        if (folder == null) return;
        statusLabel.setText("zipping " + folder.getName() + "...");
        new Thread(() -> {
            try {
                File zipFile = File.createTempFile(folder.getName() + "_", ".zip");
                zipFile.deleteOnExit();
                zipFolder(folder, zipFile);
                Platform.runLater(() -> statusLabel.setText("connected as  " + myUsername));
                sendFileBytes(zipFile, folder.getName() + ".zip");
            } catch (IOException e) {
                Platform.runLater(() -> statusLabel.setText("⚠  zip failed: " + e.getMessage()));
            }
        }).start();
    }

    private void zipFolder(File folder, File zipOut) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(
                new BufferedOutputStream(new FileOutputStream(zipOut)))) {
            zipRecursive(folder, folder.getName(), zos);
        }
    }

    private void zipRecursive(File file, String entryName, ZipOutputStream zos) throws IOException {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) return;
            for (File child : children) zipRecursive(child, entryName + "/" + child.getName(), zos);
        } else {
            zos.putNextEntry(new ZipEntry(entryName));
            try (BufferedInputStream bis = new BufferedInputStream(new FileInputStream(file))) {
                byte[] buf = new byte[CHUNK_SIZE]; int len;
                while ((len = bis.read(buf)) > 0) zos.write(buf, 0, len);
            }
            zos.closeEntry();
        }
    }

    private void sendFileBytes(File file, String displayName) {
        String target     = privateTarget;
        String transferId = myUsername + "::" + displayName;
        transferCancelled.put(transferId, false);
        transferPaused.put(transferId, false);
        transferLocks.put(transferId, new Object());

        new Thread(() -> {
            try (FileInputStream fis = new FileInputStream(file)) {
                long fileSize   = file.length();
                int totalChunks = (int) Math.ceil((double) fileSize / CHUNK_SIZE);
                Label[] statusRef = new Label[1];

                Platform.runLater(() -> {
                    Label statusLbl = new Label("sending…");
                    statusLbl.getStyleClass().add("file-status");
                    statusRef[0] = statusLbl;
                    outgoingStatus.put(transferId, statusLbl);
                    HBox bubble = buildFileSentBubble(displayName, fileSize, totalChunks,
                            statusLbl, transferId, target);
                    String historyKey = privateHistoryKey(target);
                    saveToHistory(historyKey, bubble);
                    if (historyKey.equals(activeHistoryKey)) appendNode(bubble);
                });

                connection.send(Message.fileMeta(myUsername, target, displayName, fileSize, totalChunks));

                byte[] buf = new byte[CHUNK_SIZE]; int chunkIndex = 0; int bytesRead;
                long speedTimer = System.currentTimeMillis(); long bytesSinceLast = 0;

                while ((bytesRead = fis.read(buf)) > 0) {
                    if (transferCancelled.getOrDefault(transferId, false)) {
                        connection.send(new Message(MessageType.FILE_CANCEL, myUsername, target, displayName));
                        final Label sl = statusRef[0];
                        if (sl != null) Platform.runLater(() -> { sl.setText("✕ cancelled"); sl.getStyleClass().add("file-status-cancelled"); });
                        return;
                    }
                    Object lock = transferLocks.get(transferId);
                    synchronized (lock) { while (transferPaused.getOrDefault(transferId, false)) lock.wait(); }

                    byte[] chunk = Arrays.copyOf(buf, bytesRead);
                    connection.send(Message.fileChunk(myUsername, target, displayName, chunkIndex, totalChunks, chunk));
                    chunkIndex++; bytesSinceLast += bytesRead;

                    long now = System.currentTimeMillis();
                    if (now - speedTimer >= 500) {
                        double elapsed = (now - speedTimer) / 1000.0;
                        double speed   = (bytesSinceLast / elapsed) / (1024.0 * 1024);
                        int    pct     = (int) ((chunkIndex / (double) totalChunks) * 100);
                        final String txt = String.format("%.1f MB/s  ·  %d%%", speed, pct);
                        final Label sl = statusRef[0];
                        if (sl != null) Platform.runLater(() -> sl.setText(txt));
                        speedTimer = now; bytesSinceLast = 0;
                    }
                }
                final Label sl = statusRef[0];
                if (sl != null) Platform.runLater(() -> { sl.setText("✓ sent"); sl.getStyleClass().add("file-status-done"); });
                transferCancelled.remove(transferId); transferPaused.remove(transferId);
                transferLocks.remove(transferId); outgoingStatus.remove(transferId);

            } catch (Exception e) {
                Platform.runLater(() -> statusLabel.setText("⚠  send failed: " + e.getMessage()));
            }
        }).start();
    }

    @FXML
    private void handleClearPrivate() {
        privateTarget = null;
        groupTarget = null;
        activeHistoryKey = "PUBLIC";
        clearPrivateButton.setVisible(false);
        chatTargetLabel.setText("# public");
        requestPublicHistory();
        userListView.refresh();
        groupListView.getSelectionModel().clearSelection();
        stage.setTitle("UNIMSG — " + myUsername);
    }

    // ── User List ─────────────────────────────────────────────────────────────

    private void setupUserListClickHandler() {
        userListView.setOnMouseClicked(e -> {
            String selected = userListView.getSelectionModel().getSelectedItem();
            if (selected == null || selected.equals(myUsername)) return;
            privateTarget = selected;
            groupTarget = null;
            activeHistoryKey = privateHistoryKey(selected);
            clearPrivateButton.setVisible(true);
            chatTargetLabel.setText("→ " + selected);
            unreadCounts.remove(selected);
            userListView.refresh();
            groupListView.getSelectionModel().clearSelection();
            requestPrivateHistory(selected);
            stage.setTitle("UNIMSG — " + myUsername);
        });
    }

    private void setupGroupListClickHandler() {
        groupListView.setOnMouseClicked(e -> {
            String selected = groupListView.getSelectionModel().getSelectedItem();
            if (selected == null) return;
            groupTarget = selected;
            privateTarget = null;
            activeHistoryKey = groupHistoryKey(selected);
            clearPrivateButton.setVisible(true);
            chatTargetLabel.setText("# " + groupNames.getOrDefault(selected, selected));
            requestGroupHistory(selected);
            userListView.getSelectionModel().clearSelection();
            stage.setTitle("UNIMSG — " + myUsername);
        });
    }

    // ── Listener Thread ───────────────────────────────────────────────────────

    private void startListenerThread() {
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Message msg = connection.receive();
                    handleIncoming(msg);
                } catch (Exception e) {
                    Platform.runLater(() -> statusLabel.setText("⚠  disconnected"));
                    break;
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private void handleIncoming(Message msg) {
        Platform.runLater(() -> {
            switch (msg.getType()) {

                case CHAT:
                    HBox cb = buildBubble("CHAT", msg.getSender(), null, msg.getContent());
                    saveToHistory("PUBLIC", cb); if (privateTarget == null) appendNode(cb);
                    break;

                case PRIVATE:
                    boolean mine = msg.getSender().equals(myUsername);
                    String  ck   = mine ? msg.getReceiver() : msg.getSender();
                    HBox    pb   = buildBubble(mine ? "PRIVATE_SENT" : "PRIVATE_RECV",
                            msg.getSender(), msg.getReceiver(), msg.getContent());
                    String privateKey = privateHistoryKey(ck);
                    saveToHistory(privateKey, pb);
                    if (privateKey.equals(activeHistoryKey)) appendNode(pb);
                    else if (!mine) { unreadCounts.merge(ck, 1, Integer::sum); userListView.refresh(); flashTitle(ck); }
                    break;

                case GROUP_CREATED:
                    registerGroup(msg.getGroupId(), msg.getContent());
                    break;

                case GROUP_CHAT:
                    String incomingGroupId = msg.getGroupId();
                    if (incomingGroupId == null || incomingGroupId.isBlank()) break;
                    String groupKey = groupHistoryKey(incomingGroupId);
                    HBox gb = buildBubble("GROUP", msg.getSender(), null, msg.getContent());
                    saveToHistory(groupKey, gb);
                    if (incomingGroupId.equals(groupTarget)) appendNode(gb);
                    break;

                case HISTORY_END:
                    if (msg.getContent() != null && msg.getContent().equals(activeHistoryKey)) {
                        showHistory(activeHistoryKey);
                    }
                    break;

                case FILE_META:   handleFileMeta(msg);   break;
                case FILE_CHUNK:  handleFileChunk(msg);  break;
                case FILE_CANCEL: handleFileCancel(msg); break;

                // ── Call signaling ─────────────────────────────────────────────

                case CALL_REQUEST:
                    callManager.incomingCall(msg.getSender(), msg.getContent());
                    showIncomingCallDialog(msg.getSender(), msg.getContent());
                    break;

                case CALL_ACCEPT:
                    try {
                        callManager.onCallAccepted(msg.getContent());
                        showCallBar("In call with " + msg.getSender() + "…");
                    } catch (Exception e) {
                        showAlert("Call failed: " + e.getMessage());
                    }
                    break;

                case CALL_REJECT:
                    callManager.onCallRejected(msg.getContent());
                    hideCallBar();
                    appendSystemNote(msg.getSender() + " declined the call.");
                    break;

                case CALL_END:
                    callManager.onCallEnded();
                    hideCallBar();
                    appendSystemNote(msg.getSender() + " ended the call.");
                    break;

                case JOIN:
                    HBox jn = buildSystemNote(msg.getContent());
                    saveToHistory("PUBLIC", jn); if (privateTarget == null) appendNode(jn);
                    break;

                case LEAVE:
                    HBox ln = buildSystemNote(msg.getContent());
                    saveToHistory("PUBLIC", ln); if (privateTarget == null) appendNode(ln);
                    break;

                case USER_LIST: updateUserList(msg.getContent()); break;
                default: break;
            }
        });
    }

    // ── File Receive ──────────────────────────────────────────────────────────

    private void handleFileMeta(Message msg) {
        if (!msg.getReceiver().equals(myUsername)) return;
        String key = privateHistoryKey(msg.getSender()) + "::" + msg.getFileName();
        incomingChunks.put(key, new byte[msg.getTotalChunks()][]);
        incomingReceived.put(key, 0);
        incomingLastTime.put(key, System.currentTimeMillis());
        incomingLastBytes.put(key, 0);
        ProgressBar bar = new ProgressBar(0); Label statusLbl = new Label("receiving…");
        bar.setPrefWidth(220); bar.getStyleClass().add("file-progress");
        statusLbl.getStyleClass().add("file-status");
        incomingProgress.put(key, bar); incomingStatus.put(key, statusLbl);
        String convoKey = msg.getSender();
        String historyKey = privateHistoryKey(convoKey);
        HBox bubble = buildFileRecvBubble(msg.getSender(), msg.getFileName(), msg.getFileSize(), bar, statusLbl);
        saveToHistory(historyKey, bubble);
        if (historyKey.equals(activeHistoryKey)) appendNode(bubble);
        else { unreadCounts.merge(convoKey, 1, Integer::sum); userListView.refresh(); flashTitle(convoKey); }
    }

    private void handleFileChunk(Message msg) {
        if (!msg.getReceiver().equals(myUsername)) return;
        String key = msg.getSender() + "::" + msg.getFileName();
        byte[][] chunks = incomingChunks.get(key); if (chunks == null) return;
        chunks[msg.getChunkIndex()] = msg.getChunkData();
        int received = incomingReceived.merge(key, 1, Integer::sum);
        int total    = msg.getTotalChunks();
        ProgressBar bar = incomingProgress.get(key);
        Label statusLbl = incomingStatus.get(key);
        if (bar != null) bar.setProgress((double) received / total);
        long now = System.currentTimeMillis();
        long lastTime = incomingLastTime.getOrDefault(key, now);
        int  newBytes = incomingLastBytes.getOrDefault(key, 0) + msg.getChunkData().length;
        incomingLastBytes.put(key, newBytes);
        if (now - lastTime >= 500 && statusLbl != null) {
            double speed = (newBytes / ((now - lastTime) / 1000.0)) / (1024.0 * 1024);
            int pct = (int) ((received / (double) total) * 100);
            statusLbl.setText(String.format("%.1f MB/s  ·  %d%%", speed, pct));
            incomingLastTime.put(key, now); incomingLastBytes.put(key, 0);
        }
        if (received >= total) {
            if (statusLbl != null) { statusLbl.setText("✓ transfer complete"); statusLbl.getStyleClass().add("file-status-done"); }
            Button saveBtn = new Button("⬇  Save File"); saveBtn.getStyleClass().add("btn-save");
            VBox bv = incomingBubble.get(key);
            saveBtn.setOnAction(e -> saveFile(msg.getFileName(), chunks, bv));
            if (bv != null) bv.getChildren().add(saveBtn);
            incomingProgress.remove(key); incomingStatus.remove(key);
            incomingReceived.remove(key); incomingLastTime.remove(key); incomingLastBytes.remove(key);
        }
    }

    private void handleFileCancel(Message msg) {
        if (!msg.getReceiver().equals(myUsername)) return;
        String key = msg.getSender() + "::" + msg.getContent();
        Label sl = incomingStatus.get(key);
        if (sl != null) { sl.setText("✕ sender cancelled"); sl.getStyleClass().add("file-status-cancelled"); }
        ProgressBar bar = incomingProgress.get(key); if (bar != null) bar.setProgress(0);
        incomingChunks.remove(key); incomingReceived.remove(key);
        incomingProgress.remove(key); incomingStatus.remove(key);
    }

    private void saveFile(String fileName, byte[][] chunks, VBox bubbleVBox) {
        FileChooser chooser = new FileChooser(); chooser.setTitle("Save file as");
        chooser.setInitialFileName(fileName);
        File dest = chooser.showSaveDialog(stage); if (dest == null) return;
        new Thread(() -> {
            try (FileOutputStream fos = new FileOutputStream(dest)) {
                for (byte[] chunk : chunks) if (chunk != null) fos.write(chunk);
                Platform.runLater(() -> {
                    if (bubbleVBox != null) {
                        bubbleVBox.getChildren().removeIf(n -> n instanceof Button);
                        Label done = new Label("✓ saved: " + dest.getName());
                        done.getStyleClass().add("file-status-done");
                        bubbleVBox.getChildren().add(done);
                    }
                });
            } catch (IOException ex) {
                Platform.runLater(() -> statusLabel.setText("⚠  save failed: " + ex.getMessage()));
            }
        }).start();
    }

    // ── History ───────────────────────────────────────────────────────────────

    private void saveToHistory(String key, HBox node) {
        chatHistory.computeIfAbsent(key, k -> new ArrayList<>()).add(node);
    }

    private void requestPublicHistory() {
        activeHistoryKey = "PUBLIC";
        chatHistory.put(activeHistoryKey, new ArrayList<>());
        messageContainer.getChildren().clear();
        connection.send(Message.historyRequest(myUsername, null, null, "PUBLIC"));
    }

    private void requestPrivateHistory(String otherUser) {
        String key = privateHistoryKey(otherUser);
        activeHistoryKey = key;
        chatHistory.put(key, new ArrayList<>());
        messageContainer.getChildren().clear();
        connection.send(Message.historyRequest(myUsername, otherUser, null, "PRIVATE"));
    }

    private void requestGroupHistory(String groupId) {
        String key = groupHistoryKey(groupId);
        activeHistoryKey = key;
        chatHistory.put(key, new ArrayList<>());
        messageContainer.getChildren().clear();
        connection.send(Message.historyRequest(myUsername, null, groupId, "GROUP"));
    }

    private String privateHistoryKey(String otherUser) {
        return "PRIVATE::" + otherUser;
    }

    private void showHistory(String key) {
        messageContainer.getChildren().clear();
        List<HBox> history = chatHistory.getOrDefault(key, Collections.emptyList());
        messageContainer.getChildren().addAll(history);
        scrollToBottom();
    }

    private void appendNode(HBox node) {
        messageContainer.getChildren().add(node);
        scrollToBottom();
    }

    // ── Bubble Builders ───────────────────────────────────────────────────────

    private HBox buildBubble(String type, String sender, String receiver, String content) {
        boolean isMine = sender.equals(myUsername), isPrivate = type.startsWith("PRIVATE");
        Label senderLbl = new Label(sender); senderLbl.getStyleClass().add("bubble-sender");
        if (isMine) senderLbl.getStyleClass().add("bubble-sender-mine");
        Label timeLbl = new Label(LocalTime.now().format(TIME_FMT)); timeLbl.getStyleClass().add("bubble-time");
        Label privBadge = new Label(isPrivate ? " DM " : ""); if (isPrivate) privBadge.getStyleClass().add("dm-badge");
        Label contentLbl = new Label(content); contentLbl.setWrapText(true); contentLbl.getStyleClass().add("bubble-content");
        if (isMine) contentLbl.getStyleClass().add("bubble-content-mine");
        if (isPrivate) contentLbl.getStyleClass().add("bubble-content-private");
        HBox header = new HBox(4, privBadge, senderLbl, timeLbl); header.setAlignment(Pos.CENTER_LEFT);
        VBox bubble = new VBox(3, header, contentLbl); bubble.getStyleClass().add("bubble");
        if (isMine) bubble.getStyleClass().add("bubble-mine");
        if (isPrivate) bubble.getStyleClass().add("bubble-private");
        bubble.setMaxWidth(520);
        HBox row = new HBox(bubble); row.setPadding(new Insets(3, 12, 3, 12));
        row.setAlignment(isMine ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        return row;
    }

    private HBox buildFileSentBubble(String fileName, long fileSize, int totalChunks,
                                     Label statusLbl, String transferId, String target) {
        Label icon = new Label("📎"); icon.getStyleClass().add("file-icon");
        Label nameLbl = new Label(fileName); nameLbl.getStyleClass().add("file-name");
        Label sizeLbl = new Label(formatSize(fileSize) + "  ·  " + totalChunks + " chunks"); sizeLbl.getStyleClass().add("file-status");
        Button pauseBtn = new Button("⏸ Pause"); pauseBtn.getStyleClass().add("btn-transfer-ctrl");
        pauseBtn.setOnAction(e -> {
            boolean p = transferPaused.getOrDefault(transferId, false);
            transferPaused.put(transferId, !p); pauseBtn.setText(!p ? "▶ Resume" : "⏸ Pause");
            if (p) { Object lock = transferLocks.get(transferId); if (lock != null) synchronized (lock) { lock.notifyAll(); } }
        });
        Button cancelBtn = new Button("✕ Cancel"); cancelBtn.getStyleClass().add("btn-transfer-cancel");
        cancelBtn.setOnAction(e -> {
            transferCancelled.put(transferId, true); transferPaused.put(transferId, false);
            Object lock = transferLocks.get(transferId); if (lock != null) synchronized (lock) { lock.notifyAll(); }
            pauseBtn.setDisable(true); cancelBtn.setDisable(true);
        });
        HBox controls = new HBox(8, pauseBtn, cancelBtn); controls.setAlignment(Pos.CENTER_LEFT);
        VBox bubble = new VBox(5, icon, nameLbl, sizeLbl, statusLbl, controls);
        bubble.getStyleClass().addAll("bubble", "bubble-mine", "file-bubble"); bubble.setMaxWidth(320);
        HBox row = new HBox(bubble); row.setPadding(new Insets(3, 12, 3, 12)); row.setAlignment(Pos.CENTER_RIGHT);
        return row;
    }

    private HBox buildFileRecvBubble(String sender, String fileName, long fileSize, ProgressBar bar, Label statusLbl) {
        Label senderLbl = new Label(sender); senderLbl.getStyleClass().add("bubble-sender");
        Label timeLbl = new Label(LocalTime.now().format(TIME_FMT)); timeLbl.getStyleClass().add("bubble-time");
        HBox header = new HBox(4, senderLbl, timeLbl); header.setAlignment(Pos.CENTER_LEFT);
        Label icon = new Label("📎"); icon.getStyleClass().add("file-icon");
        Label nameLbl = new Label(fileName); nameLbl.getStyleClass().add("file-name");
        Label sizeLbl = new Label(formatSize(fileSize)); sizeLbl.getStyleClass().add("file-status");
        VBox bubble = new VBox(5, header, icon, nameLbl, sizeLbl, bar, statusLbl);
        bubble.getStyleClass().addAll("bubble", "file-bubble"); bubble.setMaxWidth(320);
        incomingBubble.put(sender + "::" + fileName, bubble);
        HBox row = new HBox(bubble); row.setPadding(new Insets(3, 12, 3, 12)); row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private HBox buildSystemNote(String content) {
        Label lbl = new Label("◆  " + content); lbl.getStyleClass().add("system-note");
        HBox row = new HBox(lbl); row.setAlignment(Pos.CENTER); row.setPadding(new Insets(6, 0, 6, 0));
        return row;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private void updateUserList(String csv) {
        String[] parts = csv.split(","); onlineUsers.clear();
        for (String u : parts) if (!u.isBlank()) onlineUsers.add(u.trim());
        onlineCountLabel.setText(onlineUsers.size() + " online");
    }

    private void showCreateGroupDialog() {
        List<String> candidates = new ArrayList<>(onlineUsers);
        candidates.remove(myUsername);
        if (candidates.isEmpty()) {
            showAlert("No other online users available for group.");
            return;
        }

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("New Group");
        ButtonType createBtn = new ButtonType("Create", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(createBtn, ButtonType.CANCEL);

        TextField groupNameField = new TextField();
        groupNameField.setPromptText("Group name");

        ListView<String> memberPicker = new ListView<>(FXCollections.observableArrayList(candidates));
        memberPicker.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        memberPicker.setPrefHeight(180);

        VBox pane = new VBox(8,
                new Label("Group name"), groupNameField,
                new Label("Select members"), memberPicker);
        pane.setPadding(new Insets(10));
        dialog.getDialogPane().setContent(pane);

        Optional<ButtonType> result = dialog.showAndWait();
        if (result.isEmpty() || result.get() != createBtn) return;

        String groupName = groupNameField.getText() == null ? "" : groupNameField.getText().trim();
        if (groupName.isEmpty()) {
            showAlert("Enter a group name.");
            return;
        }

        List<String> selected = new ArrayList<>(memberPicker.getSelectionModel().getSelectedItems());
        if (selected.isEmpty()) {
            showAlert("Select at least one member.");
            return;
        }

        String groupId = buildGroupId(groupName);
        connection.send(Message.groupCreate(myUsername, groupId, groupName, String.join(",", selected)));
    }

    private String buildGroupId(String groupName) {
        String normalized = groupName.toLowerCase().replaceAll("[^a-z0-9_-]", "_");
        if (normalized.isBlank()) normalized = "group";
        return normalized + "_" + System.currentTimeMillis();
    }

    private String groupHistoryKey(String groupId) {
        return "GROUP::" + groupId;
    }

    private void registerGroup(String groupId, String groupName) {
        if (groupId == null || groupId.isBlank()) return;
        groupNames.put(groupId, (groupName == null || groupName.isBlank()) ? groupId : groupName);
        if (!myGroups.contains(groupId)) {
            myGroups.add(groupId);
            groupCountLabel.setText(String.valueOf(myGroups.size()));
        }
        groupListView.refresh();
        chatHistory.putIfAbsent(groupHistoryKey(groupId), new ArrayList<>());
    }

    private void flashTitle(String fromUser) { stage.setTitle("💬 DM from " + fromUser + " — UNIMSG"); }

    private void scrollToBottom() { Platform.runLater(() -> messageScrollPane.setVvalue(1.0)); }

    private void showAlert(String msg) {
        Alert a = new Alert(Alert.AlertType.INFORMATION, msg, ButtonType.OK);
        a.setHeaderText(null); a.setTitle("UNIMSG"); a.showAndWait();
    }

    private String formatSize(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024*1024) return String.format("%.1f KB", b/1024.0);
        if (b < 1024*1024*1024) return String.format("%.1f MB", b/(1024.0*1024));
        return String.format("%.2f GB", b/(1024.0*1024*1024));
    }

    public Button getCloseBtn() {
        return closeBtn;
    }

    public Button getFullscreenBtn() {
        return fullscreenBtn;
    }

    // ── UserCell ──────────────────────────────────────────────────────────────

    private class UserCell extends ListCell<String> {
        @Override protected void updateItem(String user, boolean empty) {
            super.updateItem(user, empty);
            if (empty || user == null) { setGraphic(null); setText(null); return; }
            HBox row = new HBox(8); row.setAlignment(Pos.CENTER_LEFT); row.setPadding(new Insets(6, 14, 6, 14));
            Label dot = new Label("●"); dot.getStyleClass().add("online-dot");
            Label name = new Label(user); name.getStyleClass().add("user-cell-name");
            if (user.equals(myUsername)) name.getStyleClass().add("user-cell-me");
            row.getChildren().addAll(dot, name);
            int unread = unreadCounts.getOrDefault(user, 0);
            if (unread > 0) {
                Label badge = new Label(String.valueOf(unread)); badge.getStyleClass().add("unread-badge");
                Region spacer = new Region(); HBox.setHgrow(spacer, Priority.ALWAYS);
                row.getChildren().addAll(spacer, badge);
            }
            setGraphic(row); setText(null);
            getStyleClass().removeAll("user-cell-active");
            if (user.equals(privateTarget)) getStyleClass().add("user-cell-active");
        }
    }
}