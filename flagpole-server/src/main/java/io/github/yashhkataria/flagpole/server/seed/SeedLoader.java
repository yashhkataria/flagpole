package io.github.yashhkataria.flagpole.server.seed;

import io.github.yashhkataria.flagpole.json.FlagJson;
import io.github.yashhkataria.flagpole.json.InvalidJsonException;
import io.github.yashhkataria.flagpole.server.FlagPoleProperties;
import io.github.yashhkataria.flagpole.server.admin.FlagService;
import io.github.yashhkataria.flagpole.server.audit.Change;
import io.github.yashhkataria.flagpole.server.web.ApiException;
import io.github.yashhkataria.flagpole.server.web.Requests;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Creates the flags in the seed folder that don't exist yet in the {@code default} project; never
 * overwrites one (design section 11). A bad file is logged and skipped.
 */
@Component
@Order(1)
public class SeedLoader implements ApplicationRunner {

  static final String PROJECT = "default";
  private static final Logger log = LoggerFactory.getLogger(SeedLoader.class);

  private final FlagService service;
  private final Path dir;

  SeedLoader(FlagService service, FlagPoleProperties properties) {
    this.service = service;
    this.dir = properties.seed().dir();
  }

  @Override
  public void run(ApplicationArguments args) throws IOException {
    load(dir);
  }

  /** Loads every {@code *.json} file in a folder, in name order. */
  public void load(Path folder) throws IOException {
    if (!Files.isDirectory(folder)) {
      log.atInfo().addKeyValue("dir", folder.toAbsolutePath()).log("no seed folder");
      return;
    }
    List<Path> files;
    try (Stream<Path> list = Files.list(folder)) {
      files = list.filter(f -> f.toString().endsWith(".json")).sorted().toList();
    }
    for (Path file : files) {
      loadFile(file);
    }
  }

  private void loadFile(Path file) {
    try (var in = Files.newInputStream(file)) {
      var document = FlagJson.readDocument(Requests.json(in, Requests.MAX_IMPORT_BYTES));
      var result = service.importAll(PROJECT, List.of(document), new Change("seed", "startup"));
      log.atInfo()
          .addKeyValue("file", file.getFileName())
          .addKeyValue("flag_key", document.flag().key())
          .addKeyValue("env", "all")
          .log(result.created().isEmpty() ? "seed flag already exists" : "seed flag created");
    } catch (ApiException e) {
      Object errors = e.getBody().getProperties() == null ? null : e.getBody().getProperties();
      log.error("seed file {} skipped: {} {}", file, e.getBody().getDetail(), errors);
    } catch (InvalidJsonException | IOException e) {
      log.error("seed file {} skipped: {}", file, e.getMessage());
    }
  }
}
