package gamecenter.app;

import android.hardware.input.InputManager;
import android.os.Process;
import android.view.InputDevice;
import gamecenter.core.CorePolicy;
import gamecenter.core.InputRouter;
import gamecenter.core.SystemObservation;
import java.util.*;
import java.lang.reflect.InvocationTargetException;

/** Root-only candidate adapter, disabled in the shipping diagnostic configuration. */
final class AndroidInputBackend implements InputRouter.Backend {
    private final InputManager inputs;
    AndroidInputBackend(InputManager inputs) { this.inputs=Objects.requireNonNull(inputs); }
    private record Pad(int id,String name,String descriptor) {}
    private List<Pad> pads() {
        List<Pad> result=new ArrayList<>();
        for(int id:inputs.getInputDeviceIds()) {
            InputDevice d=inputs.getInputDevice(id);
            if(d==null)throw new IllegalStateException("device changed");
            if(d.isVirtual()||!d.isExternal())continue;
            if(!d.supportsSource(InputDevice.SOURCE_GAMEPAD)&&!d.supportsSource(InputDevice.SOURCE_JOYSTICK))continue;
            String desc=d.getDescriptor();
            if(desc==null||desc.isBlank())throw new IllegalStateException("descriptor missing");
            result.add(new Pad(id,d.getName(),desc));
        }
        result.sort(Comparator.comparingInt(Pad::id));
        return List.copyOf(result);
    }
    @Override public InputRouter.View read() throws Exception {
        SystemObservation.Displays before=SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY));
        List<Pad> devices=pads();
        String dump=SystemProbe.read(SystemProbe.Query.INPUT);
        var reader=SystemObservation.inputs(dump);
        var global=SystemObservation.associations(dump);
        SystemObservation.Displays after=SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY));
        boolean known=before.known()&&before.equals(after)&&devices.equals(pads())&&reader.known()&&global.known();
        List<InputRouter.Device> observations=new ArrayList<>();
        for(Pad d:devices) {
            var row=reader.routes().get(d.id());
            CorePolicy.Input route=CorePolicy.Input.UNKNOWN;
            if(known&&before.target()!=null&&row!=null&&Objects.equals(d.name(),row.name()))
                route=row.classify(before.target().uniqueId());
            String readerTarget=known&&row!=null&&row.complete()&&row.external()&&Objects.equals(d.name(),row.name())
                ?row.descriptorTarget():null;
            observations.add(new InputRouter.Device(d.descriptor(),route,readerTarget));
        }
        return new InputRouter.View(known,before.target(),observations,global.entries());
    }
    private void invoke(String name,Class<?>[] types,Object... args) throws Exception {
        if(Process.myUid()!=0)throw new SecurityException("UID 0 required");
        // Do not change hidden-API enforcement or bypass platform permission checks.
        try { InputManager.class.getMethod(name,types).invoke(inputs,args); }
        catch(InvocationTargetException e) {
            if(e.getCause() instanceof Exception ex)throw ex;
            throw new IllegalStateException("association API failed");
        }
    }
    @Override public void add(String descriptor,String target) throws Exception {
        invoke("addUniqueIdAssociationByDescriptor",new Class<?>[]{String.class,String.class},descriptor,target);
    }
    @Override public void remove(String descriptor) throws Exception {
        invoke("removeUniqueIdAssociationByDescriptor",new Class<?>[]{String.class},descriptor);
    }
}
