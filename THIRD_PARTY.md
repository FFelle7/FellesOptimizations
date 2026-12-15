# Third-party code and credits

FellesOptimizations is licensed under the GNU Lesser General Public License v3.0 (see `LICENSE`).

This file lists every piece of code that was ported or adapted from another project, with its licence and
source revision. Code is only copied from projects whose licence allows it.

## Ported code

None yet.

## Not copied (original implementations)

- **Entity Culling** (tr7zw): its licence forbids copying. The entity culling in `culling/` and the visibility
  service in `visibility/` are original implementations. Block-entity culling is also an original implementation.
- **Sodium** (CaffeineMC, Polyform Shield) is an optional dependency and is not bundled.
  The options page and texture integration use Sodium APIs. The optional settings adapter also references
  Sodium client configuration classes and enums. The optional cuboid hook targets Sodium's ModelCuboid.
  These version-sensitive integrations require separate compatibility checks.

## Reused from the author's own projects

- Lunar Client detection in `core/LunarEnv` comes from FellesVisuals (same author).
