package io.github.yashhkataria.flagpole.server.store;

/**
 * Published inside a transaction that changed what SDKs should see. Listeners act after the commit;
 * they read what changed from the change log, so one signal can stand for many changes.
 */
public record ChangeLogged() {}
