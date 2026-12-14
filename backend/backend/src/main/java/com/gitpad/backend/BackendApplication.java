package com.gitpad.backend;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.event.EventListener;

import java.awt.Desktop;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

@Slf4j
@SpringBootApplication
public class BackendApplication {

    private static final int DEFAULT_PORT = 45678;

    private final ObjectProvider<ServletWebServerApplicationContext> webServerContextProvider;

    @Value("${gitpad.auto-open-browser:true}")
    private boolean autoOpenBrowser;

    public BackendApplication(ObjectProvider<ServletWebServerApplicationContext> webServerContextProvider) {
        this.webServerContextProvider = webServerContextProvider;
    }

    public static void main(String[] args) {
        System.setProperty("java.awt.headless", "false");

        if (isGitPadAlreadyRunning(DEFAULT_PORT)) {
            String url = "http://localhost:" + DEFAULT_PORT;
            log.info("GitPad is already running at {}; opening browser.", url);
            openBrowser(url);
            return;
        }

        SpringApplication.run(BackendApplication.class, args);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void openBrowserOnStartup() {
        if (!autoOpenBrowser) {
            return;
        }
        ServletWebServerApplicationContext webCtx = webServerContextProvider.getIfAvailable();
        if (webCtx == null || webCtx.getWebServer() == null) {
            return;
        }

        int port = webCtx.getWebServer().getPort();
        String url = "http://localhost:" + port;
        log.info("GitPad is running at {}", url);
        openBrowser(url);
    }

    private static boolean isGitPadAlreadyRunning(int port) {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(400))
                    .build();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/config"))
                    .timeout(Duration.ofMillis(500))
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200
                    && response.body() != null
                    && response.body().contains("workspacePath");
        } catch (Exception ex) {
            return false;
        }
    }

    private static void openBrowser(String url) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                return;
            }
        } catch (Exception ex) {
            log.debug("Desktop.browse failed, trying OS fallback: {}", ex.getMessage());
        }

        try {
            String os = System.getProperty("os.name", "").toLowerCase();
            if (os.contains("win")) {
                new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start();
            }
        } catch (Exception ex) {
            log.warn("Could not auto-open browser for {}: {}", url, ex.getMessage());
        }
    }
}
