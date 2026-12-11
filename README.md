# Airflow Parameter Updater

---
> **WebCTRL** is a trademark of Automated Logic Corporation. Any other trademarks mentioned herein are the property of their respective owners.
---

## Overview

A WebCTRL add-on which bulk-updates the parameters of airflow microblocks (VAV boxes) from a CSV file.

1. Select areas / equipment on the geographic tree to restrict the search space.
2. Choose a CSV file. Each row's **Tag Name** is matched (case-insensitive) to the display name of equipment beneath the selections.
3. **Preview changes** to see exactly what would be written (current → new values) without saving anything, then click **Apply these changes**. (**Import & apply** applies the file immediately, without a preview.)

**Export current values** writes a CSV of the selected locations in the correct format, ready to edit and import again.

---

## :rocket: Installation

1. If signed add-ons are required, copy the authenticating certificate [*ACES.cer*](https://github.com/automatic-controls/addon-dev-script/blob/main/ACES.cer?raw=true) to the `./programdata/addons` directory of your *WebCTRL* installation folder.
2. Install [*AirflowUpdater.addon*](https://github.com/automatic-controls/airflow-updater-addon/releases/latest/download/AirflowUpdater.addon) using the *WebCTRL* interface.
3. Open the add-on's main page, `/AirflowUpdater/` on your WebCTRL server (for example, `https://your-server/AirflowUpdater/`). Only administrators can use the add-on.

---

## CSV format

| Tag Name | Manufacturer Specified Airflow | Cooling Max Airflow | Occupied Min Airflow | Heating Max Airflow | Auxiliary Heat Min Airflow | Unoccupied Min Airflow |
|---|---|---|---|---|---|---|

- All 7 columns must be present, in this order. Values are whole numbers (cfm). Spreadsheet-style `1500.0` is accepted; other fractions are rejected.
- An empty cell, or a negative number, leaves that parameter unchanged.
- A header row is optional. The first row is skipped as a header only if every non-empty cell after the tag name is text, so a data row containing a typo is reported instead of being mistaken for a header. UTF-8 (with or without a byte-order mark) is expected, and Windows-1252 files are accepted. Exports include a byte-order mark so Excel displays non-ASCII names correctly.
- If a tag matches more than one piece of equipment, the whole import is cancelled (nothing is written) and the clashing equipment is listed.
- Rows which cannot be used are skipped and reported with their row number and the reason.
- Every applied import is recorded in the add-on log (one line per modified equipment: the user, the equipment path, and each `reference name old->new`), so a change can be reverted by hand. WebCTRL's own audit log also records the write.

## Requirements and limits

- Administrators only.
- Comma-delimited CSV only. Files are limited to 10 MB and 50,000 rows.
- Only equipment that contains a complete airflow microblock (node type 270 with all six parameters) is exported or updated. A tag that matches other equipment produces a warning.
- Changes are written in a single WebCTRL write action, so a failure part-way through writes nothing.
