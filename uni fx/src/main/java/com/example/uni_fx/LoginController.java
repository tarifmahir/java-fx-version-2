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
    @FXML private PasswordField passwordField;
    @FXML private Button connectButton;
    @FXML private Button registerButton;
    @FXML private Button closeBtn;
    @FXML private Button fullscreenBtn;
    @FXML private Label errorLabel;
    @FXML private Label titleLabel;

    private final UserAuthService authService = new UserAuthService();

    @FXML
    private void handleLogin() {
        String username = normalize(usernameField.getText());
        String password = normalize(passwordField.getText());
        if (!validateCredentials(username, password)) {
            return;
        }

        if (!authService.loginUser(username, password)) {
            showError("invalid username or password");
            return;
        }

        connectButton.setDisable(true);
        if (registerButton != null) registerButton.setDisable(true);
        connectButton.setText("connecting...");
        errorLabel.setText("");

        new Thread(() -> {
            ClientConnection conn = new ClientConnection();
            boolean ok = conn.connect(username, password);

            Platform.runLater(() -> {
                connectButton.setDisable(false);
                if (registerButton != null) registerButton.setDisable(false);
                connectButton.setText("LOGIN");

                if (ok) {
                    openChatWindow(conn, username);
                } else {
                    String serverError = conn.getLastError();
                    if (serverError != null) {
                        showError(serverError);
                    } else {
                        showError("server offline — start ServerMain first");
                    }
                }
            });
        }).start();
    }

    @FXML
    private void handleRegister() {
        String username = normalize(usernameField.getText());
        String password = normalize(passwordField.getText());
        if (!validateCredentials(username, password)) {
            return;
        }

        boolean created = authService.registerUser(username, password);
        if (created) {
            errorLabel.setText("registered successfully. now click LOGIN");
        } else {
            showError("username already exists or invalid input");
        }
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
            WindowControls.enableWindowControls(stage, scene,
                    controller.getCloseBtn(), controller.getFullscreenBtn());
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

    private boolean validateCredentials(String username, String password) {
        if (username == null || username.isEmpty()) {
            showError("enter a username first");
            return false;
        }
        if (password == null || password.isEmpty()) {
            showError("enter a password first");
            return false;
        }
        return true;
    }

    private String normalize(String value) {
        return value == null ? null : value.trim();
    }

    public Button getCloseBtn() {
        return closeBtn;
    }

    public Button getFullscreenBtn() {
        return fullscreenBtn;
    }
}