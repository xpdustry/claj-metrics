import java.io.*;


/** AI adapted {@link arc.util.serialization.Jval} to only parse HJson and convert it to Json. */
public class HjsonConverter {
  /** Convert HJSON string to JSON string. */
  public static String convert(String hjson) {
    return new Converter(hjson).parse();
  }

  /** An unchecked exception to indicate that an input does not qualify as valid JSON. */
  @SuppressWarnings("serial")
  public static class HJsonParseException extends RuntimeException {
    public final int offset;
    public final int line;
    public final int column;

    HJsonParseException(String message, int offset, int line, int column) {
      super(message + " at " + line + ":" + column);
      this.offset = offset;
      this.line = line;
      this.column = column;
    }
  }

  static class Converter {
    private final String buffer;
    private Reader reader;
    private int index, line, lineOffset, current;
    private StringBuilder captureBuffer, peek;
    private boolean capture, isArray;

    Converter(String string) {
      buffer = string;
      reset();
    }

    void reset() {
      index = lineOffset = current = 0;
      line = 1;
      peek = new StringBuilder();
      reader = new StringReader(buffer);
      capture = false;
      captureBuffer = null;
    }

    String parse() {
      read();
      skipWhiteSpace();
      StringBuilder out = new StringBuilder();
      switch (current) {
        case '[':
        case '{':
          readValue(out);
          checkTrailing();
          break;
        default:
          try {
            readObject(true, out);
            checkTrailing();
          } catch (Exception e) {
            reset();
            read();
            skipWhiteSpace();
            out.setLength(0);
            try {
              readValue(out);
              checkTrailing();
            } catch (Exception ignored) {
              throw e; // throw original error
            }
          }
      }
      return out.toString();
    }

    void checkTrailing() {
      skipWhiteSpace();
      if (!isEndOfText()) throw error("Extra characters in input: " + (char)current);
    }

    void readValue(StringBuilder out) {
      switch (current) {
        case '\'':
        case '"':
          writeString(readStringInternal(true), out);
          break;
        case '[':
          readArray(out);
          break;
        case '{':
          readObject(false, out);
          break;
        default:
          Object val = readTfnns();
          if (val == null) out.append("null");
          else if (val instanceof String) writeString((String)val, out);
          else {
            String num = val.toString();
            if (num.endsWith(".0")) num = num.substring(0, num.length() - 2);
            out.append(num.replace('E', 'e'));
          }
      }
    }

    Object readTfnns() {
      StringBuilder value = new StringBuilder();
      int first = current;
      if (isPunctuatorChar(first))
        throw error("Found a punctuator character '" + (char)first
                  + "' when expecting a quoteless string (check your syntax)");
      value.append((char)current);
      while (true) {
        read();
        boolean isEol = current < 0 || current == '\r' || current == '\n' ||
                        (current == ',' && isArray) || current == ']';
        if (isEol || current == ',' || current == '}' || current == '#' || current == '/' &&
            (peek() == '/' || peek() == '*')) {
          switch (first) {
            case 'f':
            case 'n':
            case 't':
              switch (value.toString().trim()) {
                case "false": return false;
                case "null": return null;
                case "true": return true;
              }
              break;
            default:
              if (first == '-' || (first >= '0' && first <= '9')) {
                Number n = tryParseNumber(value, false);
                if (n != null) return n;
              }
          }
          if (isEol) {
            if (value.length() > 0 && value.charAt(value.length() - 1) == ',') {
              value.setLength(value.length() - 1);
            }
            return value.toString().trim();
          }
        }
        value.append((char)current);
      }
    }

    void readArray(StringBuilder out) {
      isArray = true;
      read();
      out.append('[');
      skipWhiteSpace();
      if (readIf(']')) {
        isArray = false;
        out.append(']');
        return;
      }
      boolean first = true;
      while (true) {
        if (!first) out.append(',');
        first = false;
        skipWhiteSpace();
        readValue(out);
        skipWhiteSpace();
        if (readIf(',')) skipWhiteSpace();
        if (readIf(']')) break;
        else if (current == -1)
          throw error("End of input while parsing an array (did you forget a closing ']'?)");
      }
      isArray = false;
      out.append(']');
    }

