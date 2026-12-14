package com.gitpad.backend.service;

import com.gitpad.backend.dto.BranchListResponse;
import com.gitpad.backend.dto.CommandResult;
import com.gitpad.backend.dto.CommitInfo;
import com.gitpad.backend.dto.RepoInfo;
import com.gitpad.backend.dto.StashItem;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
public class GitOperationsService {

    private static final String EMPTY_OUTPUT_SENTINEL = "Command executed successfully.";
    private static final Pattern COMMIT_HASH_PATTERN = Pattern.compile("^[a-fA-F0-9]{4,40}$");

    private final ConfigService configService;
    private final GitCommandExecutor gitExecutor;

    public CommandResult quickPush(String path, String message) {
        if (isBlank(path)) {
            return new CommandResult(false, "Repository local path is required.");
        }
        String commitMessage = isBlank(message) ? "Update via GitPad" : message.trim();
        String token = configService.getConfig().githubToken();

        CommandResult add = gitExecutor.execute(path, List.of("git", "add", "-A"));
        if (!add.success()) {
            return add;
        }

        ensureGitIdentity(path, null);

        CommandResult commit = gitExecutor.execute(path, List.of("git", "commit", "-m", commitMessage));
        boolean nothingNewToCommit = !commit.success() && (
                commit.output().contains("nothing to commit") ||
                commit.output().contains("no changes added")
        );

        if (!commit.success() && !nothingNewToCommit) {
            return commit;
        }

        CommandResult push = gitExecutor.executeAuthenticated(path, List.of("git", "push"), token);
        if (!push.success() && push.output().contains("has no upstream branch")) {
            push = gitExecutor.executeAuthenticated(path, List.of("git", "push", "-u", "origin", "HEAD"), token);
        }

        String combinedOutput = combineOutputs(
                nothingNewToCommit ? "No new uncommitted files." : commit.output(),
                push.output()
        );
        return new CommandResult(push.success(), combinedOutput);
    }

    public CommandResult pull(String path) {
        if (isBlank(path)) {
            return new CommandResult(false, "Repository local path is required.");
        }
        String token = configService.getConfig().githubToken();
        return gitExecutor.executeAuthenticated(path, List.of("git", "pull"), token);
    }

    public CommandResult pullAllRepos(List<RepoInfo> allRepos) {
        List<RepoInfo> localRepos = allRepos.stream().filter(RepoInfo::isLocal).toList();
        if (localRepos.isEmpty()) {
            return new CommandResult(true, "No local repositories found to pull.");
        }

        StringBuilder summary = new StringBuilder();
        boolean allSuccess = true;
        int successCount = 0;

        for (RepoInfo repo : localRepos) {
            CommandResult res = pull(repo.localPath());
            if (res.success()) {
                successCount++;
                summary.append("[OK] ").append(repo.name()).append(": ").append(res.output()).append("\n");
            } else {
                allSuccess = false;
                summary.append("[FAILED] ").append(repo.name()).append(": ").append(res.output()).append("\n");
            }
        }

        String finalMessage = "Pulled " + successCount + "/" + localRepos.size() + " repositories.\n\n" + summary.toString().trim();
        return new CommandResult(allSuccess, finalMessage);
    }

    public CommandResult status(String path) {
        if (isBlank(path)) {
            return new CommandResult(false, "Repository local path is required.");
        }
        return gitExecutor.execute(path, List.of("git", "status"));
    }

    public CommandResult cloneRepo(String cloneUrl) {
        String workspace = configService.getConfig().workspacePath();
        if (isBlank(workspace)) {
            return new CommandResult(false, "Workspace path is not configured. Open Settings to set it.");
        }
        if (isBlank(cloneUrl)) {
            return new CommandResult(false, "Clone URL is required.");
        }
        String token = configService.getConfig().githubToken();
        return gitExecutor.executeAuthenticated(workspace, List.of("git", "clone", cloneUrl.trim()), token);
    }

