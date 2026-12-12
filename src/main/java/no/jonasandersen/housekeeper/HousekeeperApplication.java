package no.jonasandersen.housekeeper;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

@SpringBootApplication
@EnableConfigurationProperties(HousekeeperProperties.class)
@EnableScheduling
public class HousekeeperApplication {

  public static void main(String[] args) {
    SpringApplication.run(HousekeeperApplication.class, args);
  }

  @Bean
  RestClient.Builder restClientBuilder() {
    return RestClient.builder();
  }

}
