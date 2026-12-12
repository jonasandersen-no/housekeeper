package no.jonasandersen.housekeeper.git;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import no.jonasandersen.housekeeper.HousekeeperProperties;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class GitRepositoryService {

  private static final Logger LOGGER = LoggerFactory.getLogger(GitRepositoryService.class);

  private final HousekeeperProperties.Git properties;

  public GitRepositoryService(HousekeeperProperties properties) {
    this.properties = properties.getGit();
  }

  public synchronized GitSyncResult sync() {
    Path workdir = properties.getWorkdir().toAbsolutePath().normalize();
    try {
      Path parent = workdir.getParent();
      if (parent != null) {
        Files.createDirectories(parent);
      }
      if (Files.exists(workdir.resolve(".git"))) {
        LOGGER.debug("Fetching configured branch {}", properties.getBranch());
        return fetchAndReset(workdir);
      }
      if (Files.exists(workdir)) {
        try (var files = Files.list(workdir)) {
          if (files.findAny().isPresent()) {
            throw new IllegalStateException("Git work directory exists but is not a repository: "
                + workdir);
          }
        }
      }
      LOGGER.info("Cloning configured Git branch {}", properties.getBranch());
      try (Git git = Git.cloneRepository()
          .setURI(properties.getUri())
          .setDirectory(workdir.toFile())
          .setBranch(properties.getBranch())
          .setCredentialsProvider(credentialsProvider())
          .call()) {
        String commit = git.getRepository().resolve("HEAD").name();
        LOGGER.info("Git clone complete; commit={}", commit);
        return new GitSyncResult(commit, true);
      }
    } catch (IOException | GitAPIException exception) {
      LOGGER.error("Git synchronization operation failed ({})",
          exception.getClass().getSimpleName());
      throw new IllegalStateException("Unable to synchronize Git repository", exception);
    }
  }

  private GitSyncResult fetchAndReset(Path workdir) throws IOException, GitAPIException {
    try (Repository repository = new FileRepositoryBuilder()
        .setGitDir(workdir.resolve(".git").toFile())
        .build();
        Git git = new Git(repository)) {
      ObjectId previous = repository.resolve("HEAD");
      String remoteBranch = "refs/remotes/origin/" + properties.getBranch();
      git.fetch()
          .setRemote("origin")
          .setRefSpecs("+refs/heads/" + properties.getBranch() + ":" + remoteBranch)
          .setCredentialsProvider(credentialsProvider())
          .call();
      ObjectId target = repository.resolve(remoteBranch);
      if (target == null) {
        throw new IllegalStateException("Git branch was not found: " + properties.getBranch());
      }
      boolean changed = previous == null || !previous.equals(target);
      git.reset()
          .setMode(org.eclipse.jgit.api.ResetCommand.ResetType.HARD)
          .setRef(remoteBranch)
          .call();
      LOGGER.info("Git fetch complete; commit={}, changed={}", target.name(), changed);
      return new GitSyncResult(target.name(), changed);
    }
  }

  private CredentialsProvider credentialsProvider() {
    String token = properties.getToken();
    if (token == null || token.isBlank()) {
      return CredentialsProvider.getDefault();
    }
    String username = properties.getUsername();
    return new UsernamePasswordCredentialsProvider(
        username == null || username.isBlank() ? "x-access-token" : username, token);
  }
}