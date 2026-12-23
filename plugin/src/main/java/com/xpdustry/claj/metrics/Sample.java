package com.xpdustry.claj.metrics;


/** Writes metrics of the same time in a single line. */
final class Sample {
  private final Buf out;
  private final long time = System.currentTimeMillis();

  Sample(Buf out) {
    this.out = out;
  }

  Sample open(String name, boolean isCounter) {
    out.put("{\"name\":\"claj_").put(name);
    if (isCounter) out.put("\",\"sum\":{\"aggregationTemporality\":2,\"isMonotonic\":true,\"dataPoints\":[");
    else out.put("\",\"gauge\":{\"dataPoints\":[");
    return this;
  }

  /** @param labels names followed by their value. */
  Sample point(double value, String... labels) {
    out.put("{\"timeUnixNano\":\"").put(time).put("000000\",\"asDouble\":").put(Double.toString(value));
    if (labels.length != 0) out.put(",\"attributes\":[");
    for (int i=0; i<labels.length; i+=2) out.attribute(labels[i], labels[i + 1]).put(',');
    if (labels.length != 0) removeComma().put(']');
    out.put("},");
    return this;
  }

  Sample close() {
    removeComma().put("]}},");
    return this;
  }

  void gauge(String name, double value, String... labels) {
    open(name, false).point(value, labels).close();
  }

  void counter(String name, double value) {
    open(name, true).point(value).close();
  }

  void end() {
    out.put('\n');
  }

  private Buf removeComma() {
    if (out.data[out.len - 1] == ',') out.len--;
    return out;
  }
}
