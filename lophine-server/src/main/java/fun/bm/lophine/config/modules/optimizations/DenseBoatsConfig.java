package fun.bm.lophine.config.modules.optimizations;

import me.earthme.luminol.api.config.annotation.ConfigClassInfo;
import me.earthme.luminol.api.config.annotation.ConfigInfo;
import me.earthme.luminol.api.config.enums.EnumConfigCategory;

@ConfigClassInfo(category = EnumConfigCategory.OPTIMIZATIONS, name = "dense_boats")
public class DenseBoatsConfig {
    @ConfigInfo(name = "enabled")
    public static volatile boolean enabled = true;

    @ConfigInfo(name = "activate_at")
    public static volatile int activateAt = 32;

    @ConfigInfo(name = "deactivate_at")
    public static volatile int deactivateAt = 16;

    @ConfigInfo(name = "check_interval_ticks")
    public static volatile int checkIntervalTicks = 20;

    @ConfigInfo(name = "ground_friction")
    public static volatile boolean groundFriction = true;

    @ConfigInfo(name = "stationary_ground")
    public static volatile boolean stationaryGround = true;

    @ConfigInfo(name = "stationary_water")
    public static volatile boolean stationaryWater = true;

    @ConfigInfo(name = "reuse_pickup_query")
    public static volatile boolean reusePickupQuery = true;

    @ConfigInfo(name = "spawn_candidates")
    public static volatile boolean spawnCandidates = true;

    @ConfigInfo(name = "share_portal_chunk_loads")
    public static volatile boolean sharePortalChunkLoads = true;

    @ConfigInfo(name = "log_transitions")
    public static volatile boolean logTransitions = false;
}
