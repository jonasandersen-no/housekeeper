package no.jonasandersen.housekeeper.stack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import no.jonasandersen.housekeeper.HousekeeperProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class StackDiscovery {

  private static final Logger LOGGER = LoggerFactory.getLogger(StackDiscovery.class);
  private static final Pattern VARIABLE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

  public List<StackDefinition> discover(Path repository, HousekeeperProperties properties) {
    List<StackDefinition> stacks = new ArrayList<>();
    properties.getClusters().entrySet().stream()
        .filter(entry -> entry.getValue().isEnabled())
        .sorted(java.util.Map.Entry.comparingByKey())
        .forEach(entry -> stacks.addAll(discover(repository, entry.getKey(), entry.getValue())));
    return List.copyOf(stacks);
  }

  public List<StackDefinition> discover(
      Path repository, String clusterName, HousekeeperProperties.Cluster cluster) {
    if (!cluster.isEnabled()) {
      LOGGER.debug("Skipping disabled cluster {} during stack discovery", clusterName);
      return List.of();
    }
    String clusterPath = cluster.getPath() == null || cluster.getPath().isBlank()
        ? clusterName : cluster.getPath();
    Path clusterDirectory = repository.resolve(clusterPath).normalize();
    if (!clusterDirectory.startsWith(repository.normalize())
        || !Files.isDirectory(clusterDirectory)) {
      LOGGER.debug("No repository directory available for cluster {}", clusterName);
      return List.of();
    }
    try (var directories = Files.list(clusterDirectory)) {
      List<StackDefinition> stacks = directories.filter(Files::isDirectory)
          .sorted(Comparator.comparing(path -> path.getFileName().toString()))
          .map(directory -> findComposeFile(directory)
              .map(compose -> definition(clusterName, directory.getFileName().toString(), compose))
              .orElse(null))
          .filter(java.util.Objects::nonNull)
          .toList();
      LOGGER.info("Found {} stack(s) for cluster {}: {}", stacks.size(), clusterName,
          stacks.stream().map(StackDefinition::name).toList());
      return stacks;
    } catch (IOException exception) {
      LOGGER.error("Unable to scan repository directory for cluster {} ({})", clusterName,
          exception.getClass().getSimpleName());
      throw new IllegalStateException("Unable to scan cluster directory " + clusterDirectory,
          exception);
    }
  }

  public Set<String> extractVariables(String compose) {
    return extract(compose).variables();
  }

  private StackDefinition definition(String cluster, String name, Path composeFile) {
    try {
      VariableReferences references = extract(Files.readString(composeFile));
      return new StackDefinition(cluster, name, cluster + "_" + name, composeFile,
          references.variables(), references.requiredVariables());
    } catch (IOException exception) {
      throw new IllegalStateException("Unable to read Compose file " + composeFile, exception);
    }
  }

  private java.util.Optional<Path> findComposeFile(Path directory) {
    return List.of("compose.yaml", "compose.yml", "docker-compose.yaml", "docker-compose.yml")
        .stream().map(directory::resolve).filter(Files::isRegularFile).findFirst();
  }

  private VariableReferences extract(String compose) {
    Set<String> variables = new LinkedHashSet<>();
    Set<String> required = new LinkedHashSet<>();
    for (int index = 0; index < compose.length(); index++) {
      if (compose.charAt(index) != '$' || index + 1 >= compose.length()) {
        continue;
      }
      if (compose.charAt(index + 1) == '$') {
        index++;
        continue;
      }
      int start;
      int end;
      boolean braced = compose.charAt(index + 1) == '{';
      if (braced) {
        start = index + 2;
        end = compose.indexOf('}', start);
        if (end < 0) {
          continue;
        }
      } else {
        start = index + 1;
        end = start;
        while (end < compose.length()
            && (Character.isLetterOrDigit(compose.charAt(end)) || compose.charAt(end) == '_')) {
          end++;
        }
      }
      Matcher matcher = VARIABLE_NAME.matcher(compose.substring(start,
          braced ? variableSpecEnd(compose, start, end) : end));
      if (matcher.matches()) {
        String variable = matcher.group();
        variables.add(variable);
        if (!braced || isRequired(compose, start, end)) {
          required.add(variable);
        }
      }
      if (braced) {
        index = end;
      } else if (end > start) {
        index = end - 1;
      }
    }
    return new VariableReferences(Set.copyOf(variables), Set.copyOf(required));
  }

  private int variableSpecEnd(String text, int start, int end) {
    for (int index = start; index < end; index++) {
      if (text.charAt(index) == ':' || text.charAt(index) == '?' || text.charAt(index) == '+') {
        return index;
      }
      if (text.charAt(index) == '-') {
        return index;
      }
    }
    return end;
  }

  private boolean isRequired(String text, int start, int end) {
    int variableEnd = variableSpecEnd(text, start, end);
    if (variableEnd == end) {
      return true;
    }
    String operator = text.substring(variableEnd, end);
    return operator.startsWith("?") || operator.startsWith(":?");
  }

  private record VariableReferences(Set<String> variables, Set<String> requiredVariables) {
  }
}