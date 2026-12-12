package no.jonasandersen.housekeeper.docker;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import no.jonasandersen.housekeeper.HousekeeperProperties;
import no.jonasandersen.housekeeper.stack.StackDefinition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class DockerCli {

  private static final Logger LOGGER = LoggerFactory.getLogger(DockerCli.class);
  private static final int MAX_CAPTURED_OUTPUT_BYTES = 16 * 1024;
  private static final Pattern URL_USER_INFO =
      Pattern.compile("(?i)([a-z][a-z0-9+.-]*://)[^\\s/@]+@");

  private final HousekeeperProperties properties;
  private final String dockerExecutable;

  @Autowired
  public DockerCli(HousekeeperProperties properties) {
    this(properties, "docker");
  }

  DockerCli(HousekeeperProperties properties, String dockerExecutable) {
    this.properties = properties;
    this.dockerExecutable = dockerExecutable;
  }

  public void deploy(
      StackDefinition stack, Map<String, String> secrets, boolean pruneServices) {
    List<String> command = new ArrayList<>(List.of(
        dockerExecutable, "stack", "deploy", "--compose-file", stack.composeFile().toString()));
    if (pruneServices) {
      command.add("--prune");
    }
    command.addAll(List.of("--detach=true", "--resolve-image", "always", "--with-registry-auth",
        stack.stackName()));
    run(stack.cluster(), "deploy " + stack.stackName(), command, secrets);
  }

  public void remove(String cluster, String stackName) {
    run(cluster, "remove " + stackName,
        List.of(dockerExecutable, "stack", "rm", stackName), Map.of());
  }

  private void run(
      String clusterName, String operation, List<String> command, Map<String, String> secrets) {
    LOGGER.info("Running Docker {} for cluster {}", operation, clusterName);
    ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
    Map<String, String> inheritedEnvironment = System.getenv();
    Map<String, String> environment = builder.environment();
    environment.clear();
    copyIfPresent(inheritedEnvironment, environment, "PATH");
    copyIfPresent(inheritedEnvironment, environment, "HOME");
    copyIfPresent(inheritedEnvironment, environment, "DOCKER_CONFIG");
    copyIfPresent(inheritedEnvironment, environment, "DOCKER_TLS_VERIFY");
    copyIfPresent(inheritedEnvironment, environment, "DOCKER_CERT_PATH");
    copyIfPresent(inheritedEnvironment, environment, "HTTP_PROXY");
    copyIfPresent(inheritedEnvironment, environment, "HTTPS_PROXY");
    copyIfPresent(inheritedEnvironment, environment, "NO_PROXY");
    copyIfPresent(inheritedEnvironment, environment, "SSH_AUTH_SOCK");
    environment.putAll(secrets);
    HousekeeperProperties.Cluster cluster = properties.getClusters().get(clusterName);
    if (cluster != null && cluster.getDockerHost() != null && !cluster.getDockerHost().isBlank()) {
      environment.put("DOCKER_HOST", cluster.getDockerHost());
    } else {
      copyIfPresent(inheritedEnvironment, environment, "DOCKER_HOST");
    }
    try {
      Process process = builder.start();
      TailBuffer output = new TailBuffer();
      process.getInputStream().transferTo(output);
      int exitCode = process.waitFor();
      if (exitCode != 0) {
        String details = sanitizeOutput(output.toString(), secrets);
        if (details.isBlank()) {
          LOGGER.error("Docker {} failed for cluster {} with exit code {} and no output",
              operation, clusterName, exitCode);
          throw new IllegalStateException(
              "Docker command failed with exit code " + exitCode + " (no output captured)");
        }
        LOGGER.error("Docker {} failed for cluster {} with exit code {}. CLI output:\n{}",
            operation, clusterName, exitCode, details);
        throw new IllegalStateException(
            "Docker command failed with exit code " + exitCode + ":\n" + details);
      }
      LOGGER.info("Docker {} completed for cluster {}", operation, clusterName);
    } catch (IOException exception) {
      LOGGER.error("Unable to start Docker {} for cluster {} ({})", operation, clusterName,
          exception.getClass().getSimpleName());
      throw new IllegalStateException("Unable to execute Docker CLI", exception);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      LOGGER.error("Docker {} was interrupted for cluster {}", operation, clusterName);
      throw new IllegalStateException("Docker command was interrupted", exception);
    }
  }

  private void copyIfPresent(
      Map<String, String> source, Map<String, String> destination, String variable) {
    String value = source.get(variable);
    if (value != null) {
      destination.put(variable, value);
    }
  }

  private String sanitizeOutput(String output, Map<String, String> secrets) {
    List<String> secretValues = secrets.values().stream()
        .filter(value -> value != null && !value.isEmpty())
        .sorted(Comparator.comparingInt(String::length).reversed())
        .toList();
    String sanitized = output;
    for (String secret : secretValues) {
      sanitized = sanitized.replace(secret, "[REDACTED]");
    }
    return URL_USER_INFO.matcher(sanitized).replaceAll("$1[REDACTED]@");
  }

  private static class TailBuffer extends OutputStream {

    private final byte[] bytes = new byte[MAX_CAPTURED_OUTPUT_BYTES];
    private int start;
    private int size;
    private long totalWritten;

    @Override
    public void write(int value) {
      if (size == bytes.length) {
        start = (start + 1) % bytes.length;
        size--;
      }
      int end = (start + size) % bytes.length;
      bytes[end] = (byte) value;
      size++;
      totalWritten++;
    }

    @Override
    public void write(byte[] source, int offset, int length) {
      if (length == 0) {
        return;
      }
      totalWritten += length;
      if (length >= bytes.length) {
        System.arraycopy(source, offset + length - bytes.length, bytes, 0, bytes.length);
        start = 0;
        size = bytes.length;
        return;
      }

      int overflow = Math.max(0, size + length - bytes.length);
      start = (start + overflow) % bytes.length;
      size -= overflow;
      int end = (start + size) % bytes.length;
      int firstPartLength = Math.min(length, bytes.length - end);
      System.arraycopy(source, offset, bytes, end, firstPartLength);
      System.arraycopy(source, offset + firstPartLength, bytes, 0, length - firstPartLength);
      size += length;
    }

    @Override
    public String toString() {
      byte[] captured = new byte[size];
      int firstPartLength = Math.min(size, bytes.length - start);
      System.arraycopy(bytes, start, captured, 0, firstPartLength);
      System.arraycopy(bytes, 0, captured, firstPartLength, size - firstPartLength);

      int contentStart = 0;
      boolean truncated = totalWritten > size;
      if (truncated) {
        while (contentStart < captured.length && captured[contentStart] != '\n') {
          contentStart++;
        }
        if (contentStart == captured.length) {
          return "[Docker output truncated to the last " + MAX_CAPTURED_OUTPUT_BYTES
              + " bytes; no complete output lines retained]";
        }
        contentStart++;
      }

      String content = new String(captured, contentStart, captured.length - contentStart,
          StandardCharsets.UTF_8).strip();
      if (truncated) {
        return "[Docker output truncated to the last " + MAX_CAPTURED_OUTPUT_BYTES + " bytes]\n"
            + content;
      }
      return content;
    }
  }
}