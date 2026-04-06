package com.example.uni_fx;
import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.input.KeyCombination;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import java.net.URL;

public class MainApp extends Application {
    public static void main(String[] args) {
        launch(args);
    }
    @Override
    public void start(Stage primaryStage) throws Exception {
        primaryStage.initStyle(StageStyle.UNDECORATED);

        URL loginView = getClass().getResource("/com/example/uni_fx/login.fxml");
        FXMLLoader loader = new FXMLLoader(loginView);

        Parent root = loader.load();
        LoginController loginController = loader.getController();

        Scene scene = new Scene(root, 1200, 1000);
        WindowControls.enableWindowControls(primaryStage, scene,
                loginController.getCloseBtn(), loginController.getFullscreenBtn());
        URL logoUrl = getClass().getResource("/com/example/uni_fx/logo.png");
        if (logoUrl != null) {
            primaryStage.getIcons().add(new Image(logoUrl.toExternalForm()));
        }
      /*  primaryStage.setTitle("NEXUS");
        primaryStage.setFullScreen(true);
        primaryStage.setFullScreenExitKeyCombination(KeyCombination.valueOf("Esc"));
      */


        primaryStage.setScene(scene);
       // primaryStage.setResizable(false);
        primaryStage.show();

    }


}
