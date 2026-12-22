package gamecenter.core;

/** RedMagic 8 Pro: decode only known, complete 1015 notification frames. No device commands. */
public final class CoolerTelemetry {
    private static final long TTL_MS=15000L;
    private Integer rawTemperature, rpm, watts;
    private long tempAt, rpmAt, wattsAt;
    public boolean update(byte[] frame,long now){
        if(frame==null || frame.length!=4 || frame[3]!=0)return false;
        int n=Byte.toUnsignedInt(frame[1]);
        switch(frame[0]){
            case 4 -> {
                if(frame[2]!=0 || frame[1]<-40 || frame[1]>80)return false;
                rawTemperature=(int)frame[1]; tempAt=now;
            }
            case 8 -> { rpm=(n<<8)|Byte.toUnsignedInt(frame[2]); rpmAt=now; }
            case 9 -> {
                if(frame[2]!=0)return false;
                watts=n; wattsAt=now;
            }
            default -> {return false;}
        }
        return true;
    }
    private boolean fresh(Integer v,long when,long now){return v!=null && now>=when && now-when<TTL_MS;}
    public Integer temperature(long now){return fresh(rawTemperature,tempAt,now)?rawTemperature-6:null;}
    public Integer rpm(long now){return fresh(rpm,rpmAt,now)?rpm:null;}
    public Integer watts(long now){return fresh(watts,wattsAt,now)?watts:null;}
    public long untilExpiry(long now){
        long result=Long.MAX_VALUE;
        if(fresh(rawTemperature,tempAt,now))result=Math.min(result,TTL_MS-(now-tempAt));
        if(fresh(rpm,rpmAt,now))result=Math.min(result,TTL_MS-(now-rpmAt));
        if(fresh(watts,wattsAt,now))result=Math.min(result,TTL_MS-(now-wattsAt));
        return result;
    }
    public static boolean identifies8Pro(String name,byte[] nubiaData){
        boolean named=name!=null && "RM Magcooler 8pro".equalsIgnoreCase(name.trim());
        if(nubiaData!=null && nubiaData.length>=2)return nubiaData[0]==5 && nubiaData[1]==8;
        return named;
    }
}
