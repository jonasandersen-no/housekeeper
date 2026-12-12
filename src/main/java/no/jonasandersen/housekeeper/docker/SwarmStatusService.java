package no.jonasandersen.housekeeper.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.Service;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class SwarmStatusService {

  private static final Logger LOGGER = LoggerFactory.getLogger(SwarmStatusService.class);
  private static final String STACK_LABEL = "com.docker.stack.namespace";
  private final DockerClientFactory clients;

  public SwarmStatusService(DockerClientFactory clients) {
    this.clients = clients;
  }

  public List<StackStatus> listStacks(String clusterName) {
    LOGGER.debug("Querying Swarm stacks for cluster {}", clusterName);
    try {
      DockerClient client = clients.forCluster(clusterName);
      List<Service> services = client.listServicesCmd().exec();
      Map<String, List<Service>> grouped = services.stream()
          .filter(service -> stackName(service) != null)
          .collect(java.util.stream.Collectors.groupingBy(this::stackName));
      List<StackStatus> stacks = grouped.entrySet().stream()
          .sorted(Map.Entry.comparingByKey())
          .map(entry -> new StackStatus(clusterName, entry.getKey(), serviceStatuses(client,
              entry.getValue())))
          .toList();
      LOGGER.debug("Found {} Swarm stack(s) for cluster {}", stacks.size(), clusterName);
      return stacks;
    } catch (RuntimeException exception) {
      LOGGER.error("Swarm stack query failed for cluster {} ({})", clusterName,
          exception.getClass().getSimpleName());
      throw exception;
    }
  }

  public Set<String> listStackNames(String clusterName) {
    LOGGER.debug("Querying deployed stack names for cluster {}", clusterName);
    try {
      DockerClient client = clients.forCluster(clusterName);
      Set<String> names = new HashSet<>();
      for (Service service : client.listServicesCmd().exec()) {
        String name = stackName(service);
        if (name != null) {
          names.add(name);
        }
      }
      LOGGER.debug("Found {} deployed stack name(s) for cluster {}", names.size(), clusterName);
      return Set.copyOf(names);
    } catch (RuntimeException exception) {
      LOGGER.error("Deployed stack name query failed for cluster {} ({})", clusterName,
          exception.getClass().getSimpleName());
      throw exception;
    }
  }

  public StackStatus getStack(String clusterName, String stackName) {
    return listStacks(clusterName).stream()
        .filter(stack -> stack.stackName().equals(stackName))
        .findFirst()
        .orElse(new StackStatus(clusterName, stackName, List.of()));
  }

  private List<ServiceStatus> serviceStatuses(DockerClient client, List<Service> services) {
    List<ServiceStatus> statuses = new ArrayList<>();
    for (Service service : services) {
      List<TaskStatus> tasks = client.listTasksCmd()
          .withServiceFilter(service.getId())
          .exec().stream()
          .map(task -> new TaskStatus(task.getId(), String.valueOf(task.getStatus().getState()),
              String.valueOf(task.getDesiredState())))
          .toList();
      LOGGER.debug("Read service {} with {} task(s)", service.getSpec().getName(), tasks.size());
      var specification = service.getSpec();
      var replicated = specification.getMode() == null
          ? null : specification.getMode().getReplicated();
      Long desired = replicated == null ? null : replicated.getReplicas();
      String image = specification.getTaskTemplate() == null
          || specification.getTaskTemplate().getContainerSpec() == null
          ? null : specification.getTaskTemplate().getContainerSpec().getImage();
      statuses.add(new ServiceStatus(specification.getName(), image, desired, tasks));
    }
    statuses.sort(Comparator.comparing(ServiceStatus::name));
    return List.copyOf(statuses);
  }

  private String stackName(Service service) {
    Map<String, String> labels = service.getSpec().getLabels();
    return labels == null ? null : labels.get(STACK_LABEL);
  }

  public record StackStatus(String cluster, String stackName, List<ServiceStatus> services) {
  }

  public record ServiceStatus(
      String name, String image, Long desiredReplicas, List<TaskStatus> tasks) {
  }

  public record TaskStatus(String id, String state, String desiredState) {
  }
}