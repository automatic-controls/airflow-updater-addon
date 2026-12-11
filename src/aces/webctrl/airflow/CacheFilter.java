package aces.webctrl.airflow;
import java.io.*;
import javax.servlet.*;
import javax.servlet.http.*;
/**
 * Forces browsers to revalidate static resources so users always see the latest UI after an add-on update.
 * Also disables content-type sniffing, so uploaded or exported data is never interpreted as a script.
 */
public class CacheFilter extends HttpFilter {
  @Override
  public void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws IOException, ServletException {
    res.setHeader("Cache-Control", "no-cache");
    res.setHeader("X-Content-Type-Options", "nosniff");
    chain.doFilter(req, res);
  }
}
