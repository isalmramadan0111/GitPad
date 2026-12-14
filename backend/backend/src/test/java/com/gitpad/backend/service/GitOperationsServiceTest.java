package com.gitpad.backend.service;

import com.gitpad.backend.dto.AppConfig;
import com.gitpad.backend.dto.BranchListResponse;
import com.gitpad.backend.dto.CommandResult;
import com.gitpad.backend.dto.CommitInfo;
import com.gitpad.backend.dto.RepoInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GitOperationsServiceTest {

    @Mock
    private ConfigService configService;

    @Mock
    private GitCommandExecutor gitExecutor;

    private GitOperationsService service;

    @BeforeEach
    void setUp() {
        service = new GitOperationsService(configService, gitExecutor);
    }

    @Test
    void getCommitsParsesPipeDelimitedLogLines() {
        when(gitExecutor.execute(
                "C:\\projects\\demo",
                List.of("git", "log", "-n", "30", "--pretty=format:%h|%an|%ar|%s")
        )).thenReturn(new CommandResult(true,
                "a1b2c3d|Islam|2 mins ago|feat: add control deck|with pipe\n" +
                "e4f5g6h|Islam|1 hour ago|ui: polish dark theme"));

        List<CommitInfo> commits = service.getCommits("C:\\projects\\demo");

        assertEquals(2, commits.size());
        assertEquals("a1b2c3d", commits.get(0).hash());
        assertEquals("Islam", commits.get(0).author());
        assertEquals("2 mins ago", commits.get(0).relativeTime());
        assertEquals("feat: add control deck|with pipe", commits.get(0).message());
    }

    @Test
    void getBranchesIdentifiesCurrentBranch() {
        when(gitExecutor.execute(
                "C:\\projects\\demo",
                List.of("git", "branch", "--format=%(refname:short)|%(HEAD)")
        )).thenReturn(new CommandResult(true, "main|*\nfeat/ui| \nfix/api| "));

        BranchListResponse response = service.getBranches("C:\\projects\\demo");

        assertEquals("main", response.currentBranch());
        assertEquals(List.of("main", "feat/ui", "fix/api"), response.branches());
    }

    @Test
    void switchOrCreateBranchRejectsInvalidNames() {
        CommandResult result = service.switchOrCreateBranch("C:\\projects\\demo", "--force", true);

        assertFalse(result.success());
        verifyNoInteractions(gitExecutor);
    }

    @Test
    void revertCommitValidatesHashAndRunsNoEdit() {
        CommandResult bad = service.revertCommit("C:\\projects\\demo", "not-a-hash!");
        assertFalse(bad.success());

        when(gitExecutor.execute("C:\\projects\\demo", List.of("git", "revert", "--no-edit", "a1b2c3d")))
                .thenReturn(new CommandResult(true, "Revert succeeded"));

        CommandResult ok = service.revertCommit("C:\\projects\\demo", "a1b2c3d");
        assertTrue(ok.success());
    }

    @Test
    void cloneRepoRequiresConfiguredWorkspace() {
        when(configService.getConfig()).thenReturn(new AppConfig("tok", ""));

        CommandResult res = service.cloneRepo("https://github.com/user/repo.git");

        assertFalse(res.success());
        assertTrue(res.output().contains("Workspace path"));
    }

    @Test
    void initializeAndPushNewRepoCreatesReadmeWhenFolderEmpty(@TempDir Path tempWorkspace) {
        when(configService.getConfig()).thenReturn(new AppConfig("ghp_test", tempWorkspace.toString()));
        Path expectedRepoDir = tempWorkspace.resolve("new-app");
        String dir = expectedRepoDir.toAbsolutePath().toString();

        when(gitExecutor.execute(dir, List.of("git", "init")))
                .thenReturn(new CommandResult(true, "Initialized"));
        when(gitExecutor.execute(dir, List.of("git", "branch", "-M", "main")))
                .thenReturn(new CommandResult(true, "Renamed"));
        when(gitExecutor.execute(dir, List.of("git", "add", "-A")))
                .thenReturn(new CommandResult(true, "Added"));
        when(gitExecutor.execute(dir, List.of("git", "config", "user.name")))
                .thenReturn(new CommandResult(true, "u"));
        when(gitExecutor.execute(dir, List.of("git", "config", "user.email")))
                .thenReturn(new CommandResult(true, "u@users.noreply.github.com"));
        when(gitExecutor.execute(dir, List.of("git", "rev-parse", "--verify", "HEAD")))
                .thenReturn(new CommandResult(false, "no head"));
        when(gitExecutor.execute(dir, List.of("git", "diff", "--cached", "--quiet")))
                .thenReturn(new CommandResult(false, "changes"));
        when(gitExecutor.execute(dir, List.of("git", "commit", "-m", "Initial commit")))
                .thenReturn(new CommandResult(true, "Committed"));
        when(gitExecutor.execute(dir, List.of("git", "remote", "get-url", "origin")))
                .thenReturn(new CommandResult(false, "no origin"));
        when(gitExecutor.execute(dir, List.of("git", "remote", "add", "origin", "https://github.com/u/new-app.git")))
                .thenReturn(new CommandResult(true, "Remote added"));
        when(gitExecutor.executeAuthenticated(dir, List.of("git", "push", "-u", "origin", "main"), "ghp_test"))
                .thenReturn(new CommandResult(true, "Pushed"));

        RepoInfo info = service.initializeAndPushNewRepo(
                "",
                "new-app",
                "My demo repo",
                "u/new-app",
                "https://github.com/u/new-app.git",
                "https://github.com/u/new-app"
        );

        assertTrue(Files.exists(expectedRepoDir.resolve("README.md")));
        assertEquals("new-app", info.name());
        assertTrue(info.isLocal());
        assertEquals("main", info.currentBranch());
    }
}
