package org.blanketrun.common;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
public final class Av {
  private Av() {}
  public static AttributeValue s(String v) { return AttributeValue.fromS(v); }
  public static AttributeValue n(int v) { return AttributeValue.fromN(Integer.toString(v)); }
  public static AttributeValue n(long v) { return AttributeValue.fromN(Long.toString(v)); }
}