    void readObject(boolean withoutBraces, StringBuilder out) {
      if (!withoutBraces) read();
      out.append('{');
      skipWhiteSpace();
      boolean first = true;
      while (true) {
        if (withoutBraces) {
          if (isEndOfText()) break;
        } else {
          if (isEndOfText())
            throw error("End of input while parsing an object (did you forget a closing '}'?)");
          if (readIf('}')) break;
        }
        if (!first) out.append(',');
        first = false;
        String name = readName();
        writeString(name, out);
        out.append(':');
        skipWhiteSpace();
        if (!readIf(':')) throw expected("':'");
        skipWhiteSpace();
        readValue(out);
        skipWhiteSpace();
        if (readIf(',')) skipWhiteSpace();
      }
      out.append('}');
    }

    String readName() {
      if (current == '"' || current == '\'') return readStringInternal(false);
      StringBuilder name = new StringBuilder();
      int space = -1, start = index;
      while (true) {
        if (current == ':') {
          if (name.length() == 0)
            throw error("Found ':' but no key name (for an empty key name use quotes)");
          else if (space >= 0 && space != name.length()) {
            index = start + space;
            throw error("Found whitespace in your key name (use quotes to include)");
          }
          return name.toString();
        } else if (isWhiteSpace()) {
          if (space < 0) space = name.length();
        } else if (current < ' ') {
          throw error("Name is not closed");
        } else if (isPunctuatorChar(current)) {
          throw error("Found '" + (char)current + "' where a key name was expected "
                   + "(check your syntax or use quotes if the key name includes {}[],: or whitespace)");
        } else name.append((char)current);
        read();
      }
    }

