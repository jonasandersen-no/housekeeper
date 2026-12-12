package no.jonasandersen.housekeeper;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "housekeeper")
public class HousekeeperProperties {

  private Git git = new Git();
  private Duration syncInterval = Duration.ofMinutes(5);
  private Duration imageRefreshInterval = Duration.ofHours(6);
  private Path secretsDir = Path.of("/run/secrets/housekeeper");
  private String stackAppPrefix = "stack-";
  private String configUri = "http://localhost:8888";
  private Map<String, Cluster> clusters = new LinkedHashMap<>();

  public Git getGit() {
    return git;
  }

  public void setGit(Git git) {
    this.git = git;
  }

  public Duration getSyncInterval() {
    return syncInterval;
  }

  public void setSyncInterval(Duration syncInterval) {
    this.syncInterval = syncInterval;
  }

  public Duration getImageRefreshInterval() {
    return imageRefreshInterval;
  }

  public void setImageRefreshInterval(Duration imageRefreshInterval) {
    this.imageRefreshInterval = imageRefreshInterval;
  }

  public Path getSecretsDir() {
    return secretsDir;
  }

  public void setSecretsDir(Path secretsDir) {
    this.secretsDir = secretsDir;
  }

  public String getStackAppPrefix() {
    return stackAppPrefix;
  }

  public void setStackAppPrefix(String stackAppPrefix) {
    this.stackAppPrefix = stackAppPrefix;
  }

  public String getConfigUri() {
    return configUri;
  }

  public void setConfigUri(String configUri) {
    this.configUri = configUri;
  }

  public Map<String, Cluster> getClusters() {
    return clusters;
  }

  public void setClusters(Map<String, Cluster> clusters) {
    this.clusters = clusters;
  }

  public static class Git {

    private String uri = "https://github.com/jonasandersen-no/portainer-docker-files.git";
    private String branch = "main";
    private String username = "";
    private String token = "";
    private Path workdir = Path.of("/housekeeper");

    public String getUri() {
      return uri;
    }

    public void setUri(String uri) {
      this.uri = uri;
    }

    public String getBranch() {
      return branch;
    }

    public void setBranch(String branch) {
      this.branch = branch;
    }

    public String getUsername() {
      return username;
    }

    public void setUsername(String username) {
      this.username = username;
    }

    public String getToken() {
      return token;
    }

    public void setToken(String token) {
      this.token = token;
    }

    public Path getWorkdir() {
      return workdir;
    }

    public void setWorkdir(Path workdir) {
      this.workdir = workdir;
    }
  }

  public static class Cluster {

    private String path;
    private String dockerHost;
    private boolean enabled = true;
    private boolean removeOrphans = true;

    public String getPath() {
      return path;
    }

    public void setPath(String path) {
      this.path = path;
    }

    public String getDockerHost() {
      return dockerHost;
    }

    public void setDockerHost(String dockerHost) {
      this.dockerHost = dockerHost;
    }

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public boolean isRemoveOrphans() {
      return removeOrphans;
    }

    public void setRemoveOrphans(boolean removeOrphans) {
      this.removeOrphans = removeOrphans;
    }
  }
}