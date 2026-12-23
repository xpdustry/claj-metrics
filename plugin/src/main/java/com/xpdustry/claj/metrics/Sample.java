package com.xpdustry.claj.metrics;


/** Writes OTLP metrics of the same time. */
final class Sample {
  private final Buf out;
  private final long time = System.currentTimeMillis() * 1_000_000;
  private int metric, points;

  Sample(Buf out) {
    this.out = out;
  }

  Sample open(String name, boolean isCounter) {
    metric = out.open(2);
    points = out.string(1, "claj_" + name).open(isCounter ? 7 : 5);
    // Cumulative and monotonic
    if (isCounter) out.varint(2, 2).varint(3, 1);
    return this;
  }

  /** @param labels names followed by their value. */
  Sample point(double value, String... labels) {
    int point = out.open(1);
    out.fixed64(3, time).fixed64(4, Double.doubleToRawLongBits(value));
    for (int i=0; i<labels.length; i+=2) out.attribute(7, labels[i], labels[i + 1]);
    out.close(point);
    return this;
  }

  Sample close() {
    out.close(points);
    out.close(metric);
    return this;
  }

  void gauge(String name, double value, String... labels) {
    open(name, false).point(value, labels).close();
  }

  void counter(String name, double value) {
    open(name, true).point(value).close();
  }
}
