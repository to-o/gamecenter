package gamecenter.app;

import gamecenter.app.ITelemetrySample;

oneway interface IDeviceTelemetry {
    void readSample(boolean onDemandTemperature, ITelemetrySample callback);
}
