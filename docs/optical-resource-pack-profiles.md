# Optical profiles in resource packs

Use an optical profile to give a full-cube block a closed dielectric volume, or to change the refraction and absorption of a built-in volume. These client-side assets do not change block collision, Minecraft light levels, or item rendering.

## Add a full-cube block

For a block registered as `example:clear_resin`, add `assets/example/mcvulkanrt/optical_blocks/clear_resin.json` to a normal resource pack:

```json
{
  "geometry": "full_cube",
  "index_of_refraction": 1.48,
  "absorption": [0.03, 0.16, 0.4]
}
```

The namespace and filename identify the block, including any subdirectories in its registry path. Every state must be a closed, axis-aligned `1 x 1 x 1` cube filling the block cell. The declaration supplies the geometry; the loader does not inspect models to infer it. Do not use it for slabs, stairs, hollow or multipart models, or models extending beyond their block. Air, panes, fluid-bearing blocks, and blocks with block entities are not accepted as new full-cube entries. Built-in blocks that already have a profile use the preset mechanism below instead.

When dielectric rendering is enabled, the declared dielectric replaces the block's terrain model and its texture-based shadow surface. It does not retain the old opaque texture as a fallback on frames with no dielectric signal. Disabling dielectric rendering or removing the profile restores the normal terrain model on recompilation.

## Override a built-in preset

For clear glass, add `assets/mcvulkanrt/mcvulkanrt/optical_presets/glass.json`:

```json
{
  "index_of_refraction": 1.52,
  "absorption": [0.012, 0.012, 0.012]
}
```

Other preset filenames in that directory are `ice.json` (ice and frosted ice), `honey.json`, `slime.json`, and `stained_glass/<dye>.json` (for example, `stained_glass/light_blue.json`). A glass preset applies to both the matching glass block and pane. Overrides leave the authored geometry unchanged and must not specify `geometry`.

Water, including water in waterlogged blocks, has a separate built-in optical volume. Resource packs cannot override it through these profiles. For a comparison run using vanilla water, start Minecraft with `-Dmcvulkanrt.vanillaWater=true`.

Both optical numbers are required. `index_of_refraction` is a scalar from 1 to 4, inclusive. `absorption` is exactly three finite nonnegative numbers in linear red, green, blue order, measured per block of travel. For a channel with coefficient `a`, bulk transmission after `d` blocks is `exp(-a * d)`; surface reflection is separate.

Enable the pack in Minecraft and reload client resources. The highest-priority pack providing the same file wins. An invalid winning file is logged and ignored: a preset retains its built-in values, and a new block remains unconfigured. Removing the file or disabling its pack and reloading restores the values from the remaining packs or the built-in defaults.