    String readMlString() {
      StringBuilder sb = new StringBuilder();
      int triple = 0;
      int indent = index - lineOffset - 4;
      while (true) {
        if (isWhiteSpace() && current != '\n') read();
        else break;
      }
      if (current == '\n') {
        read();
        skipIndent(indent);
      }

      while (true) {
        if (current < 0) throw error("Bad multiline string");
        else if (current == '\'') {
          triple++;
          read();
          if (triple == 3) {
            if (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\n') sb.deleteCharAt(sb.length() - 1);
            return sb.toString();
          } else continue;
        } else {
          while (triple > 0) {
            sb.append('\'');
            triple--;
          }
        }
        if (current == '\n') {
          sb.append('\n');
          read();
          skipIndent(indent);
        } else {
          if (current != '\r') sb.append((char)current);
          read();
        }
      }
    }

    void skipIndent(int indent) {
      while (indent-- > 0) {
        if (isWhiteSpace() && current != '\n') read();
        else break;
      }
    }

    void writeString(String str, StringBuilder out) {
      out.append('"').append(escapeString(str)).append('"');
    }

    String readStringInternal(boolean allowML) {
      // callees make sure that (current=='"' || current=='\'')
      int exitCh = current;
      read();
      startCapture();
      while (current >= 0 && current != exitCh) {
        if (current == '\\') readEscape();
        //else if(current < 0x20) throw expected("valid string character");
        else read();
      }
      String string = endCapture();
      read();
      if (allowML && exitCh == '\'' && current == '\'' && string.length() == 0) {
        read();
        return readMlString();
      } else return string;
    }

    void readEscape() {
      pauseCapture();
      read();
      captureBuffer.append(switch (current) {
        case '"', '\'', '#', '/', '\\' -> (char)current;
        case 'b' -> '\b';
        case 'f' -> '\f';
        case 'n' -> '\n';
        case 'r' -> '\r';
        case 't' -> '\t';
        case 'u' -> {
          char[] hexChars = new char[4];
          for (int i = 0; i < 4; i++) {
            read();
            if (!isHexDigit()) throw expected("hexadecimal digit");
            hexChars[i] = (char)current;
          }
          yield (char)Integer.parseInt(new String(hexChars), 16);
        }
        default -> throw expected("valid escape sequence");
      });
      capture = true;
      read();
    }

    Number tryParseNumber(StringBuilder value, boolean stopAtNext) {
      int idx = 0, len = value.length();
      if (idx < len && value.charAt(idx) == '-') idx++;

      if (idx >= len) return null;
      char first = value.charAt(idx++);
      if (!(first >= '0' && first <= '9')) return null;
      if (first == '0' && idx < len && (value.charAt(idx) >= '0' && value.charAt(idx) <= '9'))
        return null; // leading zero is not allowed
      while (idx < len && (value.charAt(idx) >= '0' && value.charAt(idx) <= '9')) idx++;

      // frac
      if (idx < len && value.charAt(idx) == '.') {
        idx++;
        if (idx >= len || !(value.charAt(idx) >= '0' && value.charAt(idx) <= '9')) return null;
        while (idx < len && (value.charAt(idx) >= '0' && value.charAt(idx) <= '9')) idx++;
      }

      // exp
      if (idx < len && Character.toLowerCase(value.charAt(idx)) == 'e') {
        idx++;
        if (idx < len && (value.charAt(idx) == '+' || value.charAt(idx) == '-')) idx++;
        if (idx >= len || !(value.charAt(idx) >= '0' && value.charAt(idx) <= '9')) return null;
        while (idx < len && (value.charAt(idx) >= '0' && value.charAt(idx) <= '9')) idx++;
      }

      int last = idx;
      while (idx < len && isWhiteSpace(value.charAt(idx))) idx++;
      boolean foundStop = false;
      if (idx < len && stopAtNext) {
        char ch = value.charAt(idx);
        if (ch == ',' || ch == '}' || ch == ']' || ch == '#' || ch == '/' &&
            (len > idx + 1 && (value.charAt(idx + 1) == '/' || value.charAt(idx + 1) == '*')))
          foundStop = true;
      }
      if (idx < len && !foundStop) return null;

      String str = value.substring(0, last);
      if (!str.contains(".") && !str.contains(",") && !str.contains("e")) {
        try { return Long.parseLong(str); }
        catch (NumberFormatException ignored) {}
      }
      try { return Double.parseDouble(str); }
      catch (NumberFormatException ignored) {}
      return null;
    }

    boolean readIf(char ch) {
      if (current != ch) return false;
      read();
      return true;
    }

    void skipWhiteSpace() {
      while (!isEndOfText()) {
        while (isWhiteSpace()) read();
        if (current == '#' || current == '/' && peek() == '/') {
          do { read(); }
          while (current >= 0 && current != '\n');
        } else if (current == '/' && peek() == '*') {
          read();
          do { read(); }
          while (current >= 0 && !(current == '*' && peek() == '/'));
          read();
          read();
        } else break;
      }
    }

    int peek(int idx) {
      while (idx >= peek.length()) {
        int c = r();
        if (c < 0) return c;
        peek.append((char)c);
      }
      return peek.charAt(idx);
    }

    int peek() {
      return peek(0);
    }

    boolean read() {
      if (current == '\n') {
        line++;
        lineOffset = index;
      }

      if (peek.length() > 0) {
        current = peek.charAt(0);
        peek.deleteCharAt(0);
      } else current = r();
      if (current < 0) return false;

      index++;
      if (capture) captureBuffer.append((char)current);
      return true;
    }

    int r() {
      try { return reader.read(); }
      catch (IOException e) { throw new RuntimeException(e); } // Should never happen
    }

    void startCapture() {
      if (captureBuffer == null) captureBuffer = new StringBuilder();
      capture = true;
      captureBuffer.append((char)current);
    }

    void pauseCapture() {
      int len = captureBuffer.length();
      if (len > 0) captureBuffer.deleteCharAt(len - 1);
      capture = false;
    }

    String endCapture() {
      pauseCapture();
      String captured = captureBuffer.toString();
      captureBuffer.setLength(0);
      capture = false;
      return captured;
    }

    HJsonParseException expected(String expected) {
      return error(isEndOfText() ? "Unexpected end of input" : "Expected " + expected);
    }

    HJsonParseException error(String message) {
      int column = index - lineOffset;
      int offset = isEndOfText() ? index : index - 1;
      return new HJsonParseException(message, offset, line, column - 1);
    }

    boolean isWhiteSpace() {
      return isWhiteSpace((char)current);
    }

    boolean isWhiteSpace(char ch) {
      return ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r';
    }

    boolean isHexDigit() {
      return current >= '0' && current <= '9'
          || current >= 'a' && current <= 'f'
          || current >= 'A' && current <= 'F';
    }

    boolean isPunctuatorChar(int c) {
      return c == '{' || c == '}' || c == '[' || c == ']' || c == ',' || c == ':';
    }

    boolean isEndOfText() {
      return current == -1;
    }
  }

  public static String escapeString(String src) {
    if (src == null) return null;
    StringBuilder sb = new StringBuilder();
    for (int i=0, n=src.length(); i<n; i++) {
      char c = src.charAt(i);
      sb.append(switch (c) {
        case '\"' -> "\\\"";
        case '\\' -> "\\\\";
        case '\b' -> "\\b";
        case '\f' -> "\\f";
        case '\n' -> "\\n";
        case '\r' -> "\\r";
        case '\t' -> "\\t";
        default -> c < 0x20 ? String.format("\\u%04x", (int)c) : c;
      });
    }
    return sb.toString();
  }
}
