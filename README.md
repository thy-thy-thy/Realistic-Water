# Realistic Water — Fork

> **This repository is a modified fork of Realistic Water, the original mod by Skaffy.**
> It is *not* the original mod, and it is not endorsed by Skaffy or by Mojang.
> All original code, assets, design and the "Realistic Water" name belong to Skaffy.

**Original mod:** https://github.com/sskaffy/Realistic-Water — created and maintained by **Skaffy**.
**This fork:** https://github.com/thy-thy-thy/Realistic-Water — maintained by **thy-thy-thy**, with added physics and rendering work

![Project Screenshot](images/1.png)

#

## Credits

- **Skaffy** — author of the original Realistic Water mod: https://github.com/sskaffy, original project https://github.com/sskaffy/Realistic-Water
- **thy-thy-thy** — maintainer of this fork (modifications only)
- https://github.com/claude
- https://github.com/eva-akselrad
- https://www.youtube.com/@axocali — Blender Minecraft renders that inspired the look of the mod

The original work, including the water/lava rendering concept, the realistic-block system and the mod name, is Skaffy's. Any credit due to the original author must stay visible in forks, modpacks and pages that use this mod — see the [License](LICENSE).

### What this fork changes

Everything below is *added on top of* Skaffy's original mod; the upstream code is unchanged in intent.

- Full 3D soft-body physics for realistic blocks and cloth
- Water shading: foam gating, bilateral normal blur, Schlick fresnel, clarity slider, tinted custom liquids
- Fixed-timestep physics accumulator and ocean simulation LOD radius
- Per-particle fluid sleeping and awake-particle compaction for GPU fluid dispatch
- Lava thermodynamics: viscosity, heat-modulated crust and veins, GPU embers above hot lava
- Idle gating for grass, kelp and tree-leaf simulation
- Performance: chunk bucketing of realistic bodies, cached collision shapes, a soft-body rigid broadphase, skipped GPU dispatches when there is no work, `/water profile` and `/water benchmark`
- Fixes: `/water remove all` purging every simulated system, parked water / frozen lava / frozen slime, cloth sinking through surfaces, kelp and banner fabric clipping, flames reigniting after removal
- `/water` settings reset action

See the git history for the full list.

#

## Downloads

1. **This fork:** https://github.com/thy-thy-thy/Realistic-Water/releases/
2. **Original mod by Skaffy:** https://github.com/sskaffy/Realistic-Water/releases/

Use the fork build if you want the changes above; use Skaffy's build for the unmodified original.

#

## How to use

1. Install Fabric (Tutorial: https://docs.fabricmc.net/players/installing-fabric/)
2. Put the mod jar in your `mods` folder
3. Open the game and set the Graphics API in Video Settings to **Vulkan**, then restart the game
4. Search "Realistic" in the creative inventory to find the mod's items
5. Use the **Realistic Convertor** to convert boats, redstone, wobbly blocks or any full blocks into realistic blocks with gravity
6. Grab a realistic block with right click (shift-right click if normal right click interacts with that block)
7. Grab grass, leaves, kelp with right click or shift-right click for multiple at once
8. Remove realistic things: `/water remove` for water, `/water remove <block>` for everything else (op only)
9. Use **Water Pump** to move water in ways it cannot flow by itself (needs redstone power)
10. Use **Realistic Water Drain** to drain realistic water
11. Use **Special Sponge** to suck up custom liquids
12. Customise appearance and physics in `/water gui` (or just `/water` if you are not op)
13. Turn on Realistic Ocean in `/water` or in the Sodium settings (realistic ocean rendering plus realistic water physics)
14. Make custom liquids in `/water liquids`
15. Use shaders with Vitrail — any OF/Iris shader (including Complementary Shaders) works. Download Vitrail: https://modrinth.com/mod/vitrail-shaders

#

## What the mod contains

- Realistic water
- Custom liquids
- Small Bucket of Realistic Water (places 1 block instead of an infinite source)
- Realistic water boiling, pump-driven flow, physics, entity reactions, swimming, reactions with realistic blocks
- Realistic blocks (made with the Realistic Convertor)
- Realistic blocks can be grabbed with right click; turn on "OP Grabbing" to grab heavier things
- Realistic grass, grabbable with right click or shift-right click
- Realistic tree leaves, grabbable with right click or shift-right click
- Realistic boat, works best with realistic water, made via the Realistic Convertor
- Realistic lava: burns things, converts to cobblestone on contact with realistic water, burns flammable realistic blocks and leaves
- Realistic sand, leaves, slime
- Wobbly slime and honey that react to realistic blocks, players and entities, and can be converted into realistic blocks
- Realistic fire, including furnace, torch, campfire and candle fire
- Realistic snow and snowball
- Realistic ice toggle for vanilla ice, realistic ice for realistic water (when freezing) and realistic slush (when almost freezing)
- Realistic things react to TNT (grab realistic TNT and throw it)
- Realistic rain that realistic water reacts to and that feeds the water (makes steam in lava)
- Realistic Water Drain
- Sodium menu support
- Clip rendering packed into an mp4 with ffmpeg (ffmpeg is **not** bundled; only needed for rendering clips inside the mod — OBS also works)
- Water pumps moving water from input to output when powered by redstone (speed adjustable by right click; the realistic pump works in realistic ocean)
- Water disappears after boiling too long at too high a temperature
- Steam, boiling sounds and boiling particles at high temperature
- Water heats up near hot blocks (magma block, campfire, lava, fire); too-hot water damages you while you are inside it
- Water cools near cold blocks (ice, snow block, snow) or in cold biomes; adding water to hot water makes warm water that cools to the biome temperature
- Realistic water and lava can pass through portals
- Vitrail shader loader support (Vitrail loads any OF/Iris shader on Vulkan)
- Realistic Ocean with entity and realistic-item interaction
- Realistic kelp (toggle in `/water`) — grab it, move it, and it reacts to its surroundings

**Showcase:** https://www.youtube.com/watch?v=GG2-psEHUI4 (older showcase; a new one is coming soon)

#

**Realistic Blocks:**

![Project Screenshot](images/3.png)

**Realistic Water:**

![Project Screenshot](images/4.png)

**Wobbly Slime and Honey:**

![Project Screenshot](images/5.png)

#
