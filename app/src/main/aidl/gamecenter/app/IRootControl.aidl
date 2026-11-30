package gamecenter.app;

import android.os.Bundle;

interface IRootControl {
    Bundle getDiagnostics();
    Bundle startDiagnostics();
    Bundle stopDiagnostics();
    Bundle restartDiagnostics();
    Bundle repairDiagnostics();
    Bundle recoverInputIntent();
    Bundle getCachedDiagnostics();
    Bundle repairEnvironment();
}
