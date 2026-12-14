package io.github.yashhkataria.flagpole.demo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Demo app: adds two numbers, or multiplies them when calc-multiply is on (design section 12). */
@SpringBootApplication
public class CalculatorApplication {

  public static void main(String[] args) {
    SpringApplication.run(CalculatorApplication.class, args);
  }
}
