package aces.webctrl.airflow;
/**
 * The airflow microblock parameters which can be imported or exported, in CSV column order (after the tag name).
 */
enum Param {
  MAN_SPEC("flow_at_one_inch", "Manufacturer Specified Airflow"),
  COOL_MAX("max_cool", "Cooling Max Airflow"),
  OCC_MIN("occ_min", "Occupied Min Airflow"),
  HEAT_MAX("max_heat", "Heating Max Airflow"),
  AUX_HEAT_MIN("aux_min", "Auxiliary Heat Min Airflow"),
  UNOCC_MIN("unocc_min", "Unoccupied Min Airflow");
  /** Reference name of the node (within the microblock's {@code flow_tab}) which stores this parameter. */
  final String refName;
  /** Column title used in exported CSV files and in error messages. */
  final String title;
  static final Param[] ALL = values();
  static final int COUNT = ALL.length;
  private Param(String refName, String title){
    this.refName = refName;
    this.title = title;
  }
  /**
   * @return the parameter stored by a node with the given reference name, or {@code null} if there is none.
   */
  static Param forRefName(String refName){
    for (Param p:ALL){
      if (p.refName.equals(refName)){
        return p;
      }
    }
    return null;
  }
}
