package gamecenter.app;

import android.os.Bundle;
import gamecenter.app.IStatusListener;

/** Fixed operation names validated by the root host; no arbitrary command execution. */
interface IRootControl {
    Bundle execute(String operation, long expectedGeneration);
    Bundle getStatus(boolean refresh);
    void setStatusListener(IStatusListener listener, boolean enabled);
}
