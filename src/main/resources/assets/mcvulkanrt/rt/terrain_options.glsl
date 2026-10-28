layout(set = 0, binding = 36, std430) readonly buffer LightingOptions { uint words[]; } lightingOptions;
bool dualPanelOutput() { return (lightingOptions.words[0]&1u) != 0u; }
bool geometryGuideOutput() { return (lightingOptions.words[0]&32u) != 0u; }
bool opticalPanelOutput() { return (lightingOptions.words[0]&(128u|2048u)) != 0u; }
ivec2 lightingExtent(ivec2 extent) { return ivec2(extent.x/(opticalPanelOutput()?4:geometryGuideOutput()?3:dualPanelOutput()?2:1),extent.y); }
