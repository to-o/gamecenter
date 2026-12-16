package gamecenter.core;

/** Fixed driver formats. Missing, invalid and sleeping data are not invented as zero. */
public final class TelemetryNumbers {
    private TelemetryNumbers(){}
    public record Cpu(long busy,long total) {}
    public static Cpu cpu(String line){
        if(line==null)return null;
        String[] fields=line.strip().split("\\s+");
        if(fields.length<9 || !"cpu".equals(fields[0]))return null;
        long total=0,idle=0;
        try{
            // user nice system idle iowait irq softirq steal. Guest times already included.
            for(int i=1;i<=8;i++){
                long value=unsigned(fields[i]);
                total=Math.addExact(total,value);
                if(i==4||i==5)idle=Math.addExact(idle,value);
            }
        }catch(IllegalArgumentException|ArithmeticException e){return null;}
        return total>0?new Cpu(total-idle,total):null;
    }
    public static int cpuPercent(Cpu before, Cpu after){
        if(before==null||after==null||after.total()<=before.total()||after.busy()<before.busy())return -1;
        return ratio(after.busy()-before.busy(),after.total()-before.total());
    }
    public static int gpuPercent(String line){
        if(line==null)return -1;
        String[] fields=line.strip().split("\\s+");
        if(fields.length!=2)return -1;
        try{return ratio(unsigned(fields[0]),unsigned(fields[1]));}
        catch(IllegalArgumentException e){return -1;}
    }
    public static int percentage(String line){
        if(line==null)return -1;
        String value=line.strip();
        if(value.endsWith("%"))value=value.substring(0,value.length()-1).strip();
        try{
            long n=unsigned(value);
            return n<=100?(int)n:-1;
        }catch(IllegalArgumentException e){return -1;}
    }
    public static long clockHz(String line){
        try{
            long n=unsigned(line==null?"":line.strip());
            return n>=1_000_000L&&n<=10_000_000_000L?n:-1;
        }catch(IllegalArgumentException e){return -1;}
    }
    public record Sensors(float skin,float ap) {}
    private static final java.util.regex.Pattern TEMP=java.util.regex.Pattern.compile(
        "Temperature\\{mValue=([-+0-9.]+), mType=(3|0), mName=(SKIN|AP), mStatus=[0-6]\\}");
    /** Called only for a fresh on-demand HAL dump; cache and unverified zone names are ignored. */
    public static Sensors sensors(String report){
        if(report.contains("TIMEOUT")||report.contains("Permission Denial")||report.contains("timed out"))
            return new Sensors(Float.NaN,Float.NaN);
        float skin=Float.NaN,ap=Float.NaN;
        boolean inside=false, complete=false,seenSkin=false,seenAp=false;
        for(String line:report.split("\\R")){
            String value=line.trim();
            if(value.equals("Current temperatures from HAL:")){inside=true;continue;}
            if(inside&&value.equals("Current cooling devices from HAL:")){complete=true;break;}
            if(!inside)continue;
            var m=TEMP.matcher(value);
            if(!m.matches())continue;
            float reading;
            try{reading=Float.parseFloat(m.group(1));}catch(NumberFormatException e){continue;}
            boolean valid=Float.isFinite(reading)&&reading>=-40&&reading<=140;
            if(m.group(2).equals("3")&&m.group(3).equals("SKIN")){
                skin=seenSkin||!valid?Float.NaN:reading;seenSkin=true;
            }
            if(m.group(2).equals("0")&&m.group(3).equals("AP")){
                ap=seenAp||!valid?Float.NaN:reading;seenAp=true;
            }
        }
        return complete?new Sensors(skin,ap):new Sensors(Float.NaN,Float.NaN);
    }
    private static long unsigned(String field){
        if(!field.matches("[0-9]{1,19}"))throw new IllegalArgumentException("not an unsigned value");
        return Long.parseLong(field);
    }
    private static int ratio(long used,long total){
        return total>0&&used>=0&&used<=total?(int)Math.round(100.0*used/total):-1;
    }
}
