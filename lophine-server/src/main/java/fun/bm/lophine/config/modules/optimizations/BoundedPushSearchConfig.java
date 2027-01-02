package fun.bm.lophine.config.modules.optimizations;

import me.earthme.luminol.api.config.annotation.ConfigClassInfo;
import me.earthme.luminol.api.config.annotation.ConfigInfo;
import me.earthme.luminol.api.config.enums.EnumConfigCategory;

@ConfigClassInfo(category = EnumConfigCategory.OPTIMIZATIONS, name = "bounded_push_search")
public class BoundedPushSearchConfig {
    @ConfigInfo(name = "enabled")
    public static volatile boolean enabled = true;
}
