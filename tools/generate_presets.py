#!/usr/bin/env python3
"""Generate the curated VoC Engine Lab presets/ directory (one-time scaffolding).

Properties files: keys with spaces MUST escape them (param.Feed\\ x1000) because
java.util.Properties.load terminates a key at the first unescaped whitespace.
"""
import os

PRESETS = [
    # --- cellular automata ---
    ("elementary-rule30.properties",
     "Wolfram rule 30: chaotic edge-of-chaos texture; the classic randomness-from-determinism demo.",
     "Elementary CA (1D)", {"Rule": 30}),
    ("elementary-rule90.properties",
     "Wolfram rule 90: clean Sierpinski triangle; XOR logic made visible.",
     "Elementary CA (1D)", {"Rule": 90}),
    ("elementary-rule110.properties",
     "Wolfram rule 110: class-4 complexity, Turing-complete gliders colliding on a quiescent background.",
     "Elementary CA (1D)", {"Rule": 110}),
    ("cyclic-spirals.properties",
     "Cyclic CA classic: 16 states, Moore neighborhood, threshold 3 - dense spirals and wave fronts.",
     "Cyclic CA", {"States": 16, "Threshold": 3, "Moore nbhd": 1}),
    ("cyclic-fast-waves.properties",
     "Fast, coarse waves: 8 states, threshold 2 - big rotating scroll shapes.",
     "Cyclic CA", {"States": 8, "Threshold": 2, "Moore nbhd": 1}),
    ("gray-scott-coral.properties",
     "Gray-Scott coral growth (f=0.035 k=0.060): branching coral fronts - the signature VoC look.",
     "Gray-Scott reaction-diffusion", {"Feed x1000": 35, "Kill x1000": 60}),
    ("gray-scott-mitosis.properties",
     "Gray-Scott mitosis (f=0.037 k=0.065): spots that split like dividing cells.",
     "Gray-Scott reaction-diffusion", {"Feed x1000": 37, "Kill x1000": 65}),
    ("gray-scott-worms.properties",
     "Gray-Scott worms (f=0.078 k=0.061): self-replicating worm trails.",
     "Gray-Scott reaction-diffusion", {"Feed x1000": 78, "Kill x1000": 61}),
    ("hodgepodge-bz.properties",
     "Hodgepodge default (k1=2 k2=3 g=5): Belousov-Zhabotinsky style spiral waves.",
     "Hodgepodge machine", {"k1": 2, "k2": 3, "g": 5}),
    ("turing-patterns.properties",
     "Multi-scale Turing patterns at defaults: activator/inhibitor spots and labyrinths.",
     "Multi-scale Turing patterns", {}),
    ("conway-glider-soup.properties",
     "Conway's Game of Life at defaults - start from a random soup and watch gliders escape the chaos.",
     "Conway's Game of Life", {}),
    # --- 3D automata ---
    ("life3d-b56-s45.properties",
     "Classic Carter Bays B56/S45 - stable 3D Life with shifting crusts and blinkers.",
     "Life 3D (B56/S45)", {"Birth low": 5, "Birth high": 6, "Survival low": 4, "Survival high": 5}),
    ("life3d-crystal.properties",
     "Low-count rule B12/S13: fast crystalline tendrils filling the volume.",
     "Life 3D (B56/S45)", {"Birth low": 1, "Birth high": 2, "Survival low": 1, "Survival high": 3}),
    # --- agents ---
    ("boids-school.properties",
     "Tight directional school: strong alignment, moderate cohesion.",
     "Boids (flocking)", {"Boids": 200, "Perception": 50, "Max speed x10": 20,
                          "Max force x1000": 50, "Separation x100": 100,
                          "Alignment x100": 300, "Cohesion x100": 150}),
    ("boids-clump.properties",
     "Dense slow clump: cohesion dominant, gentle steering.",
     "Boids (flocking)", {"Boids": 200, "Perception": 80, "Max speed x10": 12,
                          "Max force x1000": 30, "Separation x100": 50,
                          "Alignment x100": 100, "Cohesion x100": 400}),
    ("boids-scatter.properties",
     "Loners in a cloud: separation dominant - personal-space flock.",
     "Boids (flocking)", {"Boids": 200, "Perception": 30, "Max speed x10": 35,
                          "Max force x1000": 120, "Separation x100": 400,
                          "Alignment x100": 50, "Cohesion x100": 50}),
    ("physarum-highways.properties",
     "Transport highways: narrow sensors, long trail memory - the classic physarum network.",
     "Physarum (slime mold)", {"Agents": 400, "Sensor angle": 22, "Turn speed": 22,
                               "Sensor dist": 9, "Decay x1000": 990, "Diffuse x1000": 250}),
    ("physarum-mesh.properties",
     "Dense fuzzy mesh: wide sensor fan, heavy blur - a living voronoi glow.",
     "Physarum (slime mold)", {"Agents": 800, "Sensor angle": 90, "Turn speed": 60,
                               "Sensor dist": 14, "Decay x1000": 950, "Diffuse x1000": 750}),
    ("particle-life-cells.properties",
     "Cell-like colonies: tight repulsive cores (beta 0.25) at default radius.",
     "Particle Life", {"Particles": 600, "Types": 4, "Radius": 12, "Beta x100": 25, "Friction x100": 15}),
    ("particle-life-swarm.properties",
     "Loose roaming swarms: large radius, small cores, low friction - everything influences everything.",
     "Particle Life", {"Particles": 800, "Types": 6, "Radius": 28, "Beta x100": 10, "Friction x100": 35}),
    ("particle-life-3d-rotors.properties",
     "3D particle life at balanced settings: shells, rotors and chasing streams in the volume.",
     "Particle Life 3D", {"Particles": 600, "Types": 4, "Radius": 14, "Beta x100": 25, "Friction x100": 15}),
    # --- fluid ---
    ("sph-splash.properties",
     "Fast thin splash: inviscid-ish fluid under heavy gravity.",
     "SPH fluid (two miscible phases)", {"Particles": 800, "Radius": 12, "Viscosity x100": 2,
                                         "Gravity": 120, "Mixing x100": 15}),
    ("sph-honey.properties",
     "Slow honey pour: thick viscous blend, both phases merge readily.",
     "SPH fluid (two miscible phases)", {"Particles": 800, "Radius": 16, "Viscosity x100": 45,
                                         "Gravity": 40, "Mixing x100": 100}),
    ("lbm2d-obstacle.properties",
     "LBM 2D at defaults: flow past a central obstacle with a clean von Karman wake.",
     "Lattice Boltzmann fluid (D2Q9)", {}),
    ("lbm3d-fast-stream.properties",
     "Fast thin stream: low tau, strong body force - crisp vortices behind the sphere.",
     "Lattice Boltzmann 3D (D3Q19)", {"Tau x100": 55, "Force x1000": 25}),
    ("lbm3d-thick-ooze.properties",
     "Thick ooze: high tau, weak force - syrupy slow density rolls.",
     "Lattice Boltzmann 3D (D3Q19)", {"Tau x100": 180, "Force x1000": 4}),
    # --- attractors ---
    ("lorenz-butterfly.properties",
     "The Lorenz butterfly at classic parameters (sigma 10, rho 28, beta 8/3).",
     "Lorenz attractor", {}),
    ("rossler-spiral.properties",
     "Rossler single-spiral attractor; let the trace accumulate into a ribbon.",
     "R\u00f6ssler attractor", {}),
]

HEADER = "# VoC Engine Lab preset - curated look. See presets/README.md for the format."


def esc(key: str) -> str:
    return key.replace(" ", "\\ ")


def esc_value(s: str) -> str:
    """ASCII-safe: java.util.Properties.load reads ISO-8859-1 bytes, so
    non-ASCII must go out as backslash-u hex escapes (standard .properties
    practice)."""
    return "".join(c if ord(c) < 128 else f"\\u{ord(c):04x}" for c in s)


def main() -> None:
    out_dir = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "presets")
    os.makedirs(out_dir, exist_ok=True)
    for filename, description, engine, params in PRESETS:
        lines = [HEADER, "# " + description]
        body = ["engine=" + esc_value(engine)]
        for k, v in params.items():
            body.append(f"param.{esc(k)}={v}")
        content = "\n".join(lines) + "\n" + "\n".join(body) + "\n"
        with open(os.path.join(out_dir, filename), "w", encoding="utf-8", newline="\n") as f:
            f.write(content)
        print("wrote", filename)


if __name__ == "__main__":
    main()
