package com.gitpad.backend.service;

import com.gitpad.backend.dto.AppConfig;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Service
public class ConfigService {

    private final ObjectMapper mapper = new ObjectMapper();
    private final Path configPath = Path.of(System.getProperty("user.home"), ".gitpad", "config.json");
    private final Path linkedReposPath = Path.of(System.getProperty("user.home"), ".gitpad", "linked-repos.json");

    public AppConfig getConfig() {
        if (!Files.exists(configPath)) {
            return new AppConfig("", "");
        }
        return mapper.readValue(configPath.toFile(), AppConfig.class);
    }

    public AppConfig saveConfig(AppConfig config) {
        try {
            Files.createDirectories(configPath.getParent());
            mapper.writerWithDefaultPrettyPrinter().writeValue(configPath.toFile(), config);
            return config;
        } catch (IOException e) {
            throw new RuntimeException("Failed to save config: " + e.getMessage());
        }
    }

    public List<String> getLinkedRepoPaths() {
        if (!Files.exists(linkedReposPath)) {
            return List.of();
        }
        try {
            List<String> paths = mapper.readValue(linkedReposPath.toFile(), new TypeReference<>() {});
            return paths != null ? paths : List.of();
        } catch (Exception e) {
            return List.of();
        }
    }

    public void addLinkedRepoPath(String repoPath) {
        if (repoPath == null || repoPath.isBlank()) {
            return;
        }
        try {
            Set<String> updated = new LinkedHashSet<>(getLinkedRepoPaths());
            updated.add(Path.of(repoPath.trim()).toAbsolutePath().normalize().toString());
            Files.createDirectories(linkedReposPath.getParent());
            mapper.writerWithDefaultPrettyPrinter().writeValue(linkedReposPath.toFile(), new ArrayList<>(updated));
        } catch (IOException ignored) {
        }
    }
}
