package top.ceroxe.mcvulkanrt.medium;

/** Optical coefficients per Minecraft metre, in linear RGB. Extinction includes scattering. */
public record MediumProfile(float red, float green, float blue, float scatterRed, float scatterGreen,
        float scatterBlue, float emissionRed, float emissionGreen, float emissionBlue,
        float ior, float roughness, float anisotropy) {
    public static final MediumProfile AIR = new MediumProfile(0,0,0,0,0,0,0,0,0,1,0,0);
    public static final MediumProfile GLASS = glass(0xffffff, false);
    public static final MediumProfile ICE = new MediumProfile(.07f,.045f,.035f,.025f,.025f,.03f,0,0,0,1.31f,.09f,.45f);
    public static final MediumProfile LAVA = new MediumProfile(3,6,12,.2f,.1f,.02f,5,.8f,.04f,1.45f,.35f,.2f);
    public static final MediumProfile SNOW = new MediumProfile(4.05f,4.05f,4.05f,4,4,4,0,0,0,1.05f,.95f,.7f);
    public MediumProfile {
        float[] values={red,green,blue,scatterRed,scatterGreen,scatterBlue,emissionRed,emissionGreen,emissionBlue,ior,roughness,anisotropy};
        for(float value:values) if(!Float.isFinite(value)) throw new IllegalArgumentException("Nonfinite optical coefficient");
        if(red<scatterRed || green<scatterGreen || blue<scatterBlue || scatterRed<0 || scatterGreen<0 || scatterBlue<0
                || emissionRed<0 || emissionGreen<0 || emissionBlue<0 || ior<1 || ior>4 || roughness<0 || roughness>1 || Math.abs(anisotropy)>=1)
            throw new IllegalArgumentException("Invalid optical coefficient");
    }
    public static MediumProfile water(int rgb) {
        return new MediumProfile(.17f+absorb(rgb>>16,.025f),.045f+absorb(rgb>>8,.025f),.025f+absorb(rgb,.025f),
                .012f,.025f,.024f,0,0,0,1.333f,.055f,.75f);
    }
    public static MediumProfile glass(int rgb,boolean tinted) {
        float scale=tinted?2:.6f;
        return new MediumProfile(.004f+absorb(rgb>>16,scale),.004f+absorb(rgb>>8,scale),.004f+absorb(rgb,scale),
                0,0,0,0,0,0,1.52f,.045f,0);
    }
    private static float absorb(int channel,float scale) {return (float)-Math.log(Math.max((channel&255)/255.0,.01))*scale;}
}
