package com.example.uni_fx;

import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.stage.Stage;

public class LoginController {

    @FXML private TextField usernameField;
    @FXML private Button connectButton;
    @FXML private Label errorLabel;
    @FXML private Label titleLabel;

    @FXML
    private void handleConnect() {
        String username = usernameField.getText().trim();

        if (username.isEmpty()) {
            showError("enter a username first");
            return;
        }

        connectButton.setDisable(true);
        connectButton.setText("connecting…");
        errorLabel.setText("");

        new Thread(() -> {
            ClientConnection conn = new ClientConnection();
            boolean ok = conn.connect(username);

            Platform.runLater(() -> {
                connectButton.setDisable(false);
                connectButton.setText("CONNECT");

                if (ok) {
                    openChatWindow(conn, username);
                } else {
                    String serverError = conn.getLastError();
                    if (serverError != null) {
                        // Server responded but rejected the username — show exact reason
                        showError(serverError);
                    } else {
                        // No response at all — server is offline
                        showError("server offline — start ServerMain first");
                    }
                }
            });
        }).start();
    }

    private void openChatWindow(ClientConnection conn, String username) {
        try {
            FXMLLoader loader = new FXMLLoader(
                    getClass().getResource("/com/example/uni_fx/chat.fxml"));
            Parent root = loader.load();

            Stage stage = (Stage) connectButton.getScene().getWindow();

            ChatController controller = loader.getController();
            controller.init(conn, username, stage);

            Scene scene = new Scene(root, 900, 620);
            stage.setScene(scene);
            stage.setTitle("UNIMSG — " + username);
            stage.show();

        } catch (Exception e) {
            showError("failed to open chat window: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private void showError(String msg) {
        errorLabel.setText("⚠  " + msg);
    }
}