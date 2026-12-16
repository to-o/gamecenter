package gamecenter.core;

/** App-local consent decision, entirely independent of Android Root and TV service settings. */
public enum MonitorAccess {
    FRESH, RETRY, GRANTED, OFF;
    public static MonitorAccess restore(String saved,Boolean legacy){
        if(saved==null)return legacy==null?FRESH:legacy?GRANTED:OFF;
        return switch(saved){
            case "RETRY" -> RETRY;
            case "GRANTED" -> GRANTED;
            case "OFF" -> OFF;
            default -> RETRY; // fail closed, including an explicitly stored FRESH
        };
    }
    public boolean automatic(){return this==FRESH||this==GRANTED;}
}
