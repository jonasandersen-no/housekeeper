package no.jonasandersen.housekeeper.deploy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "housekeeper.scheduling.enabled", havingValue = "true",
    matchIfMissing = true)
public class Scheduler {

  private static final Logger LOGGER = LoggerFactory.getLogger(Scheduler.class);
  private final DeploymentService deployments;

  public Scheduler(DeploymentService deployments) {
    this.deployments = deployments;
  }

  @Scheduled(fixedDelayString = "${housekeeper.sync-interval:PT5M}")
  public void synchronize() {
    run("scheduled repository sync", deployments::sync);
  }

  @Scheduled(fixedDelayString = "${housekeeper.image-refresh-interval:PT6H}")
  public void refreshImages() {
    run("scheduled image refresh", deployments::refreshImages);
  }

  private void run(String operation, Runnable action) {
    LOGGER.info("Starting {}", operation);
    try {
      action.run();
      LOGGER.info("Finished {}", operation);
    } catch (RuntimeException exception) {
      LOGGER.error("Failed during {} ({})", operation, exception.getClass().getSimpleName());
    }
  }
}