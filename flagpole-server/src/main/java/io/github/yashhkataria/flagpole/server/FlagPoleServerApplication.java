package io.github.yashhkataria.flagpole.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The FlagPole server: admin API, snapshot API, SSE stream and dashboard (design section 2). */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class FlagPoleServerApplication {

  public static void main(String[] args) {
    SpringApplication.run(FlagPoleServerApplication.class, args);
  }
}
