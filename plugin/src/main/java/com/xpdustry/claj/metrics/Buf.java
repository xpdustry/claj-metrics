package com.xpdustry.claj.metrics;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;


/** Growable ASCII buffer, formatting without allocations. */
final class Buf {
  byte[] data = new byte[1 << 12];
  int len;

  private void ensure(int n) {
    if (data.length - len < n) data = Arrays.copyOf(data, Math.max(data.length << 1, len + n));
  }

  Buf put(char c) {
    ensure(1);
    data[len++] = (byte)c;
    return this;
  }

  @SuppressWarnings("deprecation")
  Buf put(String ascii) {
    int n = ascii.length();
    ensure(n);
    ascii.getBytes(0, n, data, len);
    len += n;
    return this;
  }

  Buf put(byte[] src, int n) {
    ensure(n);
    System.arraycopy(src, 0, data, len, n);
    len += n;
    return this;
  }

  Buf put(long v) {
    ensure(20);
    if (v < 0) {
      data[len++] = '-';
      v = -v;
    }
    int n = 1;
    for (long t=v; (t /= 10) != 0;) n++;
    for (int i=len+=n; n-->0; v/=10) data[--i] = (byte)('0' + v % 10);
    return this;
  }

  /** An OTLP attribute. */
  Buf attribute(String key, String value) {
    return attribute(key).putJson(value).put("\"}}");
  }

  Buf attribute(String key, long value) {
    return attribute(key).put(value).put("\"}}");
  }

  private Buf attribute(String key) {
    return put("{\"key\":\"").put(key).put("\",\"value\":{\"stringValue\":\"");
  }

  Buf putJson(String text) {
    for (int i=0, n=text.length(); i<n; i++) {
      char c = text.charAt(i);
      if (c < ' ' || c > '~') {
        put("\\u");
        for (int s=12; s>=0; s-=4) put("0123456789abcdef".charAt(c >> s & 15));
      } else {
        if (c == '"' || c == '\\') put('\\');
        put(c);
      }
    }
    return this;
  }

  @Override
  public String toString() {
    return new String(data, 0, len, StandardCharsets.ISO_8859_1);
  }
}
