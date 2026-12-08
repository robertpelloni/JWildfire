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
  Secant — all three have near-coverage (see review below). The true gap is
  likely 0-2 formulas after per-formula math review.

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

| Apophysis | JWildfire near-coverage | Disposition |
|---|---|---|
| Moebius | `mobius`, `mobiusn`, `mobius3dwithinverse`, `mobiusdragon3d`, `mobiq`, `mobiqn`, `dc_moebiuslog`, `prepostmobius` | Compare the Apophysis-J Moebius parameterization against `MobiusFunc`; ingest only if the math differs materially. |
| Secant | `secant2` | Check whether Apophysis-J Secant is the base case of `Secant2Func`; if so, document the equivalence here — otherwise ingest a `SecantFunc`. |
| Move | `shift`, `hypershift`, plus the affine pre/post translation params | Pure translation: no formula ingestion needed. Note in preset docs that Apophysis "Move" maps to the affine transform. |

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
