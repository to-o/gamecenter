package gamecenter.app;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Only fixed read-only dumpsys calls. No shell, user arguments or persistent subprocess. */
final class SystemProbe {
    enum Query {
        DISPLAY(new String[]{"display"}),
        INPUT(new String[]{"input"}),
        ACTIVITY(new String[]{"activity","activities"});
        final String[] args;
        Query(String[] args) { this.args = args; }
    }
    static String read(Query q) throws Exception {
        String[] command = new String[q.args.length+5];
        command[0]="/system/bin/timeout"; command[1]="3";
        command[2]="/system/bin/dumpsys";command[3]="-t";command[4]="2";
        System.arraycopy(q.args,0,command,5,q.args.length);
        java.lang.Process p=new ProcessBuilder(command).redirectErrorStream(true).start();
        try(InputStream in=p.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buf=new byte[8192];
            for(int n;(n=in.read(buf))!=-1;) {
                if(out.size()+n>4*1024*1024)throw new IllegalStateException("diagnostic output limit");
                out.write(buf,0,n);
            }
            if(!p.waitFor(1,TimeUnit.SECONDS)||p.exitValue()!=0)
                throw new IllegalStateException("system observation failed");
            String dump=out.toString(StandardCharsets.UTF_8.name());
            if(dump.contains("DUMP TIMEOUT")||dump.contains("Permission Denial"))
                throw new IllegalStateException("system observation incomplete");
            return dump;
        } finally {p.destroyForcibly();}
    }
}
