package gamecenter.core;

public final class CoolerTests {
    private static int count;
    private static void ok(boolean actual){if(!actual)throw new AssertionError("case "+(count+1));count++;}
    private static byte[] packet(int... data){byte[] b=new byte[data.length]; for(int i=0;i<b.length;i++)b[i]=(byte)data[i];return b;}
    public static void main(String[] args){
        CoolerTelemetry t=new CoolerTelemetry();
        ok(t.rpm(0)==null && t.watts(0)==null && t.temperature(0)==null);
        ok(t.update(packet(4,8,0,0),1)&&t.temperature(1)==2);
        ok(t.update(packet(4,3,0,0),5)&&t.temperature(5)==-3);
        ok(t.update(packet(4,255,0,0),10)&&t.temperature(10)==-7);
        ok(!t.update(packet(4,200,0,0),11)&&t.temperature(11)==-7);
        ok(!t.update(packet(4,81,0,0),12));
        ok(t.update(packet(8,0x13,0xec,0),100)&&t.rpm(100)==5100);
        ok(t.update(packet(8,1,128,0),200)&&t.rpm(200)==384);
        ok(t.update(packet(9,10,0,0),500)&&t.watts(500)==10);
        ok(!t.update(packet(5,0,0,0),1000)&&t.rpm(1000)==384);
        ok(!t.update(null,1000)&&!t.update(packet(),1000)&&!t.update(packet(8,0),1000));
        ok(!t.update(packet(9,10,1,0),1000)&&!t.update(packet(8,1,0,128),1000));
        ok(t.untilExpiry(1000)==14010);
        ok(t.temperature(15010)==null&&t.rpm(15010)==384&&t.watts(15010)==10);
        ok(t.untilExpiry(15500)==Long.MAX_VALUE && t.watts(15500)==null);
        ok(t.update(packet(9,0,0,0),15500)&&t.watts(15500)==0);
        ok(t.update(packet(8,0,0,0),15500)&&t.rpm(15500)==0);
        ok(CoolerTelemetry.identifies8Pro(" RM MAGCOOLER 8Pro ",null));
        ok(CoolerTelemetry.identifies8Pro(null,packet(5,8,0)));
        ok(!CoolerTelemetry.identifies8Pro("RM Magcooler 6pro",null));
        ok(!CoolerTelemetry.identifies8Pro("RM Magcooler 8pro+",null));
        ok(!CoolerTelemetry.identifies8Pro("RM Magcooler 8pro",packet(5,6)));
        System.out.println(count+" cooler cases passed");
    }
}
