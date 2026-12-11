package aces.webctrl.airflow;
import java.io.*;
import java.util.*;
import javax.servlet.*;
import javax.servlet.annotation.*;
import javax.servlet.http.*;
import com.controlj.green.addonsupport.*;
import com.controlj.green.addonsupport.access.*;
import com.controlj.green.addonsupport.access.node.*;
/**
 * Backend for the Airflow Parameter Updater. The user interface is static content under {@code root/webapp}.
 * <p>
 * All requests are POST requests to {@code api} with an {@code action} parameter:
 * <ul>
 *   <li>{@code root} - describes the root of the geographic tree.</li>
 *   <li>{@code children} - lists the areas and equipment directly beneath {@code path}.</li>
 *   <li>{@code export} - downloads a CSV document with the current parameters of equipment beneath the {@code loc} selections.</li>
 *   <li>{@code import} - applies an uploaded CSV {@code file} to equipment beneath the {@code loc} selections.
 *       The {@code dryRun} flag previews the changes without writing anything.</li>
 * </ul>
 * Malformed requests are answered with an HTTP error status. Problems with the content of an import (no usable rows,
 * ambiguous tags, a failed write) are answered with status 200 and {@code status:"error"}, along with the same detail as a successful import.
 * <p>
 * NOTE:
 * If the uploaded file size is very large, the server could run out of memory, so uploads and row counts are bounded.
 */
