package com.example.uni_fx;

import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.stage.Stage;

public final class WindowControls {
    private WindowControls() {}

    public static void enableWindowControls(Stage stage, Scene scene, Button closeBtn, Button fullscreenBtn) {
        if (closeBtn != null) {
            closeBtn.setOnAction(e -> stage.close());
        }

        if (fullscreenBtn != null) {
            Runnable updateIcon = () -> fullscreenBtn.setText(stage.isFullScreen() ? "[]" : "[ ]");
            fullscreenBtn.setOnAction(e -> {
                stage.setFullScreen(!stage.isFullScreen());
                updateIcon.run();
            });
            stage.fullScreenProperty().addListener((obs, oldVal, newVal) -> updateIcon.run());
            updateIcon.run();
        }

        final double[] offset = new double[2];
        scene.setOnMousePressed(e -> {
            offset[0] = e.getSceneX();
            offset[1] = e.getSceneY();
        });
        scene.setOnMouseDragged(e -> {
            stage.setX(e.getScreenX() - offset[0]);
            stage.setY(e.getScreenY() - offset[1]);
        });
    }
}
