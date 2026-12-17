"""Shared fresh-output and bounded Gradle preparation for acceptance launchers."""

from pathlib import Path
import sys

from invoke_bounded_build import full_path, run_bounded
from script_support import read_json, write_json

# Keep the launch flag and required completion marker together for each raster/RT comparison.
SMOKE_SUITES = {
    'ChunkBuild': ('chunkBuildSmoke', 'CHUNK_BUILD_SMOKE_PASS'),
    'EntityOcclusion': ('entityOcclusionSmoke', 'ENTITY_OCCLUSION_SMOKE_PASS'),
    'EntityTranslucentSorting': ('entityTranslucentSortingSmoke', 'ENTITY_TRANSLUCENT_SORTING_SMOKE_PASS'),
    'TerrainTranslucentSorting': ('terrainTranslucentSortingSmoke', 'TERRAIN_TRANSLUCENT_SORTING_SMOKE_PASS'),
    'TerrainFogOcclusion': ('terrainFogOcclusionSmoke', 'TERRAIN_FOG_OCCLUSION_SMOKE_PASS'),
    'BlockFaceCulling': ('blockFaceCullingSmoke', 'BLOCK_FACE_CULLING_SMOKE_PASS'),
    'VisibleTextureAnimations': ('visibleTextureAnimationsSmoke', 'VISIBLE_TEXTURE_ANIMATIONS_SMOKE_PASS'),
}
SUITES = ('HiddenCombinedStress', 'WindowedCombinedStress', 'HiddenFastFlight', 'HiddenRainShadows',
          'WindowedManual', 'LightingCorrectness', *SMOKE_SUITES, 'OpticalCaustics', 'LocalCaustics',
          'TorchCorners', 'LampFaces', 'ModelGlass', 'ContentBlocks', 'VanillaWaterSmoke', 'WaterSweep',
          'WaterfallFaces', 'AtmosphericFog', 'CinematicAtmosphere', 'OreVeins')


def prepare_acceptance(plan, repository, gradle_executable, memory_limit_gb, memory_log_path=None):
    output = full_path(plan['directory'], repository)
    try:
        output.mkdir(parents=True)
    except FileExistsError:
        raise ValueError('Use a fresh OutputDirectory; results are never overwritten') from None
    write_json(output / 'suite.json', plan)
    argument_file = output / 'gradle-arguments.json'
    write_json(argument_file, plan['gradleArguments'])
    exit_code = run_bounded(sys.executable, [Path(__file__).with_name('invoke_acceptance_gradle.py'),
                                            '--executable', full_path(gradle_executable),
                                            '--arguments-file', argument_file],
                            working_directory=repository, memory_limit_gb=memory_limit_gb,
                            memory_log_path=memory_log_path, timeout_seconds=900)
    if exit_code:
        raise RuntimeError(f"Could not prepare {plan['suite']} (Gradle exit {exit_code})")
    if not full_path(plan['descriptor'], repository).is_file():
        raise RuntimeError(f"No launch descriptor was produced for {plan['suite']}: {plan['descriptor']}")
