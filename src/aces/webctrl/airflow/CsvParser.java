package aces.webctrl.airflow;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
/**
 * Minimal RFC 4180 style CSV parser.
 * Supports quoted fields (including embedded commas, quotes, and line breaks), CRLF/LF/CR line endings, and a leading byte-order mark.
 * Blank lines are skipped.
 */
final class CsvParser {
  /** A single non-blank record. */
  static final class Row {
    /** One-based line number where the record starts. */
    final int line;
    final String[] cells;
    Row(int line, String[] cells){
      this.line = line;
      this.cells = cells;
    }
  }
  /**
   * Decodes a document as UTF-8, falling back to Windows-1252 if it is not valid UTF-8.
   * Excel's plain "CSV (Comma delimited)" format uses the legacy code page, while "CSV UTF-8" uses UTF-8.
   */
  static String decode(byte[] bytes){
    try{
      return StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString();
    }catch(CharacterCodingException e){
      return new String(bytes, Charset.forName("windows-1252"));
    }
  }
  /**
   * @param maxRows the maximum number of records to accept.
   * @throws IllegalArgumentException if the document contains more than {@code maxRows} records.
   */
  static List<Row> parse(Reader reader, int maxRows) throws IOException {
    final BufferedReader in = reader instanceof BufferedReader ? (BufferedReader)reader : new BufferedReader(reader);
    final List<Row> rows = new ArrayList<Row>();
    final List<String> cells = new ArrayList<String>();
    final StringBuilder sb = new StringBuilder();
    boolean quoted = false;
    boolean wasQuoted = false;
    int line = 1;
    int startLine = 1;
    int c = in.read();
    if (c==0xFEFF){
      c = in.read();
    }
    while (true){
      final boolean eof = c==-1;
      if (!eof && quoted){
        if (c=='"'){
          in.mark(1);
          final int next = in.read();
          if (next=='"'){
            sb.append('"');
          }else{
            quoted = false;
            if (next!=-1){
              in.reset();
            }
          }
        }else{
          if (c=='\n'){
            ++line;
          }
          sb.append((char)c);
        }
      }else if (!eof && c!='\n' && c!='\r'){
        if (c==','){
          cells.add(sb.toString());
          sb.setLength(0);
          wasQuoted = false;
        }else if (c=='"' && !wasQuoted && sb.toString().isBlank()){
          sb.setLength(0); //Discard whitespace between the delimiter and the opening quote
          quoted = true;
          wasQuoted = true;
        }else{
          sb.append((char)c);
        }
      }else{
        //End of a record (or the end of the document)
        if (!eof || sb.length()>0 || !cells.isEmpty()){
          cells.add(sb.toString());
          if (!(cells.size()==1 && cells.get(0).trim().isEmpty())){
            if (rows.size()>=maxRows){
              throw new IllegalArgumentException("The CSV document contains more than "+maxRows+" rows.");
            }
            rows.add(new Row(startLine, cells.toArray(new String[0])));
          }
        }
        cells.clear();
        sb.setLength(0);
        quoted = false;
        wasQuoted = false;
        if (eof){
          break;
        }
        if (c=='\r'){
          in.mark(1);
          if (in.read()!='\n'){
            in.reset();
          }
        }
        ++line;
        startLine = line;
      }
      c = in.read();
    }
    return rows;
  }
}