@MultipartConfig(maxFileSize = Main.MAX_UPLOAD_BYTES, maxRequestSize = Main.MAX_UPLOAD_BYTES+1048576L)
public class Main extends HttpServlet {
  static final long MAX_UPLOAD_BYTES = 10L*1024L*1024L;
  private static final int MAX_ROWS = 50000;
  private static final String TOO_LARGE = "The uploaded file is too large. The limit is "+(MAX_UPLOAD_BYTES/1048576L)+" MB.";
  @Override protected void doGet(final HttpServletRequest req, final HttpServletResponse res) throws ServletException, IOException {
    res.setHeader("Allow", "POST");
    fail(res, 405, "This endpoint only accepts POST requests.");
  }
  @Override protected void doPost(final HttpServletRequest req, final HttpServletResponse res) throws ServletException, IOException {
    //The client sends UTF-8, but the container assumes ISO-8859-1 unless told otherwise.
    //This must happen before any parameter is read, or non-ASCII location paths will not resolve.
    req.setCharacterEncoding("UTF-8");
    //Browsers will not attach custom headers to cross-site form submissions, so this blocks CSRF attacks.
    if (!"XMLHttpRequest".equals(req.getHeader("X-Requested-With"))){
      fail(res, 403, "Missing required request header.");
      return;
    }
    try{
      final String action = req.getParameter("action");
      if (action==null){
        final String type = req.getContentType();
        if (type!=null && type.toLowerCase(Locale.ROOT).startsWith("multipart/")){
          //The container discards multipart requests which exceed the configured size limit
          fail(res, 413, TOO_LARGE);
        }else{
          fail(res, 400, "No action was specified.");
        }
        return;
      }
      switch (action){
        case "root":
          root(req, res);
          break;
        case "children":
          children(req, res);
          break;
        case "export":
          export(req, res);
          break;
        case "import":
          importCSV(req, res);
          break;
        default:
          fail(res, 400, "Unknown action.");
      }
    }catch(Exception e){
      log(e);
      if (!res.isCommitted()){
        res.reset();
        fail(res, 500, "An unexpected error occurred: "+e);
      }
    }
  }
  //-------------------------------------------------------------------------------------------------------------------
  //  Geographic tree
  //-------------------------------------------------------------------------------------------------------------------
  private void root(final HttpServletRequest req, final HttpServletResponse res) throws Exception {
    final String[] arr = getConnection(req).runReadAction(FieldAccessFactory.newDisabledFieldAccess(), new ReadActionResult<String[]>(){
      public String[] execute(SystemAccess sys) throws Exception {
        final Location geo = sys.getGeoRoot();
        return new String[]{geo.getPersistentLookupString(true), geo.getDisplayName()};
      }
    });
    final JsonWriter json = new JsonWriter().object();
    json.field("path", arr[0]).field("name", arr[1]).field("type", "root");
    send(res, json.endObject());
  }
  private void children(final HttpServletRequest req, final HttpServletResponse res) throws Exception {
    final String path = req.getParameter("path");
    if (path==null || path.isEmpty()){
      fail(res, 400, "No path was specified.");
      return;
    }
    final List<String[]> list = getConnection(req).runReadAction(FieldAccessFactory.newDisabledFieldAccess(), new ReadActionResult<List<String[]>>(){
      public List<String[]> execute(SystemAccess sys) throws Exception {
        final Location loc;
        try{
          loc = sys.getTree(SystemTree.Geographic).resolve(path);
        }catch(Exception e){
          return null;
        }
        final List<String[]> ret = new ArrayList<String[]>();
        if (loc.getType()!=LocationType.Equipment){
          for (Location x:loc.getChildren()){
            final LocationType t = x.getType();
            if (t==LocationType.Area){
              ret.add(new String[]{x.getPersistentLookupString(true), x.getDisplayName(), "area"});
            }else if (t==LocationType.Equipment){
              ret.add(new String[]{x.getPersistentLookupString(true), x.getDisplayName(), "equipment"});
            }
          }
        }
        return ret;
      }
    });
    if (list==null){
      fail(res, 404, "Unable to resolve location on the geographic tree.");
      return;
    }
    final JsonWriter json = new JsonWriter().object().key("children").array();
    for (String[] s:list){
      json.object().field("path", s[0]).field("name", s[1]).field("type", s[2]).endObject();
    }
    send(res, json.endArray().endObject());
  }
  //-------------------------------------------------------------------------------------------------------------------
  //  Export
  //-------------------------------------------------------------------------------------------------------------------
  private void export(final HttpServletRequest req, final HttpServletResponse res) throws Exception {
    final Collection<String> locs = getSelections(req);
    if (locs.isEmpty()){
      fail(res, 400, "You have not made any search selections on the geographic tree.");
      return;
    }
    final StringBuilder sb = new StringBuilder(4096);
    sb.append("Tag Name");
    for (Param p:Param.ALL){
      sb.append(',').append(p.title);
    }
    sb.append('\n');
    final int[] counts = new int[3]; //{rows, unresolved locations, equipment skipped because values could not be read}
    final Set<String> seen = new HashSet<String>();
    getConnection(req).runReadAction(FieldAccessFactory.newDisabledFieldAccess(), new ReadAction(){
      public void execute(SystemAccess sys) throws Exception {
        final Tree geo = sys.getTree(SystemTree.Geographic);
        for (String s:locs){
          final Location loc;
          try{
            loc = geo.resolve(s);
          }catch(Exception e){
            ++counts[1];
            continue;
          }
          exportWalk(loc, sb, counts, seen);
        }
      }
    });
    res.setContentType("text/csv");
    res.setCharacterEncoding("UTF-8");
    res.setHeader("Content-Disposition", "attachment;filename=\"AirflowParams.csv\"");
    res.setHeader("X-Row-Count", Integer.toString(counts[0]));
    res.setHeader("X-Unresolved-Count", Integer.toString(counts[1]));
    res.setHeader("X-Skipped-Count", Integer.toString(counts[2]));
    //The byte-order mark makes Excel read the file as UTF-8 instead of the legacy code page, which would corrupt non-ASCII names.
    //The importer ignores it.
    res.getWriter().print('﻿');
    res.getWriter().print(sb);
  }
  /**
   * Quotes a CSV cell if necessary.
   * @param always whether to quote even if the text is plain.
   */
  private static String csv(String s, boolean always){
    if (always || s.indexOf(',')>=0 || s.indexOf('"')>=0 || s.indexOf('\n')>=0 || s.indexOf('\r')>=0){
      return '"'+s.replace("\"", "\"\"")+'"';
    }
    return s;
  }
  private static void exportWalk(Location loc, StringBuilder sb, int[] counts, Set<String> seen) throws Exception {
    final LocationType t = loc.getType();
    if (t==LocationType.Area || t==LocationType.System){
      for (Location l:loc.getChildren()){
        exportWalk(l, sb, counts, seen);
      }
    }else if (t==LocationType.Equipment){
      if (!seen.add(loc.getPersistentLookupString(true))){
        return; //Overlapping selections
      }
      final Node[] nodes = findMicroblock(loc);
      if (nodes!=null){
        final StringBuilder row = new StringBuilder();
        row.append(csv(loc.getDisplayName(), true));
        try{
          for (Node n:nodes){
            final String v = n.getValue();
            row.append(',').append(v==null ? "" : csv(v, false));
          }
        }catch(Exception e){
          ++counts[2]; //For example, the value may not have been uploaded from the controller yet
          return;
        }
        sb.append(row).append('\n');
        ++counts[0];
      }
    }
  }
  //-------------------------------------------------------------------------------------------------------------------
  //  Import
  //-------------------------------------------------------------------------------------------------------------------
  private void importCSV(final HttpServletRequest req, final HttpServletResponse res) throws Exception {
    final Collection<String> locs = getSelections(req);
    if (locs.isEmpty()){
      fail(res, 400, "You have not made any search selections on the geographic tree.");
      return;
    }
    final boolean dryRun = Boolean.parseBoolean(req.getParameter("dryRun"));
    //Parse the uploaded document
    final Part file;
    try{
      file = req.getPart("file");
    }catch(IllegalStateException e){
      fail(res, 413, TOO_LARGE);
      return;
    }catch(ServletException e){
      fail(res, 400, "The request did not contain an uploaded file.");
      return;
    }
    if (file==null || file.getSize()==0){
      fail(res, 400, "Please choose a CSV file to import.");
      return;
    }
    final List<CsvParser.Row> rows;
    try(InputStream in = file.getInputStream()){
      rows = CsvParser.parse(new StringReader(CsvParser.decode(in.readAllBytes())), MAX_ROWS);
    }catch(IllegalArgumentException e){
      fail(res, 400, e.getMessage());
      return;
    }
    final Scan scan = new Scan();
    boolean first = true;
    for (CsvParser.Row row:rows){
      final boolean header = first && Airflow.looksLikeHeader(row.cells);
      first = false;
      if (header){
        continue;
      }
      try{
        final Airflow air = Airflow.parse(row.line, row.cells);
        final Airflow prev = scan.tags.putIfAbsent(air.key, air);
        if (prev==null){
          scan.rows.add(air);
        }else{
          scan.skipped.add(new String[]{Integer.toString(row.line), "Duplicate tag \""+air.tag+"\" (already specified on row "+prev.line+")."});
        }
      }catch(IllegalArgumentException e){
        scan.skipped.add(new String[]{Integer.toString(row.line), e.getMessage()});
      }
    }
    if (scan.rows.isEmpty()){
      sendResult(res, scan, dryRun, false, "error", "The uploaded CSV document does not contain any usable rows.");
      return;
    }
    //Search the geographic tree for matching equipment
    final SystemConnection syscon = getConnection(req);
    syscon.runReadAction(FieldAccessFactory.newDisabledFieldAccess(), new ReadAction(){
      public void execute(SystemAccess sys) throws Exception {
        final Tree geo = sys.getTree(SystemTree.Geographic);
        for (String s:locs){
          final Location loc;
          try{
            loc = geo.resolve(s);
          }catch(Exception e){
            ++scan.unresolved;
            continue;
          }
          scan.walk(loc);
        }
      }
    });
    if (scan.unresolved>0){
      scan.warnings.add("Unable to resolve "+scan.unresolved+" selected location(s) on the geographic tree.");
    }
    //A tag which matches multiple pieces of equipment is ambiguous, so nothing is changed in that case
    final Map<Airflow,List<Change>> groups = new LinkedHashMap<Airflow,List<Change>>();
    for (Change c:scan.changes){
      List<Change> list = groups.get(c.air);
      if (list==null){
        groups.put(c.air, list = new ArrayList<Change>());
      }
      list.add(c);
    }
    for (List<Change> list:groups.values()){
      if (list.size()>1){
        scan.duplicates.add(list);
      }
    }
    if (!scan.duplicates.isEmpty()){
      sendResult(res, scan, dryRun, false, "error", "No changes were made because some tags matched more than one piece of equipment. Make the selections on the geographic tree more restrictive.");
      return;
    }
    int modified = 0;
    for (Change c:scan.changes){
      if (c.modified()){
        ++modified;
      }
    }
    //Write parameter values
    boolean applied = false;
    if (!dryRun && modified>0){
      try{
        syscon.runWriteAction(FieldAccessFactory.newFieldAccess(), "Airflow Parameter Updater: updating airflow microblock parameters of "+modified+" piece(s) of equipment.", new WriteAction(){
          public void execute(WritableSystemAccess sys) throws Exception {
            for (Change c:scan.changes){
              for (Param p:Param.ALL){
                if (c.differs(p)){
                  try{
                    c.nodes[p.ordinal()].setValue(c.air.values[p.ordinal()]);
                  }catch(Exception e){
                    throw new WriteFailure("Unable to set \""+p.title+"\" on \""+c.path+"\": "+rootMessage(e));
                  }
                }
              }
            }
          }
        });
        applied = true;
        //Keep a record of the old values, so a mistaken import can be reverted by hand
        String user = null;
        try{
          user = syscon.getOperator().getLoginName();
        }catch(Exception e){
          user = req.getRemoteUser();
        }
        for (Change c:scan.changes){
          if (c.modified()){
            final StringBuilder sb = new StringBuilder();
            sb.append("Import by ").append(user==null ? "unknown user" : user).append(": \"").append(c.path).append('"');
            for (Param p:Param.ALL){
              if (c.differs(p)){
                sb.append(' ').append(p.refName).append(' ').append(c.old[p.ordinal()]).append("->").append(c.air.values[p.ordinal()]).append(';');
              }
            }
            logLine(sb.toString());
          }
        }
      }catch(Exception e){
        log(e);
        sendResult(res, scan, dryRun, false, "error", "The changes could not be written. "+rootMessage(e)+" Run a preview to check the current values.");
        return;
      }
    }
    final String msg;
    if (scan.changes.isEmpty()){
      msg = "None of the tags in the CSV document matched equipment in the selected locations.";
    }else if (modified==0){
      msg = "All matched equipment already has the specified values, so there is nothing to change.";
    }else if (dryRun){
      msg = modified+" of "+scan.changes.size()+" matched equipment would be modified.";
    }else{
      msg = "Updated "+modified+" of "+scan.changes.size()+" matched equipment.";
    }
    sendResult(res, scan, dryRun, applied, "ok", msg);
  }
  /**
   * Accumulates the state of an import operation.
   */
  private static final class Scan {
    /** Valid CSV rows in document order. */
    final List<Airflow> rows = new ArrayList<Airflow>();
    /** Valid CSV rows indexed by lower-case tag. */
    final Map<String,Airflow> tags = new HashMap<String,Airflow>();
    /** Rows which could not be used: {line, reason}. */
    final List<String[]> skipped = new ArrayList<String[]>();
    final List<Change> changes = new ArrayList<Change>();
    final List<String> warnings = new ArrayList<String>();
    /** Groups of changes where one tag matched multiple pieces of equipment. */
    final List<List<Change>> duplicates = new ArrayList<List<Change>>();
    /** Equipment already visited, so overlapping selections cannot make a tag appear to match twice. */
    final Set<String> seen = new HashSet<String>();
    int scanned = 0;
    int unresolved = 0;
    void walk(Location loc) throws Exception {
      final LocationType t = loc.getType();
      if (t==LocationType.Area || t==LocationType.System){
        for (Location l:loc.getChildren()){
          walk(l);
        }
      }else if (t==LocationType.Equipment){
        if (!seen.add(loc.getPersistentLookupString(true))){
          return;
        }
        ++scanned;
        final Airflow air = tags.get(loc.getDisplayName().trim().toLowerCase(Locale.ROOT));
        if (air!=null){
          final String path = loc.getRelativeDisplayPath(null);
          final Node[] nodes = findMicroblock(loc);
          if (nodes==null){
            warnings.add("Matched equipment \""+path+"\" does not contain an airflow microblock.");
          }else{
            final String[] old = new String[Param.COUNT];
            try{
              for (int i=0;i<Param.COUNT;++i){
                old[i] = nodes[i].getValue();
              }
              changes.add(new Change(air, path, nodes, old));
            }catch(Exception e){
              warnings.add("Unable to read the current parameter values of \""+path+"\": "+rootMessage(e));
            }
          }
        }
      }
    }
  }
  private static void sendResult(HttpServletResponse res, Scan scan, boolean dryRun, boolean applied, String status, String message) throws IOException {
    final Set<Airflow> matched = new HashSet<Airflow>();
    for (Change c:scan.changes){
      matched.add(c.air);
    }
    final JsonWriter json = new JsonWriter().object();
    json.field("status", status).field("dryRun", dryRun).field("applied", applied).field("message", message);
    json.key("stats").object();
    json.field("rows", scan.rows.size());
    json.field("scanned", scan.scanned);
    json.field("matched", scan.changes.size());
    json.field("unmatched", scan.rows.size()-matched.size());
    json.field("skipped", scan.skipped.size());
    json.endObject();
    json.key("changes").array();
    if (scan.duplicates.isEmpty() && "ok".equals(status)){
      for (Change c:scan.changes){
        json.object().field("tag", c.air.tag).field("path", c.path).key("values").array();
        for (Param p:Param.ALL){
          json.object().field("old", c.old[p.ordinal()]).field("new", c.air.values[p.ordinal()]).field("changed", c.differs(p)).endObject();
        }
        json.endArray().endObject();
      }
    }
    json.endArray();
    json.key("duplicates").array();
    for (List<Change> list:scan.duplicates){
      json.object().field("tag", list.get(0).air.tag).key("paths").array();
      for (Change c:list){
        json.value(c.path);
      }
      json.endArray().endObject();
    }
    json.endArray();
    json.key("unmatched").array();
    for (Airflow air:scan.rows){
      if (!matched.contains(air)){
        json.value(air.tag);
      }
    }
    json.endArray();
    json.key("skipped").array();
    for (String[] s:scan.skipped){
      json.object().field("row", Long.parseLong(s[0])).field("reason", s[1]).endObject();
    }
    json.endArray();
    json.key("warnings").array();
    for (String s:scan.warnings){
      json.value(s);
    }
    json.endArray();
    send(res, json.endObject());
  }
  //-------------------------------------------------------------------------------------------------------------------
  //  Helpers
  //-------------------------------------------------------------------------------------------------------------------
  /**
   * Locates the parameter nodes of the airflow microblock (node type 270) contained in the given equipment.
   * @return nodes indexed by {@link Param#ordinal()}, or {@code null} if the equipment does not contain a complete airflow microblock.
   */
  private static Node[] findMicroblock(Location equipment) throws Exception {
    for (Location l:equipment.getChildren()){
      try{
        if (!"270".equals(l.toNode().eval(".node-type"))){
          continue;
        }
      }catch(Exception e){
        continue; //Not accessible to this operator, or has no readable node type
      }
      for (Location a:l.getChildren()){
        if ("flow_tab".equals(a.getReferenceName())){
          final Node[] nodes = new Node[Param.COUNT];
          for (Node n:a.toNode().getChildren()){
            final Param p = Param.forRefName(n.getReferenceName());
            if (p!=null){
              nodes[p.ordinal()] = n;
            }
          }
          boolean complete = true;
          for (Node n:nodes){
            complete&=n!=null;
          }
          if (complete){
            return nodes;
          }
          break;
        }
      }
    }
    return null;
  }
  /** Raised inside a write action to explain which update failed. */
  private static final class WriteFailure extends Exception {
    private static final long serialVersionUID = 1L;
    WriteFailure(String message){
      super(message);
    }
  }
  /**
   * WebCTRL wraps failures several layers deep (for example, ActionExecutionException around InvalidValueException),
   * and the innermost message is the one which explains what actually went wrong.
   */
  private static String rootMessage(Throwable t){
    String msg = null;
    Throwable x = t;
    for (int i=0;x!=null && i<16;++i,x=x.getCause()){
      final String m = x.getMessage();
      if (m!=null && !m.isEmpty()){
        msg = m;
      }
    }
    return msg==null ? t.toString() : msg;
  }
  private static SystemConnection getConnection(HttpServletRequest req) throws Exception {
    return DirectAccess.getDirectAccess().getUserSystemConnection(req);
  }
  /**
   * @return distinct, non-empty geographic tree selections sent by the client.
   */
  private static Collection<String> getSelections(HttpServletRequest req){
    final String[] arr = req.getParameterValues("loc");
    final LinkedHashSet<String> set = new LinkedHashSet<String>();
    if (arr!=null){
      for (String s:arr){
        if (s!=null && !s.isEmpty()){
          set.add(s);
        }
      }
    }
    return set;
  }
  private static void send(HttpServletResponse res, JsonWriter json) throws IOException {
    res.setContentType("application/json");
    res.setCharacterEncoding("UTF-8");
    res.getWriter().print(json);
  }
  private static void fail(HttpServletResponse res, int code, String message) throws IOException {
    res.setStatus(code);
    send(res, new JsonWriter().object().field("status", "error").field("message", message).endObject());
  }
  private static void log(Throwable t){
    try{
      AddOnInfo.getAddOnInfo().getDateStampLogger().println(t);
    }catch(Throwable ignored){
      t.printStackTrace();
    }
  }
  private static void logLine(String s){
    try{
      AddOnInfo.getAddOnInfo().getDateStampLogger().println(s);
    }catch(Throwable ignored){
      System.err.println(s);
    }
  }
}
