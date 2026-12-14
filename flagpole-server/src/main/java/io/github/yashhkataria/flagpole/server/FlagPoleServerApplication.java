package io.github.yashhkataria.flagpole.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** The FlagPole server: admin API, snapshot API, SSE stream and dashboard (design section 2). */
@SpringBootApplication
public class FlagPoleServerApplication {

  public static void main(String[] args) {
    SpringApplication.run(FlagPoleServerApplication.class, args);
  }
}
