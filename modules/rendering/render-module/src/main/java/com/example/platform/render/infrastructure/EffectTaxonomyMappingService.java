package com.example.platform.render.infrastructure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.HashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.stream.Collectors;

/**
 * Effect Taxonomy v1 Mapping Service
 * 
 * Provides mapping between legacy effect categories and the new Effect Taxonomy v1.
 * Maintains backward compatibility while supporting the new 12-category system.
 */
@Service
public class EffectTaxonomyMappingService {

    private static final Logger log = LoggerFactory.getLogger(EffectTaxonomyMappingService.class);
    
    /**
     * Legacy to Taxonomy Category Mapping
     */
    private static final Map<String, String> LEGACY_TO_TAXONOMY_MAPPING = Map.of(
        // Video Transitions -> temporal
        "transition", "temporal",
        
        // Video Effects -> filter/color/vfx/composite
        "video", "filter", // Default fallback for video effects
        
        // Audio Effects -> audio
        "audio", "audio",
        
        // Text Effects -> text
        "text", "text",
        
        // Compositing Effects -> composite
        "compositor", "composite"
    );
    
    /**
     * Effect Key to Taxonomy Category Mapping
     */
    private static final Map<String, String> EFFECT_KEY_TO_TAXONOMY = Map.ofEntries(
            Map.entry("video.fade_in", "temporal"),
            Map.entry("video.fade_out", "temporal"),
            Map.entry("video.cross_dissolve", "transition"),
            Map.entry("video.dissolve", "transition"),
            Map.entry("video.wipe", "transition"),
            Map.entry("video.slide", "transition"),
            Map.entry("video.zoom", "transition"),
            Map.entry("video.blur", "filter"),
            Map.entry("video.sharpen", "filter"),
            Map.entry("video.vignette", "filter"),
            Map.entry("video.natron_vignette", "filter"),
            Map.entry("video.chromatic", "filter"),
            Map.entry("video.natron_color_grade", "color"),
            Map.entry("video.brightness", "color"),
            Map.entry("video.contrast", "color"),
            Map.entry("video.grayscale", "color"),
            Map.entry("video.sepia", "color"),
            Map.entry("video.particle_overlay", "vfx"),
            Map.entry("video.overlay", "composite"),
            Map.entry("video.pip", "composite"),
            Map.entry("video.watermark", "composite"),
            Map.entry("text.subtitle_burn_in", "text"),
            Map.entry("text.overlay", "text"),
            Map.entry("audio.volume", "audio"),
            Map.entry("video.dash_drm", "packaging"),
            Map.entry("video.shotstack_template", "cloud_rendering"),
            Map.entry("video.remotion_template", "cloud_rendering"),
            Map.entry("video.blender_scene", "cloud_rendering"));

    /**
     * Get taxonomy category for an effect key.
     * Returns "unsupported" for unknown keys (no silent fallback to "filter").
     */
    public String getTaxonomyCategory(String effectKey) {
        String result = effectKey == null ? null : EFFECT_KEY_TO_TAXONOMY.get(effectKey);
        if (result == null) {
            log.warn("Unknown effect key '{}', returning 'unsupported' category", effectKey);
            return "unsupported";
        }
        return result;
    }

    /**
     * Check if effect key is known in the taxonomy registry.
     */
    public boolean isKnownEffectKey(String effectKey) {
        return effectKey != null && EFFECT_KEY_TO_TAXONOMY.containsKey(effectKey);
    }

    /**
     * Check if effect key is a non-effect operation
     */
    public boolean isNonEffectOperation(String effectKey) {
        return isKnownEffectKey(effectKey) && getNonEffectOperationCategories().contains(getTaxonomyCategory(effectKey));
    }

    /**
     * Get display category for an effect.
     * Returns "unsupported" for unknown keys.
     */
    public String getDisplayCategory(String effectKey, String legacyCategory) {
        return getTaxonomyCategory(effectKey);
    }

