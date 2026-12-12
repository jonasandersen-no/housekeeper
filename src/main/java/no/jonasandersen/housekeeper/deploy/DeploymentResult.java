package no.jonasandersen.housekeeper.deploy;

import java.time.Instant;
import java.util.Set;

public record DeploymentResult(
    String cluster,
    String stack,
    String stackName,
    String status,
    String message,
    Instant updatedAt,
    String commit,
    Set<String> missingVariables) {
}