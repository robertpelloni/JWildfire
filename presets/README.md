# VoC Engine Lab presets

Curated looks for the Engine Lab (VoCEnginePanel). Load one with the panel's
**Load preset** button. **Save preset** writes the same format.

## File format

Plain `java.util.Properties` text — diffable, hand-editable, and forward
compatible (unknown keys are ignored on load, so old presets keep working as
engines grow knobs).

```properties
# Comment lines describe the look
engine=Gray-Scott reaction-diffusion
param.Feed\ x1000=35
param.Kill\ x1000=60
```

| Key | Meaning |
| --- | --- |
| `engine` | Exact engine label as shown in the Engine Lab dropdown. Required. |
| `param.<label>` | Value for that engine's parameter row, as an integer. Optional — rows not named keep their defaults. |

Rules the loader enforces (`VoCEnginePanel.applyPreset`):

- **Spaces in keys must be escaped** (`param.Feed\ x1000`) — Java's
  `Properties.load` terminates a key at the first unescaped whitespace.
- Values are **clamped into the parameter's legal range** — a hand-edited
  preset can never push an engine past what its setter accepts.
- **Unparseable values are skipped** (the row keeps its previous value);
  one bad line never breaks the whole load.
- Float knobs are integer-scaled: `x1000` rows are thousandths (35 = 0.035),
  `x100` rows are hundredths (25 = 0.25), `x10` rows are tenths (20 = 2.0).

## The curated set

| Family | Presets |
| --- | --- |
| Elementary CA | `elementary-rule30` (chaos), `elementary-rule90` (Sierpinski), `elementary-rule110` (Turing-complete) |
| Cyclic CA | `cyclic-spirals` (16-state dense spirals), `cyclic-fast-waves` (8-state scrolls) |
| Gray-Scott | `gray-scott-coral`, `gray-scott-mitosis`, `gray-scott-worms` |
| Hodgepodge | `hodgepodge-bz` (BZ spiral waves) |
| Others (no knobs) | `conway-glider-soup`, `turing-patterns`, `lbm2d-obstacle`, `lorenz-butterfly`, `rossler-spiral` |
| Life 3D | `life3d-b56-s45` (classic), `life3d-crystal` (B12/S13 tendrils) |
| Boids | `boids-school` (aligned), `boids-clump` (cohesive), `boids-scatter` (separation) |
| Physarum | `physarum-highways` (transport network), `physarum-mesh` (fuzzy voronoi) |
| Particle Life | `particle-life-cells`, `particle-life-swarm`, `particle-life-3d-rotors` |
| SPH fluid | `sph-splash`, `sph-honey` |
| LBM 3D | `lbm3d-fast-stream`, `lbm3d-thick-ooze` |

Every shipped preset is validated by `VoCEnginePresetTest` (it must load
cleanly through the same parser the UI uses and round-trip through
export).

## Adding presets

Use **Save preset** (writes correct escaping for you), add a one-line comment
describing the look, and extend the table above. `tools/generate_presets.py`
holds the original curated set as data if you prefer regenerating.
