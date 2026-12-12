package no.jonasandersen.housekeeper.secrets;

import java.util.Set;

public class SecretResolutionException extends RuntimeException {

  private final Set<String> missingVariables;

  public SecretResolutionException(String message, Set<String> missingVariables) {
    super(message);
    this.missingVariables = Set.copyOf(missingVariables);
  }

  public Set<String> getMissingVariables() {
    return missingVariables;
  }
}