    public RepoInfo initializeAndPushNewRepo(
            String localPath,
            String repoName,
            String description,
            String fullName,
            String cloneUrl,
            String htmlUrl
    ) {
        Path targetDir = resolveTargetDirectory(localPath, repoName);
        String dirStr = targetDir.toAbsolutePath().toString();
        String token = configService.getConfig().githubToken();

        try {
            Files.createDirectories(targetDir);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to create folder '" + dirStr + "': " + ex.getMessage());
        }

        // Initialize Git directly in targetDir so parent folders (e.g. C:\Users\<user>\.git) are never hijacked
        if (!Files.exists(targetDir.resolve(".git"))) {
            CommandResult init = gitExecutor.execute(dirStr, List.of("git", "init"));
            if (!init.success()) {
                throw new IllegalStateException("git init failed: " + init.output());
            }
        }

        CommandResult branchRes = gitExecutor.execute(dirStr, List.of("git", "branch", "-M", "main"));
        if (!branchRes.success()) {
            throw new IllegalStateException("git branch -M main failed: " + branchRes.output());
        }

        // Create README.md only if directory has no files (ignoring .git)
        if (isDirectoryEmptyIgnoringGit(targetDir)) {
            Path readme = targetDir.resolve("README.md");
            String descText = isBlank(description) ? "" : "\n\n" + description.trim();
            String content = "# " + repoName + descText + "\n";
            try {
                Files.writeString(readme, content, StandardCharsets.UTF_8);
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to create README.md: " + ex.getMessage());
            }
        }

        CommandResult addRes = gitExecutor.execute(dirStr, List.of("git", "add", "-A"));
        if (!addRes.success()) {
            throw new IllegalStateException("git add -A failed: " + addRes.output());
        }

        String ownerLogin = (fullName != null && fullName.contains("/"))
                ? fullName.substring(0, fullName.indexOf('/'))
                : null;
        ensureGitIdentity(dirStr, ownerLogin);

        boolean hasCommits = gitExecutor.execute(dirStr, List.of("git", "rev-parse", "--verify", "HEAD")).success();
        boolean hasStagedChanges = !gitExecutor.execute(dirStr, List.of("git", "diff", "--cached", "--quiet")).success();

        if (!hasCommits || hasStagedChanges) {
            CommandResult commitRes = gitExecutor.execute(dirStr, List.of("git", "commit", "-m", "Initial commit"));
            if (!commitRes.success()) {
                throw new IllegalStateException("git commit failed: " + commitRes.output());
            }
        }

        CommandResult existingRemote = gitExecutor.execute(dirStr, List.of("git", "remote", "get-url", "origin"));
        CommandResult remoteRes = existingRemote.success()
                ? gitExecutor.execute(dirStr, List.of("git", "remote", "set-url", "origin", cloneUrl))
                : gitExecutor.execute(dirStr, List.of("git", "remote", "add", "origin", cloneUrl));
        if (!remoteRes.success()) {
            throw new IllegalStateException("Failed to configure origin remote: " + remoteRes.output());
        }

        CommandResult pushRes = gitExecutor.executeAuthenticated(
                dirStr,
                List.of("git", "push", "-u", "origin", "main"),
                token
        );
        if (!pushRes.success()) {
            throw new IllegalStateException("git push failed: " + pushRes.output());
        }

        configService.addLinkedRepoPath(dirStr);
        return new RepoInfo(repoName, fullName, cloneUrl, htmlUrl, "main", true, dirStr, "main", false);
    }

    private void ensureGitIdentity(String dirStr, String ownerLogin) {
        String defaultName = !isBlank(ownerLogin) ? ownerLogin.trim() : "GitPad User";
        String defaultEmail = !isBlank(ownerLogin)
                ? ownerLogin.trim() + "@users.noreply.github.com"
                : "gitpad@users.noreply.github.com";

        CommandResult nameRes = gitExecutor.execute(dirStr, List.of("git", "config", "user.name"));
        if (!nameRes.success() || isBlank(nameRes.output()) || EMPTY_OUTPUT_SENTINEL.equals(nameRes.output())) {
            gitExecutor.execute(dirStr, List.of("git", "config", "user.name", defaultName));
        }

        CommandResult emailRes = gitExecutor.execute(dirStr, List.of("git", "config", "user.email"));
        if (!emailRes.success() || isBlank(emailRes.output()) || EMPTY_OUTPUT_SENTINEL.equals(emailRes.output())) {
            gitExecutor.execute(dirStr, List.of("git", "config", "user.email", defaultEmail));
        }
    }

