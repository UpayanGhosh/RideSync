# BRouter source dependency

Unmodified routing-engine source modules from https://github.com/abrensch/brouter,
commit `29898106b555e342ff3ade7ae3e9c1ae6644a43b` (retrieved 2026-10-25).
MIT licence: `LICENSE`. These sources allow routing locally without a paid API.

The core, mapaccess, util, expressions and codec main sources form the Android
dependency. The map-creator source and upstream Dreieich test data are used only
by the JVM fixture generator; they are not part of the app's runtime dependency.
The road fixture originates from OpenStreetMap; © OpenStreetMap contributors,
ODbL: https://www.openstreetmap.org/copyright . It is test data, not a current
navigation map. Upstream profile/lookup assets retain their original licence.

The application still needs downloaded regional routing segments. Source code
alone is not worldwide road data. No public routing service is silently used.
