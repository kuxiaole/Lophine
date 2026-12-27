package fun.bm.lophine.config.modules.optimizations;

import me.earthme.luminol.config.IConfigModule;
import me.earthme.luminol.config.flags.ConfigClassInfo;
import me.earthme.luminol.config.flags.ConfigInfo;
import me.earthme.luminol.enums.EnumConfigCategory;

@ConfigClassInfo(category = EnumConfigCategory.OPTIMIZATIONS, name = "dense_boats")
public class DenseBoatsConfig implements IConfigModule {
    @ConfigInfo(name = "enabled", comments = "Automatically optimize areas with many boats, including chest boats and rafts.")
    public static volatile boolean enabled = true;

    @ConfigInfo(name = "activate_at", comments = "Activate at this many boats in the local 3x3 chunks (minimum 1).")
    public static volatile int activateAt = 32;

    @ConfigInfo(name = "deactivate_at", comments = "Deactivate at or below this count. Must be lower than activate_at.")
    public static volatile int deactivateAt = 16;

    @ConfigInfo(name = "check_interval_ticks", comments = "Minimum ticks between density checks for each active chunk.")
    public static volatile int checkIntervalTicks = 20;

    @ConfigInfo(name = "ground_friction", comments = "Use direct bounding box checks for simple boat ground collisions.")
    public static volatile boolean groundFriction = true;

    @ConfigInfo(name = "spawn_candidates", comments = "Avoid a duplicate natural spawn list lookup at the initial candidate position.")
    public static volatile boolean spawnCandidates = true;

    @ConfigInfo(name = "log_transitions", comments = "Log changes of density state per chunk for diagnostics.")
    public static volatile boolean logTransitions = false;
}