    public List<CommitInfo> getCommits(String path) {
        return getCommits(path, null);
    }

    public List<CommitInfo> getCommits(String path, String search) {
        if (isBlank(path)) {
            return List.of();
        }
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.add("log");
        cmd.add("-n");
        cmd.add("30");
        if (!isBlank(search)) {
            cmd.add("--grep=" + search.trim());
            cmd.add("-i");
        }
        cmd.add("--pretty=format:%h|%an|%ar|%s");

        CommandResult result = gitExecutor.execute(path, cmd);

        if (!result.success() || EMPTY_OUTPUT_SENTINEL.equals(result.output())) {
            return List.of();
        }

        List<CommitInfo> commits = new ArrayList<>();
        for (String line : result.output().split("\\R")) {
            if (line.isBlank()) continue;
            String[] parts = line.split("\\|", 4);
            if (parts.length == 4) {
                commits.add(new CommitInfo(
                        parts[0].trim(),
                        parts[1].trim(),
                        parts[2].trim(),
                        parts[3].trim()
                ));
            }
        }
        return commits;
    }

    public CommandResult squashCommits(String path, int count, String message) {
        if (isBlank(path)) {
            return new CommandResult(false, "Repository local path is required.");
        }
        if (count < 2) {
            return new CommandResult(false, "Must squash at least 2 commits.");
        }
        String commitMsg = isBlank(message) ? "Squashed " + count + " commits" : message.trim();

        CommandResult reset = gitExecutor.execute(path, List.of("git", "reset", "--soft", "HEAD~" + count));
        if (!reset.success()) {
            return reset;
        }

        return gitExecutor.execute(path, List.of("git", "commit", "-m", commitMsg));
    }

    public List<StashItem> getStashes(String path) {
        if (isBlank(path)) {
            return List.of();
        }
        CommandResult result = gitExecutor.execute(path, List.of("git", "stash", "list"));
        if (!result.success() || isBlank(result.output()) || EMPTY_OUTPUT_SENTINEL.equals(result.output())) {
            return List.of();
        }

        List<StashItem> stashes = new ArrayList<>();
        for (String line : result.output().split("\\R")) {
            if (line.isBlank()) continue;
            int colon1 = line.indexOf(':');
            if (colon1 != -1) {
                String index = line.substring(0, colon1).trim();
                String rest = line.substring(colon1 + 1).trim();
                String branch = "";
                String message = rest;
                if (rest.startsWith("WIP on ")) {
                    int colon2 = rest.indexOf(':', 7);
                    if (colon2 != -1) {
                        branch = rest.substring(7, colon2).trim();
                        message = rest.substring(colon2 + 1).trim();
                    } else {
                        branch = rest.substring(7).trim();
                    }
                } else if (rest.startsWith("On ")) {
                    int colon2 = rest.indexOf(':', 3);
                    if (colon2 != -1) {
                        branch = rest.substring(3, colon2).trim();
                        message = rest.substring(colon2 + 1).trim();
                    } else {
                        branch = rest.substring(3).trim();
                    }
                }
                stashes.add(new StashItem(index, branch, message));
            }
        }
        return stashes;
    }

    public CommandResult stashPush(String path, String message) {
        if (isBlank(path)) {
            return new CommandResult(false, "Repository local path is required.");
        }
        List<String> cmd = isBlank(message)
                ? List.of("git", "stash", "push")
                : List.of("git", "stash", "push", "-m", message.trim());
        return gitExecutor.execute(path, cmd);
    }

    public CommandResult stashApply(String path, String index) {
        if (isBlank(path)) {
            return new CommandResult(false, "Repository local path is required.");
        }
        String stashIdx = isBlank(index) ? "stash@{0}" : index.trim();
        return gitExecutor.execute(path, List.of("git", "stash", "apply", stashIdx));
    }

