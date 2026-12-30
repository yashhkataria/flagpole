package io.github.yashhkataria.flagpole.server.sdkapi;

import io.github.yashhkataria.flagpole.server.web.ApiException;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** What SDKs download (design section 8). Served from memory; never touches Postgres. */
// AUTH: an SDK key will identify the project and environment (Phase 5A).
@RestController
class SnapshotController {

  private final Snapshots snapshots;

  SnapshotController(Snapshots snapshots) {
    this.snapshots = snapshots;
  }

  /** Spring answers 304 by itself when {@code If-None-Match} has this ETag. */
  @GetMapping("/sdk/v1/projects/{project}/environments/{env}/flags")
  ResponseEntity<byte[]> flags(@PathVariable String project, @PathVariable String env) {
    if (!snapshots.isLoaded()) {
      throw ApiException.unavailable("flags are still loading; try again");
    }
    Snapshot snapshot =
        snapshots
            .get(project, env)
            .orElseThrow(
                () -> ApiException.notFound("environment " + env + " in project " + project));
    return ResponseEntity.ok()
        .eTag("\"" + snapshot.seq() + "\"")
        .cacheControl(CacheControl.noCache())
        .contentType(MediaType.APPLICATION_JSON)
        .body(snapshot.body());
  }
}
