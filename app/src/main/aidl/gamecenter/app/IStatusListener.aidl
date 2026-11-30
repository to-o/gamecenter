package gamecenter.app;

/** One-way cache invalidation, no data or privileged operation. */
oneway interface IStatusListener {
    void onStatusChanged();
}
