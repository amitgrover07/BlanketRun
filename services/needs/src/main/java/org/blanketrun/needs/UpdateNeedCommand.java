package org.blanketrun.needs;
public record UpdateNeedCommand(String shelterId, String needId, int requested, int expectedVersion) {}
