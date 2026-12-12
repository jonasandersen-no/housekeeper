package no.jonasandersen.housekeeper.git;

public record GitSyncResult(String commit, boolean changed) {
}