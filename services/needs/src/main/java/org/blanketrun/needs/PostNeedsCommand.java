package org.blanketrun.needs;
import java.util.List;
public record PostNeedsCommand(String shelterId, String orgId, String cityId, List<NeedLine> lines) {}
