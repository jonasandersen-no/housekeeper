package no.jonasandersen.housekeeper.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import no.jonasandersen.housekeeper.HousekeeperProperties;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.transport.URIish;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitRepositoryServiceTest {

  @TempDir
  Path temporaryDirectory;

  @Test
  void clonesFetchesAndHardResetsToTheConfiguredRemoteBranch() throws Exception {
    Path sourceDirectory = temporaryDirectory.resolve("source");
    Path bareDirectory = temporaryDirectory.resolve("origin.git");
    Path workDirectory = temporaryDirectory.resolve("checkout");
    Files.createDirectories(sourceDirectory);
    try (Git source = Git.init().setDirectory(sourceDirectory.toFile())
        .setInitialBranch("main").call();
        Git ignored = Git.init().setBare(true).setDirectory(bareDirectory.toFile())
            .setInitialBranch("main").call()) {
      Path composeFile = sourceDirectory.resolve("prod/api/compose.yaml");
      Files.createDirectories(composeFile.getParent());
      Files.writeString(composeFile, "services: {}\n");
      source.add().addFilepattern(".").call();
      source.commit().setMessage("initial").setAuthor("Test", "test@example.com")
          .setCommitter("Test", "test@example.com").call();
      source.remoteAdd().setName("origin").setUri(new URIish(bareDirectory.toUri().toString()))
          .call();
      source.push().setRemote("origin").setPushAll().call();

      HousekeeperProperties properties = new HousekeeperProperties();
      properties.getGit().setUri(bareDirectory.toUri().toString());
      properties.getGit().setBranch("main");
      properties.getGit().setWorkdir(workDirectory);
      GitRepositoryService service = new GitRepositoryService(properties);

      GitSyncResult clone = service.sync();
      assertTrue(clone.changed());
      assertEquals("services: {}\n",
          Files.readString(workDirectory.resolve("prod/api/compose.yaml")));
      Files.writeString(workDirectory.resolve("prod/api/compose.yaml"), "local tracked change");
      assertFalse(service.sync().changed());
      assertEquals("services: {}\n",
          Files.readString(workDirectory.resolve("prod/api/compose.yaml")));

      Files.writeString(composeFile, "services:\n  web:\n    image: example:latest\n");
      source.add().addFilepattern(".").call();
      source.commit().setMessage("update").setAuthor("Test", "test@example.com")
          .setCommitter("Test", "test@example.com").call();
      source.push().setRemote("origin").setPushAll().call();
      Files.writeString(workDirectory.resolve("untracked.txt"), "local change");
      Files.writeString(workDirectory.resolve("prod/api/compose.yaml"), "local tracked change");

      GitSyncResult update = service.sync();

      assertTrue(update.changed());
      assertEquals("services:\n  web:\n    image: example:latest\n",
          Files.readString(workDirectory.resolve("prod/api/compose.yaml")));
      assertTrue(Files.exists(workDirectory.resolve("untracked.txt")));
    }
  }
}