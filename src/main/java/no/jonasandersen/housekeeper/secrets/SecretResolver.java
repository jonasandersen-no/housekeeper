package no.jonasandersen.housekeeper.secrets;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import no.jonasandersen.housekeeper.HousekeeperProperties;
import no.jonasandersen.housekeeper.stack.StackDefinition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Service
public class SecretResolver {

  private static final Logger LOGGER = LoggerFactory.getLogger(SecretResolver.class);
  private static final ParameterizedTypeReference<Map<String, Object>> RESPONSE_TYPE =
      new ParameterizedTypeReference<>() {};

  private final RestClient restClient;
  private final HousekeeperProperties properties;

  public SecretResolver(RestClient.Builder restClientBuilder, HousekeeperProperties properties) {
    this.restClient = restClientBuilder.build();
    this.properties = properties;
  }

  public Map<String, String> resolve(StackDefinition stack) {
    Map<String, String> values = new LinkedHashMap<>();
    RuntimeException configError = null;
    LOGGER.debug("Resolving configuration for {}/{} ({} variable reference(s))",
        stack.cluster(), stack.name(), stack.variables().size());
    if (!stack.variables().isEmpty() && properties.getConfigUri() != null
        && !properties.getConfigUri().isBlank()) {
      try {
        int previousValueCount = values.size();
        addConfigValues(values, fetchConfig(stack));
        LOGGER.debug("Loaded {} value(s) from Config Server for {}/{}",
            values.size() - previousValueCount, stack.cluster(), stack.name());
      } catch (RestClientException exception) {
        configError = exception;
        LOGGER.warn("Config Server unavailable for {}/{} ({})", stack.cluster(), stack.name(),
            exception.getClass().getSimpleName());
      }
    }
    int localValueCount = addLocalValues(values, stack);
    if (localValueCount > 0) {
      LOGGER.debug("Loaded {} overriding/local value(s) for {}/{}",
          localValueCount, stack.cluster(), stack.name());
    }
    Set<String> missing = stack.requiredVariables().stream()
        .filter(variable -> !values.containsKey(variable))
        .collect(java.util.stream.Collectors.toUnmodifiableSet());
    if (!missing.isEmpty()) {
      LOGGER.warn("Missing required configuration for {}/{}: {}", stack.cluster(), stack.name(),
          missing);
      String message = "Missing required variables for " + stack.cluster() + "/" + stack.name()
          + ": " + String.join(", ", missing);
      if (configError != null) {
        throw new SecretResolutionException(message + " (config server unavailable)", missing);
      }
      throw new SecretResolutionException(message, missing);
    }
    LOGGER.debug("Configuration resolved for {}/{} with {} value(s)", stack.cluster(),
        stack.name(), values.size());
    return Map.copyOf(values);
  }

  private Map<String, Object> fetchConfig(StackDefinition stack) {
    String baseUri = properties.getConfigUri().replaceAll("/+$", "");
    String application = properties.getStackAppPrefix() + stack.name();
    Map<String, Object> response = restClient.get()
        .uri(baseUri + "/{application}/{profile}", application, stack.cluster())
        .retrieve()
        .body(RESPONSE_TYPE);
    return response == null ? Map.of() : response;
  }

  private void addConfigValues(Map<String, String> values, Map<String, Object> response) {
    Object propertySourcesObject = response.get("propertySources");
    if (!(propertySourcesObject instanceof List<?> propertySources)) {
      return;
    }
    for (Object propertySourceObject : propertySources) {
      if (!(propertySourceObject instanceof Map<?, ?> propertySource)) {
        continue;
      }
      Object sourceObject = propertySource.get("source");
      if (!(sourceObject instanceof Map<?, ?> source)) {
        continue;
      }
      source.forEach((key, value) -> {
        if (key != null && value != null) {
          values.putIfAbsent(String.valueOf(key), String.valueOf(value));
        }
      });
    }
  }

  private int addLocalValues(Map<String, String> values, StackDefinition stack) {
    Path secretsRoot = properties.getSecretsDir().toAbsolutePath().normalize();
    Path envFile = secretsRoot.resolve(stack.cluster()).resolve(stack.name() + ".env").normalize();
    if (!envFile.startsWith(secretsRoot) || !Files.isRegularFile(envFile)) {
      return 0;
    }
    try {
      int loadedValues = 0;
      for (String line : Files.readAllLines(envFile)) {
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#")) {
          continue;
        }
        if (trimmed.startsWith("export ")) {
          trimmed = trimmed.substring("export ".length()).trim();
        }
        int separator = trimmed.indexOf('=');
        if (separator <= 0) {
          continue;
        }
        String key = trimmed.substring(0, separator).trim();
        String value = unquote(trimmed.substring(separator + 1).trim());
        if (!key.isEmpty()) {
          values.put(key, value);
          loadedValues++;
        }
      }
      return loadedValues;
    } catch (IOException exception) {
      throw new IllegalStateException("Unable to read local secret file " + envFile, exception);
    }
  }

  private String unquote(String value) {
    if (value.length() >= 2) {
      char first = value.charAt(0);
      char last = value.charAt(value.length() - 1);
      if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
        return value.substring(1, value.length() - 1);
      }
    }
    return value;
  }
}