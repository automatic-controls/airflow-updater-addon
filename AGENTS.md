# Notes for AI agents and developers

User-facing documentation lives in [README.md](README.md). This file is for people and agents who work on the code.

## Project layout

```
src/aces/webctrl/airflow/
  Main.java         JSON API servlet (mapped to /api); all requests are POST + X-Requested-With header
  Param.java        the six airflow parameters (CSV column order, microblock node names)
  Airflow.java      one validated CSV row
  Change.java       pending update to one microblock (current vs. new values)
  CsvParser.java    RFC 4180 style CSV reader
  JsonWriter.java   minimal JSON builder
  CacheFilter.java  forces revalidation of static files
root/
  info.xml
  webapp/
    index.html      user interface (served as the welcome file)
    app.css         styling (light and dark themes)
    app.js          tree, file handling, and result rendering
    WEB-INF/web.xml
```

The user interface is static content: it can be edited and reloaded without touching Java, and it has no external dependencies (icons are an inline SVG sprite), so it works on isolated networks.

## Building

`Utility.bat forge` (the shared add-on dev script) compiles, packs, and signs `AirflowUpdater.addon`. Each `.java` file is compiled individually with `--release 11`, so no source file may rely on another being compiled in the same invocation.

## API (`POST api`)

| `action` | Parameters | Response |
|---|---|---|
| `root` | | `{path, name, type}` of the geographic root |
| `children` | `path` | `{children:[{path, name, type}]}` where `type` is `area` or `equipment` |
| `export` | `loc` (repeatable) | CSV attachment (UTF-8 with a byte-order mark); `X-Row-Count`, `X-Unresolved-Count` and `X-Skipped-Count` (equipment whose values could not be read) headers |
| `import` | `loc` (repeatable), `file`, `dryRun` | `{status, dryRun, applied, message, stats, changes, duplicates, unmatched, skipped, warnings}` |

Malformed requests (missing header, no selection, no file, oversize upload, unknown action) are answered with an HTTP error code and `{status:"error", message}`. Problems with the CSV content (no usable rows, ambiguous tags, a failed write) are answered with HTTP 200 and `status:"error"` together with the same `stats`, `skipped`, `duplicates` and `warnings` detail as a successful import, so the page can explain what went wrong.

## Things that are easy to get wrong

- **Request encoding:** Tomcat assumes ISO-8859-1. `Main.doPost` calls `req.setCharacterEncoding("UTF-8")` before reading any parameter. Reading a parameter first breaks non-ASCII location paths, for both urlencoded and multipart requests.
- **CSRF guard:** every request must carry `X-Requested-With: XMLHttpRequest`. The front end's `request()` helper adds it.
- **Tree semantics:** the geographic tree is deliberately a plain nested list of checkbox and disclosure buttons (`aria-expanded` on the name button), not `role="tree"`, because that role promises a full keyboard model. `app.js` adds arrow-key navigation on top (Up/Down/Home/End move between rows, Right/Left open, close or change level, Space toggles the checkbox). If you adopt the ARIA tree pattern, move focus management to the rows instead.
- **Results focus:** after every preview or apply the `#results` region is focused by script (it is `tabindex=-1` with no outline), because the button that triggered the run may have been replaced.
- **Airflow microblock:** equipment child with node type `270` (`.node-type`), containing a `flow_tab` whose child nodes have the reference names listed in `Param.java`. Equipment without all six is ignored (with a warning during import).
- **Nodes across actions:** `Node` objects captured in a read action remain valid in the later write action.
- **Writes are all-or-nothing:** `runWriteAction` commits only after the action returns, so an exception part-way through writes nothing.
- **Parameter values:** exports contain values as WebCTRL stores them (for example `550.0`). The importer accepts `-?\d{1,9}(\.0*)?`, treats empty and negative cells as "leave unchanged", and compares numerically, so unchanged values are not rewritten.
- **Header detection:** the first row is skipped as a header only when every non-empty cell after the tag is non-numeric.
- **Audit trail:** each applied import writes one add-on log line per modified equipment (user, path, `reference name old->new`) in addition to the WebCTRL audit entry.

## Testing

There is no test suite in the repository. The code was checked with throwaway harnesses: unit tests for `CsvParser`, `Airflow` and `JsonWriter`; a proxy-based fake of `Location`/`Node` to exercise `Main`'s scanning and export walk; and the real `Main` servlet in an embedded Tomcat for the HTTP behavior (status codes, multipart limits, encoding). `Location`, `Node` and the WebCTRL exception types cannot be constructed outside WebCTRL, so anything that needs real equipment has to be verified against a running server.

For UI work, serve `root/webapp` with a small mock of the JSON API above, and check light and dark themes, a narrow window (under 960px, where the layout becomes one column), and the stale-result and ambiguous-tag states.
