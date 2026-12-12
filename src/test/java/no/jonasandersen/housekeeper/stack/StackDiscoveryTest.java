package no.jonasandersen.housekeeper.stack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import no.jonasandersen.housekeeper.HousekeeperProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StackDiscoveryTest {

  @TempDir
  Path temporaryDirectory;

  @Test
  void discoversStackFilesAndExtractsComposeVariables() throws IOException {
    Path prodStack = temporaryDirectory.resolve("prod/api");
    Path sharedStack = temporaryDirectory.resolve("shared/proxy");
    Files.createDirectories(prodStack);
    Files.createDirectories(sharedStack);
    Files.writeString(prodStack.resolve("compose.yaml"), composeWithVariables());
    Files.writeString(sharedStack.resolve("docker-compose.yml"), "services: {}\n");
    Files.createDirectories(temporaryDirectory.resolve("prod/ignored"));
    Files.writeString(temporaryDirectory.resolve("prod/ignored/compose.json"), "{}");

    HousekeeperProperties.Cluster prod = cluster("prod");
    HousekeeperProperties.Cluster shared = cluster("shared");
    HousekeeperProperties properties = new HousekeeperProperties();
    properties.setClusters(Map.of("prod", prod, "shared", shared));

    List<StackDefinition> stacks = new StackDiscovery().discover(temporaryDirectory, properties);

    assertEquals(Set.of("prod_api", "shared_proxy"),
        stacks.stream().map(StackDefinition::stackName)
            .collect(java.util.stream.Collectors.toSet()));
    StackDefinition api = stacks.stream().filter(stack -> stack.name().equals("api")).findFirst()
        .orElseThrow();
    assertEquals(Set.of("IMAGE", "TOKEN", "DEFAULT", "REQUIRED"), api.variables());
    assertEquals(Set.of("IMAGE", "TOKEN", "REQUIRED"), api.requiredVariables());
    assertTrue(api.composeFile().endsWith("compose.yaml"));
  }

  @Test
  void extractsSimpleVariablesButSkipsEscapedAndDefaultedVariablesAsRequired() {
    StackDiscovery discovery = new StackDiscovery();

    assertEquals(Set.of("PLAIN", "BRACED", "DEFAULT"), discovery.extractVariables(
        "${BRACED} $PLAIN $${ESCAPED} ${DEFAULT:-fallback}"));
  }

  private String composeWithVariables() {
    return "services:\n"
        + "  app:\n"
        + "    image: ${IMAGE}\n"
        + "    environment:\n"
        + "      TOKEN: $TOKEN\n"
        + "      ESCAPED: $${NOT_A_VARIABLE}\n"
        + "      DEFAULT: ${DEFAULT:-local}\n"
        + "      REQUIRED: ${REQUIRED:?must be set}\n";
  }

  private HousekeeperProperties.Cluster cluster(String path) {
    HousekeeperProperties.Cluster cluster = new HousekeeperProperties.Cluster();
    cluster.setPath(path);
    return cluster;
  }
}