package no.jonasandersen.housekeeper.deploy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import no.jonasandersen.housekeeper.HousekeeperProperties;
import no.jonasandersen.housekeeper.docker.DockerCli;
import no.jonasandersen.housekeeper.docker.SwarmStatusService;
import no.jonasandersen.housekeeper.git.GitRepositoryService;
import no.jonasandersen.housekeeper.git.GitSyncResult;
import no.jonasandersen.housekeeper.secrets.SecretResolutionException;
import no.jonasandersen.housekeeper.secrets.SecretResolver;
import no.jonasandersen.housekeeper.stack.StackDefinition;
import no.jonasandersen.housekeeper.stack.StackDiscovery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class DeploymentService {

  private static final Logger LOGGER = LoggerFactory.getLogger(DeploymentService.class);

  private final HousekeeperProperties properties;
  private final GitRepositoryService gitRepository;
  private final StackDiscovery discovery;
  private final SecretResolver secretResolver;
  private final DockerCli dockerCli;
  private final SwarmStatusService swarmStatus;
  private final Map<String, DeploymentResult> results = new ConcurrentHashMap<>();
  private final Map<String, String> deployedHashes = new ConcurrentHashMap<>();
  private String lastCommit;
  private String lastDeploymentCommit;
  private Instant lastSync;
  private String lastError;
  private boolean repositoryChanged;

  public DeploymentService(
      HousekeeperProperties properties,
      GitRepositoryService gitRepository,
      StackDiscovery discovery,
      SecretResolver secretResolver,
      DockerCli dockerCli,
      SwarmStatusService swarmStatus) {
    this.properties = properties;
    this.gitRepository = gitRepository;
    this.discovery = discovery;
    this.secretResolver = secretResolver;
    this.dockerCli = dockerCli;
    this.swarmStatus = swarmStatus;
  }

  public synchronized StatusSnapshot sync() {
    return synchronize(false);
  }

  public synchronized StatusSnapshot refreshImages() {
    return synchronize(true);
  }

  public synchronized StatusSnapshot deployStack(String cluster, String stackName) {
    LOGGER.info("Starting manual deployment for {}/{}", cluster, stackName);
    try {
      GitSyncResult syncResult = gitRepository.sync();
      lastCommit = syncResult.commit();
      lastSync = Instant.now();
      repositoryChanged = syncResult.changed();
      lastError = null;
      StackDefinition stack = discovery.discover(
              properties.getGit().getWorkdir().toAbsolutePath().normalize(), properties)
          .stream()
          .filter(candidate -> candidate.cluster().equals(cluster)
              && candidate.name().equals(stackName))
          .findFirst()
          .orElseThrow(() -> new UnknownStackException(cluster, stackName));
      Map<String, String> secrets = secretResolver.resolve(stack);
      deploy(stack, secrets, lastCommit, true);
      return snapshot(syncResult.changed());
    } catch (SecretResolutionException exception) {
      lastError = null;
      LOGGER.warn("Manual deployment skipped for {}/{}; missing required variables: {}",
          cluster, stackName, exception.getMissingVariables());
      String stackNameWithCluster = cluster + "_" + stackName;
      results.put(key(cluster, stackName), new DeploymentResult(cluster, stackName,
          stackNameWithCluster, "FAILED", exception.getMessage(), Instant.now(), lastCommit,
          exception.getMissingVariables()));
      return snapshot(repositoryChanged);
    } catch (RuntimeException exception) {
      if (exception instanceof UnknownStackException) {
        throw exception;
      }
      LOGGER.error("Manual deployment failed for {}/{} ({})", cluster, stackName,
          exception.getClass().getSimpleName());
      lastSync = Instant.now();
      lastError = "Manual stack deployment failed";
      return snapshot(false);
    }
  }

  public synchronized StatusSnapshot status() {
    return snapshot(repositoryChanged);
  }

  private StatusSnapshot synchronize(boolean force) {
    LOGGER.info("Starting {}", force ? "image refresh" : "repository sync");
    GitSyncResult gitResult;
    try {
      gitResult = gitRepository.sync();
    } catch (RuntimeException exception) {
      LOGGER.error("Git synchronization failed ({})", exception.getClass().getSimpleName(),
          exception);
      lastSync = Instant.now();
      repositoryChanged = false;
      lastError = "Git synchronization failed";
      return snapshot(false);
    }
    final boolean newCommit = lastDeploymentCommit == null
        || !lastDeploymentCommit.equals(gitResult.commit());
    lastCommit = gitResult.commit();
    lastSync = Instant.now();
    repositoryChanged = gitResult.changed();
    LOGGER.info("Git synchronization complete; commit={}, changed={}", gitResult.commit(),
        gitResult.changed());
    final boolean deployAll = force || gitResult.changed() || newCommit;
    lastError = null;
    List<StackDefinition> stacks;
    try {
      stacks = discovery.discover(
          properties.getGit().getWorkdir().toAbsolutePath().normalize(), properties);
    } catch (RuntimeException exception) {
      LOGGER.error("Compose stack discovery failed ({})", exception.getClass().getSimpleName(),
          exception);
      lastError = "Unable to discover Compose stacks";
      return snapshot(gitResult.changed());
    }
    LOGGER.info("Discovered {} stack(s)", stacks.size());
    Set<String> desiredStackNames = stacks.stream()
        .map(StackDefinition::stackName)
        .collect(java.util.stream.Collectors.toUnmodifiableSet());
    for (StackDefinition stack : stacks) {
      try {
        Map<String, String> secrets = secretResolver.resolve(stack);
        String hash = fingerprint(stack, secrets);
        if (deployAll || !hash.equals(deployedHashes.get(key(stack)))) {
          deploy(stack, secrets, gitResult.commit(), properties.getClusters().get(stack.cluster())
              .isRemoveOrphans());
        } else {
          LOGGER.info("Stack is unchanged: {}/{}", stack.cluster(), stack.name());
          results.put(key(stack), new DeploymentResult(stack.cluster(), stack.name(),
              stack.stackName(), "UNCHANGED", "No Compose or secret changes detected",
              Instant.now(), gitResult.commit(), Set.of()));
        }
      } catch (SecretResolutionException exception) {
        LOGGER.warn("Stack deployment skipped for {}/{}; missing required variables: {}",
            stack.cluster(), stack.name(), exception.getMissingVariables());
        results.put(key(stack), new DeploymentResult(stack.cluster(), stack.name(),
            stack.stackName(), "FAILED", exception.getMessage(), Instant.now(), gitResult.commit(),
            exception.getMissingVariables()));
      } catch (RuntimeException exception) {
        LOGGER.error("Stack deployment failed for {}/{} ({})", stack.cluster(), stack.name(),
            exception.getClass().getSimpleName());
        LOGGER.error("Exception: ", exception);
        results.put(key(stack), new DeploymentResult(stack.cluster(), stack.name(),
            stack.stackName(), "FAILED", "Docker deployment failed", Instant.now(),
            gitResult.commit(), Set.of()));
      }
    }
    removeOrphanedStacks(stacks, desiredStackNames, gitResult.commit());
    lastDeploymentCommit = gitResult.commit();
    return snapshot(gitResult.changed());
  }

  private void deploy(
      StackDefinition stack, Map<String, String> secrets, String commit, boolean pruneServices) {
    try {
      LOGGER.info("Deploying stack {}/{} as {}", stack.cluster(), stack.name(), stack.stackName());
      dockerCli.deploy(stack, secrets, pruneServices);
      deployedHashes.put(key(stack), fingerprint(stack, secrets));
      results.put(key(stack), new DeploymentResult(stack.cluster(), stack.name(), stack.stackName(),
          "DEPLOYED", "Stack deployed", Instant.now(), commit, Set.of()));
      LOGGER.info("Deployed stack {}/{}", stack.cluster(), stack.name());
    } catch (SecretResolutionException exception) {
      LOGGER.warn("Stack deployment skipped for {}/{}; missing required variables: {}",
          stack.cluster(), stack.name(), exception.getMissingVariables(), exception);
      results.put(key(stack), new DeploymentResult(stack.cluster(), stack.name(), stack.stackName(),
          "FAILED", exception.getMessage(), Instant.now(), commit,
          exception.getMissingVariables()));
    } catch (RuntimeException exception) {
      LOGGER.error("Stack deployment failed for {}/{} ({})", stack.cluster(), stack.name(),
          exception.getClass().getSimpleName());
      LOGGER.error("Exception: ", exception);
      results.put(key(stack), new DeploymentResult(stack.cluster(), stack.name(), stack.stackName(),
          "FAILED", "Docker deployment failed", Instant.now(), commit, Set.of()));
    }
  }

  private void removeOrphanedStacks(
      List<StackDefinition> stacks, Set<String> desiredStackNames, String commit) {
    properties.getClusters().forEach((clusterName, cluster) -> {
      if (!cluster.isEnabled() || !cluster.isRemoveOrphans()) {
        return;
      }
      Path repository = properties.getGit().getWorkdir().toAbsolutePath().normalize();
      String clusterPath = cluster.getPath() == null || cluster.getPath().isBlank()
          ? clusterName : cluster.getPath();
      Path clusterDirectory = repository.resolve(clusterPath).normalize();
      if (!clusterDirectory.startsWith(repository) || !Files.isDirectory(clusterDirectory)) {
        return;
      }
      try {
        for (String deployedName : swarmStatus.listStackNames(clusterName)) {
          if (deployedName.startsWith(clusterName + "_")
              && !desiredStackNames.contains(deployedName)) {
            LOGGER.info("Removing orphaned stack {} from cluster {}", deployedName, clusterName);
            dockerCli.remove(clusterName, deployedName);
            String stack = deployedName.substring((clusterName + "_").length());
            results.put(key(clusterName, stack), new DeploymentResult(clusterName, stack,
                deployedName, "REMOVED", "Orphaned stack removed", Instant.now(), commit,
                Set.of()));
          }
        }
      } catch (RuntimeException exception) {
        LOGGER.error("Orphan stack cleanup failed for cluster {} ({})", clusterName,
            exception.getClass().getSimpleName());
        lastError = "Orphan stack cleanup failed for cluster " + clusterName;
      }
    });
  }

  private String fingerprint(StackDefinition stack, Map<String, String> secrets) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      digest.update(Files.readAllBytes(stack.composeFile()));
      secrets.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
        digest.update((byte) 0);
        digest.update(entry.getKey().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        digest.update((byte) '=');
        digest.update(entry.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
      });
      return HexFormat.of().formatHex(digest.digest());
    } catch (IOException | NoSuchAlgorithmException exception) {
      throw new IllegalStateException("Unable to fingerprint stack " + stack.name(), exception);
    }
  }

  private StatusSnapshot snapshot(boolean changed) {
    List<DeploymentResult> deployments = new ArrayList<>(results.values());
    deployments.sort(Comparator.comparing(DeploymentResult::cluster)
        .thenComparing(DeploymentResult::stack));
    return new StatusSnapshot(lastCommit, lastSync, changed, lastError, List.copyOf(deployments));
  }

  private String key(StackDefinition stack) {
    return key(stack.cluster(), stack.name());
  }

  private String key(String cluster, String stack) {
    return cluster + "/" + stack;
  }

  public record StatusSnapshot(
      String commit,
      Instant lastSync,
      boolean repositoryChanged,
      String lastError,
      List<DeploymentResult> deployments) {
  }

  public static class UnknownStackException extends RuntimeException {

    public UnknownStackException(String cluster, String stack) {
      super("Unknown stack " + cluster + "/" + stack);
    }
  }

}