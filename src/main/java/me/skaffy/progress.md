# Project Progress Report

## Primary Request and Intent
Implement recommended physics features in priority order:
1. Multi-Body Constraints (Ropes/Joints) — **Completed**
2. Dynamic Destruction & Deformable Terrain — **Completed**
3. Advanced Fluid Particles (SPH or PBD) — **Completed**
4. Soft Body Physics (3D) — **Completed**

## Completed Work
- **Multi-Body Constraints (Ropes/Joints):**
  - `Constraint` now owns the two local-space anchors (`anchorA`, `anchorB`) and exposes `helpers()` for
    any point bodies a joint needs.
  - `DistanceConstraint`, `BallAndSocketConstraint` and `HingeConstraint` solve with mass-aware impulses
    (`inverseEffectiveMass`) instead of moving bodies by a fixed amount, so a heavy body does not yank a
    light one. `DistanceConstraint` also supports `tensionOnly` (ropes) and damping.
  - `HingeConstraint` pins the anchor and aligns the hinge axes, with `freeSpin` allowing rotation about
    the axis.
  - `RopeConstraint` builds tension-only segments through light `PointRigidBody` joints; those joints are
    registered with `PhysicsWorld.addConstraint` so they fall and pull.
  - `PhysicsWorld.addConstraint` / `removeConstraint` keep joint bodies in the simulation and derive them.
- **Dynamic Destruction & Deformable Terrain:**
  - Impacts are measured *before* the solver as closing speed (`Contact.approach`) and momentum
    (`Contact.momentum`), so a body merely resting on the ground never crumbles. Accumulated solver
    impulse (`Contact.jn`) is not used for this.
  - `PhysicsWorld.Events.impact(body, cellX, cellY, cellZ, speed, momentum, point, normal)` reports the
    struck cell in body space; `PhysicsWorld` reports both sides of a body-body contact.
  - `RigidBody.Cell` carries `dent`, `dentAxis` and `dentSide`; `RigidBody.dentCell` sinks the struck face
    (capped at `DestructionConfig.DENT_DEPTH_MAX`) and rebuilds the cell's boxes, so collision points,
    mass, inertia and rendering all follow the deformation.
  - `BlockMaterials.toughness(BlockState)` gives the momentum needed to shatter one cell, per material
    (loose/snow 900, soft 1500, glass/ice 2200, wood 5000, metal 26000, stone 9000).
  - `RealisticBlockEntity.applyImpact` dents the struck face, accumulates damage per cell and shatters the
    cell once it is past its toughness: `removeCell` splits disconnected parts into new bodies, particles
    and the break sound play through the existing grid level-event payload, and debris drops a
    `RealisticBlockItem` at `DestructionConfig.DEBRIS_CHANCE`.
  - `RealisticPhysics.step` collects impacts during the substeps and replays them after the solver, then
    flushes the dented shapes (`flushImpactShape`) and syncs them to clients.
  - `syncShape`/`cellsChanged` carry dents over the network (7-field cell records), and
    `RealisticBlockRenderer` scales the block model of a dented cell along the struck axis; outlines use
    the dented geometry.
  - Grid-anchored bodies are left alone: those cells are real level blocks and vanilla mining breaks them.
- **Advanced Fluid Particles (PBD):**
  - `FluidParticles` is a position-based-dynamics fluid (Clavet double-density relaxation) with no
    Minecraft or JOML references, so it can be run and tuned on its own (`_fluidtest/FluidSimTest.java`,
    `_fluidtest/FluidDropTest.java`). Structure-of-arrays storage, a neighbour grid rebuilt every step
    keyed on exact cell triples (world coordinates are too large for a packed key), the `(1 - r/R)^2`
    kernel, and a rest density derived analytically from a lattice at `FluidConfig.SPACING` inside
    `FluidConfig.RADIUS`.
  - Order per step: gravity + voxel flow into velocity, predict positions, find pairs, pairwise viscosity,
    density/near-density relaxation, voxel contacts, body contacts, then `v = (q - p) / dt`.
  - Pressure is compression-only (a negative pressure pulled particles together and blew the pool up), the
    near term stays low (`NEAR_STIFFNESS = 2.0`), and `MAX_PUSH = 0.02` caps a correction so a fast pile
    cannot be shoved through a wall at the tick-sized step.
  - Voxel contact tries faces in order of penetration, rejects a push whose landing point is still solid,
    and evacuates to an open neighbouring cell; a particle enclosed on all six sides is frozen in place
    instead of ratcheting out of terrain. Contact displacement is *not* turned into velocity — the normal
    component is projected out of the rebuilt velocity, otherwise resting droplets launch upward.
  - Droplets merge into voxel fluid (`Field.fluidAt` reads the water/lava eighths) and expire after
    `FluidConfig.LIFETIME`; each carries a kind so lava splashes stay lava.
  - `RealisticPhysics` runs the fluid once per game tick (`dt = 0.05`) rather than per substep, bounded by
    the tracked bodies plus the players. Three sources feed it: impacts in fluid (`speed >= SPLASH_SPEED`),
    a cell that shattered while sitting in fluid, and flowing water edges dripping near a player
    (bounded scan, `DRIP_PER_TICK` droplets per tick).
  - `FluidParticles.BodyTouch` pushes droplets out of a body through its shallowest face and returns their
    momentum to that body (`FluidConfig.PARTICLE_MASS` times relative speed along the face normal).
  - `FluidSplashPayload` tells clients where a splash was thrown; the client mirrors the same solver in
    `ClientFluid` (`client/fluid`), stepped once per tick inside `ClientBodies.step`, so client-owned bodies
    splash locally and server-owned bodies splash from the payload. Client droplets only push positions out
    of bodies, since the body solver owns their motion.
  - Rendering is a dedicated Vulkan batch: `FluidSplats` (1024 instances, mapped storage buffer, program
    cached per colour format, `Blend.PREMULTIPLIED`) drawn with `fluid_splat.vert`/`fluid_splat.frag` from
    `WaterWorld.renderFluid`, called by `ShaderCompat` wherever rain is drawn. Droplets billboard toward
    the camera, stretch along their velocity, fade with age, and are lit from the lightmap; kind 1 gets a
    molten tint. `WaterSettings.fluidSplats` turns the pass off if it ever throws.
