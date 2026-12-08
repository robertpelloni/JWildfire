/*
  JWildfire - an image and animation processor written in Java 
  Copyright (C) 1995-2011 Andreas Maschke

  This is free software; you can redistribute it and/or modify it under the terms of the GNU Lesser 
  General Public License as published by the Free Software Foundation; either version 2.1 of the 
  License, or (at your option) any later version.
 
  This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without 
  even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU 
  Lesser General Public License for more details.

  You should have received a copy of the GNU Lesser General Public License along with this software; 
  if not, write to the Free Software Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA
  02110-1301 USA.
*/

package org.jwildfire.ml;

import java.util.ArrayList;
import java.util.List;

/**
 * Minimal JSON codec for the fixed ML wire schema. No external JSON library is
 * used (the project's json-io dependency is commented out in build.gradle), so
 * this handles exactly:
 *
 * <pre>
 * request:  {"model":"id","data":[1.0,2.0],"shape":[1,2],"params":{"alpha":0.5}}
 * response: {"data":[3.0,4.0],"shape":[1,2]}
 * </pre>
 *
 * {@code params} is optional (omitted when empty) so the base contract stays
 * backward compatible; it carries scalar call options as string→number or
 * string→string (interpolation alpha, TTS text, denoise strength, ...).
 *
 * Numbers follow the JSON grammar (incl. exponents); NaN/Infinity are not
 * JSON and are rejected by {@link MlTensor} before encoding. The response
 * parser is a real (small) recursive-descent parser, not a split-on-comma
 * hack, so pretty-printed and compact Python `json.dumps` output both parse.
 */
final class MlJson {

  private MlJson() {
  }

  static String encodeRequest(String modelId, MlTensor input) {
    return encodeRequest(modelId, input, null);
  }

  static String encodeRequest(String modelId, MlTensor input, java.util.Map<String, ?> params) {
    float[] data = input.data();
    long[] shape = input.shape();
    StringBuilder sb = new StringBuilder(48 + data.length * 12 + shape.length * 8);
    sb.append("{\"model\":").append(quote(modelId)).append(",\"data\":[");
    for (int i = 0; i < data.length; i++) {
      if (i > 0) {
        sb.append(',');
      }
      sb.append(Float.toString(data[i]));
    }
    sb.append("],\"shape\":[");
    for (int i = 0; i < shape.length; i++) {
      if (i > 0) {
        sb.append(',');
      }
      sb.append(shape[i]);
    }
    sb.append(']');
    if (params != null && !params.isEmpty()) {
      sb.append(",\"params\":{");
      boolean first = true;
      for (java.util.Map.Entry<String, ?> entry : params.entrySet()) {
        if (!first) {
          sb.append(',');
        }
        first = false;
        sb.append(quote(entry.getKey())).append(':');
        Object value = entry.getValue();
        if (value instanceof Number) {
          sb.append(Double.toString(((Number) value).doubleValue()));
        }
        else if (value instanceof String) {
          sb.append(quote((String) value));
        }
        else {
          throw new IllegalArgumentException("param '" + entry.getKey() + "' must be Number or String, got "
              + (value == null ? "null" : value.getClass().getSimpleName()));
        }
      }
      sb.append('}');
    }
    sb.append('}');
    return sb.toString();
  }

  static MlTensor decodeResponse(String json) throws MlException {
    Parser p = new Parser(json);
    List<Double> data = null;
    List<Double> shape = null;
    p.expect('{');
    if (!p.tryConsume('}')) {
      do {
        String key = p.parseString();
        p.expect(':');
        if ("data".equals(key)) {
          data = p.parseNumberArray();
        }
        else if ("shape".equals(key)) {
          shape = p.parseNumberArray();
        }
        else {
          p.skipValue();
        }
      }
      while (p.tryConsume(','));
      p.expect('}');
    }
    if (data == null || shape == null) {
      throw new MlException("response missing \"data\" or \"shape\"");
    }
    try {
      float[] dataArr = new float[data.size()];
      for (int i = 0; i < dataArr.length; i++) {
        dataArr[i] = data.get(i).floatValue();
      }
      long[] shapeArr = new long[shape.size()];
      for (int i = 0; i < shapeArr.length; i++) {
        double d = shape.get(i);
        if (d != Math.rint(d)) {
          throw new MlException("non-integral shape dim: " + d);
        }
        shapeArr[i] = (long) d;
      }
      return new MlTensor(dataArr, shapeArr);
    }
    catch (IllegalArgumentException e) {
      throw new MlException("invalid response tensor: " + e.getMessage(), e);
    }
  }

