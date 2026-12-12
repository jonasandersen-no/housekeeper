package no.jonasandersen.housekeeper.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.httpclient5.ApacheDockerHttpClient;
import com.github.dockerjava.transport.DockerHttpClient;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import no.jonasandersen.housekeeper.HousekeeperProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class DockerClientFactory implements AutoCloseable {

  private static final Logger LOGGER = LoggerFactory.getLogger(DockerClientFactory.class);

  private final HousekeeperProperties properties;
  private final Map<String, DockerClient> clients = new ConcurrentHashMap<>();

  public DockerClientFactory(HousekeeperProperties properties) {
    this.properties = properties;
  }

  public DockerClient forCluster(String clusterName) {
    return clients.computeIfAbsent(clusterName, this::createClient);
  }

  private DockerClient createClient(String clusterName) {
    LOGGER.debug("Creating Docker API client for cluster {}", clusterName);
    HousekeeperProperties.Cluster cluster = properties.getClusters().get(clusterName);
    if (cluster == null || !cluster.isEnabled()) {
      throw new IllegalArgumentException("Unknown or disabled cluster: " + clusterName);
    }
    DefaultDockerClientConfig.Builder configBuilder =
        DefaultDockerClientConfig.createDefaultConfigBuilder();
    if (cluster.getDockerHost() != null && !cluster.getDockerHost().isBlank()) {
      configBuilder.withDockerHost(cluster.getDockerHost());
    }
    DefaultDockerClientConfig config = configBuilder.build();
    DockerHttpClient httpClient = new ApacheDockerHttpClient.Builder()
        .dockerHost(config.getDockerHost())
        .sslConfig(config.getSSLConfig())
        .build();
    DockerClient client = DockerClientImpl.getInstance(config, httpClient);
    LOGGER.info("Docker API client ready for cluster {}", clusterName);
    return client;
  }

  @Override
  public void close() throws IOException {
    for (DockerClient client : clients.values()) {
      client.close();
    }
  }
}