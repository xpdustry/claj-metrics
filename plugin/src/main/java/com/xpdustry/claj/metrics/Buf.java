package com.xpdustry.claj.metrics;

import java.util.Arrays;

import static java.nio.charset.StandardCharsets.UTF_8;


/** Growable protobuf buffer, writing without allocations. */
final class Buf {
  /** Size of the tag and the length of a nested message. */
  static final int header = 5;

  byte[] data = new byte[1 << 12];
  int len;

  private void ensure(int n) {
    if (data.length - len < n) data = Arrays.copyOf(data, Math.max(data.length << 1, len + n));
  }

  Buf put(byte[] src, int n) {
    ensure(n);
    System.arraycopy(src, 0, data, len, n);
    len += n;
    return this;
  }

  /**
   * Opens a nested message. Its length always uses 4 bytes, which is valid, so it can be written after the content
   * without moving it.
   * @return the position to give to {@link #close(int)}.
   */
  int open(int field) {
    ensure(header);
    data[len] = (byte)(field << 3 | 2);
    return len += header;
  }

  void close(int start) {
    close(start, len - start);
  }

  void close(int start, int length) {
    for (int i=0; i<4; i++) data[start - 4 + i] = (byte)(length >> i * 7 & 0x7f | (i < 3 ? 0x80 : 0));
  }

  /** @return the position after the nested message at {@code start}. */
  int skip(int start) {
    int length = 0;
    for (int i=0; i<4; i++) length |= (data[start + 1 + i] & 0x7f) << i * 7;
    return start + header + length;
  }

  private Buf varint(long v) {
    ensure(10);
    for (; (v & ~0x7fL) != 0; v >>>= 7) data[len++] = (byte)(v | 0x80);
    data[len++] = (byte)v;
    return this;
  }

  Buf varint(int field, long v) {
    return varint(field << 3).varint(v);
  }

  Buf fixed64(int field, long v) {
    varint(field << 3 | 1).ensure(8);
    for (int i=0; i<8; i++, v>>>=8) data[len++] = (byte)v;
    return this;
  }

  @SuppressWarnings("deprecation")
  Buf string(int field, String v) {
    int n = v.length();
    varint(field << 3 | 2);
    for (int i=0; i<n; i++) {
      if (v.charAt(i) < 0x80) continue;
      byte[] utf8 = v.getBytes(UTF_8);
      return varint(utf8.length).put(utf8, utf8.length);
    }
    varint(n).ensure(n);
    v.getBytes(0, n, data, len);
    len += n;
    return this;
  }

  /** An OTLP {@code KeyValue}. */
  void attribute(int field, String key, String v) {
    int start = open(field), value = string(1, key).open(2);
    string(1, v).close(value);
    close(start);
  }

  void attribute(int field, String key, long v) {
    int start = open(field), value = string(1, key).open(2);
    varint(3, v).close(value);
    close(start);
  }
}
