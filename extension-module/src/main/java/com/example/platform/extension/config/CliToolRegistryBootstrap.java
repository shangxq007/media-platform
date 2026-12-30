package com.example.platform.extension.config;

import com.example.platform.extension.app.ToolRegistry;
import com.example.platform.extension.domain.ToolDefinition;
import com.example.platform.extension.domain.ToolExecutionSafetyPolicy;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Loads {@link CliToolsProperties} into {@link ToolRegistry} at startup.
 *
 * <p>Registers supported pass-through defaults only for names without a configured recipe. Render
 * providers can invoke {@code ffmpeg}, {@code ffprobe}, {@code melt}, {@code gst-launch-1.0}, and
 * {@code MP4Box} directly.</p>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CliToolsProperties.class)
public class CliToolRegistryBootstrap {

    private static final Logger log = LoggerFactory.getLogger(CliToolRegistryBootstrap.class);

    private static final List<String> RENDER_TOOL_KEYS =
            List.of("ffmpeg", "ffprobe", "melt", "gst-launch-1.0", "MP4Box");

    @Bean
    CommandLineRunner registerCliTools(ToolRegistry registry, CliToolsProperties properties) {
        return args -> {
            for (Map.Entry<String, String> entry : properties.getExecutables().entrySet()) {
                registry.registerExecutable(entry.getKey(), entry.getValue());
            }

            for (Map.Entry<String, CliToolsProperties.Recipe> entry : properties.getTools().entrySet()) {
                String toolKey = entry.getKey();
                CliToolsProperties.Recipe recipe = entry.getValue();
                String executablePath = properties.getExecutables().get(recipe.getExecutableKey());
                if (executablePath == null) {
                    log.warn("Skipping CLI tool '{}': unknown executable-key '{}'",
                            toolKey, recipe.getExecutableKey());
                    continue;
                }
                registry.registerTool(definition(toolKey, "Configured CLI recipe", executablePath));
            }

            for (String toolKey : RENDER_TOOL_KEYS) {
                // An explicit recipe owns its name even if its executable is unavailable.
                if (properties.getTools().containsKey(toolKey) || registry.findTool(toolKey).isPresent()) {
                    continue;
                }
                String executablePath = properties.getExecutables().get(toolKey);
                if (executablePath == null) {
                    continue;
                }
                registry.registerTool(definition(toolKey, "Render media CLI", executablePath));
                log.info("Auto-registered pass-through render tool: {}", toolKey);
            }
        };
    }

    private static ToolDefinition definition(String key, String description, String executable) {
        return new ToolDefinition(key, key, description, executable, List.of(), ToolExecutionSafetyPolicy.defaults());
    }
}
