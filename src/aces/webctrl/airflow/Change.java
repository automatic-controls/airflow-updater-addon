package aces.webctrl.airflow;
import java.math.BigDecimal;
import com.controlj.green.addonsupport.access.node.*;
/**
 * Represents the parameter updates to be applied to a single airflow microblock.
 */
final class Change {
  final Airflow air;
  /** Display path of the equipment containing the microblock. */
  final String path;
  /** Nodes storing each parameter, indexed by {@link Param#ordinal()}. */
  final Node[] nodes;
  /** Current parameter values, indexed by {@link Param#ordinal()}. */
  final String[] old;
  Change(Airflow air, String path, Node[] nodes, String[] old){
    this.air = air;
    this.path = path;
    this.nodes = nodes;
    this.old = old;
  }
  /**
   * @return whether the CSV document specifies a value for the given parameter which differs from the current value.
   */
  boolean differs(Param p){
    final int i = p.ordinal();
    final String v = air.values[i];
    if (v==null){
      return false;
    }
    final String o = old[i]==null ? null : old[i].trim();
    if (o==null || o.isEmpty()){
      return true;
    }
    if (v.equals(o)){
      return false;
    }
    try{
      return new BigDecimal(v).compareTo(new BigDecimal(o))!=0;
    }catch(NumberFormatException e){
      return true;
    }
  }
  /**
   * @return whether any parameter value would be modified.
   */
  boolean modified(){
    for (Param p:Param.ALL){
      if (differs(p)){
        return true;
      }
    }
    return false;
  }
}
