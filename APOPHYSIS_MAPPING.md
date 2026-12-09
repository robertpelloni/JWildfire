# Apophysis-J Formula Mapping

Evidence-graded mapping between the apophysis-j formula set and JWildfire's
variation library, prepared for the planned mass ingestion (TODO:
"prepare ... for the mass ingestion of apophysis-j fractal formulas").
Verified from source 2026-12-08 (v1.0.62).

## Sources

- **apophysis-j:** `apophysis-j/plugins/org/apophysis/plugins/*Variation.java`
  — 41 formula plugins (the Apophysis-J port).
- **JWildfire:** `src/org/jwildfire/create/tina/variation/*Func.java`
  — 888 top-level variation funcs (plus `brush/`, `cost/`, `iflames/`,
  `mesh/` subpackages, not counted here).

## Where formulas actually go (correcting the TODO's framing)

`org.jwildfire.transform` is an **image transformer** package
(`AddBorderTransformer`, `AntiqueTransformer`, ...) — pixel operations on
rendered images, not fractal formulas. The formula home is
`org.jwildfire.create.tina.variation`: every formula is a `*Func` class
registered in `VariationFuncList.java`. Ingestion targets that list.

## Coverage summary

- **38 of 41** apophysis formulas share an exact (case-folded) name with a
  JWildfire `*Func`.
- **3** apophysis names have no exact JWildfire counterpart: Moebius, Move,
  Secant — dispositions resolved 2026-12-08 (v1.0.75, see the table below:
  two covered, one ingested as `SecantFunc`). True gap closed.

**Source-repo status (2026-12-08, v1.0.97):** with the ingest complete, the
apophysis-j standalone repo has been converted to an **archive/reference
module** (its `ARCHIVE.md` carries the disposition table and revival guide);
the GitHub repository-archive flag remains an owner action.

## Shared formulas (38, exact name match)

arch, bipolar, blade, boarders, butterfly, circlize, conic, cross, curve,
disc2, edisc, elliptic, escher, flower, foci, lazysusan, lissajous, loonie,
mandelbrot, modulus, ngon, oscilloscope, parabola, pie, polar2, popcorn2,
rays, scry, spirograph, split, square, stripes, tangent, twintrian, waffle,
wedgejulia, wedgesph, whorl

Matching rule: `XVariation.java` (apophysis-j) ↔ `XFunc.java` (JWildfire),
case-folded filename comparison. **Same name is NOT proof of same math** —
parameterizations diverge between Apophysis releases and ports; see the
ingestion checklist.

## Apophysis-only names (3) with near-coverage review

**Dispositions resolved 2026-12-08 (v1.0.75)** by direct source comparison:

| Apophysis | JWildfire near-coverage | Disposition (settled) |
|---|---|---|
| Moebius | `mobius`, `mobiusn`, `mobius3dwithinverse`, `mobiusdragon3d`, `mobiq`, `mobiqn`, `dc_moebiuslog`, `prepostmobius` | **Covered (superset), not ingested.** `MobiusFunc` implements the standard complex map z→(az+b)/(cz+d) with full complex coefficients (8 real params; real-coefficient case is the strict subset). The apophysis-j 4-param transcription deviates from the standard map — `fpx` uses `−a·y·d2` where the standard has `+`, and `fpy` uses `a·x·b·d2` where the standard has `(a·x+b)·d2` — which reads as port bugs, not a variant worth reproducing. |
| Secant | `secant2` | **Gap → INGESTED as `SecantFunc` (v1.0.75).** `Secant2Func`'s own comment calls it a "fixed version of secant": it rescales y by the amount and shifts by ±1. The original formula (x' += w·x; y' += 1/cos(w·\|z\|)) was missing and is now ported faithfully with a contract test. |
| Move | `shift`, `hypershift`, plus the affine pre/post translation params | **Covered by affine transform, not ingested.** `Move(x,y)` is exactly the additive translation weight·(x,y), which the xform's post-affine translation expresses as postX = w·x, postY = w·y. Documented for preset conversion tooling. |

### Same-name spot checks (2026-12-08)

- **Lazysusan:** exact structural equivalent (center offset, radius = amount = weight, spin + twist·(radius−r) rotation, radial rescale) — JWildfire's comment credits the Apophysis Plugin Pack.
- **Popcorn2:** exact equivalent (`x + x0·sin(tan(c·y))`, scaled by amount).
- **Butterfly:** same formula family; JWildfire folds the classic `v` weight into a documented constant (`wx = amount·4/√(3π)` per the source comment) where apophysis-j keeps `v` as a parameter. Compatible under v = 4/√(3π); noted as the one normalization difference found.

## Ingestion checklist (per formula)

1. Implement `*Func` in `org.jwildfire.create.tina.variation`, extending the
   standard variation base classes (`Abstract...Func` as appropriate).
2. Register it in `VariationFuncList.java` — the single registration point.
3. Preserve Apophysis XML parameter names where possible so community flame
   presets round-trip.
4. Side-by-side render comparison against Apophysis-J output for
   parameter-matched cases; record any differences in this file.
5. Update the tables above as ingestion lands.

## Caveats

- Name match ≠ math match: the 38 "shared" entries need spot-check
  parameterization review before claiming equivalence. Out of scope for this
  mapping pass; flagged for ingestion time.
- The 888 count is top-level `*Func.java` only; the subpackages hold more
  specialized funcs not counted here.