- **Supporting fixes so the package compiles:** `SoftBody.step(view, dt, gravity)` uses world gravity and
  correct `fma(scalar, vector)` argument order; `SoftBodySpring` extends `Spring` and honours `kinematic`
  nodes; the old `blockEntity.onDamage`/`applyDent` hooks in `PhysicsWorld` were removed (they referenced
  a field that does not exist) in favour of `Events.impact`.

## Item 4 — Soft Body Physics (3D): Completed
- `SoftBody` is a structure-of-doubles lattice: nodes carved from a box list (`fromBoxes` over the union
  AABB, `SPACING = 0.5`, capped at `MAX_NODES = 216`) linked by structural, shear and bend springs, with
  rest offsets from the centroid. Step order is gravity into `v`, predict `q`, springs and shape memory on
  `q`, voxel and body contacts on `q`, then velocity rebuilt from `q - p - push` and `p = q`. Contact and
  shape corrections accumulate into per-node `push` so lifting a node off a surface never becomes speed;
  motion into a surface is dropped, tangential motion kept times `SURFACE_FRICTION`, separating motion
  times `BOUNCE`. Per-step travel is clamped to one spacing and rebuilt speed to `spacing / dt`, which is
  both the anti-tunnelling limit and the thing that stops a squashed blob pumping itself apart.
  `SHAPE_MEMORY = 0.05` pulls nodes back toward their rest offsets each iteration, so a squashed blob
  springs back instead of puddling.
- Voxel contact reuses the proven fluid algorithm: penetration per exit direction, shallowest face, reject
  a push whose landing point is still solid, evacuate to an open neighbour cell, freeze back to `p` when
  enclosed on all six sides. Cell containment is half-open so a node exactly on a cell boundary counts as
  inside.
- `PhysicsWorld.step` now steps `softBodies` against the rigid bodies through a new inner `SoftTouch`: a
  node inside a body's AABB exits through the shallowest face and the press hands its momentum to that
  body at the contact point (`applyImpulse`), so a blob landing on a falling block slows it. Kinematic
  bodies are skipped. `SoftBody` gained `velocityX/Y/Z(i)` and `setVelocity(vx, vy, vz)`.
- Spawn source is squishy material: `BlockMaterials.soft(BlockState)` (slime, honey, sponge, wool, moss)
  and `jellyKind(BlockState)` for the tint. `RealisticPhysics.burst(hit)` carves a lattice from the struck
  body's AABB, inherits the body's velocity, adds it to `world.softBodies`, and broadcasts
  `SoftBlobPayload` (registered clientbound in `RealisticWater`) so clients build the identical lattice
  from the box — no per-node sync, the same model as fluid splashes. Grid-anchored bodies never burst;
  `JELLY_SPEED` gates the hit, `JELLY_COOLDOWN` one burst per body, `JELLY_MAX` blobs at once, and
  `jellyTick` evicts blobs after `JELLY_LIFE` ticks (also when no bodies are left).
- Clients mirror in `client/soft/ClientSoft`: same solver, stepped once per tick at `dt = 0.05` with
  `BlockMaterials.gravity`, lifetime 160, cap 12, reach 10 inflated by body AABBs, plus void eviction.
  Its inner `NodeTouch` only corrects positions, since the client body solver owns their motion. Wired at
  `ClientBodies.java:9/79/156` and `RealisticWaterClient.java:110-113/160`.
- Rendering is `client/soft/SoftSplats` (up to 1024 nodes, ring-slot instance buffer + UBO, depth LESS, no
  depth write, `Blend.PREMULTIPLIED`) drawn with `jelly_splat.vert`/`.frag` from `WaterWorld.renderSoft`
  (`WaterWorld.java:1500-1527`), called by `ShaderCompat` next to the fluid pass. Nodes billboard, streak
  along velocity, shrink and fade over their life, are lit from the lightmap, and tint by kind.
  `WaterSettings.jellyBlobs` turns the pass off if it ever throws, and `WaterSettingsInfo` now lists both
  `jellyBlobs` and the previously missing `fluidSplats`, so `/water` shows both toggles.
- Offline harnesses (`_softtest/`, outside `src/`): `SoftBodyTest` settles a blob, drops it from height,
  drops it fast without tunnelling, wobbles an anchored blob, and squashes it against a rigid box with
  zero nodes left inside; `WorldSoftTest` bursts a blob from a block box into a `PhysicsWorld` with a
  kinematic wall and lands it beside the wall (height 1.84, mean speed 0.19, 0 buried, 33 ms for 200
  steps).

## Current Status & Next Steps
- `gradlew compileJava compileClientJava --offline` is green.
- The legacy `physics/Spring.java`, `SoftBodyNode.java` and `SoftBodySpring.java` are now unused; nothing
  constructs them. Removing them is cleanup, not behaviour.
- Fluid splats and soft blobs are compile-verified and solver-verified offline, but have not been run in
  game: the GLSL is compiled at runtime by shaderc, so splash and blob appearance, lightmap lookup and the
  new render passes are untested in a live frame.
- Possible follow-ups: squash the falling block itself instead of bursting an extra blob (the block and the
  blob currently overlap briefly), anchor a blob to a block (`pinNear`) so slime can hang, and reuse the
  blob lattice for shatter debris.
