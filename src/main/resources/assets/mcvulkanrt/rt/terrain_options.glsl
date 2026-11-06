layout(set = 0, binding = MCVULKANRT_APP_DATA_BINDING+3, std430) readonly buffer LightingOptions { uint words[]; } lightingOptions;
bool dualPanelOutput() { return (lightingOptions.words[0]&1u)!=0u; }
bool geometryGuideOutput() { return (lightingOptions.words[0]&32u)!=0u; }
ivec2 lightingExtent(ivec2 extent) { return ivec2(extent.x/(geometryGuideOutput()?3:dualPanelOutput()?2:1),extent.y); }
