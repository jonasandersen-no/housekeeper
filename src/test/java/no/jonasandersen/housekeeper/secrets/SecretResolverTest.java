package no.jonasandersen.housekeeper.secrets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import no.jonasandersen.housekeeper.HousekeeperProperties;
import no.jonasandersen.housekeeper.stack.StackDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class SecretResolverTest {

  @TempDir
  Path temporaryDirectory;

  @Test
  void localEnvOverridesConfigServerAndFirstPropertySourceWins() throws IOException {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo("http://config.test/stack-api/prod"))
        .andRespond(withSuccess("""
            {"propertySources":[
              {"name":"first","source":{"DB_USER":"remote-user","DB_PASS":"remote-pass"}},
              {"name":"second","source":{"DB_USER":"second-user","OTHER":"value"}}
            ]}
            """, MediaType.APPLICATION_JSON));
    HousekeeperProperties properties = properties();
    Path envFile = temporaryDirectory.resolve("prod/api.env");
    Files.createDirectories(envFile.getParent());
    Files.writeString(envFile, "DB_USER=local-user\nLOCAL_ONLY='from-file'\n");

    Map<String, String> secrets = new SecretResolver(builder, properties).resolve(stack());

    assertEquals("local-user", secrets.get("DB_USER"));
    assertEquals("remote-pass", secrets.get("DB_PASS"));
    assertEquals("value", secrets.get("OTHER"));
    assertEquals("from-file", secrets.get("LOCAL_ONLY"));
    server.verify();
  }

  @Test
  void missingRequiredValuesAreReportedWhenConfigServerIsUnavailable() throws IOException {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo("http://config.test/stack-api/prod"))
        .andRespond(withServerError());
    HousekeeperProperties properties = properties();
    Path envFile = temporaryDirectory.resolve("prod/api.env");
    Files.createDirectories(envFile.getParent());
    Files.writeString(envFile, "DB_USER=local-user\n");
    StackDefinition stack = new StackDefinition(
        "prod", "api", "prod_api", Path.of("compose.yaml"),
        Set.of("DB_USER", "DB_PASS"), Set.of("DB_USER", "DB_PASS"));

    SecretResolutionException exception = assertThrows(SecretResolutionException.class,
        () -> new SecretResolver(builder, properties).resolve(stack));

    assertEquals(Set.of("DB_PASS"), exception.getMissingVariables());
    server.verify();
  }

  @Test
  void debugLogsSecretSourcesWithoutLoggingValues() throws IOException {
    HousekeeperProperties properties = properties();
    properties.setConfigUri("");
    Path envFile = temporaryDirectory.resolve("prod/api.env");
    Files.createDirectories(envFile.getParent());
    Files.writeString(envFile, "PASSWORD=highly-sensitive-value\n");
    StackDefinition stack = new StackDefinition("prod", "api", "prod_api",
        Path.of("compose.yaml"), Set.of("PASSWORD"), Set.of("PASSWORD"));
    Logger logger = (Logger) LoggerFactory.getLogger(SecretResolver.class);
    Level previousLevel = logger.getLevel();
    logger.setLevel(Level.DEBUG);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      Map<String, String> secrets = new SecretResolver(RestClient.builder(), properties)
          .resolve(stack);

      assertEquals("highly-sensitive-value", secrets.get("PASSWORD"));
      String messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage)
          .collect(java.util.stream.Collectors.joining(" "));
      assertTrue(messages.contains("Loaded 1 overriding/local value(s)"));
      assertFalse(messages.contains("highly-sensitive-value"));
    } finally {
      logger.detachAppender(appender);
      appender.stop();
      logger.setLevel(previousLevel);
    }
  }

  private HousekeeperProperties properties() {
    HousekeeperProperties properties = new HousekeeperProperties();
    properties.setConfigUri("http://config.test");
    properties.setSecretsDir(temporaryDirectory);
    return properties;
  }

  private StackDefinition stack() {
    return new StackDefinition("prod", "api", "prod_api", Path.of("compose.yaml"),
        Set.of("DB_USER", "DB_PASS"), Set.of("DB_USER", "DB_PASS"));
  }
}