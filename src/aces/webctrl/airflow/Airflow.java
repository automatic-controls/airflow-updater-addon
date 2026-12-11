package aces.webctrl.airflow;
import java.util.*;
import java.util.regex.*;
/**
 * Represents one valid data row from an uploaded CSV document.
 */
final class Airflow {
  /** Number of columns required in each row: the tag name followed by one column per parameter. */
  static final int COLUMNS = 1+Param.COUNT;
  private static final Pattern INTEGER = Pattern.compile("-?[0-9]{1,9}(\\.0*)?"); //Spreadsheets often write whole numbers as "1500.0"
  /** Row number from the CSV document (for error reporting). */
  final int line;
  /** Tag name exactly as it appeared in the CSV document. */
  final String tag;
  /** Lower-case tag name used for case-insensitive matching. */
  final String key;
  /** New parameter values indexed by {@link Param#ordinal()}. A {@code null} entry means the parameter should not be changed. */
  final String[] values = new String[Param.COUNT];
  private Airflow(int line, String tag){
    this.line = line;
    this.tag = tag;
    this.key = tag.toLowerCase(Locale.ROOT);
  }
  /**
   * Header rows (such as the one written by the exporter) contain only text where numbers are expected.
   * A row with at least one number is data, so a typo in a data row is reported instead of being mistaken for a header.
   */
  static boolean looksLikeHeader(String[] cells){
    boolean text = false;
    for (int i=1;i<cells.length;++i){
      final String s = cells[i].trim();
      if (s.isEmpty()){
        continue;
      }
      if (INTEGER.matcher(s).matches()){
        return false;
      }
      text = true;
    }
    return text;
  }
  /**
   * Cells are matched to parameters by position.
   * Empty cells and negative numbers mean "do not change this parameter".
   * @throws IllegalArgumentException with a user-friendly message if the row is not usable.
   */
  static Airflow parse(int line, String[] cells){
    final String tag = cells.length>0 ? cells[0].trim() : "";
    if (tag.isEmpty()){
      throw new IllegalArgumentException("The tag name is missing.");
    }
    if (cells.length<COLUMNS){
      throw new IllegalArgumentException("Expected "+COLUMNS+" columns, but found "+cells.length+".");
    }
    final Airflow air = new Airflow(line, tag);
    boolean any = false;
    for (Param p:Param.ALL){
      final String s = cells[p.ordinal()+1].trim();
      if (s.isEmpty()){
        continue;
      }
      if (!INTEGER.matcher(s).matches()){
        throw new IllegalArgumentException("\""+p.title+"\" must be a whole number, but was \""+(s.length()>24 ? s.substring(0,24)+"..." : s)+"\".");
      }
      final int dot = s.indexOf('.');
      final int n = Integer.parseInt(dot<0 ? s : s.substring(0, dot));
      if (n>=0){
        air.values[p.ordinal()] = Integer.toString(n);
        any = true;
      }
    }
    if (!any){
      throw new IllegalArgumentException("No parameter values were specified (every cell is empty or negative).");
    }
    return air;
  }
}