    /**
     * Map legacy category to taxonomy category.
     * Returns "unsupported" for unknown legacy categories.
     */
    public String mapLegacyCategory(String legacyCategory) {
        String result = LEGACY_TO_TAXONOMY_MAPPING.get(legacyCategory);
        if (result == null) {
            log.warn("Unknown legacy category '{}', returning 'unsupported'", legacyCategory);
            return "unsupported";
        }
        return result;
    }
    
    /**
     * Enhance effect descriptor with taxonomy information
     */
    public EffectDescriptor enhanceWithTaxonomy(EffectDescriptor descriptor) {
        String taxonomyCategory = getTaxonomyCategory(descriptor.effectKey());
        boolean isEffect = !isNonEffectOperation(descriptor.effectKey());
        
        // Create enhanced descriptor with taxonomy information
        return new EffectDescriptor(
            descriptor.effectKey(),
            descriptor.displayName(),
            descriptor.category(), // Keep legacy category for compatibility
            descriptor.description(),
            descriptor.paramSchemas(),
            isEffect ? descriptor.providerKeys() : List.of(),
            descriptor.defaultParams(),
            descriptor.allowedTiers(),
            taxonomyCategory, // Add taxonomy category
            isEffect // Add effect flag
        );
    }
    
    /**
     * Get all taxonomy categories
     */
    public List<String> getAllTaxonomyCategories() {
        return List.of(
            "crop", "transform", "color", "filter", "composite", "keying", 
            "deform", "text", "vfx", "temporal", "transition", "audio",
            "unsupported"
        );
    }
    
    /**
     * Get non-effect operation categories
     */
    public List<String> getNonEffectOperationCategories() {
        return List.of("packaging", "cloud_rendering", "infrastructure");
    }
    
    /**
     * Get effects by taxonomy category
     */
    public List<EffectDescriptor> getEffectsByCategory(List<EffectDescriptor> effects, String category) {
        return effects.stream()
            .filter(effect -> getTaxonomyCategory(effect.effectKey()).equals(category))
            .collect(Collectors.toList());
    }
    
    /**
     * Get non-effect operations
     */
    public List<EffectDescriptor> getNonEffectOperations(List<EffectDescriptor> effects) {
        return effects.stream()
            .filter(effect -> isNonEffectOperation(effect.effectKey()))
            .collect(Collectors.toList());
    }
    
    /**
     * Validate effect taxonomy consistency
     */
    public List<String> validateTaxonomyConsistency(List<EffectDescriptor> effects) {
        List<String> errors = new ArrayList<>();
        
        for (EffectDescriptor effect : effects) {
            String taxonomyCategory = effect.taxonomyCategory() != null ? effect.taxonomyCategory() : getTaxonomyCategory(effect.effectKey());
            
            // Check if taxonomy category is valid
            if (!getAllTaxonomyCategories().contains(taxonomyCategory) && 
                !getNonEffectOperationCategories().contains(taxonomyCategory)) {
                errors.add(String.format("Invalid taxonomy category '%s' for effect '%s'", 
                    taxonomyCategory, effect.effectKey()));
            }
            
            // Check if effect is properly classified
            if (isNonEffectOperation(effect.effectKey())) {
                // Non-effect operations should not have provider mappings for execution
                if (effect.providerKeys() != null && !effect.providerKeys().isEmpty()) {
                    errors.add(String.format("Non-effect operation '%s' should not have provider mappings", 
                        effect.effectKey()));
                }
            }
        }
        
        return errors;
    }
    
    /**
     * Get statistics about taxonomy distribution
     */
    public Map<String, Integer> getTaxonomyStatistics(List<EffectDescriptor> effects) {
        Map<String, Integer> stats = new HashMap<>();
        
        // Initialize all categories with 0
        getAllTaxonomyCategories().forEach(cat -> stats.put(cat, 0));
        getNonEffectOperationCategories().forEach(cat -> stats.put(cat, 0));
        stats.put("other", 0);
        
        // Count effects by category
        for (EffectDescriptor effect : effects) {
            String category = getTaxonomyCategory(effect.effectKey());
            stats.put(category, stats.getOrDefault(category, 0) + 1);
        }
        
        return stats;
    }
}