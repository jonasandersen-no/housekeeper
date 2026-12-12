package no.jonasandersen.housekeeper.api;

import java.util.ArrayList;
import java.util.List;
import no.jonasandersen.housekeeper.HousekeeperProperties;
import no.jonasandersen.housekeeper.deploy.DeploymentService;
import no.jonasandersen.housekeeper.docker.SwarmStatusService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
public class HousekeeperController {

  private static final Logger LOGGER = LoggerFactory.getLogger(HousekeeperController.class);

  private final HousekeeperProperties properties;
  private final DeploymentService deployments;
  private final SwarmStatusService swarmStatus;

  public HousekeeperController(
      HousekeeperProperties properties,
      DeploymentService deployments,
      SwarmStatusService swarmStatus) {
    this.properties = properties;
    this.deployments = deployments;
    this.swarmStatus = swarmStatus;
  }

  @GetMapping("/status")
  public DeploymentService.StatusSnapshot status() {
    LOGGER.debug("API request: deployment status");
    return deployments.status();
  }

  @GetMapping("/stacks")
  public List<SwarmStatusService.StackStatus> stacks() {
    LOGGER.debug("API request: list stacks");
    List<SwarmStatusService.StackStatus> stacks = new ArrayList<>();
    properties.getClusters().forEach((name, cluster) -> {
      if (cluster.isEnabled()) {
        stacks.addAll(swarmStatus.listStacks(name));
      }
    });
    return List.copyOf(stacks);
  }

  @GetMapping("/stacks/{cluster}/{stack}")
  public SwarmStatusService.StackStatus stack(
      @PathVariable String cluster, @PathVariable String stack) {
    requireCluster(cluster);
    LOGGER.debug("API request: stack status for {}/{}", cluster, stack);
    return swarmStatus.getStack(cluster, cluster + "_" + stack);
  }

  @PostMapping("/sync")
  public DeploymentService.StatusSnapshot sync() {
    LOGGER.info("API request: synchronize repository");
    return deployments.sync();
  }

  @PostMapping("/stacks/{cluster}/{stack}/deploy")
  public DeploymentService.StatusSnapshot deploy(
      @PathVariable String cluster, @PathVariable String stack) {
    requireCluster(cluster);
    LOGGER.info("API request: deploy stack {}/{}", cluster, stack);
    try {
      return deployments.deployStack(cluster, stack);
    } catch (DeploymentService.UnknownStackException exception) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, exception.getMessage());
    }
  }

  @PostMapping("/refresh")
  public DeploymentService.StatusSnapshot refresh() {
    LOGGER.info("API request: refresh stack images");
    return deployments.refreshImages();
  }

  private void requireCluster(String cluster) {
    HousekeeperProperties.Cluster configured = properties.getClusters().get(cluster);
    if (configured == null || !configured.isEnabled()) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown cluster: " + cluster);
    }
  }
}