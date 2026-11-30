package gamecenter.app;

import android.hardware.input.InputManager;
import android.view.InputDevice;
import java.util.*;

/** A single definition of a physical game controller, shared by observation and mutation. */
final class ControllerInventory {
    record Pad(int id,String name,String descriptor) {}
    static List<Pad> read(InputManager inputs) {
        List<Pad> result=new ArrayList<>();
        for(int id:inputs.getInputDeviceIds()){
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
}
