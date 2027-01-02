package fun.bm.lophine.config.modules.optimizations;

import me.earthme.luminol.api.config.annotation.ConfigClassInfo;
import me.earthme.luminol.api.config.annotation.ConfigInfo;
import me.earthme.luminol.api.config.enums.EnumConfigCategory;

@ConfigClassInfo(category = EnumConfigCategory.OPTIMIZATIONS, name = "iron_farms")
public class IronFarmConfig {
    @ConfigInfo(name = "enabled")
    public static volatile boolean enabled = true;

    @ConfigInfo(name = "compact_poi_search")
    public static volatile boolean compactPoiSearch = true;

    @ConfigInfo(name = "compact_brain")
    public static volatile boolean compactBrain = true;

    @ConfigInfo(name = "throttle_stuck_poi")
    public static volatile boolean throttleStuckPoi = true;

    @ConfigInfo(name = "poi_retry_max_ticks")
    public static volatile int poiRetryMaxTicks = 200;

    @ConfigInfo(name = "threat_memory_ticks")
    public static volatile int threatMemoryTicks = 200;

    @ConfigInfo(name = "throttle_stuck_panic")
    public static volatile boolean throttleStuckPanic = true;

    @ConfigInfo(name = "stationary_ticks")
    public static volatile int stationaryTicks = 100;

    @ConfigInfo(name = "retry_interval_ticks")
    public static volatile int retryIntervalTicks = 20;
}
