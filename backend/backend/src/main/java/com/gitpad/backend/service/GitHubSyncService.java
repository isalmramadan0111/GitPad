package com.gitpad.backend.service;

import com.gitpad.backend.dto.AppConfig;
import com.gitpad.backend.dto.CommandResult;
import com.gitpad.backend.dto.GitHubUser;
import com.gitpad.backend.dto.RepoInfo;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
@RequiredArgsConstructor
public class GitHubSyncService {

    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", "node_modules", "target", "dist", "dist-windows", ".idea", ".mvn"
    );

    private final ConfigService configService;
    private final GitCommandExecutor gitExecutor;
    private final RestClient restClient = RestClient.create("https://api.github.com");

    public List<RepoInfo> fetchAndMatchRepos() {
        AppConfig config = configService.getConfig();
        if (config.githubToken() == null || config.githubToken().isBlank()) {
            return List.of();
        }

        // 1 & 2. Scan local workspace and fetch GitHub repos in parallel
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            CompletableFuture<LocalScanResult> localFuture =
                    CompletableFuture.supplyAsync(() -> scanLocalWorkspace(config.workspacePath(), pool), pool);

            CompletableFuture<JsonNode[]> githubFuture = CompletableFuture.supplyAsync(() ->
                    restClient.get()
                            .uri("/user/repos?sort=updated&per_page=100")
                            .header("Authorization", "Bearer " + config.githubToken().trim())
                            .header("Accept", "application/vnd.github+json")
                            .retrieve()
                            .body(JsonNode[].class), pool);

            LocalScanResult localRepos = localFuture.join();
            JsonNode[] githubRepos = githubFuture.join();

            if (githubRepos == null) return List.of();

            List<CompletableFuture<RepoInfo>> repoFutures = new ArrayList<>(githubRepos.length);
            for (JsonNode repo : githubRepos) {
                repoFutures.add(CompletableFuture.supplyAsync(() -> {
                    String name = repo.path("name").asText("");
                    String fullName = repo.path("full_name").asText("");
                    String cloneUrl = repo.path("clone_url").asText("");
                    String htmlUrl = repo.path("html_url").asText("");
                    String defaultBranch = repo.hasNonNull("default_branch")
                            ? repo.get("default_branch").asText("main")
                            : "main";

                    String normalizedSlug = normalizeGitHubSlug(cloneUrl);
                    String localPath = localRepos.bySlug().get(normalizedSlug);
                    if (localPath == null && !name.isBlank()) {
                        localPath = localRepos.byRepoName().get(name.toLowerCase().trim());
                    }
                    boolean isLocal = localPath != null;

                    String currentBranch = defaultBranch;
                    boolean hasChanges = false;

                    if (isLocal) {
                        CommandResult branchRes = gitExecutor.execute(localPath, List.of("git", "rev-parse", "--abbrev-ref", "HEAD"));
                        if (branchRes.success()) currentBranch = branchRes.output().trim();

                        CommandResult statusRes = gitExecutor.execute(localPath, List.of("git", "status", "--porcelain", "--ignore-submodules=dirty"));
                        hasChanges = statusRes.success() && !statusRes.output().isBlank() && !statusRes.output().equals("Command executed successfully.");
                    }

                    return new RepoInfo(name, fullName, cloneUrl, htmlUrl, defaultBranch, isLocal, localPath, currentBranch, hasChanges);
                }, pool));
            }

            List<RepoInfo> result = new ArrayList<>(repoFutures.size());
            for (CompletableFuture<RepoInfo> future : repoFutures) {
                result.add(future.join());
            }
            return result;
        }
    }

    public GitHubUser fetchAuthenticatedUser() {
        String token = requireToken();
        try {
            JsonNode userNode = restClient.get()
                    .uri("/user")
                    .header("Authorization", "Bearer " + token)
                    .header("Accept", "application/vnd.github+json")
                    .retrieve()
                    .body(JsonNode.class);

            if (userNode == null || !userNode.hasNonNull("login")) {
                throw new IllegalStateException("Unable to resolve GitHub user profile.");
            }

            String login = userNode.path("login").asText("");
            String avatarUrl = userNode.path("avatar_url").asText("");
            String htmlUrl = userNode.path("html_url").asText("");
            String displayName = userNode.hasNonNull("name") && !userNode.get("name").asText("").isBlank()
                    ? userNode.get("name").asText()
                    : login;

            return new GitHubUser(login, avatarUrl, htmlUrl, displayName);
        } catch (RestClientResponseException ex) {
            throw new IllegalStateException("GitHub API error (" + ex.getStatusCode().value() + "): check your token.");
        }
    }

    public JsonNode createGitHubRepository(String name, String description, boolean isPrivate) {
        String token = requireToken();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name.trim());
        body.put("description", description == null ? "" : description.trim());
        body.put("private", isPrivate);
        body.put("auto_init", false);

        try {
            JsonNode created = restClient.post()
                    .uri("/user/repos")
                    .header("Authorization", "Bearer " + token)
                    .header("Accept", "application/vnd.github+json")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);

            if (created == null || !created.hasNonNull("clone_url")) {
                throw new IllegalStateException("GitHub did not return repository metadata.");
            }
            return created;
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 422 && ex.getResponseBodyAsString().contains("name already exists")) {
                return resolveExistingEmptyRepo(token, name.trim());
            }
            throw new IllegalStateException(
                    "GitHub repo creation failed (" + ex.getStatusCode().value() + "): " + ex.getResponseBodyAsString()
            );
        }
    }

    private JsonNode resolveExistingEmptyRepo(String token, String repoName) {
        try {
            GitHubUser user = fetchAuthenticatedUser();
            JsonNode existing = restClient.get()
                    .uri("/repos/{owner}/{repo}", user.login(), repoName)
                    .header("Authorization", "Bearer " + token)
                    .header("Accept", "application/vnd.github+json")
                    .retrieve()
                    .body(JsonNode.class);

            if (existing != null && existing.path("size").asInt(-1) == 0) {
                return existing;
            }
        } catch (Exception ignored) {
        }
        throw new IllegalStateException(
                "A non-empty repository named '" + repoName + "' already exists on your GitHub account."
        );
    }

    private String requireToken() {
        AppConfig config = configService.getConfig();
        if (config.githubToken() == null || config.githubToken().isBlank()) {
            throw new IllegalStateException("GitHub token is not configured.");
        }
        return config.githubToken().trim();
    }

    private record LocalScanResult(Map<String, String> bySlug, Map<String, String> byRepoName) {}

    private LocalScanResult scanLocalWorkspace(String workspacePath, ExecutorService pool) {
        Map<String, String> bySlug = new ConcurrentHashMap<>();
        Map<String, String> byRepoName = new ConcurrentHashMap<>();

        List<File> candidateDirs = new ArrayList<>();
        for (String linkedPath : configService.getLinkedRepoPaths()) {
            File linkedDir = new File(linkedPath);
            if (linkedDir.isDirectory()) {
                candidateDirs.add(linkedDir);
            }
        }

        if (workspacePath != null && !workspacePath.isBlank()) {
            File root = new File(workspacePath);
            File[] levelOneFolders = root.listFiles(File::isDirectory);
            if (levelOneFolders != null) {
                for (File folder : levelOneFolders) {
                    if (IGNORED_DIRS.contains(folder.getName())) continue;
                    if (Files.exists(folder.toPath().resolve(".git"))) {
                        candidateDirs.add(folder);
                    } else {
                        File[] levelTwoFolders = folder.listFiles(File::isDirectory);
                        if (levelTwoFolders != null) {
                            for (File subFolder : levelTwoFolders) {
                                if (!IGNORED_DIRS.contains(subFolder.getName())
                                        && Files.exists(subFolder.toPath().resolve(".git"))) {
                                    candidateDirs.add(subFolder);
                                }
                            }
                        }
                    }
                }
            }
        }

        List<CompletableFuture<Void>> futures = new ArrayList<>(candidateDirs.size());
        for (File dir : candidateDirs) {
            futures.add(CompletableFuture.runAsync(() -> tryRegisterLocalRepo(dir, bySlug, byRepoName), pool));
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

        return new LocalScanResult(bySlug, byRepoName);
    }

    private boolean tryRegisterLocalRepo(File folder, Map<String, String> bySlug, Map<String, String> byRepoName) {
        Path gitDir = folder.toPath().resolve(".git");
        if (!Files.exists(gitDir)) {
            return false;
        }
        CommandResult res = gitExecutor.execute(folder.getAbsolutePath(), List.of("git", "remote", "get-url", "origin"));
        if (res.success() && !res.output().isBlank() && !res.output().equals("Command executed successfully.")) {
            String slug = normalizeGitHubSlug(res.output().trim());
            bySlug.putIfAbsent(slug, folder.getAbsolutePath());
            int slashIdx = slug.lastIndexOf('/');
            if (slashIdx >= 0 && slashIdx + 1 < slug.length()) {
                String repoOnly = slug.substring(slashIdx + 1);
                byRepoName.putIfAbsent(repoOnly, folder.getAbsolutePath());
            }
            return true;
        }
        return false;
    }

    private String normalizeGitHubSlug(String url) {
        String clean = url.toLowerCase().trim();
        if (clean.endsWith(".git")) {
            clean = clean.substring(0, clean.length() - 4);
        }
        // Support git@github.com:owner/repo as well as https://github.com/owner/repo
        if (clean.startsWith("git@github.com:")) {
            return clean.substring("git@github.com:".length());
        }
        int ghIdx = clean.indexOf("github.com/");
        if (ghIdx >= 0) {
            return clean.substring(ghIdx + "github.com/".length());
        }
        return clean;
    }
}
