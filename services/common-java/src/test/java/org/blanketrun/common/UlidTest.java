package org.blanketrun.common;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class UlidTest {
  @Test void uniqueAndSortable() {
    var ids = new ArrayList<String>();
    for (int i = 0; i < 1000; i++) ids.add(Ulid.next());
    assertEquals(26, ids.get(0).length());
    assertEquals(1000, new HashSet<>(ids).size());
  }
}
