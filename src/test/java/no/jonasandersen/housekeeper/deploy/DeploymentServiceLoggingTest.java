package no.jonasandersen.housekeeper.deploy;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import no.jonasandersen.housekeeper.HousekeeperProperties;
import no.jonasandersen.housekeeper.docker.DockerCli;
import no.jonasandersen.housekeeper.docker.SwarmStatusService;
import no.jonasandersen.housekeeper.git.GitRepositoryService;
import no.jonasandersen.housekeeper.git.GitSyncResult;
import no.jonasandersen.housekeeper.secrets.SecretResolver;
import no.jonasandersen.housekeeper.stack.StackDefinition;
import no.jonasandersen.housekeeper.stack.StackDiscovery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

class DeploymentServiceLoggingTest {

  private static final String SECRET_VALUE = "do-not-log-this-secret";

  @TempDir
  Path temporaryDirectory;

  @Test
  void logsDeployAndUnchangedOutcomesWithoutSecretValues() throws IOException {
    Fixture fixture = fixture();
    Logger logger = (Logger) LoggerFactory.getLogger(DeploymentService.class);
    ListAppender<ILoggingEvent> appender = appender(logger);
    try {
      fixture.service().sync();
      fixture.service().sync();

      List<String> messages = messages(appender);
      assertTrue(messages.stream().anyMatch(message -> message.contains("Deployed stack prod/api")));
      assertTrue(messages.stream().anyMatch(message -> message.contains("Stack is unchanged")));
      assertFalse(String.join(" ", messages).contains(SECRET_VALUE));
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  @Test
  void logsFailureTypeWithoutExceptionDetails() throws IOException {
    Fixture fixture = fixture();
    doThrow(new IllegalStateException("sensitive failure detail"))
        .when(fixture.dockerCli()).deploy(fixture.stack(), fixture.secrets(), false);
    Logger logger = (Logger) LoggerFactory.getLogger(DeploymentService.class);
    ListAppender<ILoggingEvent> appender = appender(logger);
    try {
      fixture.service().sync();

      List<String> messages = messages(appender);
      assertTrue(messages.stream().anyMatch(message -> message.contains("IllegalStateException")));
      assertFalse(String.join(" ", messages).contains("sensitive failure detail"));
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  private Fixture fixture() throws IOException {
    HousekeeperProperties properties = new HousekeeperProperties();
    properties.getGit().setWorkdir(temporaryDirectory);
    HousekeeperProperties.Cluster cluster = new HousekeeperProperties.Cluster();
    cluster.setPath("prod");
    cluster.setRemoveOrphans(false);
    properties.getClusters().put("prod", cluster);

    Path composeFile = temporaryDirectory.resolve("prod/api/compose.yaml");
    Files.createDirectories(composeFile.getParent());
    Files.writeString(composeFile, "services: {}\n");
    StackDefinition stack = new StackDefinition("prod", "api", "prod_api", composeFile,
        Set.of("PASSWORD"), Set.of("PASSWORD"));
    Map<String, String> secrets = Map.of("PASSWORD", SECRET_VALUE);

    GitRepositoryService gitRepository = mock(GitRepositoryService.class);
    when(gitRepository.sync()).thenReturn(new GitSyncResult("test-commit", true),
        new GitSyncResult("test-commit", false));
    StackDiscovery discovery = mock(StackDiscovery.class);
    when(discovery.discover(temporaryDirectory, properties)).thenReturn(List.of(stack));
    SecretResolver secretResolver = mock(SecretResolver.class);
    when(secretResolver.resolve(stack)).thenReturn(secrets);
    DockerCli dockerCli = mock(DockerCli.class);
    DeploymentService service = new DeploymentService(properties, gitRepository, discovery,
        secretResolver, dockerCli, mock(SwarmStatusService.class));
    return new Fixture(service, dockerCli, stack, secrets);
  }

  private ListAppender<ILoggingEvent> appender(Logger logger) {
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    return appender;
  }

  private List<String> messages(ListAppender<ILoggingEvent> appender) {
    return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
  }

  private record Fixture(
      DeploymentService service,
      DockerCli dockerCli,
      StackDefinition stack,
      Map<String, String> secrets) {
  }
}