  private static String quote(String s) {
    StringBuilder sb = new StringBuilder(s.length() + 2);
    sb.append('"');
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '"':
          sb.append("\\\"");
          break;
        case '\\':
          sb.append("\\\\");
          break;
        case '\n':
          sb.append("\\n");
          break;
        case '\r':
          sb.append("\\r");
          break;
        case '\t':
          sb.append("\\t");
          break;
        default:
          if (c < 0x20) {
            sb.append(String.format("\\u%04x", (int) c));
          }
          else {
            sb.append(c);
          }
      }
    }
    sb.append('"');
    return sb.toString();
  }

  /** Tiny recursive-descent JSON parser for the response schema. */
  private static final class Parser {
    private final String s;
    private int pos;

    Parser(String s) {
      this.s = s;
    }

    private void skipWs() {
      while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
        pos++;
      }
    }

    void expect(char c) throws MlException {
      skipWs();
      if (pos >= s.length() || s.charAt(pos) != c) {
        throw new MlException("expected '" + c + "' at offset " + pos);
      }
      pos++;
    }

    boolean tryConsume(char c) {
      skipWs();
      if (pos < s.length() && s.charAt(pos) == c) {
        pos++;
        return true;
      }
      return false;
    }

    String parseString() throws MlException {
      expect('"');
      StringBuilder sb = new StringBuilder();
      while (true) {
        if (pos >= s.length()) {
          throw new MlException("unterminated string");
        }
        char c = s.charAt(pos++);
        if (c == '"') {
          return sb.toString();
        }
        if (c == '\\') {
          if (pos >= s.length()) {
            throw new MlException("unterminated escape");
          }
          char e = s.charAt(pos++);
          switch (e) {
            case '"':
            case '\\':
            case '/':
              sb.append(e);
              break;
            case 'n':
              sb.append('\n');
              break;
            case 'r':
              sb.append('\r');
              break;
            case 't':
              sb.append('\t');
              break;
            case 'u':
              if (pos + 4 > s.length()) {
                throw new MlException("bad unicode escape");
              }
              sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
              pos += 4;
              break;
            default:
              throw new MlException("bad escape '\\" + e + "'");
          }
        }
        else {
          sb.append(c);
        }
      }
    }

    List<Double> parseNumberArray() throws MlException {
      List<Double> out = new ArrayList<>();
      expect('[');
      if (!tryConsume(']')) {
        do {
          out.add(parseNumber());
        }
        while (tryConsume(','));
        expect(']');
      }
      return out;
    }

    private double parseNumber() throws MlException {
      skipWs();
      int start = pos;
      while (pos < s.length()) {
        char c = s.charAt(pos);
        if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
          pos++;
        }
        else {
          break;
        }
      }
      if (pos == start) {
        throw new MlException("expected number at offset " + pos);
      }
      try {
        return Double.parseDouble(s.substring(start, pos));
      }
      catch (NumberFormatException e) {
        throw new MlException("bad number '" + s.substring(start, pos) + "'", e);
      }
    }

    void skipValue() throws MlException {
      skipWs();
      if (pos >= s.length()) {
        throw new MlException("unexpected end of JSON");
      }
      char c = s.charAt(pos);
      if (c == '"') {
        parseString();
      }
      else if (c == '{') {
        expect('{');
        if (!tryConsume('}')) {
          do {
            parseString();
            expect(':');
            skipValue();
          }
          while (tryConsume(','));
          expect('}');
        }
      }
      else if (c == '[') {
        expect('[');
        if (!tryConsume(']')) {
          do {
            skipValue();
          }
          while (tryConsume(','));
          expect(']');
        }
      }
      else if (s.startsWith("true", pos)) {
        pos += 4;
      }
      else if (s.startsWith("false", pos)) {
        pos += 5;
      }
      else if (s.startsWith("null", pos)) {
        pos += 4;
      }
      else {
        parseNumber();
      }
    }
  }
}
