package com.ncoaddonoptimizer.core;

import com.ncoaddonoptimizer.transform.NCOAddonTransformer;
import com.ncoaddonoptimizer.util.GameDirectory;
import com.ncoaddonoptimizer.util.OptimizerLog;
import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;

import java.io.File;
import java.util.Map;

@IFMLLoadingPlugin.Name("NCOAddonOptimizer")
@IFMLLoadingPlugin.MCVersion("1.12.2")
@IFMLLoadingPlugin.TransformerExclusions({"com.ncoaddonoptimizer"})
public final class OptimizerCorePlugin implements IFMLLoadingPlugin {

    @Override
    public String[] getASMTransformerClass() {
        return new String[]{NCOAddonTransformer.class.getName()};
    }

    @Override
    public String getModContainerClass() {
        return null;
    }

    @Override
    public String getSetupClass() {
        return null;
    }

    @Override
    public void injectData(Map<String, Object> data) {
        Object location = data == null ? null : data.get("mcLocation");
        if (location instanceof File) {
            GameDirectory.set((File) location);
        } else if (location instanceof String) {
            GameDirectory.set(new File((String) location));
        }
        OptimizerLog.info("Coremod loaded; gameDir=" + GameDirectory.get().getAbsolutePath());
    }

    @Override
    public String getAccessTransformerClass() {
        return null;
    }
}
