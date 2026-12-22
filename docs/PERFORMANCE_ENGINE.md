# Local performance engine for the A8

This document records the research, design and limits of the local performance
engine added for standalone play on the Lubuntu A8 laptop (`enabled=false`).
It replaces Minecraft's terrain renderer with Sodium and adds the proven
support mods for game logic, memory, immediate-mode drawing, culling and
background CPU use. It does not lower render distance, resolution, graphics
quality or texture detail.

## 1. Research findings

| Source | Finding | Effect on this design |
| --- | --- | --- |
| [Packspire: best performance mods for NeoForge 1.21.1](https://packspire.com/blog/best-performance-mods-neoforge) | Sodium is the top FPS mod for NeoForge 1.21.1. Lithium, FerriteCore and ModernFix are the next core four. ImmediatelyFast, Entity Culling, More Culling and Dynamic FPS are good additions. | Bundle this stack for local mode. Keep Sodium and Embeddium mutually exclusive; only Sodium is bundled. |
| [Sodium on Modrinth](https://modrinth.com/mod/sodium) and [Sodium source](https://github.com/CaffeineMC/sodium) | Sodium is a rendering-engine replacement. Its `LevelRendererMixin` uses `@Overwrite` on `renderSectionLayer`, and it owns chunk meshing, visibility, upload and draw submission. | Use Sodium 0.8.15 (`mc1.21.1-0.8.15-neoforge`). Disable LanRender's own terrain and offload hooks when Sodium or Embeddium is loaded, so two renderers never fight over `renderSectionLayer`. |
| [Modrinth API versions for Sodium, Lithium, FerriteCore, ModernFix, ImmediatelyFast, EntityCulling, MoreCulling, Cloth Config and Dynamic FPS](https://docs.modrinth.com/api/operations/getprojectversions/) | Exact NeoForge 1.21.1 release files exist for all nine jars. MoreCulling needs Cloth Config. | Pin every jar to the exact Modrinth URL, file name, size and SHA-1 in both package builders. |
| [ImmediatelyFast](https://github.com/raphimc/immediatelyfast) | Batches immediate-mode draws for HUD, text, entities and block entities. | Include it. Its `VertexBuffer` redirect is on `RenderSystem.glBufferData`, so it does not replace the LanRender upload injector. |
| [FerriteCore](https://modrinth.com/mod/ferrite-core) | Reduces Java memory use for block states, models and other game data. | Include it. Lower memory use helps a shared-memory laptop GPU. |
| [ModernFix](https://modrinth.com/mod/modernfix) | Speeds launch, reduces memory use and applies bug fixes. | Include it. |
| [Lithium](https://modrinth.com/mod/lithium) | Optimises game logic: physics, mob AI, block ticking and related server-side work that also runs in single-player. | Include it. |
| [Entity Culling](https://modrinth.com/mod/entityculling) and [More Culling](https://modrinth.com/mod/moreculling) | Skip entities, block entities and block faces that cannot be seen. | Include both. They do not change visible geometry. |
| [Dynamic FPS](https://modrinth.com/mod/dynamic-fps) | Lowers frame rate and work when the game window is not focused. | Include it. It has no effect while the player is in the game window. |
| [PaperMC Aikar's flags](https://docs.papermc.io/paper/aikars-flags), [Java 21 G1GC guidance](https://www.switchbladegaming.com/minecraft/jvm-arguments) | G1GC with a larger young generation and earlier concurrent marking reduces garbage-collection stutter. Avoid over-allocating heap RAM. | Add tuned G1GC flags to `instance.cfg`. Do not force an `-Xmx`; leave heap size under Prism control so low-RAM and 8 GB laptops both work. |
| [Minecraft low-end PC guide](https://textfizz.com/guides/minecraft-low-end-pc) | Resolution, render distance and graphics mode dominate, but the user asked to keep quality. | Do not change video settings or `options.txt`. Use only optimisations that preserve the normal look. |

## 2. Bundled files

All jars are downloaded from `cdn.modrinth.com` over HTTPS and checked by size
and SHA-1 before they enter the package.

| Mod | Version | File | Role |
| --- | --- | --- | --- |
| Sodium | 0.8.15 | `sodium-neoforge-0.8.15+mc1.21.1.jar` | Terrain renderer replacement |
| Lithium | 0.15.4 | `lithium-neoforge-0.15.4+mc1.21.1.jar` | Game logic |
| FerriteCore | 7.0.3 | `ferritecore-7.0.3-neoforge.jar` | Memory use |
| ModernFix | 5.28.0 | `modernfix-neoforge-5.28.0+mc1.21.1.jar` | Launch, memory and fixes |
| ImmediatelyFast | 1.6.15 | `ImmediatelyFast-NeoForge-1.6.15+1.21.1.jar` | Immediate-mode batching |
| EntityCulling | 1.12.3 | `entityculling-neoforge-1.12.3-mc1.21.1.jar` | Entity culling |
| MoreCulling | 1.0.11 | `moreculling-neoforge-1.21.1-1.0.11.jar` | Block and face culling |
| Cloth Config | 15.0.166 | `cloth-config-15.0.166-neoforge.jar` | Required by MoreCulling |
| Dynamic FPS | 3.11.4 | `dynamic-fps-3.11.4+minecraft-1.21.0-neoforge.jar` | Idle/background frame saver |

Total size is 6,455,231 bytes (about 6.2 MiB). The package stores these files
under `instance/minecraft/performance-mods/`. They are not in the active
`mods/` folder until the installer selects local mode, so the LAN offload
profile and its LanRender chunk hook stay unchanged.

## 3. Install modes

### Local performance engine (recommended for the A8 without a receiver)

- `install-local.sh` uses this mode by default.
- From the LAN package server, run `bash install-a8.sh --local-engine`
  (add `--replace-instance` to replace an existing instance).
- The installer copies `performance-mods/*.jar` into
  `instances/LanRender-1.21.1/minecraft/mods/`, removes the temporary
  `performance-mods/` folder, writes `"enabled": false` in
  `config/lanrender.json`, and writes the G1GC flags to `instance.cfg`.
- LanRender sees Sodium (or Embeddium) through NeoForge `ModList`, turns off
  its own terrain batching and LAN offload hooks, and logs:
  `Sodium/Embeddium detected: the external renderer draws terrain; LanRender offload and local terrain hooks are off.`

### LAN offload profile (existing receiver flow)

- `install-a8.sh` without `--local-engine` keeps the existing behavior:
  `"enabled": true`, receiver host and token in `lanrender.json`, and only
  LanRender in the active `mods/` folder.
- The performance jars stay inactive in `performance-mods/`. Sodium overwrites
  vanilla `renderSectionLayer`, so it cannot be combined with the LanRender
  chunk offload hook.
- To switch from offload to local mode, rerun the installer with
  `--replace-instance --local-engine`. To switch back, rerun with
  `--replace-instance --host <windows-pc-ip>`.
- The same JVM flags are written in both modes.

## 4. Mod compatibility changes

- `RemoteEngine` detects `sodium` or `embeddium` with `ModList.get().isLoaded`
  before it caches the render flags. With an external terrain renderer,
  `offloadEnabled` and `localTerrainEnabledCache` are both false. This also
  prevents connection attempts and immediate-draw offload when Sodium is
  present, even if `enabled` is true.
- `LevelRendererMixin` injectors use `require = 0`. Sodium's `@Overwrite` of
  `renderSectionLayer` removes the vanilla bind and shader-clear instructions;
  without this change the mixin would fail at startup. With `require = 0`,
  LanRender still hooks the stock method when Sodium is not installed.
- `RemoteRenderer.pushRenderType`, `popRenderType` and `currentRenderType`
  skip the thread-local stack when offload is off, so local mode carries no
  per-`RenderType.draw` stack work.
- `VertexBufferMixin` checks the cached engine flags before it touches the
  bypass or render-type thread locals, so every upload returns early when
  neither offload nor LanRender local terrain is active.
- `BufferUploaderMixin` and `RenderSystemMixin` already return at the first
  disabled check.

## 5. JVM flags

`instance.cfg` gets:

```text
OverrideJavaArgs=true
JvmArgs=-XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=100 -XX:+UnlockExperimentalVMOptions -XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M -XX:G1ReservePercent=15 -XX:InitiatingHeapOccupancyPercent=20 -XX:+DisableExplicitGC
```

Why these flags:

- G1GC is the safest collector for a 4-core laptop; ZGC and Shenandoah use
  more continuous CPU or need more RAM.
- A 30 percent minimum young generation handles Minecraft's short-lived
  render and chunk objects in cheap young collections.
- `InitiatingHeapOccupancyPercent=20` starts background marking earlier to
  avoid long mixed collections.
- `DisableExplicitGC` ignores stray `System.gc()` calls.
- No `-Xms`/`-Xmx` is forced. Set the instance memory in Prism Launcher to a
  value that leaves at least 1 GB free for Lubuntu and the shared GPU. On an
  8 GB laptop, 2-3 GB for Minecraft is a safe starting range; on a 4 GB
  laptop, keep it lower (for example 1.5-2 GB).

## 6. Quality and limits

- No video setting is lowered. Render distance, resolution, graphics mode,
  smooth lighting, mipmaps, clouds and particles stay under user control.
  Sodium renders the same block faces, textures, lightmap and fog as vanilla
  at default settings.
- Culling mods skip only geometry that is not visible. Dynamic FPS pauses
  heavy work only when the window is not focused.
- **No frame-drop guarantee.** "Without frame drops" depends on the world, render
  distance, entities, temperature and the Mesa driver. The A8-6410 has four
  weak Jaguar cores and a shared-memory Radeon R5 GPU. This stack removes the
  largest CPU and driver costs, but it cannot make every scene run at a fixed
  frame rate.
- **Not tested on an A8 here.** The package and mod build, unit tests, the
  install script against a fake Prism folder and the packaged mod files are
  checked. In-game Sodium rendering, FPS and frame-time stability are
  unverified in this environment. Check `logs/latest.log` for Sodium loading
  and the LanRender external-renderer line. If a problem appears, remove the
  performance jars from `mods/` and keep LanRender or stock rendering.
- **Driver check on Lubuntu.** Confirm with `glxinfo -B` that the renderer is
  the AMD Radeon driver, not `llvmpipe` software rendering. Software GL will
  be slow with any mod stack.
- **Offload is off with Sodium.** This is intentional. Use the offload profile
  if the Windows 11 receiver is the goal.
