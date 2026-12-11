package aces.webctrl.airflow;
import java.util.*;
/**
 * Tiny streaming JSON builder. Handles commas and string escaping so the servlet code stays readable.
 */
final class JsonWriter {
  private final StringBuilder sb = new StringBuilder(1024);
  /** Each entry is {@code true} once the corresponding object/array has received an element. */
  private final ArrayDeque<Boolean> stack = new ArrayDeque<Boolean>();
  private boolean afterKey = false;
  private void separate(){
    if (afterKey){
      afterKey = false;
    }else if (!stack.isEmpty()){
      if (stack.pop()){
        sb.append(',');
      }
      stack.push(true);
    }
  }
  JsonWriter object(){
    separate();
    sb.append('{');
    stack.push(false);
    return this;
  }
  JsonWriter endObject(){
    stack.pop();
    sb.append('}');
    return this;
  }
  JsonWriter array(){
    separate();
    sb.append('[');
    stack.push(false);
    return this;
  }
  JsonWriter endArray(){
    stack.pop();
    sb.append(']');
    return this;
  }
  JsonWriter key(String key){
    separate();
    quote(key);
    sb.append(':');
    afterKey = true;
    return this;
  }
  JsonWriter value(String s){
    separate();
    if (s==null){
      sb.append("null");
    }else{
      quote(s);
    }
    return this;
  }
  JsonWriter value(long n){
    separate();
    sb.append(n);
    return this;
  }
  JsonWriter value(boolean b){
    separate();
    sb.append(b);
    return this;
  }
  JsonWriter field(String key, String value){
    return key(key).value(value);
  }
  JsonWriter field(String key, long value){
    return key(key).value(value);
  }
  JsonWriter field(String key, boolean value){
    return key(key).value(value);
  }
  private void quote(String s){
    sb.append('"');
    final int len = s.length();
    for (int i=0;i<len;++i){
      final char c = s.charAt(i);
      switch (c){
        case '"': sb.append("\\\""); break;
        case '\\': sb.append("\\\\"); break;
        case '\n': sb.append("\\n"); break;
        case '\r': sb.append("\\r"); break;
        case '\t': sb.append("\\t"); break;
        case '\b': sb.append("\\b"); break;
        case '\f': sb.append("\\f"); break;
        case '<': sb.append("\\u003c"); break; //Defensive: prevents "</script>" sequences if the output is ever embedded in HTML
        case 0x2028: sb.append("\\u2028"); break; //Line and paragraph separators are valid in JSON strings, but not in JavaScript string literals
        case 0x2029: sb.append("\\u2029"); break;
        default:
          if (c<0x20){
            sb.append(String.format("\\u%04x", (int)c));
          }else{
            sb.append(c);
          }
      }
    }
    sb.append('"');
  }
  @Override public String toString(){
    return sb.toString();
  }
}