    public CommandResult stashDrop(String path, String index) {
        if (isBlank(path)) {
            return new CommandResult(false, "Repository local path is required.");
        }
        String stashIdx = isBlank(index) ? "stash@{0}" : index.trim();
        return gitExecutor.execute(path, List.of("git", "stash", "drop", stashIdx));
    }

    public BranchListResponse getBranches(String path) {
        if (isBlank(path)) {
            return new BranchListResponse("", List.of());
        }

        CommandResult result = gitExecutor.execute(
                path,
                List.of("git", "branch", "--format=%(refname:short)|%(HEAD)")
        );

        List<String> branches = new ArrayList<>();
        String currentBranch = "";

        if (result.success() && !EMPTY_OUTPUT_SENTINEL.equals(result.output())) {
            for (String line : result.output().split("\\R")) {
                if (line.isBlank()) continue;
                String[] parts = line.split("\\|", 2);
                String name = parts[0].trim();
                if (!name.isEmpty()) {
                    branches.add(name);
                    if (parts.length == 2 && "*".equals(parts[1].trim())) {
                        currentBranch = name;
                    }
                }
            }
        }

        if (currentBranch.isEmpty()) {
            CommandResult headRes = gitExecutor.execute(path, List.of("git", "rev-parse", "--abbrev-ref", "HEAD"));
            if (headRes.success() && !EMPTY_OUTPUT_SENTINEL.equals(headRes.output())) {
                currentBranch = headRes.output().trim();
                if (!branches.contains(currentBranch) && !"HEAD".equals(currentBranch)) {
                    branches.add(currentBranch);
                }
            }
        }

        return new BranchListResponse(currentBranch, branches);
    }

    public CommandResult switchOrCreateBranch(String path, String name, boolean create) {
        if (isBlank(path)) {
            return new CommandResult(false, "Repository local path is required.");
        }
        if (isBlank(name)) {
            return new CommandResult(false, "Branch name is required.");
        }

        String branchName = name.trim();
        if (branchName.startsWith("-") || branchName.chars().anyMatch(Character::isWhitespace)) {
            return new CommandResult(false, "Invalid branch name: '" + branchName + "'");
        }

        List<String> command = create
                ? List.of("git", "checkout", "-b", branchName)
                : List.of("git", "checkout", branchName);

        return gitExecutor.execute(path, command);
    }

    public CommandResult revertCommit(String path, String hash) {
        if (isBlank(path)) {
            return new CommandResult(false, "Repository local path is required.");
        }
        if (isBlank(hash) || !COMMIT_HASH_PATTERN.matcher(hash.trim()).matches()) {
            return new CommandResult(false, "Valid commit hash is required.");
        }
        return gitExecutor.execute(path, List.of("git", "revert", "--no-edit", hash.trim()));
    }

    private Path resolveTargetDirectory(String localPath, String repoName) {
        if (!isBlank(localPath)) {
            return Path.of(localPath.trim());
        }
        String workspace = configService.getConfig().workspacePath();
        if (isBlank(workspace)) {
            throw new IllegalStateException("Workspace path is not configured. Open Settings or provide a Local Folder Path.");
        }
        return Path.of(workspace.trim(), repoName.trim());
    }

    private boolean isDirectoryEmptyIgnoringGit(Path dir) {
        try (Stream<Path> entries = Files.list(dir)) {
            return entries.noneMatch(p -> !".git".equals(p.getFileName().toString()));
        } catch (IOException ex) {
            return false;
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String combineOutputs(String first, String second) {
        boolean firstValid = !isBlank(first) && !EMPTY_OUTPUT_SENTINEL.equals(first);
        boolean secondValid = !isBlank(second) && !EMPTY_OUTPUT_SENTINEL.equals(second);
        if (firstValid && secondValid) {
            return first + "\n" + second;
        }
        if (secondValid) return second;
        if (firstValid) return first;
        return EMPTY_OUTPUT_SENTINEL;
    }
}
