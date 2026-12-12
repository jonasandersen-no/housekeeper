package no.jonasandersen.housekeeper.docker;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

class DockerCliTest {

  private static final String SECRET_VALUE = "do-not-print-this-value";

  @TempDir
  Path temporaryDirectory;

  @Test
  void reportsSanitizedCliOutputOnFailure() throws IOException {
    DockerCli dockerCli = dockerCli("printf '%s\\n' 'invalid compose configuration'\n"
        + "printf 'password=%s\\n' \"$PASSWORD\" >&2\n"
        + "printf '%s\\n' 'request failed: https://user:password@registry.example'\n"
        + "exit 1\n");

    IllegalStateException exception = assertThrows(IllegalStateException.class,
        () -> dockerCli.deploy(stack(), Map.of("PASSWORD", SECRET_VALUE), false));

    assertTrue(exception.getMessage().contains("exit code 1"));
    assertTrue(exception.getMessage().contains("invalid compose configuration"));
    assertTrue(exception.getMessage().contains("password=[REDACTED]"));
    assertTrue(exception.getMessage().contains("https://[REDACTED]@registry.example"));
    assertFalse(exception.getMessage().contains(SECRET_VALUE));
  }

  @Test
  void boundsOutputAndStartsAtACompleteLine() throws IOException {
    String longLine = "x".repeat(20_000);
    DockerCli dockerCli = dockerCli("printf '%s\\n' '" + longLine + "'\n"
        + "printf '%s\\n' 'final diagnostic line' >&2\n"
        + "exit 1\n");

    IllegalStateException exception = assertThrows(IllegalStateException.class,
        () -> dockerCli.deploy(stack(), Map.of(), false));

    assertTrue(exception.getMessage().contains("Docker output truncated"));
    assertTrue(exception.getMessage().contains("final diagnostic line"));
    assertFalse(exception.getMessage().contains("x".repeat(100)));
  }

  @Test
  void reportsWhenFailureHasNoOutput() throws IOException {
    DockerCli dockerCli = dockerCli("exit 1\n");

    IllegalStateException exception = assertThrows(IllegalStateException.class,
        () -> dockerCli.deploy(stack(), Map.of(), false));

    assertTrue(exception.getMessage().contains("no output captured"));
  }

  @Test
  void includesRemovalDiagnosticsInLogsAndException() throws IOException {
    DockerCli dockerCli = dockerCli("printf '%s\\n' 'stack removal rejected' >&2\n"
        + "exit 1\n");
    Logger logger = (Logger) LoggerFactory.getLogger(DockerCli.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      IllegalStateException exception = assertThrows(IllegalStateException.class,
          () -> dockerCli.remove("prod", "prod_example"));

      assertTrue(exception.getMessage().contains("stack removal rejected"));
      assertTrue(appender.list.stream().map(ILoggingEvent::getFormattedMessage)
          .anyMatch(message -> message.contains("stack removal rejected")));
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  @Test
  void doesNotLogSuccessfulCliOutput() throws IOException {
    DockerCli dockerCli = dockerCli("printf '%s\\n' 'successful but verbose output'\n");
    Logger logger = (Logger) LoggerFactory.getLogger(DockerCli.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      dockerCli.deploy(stack(), Map.of(), false);

      assertFalse(appender.list.stream().map(ILoggingEvent::getFormattedMessage)
          .anyMatch(message -> message.contains("successful but verbose output")));
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  private DockerCli dockerCli(String scriptBody) throws IOException {
    Path executable = temporaryDirectory.resolve("docker-test");
    Files.writeString(executable, "#!/bin/sh\n" + scriptBody);
    if (!executable.toFile().setExecutable(true)) {
      throw new IOException("Could not mark test Docker executable as executable");
    }
    return new DockerCli(new HousekeeperProperties(), executable.toString());
  }

  private StackDefinition stack() {
    return new StackDefinition("prod", "example", "prod_example",
        temporaryDirectory.resolve("compose.yaml"), Set.of(), Set.of());
  }
}