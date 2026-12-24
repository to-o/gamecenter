package gamecenter.core;

/** Independently checked source-mode and EDID pairs, sharing the same verified 1080p60 timing. */
public enum HdmiVendorProfile {
    HISENSE_UHD(3840, "a2a2d008afe74e08e18caa085ceaf4522af88369aad763a3c2b28665395ac968"),
    HISENSE_HEC47_DCI(4096, "a3dbdef55f0db61bb616ce00a2f02cf545c321bfe796aca7b96aaf565033f9e9");

    private final int sourceWidth;
    private final String edidSha256;
    HdmiVendorProfile(int sourceWidth, String edidSha256) {
        this.sourceWidth=sourceWidth;
        this.edidSha256=edidSha256;
    }
    public String edidSha256(){return edidSha256;}
    public boolean matchesEdid(String actual){return edidSha256.equals(actual);}
    public boolean matchesSourceMode(int width,int height){return sourceWidth==width && height==2160;}
    public static HdmiVendorProfile forSourceMode(int width,int height){
        for(var profile:values())if(profile.matchesSourceMode(width,height))return profile;
        return null;
    }
    /** On the exact same sink, either the original source mode or verified target is expected. */
    public boolean acceptsReplugMode(CorePolicy.Display display){
        return display!=null && (matchesSourceMode(display.physicalWidth(),display.physicalHeight())
            || display.physical1080p60());
    }
}
