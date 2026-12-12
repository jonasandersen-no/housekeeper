package no.jonasandersen.housekeeper.stack;

import java.nio.file.Path;
import java.util.Set;

public record StackDefinition(
    String cluster,
    String name,
    String stackName,
    Path composeFile,
    Set<String> variables,
    Set<String> requiredVariables) {
}